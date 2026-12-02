package com.meshlit.sample

import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.sdk.*
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConsumerTest {
    @Test fun realWorkerOutcomes() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File(cache,"qa-worker.json")
        val config = JSONObject(file.readText())
        check(file.delete())
        val endpoint = WorkerEndpoint("127.0.0.1",config.getInt("port"),config.getString("fingerprint"),config.getString("token"))
        val worker = PairedWorker.pair(endpoint)
        val x = floatArrayOf(-1f,2f,3f); val w = floatArrayOf(2f,3f,4f)
        val ready = mutableListOf<java.util.UUID>()
        val result = worker.weightedRelu(x,w,1L shl 20) { ready.add(it); true } as RecipeResult.Completed
        assertEquals(listOf(result.jobId),ready)
        assertArrayEquals(floatArrayOf(0f,6f,12f),result.values,0f)
        assertTrue(result.provider.contains("SHA-256")); assertTrue(result.admittedBytes > 0)
        assertTrue(worker.weightedRelu(x,w,1L shl 20) { false } is RecipeResult.Cancelled)
        assertTrue(worker.weightedRelu(x,w,1024) is RecipeResult.Rejected)
        val interrupted = worker.weightedRelu(x,w,1L shl 20) {
            File(cache,"ready-to-interrupt").writeText("ready")
            val until = android.os.SystemClock.elapsedRealtime()+8000
            while(!File(cache,"interrupted").exists() && android.os.SystemClock.elapsedRealtime()<until) Thread.sleep(20)
            check(File(cache,"interrupted").delete()); true
        }
        assertTrue(interrupted is RecipeResult.Uncertain)
        File(cache,"sdk-qualified-result.json").writeText(JSONObject()
            .put("jobId", result.jobId.toString()).put("workerNode", worker.nodeId)
            .put("workerSha256", worker.workerSha256).put("provider",result.provider)
            .put("admittedBytes",result.admittedBytes)
            .put("values",org.json.JSONArray(result.values.map { it.toDouble() })).toString())
        println("SDK outcomes completed, cancelled, rejected, uncertain. Provider ${result.provider}. Admitted ${result.admittedBytes}.")
    }
}
