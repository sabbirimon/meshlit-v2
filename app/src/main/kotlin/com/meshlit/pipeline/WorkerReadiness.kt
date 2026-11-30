package com.meshlit.pipeline

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Read-only HELLO and DEVICE_COUNT on the installed worker's loopback RPC v5.0 socket. */
internal fun probeNativeWorker(port: Int) {
    Socket().use { socket ->
        socket.soTimeout = 500
        socket.connect(InetSocketAddress("127.0.0.1", port), 250)
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        fun exchange(command: Int, data: ByteArray, expectedSize: Int): ByteBuffer {
            val request = ByteBuffer.allocate(9 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            request.put(command.toByte()).putLong(data.size.toLong()).put(data)
            output.write(request.array())
            val length = java.lang.Long.reverseBytes(input.readLong())
            check(length == expectedSize.toLong()) { "Incompatible native worker RPC response" }
            return ByteBuffer.wrap(ByteArray(expectedSize).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        }
        val hello = exchange(14, ByteArray(24), 28)
        check(hello.get().toInt() == 5 && hello.get().toInt() == 0) { "Incompatible native worker RPC version" }
        val count = exchange(15, byteArrayOf(), 4).int
        check(count > 0) { "Native worker reports no compute devices" }
    }
}
