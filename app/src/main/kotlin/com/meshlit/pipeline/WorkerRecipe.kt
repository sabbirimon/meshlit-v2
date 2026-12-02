package com.meshlit.pipeline

import com.meshlit.core.common.control.ManagedFeature
import com.meshlit.core.common.control.OperationGate
import com.meshlit.core.hyperl.HyperLCodec
import com.meshlit.core.hyperl.HyperLLibrary
import com.meshlit.hyperl.HyperLWorkbenchController
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.UUID

/** Fixed, bounded recipe on a socket already authenticated by the worker listener. */
internal class WorkerRecipe(private val gate: OperationGate) {
    private val controller = HyperLWorkbenchController(gate)
    private val program = HyperLCodec.json.encodeToString(HyperLLibrary.recipe("weighted_relu").program)

    fun serve(socket: Socket, identity: () -> Pair<String,String?>) {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        fun reply(value:String) { output.writeUTF(value); output.flush() }
        // Modified UTF is length-prefixed. Enforce the exact small ASCII field bounds before allocating.
        fun ascii(max:Int):String {
            val size = input.readUnsignedShort()
            require(size in 1..max)
            val bytes = ByteArray(size).also(input::readFully)
            require(bytes.all { it.toInt() in 32..126 })
            return bytes.toString(Charsets.US_ASCII)
        }
        try {
            UUID.fromString(ascii(36))
            val approved = ascii(80) to ascii(64)
            require(identity() == approved)
            val budget = input.readLong()
            val count = input.readUnsignedShort()
            require(budget in 1..16L*1024*1024 && count in 1..256)
            val x = FloatArray(count)
            val w = FloatArray(count)
            for (i in x.indices) {
                x[i]=input.readFloat(); w[i]=input.readFloat()
                require(x[i].isFinite() && w[i].isFinite())
            }
            gate.requireAllowed(ManagedFeature.CLUSTER)
            gate.requireAllowed(ManagedFeature.HYPERL)
            reply("READY")
            when (ascii(6)) {
                "CANCEL" -> { reply("CANCELLED"); return }
                "RUN" -> Unit
                else -> error("Unknown recipe action")
            }
            check(identity() == approved && !socket.isClosed)
            val values = HyperLCodec.json.encodeToString(mapOf("x" to x, "w" to w))
            val result = runBlocking { gate.run(ManagedFeature.CLUSTER) { controller.execute(program,values,budget) } }
            require(result.values.size == count && result.values.all { it.isFinite() })
            output.writeUTF("COMPLETED")
            output.writeUTF(result.backend); output.writeLong(result.plan.estimatedBytes)
            output.writeShort(count); result.values.forEach(output::writeFloat); output.flush()
        } catch (e: java.io.IOException) {
            throw e
        } catch (e: Exception) {
            reply("FAILED")
        }
    }
}
