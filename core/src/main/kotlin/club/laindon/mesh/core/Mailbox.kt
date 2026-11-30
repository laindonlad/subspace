package club.laindon.mesh.core

import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.ContactStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.data.RecordStore
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit

/**
 * Everything that happens to a record on this device: creating it, taking one in from a peer,
 * acknowledging it, and letting it expire. The transport knows nothing about any of this, and
 * this class knows nothing about Bluetooth. That seam is what lets LoRa slot in later.
 *
 * Nothing in here is Android-specific, which is the point: a Windows mini PC running the desktop
 * node gets exactly this mailbox, exactly these `ingest` rules and exactly these caps. The store,
 * the settings and the keys arrive as constructor arguments so each platform can back them its
 * own way.
 */
class Mailbox(
    private val records: RecordStore,
    private val contacts: ContactStore,
    private val prefs: Settings,
    val me: Identity,
) {

    val mailboxId: String get() = me.mailboxId

    // ---- reading --------------------------------------------------------

    fun inbox(): Flow<List<MeshRecord>> = records.inbox(mailboxId)
    fun outbox(): Flow<List<MeshRecord>> = records.outbox(mailboxId)
    fun notices(): Flow<List<MeshRecord>> = records.notices(System.currentTimeMillis())
    fun heldCount(): Flow<Int> = records.heldCount(System.currentTimeMillis())
    fun contactList(): Flow<List<Contact>> = contacts.all()

    suspend fun waitingFor(mailbox: String): Int =
        records.waitingFor(mailbox, System.currentTimeMillis())

    suspend fun noticesNow(): List<MeshRecord> = records.noticesNow(System.currentTimeMillis())

    suspend fun markRead(id: String) = records.markRead(id, System.currentTimeMillis())

    /** Roughly what the store is holding, against [courierCapBytes]. For a hub's status line. */
    suspend fun storedBytes(): Long = records.totalBytes()

    val courierCapBytes: Long get() = prefs.courierCapBytes

    val isHub: Boolean get() = prefs.isHub

    // ---- writing --------------------------------------------------------

    /** Seal a message to a contact, sign it, and drop it in the outbox. */
    suspend fun compose(to: Contact, text: String): Result<MeshRecord> {
        val sealed = CryptoBox.seal(text.toByteArray(Charsets.UTF_8), to.boxPublic)
        if (sealed.size > Wire.MAX_BODY_BYTES) {
            return Result.failure(IllegalArgumentException("Message too long for one record"))
        }
        val r = signed(
            to = to.mailboxId,
            kind = MeshRecord.KIND_MAIL,
            body = sealed,
            ttlMillis = TimeUnit.DAYS.toMillis(prefs.expiryDays.toLong()),
        ).copy(text = text, origin = MeshRecord.ORIGIN_SELF, verified = true)

        records.insertIfNew(r)
        return Result.success(r)
    }

    /** A hub broadcast: readable by everyone, signed so its source is provable. */
    suspend fun postNotice(text: String, ttlDays: Int = 7): MeshRecord {
        val r = signed(
            to = MeshRecord.BROADCAST,
            kind = MeshRecord.KIND_NOTICE,
            body = text.toByteArray(Charsets.UTF_8),
            ttlMillis = TimeUnit.DAYS.toMillis(ttlDays.toLong()),
        ).copy(text = text, origin = MeshRecord.ORIGIN_SELF, verified = true)
        records.insertIfNew(r)
        return r
    }

    /**
     * Our own key announcement: body is signPk || boxPk || name. Anyone can check that the
     * mailbox ID really is the hash of those keys, so a key reaches people without a directory.
     * The club's signature over the same record is what later turns this into a vouched identity.
     */
    suspend fun publishKeyReg(): MeshRecord {
        val name = prefs.displayName.ifBlank { me.shortCode }
        val body = me.signPublic + me.boxPublic + name.toByteArray(Charsets.UTF_8)
        val r = signed(
            to = MeshRecord.BROADCAST,
            kind = MeshRecord.KIND_KEYREG,
            body = body,
            ttlMillis = TimeUnit.DAYS.toMillis(365),
        ).copy(text = name, origin = MeshRecord.ORIGIN_SELF, verified = true)
        records.insertIfNew(r)
        return r
    }

    private fun signed(to: String, kind: String, body: ByteArray, ttlMillis: Long): MeshRecord {
        val id = CryptoBox.hex(CryptoBox.randomBytes(16))
        val created = System.currentTimeMillis()
        val expires = created + ttlMillis
        val sig = me.sign(Wire.canonicalBytes(id, to, mailboxId, created, expires, kind, body))
        return MeshRecord(
            id = id, to = to, from = mailboxId,
            created = created, expires = expires, kind = kind, body = body, sig = sig,
        )
    }

    // ---- taking records in ---------------------------------------------

    enum class Ingest { NEW, DUPLICATE, REJECTED }

    /**
     * Accept one record from a peer. Idempotent, order-independent and safe to call with the
     * same record a hundred times, which is what makes store-carry-forward tolerable.
     */
    suspend fun ingest(incoming: MeshRecord): Ingest {
        val now = System.currentTimeMillis()
        if (incoming.expires <= now) return Ingest.REJECTED
        if (records.exists(incoming.id)) return Ingest.DUPLICATE

        // keyreg is self-proving: the mailbox ID must be the hash of the keys it carries.
        if (incoming.kind == MeshRecord.KIND_KEYREG) return ingestKeyReg(incoming)

        val sender = contacts.byId(incoming.from)
        val verified = sender != null &&
            CryptoBox.verify(Wire.canonicalBytes(incoming), incoming.sig, sender.signPublic)

        // Holding the key and seeing a bad signature means forgery: drop it.
        if (sender != null && !verified) {
            MeshLog.w(TAG, "bad signature on " + incoming.id + " from " + incoming.from)
            return Ingest.REJECTED
        }

        val mine = incoming.to == mailboxId
        var stored = incoming.copy(courier = !mine, verified = verified)

        if (mine && incoming.kind == MeshRecord.KIND_MAIL) {
            me.open(incoming.body)?.let { stored = stored.copy(text = String(it, Charsets.UTF_8)) }
        }

        records.insertIfNew(stored)

        when (incoming.kind) {
            // Mail that has reached its owner is acknowledged, which frees every copy of it.
            MeshRecord.KIND_MAIL -> if (mine) issueReceipt(incoming)
            MeshRecord.KIND_RECEIPT -> applyReceipt(incoming)
        }
        return Ingest.NEW
    }

    private suspend fun ingestKeyReg(r: MeshRecord): Ingest {
        if (r.body.size < 64) return Ingest.REJECTED
        val signPk = r.body.copyOfRange(0, 32)
        val boxPk = r.body.copyOfRange(32, 64)
        val name = String(r.body, 64, r.body.size - 64, Charsets.UTF_8)

        if (Identity.mailboxIdFor(signPk, boxPk) != r.from) return Ingest.REJECTED
        if (!CryptoBox.verify(Wire.canonicalBytes(r), r.sig, signPk)) return Ingest.REJECTED

        records.insertIfNew(r.copy(courier = true, verified = true, text = name))
        if (r.from != mailboxId && contacts.byId(r.from) == null) {
            contacts.put(
                Contact(r.from, name.ifBlank { Identity.shortCodeFor(r.from) }, signPk, boxPk)
            )
        }
        return Ingest.NEW
    }

    /** Receipts are plain text so couriers, who cannot read the mail, can still act on them. */
    private suspend fun issueReceipt(delivered: MeshRecord) {
        val r = signed(
            to = delivered.from,
            kind = MeshRecord.KIND_RECEIPT,
            body = delivered.id.toByteArray(Charsets.UTF_8),
            ttlMillis = TimeUnit.DAYS.toMillis(7),
        ).copy(ref = delivered.id, origin = MeshRecord.ORIGIN_SELF, verified = true)
        records.insertIfNew(r)
    }

    private suspend fun applyReceipt(receipt: MeshRecord) {
        val ref = receipt.ref ?: return
        records.markDelivered(ref, System.currentTimeMillis())
        records.dropCourierCopy(ref)
    }

    // ---- housekeeping ---------------------------------------------------

    /** Expire old records, then shed other people's mail until we are back under the cap. */
    suspend fun sweep(): Int {
        val pruned = records.pruneExpired(System.currentTimeMillis())
        var dropped = 0
        val cap = prefs.courierCapBytes
        if (records.totalBytes() > cap) {
            for (r in records.oldestCourier(500)) {
                records.deleteById(r.id)
                dropped++
                if (records.totalBytes() <= cap) break
            }
        }
        if (pruned > 0 || dropped > 0) {
            MeshLog.i(TAG, "sweep: " + pruned + " expired, " + dropped + " courier dropped")
        }
        return pruned + dropped
    }

    // ---- contacts -------------------------------------------------------

    /** Parse the payload of a QR code: subspace:1:mailbox:signPk:boxPk:name */
    suspend fun addContactFromString(s: String): Result<Contact> {
        val parts = s.trim().split(":")
        if (parts.size < 5 || parts[0] != "subspace") {
            return Result.failure(IllegalArgumentException("Not a Subspace contact code"))
        }
        return try {
            val mailbox = parts[2]
            val signPk = CryptoBox.unb64(parts[3])
            val boxPk = CryptoBox.unb64(parts[4])
            val name = parts.drop(5).joinToString(":").ifBlank { Identity.shortCodeFor(mailbox) }
            if (Identity.mailboxIdFor(signPk, boxPk) != mailbox) {
                Result.failure(IllegalArgumentException("Keys do not match the mailbox ID"))
            } else {
                val c = Contact(mailbox, name, signPk, boxPk)
                contacts.put(c)
                Result.success(c)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun contact(mailboxId: String): Contact? = contacts.byId(mailboxId)

    /**
     * Find someone by the short code they would read out loud. Codes are 20 bits, so a clash is
     * possible in a big directory; the hub web page uses this for a "post waiting" count only,
     * never for routing.
     */
    suspend fun findByShortCode(code: String): Contact? {
        val wanted = code.trim().uppercase()
        return contacts.allNow().firstOrNull { Identity.shortCodeFor(it.mailboxId) == wanted }
    }

    // ---- what a peer should get -----------------------------------------

    /**
     * Choose what to hand this peer, given the ids it says it already holds.
     *
     * A hub is the mailbox of record, so it takes everything. A personal phone gets its own mail,
     * the public records (notices, receipts, key announcements), and, if we are a hub ourselves,
     * a small courier load to carry onward.
     */
    suspend fun recordsFor(
        peer: String,
        peerIsHub: Boolean,
        peerHas: Set<String>,
    ): List<MeshRecord> {
        val now = System.currentTimeMillis()
        val out = LinkedHashMap<String, MeshRecord>()

        val base = if (peerIsHub) records.everything(now, HUB_BATCH)
            else records.forPeer(peer, now, PEER_BATCH)
        base.forEach { if (it.id !in peerHas) out[it.id] = it }

        if (!peerIsHub && prefs.isHub) {
            records.courierLoadFor(peer, now, COURIER_HANDOFF)
                .forEach { if (it.id !in peerHas) out[it.id] = it }
        }
        return out.values.toList()
    }

    suspend fun heldIds(): List<String> = records.heldIds(System.currentTimeMillis(), HAVE_LIST_LIMIT)

    private companion object {
        const val TAG = "Mailbox"

        /** How much of other people's mail a hub pushes onto a passing phone in one meeting. */
        const val COURIER_HANDOFF = 50

        /** Caps on one exchange, so a long-separated pair of hubs does not sync forever. */
        const val HUB_BATCH = 1000
        const val PEER_BATCH = 500
        const val HAVE_LIST_LIMIT = 4000
    }
}
