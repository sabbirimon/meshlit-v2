package com.meshlit.sdk

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID

enum class Recipe(val inputs: List<String>, val scalar: Boolean = false) {
    WEIGHTED_RELU(listOf("x","w")), MULTIPLY(listOf("x","w")), ADD(listOf("x","y")),
    RELU(listOf("x")), SUM(listOf("x"),true), DOT(listOf("x","w"),true),
    POSITIVE_SUM(listOf("x"),true), SQUARED_NORM(listOf("x"),true)
}

data class RecipeTicket(val id: UUID, val nodeId: String, val workerSha256: String)

/** A snapshot of a durable ticket through currently approved routes. */
sealed class TicketStatus {
    abstract val ticket: RecipeTicket
    data class NoRoute(override val ticket: RecipeTicket) : TicketStatus()
    data class Observed(override val ticket: RecipeTicket, val result: RecipeResult) : TicketStatus()
}

/** Persist before submission. Call forget only after the application has consumed the outcome. */
class RecipeJobs(context: Context) {
    private val records = context.applicationContext.getSharedPreferences("meshlit-recipe-tickets", Context.MODE_PRIVATE)
    fun prepare(worker: PairedWorker): RecipeTicket = synchronized(RecipeJobs::class.java) {
        require(worker.protocol >= 2 && records.all.size < 4096)
        val ticket = RecipeTicket(UUID.randomUUID(), worker.nodeId, worker.workerSha256)
        check(records.edit().putString(ticket.id.toString(), ticket.nodeId + ":" + ticket.workerSha256).commit())
        ticket
    }
    fun pending(): List<RecipeTicket> = records.all.map { (key, value) ->
        val (node, digest) = (value as String).split(':')
        RecipeTicket(UUID.fromString(key), node, digest)
    }
    /** Discover once for the requested page and look up receipts without dispatching any work.
     *  Pass a previous page's final ticket ID as after to continue in stable ID order.
     *  Keep each ticket until its outcome has been recorded by the calling application.
     */
    fun reconcile(approved: List<WorkerEndpoint>, limit: Int = 16, after: UUID? = null): List<TicketStatus> {
        require(limit in 1..64)
        val cursor = after?.toString()
        val tickets = pending().sortedBy { it.id.toString() }
            .filter { cursor == null || it.id.toString() > cursor }.take(limit)
        if (tickets.isEmpty()) return emptyList()
        val routes = PairedWorker.discover(approved).associateBy { it.nodeId to it.workerSha256 }
        return tickets.map { ticket ->
            val worker = routes[ticket.nodeId to ticket.workerSha256]
            if (worker == null) TicketStatus.NoRoute(ticket)
            else TicketStatus.Observed(ticket, worker.recover(ticket))
        }
    }
    fun forget(ticket: RecipeTicket) { check(records.edit().remove(ticket.id.toString()).commit()) }
}

internal fun PairedWorker.exchange(ticket: RecipeTicket, recipe: Recipe?, vectors: List<FloatArray>,
                                   budget: Long, ready: () -> Boolean): RecipeResult {
    require(protocol >= 2 && ticket.nodeId == nodeId && ticket.workerSha256 == workerSha256)
    val count = vectors.firstOrNull()?.size ?: 0
    if (recipe != null) {
        require(budget in 1..(16L shl 20) && count in 1..256 && vectors.size == recipe.inputs.size)
        require(vectors.all { it.size == count && it.all(Float::isFinite) })
    }
    var dispatched = false
    try {
        endpoint.openRecipeSocket(true).use { socket ->
            val out = DataOutputStream(socket.outputStream)
            val input = DataInputStream(socket.inputStream)
            out.writeUTF(if (recipe == null) "LOOKUP" else "SUBMIT")
            out.writeUTF(ticket.id.toString())
            out.writeUTF(nodeId)
            out.writeUTF(workerSha256)
            if (recipe != null) {
                out.writeUTF(recipe.name)
                out.writeLong(budget)
                out.writeShort(count)
                vectors.forEach { v -> v.forEach(out::writeFloat) }
                out.flush()
                if (input.readUTF() != "READY") return RecipeResult.Rejected(ticket.id)
                dispatched = ready()
                out.writeUTF(if (dispatched) "RUN" else "CANCEL")
            }
            out.flush()
            return when (input.readUTF()) {
                "COMPLETED" -> {
                    val provider = input.readUTF()
                    val admitted = input.readLong()
                    val size = input.readUnsignedShort()
                    check(provider.length in 1..256 && admitted in 1..(if (recipe == null) 16L shl 20 else budget))
                    check(size in 1..256 && (recipe == null || size == if(recipe.scalar) 1 else count))
                    val values = FloatArray(size) { input.readFloat() }
                    check(values.all(Float::isFinite))
                    RecipeResult.Completed(ticket.id,values,admitted,provider)
                }
                "FAILED", "CONFLICT" -> RecipeResult.Rejected(ticket.id)
                "CANCELLED" -> RecipeResult.Cancelled(ticket.id)
                else -> RecipeResult.Uncertain(ticket.id)
            }
        }
    } catch (e: IOException) {
        return if (dispatched || recipe == null) RecipeResult.Uncertain(ticket.id) else RecipeResult.Unavailable(ticket.id)
    } catch (e: IllegalStateException) {
        return if (dispatched || recipe == null) RecipeResult.Uncertain(ticket.id) else RecipeResult.Unavailable(ticket.id)
    }
}
