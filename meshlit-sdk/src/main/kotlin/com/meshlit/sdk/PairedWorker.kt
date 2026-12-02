package com.meshlit.sdk

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID

/** Synchronous API. Call over a background thread. Each invocation submits at most once. */
class PairedWorker private constructor(private val endpoint:WorkerEndpoint, val nodeId:String, val workerSha256:String) {
    companion object {
        fun pair(endpoint:WorkerEndpoint): PairedWorker {
            val offer = JSONObject(endpoint.capabilities())
            require(offer.getBoolean("workerAllowed"))
            val id = offer.getString("nodeId")
            val digest = offer.getString("runtimeSha256")
            require(id.matches(Regex("[A-Za-z0-9_-]{1,80}")) && digest.matches(Regex("[0-9a-f]{64}")))
            return PairedWorker(endpoint,id,digest)
        }
    }

    /** The callback receives the job ID once the peer has checked the request. Return false to cancel before dispatch. */
    fun weightedRelu(x:FloatArray, weights:FloatArray, budgetBytes:Long,
                     readyToRun:(UUID)->Boolean = { true }): RecipeResult {
        require(x.size in 1..256 && x.size == weights.size && x.all { it.isFinite() } && weights.all { it.isFinite() })
        require(budgetBytes in 1..16L*1024*1024)
        val id = UUID.randomUUID()
        var dispatched = false
        try {
            endpoint.open("MESHLIT_HYPERL_JOB/1").use { socket ->
                val output = DataOutputStream(socket.outputStream)
                val input = DataInputStream(socket.inputStream)
                output.writeUTF(id.toString()); output.writeUTF(nodeId); output.writeUTF(workerSha256)
                output.writeLong(budgetBytes); output.writeShort(x.size)
                for (i in x.indices) { output.writeFloat(x[i]); output.writeFloat(weights[i]) }
                output.flush()
                if (input.readUTF() != "READY") return RecipeResult.Rejected(id)
                val run = readyToRun(id)
                dispatched = run
                output.writeUTF(if (run) "RUN" else "CANCEL"); output.flush()
                return when (input.readUTF()) {
                    "CANCELLED" -> { check(!run); RecipeResult.Cancelled(id) }
                    "FAILED" -> RecipeResult.Rejected(id)
                    "COMPLETED" -> {
                        check(run)
                        val provider = input.readUTF()
                        val admitted = input.readLong()
                        check(provider.length in 1..256 && admitted in 1..budgetBytes && input.readUnsignedShort() == x.size)
                        val values = FloatArray(x.size) { input.readFloat() }
                        check(values.all { it.isFinite() })
                        RecipeResult.Completed(id, values, admitted, provider)
                    }
                    else -> throw IOException("Unrecognized provider outcome")
                }
            }
        } catch (error: IOException) {
            return if (dispatched) RecipeResult.Uncertain(id) else RecipeResult.Unavailable(id)
        } catch (error: IllegalStateException) {
            return if (dispatched) RecipeResult.Uncertain(id) else RecipeResult.Unavailable(id)
        }
    }
}

sealed class RecipeResult(val jobId:UUID) {
    class Completed(id:UUID, val values:FloatArray, val admittedBytes:Long, val provider:String):RecipeResult(id)
    class Cancelled(id:UUID):RecipeResult(id)
    class Rejected(id:UUID):RecipeResult(id)
    class Unavailable(id:UUID):RecipeResult(id)
    class Uncertain(id:UUID):RecipeResult(id)
}
