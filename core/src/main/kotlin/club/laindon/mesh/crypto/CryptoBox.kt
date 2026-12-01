package club.laindon.mesh.crypto

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64 as JdkBase64

/**
 * All the maths in one place, using BouncyCastle's lightweight API (no JCE provider, no JNI).
 *
 * Signatures: Ed25519, detached, over the canonical record bytes (see [club.laindon.mesh.proto.Wire]).
 *
 * Encryption: a sealed box equivalent to libsodium's `crypto_box_seal`, built from primitives
 * BouncyCastle ships:
 *
 *     ephemeral X25519 keypair  ->  X25519(eph_sk, recipient_pk) = shared
 *     HKDF-SHA256(shared, salt = eph_pk || recipient_pk, info = "subspace-sealedbox-v1")
 *         -> 32-byte ChaCha20-Poly1305 key + 12-byte nonce
 *     output = 0x01 || eph_pk (32) || ChaCha20-Poly1305(plaintext)
 *
 * Properties that matter here: the recipient's key alone is enough to send (no prior exchange),
 * the sender is anonymous inside the envelope (authorship comes from the outer Ed25519 signature),
 * and every message gets a fresh key and nonce. Overhead is 49 bytes.
 */
object CryptoBox {

    const val SEAL_VERSION: Byte = 1
    private const val HKDF_INFO = "subspace-sealedbox-v1"

    private val rng = SecureRandom()

    // ---- key generation -------------------------------------------------

    class SignKeys(val secret: ByteArray, val public: ByteArray)
    class BoxKeys(val secret: ByteArray, val public: ByteArray)

    fun newSignKeys(): SignKeys {
        val sk = Ed25519PrivateKeyParameters(rng)
        return SignKeys(sk.encoded, sk.generatePublicKey().encoded)
    }

    fun newBoxKeys(): BoxKeys {
        val sk = X25519PrivateKeyParameters(rng)
        return BoxKeys(sk.encoded, sk.generatePublicKey().encoded)
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    // ---- signing --------------------------------------------------------

    fun sign(message: ByteArray, signSecret: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(signSecret, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verify(message: ByteArray, signature: ByteArray, signPublic: ByteArray): Boolean =
        try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(signPublic, 0))
            signer.update(message, 0, message.size)
            signer.verifySignature(signature)
        } catch (e: Exception) {
            false
        }

    // ---- sealed box -----------------------------------------------------

    fun seal(plaintext: ByteArray, recipientBoxPublic: ByteArray): ByteArray {
        val ephSk = X25519PrivateKeyParameters(rng)
        val ephPk = ephSk.generatePublicKey().encoded

        val shared = ByteArray(X25519Agreement().agreementSize)
        X25519Agreement().apply {
            init(ephSk)
            calculateAgreement(X25519PublicKeyParameters(recipientBoxPublic, 0), shared, 0)
        }

        val (key, nonce) = deriveKeyAndNonce(shared, ephPk, recipientBoxPublic)
        shared.fill(0)

        val aead = ChaCha20Poly1305()
        aead.init(true, AEADParameters(KeyParameter(key), 128, nonce))
        val sealed = ByteArray(aead.getOutputSize(plaintext.size))
        var n = aead.processBytes(plaintext, 0, plaintext.size, sealed, 0)
        n += aead.doFinal(sealed, n)
        key.fill(0)

        return ByteArray(1 + ephPk.size + n).also {
            it[0] = SEAL_VERSION
            System.arraycopy(ephPk, 0, it, 1, ephPk.size)
            System.arraycopy(sealed, 0, it, 1 + ephPk.size, n)
        }
    }

    /** @return the plaintext, or null if this is not for us / has been tampered with. */
    fun open(sealedBox: ByteArray, boxSecret: ByteArray, boxPublic: ByteArray): ByteArray? {
        if (sealedBox.size < 1 + 32 + 16 || sealedBox[0] != SEAL_VERSION) return null
        return try {
            val ephPk = sealedBox.copyOfRange(1, 33)
            val body = sealedBox.copyOfRange(33, sealedBox.size)

            val shared = ByteArray(X25519Agreement().agreementSize)
            X25519Agreement().apply {
                init(X25519PrivateKeyParameters(boxSecret, 0))
                calculateAgreement(X25519PublicKeyParameters(ephPk, 0), shared, 0)
            }

            val (key, nonce) = deriveKeyAndNonce(shared, ephPk, boxPublic)
            shared.fill(0)

            val aead = ChaCha20Poly1305()
            aead.init(false, AEADParameters(KeyParameter(key), 128, nonce))
            val out = ByteArray(aead.getOutputSize(body.size))
            var n = aead.processBytes(body, 0, body.size, out, 0)
            n += aead.doFinal(out, n)
            key.fill(0)

            if (n == out.size) out else out.copyOf(n)
        } catch (e: Exception) {
            null // bad MAC, wrong recipient, truncated frame
        }
    }

    private fun deriveKeyAndNonce(
        shared: ByteArray,
        ephPublic: ByteArray,
        recipientPublic: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val salt = ephPublic + recipientPublic
        val out = ByteArray(44)
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(shared, salt, HKDF_INFO.toByteArray()))
            generateBytes(out, 0, out.size)
        }
        return out.copyOfRange(0, 32) to out.copyOfRange(32, 44)
    }

    // ---- for one meeting, see LinkCipher --------------------------------

    const val KEY_BYTES = 32

    /** Null if [public] is not a key, or one of the few that agree on nothing. */
    fun agree(secret: ByteArray, public: ByteArray): ByteArray? = try {
        val shared = ByteArray(X25519Agreement().agreementSize)
        X25519Agreement().apply {
            init(X25519PrivateKeyParameters(secret, 0))
            calculateAgreement(X25519PublicKeyParameters(public, 0), shared, 0)
        }
        shared
    } catch (e: Exception) {
        null
    }

    fun derive(secret: ByteArray, salt: ByteArray, info: String, size: Int): ByteArray = ByteArray(size).also {
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(secret, salt, info.toByteArray()))
            generateBytes(it, 0, it.size)
        }
    }

    /** ChaCha20-Poly1305. A key and a nonce are used together once. Null if it does not open. */
    fun aead(seal: Boolean, key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray? = try {
        val cipher = ChaCha20Poly1305()
        cipher.init(seal, AEADParameters(KeyParameter(key), 128, nonce))
        val out = ByteArray(cipher.getOutputSize(data.size))
        var n = cipher.processBytes(data, 0, data.size, out, 0)
        n += cipher.doFinal(out, n)
        if (n == out.size) out else out.copyOf(n)
    } catch (e: Exception) {
        null
    }

    // ---- hashing and encodings -----------------------------------------

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update(it) }
        return digest.digest()
    }

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("0123456789abcdef"[(b.toInt() shr 4) and 0xF])
            .append("0123456789abcdef"[b.toInt() and 0xF])
        return sb.toString()
    }

    fun unhex(s: String): ByteArray =
        ByteArray(s.length / 2) { ((s[it * 2].digitToInt(16) shl 4) or s[it * 2 + 1].digitToInt(16)).toByte() }

    /**
     * URL-safe base64 with no padding and no line breaks — byte-for-byte what
     * `android.util.Base64` produced with `NO_WRAP or NO_PADDING or URL_SAFE`, which it has to be:
     * [club.laindon.mesh.proto.Wire.canonicalBytes] base64s the body before signing it, so a
     * change here would invalidate every signature ever made.
     */
    fun b64(bytes: ByteArray): String = URL_ENCODER.encodeToString(bytes)

    /**
     * Lenient on the way in, like Android's decoder was: a contact code may have been typed,
     * pasted or round-tripped through something that used the standard `+/` alphabet, and padding
     * may or may not have survived. Anything genuinely malformed throws, and every caller that
     * handles untrusted input already wraps this in a try.
     */
    fun unb64(s: String): ByteArray {
        val cleaned = StringBuilder(s.length)
        for (c in s) when (c) {
            '+' -> cleaned.append('-')
            '/' -> cleaned.append('_')
            '=', '\n', '\r', ' ', '\t' -> Unit
            else -> cleaned.append(c)
        }
        return URL_DECODER.decode(cleaned.toString())
    }

    private val URL_ENCODER = JdkBase64.getUrlEncoder().withoutPadding()
    private val URL_DECODER = JdkBase64.getUrlDecoder()

    /** Constant-time compare, for anything derived from a secret. */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}
