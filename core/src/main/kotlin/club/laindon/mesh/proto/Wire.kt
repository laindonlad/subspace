package club.laindon.mesh.proto

import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.MeshRecord
import org.json.JSONArray
import org.json.JSONObject

/**
 * The bytes that go between devices. JSON, because the records are small, the exchange is rare,
 * and being able to read a frame in a log is worth more here than a few saved bytes. A binary
 * encoding can replace this behind the same functions when LoRa arrives, where every byte counts.
 *
 * Nothing in this file trusts its input. Every record is verified against its signature by
 * [recordFromJson] before it reaches the database.
 */
object Wire {

    const val PROTOCOL = "subspace/1"

    /** Nearby caps a BYTES payload at 32 KB; one record per frame, so keep bodies well under. */
    const val MAX_BODY_BYTES = 16 * 1024
    const val MAX_FRAME_BYTES = 30 * 1024

    // Frame types
    const val T_HELLO = "hello"
    const val T_HAVE = "have"
    const val T_REC = "rec"
    const val T_DONE = "done"

    // Added in revision 2.
    const val T_ROUTES = "routes"
    const val T_CARRY = "carry"
    const val T_PROGRESS = "prog"
    const val T_BYE = "bye"

    // Added in revision 4, and sealed from there on.
    const val T_PROOF = "proof"

    /** Sent in hello. */
    const val REVISION = 4

    /**
     * The oldest revision met at all, which is 0.13's. From it each side signs both hellos, the other's
     * included, before anything else is said, and the rest of the meeting is encrypted. A hello on its
     * own can be recorded and played to somebody else, so a peer below this is refused.
     */
    const val PROOF = 4

    /** Entries in one routes, carry or progress frame, for the same reason. */
    const val ROUTES_PAGE = 100
    const val PROGRESS_PAGE = 400

    // ---- canonical signing bytes ----------------------------------------

    /**
     * Exactly what a signature covers. Field order and separators are fixed forever: change
     * this and every signature ever made stops verifying.
     */
    fun canonicalBytes(
        id: String, to: String, from: String,
        created: Long, expires: Long, kind: String, body: ByteArray,
    ): ByteArray = buildString {
        append(PROTOCOL).append('\n')
        append(id).append('\n')
        append(to).append('\n')
        append(from).append('\n')
        append(created).append('\n')
        append(expires).append('\n')
        append(kind).append('\n')
        append(CryptoBox.b64(body))
    }.toByteArray(Charsets.UTF_8)

    fun canonicalBytes(r: MeshRecord): ByteArray =
        canonicalBytes(r.id, r.to, r.from, r.created, r.expires, r.kind, r.body)

    // ---- records --------------------------------------------------------

    fun recordToJson(r: MeshRecord): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("to", r.to)
        put("from", r.from)
        put("created", r.created)
        put("expires", r.expires)
        put("kind", r.kind)
        put("body", CryptoBox.b64(r.body))
        put("sig", CryptoBox.b64(r.sig))
        r.via?.let { put("via", it) } // a hint, outside the signature
        if (r.shares > 1) put("n", r.shares) // and so is this
        // `ref` is deliberately not sent: it lives inside the signed body of a receipt, so a
        // courier cannot retarget an acknowledgement at someone else's mail.
    }

    /**
     * Parse a record off the wire. Returns null for anything malformed or over-sized; the
     * signature is checked separately by the mailbox, which has the sender's public key.
     */
    fun recordFromJson(o: JSONObject): MeshRecord? {
        return try {
            val body = CryptoBox.unb64(o.getString("body"))
            val id = o.getString("id")
            if (body.size > MAX_BODY_BYTES) return null
            if (!isMailboxId(id)) return null

            MeshRecord(
                id = id,
                to = o.getString("to"),
                from = o.getString("from"),
                created = o.getLong("created"),
                expires = o.getLong("expires"),
                kind = o.getString("kind"),
                body = body,
                sig = CryptoBox.unb64(o.getString("sig")),
                origin = MeshRecord.ORIGIN_PEER,
                // A receipt's body *is* the id it acknowledges, and the body is signed.
                ref = if (o.getString("kind") == MeshRecord.KIND_RECEIPT) String(body, Charsets.UTF_8)
                      else null,
                via = o.optString("via").takeIf { isMailboxId(it) },
                shares = o.optInt("n", 1),
            )
        } catch (e: Exception) {
            null
        }
    }

    /** 128 bits of lower-case hex, which is what record ids and mailbox ids both are. */
    fun isMailboxId(s: String): Boolean = s.length == 32 && s.all { it in "0123456789abcdef" }

    /**
     * Whether the fields are ones a real device could have written. The sender's address above all: it
     * is shown to people, so it must never be a sentence.
     */
    fun wellFormed(r: MeshRecord): Boolean =
        isMailboxId(r.id) && isMailboxId(r.from) &&
            r.id == idFor(r.to, r.from, r.created, r.expires, r.kind, r.body) &&
            (isMailboxId(r.to) || r.to == MeshRecord.BROADCAST) &&
            r.kind.length in 1..MAX_KIND && r.kind.all { it in 'a'..'z' } &&
            r.body.size <= MAX_BODY_BYTES && r.sig.size == SIG_BYTES &&
            r.created > 0 && r.expires > r.created && r.expires - r.created <= MAX_LIFE_MS &&
            (r.kind != MeshRecord.KIND_RECEIPT || r.ref?.let { isMailboxId(it) } == true)

    private const val MAX_KIND = 16
    private const val SIG_BYTES = 64

    /** A key announcement lasts a year, and nothing lasts longer. */
    private const val MAX_LIFE_MS = 366L * 24 * 60 * 60 * 1000

    /**
     * The id of anything written: a mark, then the hash of what it says. Ids used to be random, so anyone
     * who had seen one could send something else under it first, and the real one was then taken for a
     * copy. An id has to match; one without the mark is from an app before 0.13 and is refused. Frozen.
     */
    fun idFor(to: String, from: String, created: Long, expires: Long, kind: String, body: ByteArray): String =
        ID_MARK + CryptoBox.hex(
            CryptoBox.sha256(canonicalBytes("", to, from, created, expires, kind, body))
        ).take(ID_LENGTH - ID_MARK.length)

    /** A random id starts with this once in sixteen million. */
    const val ID_MARK = "c0de1d"
    private const val ID_LENGTH = 32

    // ---- refuse lists ---------------------------------------------------

    /** Frozen: what a refuse list's signature covers. */
    fun refuseBytes(who: String, at: Long, senders: List<String>): ByteArray =
        ("refuse/1\n" + who + "\n" + at + "\n" + senders.joinToString(",")).toByteArray(Charsets.UTF_8)

    /**
     * "Drop mail to me from these." Travels inside the sealed body of a home hub statement, so that a
     * phone carrying one cannot tell whether its owner has blocked anybody.
     */
    class Refuse(val at: Long, val senders: List<String>, val sig: ByteArray)

    /** Longest list, so that the statement stays inside [MAX_BODY_BYTES]. */
    const val MAX_REFUSED = 200

    /** The list inside an already proven statement, or null if there is none or it is not theirs. */
    fun refuseFrom(bytes: ByteArray, statement: HomeHub): Refuse? = try {
        val o = json(bytes).getJSONObject("refuse")
        val ids = o.getJSONArray("ids")
        val senders = (0 until minOf(ids.length(), MAX_REFUSED)).map { ids.getString(it) }
        val r = Refuse(o.getLong("at"), senders, CryptoBox.unb64(o.getString("sig")))
        val genuine = senders.all { isMailboxId(it) } &&
            CryptoBox.verify(refuseBytes(statement.who, r.at, senders), r.sig, statement.signPublic)
        if (genuine) r else null
    } catch (e: Exception) {
        null
    }

    // ---- home hub statements --------------------------------------------

    /** Frozen, like [canonicalBytes]: what a home hub statement's signature covers. */
    fun homeHubBytes(who: String, hub: String, at: Long): ByteArray =
        ("homehub/1\n" + who + "\n" + hub + "\n" + at).toByteArray(Charsets.UTF_8)

    /** [hub] is blank when a home hub is being withdrawn. */
    class HomeHub(
        val who: String, val signPublic: ByteArray, val boxPublic: ByteArray,
        val hub: String, val at: Long, val sig: ByteArray,
    ) {
        fun encode(refuse: Refuse? = null): ByteArray = JSONObject().apply {
            put("who", who)
            put("signPk", CryptoBox.b64(signPublic))
            put("boxPk", CryptoBox.b64(boxPublic))
            put("hub", hub)
            put("at", at)
            put("sig", CryptoBox.b64(sig))
            refuse?.let {
                put("refuse", JSONObject().apply {
                    put("at", it.at)
                    put("ids", JSONArray(it.senders))
                    put("sig", CryptoBox.b64(it.sig))
                })
            }
        }.toString().toByteArray()
    }

    /** Null unless the keys match the mailbox and the signature is theirs. */
    fun homeHubFrom(bytes: ByteArray): HomeHub? = try {
        val o = json(bytes)
        val h = HomeHub(
            who = o.getString("who"),
            signPublic = CryptoBox.unb64(o.getString("signPk")),
            boxPublic = CryptoBox.unb64(o.getString("boxPk")),
            hub = o.getString("hub"),
            at = o.getLong("at"),
            sig = CryptoBox.unb64(o.getString("sig")),
        )
        val genuine = (h.hub.isEmpty() || isMailboxId(h.hub)) &&
            Identity.keysMatch(h.signPublic, h.boxPublic, h.who) &&
            CryptoBox.verify(homeHubBytes(h.who, h.hub, h.at), h.sig, h.signPublic)
        if (genuine) h else null
    } catch (e: Exception) {
        null
    }

    // ---- frames ---------------------------------------------------------

    /** "I am mailbox X, here are my keys, and here is proof I hold the secret." */
    fun hello(
        mailbox: String, signPublic: ByteArray, boxPublic: ByteArray,
        isHub: Boolean, nonce: ByteArray, sig: ByteArray, since: Long, app: Int,
        revision: Int = REVISION, meeting: ByteArray? = null,
    ): ByteArray = JSONObject().apply {
        put("t", T_HELLO)
        put("p", PROTOCOL)
        put("v", revision)
        meeting?.let { put("eph", CryptoBox.b64(it)) }
        put("mailbox", mailbox)
        put("signPk", CryptoBox.b64(signPublic))
        put("boxPk", CryptoBox.b64(boxPublic))
        put("mode", if (isHub) "hub" else "personal")
        put("nonce", CryptoBox.b64(nonce))
        put("sig", CryptoBox.b64(sig))
        if (since > 0) put("since", since)
        if (app > 0) put("app", app)
    }.toString().toByteArray()

    /**
     * The noticeboard cut-off a peer asked for: send it no notice written before this.
     *
     * Outside the signature, and it does not need to be inside one. It decides nothing but which
     * of our own public notices we bother to offer, so the only person a lie about it can cost
     * anything is the peer that told it. Absent, which is what an older node sends, means no
     * cut-off: the whole board, exactly as before.
     */
    fun sinceFrom(json: JSONObject): Long = json.optLong("since", 0L).coerceAtLeast(0L)

    /**
     * The app build the peer says it is running, or zero from a node too old to say.
     *
     * Outside the signature, and like [sinceFrom] it does not need to be inside one, because it
     * decides nothing: all it does is let a device tell its owner that a newer version is going
     * round, so that nobody is left on an old one with no way of knowing. A lie about it costs
     * the liar nothing and buys it nothing either; `Mailbox.noteVersion` is where it is capped.
     */
    fun appFrom(json: JSONObject): Int = json.optInt("app", 0).coerceAtLeast(0)

    /**
     * A nonce from a device that proves itself. The nonce is the part of a hello that is signed, so this
     * is how it says so where nobody can take it out: the same hello claiming an older revision is a fake.
     */
    fun newNonce(revision: Int): ByteArray =
        (if (revision >= PROOF) NONCE_MARK else ByteArray(0)) + CryptoBox.randomBytes(16)

    fun saysItProves(nonce: ByteArray): Boolean =
        nonce.size > NONCE_MARK.size && nonce.copyOf(NONCE_MARK.size).contentEquals(NONCE_MARK)

    private val NONCE_MARK = "proves/1".toByteArray()

    /** Frozen: what a proof signs. [mine] and [theirs] are the SHA-256 of the two hellos as they were sent. */
    fun proofBytes(from: String, to: String, mine: ByteArray, theirs: ByteArray): ByteArray =
        ("proof/1\n" + from + "\n" + to + "\n" + CryptoBox.b64(mine) + "\n" + CryptoBox.b64(theirs))
            .toByteArray(Charsets.UTF_8)

    fun proof(sig: ByteArray): ByteArray = JSONObject().apply {
        put("t", T_PROOF)
        put("sig", CryptoBox.b64(sig))
    }.toString().toByteArray()

    fun helloBytes(mailbox: String, nonce: ByteArray): ByteArray =
        ("hello/1\n" + mailbox + "\n" + CryptoBox.b64(nonce)).toByteArray(Charsets.UTF_8)

    /** The ids we already hold, as a filter, so the peer sends only what is new. */
    fun have(filter: HeldFilter): ByteArray = JSONObject().apply {
        put("t", T_HAVE)
        put("bits", CryptoBox.b64(filter.bits))
    }.toString().toByteArray()

    /** Hubs we hold mail for, each with our own band. The peer answers with [carry]. */
    fun routes(bands: Map<String, Int>): ByteArray = bandFrame(T_ROUTES, bands)

    /** Those of the peer's routes we are nearer to, and our band. */
    fun carry(bands: Map<String, Int>): ByteArray = bandFrame(T_CARRY, bands)

    private fun bandFrame(type: String, bands: Map<String, Int>): ByteArray = JSONObject().apply {
        put("t", type)
        put("hubs", JSONObject().apply { bands.forEach { (hub, band) -> put(hub, band) } })
    }.toString().toByteArray()

    fun bandsFrom(json: JSONObject): Map<String, Int> {
        val o = json.optJSONObject("hubs") ?: return emptyMap()
        return o.keys().asSequence().filter { isMailboxId(it) }.take(ROUTES_PAGE)
            .associateWith { o.optInt(it, 99).coerceAtLeast(0) }
    }

    /**
     * Part delivery: how near its destination a copy of each record has got, and how many minutes
     * ago that was learned. Only about records the peer holds too.
     */
    fun progress(entries: Map<String, Pair<Int, Int>>): ByteArray = JSONObject().apply {
        put("t", T_PROGRESS)
        put("ids", JSONObject().apply {
            entries.forEach { (id, e) -> put(id, JSONArray(listOf(e.first, e.second))) }
        })
    }.toString().toByteArray()

    fun progressFrom(json: JSONObject): Map<String, Pair<Int, Int>> {
        val o = json.optJSONObject("ids") ?: return emptyMap()
        return o.keys().asSequence().filter { isMailboxId(it) }.take(PROGRESS_PAGE)
            .mapNotNull { id ->
                val e = o.optJSONArray(id) ?: return@mapNotNull null
                id to (e.optInt(0, 99).coerceAtLeast(0) to e.optInt(1, 0).coerceAtLeast(0))
            }.toMap()
    }

    /** Everything up to your done has arrived, so you can hang up without losing any of it. */
    fun bye(): ByteArray = JSONObject().apply { put("t", T_BYE) }.toString().toByteArray()

    fun rec(r: MeshRecord): ByteArray = JSONObject().apply {
        put("t", T_REC)
        put("r", recordToJson(r))
    }.toString().toByteArray()

    fun done(): ByteArray = JSONObject().apply { put("t", T_DONE) }.toString().toByteArray()

    fun parse(bytes: ByteArray): JSONObject? = try {
        if (bytes.size > MAX_FRAME_BYTES) null else json(bytes)
    } catch (e: Exception) {
        null
    }

    /**
     * The only way JSON from anybody else is to be read. Android's parser calls itself for every level,
     * so one frame of nothing but brackets overflows the stack, which no `catch (e: Exception)` stops.
     */
    private fun json(bytes: ByteArray): JSONObject {
        val text = String(bytes, Charsets.UTF_8)
        if (!plainJson(text)) throw IllegalArgumentException("not JSON, or nested too deep")
        return JSONObject(text)
    }

    /**
     * Nothing a parser could read differently from this: JSON as written down, no deeper than anything
     * here is, and no number longer than a number is. Both platforms' parsers also take comments, single
     * quotes and words with quotes in the middle, any of which could hide brackets from a simple count.
     */
    fun plainJson(text: String): Boolean {
        var depth = 0
        var last = ' ' // the last character that was not a space, or the closing quote of a string
        var word = 0
        var at = 0
        while (at < text.length) {
            val c = text[at++]
            when (c) {
                '{', '[' -> if (++depth > MAX_JSON_DEPTH) return false
                '}', ']' -> if (--depth < 0) return false
                ',', ':', ' ', '\t', '\n', '\r' -> Unit
                '"' -> {
                    if (last !in "{[,:") return false
                    while (true) {
                        if (at >= text.length) return false
                        val s = text[at++]
                        if (s == '"') break
                        if (s == '\\') at++
                    }
                }
                else -> if (!(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "+-.")) return false
            }
            word = if (c in "{}[],: \t\n\r\"") 0 else word + 1
            if (word > MAX_JSON_WORD) return false
            if (c !in " \t\n\r") last = c
        }
        return depth == 0
    }

    private const val MAX_JSON_DEPTH = 16
    private const val MAX_JSON_WORD = 32

    // ---- what a key announcement says besides the keys --------------------

    /**
     * A room somebody owns, as its owner says it is: who may not post in it, by address and by phone,
     * and whether the owner has closed it. Nobody else can sign this, so nobody else can close the room.
     */
    class RoomRule(val name: String, val banned: Set<String>, val devices: Set<String>, val gone: Boolean)

    /** [device] is blank where the platform has no lasting tag, or from an app without one. */
    class KeyRegExtra(val device: String, val rooms: List<RoomRule>) {
        companion object { val NONE = KeyRegExtra("", emptyList()) }
    }

    /** Rooms one person can own, and people banned from all of them together, so the announcement fits. */
    const val MAX_OWNED_ROOMS = 10
    const val MAX_BANNED = 100

    /**
     * The tag a phone is known by across reinstalls: a hash of what the platform says this device is
     * (ANDROID_ID, or Windows' machine id), never that value itself. Blank if the platform says nothing.
     */
    fun deviceTag(platformId: String?): String =
        if (platformId.isNullOrBlank()) ""
        else CryptoBox.hex(CryptoBox.sha256(("subspace-device/1\n" + platformId).toByteArray(Charsets.UTF_8))).take(32)

    /**
     * signPk || boxPk || name, then a zero byte and the rest as JSON. The keys come first, as they always
     * have, so the address can be checked against them before anything else is read.
     */
    fun keyRegBody(signPublic: ByteArray, boxPublic: ByteArray, name: String, extra: KeyRegExtra): ByteArray {
        val json = JSONObject().apply {
            if (extra.device.isNotBlank()) put("dev", extra.device)
            if (extra.rooms.isNotEmpty()) put("rooms", JSONArray().apply { extra.rooms.forEach { put(roomJson(it)) } })
        }
        return signPublic + boxPublic + name.toByteArray(Charsets.UTF_8) + byteArrayOf(0) +
            json.toString().toByteArray(Charsets.UTF_8)
    }

    /** The name in a key announcement: what is after the keys, up to the zero byte if there is one. */
    fun keyRegName(body: ByteArray): String {
        val end = (64 until body.size).firstOrNull { body[it] == 0.toByte() } ?: body.size
        return String(body, 64, end - 64, Charsets.UTF_8)
    }

    /** Whatever follows the name. Anything malformed is as good as nothing said. */
    fun keyRegExtra(body: ByteArray): KeyRegExtra {
        val end = (64 until body.size).firstOrNull { body[it] == 0.toByte() } ?: return KeyRegExtra.NONE
        return try {
            val o = json(body.copyOfRange(end + 1, body.size))
            val device = o.optString("dev").takeIf { isMailboxId(it) }.orEmpty()
            val arr = o.optJSONArray("rooms")
            val rooms = if (arr == null) emptyList() else (0 until minOf(arr.length(), MAX_OWNED_ROOMS)).mapNotNull {
                roomFrom(arr.optJSONObject(it) ?: return@mapNotNull null)
            }
            KeyRegExtra(device, rooms)
        } catch (e: Exception) {
            KeyRegExtra.NONE
        }
    }

    fun roomJson(r: RoomRule): JSONObject = JSONObject().apply {
        put("n", r.name)
        if (r.banned.isNotEmpty()) put("ban", JSONArray(r.banned.sorted()))
        if (r.devices.isNotEmpty()) put("devs", JSONArray(r.devices.sorted()))
        if (r.gone) put("gone", true)
    }

    fun roomFrom(o: JSONObject): RoomRule? {
        val name = o.optString("n").takeIf { it.isNotBlank() } ?: return null
        fun ids(key: String): Set<String> {
            val a = o.optJSONArray(key) ?: return emptySet()
            return (0 until minOf(a.length(), MAX_BANNED)).map { a.optString(it) }.filter { isMailboxId(it) }.toSet()
        }
        return RoomRule(name, ids("ban"), ids("devs"), o.optBoolean("gone"))
    }

    /** The owner's own list, kept in settings, in the same JSON as it is announced. */
    fun roomsFrom(text: String): List<RoomRule> = try {
        if (text.isBlank()) emptyList() else {
            val a = JSONArray(text)
            (0 until a.length()).mapNotNull { roomFrom(a.getJSONObject(it)) }
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun roomsText(rooms: List<RoomRule>): String = JSONArray().apply { rooms.forEach { put(roomJson(it)) } }.toString()
}
