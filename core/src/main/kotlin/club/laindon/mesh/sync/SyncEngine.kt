package club.laindon.mesh.sync

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.transport.Transport
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * The sync exchange from the hand-off doc, driven off whatever [Transport] is connected.
 *
 * Both sides run exactly the same script, because in a cluster there is no client and no server:
 *
 *   1. hello  - "I am mailbox X, here are my keys, signed." Keys are self-proving: the mailbox ID
 *               is the hash of them, so a stranger's address can be checked without a directory.
 *   2. have   - the ids we already hold, so nothing is sent twice.
 *   3. rec    - one record per frame, anything the peer is missing and should have.
 *   4. done   - nothing more from this side. When both sides are done, hang up so the radio
 *               goes quiet and the next peer gets a turn.
 *
 * Every step is safe to repeat, arrive late or arrive out of order. A dropped link mid-exchange
 * costs nothing: whatever arrived is kept, and the rest comes next time.
 */
class SyncEngine(
    private val mailbox: Mailbox,
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val onEvent: (String) -> Unit = {},
) : Transport.Listener {

    private val sessions = ConcurrentHashMap<String, Session>()

    private class Session(val peer: Transport.Peer) {
        val lock = Mutex()
        val nonce: ByteArray = CryptoBox.randomBytes(16)
        var peerMailbox: String? = null
        var peerIsHub: Boolean = peer.isHub
        var sentRecords = false
        var localDone = false
        var remoteDone = false
        var accepted = 0
        var pushed = 0
    }

    // ---- Transport.Listener --------------------------------------------

    override fun onPeerConnected(peer: Transport.Peer) {
        val session = Session(peer)
        sessions[peer.id] = session
        onEvent("Connected to " + peer.shortCode.ifBlank { peer.id })

        val me = mailbox.me
        transport.send(
            peer.id,
            Wire.hello(
                mailbox = me.mailboxId,
                signPublic = me.signPublic,
                boxPublic = me.boxPublic,
                isHub = iAmHub,
                nonce = session.nonce,
                sig = me.sign(Wire.helloBytes(me.mailboxId, session.nonce)),
            ),
        )

        // A peer that stops halfway through, or whose hello we rejected, must not hold the link
        // open: the radio should be free for the next phone.
        scope.launch {
            delay(SESSION_TIMEOUT_MS)
            if (sessions.remove(peer.id) != null) {
                onEvent("Gave up on " + peer.shortCode + " after " + (SESSION_TIMEOUT_MS / 1000) + "s")
                transport.disconnect(peer.id)
            }
        }
    }

    override fun onPeerLost(peerId: String) {
        sessions.remove(peerId)?.let {
            onEvent("Link to " + it.peer.shortCode + " dropped: " + it.accepted + " in, " + it.pushed + " out")
        }
    }

    override fun onFrame(peerId: String, frame: ByteArray) {
        val session = sessions[peerId] ?: return
        val json = Wire.parse(frame) ?: return
        scope.launch {
            session.lock.withLock {
                try {
                    handle(session, json)
                } catch (e: Exception) {
                    MeshLog.w(TAG, "frame from " + peerId + " failed", e)
                }
            }
        }
    }

    override fun onStatus(message: String) = onEvent(message)

    /** Set by the service so hub phones hand out courier loads and announce themselves as hubs. */
    var iAmHub: Boolean = false

    // ---- the exchange ---------------------------------------------------

    private suspend fun handle(s: Session, json: JSONObject) {
        when (json.optString("t")) {
            Wire.T_HELLO -> onHello(s, json)
            Wire.T_HAVE -> onHave(s, json)
            Wire.T_REC -> onRecord(s, json)
            Wire.T_DONE -> {
                s.remoteDone = true
                closeIfFinished(s)
            }
        }
    }

    private suspend fun onHello(s: Session, json: JSONObject) {
        if (json.optString("p") != Wire.PROTOCOL) {
            onEvent("Peer speaks a different protocol version")
            transport.disconnect(s.peer.id)
            return
        }
        val claimed = json.optString("mailbox")
        val signPk = runCatching { CryptoBox.unb64(json.getString("signPk")) }.getOrNull()
        val boxPk = runCatching { CryptoBox.unb64(json.getString("boxPk")) }.getOrNull()
        val nonce = runCatching { CryptoBox.unb64(json.getString("nonce")) }.getOrNull()
        val sig = runCatching { CryptoBox.unb64(json.getString("sig")) }.getOrNull()
        if (signPk == null || boxPk == null || nonce == null || sig == null) return

        // The address is the hash of the keys, so a forged pairing of the two cannot stand up.
        if (Identity.mailboxIdFor(signPk, boxPk) != claimed) {
            onEvent("Rejected a peer: mailbox ID does not match its keys")
            transport.disconnect(s.peer.id)
            return
        }
        // Proof the peer holds the matching secret key. This is advisory rather than a full
        // challenge-response (the peer chooses its own nonce), and it does not need to be more:
        // every record is signed in its own right, so a replayed hello wins nothing.
        if (!CryptoBox.verify(Wire.helloBytes(claimed, nonce), sig, signPk)) {
            onEvent("Rejected a peer: handshake signature failed")
            transport.disconnect(s.peer.id)
            return
        }
        if (claimed == mailbox.mailboxId) {
            transport.disconnect(s.peer.id) // our own other install, or a loopback
            return
        }

        s.peerMailbox = claimed
        s.peerIsHub = json.optString("mode") == "hub"

        // A verified hello is itself a key announcement, so the next message to this person
        // can be sealed without ever scanning a QR code.
        if (mailbox.contact(claimed) == null) {
            mailbox.addContactFromString(
                listOf(
                    "subspace", "1", claimed,
                    CryptoBox.b64(signPk), CryptoBox.b64(boxPk),
                    s.peer.advertisedName.split("|").getOrNull(2).orEmpty(),
                ).joinToString(":")
            )
        }

        transport.send(s.peer.id, Wire.have(mailbox.heldIds()))
    }

    private suspend fun onHave(s: Session, json: JSONObject) {
        val peerMailbox = s.peerMailbox ?: return // no hello yet: ignore
        if (s.sentRecords) return
        s.sentRecords = true

        val theirs = HashSet<String>()
        json.optJSONArray("ids")?.let { arr ->
            for (i in 0 until arr.length()) theirs.add(arr.optString(i))
        }

        val toSend = mailbox.recordsFor(peerMailbox, s.peerIsHub, theirs)
        for (r in toSend) {
            transport.send(s.peer.id, Wire.rec(r))
            s.pushed++
        }
        transport.send(s.peer.id, Wire.done())
        s.localDone = true
        onEvent("Sent " + toSend.size + " records to " + s.peer.shortCode)
        closeIfFinished(s)
    }

    private suspend fun onRecord(s: Session, json: JSONObject) {
        if (s.peerMailbox == null) return // nothing before a verified hello
        if (s.accepted >= MAX_RECORDS_PER_SESSION) return // crude per-meeting rate limit

        val record = json.optJSONObject("r")?.let { Wire.recordFromJson(it) } ?: return
        when (mailbox.ingest(record)) {
            Mailbox.Ingest.NEW -> s.accepted++
            Mailbox.Ingest.DUPLICATE -> Unit
            Mailbox.Ingest.REJECTED -> MeshLog.d(TAG, "rejected record " + record.id)
        }
    }

    private fun closeIfFinished(s: Session) {
        if (s.localDone && s.remoteDone) {
            onEvent("Synced with " + s.peer.shortCode + ": " + s.accepted + " in, " + s.pushed + " out")
            transport.disconnect(s.peer.id)
            sessions.remove(s.peer.id)
        }
    }

    val connectedPeers: Int get() = sessions.size

    private companion object {
        const val TAG = "SyncEngine"

        /** A hostile phone cannot fill our storage in one meeting. */
        const val MAX_RECORDS_PER_SESSION = 400

        /** Long enough for a few hundred records over Bluetooth, short enough to free the radio. */
        const val SESSION_TIMEOUT_MS = 90_000L
    }
}
