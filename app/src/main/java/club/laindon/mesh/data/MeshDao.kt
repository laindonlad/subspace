package club.laindon.mesh.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Room's half of [RecordStore]. The SQL is the contract: `SqliteStore` in the desktop module runs
 * the same statements by hand, so a change to a query here wants the same change there, or a
 * phone and the PC hub will quietly disagree about what to hand a peer.
 *
 * Every method is an override with the `@Query` it always had — Room requires an annotation on
 * each abstract method, inherited or not.
 */
@Dao
interface RecordDao : RecordStore {

    /** Append-only: a record we already hold is never rewritten, so re-delivery is a no-op. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    override suspend fun insertIfNew(record: MeshRecord): Long

    @Query("SELECT EXISTS(SELECT 1 FROM records WHERE id = :id)")
    override suspend fun exists(id: String): Boolean

    @Query("SELECT id FROM records WHERE expires > :now LIMIT :limit")
    override suspend fun heldIds(now: Long, limit: Int): List<String>

    // ---- what to hand a peer ----

    /** Mail addressed to this peer, plus anything everyone should have. */
    @Query(
        """SELECT * FROM records
           WHERE expires > :now
             AND (to_mb = :peer OR kind IN ('receipt', 'notice', 'keyreg'))
           ORDER BY created DESC LIMIT :limit"""
    )
    override suspend fun forPeer(peer: String, now: Long, limit: Int): List<MeshRecord>

    /** Hubs take everything: they are the mailboxes of record. */
    @Query("SELECT * FROM records WHERE expires > :now ORDER BY created DESC LIMIT :limit")
    override suspend fun everything(now: Long, limit: Int): List<MeshRecord>

    /** Undelivered mail a passing phone could carry onward. */
    @Query(
        """SELECT * FROM records
           WHERE expires > :now AND kind = 'mail' AND deliveredAt IS NULL AND to_mb <> :peer
           ORDER BY created ASC LIMIT :limit"""
    )
    override suspend fun courierLoadFor(peer: String, now: Long, limit: Int): List<MeshRecord>

    // ---- reading ----

    @Query(
        """SELECT * FROM records
           WHERE to_mb = :me AND kind = 'mail' ORDER BY created DESC"""
    )
    override fun inbox(me: String): Flow<List<MeshRecord>>

    @Query(
        """SELECT * FROM records
           WHERE from_mb = :me AND kind = 'mail' ORDER BY created DESC"""
    )
    override fun outbox(me: String): Flow<List<MeshRecord>>

    @Query("SELECT * FROM records WHERE kind = 'notice' AND expires > :now ORDER BY created DESC LIMIT 100")
    override fun notices(now: Long): Flow<List<MeshRecord>>

    @Query("SELECT * FROM records WHERE kind = 'notice' AND expires > :now ORDER BY created DESC LIMIT 100")
    override suspend fun noticesNow(now: Long): List<MeshRecord>

    @Query("SELECT COUNT(*) FROM records WHERE to_mb = :mailbox AND kind = 'mail' AND expires > :now")
    override suspend fun waitingFor(mailbox: String, now: Long): Int

    @Query("SELECT COUNT(*) FROM records WHERE expires > :now")
    override fun heldCount(now: Long): Flow<Int>

    @Query("SELECT * FROM records WHERE id = :id")
    override suspend fun byId(id: String): MeshRecord?

    // ---- housekeeping ----

    @Query("UPDATE records SET deliveredAt = :at WHERE id = :id AND deliveredAt IS NULL")
    override suspend fun markDelivered(id: String, at: Long)

    @Query("UPDATE records SET readAt = :at WHERE id = :id AND readAt IS NULL")
    override suspend fun markRead(id: String, at: Long)

    @Query("UPDATE records SET text = :text WHERE id = :id")
    override suspend fun setText(id: String, text: String)

    @Query("DELETE FROM records WHERE id = :id")
    override suspend fun deleteById(id: String)

    /** A receipt lets every courier drop its copy of the original. */
    @Query("DELETE FROM records WHERE id = :refId AND courier = 1")
    override suspend fun dropCourierCopy(refId: String)

    @Query("DELETE FROM records WHERE expires <= :now")
    override suspend fun pruneExpired(now: Long): Int

    @Query("SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig) + 160), 0) FROM records")
    override suspend fun totalBytes(): Long

    /** Oldest courier mail first: the storage cap sheds other people's post, never our own. */
    @Query("SELECT * FROM records WHERE courier = 1 ORDER BY created ASC LIMIT :limit")
    override suspend fun oldestCourier(limit: Int): List<MeshRecord>
}

@Dao
interface ContactDao : ContactStore {
    @Upsert
    override suspend fun put(contact: Contact)

    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE ASC")
    override fun all(): Flow<List<Contact>>

    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE ASC")
    override suspend fun allNow(): List<Contact>

    @Query("SELECT * FROM contacts WHERE mailboxId = :mailboxId")
    override suspend fun byId(mailboxId: String): Contact?

    @Query("DELETE FROM contacts WHERE mailboxId = :mailboxId")
    override suspend fun delete(mailboxId: String)
}
