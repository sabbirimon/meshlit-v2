package com.meshlit.pipeline

import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.core.firewall.*
import com.meshlit.settings.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.File

/** The external consumer drives the session. Pairing material stays in app-private cache. */
class SdkWorkerDeviceTest {
    @Test fun serveApprovedTestConsumer() = runBlocking(Dispatchers.IO) {
        val env = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("sdkQualification")=="enabled")
        val cache = env.targetContext.cacheDir
        val receipt = File(cache,"sdk-qualification-peer.json")
        val stop = File(cache,"sdk-qualification-stop")
        val koin = GlobalContext.get()
        val host = koin.get<PipelineHost>()
        check(!host.active() && !receipt.exists() && !stop.exists())
        val settings = koin.get<SettingsRepository>()
        val old = settings.firewallFlow.first()
        val policy = old.copy(rules=listOf(PortRule("sdk-qualification",portSpec=PortSpec.Single(host.publicPort)))+old.rules)
        val down = File(cache,"sdk-qualification-downstream.json")
        val previousGroup = host.activeGroup()
        val testGroup = "sdk relay qualification"
        var target: PipelinePeer? = null
        try {
            settings.setFirewallPolicy(policy)
            withTimeout(5000) { while(koin.get<MeshlitFirewall>().portLayer != policy) delay(25) }
            if (InstrumentationRegistry.getArguments().getString("asRelay") == "yes") {
                check(testGroup !in host.groups())
                val grant = JSONObject(down.readText())
                check(down.delete())
                host.setActiveGroup(testGroup)
                val peer = PipelinePeer("127.0.0.1",grant.getInt("port"),grant.getString("fingerprint"),grant.getString("token"))
                target = host.verifyAndSavePeer(peer).single()
                host.startBestRelay()
            } else host.startWorker(allowSdkRecipe=true)
            val pending = File(cache,"sdk-qualification-peer.tmp")
            pending.writeText(JSONObject().put("fingerprint",host.fingerprint()).put("token",host.pairingToken()).toString())
            check(pending.renameTo(receipt))
            withTimeout(120000) { while(!stop.exists()) delay(25) }
        } finally {
            receipt.delete(); stop.delete()
            File(cache,"sdk-qualification-peer.tmp").delete()
            host.stopWorker()
            target?.let { host.removePeer(it) }
            host.setActiveGroup(previousGroup)
            settings.setFirewallPolicy(old)
        }
    }
}
