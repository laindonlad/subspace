package club.laindon.mesh.crypto

import android.content.Context
import android.content.SharedPreferences

/**
 * This device's mailbox identity: one Ed25519 keypair for signing and one X25519 keypair for
 * receiving sealed mail. Created on first run and never changes — the mailbox ID is derived
 * from both public keys, so rotating a key means a new mailbox.
 *
 * TODO before anything real goes through this: move the secret keys into the Android Keystore
 * or EncryptedSharedPreferences. Right now they sit in app-private storage, which keeps them
 * away from other apps but not from a rooted phone or an unlocked-bootloader dump.
 */
class Identity private constructor(
    val signSecret: ByteArray,
    val signPublic: ByteArray,
    val boxSecret: ByteArray,
    val boxPublic: ByteArray,
) {
    /** 128-bit hash of both public keys, hex. The address couriers and hubs route on. */
    val mailboxId: String = mailboxIdFor(signPublic, boxPublic)

    /** Human-shareable form of the same thing, e.g. LDN-7K3F. Display only — never routed on. */
    val shortCode: String = shortCodeFor(mailboxId)

    fun sign(message: ByteArray): ByteArray = CryptoBox.sign(message, signSecret)

    fun open(sealedBox: ByteArray): ByteArray? = CryptoBox.open(sealedBox, boxSecret, boxPublic)

    /** The payload behind the QR code on the "My code" screen. */
    fun contactString(name: String): String =
        listOf(
            "subspace", "1", mailboxId,
            CryptoBox.b64(signPublic), CryptoBox.b64(boxPublic),
            name.replace(':', ' ').trim(),
        ).joinToString(":")

    companion object {
        private const val PREFS = "identity"
        private const val K_SIGN_SK = "sign_sk"
        private const val K_SIGN_PK = "sign_pk"
        private const val K_BOX_SK = "box_sk"
        private const val K_BOX_PK = "box_pk"

        private const val SHORT_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ" // Crockford base32

        @Volatile
        private var cached: Identity? = null

        fun of(context: Context): Identity = cached ?: synchronized(this) {
            cached ?: load(prefs(context)).also { cached = it }
        }

        private fun prefs(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun load(prefs: SharedPreferences): Identity {
            val signSk = prefs.getString(K_SIGN_SK, null)
            val signPk = prefs.getString(K_SIGN_PK, null)
            val boxSk = prefs.getString(K_BOX_SK, null)
            val boxPk = prefs.getString(K_BOX_PK, null)

            if (signSk != null && signPk != null && boxSk != null && boxPk != null) {
                return Identity(
                    CryptoBox.unb64(signSk), CryptoBox.unb64(signPk),
                    CryptoBox.unb64(boxSk), CryptoBox.unb64(boxPk),
                )
            }

            val sign = CryptoBox.newSignKeys()
            val box = CryptoBox.newBoxKeys()
            prefs.edit()
                .putString(K_SIGN_SK, CryptoBox.b64(sign.secret))
                .putString(K_SIGN_PK, CryptoBox.b64(sign.public))
                .putString(K_BOX_SK, CryptoBox.b64(box.secret))
                .putString(K_BOX_PK, CryptoBox.b64(box.public))
                .apply()
            return Identity(sign.secret, sign.public, box.secret, box.public)
        }

        fun mailboxIdFor(signPublic: ByteArray, boxPublic: ByteArray): String =
            CryptoBox.hex(CryptoBox.sha256(signPublic, boxPublic).copyOf(16))

        /** First 20 bits of the mailbox ID as four base32 characters, prefixed LDN-. */
        fun shortCodeFor(mailboxId: String): String {
            val b = CryptoBox.unhex(mailboxId.take(6))
            val bits = ((b[0].toInt() and 0xFF) shl 12) or
                ((b[1].toInt() and 0xFF) shl 4) or
                ((b[2].toInt() and 0xFF) shr 4)
            val sb = StringBuilder("LDN-")
            for (i in 3 downTo 0) sb.append(SHORT_ALPHABET[(bits shr (i * 5)) and 0x1F])
            return sb.toString()
        }
    }
}
