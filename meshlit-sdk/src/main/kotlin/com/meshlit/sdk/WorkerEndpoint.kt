package com.meshlit.sdk

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Construct only from the address, complete certificate fingerprint and token approved by the operator. */
class WorkerEndpoint(val host:String, val port:Int, fingerprint:String, private val token:String) {
    init {
        require(host.isNotBlank() && host.length <= 253 && host.none { it.isWhitespace() || it in "/?#@" } && port in 1024..65535)
        require(fingerprint.matches(Regex("[0-9a-fA-F]{64}")))
        require(token.length in 32..128 && token.all { it.code in 33..126 })
    }
    private val pin = fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val tls = SSLContext.getInstance("TLS").apply {
        val verifier = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain:Array<out X509Certificate>?, type:String?) { throw CertificateException("Client verification unavailable") }
            override fun checkServerTrusted(chain:Array<out X509Certificate>?, type:String?) {
                val cert = chain?.firstOrNull() ?: throw CertificateException("Missing worker certificate")
                cert.checkValidity()
                if (!MessageDigest.isEqual(pin, MessageDigest.getInstance("SHA-256").digest(cert.encoded)))
                    throw CertificateException("Worker certificate changed")
            }
        }
        init(null, arrayOf(verifier), null)
    }
    internal fun open(protocol:String): SSLSocket {
        val socket = tls.socketFactory.createSocket() as SSLSocket
        try {
            socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            socket.soTimeout = 10_000
            socket.connect(InetSocketAddress(host, port), 5000)
            socket.startHandshake()
            DataOutputStream(socket.outputStream).apply { writeUTF(protocol); writeUTF(token); flush() }
            val input = DataInputStream(socket.inputStream)
            check(input.readUnsignedShort()==2 && input.readUnsignedByte()==79 && input.readUnsignedByte()==75) { "Pairing rejected" }
            return socket
        } catch (e:Exception) { socket.close(); throw e }
    }
    fun openRecipeSocket(durable: Boolean): SSLSocket = open(if (durable) "MESHLIT_HYPERL_JOB/2" else "MESHLIT_HYPERL_JOB/1")
    fun openComputeSocket(): SSLSocket = open("MESHLIT_LAYER_RPC/1")
    fun capabilities():String = open("MESHLIT_LAYER_CAPS/1").use { socket ->
        val input = DataInputStream(socket.inputStream)
        val size = input.readUnsignedShort()
        require(size in 2..16000)
        val bytes = ByteArray(size).also(input::readFully)
        require(bytes.all { it.toInt() in 32..126 })
        bytes.toString(Charsets.US_ASCII)
    }
}
