package com.meshlit.pipeline

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class WorkerReadinessDeviceTest {
    @Test fun installedWorkerBecomesReadyAndStops() = runBlocking {
        val host = GlobalContext.get().get<PipelineHost>()
        check(!host.active()) { "This test requires an idle pipeline" }
        try {
            host.startWorker()
            assertTrue(host.status.value.worker)
        } finally {
            host.stopWorker()
        }
        assertFalse(host.status.value.worker)
    }
}
