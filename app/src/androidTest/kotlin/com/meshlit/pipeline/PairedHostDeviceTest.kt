package com.meshlit.pipeline

import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.core.inference.InferenceCoordinator
import com.meshlit.core.inference.InferenceRequest
import com.meshlit.core.common.MeshlitResult
import com.meshlit.models.ModelLibrary
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class PairedHostDeviceTest {
    @Test fun approvedHostAdmissionAndRevocation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = File(context.cacheDir, "paired-host-test.json")
        assumeTrue(config.isFile)
        val selected = Json.decodeFromString<List<PipelinePeer>>(config.readText())
        require(selected.size in 1..2)
        val host = GlobalContext.get().get<PipelineHost>()
        val library = GlobalContext.get().get<ModelLibrary>()
        val inference = GlobalContext.get().get<InferenceCoordinator>()
        check(!host.active() && selected.none { peer -> host.peers().any { it.host == peer.host && it.port == peer.port } })
        val originalGroup = host.activeGroup()
        val localCpu = host.coordinatorCpuLayersAllowed()
        val group = "qualification-usb"
        check(group !in host.groups())
        try {
            host.setActiveGroup(group)
            host.setCoordinatorCpuLayersAllowed(selected.size == 1)
            selected.forEach { host.verifyAndSavePeer(it) }
            val paired = host.groupPeers()
            assertEquals(selected.size, paired.size)
            host.assessGroup().forEach { assessment ->
                val offer = requireNotNull(assessment.offer)
                assertNotNull(offer.runtimeSha256)
                println("MESHLIT_PAIR peerMemory=${offer.freeMemoryBytes} sampleAgeMs=${offer.sampleAgeMs} digest=${offer.runtimeSha256}")
            }
            withTimeout(300000) {
                library.ready.await()
                val model = library.models.value.single { it.bundled && it.installed }
                host.startPipeline(model.path, 256, "q8_0")
                assertTrue(host.status.value.coordinator)
                val result = inference.infer(InferenceRequest("Say hello.",maxTokens=8,temperature=0f,seed=42,onToken={}))
                assertTrue(result is MeshlitResult.Success && result.value.finalText.isNotBlank())
                val firstToken = CompletableDeferred<Unit>()
                val active = async {
                    inference.infer(InferenceRequest("Count to a hundred.",maxTokens=128,temperature=0f,
                        seed=42,onToken={ firstToken.complete(Unit) }))
                }
                firstToken.await()
                assertTrue(active.isActive)
                host.removePeer(paired.first())
                val outcome = try { active.await() } catch (_: kotlinx.coroutines.CancellationException) { null }
                assertFalse("Revoked generation reported success", outcome is MeshlitResult.Success)
                assertFalse(host.status.value.coordinator)
                assertNull(inference.loadedModel())
                assertFalse(paired.first() in host.groupPeers())
            }
        } finally {
            host.stopPipeline()
            host.groupPeers().filter { existing -> selected.any { it.host == existing.host && it.port == existing.port } }.forEach { host.removePeer(it) }
            host.setActiveGroup(originalGroup)
            host.setCoordinatorCpuLayersAllowed(localCpu)
        }
    }
}
