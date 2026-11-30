package club.laindon.mesh.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordDao {

    /** Append-only: a record we already hold is never rewritten, so re-delivery is a no-op. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(record: MeshRecord): Long

    @Query("SELECT EXISTS(SELECT 1 FROM records WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("SELECT id FROM records WHERE expires > :now LIMIT :limit")
    suspend fun heldIds(now: Long, limit: Int): List<String>

    // ---- what to hand a peer ----

    /** Mail addressed to this peer, plus anything everyone should have. */
    @Query(
        """SELECT * FROM records
           WHERE expires > :now
             AND (to_mb = :peer OR kind IN ('receipt', 'notice', 'keyreg'))
           ORDER BY created DESC LIMIT :limit"""
    )
    suspend fun forPeer(peer: String, now: Long, limit: Int): List<MeshRecord>

    /** Hubs take everything: they are the mailboxes of record. */
    @Query("SELECT * FROM records WHERE expires > :now ORDER BY created DESC LIMIT :limit")
    suspend fun everything(now: Long, limit: Int): List<MeshRecord>

    /** Undelivered mail a passing phone could carry onward. */
    @Query(
        """SELECT * FROM records
           WHERE expires > :now AND kind = 'mail' AND deliveredAt IS NULL AND to_mb <> :peer
           ORDER BY created ASC LIMIT :limit"""
    )
    suspend fun courierLoadFor(peer: String, now: Long, limit: Int): List<MeshRecord>

    // ---- reading ----

    @Query(
        """SELECT * FROM records
           WHERE to_mb = :me AND kind = 'mail' ORDER BY created DESC"""
    )
    fun inbox(me: String): Flow<List<MeshRecord>>

    @Query(
        """SELECT * FROM records
           WHERE from_mb = :me AND kind = 'mail' ORDER BY created DESC"""
    )
    fun outbox(me: String): Flow<List<MeshRecord>>

    @Query("SELECT * FROM records WHERE kind = 'notice' AND expires > :now ORDER BY created DESC LIMIT 100")
    fun notices(now: Long): Flow<List<MeshRecord>>

    @Query("SELECT * FROM records WHERE kind = 'notice' AND expires > :now ORDER BY created DESC LIMIT 100")
    suspend fun noticesNow(now: Long): List<MeshRecord>

    @Query("SELECT COUNT(*) FROM records WHERE to_mb = :mailbox AND kind = 'mail' AND expires > :now")
    suspend fun waitingFor(mailbox: String, now: Long): Int

    @Query("SELECT COUNT(*) FROM records WHERE expires > :now")
    fun heldCount(now: Long): Flow<Int>

    @Query("SELECT * FROM records WHERE id = :id")
    suspend fun byId(id: String): MeshRecord?

    // ---- housekeeping ----

    @Query("UPDATE records SET deliveredAt = :at WHERE id = :id AND deliveredAt IS NULL")
    suspend fun markDelivered(id: String, at: Long)

    @Query("UPDATE records SET readAt = :at WHERE id = :id AND readAt IS NULL")
    suspend fun markRead(id: String, at: Long)

    @Query("UPDATE records SET text = :text WHERE id = :id")
    suspend fun setText(id: String, text: String)

    @Query("DELETE FROM records WHERE id = :id")
    suspend fun deleteById(id: String)

    /** A receipt lets every courier drop its copy of the original. */
    @Query("DELETE FROM records WHERE id = :refId AND courier = 1")
    suspend fun dropCourierCopy(refId: String)

    @Query("DELETE FROM records WHERE expires <= :now")
    suspend fun pruneExpired(now: Long): Int

    @Query("SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig) + 160), 0) FROM records")
    suspend fun totalBytes(): Long

    /** Oldest courier mail first: the storage cap sheds other people's post, never our own. */
    @Query("SELECT * FROM records WHERE courier = 1 ORDER BY created ASC LIMIT :limit")
    suspend fun oldestCourier(limit: Int): List<MeshRecord>
}

@Dao
interface ContactDao {
    @Upsert
    suspend fun put(contact: Contact)

    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE ASC")
    fun all(): Flow<List<Contact>>

    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE ASC")
    suspend fun allNow(): List<Contact>

    @Query("SELECT * FROM contacts WHERE mailboxId = :mailboxId")
    suspend fun byId(mailboxId: String): Contact?

    @Query("DELETE FROM contacts WHERE mailboxId = :mailboxId")
    suspend fun delete(mailboxId: String)
}
