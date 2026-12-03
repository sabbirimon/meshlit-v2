package com.meshlit.sdk

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID

/** Synchronous API. Call over a background thread. Each invocation submits at most once. */
class PairedWorker private constructor(internal val endpoint:WorkerEndpoint, val nodeId:String, val workerSha256:String, val protocol:Int, val relayPath:List<String>) {
    companion object {
        fun pair(endpoint:WorkerEndpoint): PairedWorker {
            val offer = JSONObject(endpoint.capabilities())
            require(offer.getBoolean("workerAllowed"))
            val id = offer.getString("nodeId")
            val digest = offer.getString("runtimeSha256")
            require(id.matches(Regex("[A-Za-z0-9_-]{1,80}")) && digest.matches(Regex("[0-9a-f]{64}")))
            val hops = offer.optJSONArray("relayPath")
            val path = (0 until (hops?.length() ?: 0)).map { hops!!.getString(it) }
            require(path.size <= 3 && (path + id).distinct().size == path.size + 1 &&
                path.all { it.matches(Regex("[A-Za-z0-9_-]{1,80}")) })
            return PairedWorker(endpoint,id,digest,offer.optInt("recipeProtocol",0),path)
        }
        /** Discover direct and relay routes through previously approved entry points. */
        fun discover(approved: List<WorkerEndpoint>): List<PairedWorker> {
            require(approved.size <= 64)
            return approved.mapNotNull {
                try {
                    pair(it)
                } catch (_: IOException) { null }
                  catch (_: org.json.JSONException) { null }
                  catch (_: IllegalArgumentException) { null }
                  catch (_: IllegalStateException) { null }
            }.filter { it.protocol >= 2 }.sortedBy { it.relayPath.size }.distinctBy { it.nodeId to it.workerSha256 }
        }
    }

    fun submit(ticket: RecipeTicket, recipe: Recipe, inputs: List<FloatArray>, budgetBytes: Long,
               readyToRun: () -> Boolean = { true }): RecipeResult =
        exchange(ticket, recipe, inputs, budgetBytes, readyToRun)

    fun recover(ticket: RecipeTicket): RecipeResult = exchange(ticket,null,emptyList(),0L) { false }

    /** The callback receives the job ID once the peer has checked the request. Return false to cancel before dispatch. */
    fun weightedRelu(x:FloatArray, weights:FloatArray, budgetBytes:Long,
                     readyToRun:(UUID)->Boolean = { true }): RecipeResult {
        require(x.size in 1..256 && x.size == weights.size && x.all { it.isFinite() } && weights.all { it.isFinite() })
        require(budgetBytes in 1..16L*1024*1024)
        val id = UUID.randomUUID()
        if (protocol >= 2) return submit(RecipeTicket(id,nodeId,workerSha256),Recipe.WEIGHTED_RELU,
            listOf(x,weights),budgetBytes) { readyToRun(id) }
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
