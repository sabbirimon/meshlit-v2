package com.meshlit.devices.studio

import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.core.trust.PeerCrypto
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Socket
import java.util.UUID

class StudioInviteInteropTest {
    @Test fun singleUseInvitationAndPinnedReconnect() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("studioFixture") == "local")
        val file = File(instrumentation.targetContext.cacheDir,"studio-invite-qualification.json")
        val fixture = JSONObject(file.readText())
        check(file.delete())
        val origin = "http://127.0.0.1:" + fixture.getInt("port")
        val access = fixture.getString("access")
        val invitation = StudioInvitation.parse(fixture.getString("link"))
        val phone = PeerCrypto.generate(UUID.randomUUID().toString())
        fun pair() = Socket().use { socket ->
            studioRequest(socket,phone,"Android qualification",origin,access,invitation.deviceId,invitation.key,true,invitation)
        }
        val paired = pair()
        assertEquals(invitation.node,paired.node)
        assertEquals(invitation.key,paired.key)
        assertTrue(paired.name.isNotBlank())
        assertThrows(IllegalStateException::class.java) { pair() }
        val known = Socket().use { socket ->
            studioRequest(socket,phone,"Android qualification",origin,access,invitation.deviceId,paired.key,false)
        }
        assertEquals(paired.key,known.key)
        assertEquals(paired.node,known.node)
    }
}
