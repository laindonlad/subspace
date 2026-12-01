package club.laindon.mesh

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.SecretStore
import club.laindon.mesh.data.MeshDb
import club.laindon.mesh.util.MeshLog
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
 * new address and another trip in person to re-register.
 *
 * Each is encrypted with a key the phone's Keystore holds and never gives out, so what is on the flash is
 * no use without the phone. Where the Keystore does not work they are kept as they always were.
 */
private class AndroidSecretStore(context: Context) : SecretStore {

    private val p = context.applicationContext
        .getSharedPreferences(Identity.STORE_NAME, Context.MODE_PRIVATE)

    init {
        // From before this: encrypt what is there, if all of it can be read back.
        val open = p.all.mapNotNull { (k, v) -> (v as? String)?.takeIf { !it.startsWith(MARK) }?.let { k to it } }.toMap()
        if (open.isNotEmpty()) runCatching {
            val sealed = open.mapValues { (_, v) -> seal(v) }
            check(sealed.all { (k, v) -> unseal(v) == open[k] })
            store(sealed)
        }.onFailure { MeshLog.w(TAG, "keys left as they were", it) }
    }

    /**
     * Throws rather than answer null, which would be taken for a new phone and given a new address. Some
     * makers' Keystores fail now and then, so it is asked more than once.
     */
    override fun get(key: String): String? {
        val value = p.getString(key, null) ?: return null
        if (!value.startsWith(MARK)) return value
        var failure: Exception? = null
        repeat(TRIES) {
            try {
                return unseal(value)
            } catch (e: Exception) {
                failure = e
                Thread.sleep(RETRY_MS)
            }
        }
        throw IllegalStateException("This phone would not give back the key to its own mailbox", failure)
    }

    override fun putAll(values: Map<String, String>) = store(
        runCatching { values.mapValues { (_, v) -> seal(v) }.also { all -> check(all.all { (k, v) -> unseal(v) == values[k] }) } }
            .onFailure { MeshLog.w(TAG, "the Keystore does not work here", it) }
            .getOrDefault(values)
    )

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key(make = true))
        return MARK + CryptoBox.b64(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    private fun unseal(value: String): String {
        val bytes = CryptoBox.unb64(value.removePrefix(MARK))
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(make = false), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    }

    private fun key(make: Boolean): SecretKey {
        val keys = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(make) { "the Keystore has no key of ours" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }

    private fun store(values: Map<String, String>) {
        val edit = p.edit()
        values.forEach { (k, v) -> edit.putString(k, v) }
        // commit, not apply: if the process dies between generating a keypair and writing it, the
        // next run would generate a different mailbox ID and the first one's mail is unreadable.
        edit.commit()
    }

    private companion object {
        const val TAG = "AndroidMesh"
        const val MARK = "ks1:"
        const val ALIAS = "subspace-identity"
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TRIES = 5
        const val RETRY_MS = 300L
    }
}
