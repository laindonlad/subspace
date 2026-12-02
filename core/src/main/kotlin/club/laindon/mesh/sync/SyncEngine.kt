package club.laindon.mesh.sync

import club.laindon.mesh.Version
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.LinkCipher
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.proto.Held
import club.laindon.mesh.proto.HeldFilter
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.transport.Transport
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The sync exchange from the hand-off doc, driven off whatever [Transport] is connected.
 *
 * Both sides run exactly the same script, because in a cluster there is no client and no server:
 *
 *   1. hello  - "I am mailbox X, here are my keys, signed." Keys are self-proving: the mailbox ID
 *               is the hash of them, so a stranger's address can be checked without a directory.
 *               It also says the oldest notice this device wants, so joining the mesh does not
 *               mean a month of other people's board, and which app build it is running, which is
 *               how a device with no internet finds out that a newer one is going round.
 *      proof  - "and this is me, now": a signature over both hellos, so a recording of one is no use.
 *               Everything after it is encrypted, with keys made for this meeting. From revision 4.
 *   2. have   - what we already hold, as a filter, so nothing is sent twice. A peer too old for that
 *               gets the ids, in as many pages as it takes.
 *   3. prog   - part delivery: how near home a copy of something we both hold has got.
 *   4. routes - to a phone, where our mail is heading; it answers "carry" with the places it is
 *               nearer to. Skipped when there is nothing to ask about.
 *   5. rec    - one record per frame, anything the peer is missing and should have.
 *   6. done   - nothing more from this side.
 *   7. bye    - your done reached me, so everything before it did too. When both sides have said
 *               it, hang up so the radio goes quiet and the next peer gets a turn. Hanging up on
 *               done alone would cut off whatever the radio had not finished sending.
 *
 * Every step is safe to repeat, arrive late or arrive out of order. A dropped link mid-exchange
 * costs nothing: whatever arrived is kept, and the rest comes next time.
 */
class SyncEngine(
    private val mailbox: Mailbox,
    private val transport: Transport,
    private val scope: CoroutineScope,
    /** What this device says it is. Only a test says anything else. */
    private val revision: Int = Wire.REVISION,
    private val build: Int = Version.CODE,
    private val onEvent: (String) -> Unit = {},
) : Transport.Listener {

    private val sessions = ConcurrentHashMap<String, Session>()

    private class Session(val peer: Transport.Peer) {
        /** One queue and one reader, because pages and done only mean anything in order. */
        val inbox = Channel<ByteArray>(Channel.UNLIMITED)

        /** What bounds it: a channel limit would count frames, and it is bytes that run out. */
        val waiting = AtomicInteger()
        val frames = AtomicInteger()
        var nonce = ByteArray(0)

        /** Our own key for this meeting and nothing else, and both hellos, hashed as they were sent. */
        val meeting = CryptoBox.newBoxKeys()
        var helloOut = ByteArray(0)
        var helloIn = ByteArray(0)

        /** Heard, and waiting for the proof that goes with it. */
        var greeting: Greeting? = null
        var cipher: LinkCipher? = null
        var peerMailbox: String? = null
        var peerIsHub: Boolean = peer.isHub
        var revision = 1
        /** The peer's noticeboard cut-off, from its hello. Zero, as an older one sends, is none. */
        var peerSince = 0L
        var peerNonce = ByteArray(0)
        val listed = HashSet<String>()
        var theirs: Held = Held { it in listed }
        var haveComplete = false
        var load: Mailbox.Load? = null
        var mailIn = 0
        var peerBye = false
        var localDone = false
        var remoteDone = false
        var accepted = 0
        var pushed = 0
    }

    /** A hello whose own signature is good, which by itself only means that it was theirs once. */
    private class Greeting(
        val mailbox: String, val signPk: ByteArray, val boxPk: ByteArray, val nonce: ByteArray,
        val meeting: ByteArray, val json: JSONObject,
    )

    /** Everything after the proofs is sealed. Only ever called by the session's one reader. */
    private fun send(s: Session, frame: ByteArray) =
        transport.send(s.peer.id, s.cipher?.seal(frame) ?: frame)

    /** And nothing more of it is read: what is queued behind a forged frame is no better. */
    private fun reject(s: Session, why: String) {
        sessions.remove(s.peer.id, s)
        s.inbox.cancel()
        onEvent("Rejected a peer: $why")
        transport.disconnect(s.peer.id)
    }

    // ---- Transport.Listener --------------------------------------------

    override fun onPeerConnected(peer: Transport.Peer) {
        val session = Session(peer)
        // Made before the reader starts, which needs the hash of it as soon as it hears theirs.
        val hello = Wire.hello(
            mailbox = mailbox.me.mailboxId,
            signPublic = mailbox.me.signPublic,
            boxPublic = mailbox.me.boxPublic,
            isHub = iAmHub,
            nonce = Wire.newNonce(revision).also { session.nonce = it },
            sig = mailbox.me.sign(Wire.helloBytes(mailbox.me.mailboxId, session.nonce)),
            since = mailbox.boardSince,
            app = build,
            revision = revision,
            meeting = if (revision >= Wire.PROOF) session.meeting.public else null,
        )
        session.helloOut = CryptoBox.sha256(hello)
        sessions[peer.id] = session
        scope.launch {
            for (frame in session.inbox) {
                session.waiting.addAndGet(-frame.size)
                try {
                    hear(session, frame)
                } catch (e: Exception) {
                    MeshLog.w(TAG, "frame from " + peer.id + " failed", e)
                }
            }
            // The peer hangs up once it has our done and everything before it, and its own goodbye
            // can be lost in doing so. Guessing wrong only means offering it the same copies again.
            if (!session.peerBye && session.localDone && session.remoteDone) confirm(session)
            // Out of frames, so out of range or finished. Anything to pass on starts now.
            if (session.mailIn > 0) mailbox.relayNow()
        }
        onEvent("Connected to " + peer.shortCode.ifBlank { peer.id })

        transport.send(peer.id, hello)

        // A peer that stops halfway through, or whose hello we rejected, must not hold the link
        // open: the radio should be free for the next phone.
        scope.launch {
            delay(SESSION_TIMEOUT_MS)
            // This session only: the same phone may have been, gone and come back by now.
            if (sessions.remove(peer.id, session)) {
                session.inbox.close()
                onEvent("Gave up on " + peer.shortCode + " after " + (SESSION_TIMEOUT_MS / 1000) + "s")
                transport.disconnect(peer.id)
            }
        }
    }

    override fun onPeerLost(peerId: String) {
        sessions.remove(peerId)?.let {
            it.inbox.close() // what has already arrived is still read
            // The peer can hang up while our own goodbye is still on its way. That is a finish too.
            val how = if (it.localDone && it.remoteDone) "Synced with " + it.peer.shortCode
                else "Link to " + it.peer.shortCode + " dropped"
            onEvent(how + ": " + it.accepted + " in, " + it.pushed + " out")
        }
    }

    override fun onFrame(peerId: String, frame: ByteArray) {
        val session = sessions[peerId] ?: return
        // Unread until it is this frame's turn: parsed JSON takes several times the room.
        val waiting = session.waiting.addAndGet(frame.size)
        if (session.frames.incrementAndGet() > MAX_FRAMES || waiting > MAX_WAITING_BYTES) {
            if (!sessions.remove(peerId, session)) return
            session.inbox.cancel() // none of what is waiting is worth reading
            onEvent("Hung up on " + session.peer.shortCode + ": it sent too much")
            transport.disconnect(peerId)
            return
        }
        session.inbox.trySend(frame)
    }

    override fun onStatus(message: String) = onEvent(message)

    /** Set by the service so hub phones hand out courier loads and announce themselves as hubs. */
    var iAmHub: Boolean = false

    // ---- the exchange ---------------------------------------------------

    private suspend fun hear(s: Session, frame: ByteArray) {
        val cipher = s.cipher
        val plain = if (cipher == null) frame else cipher.open(frame) ?: return reject(s, "a frame was not theirs")
        val json = Wire.parse(plain) ?: return
        when (json.optString("t")) {
            Wire.T_HELLO -> onHello(s, json, plain)
            Wire.T_PROOF -> onProof(s, json)
            // Nothing else means anything from somebody who has not said who they are.
            else -> if (s.peerMailbox != null) handle(s, json)
        }
    }

    private suspend fun handle(s: Session, json: JSONObject) {
        when (json.optString("t")) {
            Wire.T_HAVE -> onHave(s, json)
            Wire.T_REC -> onRecord(s, json)
            Wire.T_PROGRESS -> if (s.peerMailbox != null) mailbox.noteProgress(Wire.progressFrom(json))
            Wire.T_ROUTES -> if (s.peerMailbox != null) {
                send(s, Wire.carry(mailbox.carryAnswer(Wire.bandsFrom(json))))
            }
            Wire.T_CARRY -> if (s.haveComplete) sendLoad(s, Wire.bandsFrom(json))
            Wire.T_DONE -> {
                s.remoteDone = true
                if (s.revision >= 2) send(s, Wire.bye()) else confirm(s)
                closeIfFinished(s)
            }
            Wire.T_BYE -> {
                s.peerBye = true
                confirm(s)
                closeIfFinished(s)
            }
        }
    }

    private suspend fun onHello(s: Session, json: JSONObject, frame: ByteArray) {
        if (s.peerMailbox != null || s.greeting != null) return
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
        if (!Identity.keysMatch(signPk, boxPk, claimed)) {
            onEvent("Rejected a peer: mailbox ID does not match its keys")
            transport.disconnect(s.peer.id)
            return
        }
        // Theirs, but perhaps recorded: the peer chooses its own nonce. [onProof] is what shows it is now.
        if (!CryptoBox.verify(Wire.helloBytes(claimed, nonce), sig, signPk)) {
            onEvent("Rejected a peer: handshake signature failed")
            transport.disconnect(s.peer.id)
            return
        }
        if (claimed == mailbox.mailboxId) {
            transport.disconnect(s.peer.id) // our own other install, or a loopback
            return
        }

        val v = json.optInt("v", 1)
        if (revision >= Wire.PROOF) {
            // What a device can do is signed, in its nonce, and what it has done before is remembered. So
            // an older hello, or a newer one with the number changed, cannot be used to skip the proof.
            if (v < Wire.PROOF && Wire.saysItProves(nonce)) return reject(s, "its hello has been altered")
            if (v < Wire.PROOF && mailbox.contact(claimed)?.proven == true) return reject(s, "it did not prove itself")
        }
        if (minOf(v, revision) < Wire.PROOF) return greet(s, claimed, signPk, boxPk, nonce, json)

        val meeting = runCatching { CryptoBox.unb64(json.getString("eph")) }.getOrNull()
        if (meeting == null || meeting.size != CryptoBox.KEY_BYTES) return reject(s, "no key for this meeting")
        s.helloIn = CryptoBox.sha256(frame)
        s.greeting = Greeting(claimed, signPk, boxPk, nonce, meeting, json)
        transport.send(
            s.peer.id,
            Wire.proof(mailbox.me.sign(Wire.proofBytes(mailbox.mailboxId, claimed, s.helloOut, s.helloIn))),
        )
    }

    /** The peer has signed our hello along with its own, so it holds its secret key now, and heard us. */
    private suspend fun onProof(s: Session, json: JSONObject) {
        val g = s.greeting ?: return
        if (s.peerMailbox != null) return
        val sig = runCatching { CryptoBox.unb64(json.getString("sig")) }.getOrNull() ?: return
        if (!CryptoBox.verify(Wire.proofBytes(g.mailbox, mailbox.mailboxId, s.helloIn, s.helloOut), sig, g.signPk)) {
            return reject(s, "it did not prove itself")
        }
        s.cipher = LinkCipher.of(s.meeting.secret, g.meeting, s.helloOut, s.helloIn)
            ?: return reject(s, "its key for this meeting does not work")
        greet(s, g.mailbox, g.signPk, g.boxPk, g.nonce, g.json)
        mailbox.proved(g.mailbox)
    }

    private suspend fun greet(
        s: Session, claimed: String, signPk: ByteArray, boxPk: ByteArray, nonce: ByteArray, json: JSONObject,
    ) {
        s.peerNonce = nonce
        s.peerMailbox = claimed
        s.peerIsHub = json.optString("mode") == "hub"
        s.revision = minOf(json.optInt("v", 1), revision)
        s.peerSince = Wire.sinceFrom(json)

        // Which version the other device is running. Nothing in the exchange turns on it — that is
        // what the revision is for — but an owner who never sees the internet should still be able
        // to find out that they are behind, and a field test wants to know which handset to update.
        val peerApp = Wire.appFrom(json)
        mailbox.noteVersion(peerApp)
        if (peerApp in 1 until Version.CODE) {
            onEvent(s.peer.shortCode + " is on build " + peerApp + ", this is build " + Version.CODE)
        }

        // A verified hello is itself a key announcement, so the next message to this person
        // can be sealed without ever scanning a QR code.
        if (mailbox.contact(claimed) == null) {
            mailbox.addContactFromString(
                listOf(
                    "subspace", "1", claimed,
                    CryptoBox.b64(signPk), CryptoBox.b64(boxPk),
                    s.peer.advertisedName.split("|").getOrNull(2).orEmpty(),
                ).joinToString(":"),
                confirmed = false, // the keys are proven; the name is only what they call themselves
            )
        } else {
            mailbox.repairKeys(claimed, signPk, boxPk)
        }

        mailbox.met(claimed, s.peerIsHub)
        val held = mailbox.heldIds()
        if (s.revision >= Wire.FILTERS) {
            send(s, Wire.have(HeldFilter.of(held, HeldFilter.salt(s.nonce, nonce))))
        } else {
            Wire.have(held).forEach { send(s, it) }
        }
    }

    private suspend fun onHave(s: Session, json: JSONObject) {
        val peerMailbox = s.peerMailbox ?: return // no hello yet: ignore
        if (s.haveComplete) return
        if (json.has("bits")) {
            val bits = runCatching { CryptoBox.unb64(json.getString("bits")) }.getOrNull() ?: return
            s.theirs = HeldFilter.from(bits, HeldFilter.salt(s.peerNonce, s.nonce))
        }
        json.optJSONArray("ids")?.let { arr ->
            for (i in 0 until arr.length()) {
                if (s.listed.size >= MAX_HAVE_IDS) break
                s.listed.add(arr.optString(i))
            }
        }
        if (json.optBoolean("more")) return
        s.haveComplete = true

        if (s.revision >= 2) {
            val progress = mailbox.progressFor(peerMailbox, s.peerIsHub, s.theirs)
            if (progress.isNotEmpty()) send(s, Wire.progress(progress))
            if (!s.peerIsHub) {
                val routes = mailbox.routesFor(peerMailbox, s.theirs)
                if (routes.isNotEmpty()) {
                    send(s, Wire.routes(routes)) // the load follows the answer
                    return
                }
            }
        }
        sendLoad(s, emptyMap())
    }

    private suspend fun sendLoad(s: Session, carry: Map<String, Int>) {
        val peerMailbox = s.peerMailbox ?: return
        if (s.load != null) return
        val load = mailbox.loadFor(peerMailbox, s.peerIsHub, s.theirs, carry, s.peerSince)
        s.load = load
        for (r in load.records) {
            send(s, Wire.rec(r))
            s.pushed++
        }
        send(s, Wire.done())
        s.localDone = true
        onEvent("Sent " + load.records.size + " records to " + s.peer.shortCode)
        closeIfFinished(s)
    }

    private suspend fun confirm(s: Session) {
        val load = s.load ?: return
        if (s.localDone) mailbox.confirmSent(s.peerMailbox ?: return, s.peerIsHub, load)
    }

    private suspend fun onRecord(s: Session, json: JSONObject) {
        if (s.peerMailbox == null) return // nothing before a verified hello
        if (s.accepted >= MAX_RECORDS_PER_SESSION) return // crude per-meeting rate limit

        val record = json.optJSONObject("r")?.let { Wire.recordFromJson(it) } ?: return
        when (mailbox.ingest(record)) {
            Mailbox.Ingest.NEW -> {
                s.accepted++
                if (record.kind == MeshRecord.KIND_MAIL && record.to != mailbox.mailboxId) s.mailIn++
            }
            Mailbox.Ingest.DUPLICATE, Mailbox.Ingest.DROPPED -> Unit
            Mailbox.Ingest.REJECTED -> MeshLog.d(TAG, "rejected record " + record.id)
        }
    }

    private fun closeIfFinished(s: Session) {
        if (s.localDone && s.remoteDone && (s.peerBye || s.revision < 2)) {
            // Out of the map first: the event below is when the UI counts who is linked.
            sessions.remove(s.peer.id, s)
            s.inbox.close()
            onEvent("Synced with " + s.peer.shortCode + ": " + s.accepted + " in, " + s.pushed + " out")
            transport.disconnect(s.peer.id)
        }
    }

    val connectedPeers: Int get() = sessions.size

    private companion object {
        const val TAG = "SyncEngine"

        /** A hostile phone cannot fill our storage in one meeting. */
        const val MAX_RECORDS_PER_SESSION = Mailbox.MEETING_LIMIT

        /** Frames from one peer in one meeting. The longest honest exchange is under half of this. */
        const val MAX_FRAMES = 1_000

        /** Bytes heard and not yet dealt with. More than a whole meeting's records come to. */
        const val MAX_WAITING_BYTES = 12 * 1024 * 1024

        /** And cannot fill our memory with a list of ids. */
        const val MAX_HAVE_IDS = 20_000

        /** Long enough for a few hundred records over Bluetooth, short enough to free the radio. */
        const val SESSION_TIMEOUT_MS = 90_000L
    }
}
