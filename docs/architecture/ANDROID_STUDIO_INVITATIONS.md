# Pair a Studio desktop from Android

In Meshlit, open **Devices → Pair Studio desktop** or choose **Pair with Studio** from the chat composer’s + menu. On the desktop, create a single-use invitation from Devices. Enter the relay credential separately on Android and paste the invitation into **Single-use Studio invitation**. Choose **Review invitation**, compare its node and full SHA-256 fingerprint with the desktop, then confirm the identity. The host operator approves the request separately. Both clocks must agree within the invitation’s two-minute window.

Android routes to the approved Studio relay and pins the full P-256 public key from the invitation inside its mutually authenticated TLS session. A successful protocol 2 response must return the invited node. The phone saves the desktop identity in encrypted storage. It discards the single-use ticket. Tool permissions, model hosting and model access use separate settings.

**Verify connection** checks a saved desktop using its existing full pin. **Use legacy device ID** explicitly starts the earlier ID-only flow. A failed version 2 invitation stays failed. Ask the desktop for a fresh invitation if it expires, is cancelled, or has already been used.

The qualification script runs the production Studio server and relay on the Mac loopback interface and forwards only the relay through USB. It uses ephemeral identities and a synthetic operator approval, then verifies one saved host-side pin, replay rejection and an identity reconnect. Install the current V2 debug app and its matching Android test APK first. Run `npm ci --prefix companions/studio-relay` and then `node scripts/qualify-studio-android-pairing.cjs DEVICE /path/to/receipt.json`.

The Android V2 compiled client also completed an independent JVM wire check against the desktop service. The host recorded one approval, rejected reuse of the ticket, and accepted a reconnect with the retained full pin. [JVM wire qualification](evidence/2026-12-03/studio-invite-v2-jvm.json)

On December 3, 2026 the Samsung Galaxy A20s V2 debug APK completed the same invitation, replay and reconnect flow against Studio on the Mac through private USB forwarding. The receipt includes the two local APK digests. [Physical Android qualification](evidence/2026-12-03/studio-invite-v2-samsung.json)
