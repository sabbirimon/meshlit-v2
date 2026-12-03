# Pair a device from General Chat

Open **+ → Models and devices → Pair a device** in native Studio. On the receiving Studio, enable nearby networking and choose **Invite a device**. Send the two-minute invitation privately. On the joining Studio choose **Join with an invitation**, review the host ID with its owner and select **Pair device**. The receiving owner then sees the requesting device's name and ID and can approve or decline. Android's Studio pairing screen uses the same invitation with its configured relay. Both clocks need to agree within the invitation's short lifetime.

After pairing, choose the peer under **Saved devices** to verify the connection, grant access to specific models or forget it. Pairing establishes identity. Each operator chooses what their device shares. The invitation contains the host's public identity, node ID, expiry and a random single-use ticket. Deliver it privately. Relay credentials remain on the devices.

## What changed

| Earlier behavior | New behavior |
| --- | --- |
| Opening the device directory briefly allowed requests from new clients. | The owner must issue an invitation or choose **Accept nearby or older clients**. Browsing, managing grants or inspecting a device leaves admission closed. |
| The legacy identity link and the mutual connection looked like the same operation. | The primary flow pins the full host key and node ID, authenticates both endpoints with the existing TLS transport and requires host approval. New legacy identity-only records are separately labelled. |
| Invitations and saved device actions shared one list with relay setup and wallet controls. | The picker groups pairing, saved devices, networking and compatibility. |
| A saved public key could be associated with a different node ID on a subsequent desktop save. | Both the key and node ID must match an existing record before an update. |
| A copied link could be presented more than once until it expired. | A v2 ticket can be claimed once. Reissuing, cancelling, stopping the host or expiration invalidates the invitation. Approval after cancellation fails. |

## Protocol and recovery

The receiving service keeps one invitation in memory. The v2 client checks its format, expiry and P-256 public key, then connects using an available transport with the entire host key pinned. The request carries the ticket inside TLS. After the receiving owner approves, the service consumes the ticket and saves the client identity. The client saves the host only after a v2 acknowledgement matches its pinned key and expected node. A v2 failure never triggers the legacy pairing method.

If an acknowledgement is lost, issue another invitation and repeat approval. Existing saved pairs can reconnect through their original pinned identity. User-approved model access, app-control permissions and SDK compute grants have their own lifecycles. An Android SDK compute pairing remains a separate protocol from Studio device pairing.

The desktop regression suite opens actual TLS sockets and exercises successful admission, wrong host key, an invalid ticket, replay, replacement, cancellation while approval is open and reconnect. Run `node --test companions/native-studio/extension/device.test.cjs` from the private checkout.

The physical Galaxy A20s paired with the Mac through a private USB-forwarded relay, rejected a reused invitation and reconnected with its saved full public key. The test simulated the desktop approval and recorded exactly one approval and one saved host identity. [Android and desktop integration receipt](evidence/2026-12-03/studio-invite-v2-samsung.json)
