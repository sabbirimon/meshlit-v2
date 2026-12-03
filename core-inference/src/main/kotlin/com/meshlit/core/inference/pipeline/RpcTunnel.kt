package com.meshlit.core.inference.pipeline

import com.meshlit.sdk.WorkerEndpoint
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import javax.net.ssl.*

/** Native GGML RPC stays on loopback. This transport encrypts peer traffic,
 * pins the approved certificate and authenticates clients before forwarding.
 * It is not a sandbox for the upstream experimental RPC interpreter. */
class RpcTunnel private constructor(
    private val listener: ServerSocket,
    private val connect: (String) -> Socket,
    private val authenticate: (Socket) -> String,
    private val onError: (String) -> Unit,
) : Closeable {
    val port get()=listener.localPort
    private val executor=Executors.newFixedThreadPool(12)
    private val sockets=ConcurrentHashMap.newKeySet<Socket>()
    private val limit=Semaphore(4)
    @Volatile private var closed=false
    init {
        executor.submit {
            while(!closed) {
                val incoming=try {listener.accept()} catch(e:Exception) { break }
                if(!limit.tryAcquire()) {incoming.close();continue}
                sockets.add(incoming)
                executor.submit {
                    var remote:Socket?=null
                    try {
                        incoming.soTimeout=10000
                        val protocol = authenticate(incoming)
                        remote=connect(protocol);sockets.add(remote)
                        incoming.soTimeout=120000;remote.soTimeout=120000
                        val target=remote
                        val reverse=executor.submit {
                            try {target.getInputStream().copyTo(incoming.getOutputStream(),64*1024)}
                            finally {runCatching{incoming.close()};runCatching{target.close()}}
                        }
                        try {incoming.getInputStream().copyTo(target.getOutputStream(),64*1024)}
                        finally {runCatching{incoming.close()};runCatching{target.close()};reverse.cancel(true)}
                    } catch(e:Exception) {if(!closed && e !is CapabilityComplete) onError(if(e is IllegalArgumentException && e.message=="Network policy denied") "RPC channel denied by listener firewall" else if(e is SSLHandshakeException) "RPC TLS handshake failed: ${e.message?.take(250)}" else "RPC channel closed: ${e.javaClass.simpleName}")}
                    finally {
                        sockets.remove(incoming);runCatching{incoming.close()}
                        remote?.let {sockets.remove(it);runCatching{it.close()}}
                        limit.release()
                    }
                }
            }
        }
    }
    override fun close() {
        closed=true;runCatching{listener.close()};sockets.forEach{runCatching{it.close()}};sockets.clear();executor.shutdownNow()
    }
    companion object {
        private const val MAGIC="MESHLIT_LAYER_RPC/1"
        private const val JOB="MESHLIT_HYPERL_JOB/1"
        private const val JOB2="MESHLIT_HYPERL_JOB/2"
        private const val CAPS="MESHLIT_LAYER_CAPS/1"
        private class CapabilityComplete: Exception()
        fun fingerprint(cert:X509Certificate):String=MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString(""){"%02x".format(it)}
        fun server(context:SSLContext, publicPort:Int, nativePort:Int,token:String,onError:(String)->Unit={},capabilities:()->String={"{}"},networkAllowed:(String)->Boolean={true},authenticateBeforeNetworkCheck:Boolean=false):RpcTunnel {
            require(nativePort in 1024..65535 && publicPort != nativePort)
            return listen(context, publicPort, token, onError, capabilities, networkAllowed, authenticateBeforeNetworkCheck) {
                Socket().apply { connect(java.net.InetSocketAddress("127.0.0.1", nativePort), 5000) }
            }
        }

        fun recipeWorker(context: SSLContext, publicPort: Int, nativePort: Int, token: String,
                         capabilities: () -> String, networkAllowed: (String) -> Boolean,
                         authenticateFirst: Boolean, onError: (String) -> Unit,
                         jobV2: ((Socket) -> Unit)? = null, job: (Socket) -> Unit): RpcTunnel {
            require(nativePort in 1024..65535 && publicPort != nativePort)
            return listen(context, publicPort, token, onError, capabilities, networkAllowed, authenticateFirst, job, jobV2) {
                Socket().apply { connect(java.net.InetSocketAddress("127.0.0.1",nativePort),5000) }
            }
        }

        /** One operator-selected peer. Incoming clients cannot choose the onward address or key. */
        fun relay(context: SSLContext, publicPort: Int, token: String, host: String, port: Int,
                  fingerprint: String, downstreamToken: String, capabilities: () -> String,
                  networkAllowed: (String) -> Boolean, onError: (String) -> Unit, allowJobs: Boolean = false): RpcTunnel {
            val downstream = WorkerEndpoint(host, port, fingerprint, downstreamToken)
            validateToken(downstreamToken)
            require(host.isNotBlank() && host.length <= 253 && port in 1024..65535)
            return listen(context, publicPort, token, onError, capabilities, networkAllowed, false, relayJobs=allowJobs) { protocol ->
                capabilities() // Recheck the approved terminal identity before each forwarding connection.
                if (protocol == JOB || protocol == JOB2) downstream.openRecipeSocket(protocol == JOB2) else downstream.openComputeSocket()
            }
        }

        private fun listen(context: SSLContext, publicPort: Int, token: String, onError: (String) -> Unit,
                           capabilities: () -> String, networkAllowed: (String) -> Boolean,
                           authenticateBeforeNetworkCheck: Boolean, job: ((Socket) -> Unit)? = null, jobV2: ((Socket) -> Unit)? = null, relayJobs: Boolean = false, connect: (String) -> Socket): RpcTunnel {
            validateToken(token)
            require(publicPort in 1024..65535)
            val listener=context.serverSocketFactory.createServerSocket(publicPort,4) as SSLServerSocket
            listener.enabledProtocols=listener.supportedProtocols.filter {it in setOf("TLSv1.2","TLSv1.3")}.toTypedArray()
            return RpcTunnel(listener,connect=connect,
                authenticate={incoming ->
                    val remoteAddress=incoming.inetAddress.hostAddress ?: ""
                    // Opt-in WAN listeners authenticate before applying the paired
                    // trust tier. Neither native forwarding nor capabilities may
                    // be reached until BOTH authentication and policy succeed.
                    if(!authenticateBeforeNetworkCheck) require(networkAllowed(remoteAddress)){"Network policy denied"}
                    (incoming as SSLSocket).startHandshake()
                    val input=DataInputStream(incoming.inputStream)
                    val protocol=readBounded(input)
                    require(protocol==MAGIC || protocol==CAPS || (protocol==JOB && (job!=null || relayJobs)) || (protocol==JOB2 && (jobV2!=null || relayJobs))) {"Protocol mismatch"}
                    require(MessageDigest.isEqual(readBounded(input).toByteArray(),token.toByteArray())) {"Peer authentication rejected"}
                    require(networkAllowed(remoteAddress)){"Network policy denied"}
                    DataOutputStream(incoming.outputStream).apply {
                        writeUTF("OK")
                        if(protocol==CAPS) {val body=capabilities();require(body.toByteArray().size<=16000);writeUTF(body)}
                        flush()
                    }
                    val handler = when(protocol) { JOB -> job; JOB2 -> jobV2; else -> null }
                    if (handler != null) {
                        handler(incoming)
                        throw CapabilityComplete()
                    }
                    if(protocol==CAPS) throw CapabilityComplete()
                    protocol
                },onError=onError)
        }
        fun client(host:String,port:Int,certificateSha256:String,token:String,onError:(String)->Unit={}):RpcTunnel {
            require(host.isNotBlank() && host.length<=253 && host.none {it.isWhitespace()} && port in 1024..65535)
            require(certificateSha256.matches(Regex("[a-fA-F0-9]{64}"))) {"Approve the worker certificate fingerprint first"}
            validateToken(token)
            val endpoint=WorkerEndpoint(host,port,certificateSha256,token)
            val listener=ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))
            return RpcTunnel(listener, connect={endpoint.openComputeSocket()}, authenticate={ MAGIC }, onError=onError)
        }

        fun queryCapabilities(host:String,port:Int,certificateSha256:String,token:String):String =
            WorkerEndpoint(host,port,certificateSha256,token).capabilities()

        private fun validateToken(token:String) {require(token.length in 32..128 && token.all {it.code in 33..126}) {"Invalid pairing token"}}
        private fun readBounded(input:DataInputStream):String {
            val size=input.readUnsignedShort();require(size in 1..256){"Invalid authentication frame"}
            val bytes=ByteArray(size);input.readFully(bytes)
            require(bytes.all {it.toInt() in 32..126}) {"Invalid authentication encoding"}
            return bytes.toString(Charsets.US_ASCII)
        }
    }
}
