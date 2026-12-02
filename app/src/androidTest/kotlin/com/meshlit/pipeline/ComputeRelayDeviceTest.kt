package com.meshlit.pipeline

import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.core.firewall.MeshlitFirewall
import com.meshlit.core.firewall.PortRule
import com.meshlit.core.firewall.PortSpec
import com.meshlit.core.inference.pipeline.NodeOffer
import com.meshlit.core.inference.pipeline.RpcTunnel
import com.meshlit.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.File

class ComputeRelayDeviceTest {
    @Test fun approvedRouteReachesTerminalAndRevocationStopsIt() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val config = File(app.cacheDir, "relay-qualification.json")
        assumeTrue("Stage the private test worker pairing first", config.isFile)
        val target = Json.decodeFromString<PipelinePeer>(config.readText())
        check(config.delete())
        val koin = GlobalContext.get()
        val host = koin.get<PipelineHost>()
        check(!host.active())
        val savedGroup = host.activeGroup()
        val group = "route-qualification"
        check(group !in host.groups())
        val settings = koin.get<SettingsRepository>()
        val original = settings.firewallFlow.first()
        val policy = original.copy(rules=listOf(PortRule("relay-qualification", portSpec=PortSpec.Single(host.publicPort))) + original.rules)
        try {
            settings.setFirewallPolicy(policy)
            withTimeout(5000) { while(koin.get<MeshlitFirewall>().portLayer != policy) delay(25) }
            host.setActiveGroup(group)
            val peer = host.verifyAndSavePeer(target).single()
            val direct = host.assessGroup().single().offer!!
            val normalToken = host.pairingToken()
            host.startRelay(peer)
            val relayToken = host.pairingToken()
            assertNotEquals(normalToken, relayToken)
            val pin = host.fingerprint()
            val address = "127.0.0.1"
            assertTrue(runCatching { RpcTunnel.queryCapabilities(address, host.publicPort, pin, normalToken) }.isFailure)
            val relayed = Json.decodeFromString<NodeOffer>(RpcTunnel.queryCapabilities(address, host.publicPort, pin, relayToken))
            assertEquals(direct.nodeId, relayed.nodeId)
            assertEquals(direct.runtimeSha256, relayed.runtimeSha256)
            assertEquals(1, relayed.relayPath.size)
            RpcTunnel.client(address, host.publicPort, pin, relayToken).use { bridge -> probeNativeWorker(bridge.port) }
            host.removePeer(peer)
            assertFalse(host.status.value.worker)
            assertTrue(runCatching { RpcTunnel.queryCapabilities(address, host.publicPort, pin, relayToken) }.isFailure)
        } finally {
            host.stopWorker()
            host.groupPeers().filter { it.group == group }.forEach { host.removePeer(it) }
            host.setActiveGroup(savedGroup)
            settings.setFirewallPolicy(original)
        }
    }
}
