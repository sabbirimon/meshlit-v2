package com.meshlit.pipeline

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkerReadinessTest {
    private fun withWorker(major: Int, devices: Int, probe: (Int) -> Unit) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val worker = executor.submit {
                    listener.accept().use { connection ->
                        connection.soTimeout = 2000
                        val input = DataInputStream(connection.getInputStream())
                        val out = connection.getOutputStream()
                        val hello = ByteArray(33).also(input::readFully)
                        check(hello.contentEquals(byteArrayOf(14, 24) + ByteArray(31)))
                        out.write(byteArrayOf(28) + ByteArray(7) + byteArrayOf(major.toByte()) + ByteArray(27))
                        if (major == 5) {
                            val count = ByteArray(9).also(input::readFully)
                            check(count.contentEquals(byteArrayOf(15) + ByteArray(8)))
                            out.write(byteArrayOf(4) + ByteArray(7) + byteArrayOf(devices.toByte(), 0, 0, 0))
                        }
                    }
                }
                probe(listener.localPort)
                worker.get(3, TimeUnit.SECONDS)
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test fun requiresCompatibleWorkerAndPositiveDeviceCount() {
        withWorker(5, 1, ::probeNativeWorker)
        withWorker(4, 1) { port -> assertThrows(IllegalStateException::class.java) { probeNativeWorker(port) } }
        withWorker(5, 0) { port -> assertThrows(IllegalStateException::class.java) { probeNativeWorker(port) } }
    }
}
