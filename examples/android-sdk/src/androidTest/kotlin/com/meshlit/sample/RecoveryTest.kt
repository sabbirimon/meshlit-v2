package com.meshlit.sample

import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.sdk.*
import java.io.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    @Test fun acrossWorkerSessions() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val config = File(app.cacheDir,"qa-worker.json")
        val grant = JSONObject(config.readText())
        check(config.delete())
        val endpoint = WorkerEndpoint("127.0.0.1",grant.getInt("port"),grant.getString("fingerprint"),grant.getString("token"))
        val peer = grant.getJSONObject("direct")
        val direct = WorkerEndpoint("127.0.0.1",peer.getInt("port"),peer.getString("fingerprint"),peer.getString("token"))
        assertTrue(PairedWorker.discover(listOf(endpoint,direct)).single().relayPath.isEmpty())
        val worker = PairedWorker.discover(listOf(endpoint)).single()
        assertEquals(1,worker.relayPath.size)
        val jobs = RecipeJobs(app)
        val inputs = listOf(floatArrayOf(-1f,2f,3f),floatArrayOf(2f,3f,4f))
        val phase = InstrumentationRegistry.getArguments().getString("phase")
        if (phase == "send") {
            val expected = mapOf(Recipe.ADD to floatArrayOf(1f,5f,7f),Recipe.MULTIPLY to floatArrayOf(-2f,6f,12f),
                Recipe.WEIGHTED_RELU to floatArrayOf(0f,6f,12f),Recipe.DOT to floatArrayOf(16f),
                Recipe.SUM to floatArrayOf(4f),Recipe.SQUARED_NORM to floatArrayOf(14f),
                Recipe.RELU to floatArrayOf(0f,2f,3f),Recipe.POSITIVE_SUM to floatArrayOf(5f))
            for ((recipe,values) in expected) {
                val ticket=jobs.prepare(worker)
                val result=worker.submit(ticket,recipe,inputs.take(recipe.inputs.size),1L shl 20) as RecipeResult.Completed
                assertArrayEquals(values,result.values,0f)
                jobs.forget(ticket)
            }
            val ticket=jobs.prepare(worker)
            // Drop the caller's socket after RUN. The second process gets no pairing secrets from this one.
            endpoint.openRecipeSocket(true).use { s ->
                val out=DataOutputStream(s.outputStream)
                out.writeUTF("SUBMIT");out.writeUTF(ticket.id.toString());out.writeUTF(ticket.nodeId)
                out.writeUTF(ticket.workerSha256);out.writeUTF("DOT");out.writeLong(1L shl 20);out.writeShort(3)
                inputs.forEach { v -> v.forEach(out::writeFloat) }
                out.flush()
                assertEquals("READY",DataInputStream(s.inputStream).readUTF())
                out.writeUTF("RUN");out.flush()
            }
            val deadline = android.os.SystemClock.elapsedRealtime()+12_000
            while(worker.recover(ticket) !is RecipeResult.Completed) {
                check(android.os.SystemClock.elapsedRealtime()<deadline);Thread.sleep(50)
            }
        } else {
            val ticket=jobs.pending().single()
            val unreachable = jobs.reconcile(emptyList()).single() as TicketStatus.NoRoute
            assertEquals(ticket, unreachable.ticket)
            assertTrue(jobs.reconcile(listOf(endpoint), after=ticket.id).isEmpty())
            val observed = jobs.reconcile(listOf(endpoint), limit=1).single() as TicketStatus.Observed
            assertEquals(ticket, observed.ticket)
            val done=observed.result as RecipeResult.Completed
            assertArrayEquals(floatArrayOf(16f),done.values,0f)
            val replay=worker.submit(ticket,Recipe.DOT,inputs,1L shl 20) as RecipeResult.Completed
            assertEquals(done.jobId,replay.jobId);assertEquals(done.provider,replay.provider)
            assertTrue(worker.submit(ticket,Recipe.ADD,inputs,1L shl 20) is RecipeResult.Rejected)
            jobs.forget(ticket)
            assertTrue(jobs.pending().isEmpty())
        }
    }
}
