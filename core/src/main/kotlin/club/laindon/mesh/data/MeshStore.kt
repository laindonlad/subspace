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
 *    `origin`) are never transmitted, so the two stores can disagree about them freely.
 *
 * No default arguments anywhere: Room does not allow them on a DAO method, so callers pass the
 * limits explicitly and the desktop implementation matches.
 */
interface RecordStore {

    /** Append-only: a record we already hold is never rewritten, so re-delivery is a no-op. */
    suspend fun insertIfNew(record: MeshRecord): Long

    suspend fun exists(id: String): Boolean

    suspend fun heldIds(now: Long, limit: Int): List<String>

    // ---- what to hand a peer ----

    /** Mail addressed to this peer, plus anything everyone should have. */
    suspend fun forPeer(peer: String, now: Long, limit: Int): List<MeshRecord>

    /** Hubs take everything: they are the mailboxes of record. */
    suspend fun everything(now: Long, limit: Int): List<MeshRecord>

    /** Undelivered mail a passing phone could carry onward. */
    suspend fun courierLoadFor(peer: String, now: Long, limit: Int): List<MeshRecord>

    // ---- reading ----

    fun inbox(me: String): Flow<List<MeshRecord>>
    fun outbox(me: String): Flow<List<MeshRecord>>
    fun notices(now: Long): Flow<List<MeshRecord>>
    suspend fun noticesNow(now: Long): List<MeshRecord>
    suspend fun waitingFor(mailbox: String, now: Long): Int
    fun heldCount(now: Long): Flow<Int>
    suspend fun byId(id: String): MeshRecord?

    // ---- housekeeping ----

    suspend fun markDelivered(id: String, at: Long)
    suspend fun markRead(id: String, at: Long)
    suspend fun setText(id: String, text: String)
    suspend fun deleteById(id: String)

    /** A receipt lets every courier drop its copy of the original. */
    suspend fun dropCourierCopy(refId: String)

    suspend fun pruneExpired(now: Long): Int
    suspend fun totalBytes(): Long

    /** Oldest courier mail first: the storage cap sheds other people's post, never our own. */
    suspend fun oldestCourier(limit: Int): List<MeshRecord>
}

interface ContactStore {
    suspend fun put(contact: Contact)
    fun all(): Flow<List<Contact>>
    suspend fun allNow(): List<Contact>
    suspend fun byId(mailboxId: String): Contact?
    suspend fun delete(mailboxId: String)
}
