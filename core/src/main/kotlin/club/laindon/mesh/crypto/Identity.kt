package club.laindon.mesh.crypto

/**
 * This device's mailbox identity: one Ed25519 keypair for signing and one X25519 keypair for
 * receiving sealed mail. Created on first run and never changes — the mailbox ID is derived
 * from both public keys, so rotating a key means a new mailbox.
 *
 * Where the keys are kept is the platform's business, behind [SecretStore]: see the TODO there,
 * which still stands on both Android and the desktop node.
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

    /** The keys as they were made, for a copy kept somewhere safe. See [Companion.load]. */
    fun export(): Map<String, String> = mapOf(
        K_SIGN_SK to CryptoBox.b64(signSecret), K_SIGN_PK to CryptoBox.b64(signPublic),
        K_BOX_SK to CryptoBox.b64(boxSecret), K_BOX_PK to CryptoBox.b64(boxPublic),
    )

    fun open(sealedBox: ByteArray): ByteArray? = CryptoBox.open(sealedBox, boxSecret, boxPublic)

    /** The payload behind the QR code on the "My code" screen. */
    fun contactString(name: String): String =
        listOf(
            "subspace", "1", mailboxId,
            CryptoBox.b64(signPublic), CryptoBox.b64(boxPublic),
            name.replace(':', ' ').trim(),
        ).joinToString(":")

    companion object {
        /**
         * The whole mailbox ID, spaced for reading aloud. For checking a person in front of you:
         * the short code is 20 bits, which a laptop can forge in seconds.
         */
        fun groupedAddress(mailboxId: String): String = mailboxId.chunked(4).joinToString(" ")

        private const val PREFS = "identity"
        private const val K_SIGN_SK = "sign_sk"
        private const val K_SIGN_PK = "sign_pk"
        private const val K_BOX_SK = "box_sk"
        private const val K_BOX_PK = "box_pk"

        private const val SHORT_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ" // Crockford base32

        /** The name each platform's store should use for its own backing file. */
        const val STORE_NAME = PREFS

        /** Load this device's identity, generating one on first run. */
        fun load(store: SecretStore): Identity {
            val signSk = store.get(K_SIGN_SK)
            val signPk = store.get(K_SIGN_PK)
            val boxSk = store.get(K_BOX_SK)
            val boxPk = store.get(K_BOX_PK)

            if (signSk != null && signPk != null && boxSk != null && boxPk != null) {
                return Identity(
                    CryptoBox.unb64(signSk), CryptoBox.unb64(signPk),
                    CryptoBox.unb64(boxSk), CryptoBox.unb64(boxPk),
                )
            }

            // Half an identity is a damaged one. Making another over the top would lose it for good.
            check(listOf(signSk, signPk, boxSk, boxPk).all { it == null }) {
                "Some of this device's keys are missing. Put back a copy of them before starting Subspace."
            }
            val sign = CryptoBox.newSignKeys()
            val box = CryptoBox.newBoxKeys()
            store.putAll(
                mapOf(
                    K_SIGN_SK to CryptoBox.b64(sign.secret),
                    K_SIGN_PK to CryptoBox.b64(sign.public),
                    K_BOX_SK to CryptoBox.b64(box.secret),
                    K_BOX_PK to CryptoBox.b64(box.public),
                )
            )
            return Identity(sign.secret, sign.public, box.secret, box.public)
        }

        /**
         * The address is the hash of the two keys run together, so the lengths are part of the check:
         * the same bytes cut in another place give the same address and two keys that do not work.
         */
        fun keysMatch(signPublic: ByteArray, boxPublic: ByteArray, mailboxId: String): Boolean =
            signPublic.size == KEY_BYTES && boxPublic.size == KEY_BYTES &&
                mailboxIdFor(signPublic, boxPublic) == mailboxId

        const val KEY_BYTES = 32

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
