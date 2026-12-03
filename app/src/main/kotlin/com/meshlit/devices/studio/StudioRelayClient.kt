package com.meshlit.devices.studio

import android.content.Context
import com.meshlit.MeshlitApplication
import com.meshlit.core.trust.PeerCrypto
import com.meshlit.core.trust.RecoverableIdentity
import com.meshlit.peering.DeviceIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.koin.android.ext.android.get
import java.net.Socket
import java.net.URI
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.X509EncodedKeySpec
import java.util.UUID

data class StudioRelayPeer(val key: String, val node: String, val name: String)

/** The ticket is ephemeral. Do not log the invitation URI or store its ticket. */
class StudioInvitation private constructor(
    val key: String, val node: String, val ticket: String, val expiresAt: Long
) {
    val fingerprint = PeerCrypto.fingerprint(key)
    val deviceId = fingerprint.take(20)

    fun checkExpiry(now: Long = System.currentTimeMillis()) {
        require(expiresAt > now && expiresAt - now <= 120_000) { "Studio invitation expired or outside its time window." }
    }

    internal fun verifyReply(peerKey: String, hostNode: String, protocol: Any?, approved: Any?) {
        check(approved == true && protocol == 2 && hostNode == node && peerKey == key) {
            "Studio invitation identity or protocol did not match."
        }
    }

    companion object {
        fun parse(link: String, now: Long = System.currentTimeMillis()): StudioInvitation {
            require(link.length in 1..512) { "Invalid Studio invitation." }
            val uri = try { URI(link) } catch (_: java.net.URISyntaxException) {
                throw IllegalArgumentException("Invalid Studio invitation.")
            }
            require(uri.scheme == "meshlit" && uri.rawAuthority == "connect" && uri.rawPath.isEmpty() &&
                uri.rawFragment == null) { "Invalid Studio invitation address." }
            val fields = mutableMapOf<String, String>()
            for (pair in uri.rawQuery.orEmpty().split('&')) {
                val name = pair.substringBefore('=')
                require(name in setOf("v", "key", "node", "ticket", "exp") && name !in fields && '=' in pair) {
                    "Unknown or duplicate invitation field."
                }
                fields[name] = pair.substringAfter('=')
            }
            require(fields.size == 5 && fields["v"] == "2") { "Unsupported or incomplete Studio invitation." }
            val key = fields.getValue("key")
            require(key.matches(Regex("3059301306072a8648ce3d020106082a8648ce3d03010703420004[0-9a-f]{128}"))) {
                "Invalid Studio P-256 public key."
            }
            val publicKey = try {
                KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(PeerCrypto.bytes(key))) as ECPublicKey
            } catch (_: java.security.GeneralSecurityException) { throw IllegalArgumentException("Invalid Studio P-256 public key.") }
            val curve = publicKey.params.curve
            val prime = (curve.field as ECFieldFp).p
            val x = publicKey.w.affineX
            val y = publicKey.w.affineY
            require(x.signum() >= 0 && x < prime && y.signum() >= 0 && y < prime &&
                y.pow(2).mod(prime) == (x.pow(3) + curve.a * x + curve.b).mod(prime)) { "Invalid Studio P-256 point." }
            val node = fields.getValue("node")
            require(node.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))) {
                "Invalid Studio node identity."
            }
            val ticket = fields.getValue("ticket")
            require(ticket.matches(Regex("[0-9a-f]{32}"))) { "Invalid Studio ticket." }
            val expiry = fields.getValue("exp")
            require(expiry.matches(Regex("[1-9][0-9]{0,18}"))) { "Invalid Studio expiry." }
            return StudioInvitation(key, node, ticket, requireNotNull(expiry.toLongOrNull()) { "Invalid Studio expiry." })
                .also { it.checkExpiry(now) }
        }
    }
}

class StudioRelayClient(context: Context) {
    private val app = context.applicationContext as MeshlitApplication

    suspend fun localDeviceId(): String = withContext(Dispatchers.IO) {
        val identity = app.get<DeviceIdentity>().get(app.nodeIdHex)
        PeerCrypto.fingerprint(identity.publicKey).take(20)
    }

    suspend fun request(origin: String, token: String, deviceId: String, pinnedKey: String?, pair: Boolean, invitation: StudioInvitation? = null): StudioRelayPeer =
        withTimeout(80000) {
            withContext(Dispatchers.IO) {
                val identity = app.get<DeviceIdentity>().get(app.nodeIdHex)
                suspendCancellableCoroutine { continuation ->
                    val socket = Socket()
                    continuation.invokeOnCancellation { runCatching { socket.close() } }
                    val result = runCatching {
                        socket.use { studioRequest(it, identity, app.displayName, origin, token, deviceId, pinnedKey, pair, invitation) }
                    }
                    continuation.resumeWith(result)
                }
            }
        }
}

internal fun studioRequest(socket: Socket, identity: RecoverableIdentity, localName: String, origin: String,
                          token: String, deviceId: String, pinnedKey: String?, pair: Boolean, invitation: StudioInvitation? = null): StudioRelayPeer {
    require(token.isNotBlank() && token.length <= 512) { "Invalid relay credential." }
    require(deviceId.matches(Regex("[0-9a-f]{20}"))) { "Enter the 20-character Studio device ID." }
    require(pair || pinnedKey != null) { "Pair this device first." }
    if (pinnedKey != null) require(pinnedKey.matches(Regex("[0-9a-f]{182}")) &&
        PeerCrypto.fingerprint(pinnedKey).take(20) == deviceId) { "Saved identity does not match the device ID." }
    if (invitation != null) {
        require(pair && pinnedKey == invitation.key && deviceId == invitation.deviceId) { "Invitation identity mismatch." }
        invitation.checkExpiry()
    }
    val ws = StudioWebSocket(socket)
    ws.open(origin)
    fun text() = ws.read(StudioWebSocket.TEXT).toString(Charsets.UTF_8)
    check(text().matches(Regex("[0-9a-f]{64}"))) { "Unexpected Studio relay challenge." }
    val dial = JSONObject().put("op", "dial").put("id", deviceId).put("token", token)
    ws.send(StudioWebSocket.TEXT, dial.toString().toByteArray(Charsets.UTF_8))
    check(text() == "ready") { "Relay could not reach this device." }
    val request = if (pair) {
        val node = runCatching { UUID.fromString(identity.nodeId) }.getOrElse {
            UUID.nameUUIDFromBytes(("meshlit.studio.node:" + identity.nodeId).toByteArray(Charsets.UTF_8))
        }
        val name = localName.filterNot { it.isISOControl() }.trim().take(128).ifBlank { "Meshlit Android" }
        if (invitation == null) JSONObject().put("op", "pair").put("node", node.toString()).put("name", name)
        else {
            invitation.checkExpiry()
            JSONObject().put("op", "pairV2").put("ticket", invitation.ticket).put("node", node.toString()).put("name", name)
        }
    } else JSONObject().put("op", "identity")
    val (key, payload) = StudioTls(ws, studioEngine(identity, deviceId, pinnedKey)).exchange(request.toString())
    val reply = JSONObject(payload)
    check(!reply.has("error")) { "Studio declined this request. For pairing, request a fresh invitation." }
    val card = if (pair) reply else reply.getJSONObject("identity")
    val node = card.getString("node")
    check(UUID.fromString(node).toString() == node.lowercase()) { "Invalid Studio node identity." }
    if (pair) {
        if (invitation != null) {
            invitation.verifyReply(key, node, reply.opt("protocol"), reply.opt("ok"))
        } else check(reply.getBoolean("ok"))
        val name = reply.getString("name")
        check(name.isNotBlank() && name.length <= 128 && name.none { it.isISOControl() }) { "Invalid Studio device name." }
        return StudioRelayPeer(key, node, name)
    }
    check(card.getString("device") == deviceId && card.getString("contributor") == PeerCrypto.fingerprint(key) &&
        card.getString("application") == "bd.com.imon.meshlit.studio") { "Studio identity did not match the saved device." }
    return StudioRelayPeer(key, node, "")
}
