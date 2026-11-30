package com.meshlit.qualification

import android.net.TrafficStats
import android.os.Process
import android.util.Log
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.core.common.MeshlitResult
import com.meshlit.core.inference.InferenceCoordinator
import com.meshlit.core.inference.InferenceRequest
import com.meshlit.models.ModelLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class ShippingNetworkTest {
    @Test fun generateWithBundledModel(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("networkAudit") == "1")
        fun mark(phase: String) {
            val uid = Process.myUid()
            Log.i("MeshlitNetworkQA", "phase=$phase uid=$uid rx=${TrafficStats.getUidRxBytes(uid)} tx=${TrafficStats.getUidTxBytes(uid)}")
        }
        val library = GlobalContext.get().get<ModelLibrary>()
        val engine = GlobalContext.get().get<InferenceCoordinator>()
        val original = ProxySelector.getDefault()
        // Record only destination authorities requested through the platform proxy selector.
        // Delegate the actual route and failure processing to Android.
        if (original != null) ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                Log.i("MeshlitNetworkQA", "destination=${uri.scheme}://${uri.host} port=${uri.port}")
                return original.select(uri)
            }
            override fun connectFailed(uri: URI, address: SocketAddress, error: IOException) {
                original.connectFailed(uri, address, error)
            }
        })
        try { withTimeout(300000) {
            mark("load")
            library.ready.await()
            val model = library.models.value.single { it.bundled && it.installed }
            library.load(model.id)
            try {
                mark("generate")
                val text = StringBuilder()
                val result = engine.infer(InferenceRequest("Say hello.", maxTokens = 8,
                    temperature = 0f, seed = 42, onToken = { text.append(it) }))
                assertTrue("Bundled model failed to generate", result is MeshlitResult.Success && text.isNotBlank())
                Log.i("MeshlitNetworkQA", "provider=${engine.engineTag} model=${model.sha256} outputChars=${text.length}")
                Unit
            } finally {
                engine.unloadModel()
                mark("unloaded")
            }
        } } finally { ProxySelector.setDefault(original) }
    }
}
