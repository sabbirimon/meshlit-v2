package com.meshlit.pipeline

import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.os.Build
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.meshlit.core.common.MeshlitResult
import com.meshlit.core.inference.*
import com.meshlit.core.inference.models.*
import com.meshlit.core.inference.pipeline.*
import com.meshlit.core.trust.EncryptedCredentialStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.*
import com.meshlit.recovery.*
import java.io.File
import java.math.BigInteger
import java.net.ServerSocket
import java.net.InetAddress
import java.security.*
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.*
import javax.security.auth.x500.X500Principal

@Serializable data class PipelinePeer(val host:String,val port:Int,val fingerprint:String,val token:String,val weight:Int=1,val group:String="default",val runtimeSha256:String?=null)
data class PipelineStatus(val worker:Boolean=false,val coordinator:Boolean=false,val starting:Boolean=false,
    val error:String?=null,val log:List<String> = emptyList(),val coordinatorId:String?=null,val memoryBudgetBytes:Long=0,val local:Boolean=false,val estimatedKvBytes:Long=0,val estimatedWorkerBytes:List<Long> = emptyList(),val plannedCoordinatorLayers:Int=0,val plannedWorkerLayers:List<Int> = emptyList(),
    val repairing:Boolean=false,val repairNotice:String?=null,val relayTarget:String?=null)
data class WorkerAssessment(val peer:PipelinePeer,val offer:NodeOffer?,val latencyMs:Long?,val riskScore:Int,val reason:String)

internal fun requirePairableWorker(remote:NodeOffer,localNodeId:String) {
    require(remote.nodeId.matches(Regex("[A-Za-z0-9_-]{1,80}")) && remote.nodeId!=localNodeId) { "Invalid or local worker identity" }
    require(remote.relayPath.size <= 3 && (remote.relayPath + listOf(remote.nodeId, localNodeId)).distinct().size == remote.relayPath.size + 2) { "Cyclic or overlong compute route" }
    require(remote.runtimeRevision==ClusterNegotiation.REVISION && remote.workerAllowed) { "Worker runtime or permission is unavailable" }
}

/** Explicit opt-in layer offload. Native RPC is private to each app process;
 * only the certificate-pinned, authenticated TLS tunnel listens on the LAN. */
class PipelineHost(private val context:Context,private val inference:InferenceCoordinator,private val scope:CoroutineScope) {
    private val lock=Mutex()
    private val wireJson=Json { ignoreUnknownKeys=true }
    private val credentials by lazy { EncryptedCredentialStore(context,"pipeline-pairing") }
    private val _status=MutableStateFlow(PipelineStatus())
    val status=_status.asStateFlow()
    private data class NativeSession(val port:Int,val token:String,val path:String,val options:ModelRuntimeOptions,val local:Boolean,
        val modelDigest:String,val runtimeDigest:String)
    private var nativeSession:NativeSession?=null
    // The library may replace the original path while the native process still maps its old bytes.
    private val localModelSlot by lazy { File(context.noBackupFilesDir, "native-model-session") }

    private val slotDirectory=File(context.filesDir,"native-slot-staging").apply{
        check(mkdirs() || isDirectory);listFiles()?.forEach{check(it.delete()){"Cannot clear old unencrypted slot staging"}}
    }
    private val checkpoints by lazy{NativeCheckpointStore(context)}
    private var worker:Process?=null
    @Volatile var workerThreadHint:Int?=null
        private set
    @Volatile private var workerStartedAtMs:Long?=null
    @Volatile private var server:Process?=null
    @Volatile private var workerTunnel:RpcTunnel?=null
    @Volatile private var sessionPairingToken:String?=null
    @Volatile private var workerDigest:String?=null
    private val bridges=mutableListOf<RpcTunnel>()
    private var keyFile:File?=null
    private val repairState=Any()
    @Volatile private var launchRevision=0L
    private var repairJob:Job?=null

    private fun beginLaunchIntent():Long=synchronized(repairState) {
        repairJob?.cancel()
        repairJob=null
        _status.update{it.copy(repairing=false,repairNotice=null)}
        ++launchRevision
    }
    val publicPort=50551
    private fun nativeFile(name: String, reference: Boolean): File {
        val prefix = if (reference) "libmeshlit_pipeline_ref_" else "libmeshlit_pipeline_"
        return File(context.applicationInfo.nativeLibraryDir, "$prefix$name.so")
    }
    fun referenceCpu() = context.getSharedPreferences("pipeline-policy",0).getBoolean("reference-cpu",false)
    fun profileAvailable(reference: Boolean) = listOf("server", "worker").all { nativeFile(it, reference).canExecute() }
    suspend fun setReferenceCpu(enabled: Boolean) = lock.withLock {
        check(!active()) { "Stop compute before changing the CPU profile" }
        require(!enabled || profileAvailable(true)) { "This APK lacks the reference CPU profile" }
        context.getSharedPreferences("pipeline-policy",0).edit().putBoolean("reference-cpu",enabled).apply()
    }
    private fun executable(name: String) = nativeFile(name, referenceCpu()).also {
        require(it.isFile && it.canExecute()) { "Selected pipeline CPU executable is unavailable for this ABI" }
    }
    fun available() = profileAvailable(referenceCpu())
    fun agentControlAllowed()=context.getSharedPreferences("pipeline-policy",0).getBoolean("agent-control",false)
    fun setAgentControlAllowed(allowed:Boolean){context.getSharedPreferences("pipeline-policy",0).edit().putBoolean("agent-control",allowed).apply()}
    fun coordinatorCpuLayersAllowed()=context.getSharedPreferences("pipeline-policy",0).getBoolean("coordinator-cpu-layers",false)
    /** Explicit human topology choice, never an inferred device capability or agent grant. */
    fun setCoordinatorCpuLayersAllowed(allowed:Boolean){
        check(!status.value.coordinator && !status.value.starting && !status.value.repairing && status.value.relayTarget==null){"Stop the cluster before changing layer placement"}
        check(context.getSharedPreferences("pipeline-policy",0).edit().putBoolean("coordinator-cpu-layers",allowed).commit()){"Layer placement choice could not be saved"}
    }
    fun workerInternetAllowed()=context.getSharedPreferences("pipeline-policy",0).getBoolean("worker-internet",false)
    /** Human-only control; stop closes existing channels before changing this grant. */
    fun setWorkerInternetAllowed(allowed:Boolean){
        check(workerTunnel==null && !status.value.starting){"Stop the worker before changing coordinator access"}
        check(context.getSharedPreferences("pipeline-policy",0).edit().putBoolean("worker-internet",allowed).commit()){"Coordinator access could not be saved"}
    }
    fun peers():List<PipelinePeer> = credentials.get("peers")?.let { runCatching{Json.decodeFromString<List<PipelinePeer>>(it)}.getOrNull() }.orEmpty()
    fun activeGroup():String=credentials.get("active-group")?.takeIf(::validGroupName) ?: "default"
    fun groups():List<String> = (peers().map{it.group}+activeGroup()+"default").distinct().sorted()
    fun groupPeers():List<PipelinePeer> = peers().filter{it.group==activeGroup()}
    fun setActiveGroup(name:String):List<PipelinePeer> {
        check(!status.value.coordinator && !status.value.starting && !status.value.repairing && status.value.relayTarget==null) { "Stop the cluster before changing its active group" }
        val selected=name.trim();require(validGroupName(selected)) { "Group name must be 1–32 letters, numbers, spaces, underscores or hyphens" }
        credentials.putCommitted("active-group",selected)
        return groupPeers()
    }
    private fun validGroupName(name:String)=name.length in 1..32 && name.all{it.isLetterOrDigit() || it in " _-"}
    fun savePeers(peers:List<PipelinePeer>) {
        val groupLimit=com.meshlit.operations.ClusterControls.get(context).state.value.pipelineWorkerLimit
        require(peers.size<=64 && peers.groupBy{it.group}.values.all{it.size<=groupLimit}) { "A cluster group exceeds its worker limit" }
        peers.forEach {
            require(it.host.isNotBlank() && it.host.length<=253 && it.host.none{char->char.isWhitespace() || char in "/?#@"})
            require(it.port in 1024..65535 && it.weight in 1..100)
            require(validGroupName(it.group)) { "Invalid cluster group" }
            require(it.fingerprint.matches(Regex("[a-fA-F0-9]{64}")))
            require(it.token.length in 32..128 && it.token.all { c -> c.code in 33..126 })
        }
        require(peers.map { "${it.host}:${it.port}" }.distinct().size==peers.size) {"Duplicate workers"}
        credentials.put("peers",Json.encodeToString(peers))
    }
    private fun readWorker(peer: PipelinePeer, pairing: Boolean = false): NodeOffer {
        val start = android.os.SystemClock.elapsedRealtime()
        val data = RpcTunnel.queryCapabilities(peer.host,peer.port,peer.fingerprint,peer.token)
        val payload = wireJson.parseToJsonElement(data).jsonObject
        require("sampleAgeMs" in payload || "observedAtMs" in payload) { "Missing worker observation time" }
        val remote = wireJson.decodeFromJsonElement<NodeOffer>(payload)
        val digest = remote.runtimeSha256
        require(digest == null || digest.matches(Regex("[a-f0-9]{64}"))) { "Invalid worker binary digest" }
        if (remote.deviceClass !in setOf("phone", "tablet")) {
            require(digest != null) { "Host needs a verified worker build manifest" }
            require(pairing || peer.runtimeSha256 != null) { "Review and pair this host binary before use" }
        }
        if (peer.runtimeSha256 != null) require(peer.runtimeSha256 == digest) { "Worker binary changed. Review and pair again." }
        return remote.atReceipt(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime() - start)
    }
    /** Approve only a live worker that proves possession of the pinned TLS key and pairing token. */
    suspend fun verifyAndSavePeer(peer:PipelinePeer):List<PipelinePeer> = withContext(Dispatchers.IO) {
        require(peer.host.isNotBlank() && peer.host.length<=253 && peer.host.none{it.isWhitespace() || it in "/?#@"})
        val remote=readWorker(peer,pairing=true)
        requirePairableWorker(remote,offer().nodeId)
        require(peers().none { existing ->
            existing.host==peer.host && existing.port==peer.port
        }) { "This worker is already paired" }
        val updated=peers()+peer.copy(group=activeGroup(),runtimeSha256=remote.runtimeSha256)
        savePeers(updated)
        groupPeers()
    }
    /** Live, verified snapshots. A score is a conservative operational heuristic, not a security certification. */
    suspend fun assessGroup():List<WorkerAssessment> = withContext(Dispatchers.IO) {
        val localId=offer().nodeId
        groupPeers().map { peer ->
            val started=android.os.SystemClock.elapsedRealtime()
            val result=runCatching {
                readWorker(peer)
            }
            val latency=android.os.SystemClock.elapsedRealtime()-started
            result.fold(
                onSuccess={remote -> assessWorker(peer,remote,localId,latency)},
                onFailure={WorkerAssessment(peer,null,null,100,"Unreachable or identity/token verification failed: ${it.javaClass.simpleName}")}
            )
        }
    }
    suspend fun removePeer(peer:PipelinePeer):List<PipelinePeer> = withContext(NonCancellable) {
        // A lowered capacity must never prevent removing old members until the group is compliant.
        val approved = peers()
        val removed = approved.filter { it.host == peer.host && it.port == peer.port }
        val revokeActive = removed.any { it.group == activeGroup() } &&
            (status.value.starting || status.value.coordinator || status.value.repairing)
        credentials.putCommitted("peers",Json.encodeToString(approved - removed.toSet()))
        lock.withLock {
            if (status.value.relayTarget != null && removed.any { it.host == status.value.relayTarget }) {
                stopWorkerInternal()
                stopServiceIfIdle()
            }
        }
        if (revokeActive) {
            inference.cancel()
            stopPipeline()
        }
        groupPeers()
    }
    fun pairingToken():String=sessionPairingToken ?: credentials.get("token") ?: randomToken().also {credentials.put("token",it)}
    fun rotatePairingToken() {
        check(workerTunnel==null && !status.value.starting) { "Stop the worker before rotating its pairing token" }
        credentials.put("token",randomToken())
    }
    private fun randomToken():String=ByteArray(32).also{SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(it)}
    private fun certificate():Pair<SSLContext,X509Certificate> {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        // Conscrypt uses raw ECDSA for TLS: DIGEST_NONE must be permitted.
        // A new alias avoids reusing the incompatible v1 key. Old peer pins must be reapproved.
        val alias="meshlit-pipeline-tls-v2"
        if(!store.containsAlias(alias)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256)
                .setCertificateSubject(X500Principal("CN=Meshlit layer worker"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                .setCertificateNotBefore(Date(System.currentTimeMillis()-86400000))
                .setCertificateNotAfter(Date(System.currentTimeMillis()+5L*365*86400000)).build())
            generateKeyPair()
        }
        val certificate=store.getCertificate(alias) as X509Certificate
        val manager=object:X509ExtendedKeyManager(){
            override fun getCertificateChain(name:String?)=if(name==alias) arrayOf(certificate) else null
            override fun getPrivateKey(name:String?)=if(name==alias) store.getKey(alias,null) as PrivateKey else null
            override fun getServerAliases(type:String?,issuers:Array<java.security.Principal>?)=if(type?.startsWith("EC")==true) arrayOf(alias) else null
            override fun chooseServerAlias(type:String?,issuers:Array<java.security.Principal>?,socket:java.net.Socket?)=getServerAliases(type,issuers)?.firstOrNull()
            override fun chooseEngineServerAlias(type:String?,issuers:Array<java.security.Principal>?,engine:SSLEngine?)=getServerAliases(type,issuers)?.firstOrNull()
            override fun getClientAliases(type:String?,issuers:Array<java.security.Principal>?)=null
            override fun chooseClientAlias(types:Array<String>?,issuers:Array<java.security.Principal>?,socket:java.net.Socket?)=null
        }
        return SSLContext.getInstance("TLS").apply{init(arrayOf(manager),null,null)} to certificate
    }
    fun controlTlsContext():SSLContext=certificate().first
    fun fingerprint():String=RpcTunnel.fingerprint(certificate().second)
    private fun port():Int=ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use {it.localPort}
    private fun running(process:Process):Boolean=try {process.exitValue();false} catch(_:IllegalThreadStateException){true}
    private fun log(line:String) { com.meshlit.observability.AppLoggerFactory.appLogger("pipeline").info("pipeline.native",line.take(1000))
        _status.update { it.copy(log=(it.log+line.take(1000)).takeLast(100)) } }
    private fun launch(name:String,args:List<String>):Process {
        val process=ProcessBuilder(listOf(executable(name).absolutePath)+args).directory(context.filesDir)
            .redirectErrorStream(true).start()
        scope.launch(Dispatchers.IO) {
            try { process.inputStream.bufferedReader().useLines { lines -> lines.forEach { log(it) } } }
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:java.io.IOException){if(running(process)) log("Native log stream closed while process was active")}
        }
        return process
    }
    private val serviceState=Any()
    private var serviceRequested=false
    private fun service()=synchronized(serviceState){
        androidx.core.content.ContextCompat.startForegroundService(context,Intent(context,PipelineService::class.java)).also{serviceRequested=true}
    }
    fun serviceDestroyed(){synchronized(serviceState){serviceRequested=false}}
    suspend fun startWorker(allowSdkRecipe:Boolean=false)=lock.withLock { withContext(Dispatchers.IO) {
        com.meshlit.operations.OperationsControl.get(context).gate.requireAllowed(com.meshlit.core.common.control.ManagedFeature.CLUSTER)
        if(workerTunnel!=null) return@withContext
        _status.update{it.copy(starting=true,error=null)}
        try {
            service()
            val nativePort=port()
            val threads=com.meshlit.models.AccelerationPreferences(context).effectiveThreads()
            workerDigest = ModelFiles.sha256(executable("worker"))
            worker=launch("worker",listOf("-H","127.0.0.1","-p","$nativePort","--device","CPU","-t",threads.toString()))
            workerThreadHint=threads
            val process = checkNotNull(worker)
            val ready = withTimeoutOrNull(8_000) {
                while (true) {
                    check(running(process)) { "Native worker exited during startup" }
                    try {
                        probeNativeWorker(nativePort)
                        break
                    } catch (_: java.net.ConnectException) {
                        delay(100)
                    }
                }
                true
            }
            check(ready == true && running(process)) { "Native worker did not become ready" }
            val internetAllowed=workerInternetAllowed()
            val caps = { Json.encodeToString(offer().copy(recipeProtocol=if (allowSdkRecipe) 2 else 0)) }
            val policy: (String) -> Boolean = { address ->
                (context.applicationContext as com.meshlit.MeshlitApplication).meshlitFirewall.decide(
                    address,null,if(internetAllowed) com.meshlit.core.trust.TrustTier.LOCAL_TRUSTED else null,publicPort).allowed
            }
            workerTunnel = if (allowSdkRecipe) {
                check(com.meshlit.BuildConfig.BUNDLED_HYPERL) { "SDK recipe requires the installed JNI provider" }
                sessionPairingToken = randomToken()
                val recipe = WorkerRecipe(com.meshlit.operations.OperationsControl.get(context).gate)
                val durable = DurableRecipeWorker(context, com.meshlit.operations.OperationsControl.get(context).gate)
                RpcTunnel.recipeWorker(certificate().first,publicPort,nativePort,pairingToken(),caps,policy,internetAllowed,::log, jobV2={ socket ->
                    durable.serve(socket) { offer().let { it.nodeId to it.runtimeSha256 } }
                }) { socket ->
                    recipe.serve(socket) { offer().let { it.nodeId to it.runtimeSha256 } }
                }
            } else RpcTunnel.server(certificate().first,publicPort,nativePort,pairingToken(),::log,caps,policy,internetAllowed)
            workerStartedAtMs=System.currentTimeMillis()
            _status.update{it.copy(worker=true)}
            scope.launch(Dispatchers.IO) {
                process.waitFor()
                lock.withLock {
                    if (worker === process) {
                        stopWorkerInternal()
                        _status.update { it.copy(error = "Native worker stopped") }
                        stopServiceIfIdle()
                    }
                }
            }
        } catch(cancelled:CancellationException) {stopWorkerInternal();throw cancelled}
        catch(e:Exception) {stopWorkerInternal();_status.update{it.copy(error=e.message)};throw e}
        finally {_status.update{it.copy(starting=false)};stopServiceIfIdle()}
    } }
    suspend fun startBestRelay() = withContext(Dispatchers.IO) {
        val local = offer().nodeId
        val peers = groupPeers()
        val scan = withTimeout(25_000) {
            scanPipelineOffers(peers, allowUnreachable=true) { runInterruptible { readWorker(it) } }
        }
        val candidates = scan.verified.filter { (_, offer) ->
            val now = System.currentTimeMillis()
            offer.workerAllowed && offer.runtimeRevision == ClusterNegotiation.REVISION && offer.thermalStatus < 3 &&
                offer.observedAtMs in (now-30_000)..now && offer.relayPath.size < 3 &&
                offer.nodeId != local && local !in offer.relayPath && ClusterNegotiation.budget(offer)>0
        }
        val target = preferredRoutes(candidates).minWithOrNull(
            compareBy<Pair<PipelinePeer,NodeOffer>> { it.second.relayPath.size }
                .thenByDescending { ClusterNegotiation.budget(it.second) }.thenBy { it.second.nodeId })
            ?: error("No approved relay destination is ready")
        startRelay(target.first)
    }

    suspend fun startRelay(target: PipelinePeer) = lock.withLock { withContext(Dispatchers.IO) {
        com.meshlit.operations.OperationsControl.get(context).gate.requireAllowed(com.meshlit.core.common.control.ManagedFeature.CLUSTER)
        check(!active() && target in groupPeers()) { "Select an approved worker while the pipeline is idle" }
        _status.update { it.copy(starting=true, error=null) }
        try {
            val ownId = offer().nodeId
            fun terminal(): NodeOffer {
                check(target in groupPeers()) { "Worker approval changed" }
                val remote = readWorker(target)
                requirePairableWorker(remote, ownId)
                return remote
            }
            val approved = terminal()
            approved.throughRelay(ownId, System.currentTimeMillis())
            val token = randomToken()
            service()
            workerTunnel = RpcTunnel.relay(certificate().first, publicPort, token, target.host, target.port,
                target.fingerprint, target.token, capabilities = {
                    val remote = terminal()
                    check(remote.nodeId == approved.nodeId && remote.runtimeSha256 == approved.runtimeSha256 && remote.relayPath == approved.relayPath) { "Relay target changed" }
                    Json.encodeToString(remote.throughRelay(ownId, System.currentTimeMillis()))
                }, networkAllowed = { address ->
                    (context.applicationContext as com.meshlit.MeshlitApplication).meshlitFirewall.decide(address, null, null, publicPort).allowed
                }, onError=::log, allowJobs=approved.recipeProtocol >= 2)
            sessionPairingToken = token
            _status.update { it.copy(worker=true, relayTarget=target.host) }
        } catch (e: Exception) {
            stopWorkerInternal()
            _status.update { it.copy(error=e.message) }
            throw e
        } finally {
            _status.update { it.copy(starting=false) }
            stopServiceIfIdle()
        }
    } }

    private fun stopWorkerInternal() {
        workerTunnel?.close()
        workerTunnel = null
        sessionPairingToken = null
        workerDigest = null
        val process = worker
        worker = null
        workerStartedAtMs = null
        workerThreadHint = null
        process?.destroy()
        _status.update { it.copy(worker=false, relayTarget=null) }
    }
    suspend fun stopWorker()=lock.withLock {stopWorkerInternal();stopServiceIfIdle()}
    private fun offer():NodeOffer {
        val sampled = android.os.SystemClock.elapsedRealtime()
        val memory=ActivityManager.MemoryInfo().also{context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)}
        val id=credentials.get("node-id") ?: java.util.UUID.randomUUID().toString().also{credentials.put("node-id",it)}
        return NodeOffer(id,Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",memory.availMem,context.filesDir.usableSpace,
            ClusterNegotiation.REVISION,cpuProfile=if(referenceCpu()) "ref-v1" else "optimized", workerAllowed=workerStartedAtMs!=null,runtimeSha256=if(workerStartedAtMs!=null) workerDigest else null,
            thermalStatus=if(Build.VERSION.SDK_INT>=29) context.getSystemService(PowerManager::class.java).currentThermalStatus else 0,
            deviceClass=if(context.resources.configuration.smallestScreenWidthDp>=600) "tablet" else "phone",
            backend="CPU",cpuThreads=workerThreadHint ?: com.meshlit.models.AccelerationPreferences(context).effectiveThreads(),workerStartedAtMs=workerStartedAtMs,
            sampleAgeMs=android.os.SystemClock.elapsedRealtime()-sampled)
    }
    /** Query only explicitly paired workers. Local model ownership limits current
     * activation to this coordinator; the election contract also supports remote owners. */
    suspend fun negotiate(path:String,contextSize:Int=2048,keyCacheType:String="f16") =
        negotiateAdmission(path,contextSize,keyCacheType).workers
    private suspend fun negotiateAdmission(path:String,contextSize:Int,keyCacheType:String,
        repairFrom:PipelineLaunchAdmission?=null)=withContext(Dispatchers.IO) {
        val file=File(path);ModelFiles.validateGguf(file)
        val metadata=GgufMetadata.read(file)
        ModelRuntimeOptions(LocalModelBackend.NATIVE_LOCAL,contextSize,keyCacheType).validate(metadata.maxContext)
        val kv=metadata.kvBytes(contextSize,keyCacheType) ?: error("KV memory cannot be estimated for this architecture; cluster admission is unavailable")
        val hash=ModelFiles.sha256(file)
        val groupName=activeGroup()
        val approvedGroup=peers().filter{it.group==groupName}
        val localCpu=coordinatorCpuLayersAllowed()
        if(repairFrom!=null) {
            require(hash==repairFrom.modelSha256){"The cluster model changed"}
            require(groupName==repairFrom.groupName && approvedGroup==repairFrom.approvedGroup &&
                localCpu==(repairFrom.coordinatorLayers>0)){"Cluster approvals or placement policy changed"}
        }
        require(approvedGroup.size<=com.meshlit.operations.ClusterControls.get(context).state.value.pipelineWorkerLimit){"Lowered worker capacity; edit the paired workers first"}
        val observedAtElapsedMs=android.os.SystemClock.elapsedRealtime()
        val scan=withTimeoutOrNull(25_000) {
            scanPipelineOffers(approvedGroup,allowUnreachable=true) { peer ->
                runInterruptible { readWorker(peer) }
            }
        } ?: error("Approved worker checks exceeded the admission time limit")
        if(repairFrom!=null) require(scan.unreachable.any { unavailable ->
            repairFrom.workers.any { it.host==unavailable.host && it.port==unavailable.port }
        }){"No previously assigned worker was confirmed unreachable"}
        val peerOffers=preferredRoutes(scan.verified.filter { (_,node) ->
            val now = System.currentTimeMillis()
            node.workerAllowed && node.thermalStatus < 3 && node.observedAtMs in (now-30_000)..(now+5_000)
        })
        val local=offer().copy(coordinatorAllowed=true,coordinatorModelSha256=hash,workerAllowed=false)
        val plan=ClusterNegotiation.plan(peerOffers.map{it.second}+local,hash,file.length(),kvBytes=kv,blocks=metadata.blocks,coordinatorParticipates=localCpu)
        val negotiatedPeers=plan.workers.mapIndexed { index,node -> peerOffers.first{it.second.nodeId==node.nodeId}.first.copy(weight=plan.weights[index]) }
        _status.update{it.copy(coordinatorId=plan.coordinatorId,memoryBudgetBytes=plan.memoryBudgetBytes,estimatedKvBytes=plan.estimatedKvBytes,estimatedWorkerBytes=plan.estimatedWorkerBytes,plannedCoordinatorLayers=plan.coordinatorLayers,plannedWorkerLayers=if(metadata.blocks!=null)plan.weights else emptyList(),error=null)}
        log("Negotiated ${plan.workers.size} workers; capacity estimate ${plan.memoryBudgetBytes} bytes")
        PipelineLaunchAdmission(negotiatedPeers,approvedGroup,observedAtElapsedMs,plan.coordinatorLayers,metadata.blocks,groupName,hash)
    }
    suspend fun startPipeline(path:String,contextSize:Int=2048,keyCacheType:String="f16",recoverOnWorkerLoss:Boolean=false) {
        com.meshlit.operations.OperationsControl.get(context).gate.requireAllowed(com.meshlit.core.common.control.ManagedFeature.CLUSTER)
        val revision=beginLaunchIntent()
        val admission=negotiateAdmission(path,contextSize,keyCacheType)
        startNative(path,ModelRuntimeOptions(LocalModelBackend.NATIVE_LOCAL,contextSize,keyCacheType),revision,admission,recoverOnWorkerLoss=recoverOnWorkerLoss)
    }
    suspend fun startLocal(path:String,options:ModelRuntimeOptions) {
        require(options.backend==LocalModelBackend.NATIVE_LOCAL)
        startNative(path,options,beginLaunchIntent())
    }
    private suspend fun startNative(path:String,options:ModelRuntimeOptions,revision:Long,
        admission:PipelineLaunchAdmission?=null,expected:InferenceEngine?=null,recoverOnWorkerLoss:Boolean=false) {
        val paired=admission?.workers.orEmpty()
        fun requireCurrentAdmission() {
            check(revision==launchRevision){"A newer load or stop replaced this launch"}
            if(admission!=null) {
                com.meshlit.operations.OperationsControl.get(context).gate.requireAllowed(com.meshlit.core.common.control.ManagedFeature.CLUSTER)
                require(activeGroup()==admission.groupName){"Active cluster group changed"}
                admission.requireCurrent(android.os.SystemClock.elapsedRealtime(),groupPeers(),
                    com.meshlit.operations.ClusterControls.get(context).state.value.pipelineWorkerLimit,coordinatorCpuLayersAllowed())
            }
        }
        options.validate(GgufMetadata.read(File(path)).maxContext)
        val contextSize=options.contextSize
        ModelFiles.validateGguf(File(path))
        requireCurrentAdmission()
        _status.update{it.copy(starting=true,error=null)}
        try {
            val result=inference.loadExternalEngine(path,contextSize,expected) {
                lock.withLock { withContext(Dispatchers.IO) {
                    requireCurrentAdmission()
                    stopServerInternal();service()
                    try {
                        paired.forEach { bridges+=RpcTunnel.client(it.host,it.port,it.fingerprint,it.token,::log) }
                        val endpoints=bridges.map{"127.0.0.1:${it.port}"}
                        val httpPort=port();val token=randomToken()
                        keyFile=File(context.filesDir,"pipeline-api-key").apply{writeText(token);setReadable(false,false);setReadable(true,true)}
                        com.meshlit.power.PowerRepository(context).loadBlockReason()?.let{error(it)}
                        val model = if (admission == null) {
                            ModelFiles.installForSdk(File(path), localModelSlot)
                        } else null
                        val loadedPath = model?.second?.absolutePath ?: path
                        val loadedDigest = model?.first?.removePrefix("local-") ?: requireNotNull(admission).modelSha256
                        val runtimeDigest = ModelFiles.sha256(executable("server"))
                        val args=mutableListOf("-m",loadedPath,"-c","$contextSize","-t","${com.meshlit.models.AccelerationPreferences(context).effectiveThreads()}","--parallel","1",
                            "--host","127.0.0.1","--port","$httpPort","--api-key-file",keyFile!!.absolutePath,
                            "--cache-type-k",options.keyCacheType,"--cache-type-v","f16",
                            "--no-webui","--no-warmup","--fit","off","--slots","--slot-save-path",slotDirectory.absolutePath+"/")
                        args+=nativePlacementArgs(endpoints,paired.map{it.weight},admission?.coordinatorLayers ?: 0,admission?.totalLayers)
                        requireCurrentAdmission()
                        if (referenceCpu()) args.addAll(listOf("--no-repack", "--flash-attn", "off"))
                        server=launch("server",args)
                        nativeSession=NativeSession(httpPort,token,loadedPath,options,paired.isEmpty(),loadedDigest,runtimeDigest)
                        val client=OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY)
                            .callTimeout(2,java.util.concurrent.TimeUnit.SECONDS).build()
                        withTimeout(180000) {
                            while(true) {
                                ensureActive();check(running(server!!)){"Native pipeline server exited; see runtime log"}
                                val ready=runCatching {client.newCall(Request.Builder().url("http://127.0.0.1:$httpPort/health")
                                    .header("Authorization","Bearer $token").build()).execute().use{it.code==200}}.getOrDefault(false)
                                if(ready) break
                                delay(500)
                            }
                        }
                        _status.update{it.copy(coordinator=paired.isNotEmpty(),local=paired.isEmpty())}
                        val selected=RpcPipelineEngine(httpPort,token,path,if(paired.isEmpty()) "llama-native-local" else "llama-rpc-layer", loadedArtifactPath=loadedPath) {lock.withLock {stopServerInternal();stopServiceIfIdle()}}
                        val process=server!!
                        scope.launch(Dispatchers.IO) {
                            process.waitFor()
                            if(server===process) {
                                val message="Native model process stopped"
                                if(recoverOnWorkerLoss && admission!=null) {
                                    repairPlacement(path,options,revision,admission,selected)
                                } else if(inference.reportExternalFailure(selected,message) && revision==launchRevision) {
                                    _status.update{it.copy(error="$message; load the model again")}
                                }
                            }
                        }
                        selected
                    } catch(e:Throwable) {stopServerInternal();stopServiceIfIdle();throw e}
                } }
            }
            if(result is MeshlitResult.Failure) error(result.error.tag)
        } catch(cancelled:CancellationException){throw cancelled}
        catch(e:Exception){_status.update{it.copy(error=e.message)};throw e}
        finally {_status.update{it.copy(starting=false)};stopServiceIfIdle()}
    }

    private suspend fun repairPlacement(path:String,options:ModelRuntimeOptions,revision:Long,
        previous:PipelineLaunchAdmission,failedEngine:InferenceEngine) {
        val job=currentCoroutineContext().job
        val allowed=synchronized(repairState) {
            (revision==launchRevision).also { current ->
                if(current) {
                    repairJob=job
                    _status.update{it.copy(repairing=true,error=null,repairNotice=null)}
                }
            }
        }
        try {
            if(!inference.reportExternalFailure(failedEngine,"Native layer pipeline stopped") || !allowed) return
            com.meshlit.operations.OperationsControl.get(context).gate.requireAllowed(com.meshlit.core.common.control.ManagedFeature.CLUSTER)
            val admission=negotiateAdmission(path,options.contextSize,options.keyCacheType,repairFrom=previous)
            currentCoroutineContext().ensureActive()
            startNative(path,options,revision,admission,expected=failedEngine)
            synchronized(repairState) {
                if(revision==launchRevision) _status.update{it.copy(repairNotice="Cluster reloaded with ${admission.workers.size} approved workers. Send the interrupted request again when ready.")}
            }
        } catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception) {
            synchronized(repairState) {
                if(revision==launchRevision) _status.update{it.copy(repairNotice=null,error="Cluster recovery stopped: ${error.message ?: "approved workers could not be reloaded"}")}
            }
        } finally {
            synchronized(repairState) {
                if(repairJob===job) {
                    repairJob=null
                    _status.update{it.copy(repairing=false)}
                }
            }
            stopServiceIfIdle()
        }
    }
    private fun stopServerInternal() {
        val process=server
        server=null
        nativeSession=null
        process?.destroy()
        bridges.forEach { it.close() }
        bridges.clear()
        keyFile?.delete()
        keyFile=null
        _status.update { it.copy(coordinator=false,local=false) }
        check(!localModelSlot.exists() || localModelSlot.deleteRecursively()) { "Could not clear previous native model session" }
    }
    suspend fun checkpointList()=lock.withLock{withContext(Dispatchers.IO){checkpoints.list()}}
    suspend fun deleteCheckpoint(id:String)=lock.withLock{withContext(Dispatchers.IO){checkpoints.delete(id)}}
    suspend fun saveCheckpoint():NativeCheckpoint=inference.withExternalEngine("llama-native-local") {
        lock.withLock{withContext(Dispatchers.IO){
            val session=requireNotNull(nativeSession);check(session.local){"RPC/portable KV snapshots are not supported"}
            val estimate=GgufMetadata.read(File(session.path)).kvBytes(session.options.contextSize,session.options.keyCacheType)
                ?: error("Cannot budget a native KV snapshot for this architecture")
            require(estimate<=NativeCheckpointStore.MAX_BYTES){"Native KV snapshot estimate exceeds 128 MiB"}
            checkpointResources(estimate)
            val raw=File(slotDirectory,"checkpoint.bin")
            try {
                val response=slotCommand(session,"save",raw.name)
                val tokens=response["n_saved"]?.jsonPrimitive?.intOrNull ?: error("Native runtime did not confirm saved tokens")
                require(tokens in 1..session.options.contextSize && raw.length()==response["n_written"]?.jsonPrimitive?.longOrNull){"Native snapshot was not verified"}
                currentCoroutineContext().ensureActive()
                checkpoints.save(raw,session.modelDigest,session.runtimeDigest,session.options,tokens)
            } finally{check(!raw.exists() || raw.delete()){"Cannot remove unencrypted checkpoint staging"}}
        }}
    }
    suspend fun restoreCheckpoint(id:String):NativeCheckpoint=inference.withExternalEngine("llama-native-local") {
        lock.withLock{withContext(Dispatchers.IO){
            val session=requireNotNull(nativeSession);check(session.local){"RPC/portable KV restore is unavailable"}
            checkpointResources(checkpoints.list().single{it.id==id}.bytes)
            val raw=File(slotDirectory,"checkpoint.bin")
            try {
                val item=checkpoints.restore(id,raw,session.modelDigest,session.runtimeDigest,session.options)
                currentCoroutineContext().ensureActive()
                val response=slotCommand(session,"restore",raw.name)
                require(response["n_restored"]?.jsonPrimitive?.intOrNull==item.tokens && response["n_read"]?.jsonPrimitive?.longOrNull==item.bytes){"Native runtime did not confirm checkpoint restoration"}
                item
            } finally{check(!raw.exists() || raw.delete()){"Cannot remove unencrypted checkpoint staging"}}
        }}
    }
    private fun checkpointResources(bytes:Long){
        val memory=ActivityManager.MemoryInfo().also{context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)}
        require(!memory.lowMemory && memory.availMem>bytes*3+128L*1024*1024){"Insufficient free memory for bounded checkpoint encryption/restore"}
        require(slotDirectory.usableSpace>bytes*2+32L*1024*1024){"Insufficient free disk space for checkpoint staging"}
    }
    private suspend fun slotCommand(session:NativeSession,action:String,filename:String):JsonObject=coroutineScope {
        require(action in setOf("save","restore") && filename=="checkpoint.bin")
        val client=OkHttpClient.Builder().callTimeout(60,java.util.concurrent.TimeUnit.SECONDS).followRedirects(false).build()
        val call=client.newCall(Request.Builder().url("http://127.0.0.1:${session.port}/slots/0?action=$action")
            .header("Authorization","Bearer ${session.token}")
            .post(buildJsonObject{put("filename",filename)}.toString().toRequestBody("application/json".toMediaType())).build())
        val watcher=launch(Dispatchers.IO){try{awaitCancellation()}finally{call.cancel()}}
        try {call.execute().use{response ->
            require(response.code==200){"Native checkpoint operation failed (HTTP ${response.code})"}
            val source=requireNotNull(response.body).source();require(!source.request(65537)){"Native checkpoint response exceeds limit"}
            Json.parseToJsonElement(source.readUtf8()).jsonObject
        }} finally{watcher.cancel();client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
    }
    suspend fun stopPipeline(){beginLaunchIntent();inference.unloadModel();lock.withLock{stopServerInternal();stopServiceIfIdle()}}
    suspend fun stopAll(){inference.cancel();stopPipeline();stopWorker()}
    fun active()=workerTunnel!=null || worker!=null || server!=null || status.value.starting || status.value.repairing
    private fun stopServiceIfIdle()=synchronized(serviceState){
        if(!active() && serviceRequested){
            // The service checks live state and startId before stopping. A delayed
            // stop request must not destroy a newly requested model runtime.
            context.startService(Intent(context,PipelineService::class.java).setAction("stop-if-idle"))
            serviceRequested=false
        }
    }
}
