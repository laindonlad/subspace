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

    @Query(
        """SELECT EXISTS(SELECT 1 FROM records WHERE id = :id)
             OR EXISTS(SELECT 1 FROM stubs WHERE id = :id)"""
    )
    override suspend fun exists(id: String): Boolean

    @Query(
        """SELECT id FROM (
             SELECT id, 0 AS rank, created AS stamp FROM records WHERE expires > :now
             UNION ALL
             SELECT id, 1 AS rank, until AS stamp FROM stubs WHERE until > :now)
           ORDER BY rank, stamp DESC LIMIT :limit"""
    )
    override suspend fun heldIds(now: Long, limit: Int): List<String>

    // ---- what to hand a peer ----

    @Query(
        "INSERT OR REPLACE INTO stubs (id, until) VALUES (:id, :until)"
    )
    override suspend fun putStub(id: String, until: Long)

    @Query(
        """INSERT OR IGNORE INTO stubs (id, until)
           SELECT id, :until FROM records WHERE expires <= :now AND kind IN ('mail', 'notice')"""
    )
    override suspend fun stubExpired(now: Long, until: Long)

    @Query(
        """INSERT OR IGNORE INTO stubs (id, until)
           SELECT r.id, :until FROM records r WHERE r.kind IN ('keyreg', 'hub') AND EXISTS (
             SELECT 1 FROM records n WHERE n.kind = r.kind AND n.from_mb = r.from_mb
               AND n.verified = 1 AND n.created > r.created)"""
    )
    override suspend fun stubSuperseded(until: Long)

    @Query(
        """DELETE FROM records WHERE kind IN ('keyreg', 'hub') AND EXISTS (
             SELECT 1 FROM records n WHERE n.kind = records.kind AND n.from_mb = records.from_mb
               AND n.verified = 1 AND n.created > records.created)"""
    )
    override suspend fun deleteSuperseded(): Int

    @Query(
        "DELETE FROM stubs WHERE until <= :now"
    )
    override suspend fun pruneStubs(now: Long): Int

    @Query(
        """SELECT id FROM records
           WHERE expires > :now
             AND (to_mb = :peer OR kind IN ('notice', 'keyreg', 'hub'))
             AND (kind NOT IN ('mail', 'homehub') OR LENGTH(body) > 1)
             AND (kind <> 'notice' OR created >= :since)
           ORDER BY CASE WHEN to_mb = :peer THEN 0 WHEN kind = 'keyreg' THEN 2 ELSE 1 END,
             created DESC"""
    )
    override suspend fun idsForPeer(peer: String, now: Long, since: Long): List<String>

    @Query(
        """SELECT id FROM records
           WHERE expires > :now
             AND (kind NOT IN ('mail', 'homehub')
               OR (LENGTH(body) > 1 AND deliveredAt IS NULL AND to_mb <> :me))
             AND (kind <> 'notice' OR created >= :since)
           ORDER BY CASE WHEN kind = 'keyreg' THEN 1 ELSE 0 END, created DESC"""
    )
    override suspend fun idsForHub(me: String, now: Long, since: Long): List<String>

    @Query(
        "SELECT id, ref FROM records WHERE kind = 'receipt' AND expires > :now"
    )
    override suspend fun receiptRefs(now: Long): List<ReceiptRef>

    @Query(
        """SELECT r.id AS id, r.to_mb AS dest, r.via AS via, r.origin AS origin,
             r.reached AS reached, r.reachedAt AS reachedAt, r.shares AS shares,
             (SELECT COUNT(*) FROM handed h WHERE h.recordId = r.id AND h.at > :since) AS copies,
             EXISTS(SELECT 1 FROM handed h WHERE h.recordId = r.id AND h.peer = :peer) AS already
           FROM records r
           WHERE r.expires > :now AND r.kind IN ('mail', 'receipt', 'homehub')
             AND r.deliveredAt IS NULL AND LENGTH(r.body) > 1
             AND r.to_mb <> :peer AND r.from_mb <> :peer AND r.to_mb <> :me
           ORDER BY r.created ASC"""
    )
    override suspend fun candidates(peer: String, me: String, now: Long, since: Long): List<Candidate>

    @Query(
        """SELECT id, via, reached, reachedAt FROM records
           WHERE via IS NOT NULL AND expires > :now AND deliveredAt IS NULL"""
    )
    override suspend fun routed(now: Long): List<Routed>

    @Query(
        "UPDATE records SET via = :via WHERE id = :id"
    )
    override suspend fun setVia(id: String, via: String)

    @Query(
        """UPDATE records SET reached = :band, reachedAt = :at
           WHERE id = :id AND (reached > :band OR reachedAt < :staleBefore)"""
    )
    override suspend fun noteReached(id: String, band: Int, at: Long, staleBefore: Long)

    @Query(
        "INSERT OR REPLACE INTO handed (recordId, peer, at) VALUES (:recordId, :peer, :at)"
    )
    override suspend fun markHanded(recordId: String, peer: String, at: Long)

    @Query("UPDATE records SET shares = MAX(1, shares - :given) WHERE id = :id")
    override suspend fun spendShares(id: String, given: Int)

    @Query(
        "DELETE FROM handed WHERE recordId NOT IN (SELECT id FROM records)"
    )
    override suspend fun pruneHanded(): Int

    @Query(
        "SELECT * FROM records WHERE kind = 'receipt' AND ref = :ref"
    )
    override suspend fun receiptsFor(ref: String): List<MeshRecord>

    @Query(
        "SELECT * FROM records WHERE from_mb = :from AND verified = 0 AND LENGTH(body) > 1"
    )
    override suspend fun unverifiedFrom(from: String): List<MeshRecord>

    @Query(
        "UPDATE records SET verified = 1 WHERE id = :id"
    )
    override suspend fun markVerified(id: String)

    @Query("SELECT id FROM records WHERE from_mb = :from AND to_mb = :to AND kind = 'mail' AND courier = 1")
    override suspend fun carriedBetween(from: String, to: String): List<String>

    @Query(
        """SELECT text FROM records WHERE from_mb = :from AND kind = 'keyreg' AND verified = 1
             ORDER BY created DESC LIMIT 1"""
    )
    override suspend fun announcedName(from: String): String?

    @Query(
        """SELECT * FROM records WHERE from_mb = :from AND kind = 'keyreg' AND verified = 1
             AND expires > :now ORDER BY created DESC LIMIT 1"""
    )
    override suspend fun announcement(from: String, now: Long): MeshRecord?

    @Query(
        """SELECT * FROM records WHERE from_mb = :me AND origin = 'self' AND kind = :kind
             AND expires > :now ORDER BY created DESC"""
    )
    override suspend fun ownOfKind(me: String, kind: String, now: Long): List<MeshRecord>

    // ---- reading ----

    @Query(
        """SELECT * FROM records
           WHERE to_mb = :me AND kind = 'mail' AND deletedAt IS NULL
             AND from_mb NOT IN (SELECT mailboxId FROM blocked)
           ORDER BY created DESC"""
    )
    override fun inbox(me: String): Flow<List<MeshRecord>>

    @Query(
        """SELECT * FROM records
           WHERE from_mb = :me AND kind = 'mail' AND deletedAt IS NULL ORDER BY created DESC"""
    )
    override fun outbox(me: String): Flow<List<MeshRecord>>

    @Query(
        """SELECT * FROM records
           WHERE kind = 'notice' AND expires > :now AND deletedAt IS NULL
             AND from_mb NOT IN (SELECT mailboxId FROM blocked)
           ORDER BY created DESC LIMIT :limit"""
    )
    override fun notices(now: Long, limit: Int): Flow<List<MeshRecord>>

    /** The hub's web page, which is other people's board too, so our own deletions do not apply. */
    @Query("SELECT * FROM records WHERE kind = 'notice' AND expires > :now ORDER BY created DESC LIMIT :limit")
    override suspend fun noticesNow(now: Long, limit: Int): List<MeshRecord>

    @Query(
        """SELECT COUNT(*) FROM records
           WHERE to_mb = :mailbox AND kind = 'mail' AND expires > :now AND LENGTH(body) > 1"""
    )
    override suspend fun waitingFor(mailbox: String, now: Long): Int

    @Query("SELECT COUNT(*) FROM records WHERE expires > :now AND (kind <> 'mail' OR LENGTH(body) > 1)")
    override fun heldCount(now: Long): Flow<Int>

    @Query("SELECT * FROM records WHERE id = :id")
    override suspend fun byId(id: String): MeshRecord?

    // ---- housekeeping ----

    @Query("UPDATE records SET deliveredAt = :at WHERE id = :id AND deliveredAt IS NULL")
    override suspend fun markDelivered(id: String, at: Long)

    @Query("UPDATE records SET readAt = :at WHERE id = :id AND readAt IS NULL")
    override suspend fun markRead(id: String, at: Long)

    @Query("UPDATE records SET readAt = :at WHERE id IN (:ids) AND readAt IS NULL")
    override suspend fun markAllRead(ids: List<String>, at: Long)

    @Query("UPDATE records SET text = :text WHERE id = :id")
    override suspend fun setText(id: String, text: String)

    @Query("DELETE FROM records WHERE id = :id")
    override suspend fun deleteById(id: String)

    /** A tombstone: the id stays. One byte, because Android reads an empty blob as null. */
    @Query(
        """UPDATE records SET deletedAt = :at,
             text = CASE WHEN kind = 'mail' THEN NULL ELSE text END,
             body = CASE WHEN kind = 'mail' AND to_mb = :me THEN X'00' ELSE body END
           WHERE id = :id AND deletedAt IS NULL
             AND (kind = 'notice' OR (kind = 'mail' AND (to_mb = :me OR from_mb = :me)))"""
    )
    override suspend fun deleteForOwner(id: String, me: String, at: Long)

    /** A receipt lets every courier drop its copy of the original. */
    @Query("DELETE FROM records WHERE id = :refId AND courier = 1")
    override suspend fun dropCourierCopy(refId: String)

    @Query(
        """INSERT OR IGNORE INTO stubs (id, until)
           SELECT id, MIN(expires, :until) FROM records
           WHERE courier = 1 AND kind = 'mail' AND receivedAt < :before"""
    )
    override suspend fun stubCarried(before: Long, until: Long)

    @Query("DELETE FROM records WHERE courier = 1 AND kind = 'mail' AND receivedAt < :before")
    override suspend fun pruneCarried(before: Long): Int

    @Query("DELETE FROM records WHERE expires <= :now")
    override suspend fun pruneExpired(now: Long): Int

    @Query("SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig) + 160), 0) FROM records")
    override suspend fun totalBytes(): Long

    @Query("SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig) + 160), 0) FROM records WHERE courier = 1")
    override suspend fun courierBytes(): Long

    @Query(
        """SELECT r.* FROM records r JOIN (
             SELECT from_mb AS who, SUM(LENGTH(body) + 224) AS load FROM records WHERE courier = 1 GROUP BY from_mb
           ) s ON s.who = r.from_mb
           WHERE r.courier = 1 ORDER BY r.verified ASC, s.load DESC, r.receivedAt ASC LIMIT :limit"""
    )
    override suspend fun shedFirst(limit: Int): List<MeshRecord>

    @Query(
        """SELECT COALESCE(SUM(LENGTH(body) + 224), 0) FROM records WHERE to_mb = :me AND kind = 'mail'
             AND from_mb NOT IN (SELECT mailboxId FROM contacts WHERE confirmed = 1 OR clubSigned = 1)"""
    )
    override suspend fun strangerMailBytes(me: String): Long

    @Query("SELECT COALESCE(SUM(LENGTH(body) + 224), 0) FROM records WHERE to_mb = :me AND from_mb = :from AND kind = 'mail'")
    override suspend fun mailBytesFrom(from: String, me: String): Long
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

    @Query("UPDATE contacts SET favourite = :on WHERE mailboxId = :mailboxId")
    override suspend fun setFavourite(mailboxId: String, on: Boolean)

    @Query("UPDATE contacts SET lastSeen = :at WHERE mailboxId = :mailboxId AND lastSeen < :at")
    override suspend fun noteSeen(mailboxId: String, at: Long)

    @Query("UPDATE contacts SET forgotten = :on WHERE mailboxId = :mailboxId")
    override suspend fun setForgotten(mailboxId: String, on: Boolean)

    @Upsert
    override suspend fun block(blocked: Blocked)

    @Query("DELETE FROM blocked WHERE mailboxId = :mailboxId")
    override suspend fun unblock(mailboxId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM blocked WHERE mailboxId = :mailboxId)")
    override suspend fun isBlocked(mailboxId: String): Boolean

    @Query("SELECT * FROM blocked ORDER BY name COLLATE NOCASE ASC")
    override fun blocked(): Flow<List<Blocked>>

    @Query("SELECT * FROM blocked ORDER BY name COLLATE NOCASE ASC")
    override suspend fun blockedNow(): List<Blocked>

    @Upsert
    override suspend fun putRefused(row: Refused)

    @Query("DELETE FROM refused WHERE owner = :owner")
    override suspend fun clearRefused(owner: String)

    @Query("SELECT COALESCE(MAX(at), 0) FROM refused WHERE owner = :owner")
    override suspend fun refusedAt(owner: String): Long

    @Query("SELECT EXISTS(SELECT 1 FROM refused WHERE owner = :owner AND sender = :sender)")
    override suspend fun isRefused(owner: String, sender: String): Boolean

    @Query("DELETE FROM refused WHERE at < :before")
    override suspend fun forgetRefused(before: Long)
}
