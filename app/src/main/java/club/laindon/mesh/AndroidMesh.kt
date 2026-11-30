package club.laindon.mesh

import android.content.Context
import android.util.Log
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.SecretStore
import club.laindon.mesh.data.MeshDb
import club.laindon.mesh.util.MeshLog

/**
 * Where the shared mesh meets Android.
 *
 * `:core` takes its store, its settings and its keys as constructor arguments so it can run on a
 * PC as well as a phone. This is the file that supplies Android's answers: Room, SharedPreferences
 * and logcat. The equivalent file on the desktop side is `DesktopNode`.
 */
object AndroidMesh {

    @Volatile
    private var cached: Mailbox? = null

    /**
     * The one [Mailbox] the process shares, so the service and the UI look at the same store and
     * the same identity.
     */
    fun mailbox(context: Context): Mailbox {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: build(context.applicationContext).also { cached = it }
        }
    }

    private fun build(app: Context): Mailbox {
        installLogSink()
        val db = MeshDb.of(app)
        return Mailbox(
            records = db.records(),
            contacts = db.contacts(),
            prefs = Prefs(app),
            me = Identity.load(AndroidSecretStore(app)),
        )
    }

    /**
     * Send the shared code's logging to logcat, so the one command worth knowing during a field
     * test keeps working unchanged:
     *
     *     adb logcat -s NearbyTransport:V BleGatt:V SyncEngine:V Mailbox:V MeshService:V
     */
    fun installLogSink() {
        MeshLog.sink = object : MeshLog.Sink {
            override fun log(level: Char, tag: String, message: String, error: Throwable?) {
                when (level) {
                    'D' -> Log.d(tag, message, error)
                    'I' -> Log.i(tag, message, error)
                    'W' -> Log.w(tag, message, error)
                    else -> Log.e(tag, message, error)
                }
            }
        }
    }
}

/**
 * App-private SharedPreferences. Same storage the keys were in before the split, under the same
 * file name, so an install that already has an identity keeps it — a new mailbox ID would mean a
 * new address and another trip to the club to re-register.
 *
 * The Keystore TODO on [SecretStore] still stands.
 */
private class AndroidSecretStore(context: Context) : SecretStore {

    private val p = context.applicationContext
        .getSharedPreferences(Identity.STORE_NAME, Context.MODE_PRIVATE)

    override fun get(key: String): String? = p.getString(key, null)

    override fun putAll(values: Map<String, String>) {
        val edit = p.edit()
        values.forEach { (k, v) -> edit.putString(k, v) }
        // commit, not apply: if the process dies between generating a keypair and writing it, the
        // next run would generate a different mailbox ID and the first one's mail is unreadable.
        edit.commit()
    }
}
