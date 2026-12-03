package com.meshlit.pipeline
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meshlit.di.koinInject
import com.meshlit.models.ModelLibrary
import com.meshlit.ui.theme.ChatTokens as T
import kotlinx.coroutines.*

@Composable fun PipelinePanel() {
    val host=koinInject<PipelineHost>();val library=koinInject<ModelLibrary>()
    val status by host.status.collectAsStateWithLifecycle();val models by library.models.collectAsStateWithLifecycle()
    val context=androidx.compose.ui.platform.LocalContext.current
    var pairingAddress by remember{mutableStateOf((context.applicationContext as com.meshlit.MeshlitApplication).localIpAddress)}
    var scanned by remember{mutableStateOf<PipelinePeer?>(null)}
    var qr by remember{mutableStateOf<android.graphics.Bitmap?>(null)}
    val scope=rememberCoroutineScope();val clipboard=LocalClipboardManager.current
    var peers by remember{mutableStateOf<List<PipelinePeer>>(emptyList())}
    var assessments by remember{mutableStateOf<List<WorkerAssessment>>(emptyList())}
    var group by remember{mutableStateOf("default")};var groups by remember{mutableStateOf(listOf("default"))}
    var creatingGroup by remember{mutableStateOf(false)};var newGroup by remember{mutableStateOf("")}
    var add by remember{mutableStateOf(false)};var address by remember{mutableStateOf("")}
    var fingerprint by remember{mutableStateOf("")};var token by remember{mutableStateOf("")}
    var localPairing by remember{mutableStateOf<String?>(null)};var error by remember{mutableStateOf<String?>(null)}
    var delegated by remember{mutableStateOf(host.agentControlAllowed())}
    var allowSdkRecipe by remember { mutableStateOf(false) }
    var referenceCpu by remember { mutableStateOf(host.referenceCpu()) }
    var coordinatorCpuLayers by remember{mutableStateOf(host.coordinatorCpuLayersAllowed())}
    var recoverOnWorkerLoss by remember{mutableStateOf(false)}
    var internetWorker by remember{mutableStateOf(host.workerInternetAllowed())}
    var confirmInternet by remember{mutableStateOf(false)}
    var selected by remember{mutableStateOf("")}
    var groupLoaded by remember(host) { mutableStateOf(false) }
    var libraryLoaded by remember(library) { mutableStateOf(false) }
    var libraryError by remember(library) { mutableStateOf<String?>(null) }
    LaunchedEffect(library) {
        try {
            library.ready.await()
            libraryLoaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            libraryError = failure.message ?: "Could not read the model library."
        }
    }
    LaunchedEffect(host) {
        val (active, available, approved) = withContext(Dispatchers.IO) {
            Triple(host.activeGroup(), host.groups(), host.groupPeers())
        }
        group = active
        groups = available
        peers = approved
        groupLoaded = true
        assessments = host.assessGroup()
    }
    val placementLocked=status.coordinator || status.starting || status.repairing || status.relayTarget != null
    fun action(block:suspend()->Unit){scope.launch{try{error=null;block()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}}}
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(T.large),verticalArrangement=Arrangement.spacedBy(T.small)) {
        Text("Model layer sharing", style = MaterialTheme.typography.titleLarge)
        val clusterState = when {
            status.repairing -> "Recovering cluster"
            status.starting -> "Starting"
            status.coordinator -> "Coordinating a cluster"
            status.local -> "Running a local model"
            else -> "Idle"
        }
        Text("${android.os.Build.MODEL} · $clusterState", style = MaterialTheme.typography.titleMedium)
        Text(if (status.worker) "Worker listening on port ${host.publicPort}" else "Worker offline",
            style = MaterialTheme.typography.bodyMedium)
        if (!host.available()) Text("Native layer sharing is unavailable for this device ABI.",
            color = MaterialTheme.colorScheme.error)
        if (status.starting || status.repairing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.coordinator || status.repairing) {
            Button(onClick = { action { host.stopPipeline() } }) {
                Text(if (status.repairing) "Cancel recovery" else "Stop cluster")
            }
        }
        (error ?: status.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        status.repairNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        var workerTab by rememberSaveable { mutableStateOf(false) }
        TabRow(selectedTabIndex = if (workerTab) 1 else 0) {
            Tab(selected = !workerTab, onClick = { workerTab = false }, text = { Text("Coordinate") })
            Tab(selected = workerTab, onClick = { workerTab = true }, text = { Text("Host a worker") })
        }
        if (referenceCpu || host.profileAvailable(true)) {
            Row {
                Text("Reference CPU arithmetic", Modifier.weight(1f))
                Switch(referenceCpu, { enabled -> action { host.setReferenceCpu(enabled); referenceCpu=enabled } }, enabled=!host.active())
            }
        }
        if (workerTab) {
            if (com.meshlit.BuildConfig.BUNDLED_HYPERL && status.relayTarget==null) {
                Row {
                    Text("Allow paired clients to submit and recover HyperL recipes on this worker", Modifier.weight(1f))
                    Switch(allowSdkRecipe, { allowSdkRecipe=it }, enabled=!status.worker && !status.starting)
                }
            }
            Text(status.relayTarget?.let { "Relaying compute to $it" } ?: "Share this device’s CPU with a coordinator you approve.", style = MaterialTheme.typography.bodyMedium)
            if (!status.worker && !status.starting && !status.coordinator && peers.isNotEmpty()) {
                OutlinedButton(onClick={action{host.startBestRelay()}}) { Text("Find an approved relay destination") }
                Text("A relay connects a coordinator to one approved worker. This device can read the compute traffic. Share the new QR after starting the route.")
                peers.forEach { peer ->
                    OutlinedButton(onClick={action{host.startRelay(peer)}}) { Text("Relay to ${peer.host}:${peer.port}") }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(T.small)) {
                OutlinedButton(enabled=(status.worker || host.available()) && !status.starting,onClick={action{if(status.worker) host.stopWorker() else host.startWorker(allowSdkRecipe)}}) {
                    Text(if (status.relayTarget != null) "Stop relay" else if(status.worker) "Stop worker" else "Start worker") }
                TextButton(enabled=status.worker,onClick={action{localPairing=withContext(Dispatchers.IO){
                    LayerPairingQr.encode(PipelinePeer(pairingAddress.trim(),host.publicPort,host.fingerprint(),host.pairingToken()))
                }}}){Text("Show pairing QR")}
            }
            OutlinedTextField(pairingAddress,{pairingAddress=it.take(253)},label={Text("Worker address")},singleLine=true,modifier=Modifier.fillMaxWidth())
            Text("Allow TCP 50551 in Settings → Network rules. Share the private pairing QR only with your coordinator.",style=MaterialTheme.typography.bodySmall)
            Row {
                Text("Allow authenticated VPN / Internet coordinators",Modifier.weight(1f))
                Switch(internetWorker,{enabled->if(enabled) confirmInternet=true else action{host.setWorkerInternetAllowed(false);internetWorker=false}},enabled=!status.worker && !status.starting)
            }
            Text("Leave this off for private LAN pairing. Stop the worker before changing access.",style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=!status.worker && !status.coordinator,onClick={action{withContext(Dispatchers.IO){host.rotatePairingToken()}}}){Text("Rotate pairing token")}
        } else {
            Text("Split a model across approved CPUs. This experimental mode can increase capacity, change generated tokens and add latency.")
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Cluster group: $group",style=MaterialTheme.typography.titleSmall)
                TextButton(enabled=!placementLocked,onClick={creatingGroup=true}){Text("New group")}}
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(T.small)) {
                groups.forEach{name->FilterChip(selected=group==name,onClick={action{val updated=withContext(Dispatchers.IO){host.setActiveGroup(name)};group=name;peers=updated;assessments=host.assessGroup()}},
                    enabled=!placementLocked,label={Text(name)})}
            }
            Row {Text("Use this coordinator's CPU for model layers",Modifier.weight(1f))
                Switch(coordinatorCpuLayers,{enabled->action{host.setCoordinatorCpuLayersAllowed(enabled);coordinatorCpuLayers=enabled}},enabled=!placementLocked)}
            val minimumPeers = if (coordinatorCpuLayers) 1 else 2
            Text(if (coordinatorCpuLayers) "This phone also needs memory for its assigned layers."
                else "This phone keeps the model file and schedules work. Remote workers hold the assigned layers.",
                style = MaterialTheme.typography.bodySmall)
            if (status.coordinator && status.plannedWorkerLayers.isNotEmpty()) {
                Text("Admitted layers", style = MaterialTheme.typography.titleSmall)
                Text("Coordinator ${status.plannedCoordinatorLayers} · Workers ${status.plannedWorkerLayers.joinToString(" / ")}")
            }
            Text(if (groupLoaded) "Approved workers · ${peers.size}" else "Loading approved workers…",
                style = MaterialTheme.typography.titleMedium)
            TextButton(enabled=peers.isNotEmpty() && !status.starting && !status.repairing,onClick={action{assessments=host.assessGroup()}}){Text("Assess workers")}
            if (assessments.isNotEmpty()) Text("Risk estimates use available memory, temperature and control latency.", style = MaterialTheme.typography.bodySmall)
            if(status.coordinator && status.memoryBudgetBytes>0) Text("Negotiated memory estimate: ${com.meshlit.ui.modern.formatBytes(status.memoryBudgetBytes)}")
            if(status.coordinator && status.estimatedKvBytes>0) Text("Estimated KV: ${com.meshlit.ui.modern.formatBytes(status.estimatedKvBytes)} · allocation remains subject to native placement")
            peers.forEach { peer -> Column {
                Row {Text("${peer.host}:${peer.port}",Modifier.weight(1f))
                TextButton(onClick={action{peers=withContext(Dispatchers.IO){host.removePeer(peer)};assessments=host.assessGroup()}}){Text(if(placementLocked) "Revoke and stop cluster" else "Remove")}
                }
                assessments.firstOrNull{it.peer.host==peer.host && it.peer.port==peer.port}?.let{assessment->
                    val offer=assessment.offer
                    Text("${offer?.deviceClass ?: "Unknown device"} · ${offer?.abi ?: "Unknown ABI"} · ${offer?.backend ?: "Unknown backend"} · risk ${assessment.riskScore}/100",
                        style=MaterialTheme.typography.bodySmall)
                    if(offer!=null) Text("Available memory ${com.meshlit.ui.modern.formatBytes(offer.freeMemoryBytes)} · storage ${com.meshlit.ui.modern.formatBytes(offer.freeDiskBytes)} · worker threads ${offer.cpuThreads} · thermal ${offer.thermalStatus} · control RTT ${assessment.latencyMs} ms",
                        style=MaterialTheme.typography.bodySmall)
                    assessment.offer?.relayPath?.takeIf { it.isNotEmpty() }?.let { Text("Via " + it.joinToString(" → "), style=MaterialTheme.typography.bodySmall) }
                    Text(assessment.reason,style=MaterialTheme.typography.bodySmall)
                }
            } }
            OutlinedButton(enabled=!placementLocked,onClick={action{
                when(val scan=com.meshlit.devices.QrScanner.scan(context)){
                    is com.meshlit.devices.QrScanner.ScanResult.Success -> scanned=LayerPairingQr.decode(scan.rawValue)
                    com.meshlit.devices.QrScanner.ScanResult.Cancelled ->Unit
                    else ->error="QR scanner unavailable; use manual pairing"
                }
            }}){Text("Scan worker QR")}
            OutlinedButton(enabled=!placementLocked,onClick={add=true}){Text("Add approved worker")}
            if (!placementLocked) {
                val installed = models.filter { it.installed }
                Text("Model", style = MaterialTheme.typography.titleMedium)
                installed.forEach { model ->
                    Row(Modifier.fillMaxWidth().selectable(selected == model.path, role = Role.RadioButton,
                        onClick = { selected = model.path }).padding(vertical = T.medium),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == model.path, onClick = null)
                        Text(model.name, Modifier.padding(start = T.medium))
                    }
                }
                Row {
                    Text("Reload once if a worker drops",Modifier.weight(1f))
                    Switch(recoverOnWorkerLoss,{recoverOnWorkerLoss=it},enabled=!placementLocked)
                }
                Text("If the coordinator process stops and an assigned worker cannot be reached, try the same model on the remaining approved devices. Send any interrupted message again yourself.",style=MaterialTheme.typography.bodySmall)
                val hasModel = installed.any { it.path == selected }
                val missing = minimumPeers - peers.size
                val nextStep = when {
                    !host.available() -> null
                    libraryError != null -> libraryError
                    !libraryLoaded -> "Reading the model library…"
                    !groupLoaded -> "Reading approved workers…"
                    installed.isEmpty() -> "Install a GGUF model in the model library."
                    missing > 0 -> "Approve $missing more ${if (missing == 1) "worker" else "workers"} for this placement."
                    !hasModel -> "Select the model to load."
                    else -> null
                }
                nextStep?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Button(enabled=host.available() && missing <= 0 && hasModel,
                    onClick={action{
                        val options=models.first{it.path==selected}.runtimeOptions
                        host.startPipeline(selected,options.contextSize,options.keyCacheType,recoverOnWorkerLoss)
                    }}){Text("Negotiate and load cluster")}
            }
            HorizontalDivider()
            Row {Text("Allow agents to control the paired cluster",Modifier.weight(1f));Switch(delegated,{delegated=it;host.setAgentControlAllowed(it)})}
        }
        if (status.log.isNotEmpty()) {
            var showLog by rememberSaveable { mutableStateOf(false) }
            TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide activity" else "Show recent activity") }
            if (showLog) Text(status.log.takeLast(4).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
        }
    } }
    if(creatingGroup) AlertDialog(onDismissRequest={creatingGroup=false;newGroup=""},title={Text("New cluster group")},text={Column {
        Text("Pair workers into this group, then select it before loading a model.")
        OutlinedTextField(newGroup,{newGroup=it.take(32)},label={Text("Group name")},singleLine=true)
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(onClick={action{val selected=newGroup.trim();peers=withContext(Dispatchers.IO){host.setActiveGroup(selected)};group=selected;groups=host.groups();assessments=emptyList();creatingGroup=false;newGroup=""}}){Text("Create")}},
        dismissButton={TextButton(onClick={creatingGroup=false;newGroup=""}){Text("Cancel")}})
    if(confirmInternet) AlertDialog(onDismissRequest={confirmInternet=false},title={Text("Allow remote coordinators?")},
        text={Text("Coordinators outside the private LAN, including VPN peers, may authenticate to this worker when TCP 50551 is allowed. Only share its private pairing QR with trusted coordinators: it authorizes the experimental native RPC runtime. Certificate pinning, token authentication and port rules remain required. Stop worker disconnects active clients. This grant stays on until you turn it off.")},
        confirmButton={TextButton(onClick={action{host.setWorkerInternetAllowed(true);internetWorker=true;confirmInternet=false}}){Text("Allow authenticated coordinators")}},
        dismissButton={TextButton(onClick={confirmInternet=false}){Text("Cancel")}})
    if(add) AlertDialog(onDismissRequest={add=false;token=""},title={Text("Approve worker")},text={Column {
        Text("Keep the worker running. Enter its address, full certificate hash and private token. Compare the short check code on both devices before approval.")
        OutlinedTextField(address,{address=it},label={Text("Host address (TLS port 50551)")})
        OutlinedTextField(fingerprint,{fingerprint=it},label={Text("Certificate SHA-256")})
        OutlinedTextField(token,{token=it},label={Text("Pairing token")},visualTransformation=PasswordVisualTransformation())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(onClick={action{val candidate=PipelinePeer(address.trim(),50551,fingerprint.trim(),token.trim());peers=host.verifyAndSavePeer(candidate);groups=host.groups();assessments=host.assessGroup();add=false;token=""}}){Text("Verify and approve")}},dismissButton={TextButton(onClick={add=false;token=""}){Text("Cancel")}})
    scanned?.let{peer ->AlertDialog(onDismissRequest={scanned=null},title={Text("Approve scanned worker")},
        text={Column {Text("${peer.host}:${peer.port}\nIdentity check code: ${LayerPairingQr.identityCode(peer.fingerprint)}\nCertificate SHA-256: ${peer.fingerprint}\nCompare the code on the worker before approving. The full certificate and token are verified on connect.")
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)} }},
        confirmButton={TextButton(onClick={action{peers=host.verifyAndSavePeer(peer);groups=host.groups();assessments=host.assessGroup();scanned=null}}){Text("Verify and approve")}},
        dismissButton={TextButton(onClick={scanned=null}){Text("Cancel")}})}
    LaunchedEffect(localPairing){qr=localPairing?.let{value ->withContext(Dispatchers.Default){
        val matrix=com.google.zxing.MultiFormatWriter().encode(value,com.google.zxing.BarcodeFormat.QR_CODE,512,512)
        android.graphics.Bitmap.createBitmap(512,512,android.graphics.Bitmap.Config.ARGB_8888).apply{
            val pixels=IntArray(512*512){i ->if(matrix[i%512,i/512]) android.graphics.Color.BLACK else android.graphics.Color.WHITE};setPixels(pixels,0,512,0,0,512,512)
        }
    }}}
    localPairing?.let { pairing -> AlertDialog(onDismissRequest={localPairing=null},title={Text("Pairing details")},text={Column{qr?.let{androidx.compose.foundation.Image(it.asImageBitmap(),"Private worker pairing QR",Modifier.fillMaxWidth())};Text("Identity check code: ${LayerPairingQr.identityCode(host.fingerprint())}");Text("Compare this code on the coordinator before approval. The QR contains a private token; share only with devices you approve.")}},
        confirmButton={TextButton(onClick={clipboard.setText(AnnotatedString(pairing));localPairing=null}){Text("Copy")}},
        dismissButton={TextButton(onClick={localPairing=null}){Text("Close")}}) }
}
