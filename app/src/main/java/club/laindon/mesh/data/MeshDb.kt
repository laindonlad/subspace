package club.laindon.mesh.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MeshRecord::class, Contact::class, Stub::class, Handed::class, Blocked::class, Refused::class,
    ],
    version = 12,
    exportSchema = false,
)
abstract class MeshDb : RoomDatabase() {
    abstract fun records(): RecordDao
    abstract fun contacts(): ContactDao

    companion object {
        /** Without this, the destructive fallback below would wipe the phone's mail on upgrade. */
        private val ADD_CONFIRMED = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN confirmed INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val ADD_DELETED_AT = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE records ADD COLUMN deletedAt INTEGER")
            }
        }

        private val ADD_ROUTING = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE records ADD COLUMN via TEXT")
                db.execSQL("ALTER TABLE records ADD COLUMN reached INTEGER NOT NULL DEFAULT 99")
                db.execSQL("ALTER TABLE records ADD COLUMN reachedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE contacts ADD COLUMN isHub INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE contacts ADD COLUMN place TEXT")
                db.execSQL("ALTER TABLE contacts ADD COLUMN lastMet INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE contacts ADD COLUMN homeHubAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS stubs (id TEXT NOT NULL, until INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_stubs_until ON stubs (until)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS handed (recordId TEXT NOT NULL, peer TEXT NOT NULL, " +
                        "at INTEGER NOT NULL, PRIMARY KEY(recordId, peer))"
                )
            }
        }

        private val ADD_BLOCKED = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS blocked (mailboxId TEXT NOT NULL, name TEXT NOT NULL, " +
                        "at INTEGER NOT NULL, PRIMARY KEY(mailboxId))"
                )
            }
        }

        private val ADD_REFUSED = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS refused (owner TEXT NOT NULL, sender TEXT NOT NULL, " +
                        "at INTEGER NOT NULL, PRIMARY KEY(owner, sender))"
                )
            }
        }

        /** What this phone wrote and has not seen delivered starts again with a full set of copies. */
        private val ADD_SHARES = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE records ADD COLUMN shares INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE records SET shares = 16 WHERE origin = 'self' AND deliveredAt IS NULL")
            }
        }

        /**
         * Hub positions are gone, and so is the column that held them. Rebuilt rather than dropped,
         * because older phones' SQLite has no DROP COLUMN.
         */
        private val DROP_PLACE = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val columns = "mailboxId, name, signPublic, boxPublic, homeHub, clubSigned, addedAt, " +
                    "confirmed, isHub, lastMet, homeHubAt"
                db.execSQL(
                    "CREATE TABLE contacts_new (mailboxId TEXT NOT NULL, name TEXT NOT NULL, " +
                        "signPublic BLOB NOT NULL, boxPublic BLOB NOT NULL, homeHub TEXT, " +
                        "clubSigned INTEGER NOT NULL, addedAt INTEGER NOT NULL, " +
                        "confirmed INTEGER NOT NULL DEFAULT 0, isHub INTEGER NOT NULL DEFAULT 0, " +
                        "lastMet INTEGER NOT NULL DEFAULT 0, homeHubAt INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(mailboxId))"
                )
                db.execSQL("INSERT INTO contacts_new ($columns) SELECT $columns FROM contacts")
                db.execSQL("DROP TABLE contacts")
                db.execSQL("ALTER TABLE contacts_new RENAME TO contacts")
            }
        }

        /** Everyone already known counts as seen today, or the update itself would empty the list. */
        private val ADD_FAVOURITE = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN favourite INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE contacts ADD COLUMN lastSeen INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE contacts SET lastSeen = strftime('%s', 'now', 'start of day') * 1000")
            }
        }

        /** A hub that was known as one when this was installed was confirmed as one. */
        private val ADD_HUB_CONFIRMED = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN hubConfirmed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE contacts SET hubConfirmed = 1 WHERE isHub = 1 AND confirmed = 1")
            }
        }

        private val ADD_PROVEN = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN proven INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val ADD_FORGOTTEN = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN forgotten INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var instance: MeshDb? = null

        fun of(context: Context): MeshDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, MeshDb::class.java, "mesh.db",
            ).addMigrations(ADD_CONFIRMED, ADD_DELETED_AT, ADD_ROUTING, ADD_BLOCKED, ADD_REFUSED, ADD_SHARES, DROP_PLACE, ADD_FAVOURITE, ADD_HUB_CONFIRMED, ADD_PROVEN, ADD_FORGOTTEN)
                // No destructive fallback: a migration forgotten here must stop the app, not wipe people's mail.
                .build().also { instance = it }
        }
    }
}
