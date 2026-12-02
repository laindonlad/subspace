package club.laindon.mesh.desktop.store

import club.laindon.mesh.data.Blocked
import club.laindon.mesh.data.Candidate
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.ContactStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.data.ReceiptRef
import club.laindon.mesh.data.RecordStore
import club.laindon.mesh.data.Refused
import club.laindon.mesh.data.Routed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * The desktop store: the same two tables Room creates on the phone, over sqlite-jdbc.
 *
 * The schema below is a hand translation of the annotations on [MeshRecord] and [Contact], and
 * the queries are hand translations of the `@Query` strings on `RecordDao`. That duplication is
 * the price of not making Room a dependency of a Windows console app, and it is the one place in
 * this project where two copies of something have to be kept in step: **if you change a column
 * or a query in `:core` or in `MeshDao.kt`, change it here in the same commit.** Nothing in the
 * wire format depends on it, so a mismatch cannot corrupt a signature — it shows up instead as a
 * node handing a peer the wrong records, which is a good deal harder to notice. Hence the shouting.
 *
 * One connection, serialised behind a mutex. SQLite is happiest that way, a hub does a handful of
 * writes per meeting, and it removes any question about two sync sessions interleaving.
 *
 * [records] and [contacts] are separate objects over that one connection, exactly as Room exposes
 * two DAOs over one database — and necessarily so, since `RecordStore.byId` returns a record
 * while `ContactStore.byId` returns a contact, which one class cannot do at once.
 */
class SqliteStore(databaseFile: File) {

    private val lock = Mutex()
    private val db: Connection

    /**
     * Bumped on every write. The observable queries hang off this, which gives Room's behaviour
     * without Room: anything watching re-runs its query when something changes, and never
     * otherwise.
     */
    private val revision = MutableStateFlow(0L)

    init {
        databaseFile.parentFile?.mkdirs()
        db = DriverManager.getConnection("jdbc:sqlite:" + databaseFile.absolutePath)
        db.autoCommit = true
        db.createStatement().use { statement ->
            // A hub losing power mid-write is the normal case for this project, not the edge one.
            statement.execute("PRAGMA journal_mode=WAL")
            statement.execute("PRAGMA synchronous=NORMAL")
            statement.execute(
                """CREATE TABLE IF NOT EXISTS records (
                     id TEXT NOT NULL PRIMARY KEY,
                     to_mb TEXT NOT NULL,
                     from_mb TEXT NOT NULL,
                     created INTEGER NOT NULL,
                     expires INTEGER NOT NULL,
                     kind TEXT NOT NULL,
                     body BLOB NOT NULL,
                     sig BLOB NOT NULL,
                     receivedAt INTEGER NOT NULL,
                     origin TEXT NOT NULL,
                     "text" TEXT,
                     deliveredAt INTEGER,
                     readAt INTEGER,
                     courier INTEGER NOT NULL,
                     ref TEXT,
                     verified INTEGER NOT NULL,
                     deletedAt INTEGER,
                     via TEXT,
                     reached INTEGER NOT NULL DEFAULT 99,
                     reachedAt INTEGER NOT NULL DEFAULT 0,
                     shares INTEGER NOT NULL DEFAULT 1
                   )"""
            )
            statement.execute("CREATE INDEX IF NOT EXISTS index_records_to_mb ON records (to_mb)")
            statement.execute("CREATE INDEX IF NOT EXISTS index_records_from_mb ON records (from_mb)")
            statement.execute("CREATE INDEX IF NOT EXISTS index_records_expires ON records (expires)")
            statement.execute("CREATE INDEX IF NOT EXISTS index_records_kind ON records (kind)")
            statement.execute("CREATE INDEX IF NOT EXISTS index_records_ref ON records (ref)")
            statement.execute(
                """CREATE TABLE IF NOT EXISTS contacts (
                     mailboxId TEXT NOT NULL PRIMARY KEY,
                     name TEXT NOT NULL,
                     signPublic BLOB NOT NULL,
                     boxPublic BLOB NOT NULL,
                     homeHub TEXT,
                     clubSigned INTEGER NOT NULL,
                     addedAt INTEGER NOT NULL,
                     confirmed INTEGER NOT NULL DEFAULT 0,
                     isHub INTEGER NOT NULL DEFAULT 0,
                     lastMet INTEGER NOT NULL DEFAULT 0,
                     homeHubAt INTEGER NOT NULL DEFAULT 0,
                     favourite INTEGER NOT NULL DEFAULT 0,
                     lastSeen INTEGER NOT NULL DEFAULT 0,
                     hubConfirmed INTEGER NOT NULL DEFAULT 0,
                     proven INTEGER NOT NULL DEFAULT 0,
                     forgotten INTEGER NOT NULL DEFAULT 0
                   )"""
            )
            // The phone's MeshDb migration 1 to 2, for a database made before this column existed.
            fun has(table: String, column: String) =
                statement.executeQuery("PRAGMA table_info($table)").use { r ->
                    generateSequence { if (r.next()) r.getString("name") else null }.any { it == column }
                }
            if (!has("contacts", "confirmed")) {
                statement.execute("ALTER TABLE contacts ADD COLUMN confirmed INTEGER NOT NULL DEFAULT 0")
            }
            // And its migration 2 to 3.
            if (!has("records", "deletedAt")) {
                statement.execute("ALTER TABLE records ADD COLUMN deletedAt INTEGER")
            }
            // And its migration 3 to 4.
            listOf(
                "via TEXT", "reached INTEGER NOT NULL DEFAULT 99", "reachedAt INTEGER NOT NULL DEFAULT 0",
            ).forEach {
                if (!has("records", it.substringBefore(' '))) {
                    statement.execute("ALTER TABLE records ADD COLUMN $it")
                }
            }
            // And its migration 6 to 7.
            if (!has("records", "shares")) {
                statement.execute("ALTER TABLE records ADD COLUMN shares INTEGER NOT NULL DEFAULT 1")
                statement.execute("UPDATE records SET shares = 16 WHERE origin = 'self' AND deliveredAt IS NULL")
            }
            listOf(
                "isHub INTEGER NOT NULL DEFAULT 0",
                "lastMet INTEGER NOT NULL DEFAULT 0", "homeHubAt INTEGER NOT NULL DEFAULT 0",
            ).forEach {
                if (!has("contacts", it.substringBefore(' '))) {
                    statement.execute("ALTER TABLE contacts ADD COLUMN $it")
                }
            }
            // And its migration 7 to 8.
            if (has("contacts", "place")) statement.execute("ALTER TABLE contacts DROP COLUMN place")
            // And its migration 8 to 9.
            if (!has("contacts", "favourite")) {
                statement.execute("ALTER TABLE contacts ADD COLUMN favourite INTEGER NOT NULL DEFAULT 0")
            }
            if (!has("contacts", "lastSeen")) {
                statement.execute("ALTER TABLE contacts ADD COLUMN lastSeen INTEGER NOT NULL DEFAULT 0")
                statement.execute("UPDATE contacts SET lastSeen = strftime('%s', 'now', 'start of day') * 1000")
            }
            // And its migration 9 to 10.
            if (!has("contacts", "hubConfirmed")) {
                statement.execute("ALTER TABLE contacts ADD COLUMN hubConfirmed INTEGER NOT NULL DEFAULT 0")
                statement.execute("UPDATE contacts SET hubConfirmed = 1 WHERE isHub = 1 AND confirmed = 1")
            }
            // And its migration 10 to 11.
            if (!has("contacts", "proven")) {
                statement.execute("ALTER TABLE contacts ADD COLUMN proven INTEGER NOT NULL DEFAULT 0")
            }
            // And its migration 11 to 12.
            if (!has("contacts", "forgotten")) {
                statement.execute("ALTER TABLE contacts ADD COLUMN forgotten INTEGER NOT NULL DEFAULT 0")
            }
            statement.execute(
                "CREATE TABLE IF NOT EXISTS stubs (id TEXT NOT NULL PRIMARY KEY, until INTEGER NOT NULL)"
            )
            statement.execute("CREATE INDEX IF NOT EXISTS index_stubs_until ON stubs (until)")
            // Its migration 5 to 6.
            statement.execute(
                """CREATE TABLE IF NOT EXISTS refused (
                     owner TEXT NOT NULL, sender TEXT NOT NULL, at INTEGER NOT NULL,
                     PRIMARY KEY (owner, sender)
                   )"""
            )
            // Its migration 4 to 5.
            statement.execute(
                """CREATE TABLE IF NOT EXISTS blocked (
                     mailboxId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, at INTEGER NOT NULL
                   )"""
            )
            statement.execute(
                """CREATE TABLE IF NOT EXISTS handed (
                     recordId TEXT NOT NULL, peer TEXT NOT NULL, at INTEGER NOT NULL,
                     PRIMARY KEY (recordId, peer)
                   )"""
            )
        }
    }

    /** The records table, as the mailbox sees it. */
    val records: RecordStore = Records()

    /** The contacts table. */
    val contacts: ContactStore = Contacts()

    fun close() {
        runCatching { db.close() }
    }

    // ---- records ---------------------------------------------------------

    private inner class Records : RecordStore {

        override suspend fun insertIfNew(record: MeshRecord): Long = write {
            // OR IGNORE is Room's OnConflictStrategy.IGNORE: append-only, so a record we already
            // hold is never rewritten and re-delivery costs nothing.
            db.prepareStatement(
                """INSERT OR IGNORE INTO records
                     (id, to_mb, from_mb, created, expires, kind, body, sig,
                      receivedAt, origin, "text", deliveredAt, readAt, courier, ref, verified,
                      deletedAt, via, reached, reachedAt, shares)
                   VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
            ).use { s ->
                s.setString(1, record.id)
                s.setString(2, record.to)
                s.setString(3, record.from)
                s.setLong(4, record.created)
                s.setLong(5, record.expires)
                s.setString(6, record.kind)
                s.setBytes(7, record.body)
                s.setBytes(8, record.sig)
                s.setLong(9, record.receivedAt)
                s.setString(10, record.origin)
                s.setString(11, record.text)
                s.setNullableLong(12, record.deliveredAt)
                s.setNullableLong(13, record.readAt)
                s.setInt(14, if (record.courier) 1 else 0)
                s.setString(15, record.ref)
                s.setInt(16, if (record.verified) 1 else 0)
                s.setNullableLong(17, record.deletedAt)
                s.setString(18, record.via)
                s.setInt(19, record.reached)
                s.setLong(20, record.reachedAt)
                s.setInt(21, record.shares)
                if (s.executeUpdate() > 0) 1L else -1L
            }
        }

        override suspend fun markDelivered(id: String, at: Long) {
            write {
                update(
                    "UPDATE records SET deliveredAt = ? WHERE id = ? AND deliveredAt IS NULL",
                    at, id,
                )
            }
        }

        override suspend fun markRead(id: String, at: Long) {
            write { update("UPDATE records SET readAt = ? WHERE id = ? AND readAt IS NULL", at, id) }
        }

        override suspend fun markAllRead(ids: List<String>, at: Long) {
            val marks = ids.joinToString(",") { "?" }
            write { update("UPDATE records SET readAt = ? WHERE id IN ($marks) AND readAt IS NULL", at, *ids.toTypedArray()) }
        }

        override suspend fun setText(id: String, text: String) {
            write { update("UPDATE records SET \"text\" = ? WHERE id = ?", text, id) }
        }

        override suspend fun deleteById(id: String) {
            write { update("DELETE FROM records WHERE id = ?", id) }
        }

        /** A tombstone: the id stays. One byte, as on the phone. */
        override suspend fun deleteForOwner(id: String, me: String, at: Long) {
            write {
                update(
                    """UPDATE records SET deletedAt = ?,
                         "text" = CASE WHEN kind = 'mail' THEN NULL ELSE "text" END,
                         body = CASE WHEN kind = 'mail' AND to_mb = ? THEN X'00' ELSE body END
                       WHERE id = ? AND deletedAt IS NULL
                         AND (kind = 'notice' OR (kind = 'mail' AND (to_mb = ? OR from_mb = ?)))""",
                    at, me, id, me, me,
                )
            }
        }

        /** A receipt lets every courier drop its copy of the original. */
        override suspend fun dropCourierCopy(refId: String) {
            write { update("DELETE FROM records WHERE id = ? AND courier = 1", refId) }
        }

        override suspend fun stubCarried(before: Long, until: Long) {
            write { update(
                """INSERT OR IGNORE INTO stubs (id, until)
                 SELECT id, MIN(expires, ?) FROM records
                 WHERE courier = 1 AND kind = 'mail' AND receivedAt < ?""",
                until, before,
            ) }
        }

        override suspend fun pruneCarried(before: Long): Int =
            write { update(
                "DELETE FROM records WHERE courier = 1 AND kind = 'mail' AND receivedAt < ?",
                before,
            ) }

        override suspend fun pruneExpired(now: Long): Int =
            write { update("DELETE FROM records WHERE expires <= ?", now) }

        override suspend fun exists(id: String): Boolean = read {
            query(
                """SELECT EXISTS(SELECT 1 FROM records WHERE id = ?)
                 OR EXISTS(SELECT 1 FROM stubs WHERE id = ?)""",
                id, id,
            ) { it.next() && it.getInt(1) != 0 }
        }

        override suspend fun heldIds(now: Long, limit: Int): List<String> = read {
            query(
                """SELECT id FROM (
                 SELECT id, 0 AS rank, created AS stamp FROM records WHERE expires > ?
                 UNION ALL
                 SELECT id, 1 AS rank, until AS stamp FROM stubs WHERE until > ?)
               ORDER BY rank, stamp DESC LIMIT ?""",
                now, now, limit,
            ) { it.strings() }
        }

        override suspend fun putStub(id: String, until: Long) {
            write { update(
                "INSERT OR REPLACE INTO stubs (id, until) VALUES (?, ?)",
                id, until,
            ) }
        }

        override suspend fun stubExpired(now: Long, until: Long) {
            write { update(
                """INSERT OR IGNORE INTO stubs (id, until)
               SELECT id, ? FROM records WHERE expires <= ? AND kind IN ('mail', 'notice')""",
                until, now,
            ) }
        }

        override suspend fun stubSuperseded(until: Long) {
            write { update(
                """INSERT OR IGNORE INTO stubs (id, until)
               SELECT r.id, ? FROM records r WHERE r.kind IN ('keyreg', 'hub') AND EXISTS (
                 SELECT 1 FROM records n WHERE n.kind = r.kind AND n.from_mb = r.from_mb
                   AND n.verified = 1 AND n.created > r.created)""",
                until,
            ) }
        }

        override suspend fun deleteSuperseded(): Int =
            write { update(
                """DELETE FROM records WHERE kind IN ('keyreg', 'hub') AND EXISTS (
                 SELECT 1 FROM records n WHERE n.kind = records.kind AND n.from_mb = records.from_mb
                   AND n.verified = 1 AND n.created > records.created)""",
            ) }

        override suspend fun pruneStubs(now: Long): Int =
            write { update(
                "DELETE FROM stubs WHERE until <= ?",
                now,
            ) }

        override suspend fun idsForPeer(peer: String, now: Long, since: Long): List<String> = read {
            query(
                """SELECT id FROM records
               WHERE expires > ?
                 AND (to_mb = ? OR kind IN ('notice', 'keyreg', 'hub'))
                 AND (kind NOT IN ('mail', 'homehub') OR LENGTH(body) > 1)
                 AND (kind <> 'notice' OR created >= ?)
               ORDER BY CASE WHEN to_mb = ? THEN 0 WHEN kind = 'keyreg' THEN 2 ELSE 1 END,
                 created DESC""",
                now, peer, since, peer,
            ) { it.strings() }
        }

        override suspend fun idsForHub(me: String, now: Long, since: Long): List<String> = read {
            query(
                """SELECT id FROM records
               WHERE expires > ?
                 AND (kind NOT IN ('mail', 'homehub')
                   OR (LENGTH(body) > 1 AND deliveredAt IS NULL AND to_mb <> ?))
                 AND (kind <> 'notice' OR created >= ?)
               ORDER BY CASE WHEN kind = 'keyreg' THEN 1 ELSE 0 END, created DESC""",
                now, me, since,
            ) { it.strings() }
        }

        override suspend fun receiptRefs(now: Long): List<ReceiptRef> = read {
            query(
                "SELECT id, ref FROM records WHERE kind = 'receipt' AND expires > ?",
                now,
            ) { rs -> buildList { while (rs.next()) add(ReceiptRef(rs.getString(1), rs.getString(2))) } }
        }

        override suspend fun candidates(peer: String, me: String, now: Long, since: Long): List<Candidate> = read {
            query(
                """SELECT r.id AS id, r.to_mb AS dest, r.via AS via, r.origin AS origin,
                 r.reached AS reached, r.reachedAt AS reachedAt, r.shares AS shares,
                 (SELECT COUNT(*) FROM handed h WHERE h.recordId = r.id AND h.at > ?) AS copies,
                 EXISTS(SELECT 1 FROM handed h WHERE h.recordId = r.id AND h.peer = ?) AS already
               FROM records r
               WHERE r.expires > ? AND r.kind IN ('mail', 'receipt', 'homehub')
                 AND r.deliveredAt IS NULL AND LENGTH(r.body) > 1
                 AND r.to_mb <> ? AND r.from_mb <> ? AND r.to_mb <> ?
               ORDER BY r.created ASC""",
                since, peer, now, peer, peer, me,
            ) { it.candidates() }
        }

        override suspend fun routed(now: Long): List<Routed> = read {
            query(
                """SELECT id, via, reached, reachedAt FROM records
               WHERE via IS NOT NULL AND expires > ? AND deliveredAt IS NULL""",
                now,
            ) { rs ->
                buildList {
                    while (rs.next()) add(Routed(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getLong(4)))
                }
            }
        }

        override suspend fun setVia(id: String, via: String) {
            write { update(
                "UPDATE records SET via = ? WHERE id = ?",
                via, id,
            ) }
        }

        override suspend fun noteReached(id: String, band: Int, at: Long, staleBefore: Long) {
            write { update(
                """UPDATE records SET reached = ?, reachedAt = ?
               WHERE id = ? AND (reached > ? OR reachedAt < ?)""",
                band, at, id, band, staleBefore,
            ) }
        }

        override suspend fun spendShares(id: String, given: Int) {
            write { update("UPDATE records SET shares = MAX(1, shares - ?) WHERE id = ?", given, id) }
        }

        override suspend fun markHanded(recordId: String, peer: String, at: Long) {
            write { update(
                "INSERT OR REPLACE INTO handed (recordId, peer, at) VALUES (?, ?, ?)",
                recordId, peer, at,
            ) }
        }

        override suspend fun pruneHanded(): Int =
            write { update(
                "DELETE FROM handed WHERE recordId NOT IN (SELECT id FROM records)",
            ) }

        override suspend fun receiptsFor(ref: String): List<MeshRecord> = read {
            query(
                "SELECT * FROM records WHERE kind = 'receipt' AND ref = ?",
                ref,
            ) { it.records() }
        }

        override suspend fun unverifiedFrom(from: String): List<MeshRecord> = read {
            query(
                "SELECT * FROM records WHERE from_mb = ? AND verified = 0 AND LENGTH(body) > 1",
                from,
            ) { it.records() }
        }

        override suspend fun markVerified(id: String) {
            write { update(
                "UPDATE records SET verified = 1 WHERE id = ?",
                id,
            ) }
        }

        override suspend fun carriedBetween(from: String, to: String): List<String> = read {
            query(
                "SELECT id FROM records WHERE from_mb = ? AND to_mb = ? AND kind = 'mail' AND courier = 1",
                from, to,
            ) { it.strings() }
        }

        override suspend fun announcedName(from: String): String? = read {
            query(
                """SELECT "text" FROM records WHERE from_mb = ? AND kind = 'keyreg' AND verified = 1
                   ORDER BY created DESC LIMIT 1""",
                from,
            ) { if (it.next()) it.getString(1) else null }
        }

        override suspend fun announcement(from: String, now: Long): MeshRecord? = read {
            query(
                """SELECT * FROM records WHERE from_mb = ? AND kind = 'keyreg' AND verified = 1
                   AND expires > ? ORDER BY created DESC LIMIT 1""",
                from, now,
            ) { it.records() }.firstOrNull()
        }

        override suspend fun ownOfKind(me: String, kind: String, now: Long): List<MeshRecord> = read {
            query(
                """SELECT * FROM records WHERE from_mb = ? AND origin = 'self' AND kind = ?
                 AND expires > ? ORDER BY created DESC""",
                me, kind, now,
            ) { it.records() }
        }

        /** The hub's web page, which is other people's board too, so our own deletions do not apply. */
        override suspend fun noticesNow(now: Long, limit: Int): List<MeshRecord> = read {
            query(
                """SELECT * FROM records WHERE kind = 'notice' AND expires > ?
                   ORDER BY created DESC LIMIT ?""",
                now, limit,
            ) { it.records() }
        }

        override suspend fun waitingFor(mailbox: String, now: Long): Int = read {
            query(
                """SELECT COUNT(*) FROM records
                   WHERE to_mb = ? AND kind = 'mail' AND expires > ? AND LENGTH(body) > 1""",
                mailbox, now,
            ) { if (it.next()) it.getInt(1) else 0 }
        }

        override suspend fun byId(id: String): MeshRecord? = read {
            query("SELECT * FROM records WHERE id = ?", id) { it.records().firstOrNull() }
        }

        override suspend fun totalBytes(): Long = read {
            query("SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig) + 160), 0) FROM records") {
                if (it.next()) it.getLong(1) else 0L
            }
        }

        override suspend fun courierBytes(): Long = read {
            query("SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig) + 160), 0) FROM records WHERE courier = 1") {
                if (it.next()) it.getLong(1) else 0L
            }
        }

        override suspend fun shedFirst(limit: Int): List<MeshRecord> = read {
            query(
                """SELECT r.* FROM records r JOIN (
             SELECT from_mb AS who, SUM(LENGTH(body) + 224) AS load FROM records WHERE courier = 1 GROUP BY from_mb
           ) s ON s.who = r.from_mb
           WHERE r.courier = 1 ORDER BY r.verified ASC, s.load DESC, r.receivedAt ASC LIMIT ?""",
                limit,
            ) { it.records() }
        }

        override suspend fun strangerMailBytes(me: String): Long = read {
            query(
                """SELECT COALESCE(SUM(LENGTH(body) + 224), 0) FROM records WHERE to_mb = ? AND kind = 'mail'
             AND from_mb NOT IN (SELECT mailboxId FROM contacts WHERE confirmed = 1 OR clubSigned = 1)""",
                me,
            ) { if (it.next()) it.getLong(1) else 0L }
        }

        override suspend fun mailBytesFrom(from: String, me: String): Long = read {
            query("SELECT COALESCE(SUM(LENGTH(body) + 224), 0) FROM records WHERE to_mb = ? AND from_mb = ? AND kind = 'mail'", me, from) {
                if (it.next()) it.getLong(1) else 0L
            }
        }

        override fun inbox(me: String): Flow<List<MeshRecord>> = watch {
            query(
                """SELECT * FROM records
                   WHERE to_mb = ? AND kind = 'mail' AND deletedAt IS NULL
                     AND from_mb NOT IN (SELECT mailboxId FROM blocked)
                   ORDER BY created DESC""",
                me,
            ) { it.records() }
        }

        override fun outbox(me: String): Flow<List<MeshRecord>> = watch {
            query(
                """SELECT * FROM records
                   WHERE from_mb = ? AND kind = 'mail' AND deletedAt IS NULL ORDER BY created DESC""",
                me,
            ) { it.records() }
        }

        override fun notices(now: Long, limit: Int): Flow<List<MeshRecord>> = watch {
            // `now` is captured when the flow is built, exactly as Room's version is.
            query(
                """SELECT * FROM records
                   WHERE kind = 'notice' AND expires > ? AND deletedAt IS NULL
                     AND from_mb NOT IN (SELECT mailboxId FROM blocked)
                   ORDER BY created DESC LIMIT ?""",
                now, limit,
            ) { it.records() }
        }

        override fun heldCount(now: Long): Flow<Int> = watch {
            query(
                "SELECT COUNT(*) FROM records WHERE expires > ? AND (kind <> 'mail' OR LENGTH(body) > 1)",
                now,
            ) {
                if (it.next()) it.getInt(1) else 0
            }
        }
    }

    // ---- contacts --------------------------------------------------------

    private inner class Contacts : ContactStore {

        override suspend fun put(contact: Contact) {
            write {
                db.prepareStatement(
                    """INSERT INTO contacts
                         (mailboxId, name, signPublic, boxPublic, homeHub, clubSigned, addedAt, confirmed,
                          isHub, lastMet, homeHubAt, favourite, lastSeen, hubConfirmed, proven, forgotten)
                       VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                       ON CONFLICT(mailboxId) DO UPDATE SET
                         name = excluded.name,
                         signPublic = excluded.signPublic,
                         boxPublic = excluded.boxPublic,
                         homeHub = excluded.homeHub,
                         clubSigned = excluded.clubSigned,
                         confirmed = excluded.confirmed,
                         isHub = excluded.isHub,
                         lastMet = excluded.lastMet,
                         homeHubAt = excluded.homeHubAt,
                         favourite = excluded.favourite,
                         lastSeen = excluded.lastSeen,
                         hubConfirmed = excluded.hubConfirmed,
                         proven = excluded.proven,
                         forgotten = excluded.forgotten"""
                ).use { s ->
                    s.setString(1, contact.mailboxId)
                    s.setString(2, contact.name)
                    s.setBytes(3, contact.signPublic)
                    s.setBytes(4, contact.boxPublic)
                    s.setString(5, contact.homeHub)
                    s.setInt(6, if (contact.clubSigned) 1 else 0)
                    s.setLong(7, contact.addedAt)
                    s.setInt(8, if (contact.confirmed) 1 else 0)
                    s.setInt(9, if (contact.isHub) 1 else 0)
                    s.setLong(10, contact.lastMet)
                    s.setLong(11, contact.homeHubAt)
                    s.setInt(12, if (contact.favourite) 1 else 0)
                    s.setLong(13, contact.lastSeen)
                    s.setInt(14, if (contact.hubConfirmed) 1 else 0)
                    s.setInt(15, if (contact.proven) 1 else 0)
                    s.setInt(16, if (contact.forgotten) 1 else 0)
                    s.executeUpdate()
                }
            }
        }

        override fun all(): Flow<List<Contact>> = watch {
            query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE ASC") { it.contacts() }
        }

        override suspend fun allNow(): List<Contact> = read {
            query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE ASC") { it.contacts() }
        }

        override suspend fun byId(mailboxId: String): Contact? = read {
            query("SELECT * FROM contacts WHERE mailboxId = ?", mailboxId) {
                it.contacts().firstOrNull()
            }
        }

        override suspend fun delete(mailboxId: String) {
            write { update("DELETE FROM contacts WHERE mailboxId = ?", mailboxId) }
        }

        override suspend fun setFavourite(mailboxId: String, on: Boolean) {
            write { update("UPDATE contacts SET favourite = ? WHERE mailboxId = ?", on, mailboxId) }
        }

        override suspend fun setForgotten(mailboxId: String, on: Boolean) {
            write { update("UPDATE contacts SET forgotten = ? WHERE mailboxId = ?", on, mailboxId) }
        }

        override suspend fun noteSeen(mailboxId: String, at: Long) {
            write { update("UPDATE contacts SET lastSeen = ? WHERE mailboxId = ? AND lastSeen < ?", at, mailboxId, at) }
        }

        override suspend fun block(blocked: Blocked) {
            write {
                update(
                    "INSERT OR REPLACE INTO blocked (mailboxId, name, at) VALUES (?, ?, ?)",
                    blocked.mailboxId, blocked.name, blocked.at,
                )
            }
        }

        override suspend fun unblock(mailboxId: String) {
            write { update("DELETE FROM blocked WHERE mailboxId = ?", mailboxId) }
        }

        override suspend fun isBlocked(mailboxId: String): Boolean = read {
            query("SELECT 1 FROM blocked WHERE mailboxId = ?", mailboxId) { it.next() }
        }

        override fun blocked(): Flow<List<Blocked>> = watch { blockedRows() }

        override suspend fun blockedNow(): List<Blocked> = read { blockedRows() }

        override suspend fun putRefused(row: Refused) {
            write {
                update(
                    "INSERT OR REPLACE INTO refused (owner, sender, at) VALUES (?, ?, ?)",
                    row.owner, row.sender, row.at,
                )
            }
        }

        override suspend fun clearRefused(owner: String) {
            write { update("DELETE FROM refused WHERE owner = ?", owner) }
        }

        override suspend fun refusedAt(owner: String): Long = read {
            query("SELECT COALESCE(MAX(at), 0) FROM refused WHERE owner = ?", owner) {
                if (it.next()) it.getLong(1) else 0L
            }
        }

        override suspend fun isRefused(owner: String, sender: String): Boolean = read {
            query("SELECT 1 FROM refused WHERE owner = ? AND sender = ?", owner, sender) { it.next() }
        }

        override suspend fun forgetRefused(before: Long) {
            write { update("DELETE FROM refused WHERE at < ?", before) }
        }

        private fun blockedRows(): List<Blocked> =
            query("SELECT * FROM blocked ORDER BY name COLLATE NOCASE ASC") { rs ->
                buildList {
                    while (rs.next()) {
                        add(Blocked(rs.getString("mailboxId"), rs.getString("name"), rs.getLong("at")))
                    }
                }
            }
    }

    // ---- plumbing, shared by both ----------------------------------------

    private suspend fun <T> read(block: () -> T): T =
        withContext(Dispatchers.IO) { lock.withLock { block() } }

    private suspend fun <T> write(block: () -> T): T = withContext(Dispatchers.IO) {
        val result = lock.withLock { block() }
        revision.value = revision.value + 1
        result
    }

    /** Re-run [block] whenever anything is written: Room's observable query in miniature. */
    private fun <T> watch(block: () -> T): Flow<T> = revision.map {
        withContext(Dispatchers.IO) { lock.withLock { block() } }
    }

    private fun update(sql: String, vararg args: Any?): Int =
        db.prepareStatement(sql).use { s ->
            s.bind(args)
            s.executeUpdate()
        }

    private fun <T> query(sql: String, vararg args: Any?, read: (ResultSet) -> T): T =
        db.prepareStatement(sql).use { s ->
            s.bind(args)
            s.executeQuery().use { read(it) }
        }

    private fun PreparedStatement.bind(args: Array<out Any?>) {
        args.forEachIndexed { index, value ->
            val at = index + 1
            when (value) {
                null -> setNull(at, Types.NULL)
                is String -> setString(at, value)
                is Int -> setInt(at, value)
                is Long -> setLong(at, value)
                is ByteArray -> setBytes(at, value)
                is Boolean -> setInt(at, if (value) 1 else 0)
                else -> throw IllegalArgumentException("cannot bind a " + value.javaClass.name)
            }
        }
    }

    private fun PreparedStatement.setNullableLong(at: Int, value: Long?) {
        if (value == null) setNull(at, Types.INTEGER) else setLong(at, value)
    }

    private fun ResultSet.records(): List<MeshRecord> = buildList {
        while (next()) {
            add(
                MeshRecord(
                    id = getString("id"),
                    to = getString("to_mb"),
                    from = getString("from_mb"),
                    created = getLong("created"),
                    expires = getLong("expires"),
                    kind = getString("kind"),
                    body = getBytes("body"),
                    sig = getBytes("sig"),
                    receivedAt = getLong("receivedAt"),
                    origin = getString("origin"),
                    text = getString("text"),
                    deliveredAt = nullableLong("deliveredAt"),
                    readAt = nullableLong("readAt"),
                    courier = getInt("courier") != 0,
                    ref = getString("ref"),
                    verified = getInt("verified") != 0,
                    deletedAt = nullableLong("deletedAt"),
                    via = getString("via"),
                    reached = getInt("reached"),
                    reachedAt = getLong("reachedAt"),
                    shares = getInt("shares"),
                )
            )
        }
    }

    private fun ResultSet.strings(): List<String> = buildList { while (next()) add(getString(1)) }

    private fun ResultSet.candidates(): List<Candidate> = buildList {
        while (next()) {
            add(
                Candidate(
                    id = getString("id"),
                    dest = getString("dest"),
                    via = getString("via"),
                    origin = getString("origin"),
                    reached = getInt("reached"),
                    reachedAt = getLong("reachedAt"),
                    copies = getInt("copies"),
                    already = getInt("already") != 0,
                    shares = getInt("shares"),
                )
            )
        }
    }

    private fun ResultSet.contacts(): List<Contact> = buildList {
        while (next()) {
            add(
                Contact(
                    mailboxId = getString("mailboxId"),
                    name = getString("name"),
                    signPublic = getBytes("signPublic"),
                    boxPublic = getBytes("boxPublic"),
                    homeHub = getString("homeHub"),
                    clubSigned = getInt("clubSigned") != 0,
                    addedAt = getLong("addedAt"),
                    confirmed = getInt("confirmed") != 0,
                    isHub = getInt("isHub") != 0,
                    lastMet = getLong("lastMet"),
                    homeHubAt = getLong("homeHubAt"),
                    favourite = getInt("favourite") != 0,
                    lastSeen = getLong("lastSeen"),
                    hubConfirmed = getInt("hubConfirmed") != 0,
                    proven = getInt("proven") != 0,
                    forgotten = getInt("forgotten") != 0,
                )
            )
        }
    }

    /** getLong returns 0 for SQL NULL, and 0 is a real timestamp. Ask explicitly. */
    private fun ResultSet.nullableLong(column: String): Long? {
        val value = getLong(column)
        return if (wasNull()) null else value
    }
}
