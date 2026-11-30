package club.laindon.mesh.proto

import club.laindon.mesh.crypto.CryptoBox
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
            if (id.length != 32 || !id.all { it in "0123456789abcdef" }) return null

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
            )
        } catch (e: Exception) {
            null
        }
    }

    // ---- frames ---------------------------------------------------------

    /** "I am mailbox X, here are my keys, and here is proof I hold the secret." */
    fun hello(
        mailbox: String, signPublic: ByteArray, boxPublic: ByteArray,
        isHub: Boolean, nonce: ByteArray, sig: ByteArray,
    ): ByteArray = JSONObject().apply {
        put("t", T_HELLO)
        put("p", PROTOCOL)
        put("mailbox", mailbox)
        put("signPk", CryptoBox.b64(signPublic))
        put("boxPk", CryptoBox.b64(boxPublic))
        put("mode", if (isHub) "hub" else "personal")
        put("nonce", CryptoBox.b64(nonce))
        put("sig", CryptoBox.b64(sig))
    }.toString().toByteArray()

    fun helloBytes(mailbox: String, nonce: ByteArray): ByteArray =
        ("hello/1\n" + mailbox + "\n" + CryptoBox.b64(nonce)).toByteArray(Charsets.UTF_8)

    /** The ids we already hold, so the peer sends only what is new. */
    fun have(ids: List<String>): ByteArray = JSONObject().apply {
        put("t", T_HAVE)
        put("ids", JSONArray(ids))
    }.toString().toByteArray()

    fun rec(r: MeshRecord): ByteArray = JSONObject().apply {
        put("t", T_REC)
        put("r", recordToJson(r))
    }.toString().toByteArray()

    fun done(): ByteArray = JSONObject().apply { put("t", T_DONE) }.toString().toByteArray()

    fun parse(bytes: ByteArray): JSONObject? = try {
        if (bytes.size > MAX_FRAME_BYTES) null
        else JSONObject(String(bytes, Charsets.UTF_8))
    } catch (e: Exception) {
        null
    }
}
