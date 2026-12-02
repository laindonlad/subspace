package club.laindon.mesh.data

import kotlinx.coroutines.flow.Flow

/**
 * The store, as the mailbox sees it. Android implements this with Room (`RecordDao` annotates
 * each override with the `@Query` it already had); the desktop node implements it with
 * sqlite-jdbc and the same SQL written out by hand.
 *
 * Both implementations must keep the two properties the rest of the design leans on:
 *
 *  - [insertIfNew] is append-only and ignores a record we already hold, which is what makes
 *    late, out-of-order and repeated delivery all no-ops;
 *  - the local bookkeeping columns (`text`, `deliveredAt`, `readAt`, `courier`, `verified`,
 *    `origin`, `deletedAt`) are never transmitted, so the two stores can disagree about them freely.
 *
 * No default arguments anywhere: Room does not allow them on a DAO method, so callers pass the
 * limits explicitly and the desktop implementation matches.
 */
interface RecordStore {

    // ---- remembering what we are finished with ----

    /** Remember this id until the given time. [exists] and [heldIds] both count it. */
    suspend fun putStub(id: String, until: Long)

    /** Stub the mail and notices [pruneExpired] is about to remove. */
    suspend fun stubExpired(now: Long, until: Long)

    /** Stub every announcement replaced by a newer, verified one; then [deleteSuperseded]. */
    suspend fun stubSuperseded(until: Long)
    suspend fun deleteSuperseded(): Int

    suspend fun pruneStubs(now: Long): Int

    /** Append-only: a record we already hold is never rewritten, so re-delivery is a no-op. */
    suspend fun insertIfNew(record: MeshRecord): Long

    /** Held, or held once and stubbed. */
    suspend fun exists(id: String): Boolean

    /** Ids not to be sent: live records newest first, then stubs. */
    suspend fun heldIds(now: Long, limit: Int): List<String>

    // ---- what to hand a peer ----

    // Ids only, and no limit: what the peer already holds has to be taken out before any limit is
    // applied, or the same first few hide everything behind them for ever.

    // [since] is the peer's noticeboard cut-off: no notice written before it, so joining the mesh
    // does not mean a month of other people's board. Zero is no cut-off. It applies to notices
    // alone — a `keyreg` or `hub` announcement is reused rather than reissued, so it is usually
    // older than the peer, and withholding a key would stop that person's signatures verifying.

    /** Mail addressed to this peer, then anything everyone should have. */
    suspend fun idsForPeer(peer: String, now: Long, since: Long): List<String>

    /** Hubs take everything undelivered: they are the mailboxes of record. Not [me]'s own inbox. */
    suspend fun idsForHub(me: String, now: Long, since: Long): List<String>

    /** Every live receipt: of use to anyone holding the record it is about. */
    suspend fun receiptRefs(now: Long): List<ReceiptRef>

    /** Undelivered records a passing phone could carry onward, counting copies since [since]. */
    suspend fun candidates(peer: String, me: String, now: Long, since: Long): List<Candidate>

    // ---- routing ----

    suspend fun routed(now: Long): List<Routed>

    suspend fun setVia(id: String, via: String)

    /** Keep the nearest band known, unless what we knew is older than [staleBefore]. */
    suspend fun noteReached(id: String, band: Int, at: Long, staleBefore: Long)

    suspend fun markHanded(recordId: String, peer: String, at: Long)

    suspend fun pruneHanded(): Int

    /** [given] of our copies of this have gone to someone else. The one held here always stays. */
    suspend fun spendShares(id: String, given: Int)

    // ---- receipts and late keys ----

    suspend fun receiptsFor(ref: String): List<MeshRecord>

    suspend fun unverifiedFrom(from: String): List<MeshRecord>

    suspend fun markVerified(id: String)

    /** Mail between two other people that this device is holding. */
    suspend fun carriedBetween(from: String, to: String): List<String>

    /** The name in the newest key announcement held from this person. */
    suspend fun announcedName(from: String): String?

    /** The newest key announcement held from this person, proven, from whoever it came by. */
    suspend fun announcement(from: String, now: Long): MeshRecord?

    /** What this device itself wrote, of one kind, newest first. */
    suspend fun ownOfKind(me: String, kind: String, now: Long): List<MeshRecord>

    // ---- reading ----

    fun inbox(me: String): Flow<List<MeshRecord>>
    fun outbox(me: String): Flow<List<MeshRecord>>
    fun notices(now: Long, limit: Int): Flow<List<MeshRecord>>
    suspend fun noticesNow(now: Long, limit: Int): List<MeshRecord>
    suspend fun waitingFor(mailbox: String, now: Long): Int
    fun heldCount(now: Long): Flow<Int>
    suspend fun byId(id: String): MeshRecord?

    // ---- housekeeping ----

    suspend fun markDelivered(id: String, at: Long)
    suspend fun markRead(id: String, at: Long)

    /** At most a few hundred ids at a time: SQLite limits how many one statement can name. */
    suspend fun markAllRead(ids: List<String>, at: Long)
    suspend fun setText(id: String, text: String)
    suspend fun deleteById(id: String)

    /**
     * Take mail to or from [me], or a notice, off this device's screens for good.
     *
     * The row stays as a tombstone, since without its id the next peer would send it again. Mail
     * to [me] has reached its owner, so its body becomes a single byte and it is never offered to
     * anyone again. Mail from [me] loses only the readable text: the sealed body still travels,
     * because deleting our copy must not stop the message arriving. A notice keeps travelling too,
     * because tidying one board must not remove it from others.
     */
    suspend fun deleteForOwner(id: String, me: String, at: Long)

    /** A receipt lets every courier drop its copy of the original. */
    suspend fun dropCourierCopy(refId: String)

    /**
     * Stub the carried mail [pruneCarried] is about to let go of, so that the next peer does not
     * hand it straight back and spend another of its copies on this device.
     *
     * The stub lasts until the record's own expiry, having retired from carrying this message, but
     * no longer than [until]: an unbounded one would let a flood of far-dated records leave this
     * device refusing real mail for ever.
     */
    suspend fun stubCarried(before: Long, until: Long)

    /**
     * Let go of other people's mail received before [before]. Only `mail` held as a courier copy:
     * our own post, mail addressed to us, notices and announcements all stay, and so does
     * everything on a hub, which never calls this.
     */
    suspend fun pruneCarried(before: Long): Int

    suspend fun pruneExpired(now: Long): Int
    suspend fun totalBytes(): Long

    /** What is held for other people: all that the storage cap is about, and all that it can shed. */
    suspend fun courierBytes(): Long

    /**
     * What to shed first. Never our own post. Anything from a sender whose key we do not have, then
     * whoever is taking most room here, then what has been here longest. Not by when a record says
     * it was written: that is whatever its writer put, and a flood would put next year.
     */
    suspend fun shedFirst(limit: Int): List<MeshRecord>

    /** Mail to [me] from everyone the owner has not confirmed. */
    suspend fun strangerMailBytes(me: String): Long

    /** Mail to [me] from one person. */
    suspend fun mailBytesFrom(from: String, me: String): Long
}

interface ContactStore {
    suspend fun put(contact: Contact)
    fun all(): Flow<List<Contact>>
    suspend fun allNow(): List<Contact>
    suspend fun byId(mailboxId: String): Contact?
    suspend fun delete(mailboxId: String)

    // Each changes one column, so that neither undoes a change made elsewhere at the same moment.
    suspend fun setFavourite(mailboxId: String, on: Boolean)
    suspend fun noteSeen(mailboxId: String, at: Long)
    suspend fun setForgotten(mailboxId: String, on: Boolean)

    // ---- the block list ----

    suspend fun block(blocked: Blocked)
    suspend fun unblock(mailboxId: String)
    suspend fun isBlocked(mailboxId: String): Boolean
    fun blocked(): Flow<List<Blocked>>
    suspend fun blockedNow(): List<Blocked>

    // ---- on a hub: what others have asked it to drop ----

    suspend fun putRefused(row: Refused)
    suspend fun clearRefused(owner: String)
    suspend fun refusedAt(owner: String): Long
    suspend fun isRefused(owner: String, sender: String): Boolean
    suspend fun forgetRefused(before: Long)
}
