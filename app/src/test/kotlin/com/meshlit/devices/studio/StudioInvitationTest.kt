package com.meshlit.devices.studio

import com.meshlit.core.trust.PeerCrypto
import org.junit.Assert.*
import org.junit.Test
import java.net.Socket

class StudioInvitationTest {
    private val now = 1_799_000_000_000L
    private val node = "39a6cf74-b833-45af-885e-c23f7672c9ad"
    private val identity = PeerCrypto.generate(node)
    private val link = "meshlit://connect?v=2&key=${identity.publicKey}&node=$node&ticket=${"01".repeat(16)}&exp=${now+120_000}"

    @Test fun verifiesIdentityAndExpiryAndRejectsNoncanonicalInvitations() {
        val invite = StudioInvitation.parse(link,now)
        assertEquals(node,invite.node)
        assertEquals(PeerCrypto.fingerprint(identity.publicKey).take(20),invite.deviceId)
        assertThrows(IllegalArgumentException::class.java) { invite.checkExpiry(now+120_000) }
        listOf(link+"&v=2", link+"&origin=https://example.org", link.replace("&v=2","")+"&token=x",
            link.replace("v=2&",""), link.replace("v=2","v=1"), link+"#",
            link.replace("connect?", "connect/path?"), link.replace("connect?", "host@connect?"),
            link.replace(node,node.uppercase()), link.replace("01".repeat(16),"00"), link.replace("ticket=","Ticket="),
            link.replace(identity.publicKey,identity.publicKey.uppercase()),
            link.replace(identity.publicKey,identity.publicKey.take(54) + "0".repeat(128)),
            link.replace("exp=${now+120_000}","exp=${now+120_001}"), link.replace("exp=${now+120_000}","exp=$now")
        ).forEach { invalid -> assertThrows(IllegalArgumentException::class.java) { StudioInvitation.parse(invalid,now) } }
    }

    @Test fun rejectsDowngradeAndMismatchedHostNode() {
        val invite = StudioInvitation.parse(link, now)
        invite.verifyReply(invite.key, invite.node, 2, true)
        listOf(1, "2", null).forEach { version ->
            assertThrows(IllegalStateException::class.java) { invite.verifyReply(invite.key, invite.node, version, true) }
        }
        assertThrows(IllegalStateException::class.java) { invite.verifyReply(invite.key, node.reversed(), 2, true) }
        assertThrows(IllegalStateException::class.java) { invite.verifyReply("bad", invite.node, 2, true) }
        assertThrows(IllegalStateException::class.java) { invite.verifyReply(invite.key, invite.node, 2, "true") }
    }

    @Test fun refusesWrongFullPinBeforeOpeningTransport() {
        val invite = StudioInvitation.parse(link,now)
        Socket().use { socket ->
            assertThrows(IllegalArgumentException::class.java) {
                studioRequest(socket,identity,"Phone","http://127.0.0.1","token",invite.deviceId,null,true,invite)
            }
            assertFalse(socket.isConnected)
        }
    }
}
