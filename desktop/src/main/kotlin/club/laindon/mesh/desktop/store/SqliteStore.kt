package club.laindon.mesh.desktop.store

import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.ContactStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.data.RecordStore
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
                     verified INTEGER NOT NULL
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
                     addedAt INTEGER NOT NULL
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
                      receivedAt, origin, "text", deliveredAt, readAt, courier, ref, verified)
                   VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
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

        override suspend fun setText(id: String, text: String) {
            write { update("UPDATE records SET \"text\" = ? WHERE id = ?", text, id) }
        }

        override suspend fun deleteById(id: String) {
            write { update("DELETE FROM records WHERE id = ?", id) }
        }

        /** A receipt lets every courier drop its copy of the original. */
        override suspend fun dropCourierCopy(refId: String) {
            write { update("DELETE FROM records WHERE id = ? AND courier = 1", refId) }
        }

        override suspend fun pruneExpired(now: Long): Int =
            write { update("DELETE FROM records WHERE expires <= ?", now) }

        override suspend fun exists(id: String): Boolean = read {
            query("SELECT 1 FROM records WHERE id = ? LIMIT 1", id) { it.next() }
        }

        override suspend fun heldIds(now: Long, limit: Int): List<String> = read {
            query("SELECT id FROM records WHERE expires > ? LIMIT ?", now, limit) { rs ->
                buildList { while (rs.next()) add(rs.getString(1)) }
            }
        }

        /** Mail addressed to this peer, plus anything everyone should have. */
        override suspend fun forPeer(peer: String, now: Long, limit: Int): List<MeshRecord> = read {
            query(
                """SELECT * FROM records
                   WHERE expires > ?
                     AND (to_mb = ? OR kind IN ('receipt', 'notice', 'keyreg'))
                   ORDER BY created DESC LIMIT ?""",
                now, peer, limit,
            ) { it.records() }
        }

        /** Hubs take everything: they are the mailboxes of record. */
        override suspend fun everything(now: Long, limit: Int): List<MeshRecord> = read {
            query(
                "SELECT * FROM records WHERE expires > ? ORDER BY created DESC LIMIT ?",
                now, limit,
            ) { it.records() }
        }

        /** Undelivered mail a passing phone could carry onward. */
        override suspend fun courierLoadFor(
            peer: String,
            now: Long,
            limit: Int,
        ): List<MeshRecord> = read {
            query(
                """SELECT * FROM records
                   WHERE expires > ? AND kind = 'mail' AND deliveredAt IS NULL AND to_mb <> ?
                   ORDER BY created ASC LIMIT ?""",
                now, peer, limit,
            ) { it.records() }
        }

        override suspend fun noticesNow(now: Long): List<MeshRecord> = read {
            query(
                """SELECT * FROM records WHERE kind = 'notice' AND expires > ?
                   ORDER BY created DESC LIMIT 100""",
                now,
            ) { it.records() }
        }

        override suspend fun waitingFor(mailbox: String, now: Long): Int = read {
            query(
                "SELECT COUNT(*) FROM records WHERE to_mb = ? AND kind = 'mail' AND expires > ?",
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

        /** Oldest courier mail first: the storage cap sheds other people's post, never our own. */
        override suspend fun oldestCourier(limit: Int): List<MeshRecord> = read {
            query(
                "SELECT * FROM records WHERE courier = 1 ORDER BY created ASC LIMIT ?", limit,
            ) { it.records() }
        }

        override fun inbox(me: String): Flow<List<MeshRecord>> = watch {
            query(
                "SELECT * FROM records WHERE to_mb = ? AND kind = 'mail' ORDER BY created DESC",
                me,
            ) { it.records() }
        }

        override fun outbox(me: String): Flow<List<MeshRecord>> = watch {
            query(
                "SELECT * FROM records WHERE from_mb = ? AND kind = 'mail' ORDER BY created DESC",
                me,
            ) { it.records() }
        }

        override fun notices(now: Long): Flow<List<MeshRecord>> = watch {
            // `now` is captured when the flow is built, exactly as Room's version is.
            query(
                """SELECT * FROM records WHERE kind = 'notice' AND expires > ?
                   ORDER BY created DESC LIMIT 100""",
                now,
            ) { it.records() }
        }

        override fun heldCount(now: Long): Flow<Int> = watch {
            query("SELECT COUNT(*) FROM records WHERE expires > ?", now) {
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
                         (mailboxId, name, signPublic, boxPublic, homeHub, clubSigned, addedAt)
                       VALUES (?,?,?,?,?,?,?)
                       ON CONFLICT(mailboxId) DO UPDATE SET
                         name = excluded.name,
                         signPublic = excluded.signPublic,
                         boxPublic = excluded.boxPublic,
                         homeHub = excluded.homeHub,
                         clubSigned = excluded.clubSigned"""
                ).use { s ->
                    s.setString(1, contact.mailboxId)
                    s.setString(2, contact.name)
                    s.setBytes(3, contact.signPublic)
                    s.setBytes(4, contact.boxPublic)
                    s.setString(5, contact.homeHub)
                    s.setInt(6, if (contact.clubSigned) 1 else 0)
                    s.setLong(7, contact.addedAt)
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
