package club.laindon.mesh.desktop

import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.LinkCipher
import club.laindon.mesh.proto.Bound
import club.laindon.mesh.proto.HeldFilter
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.transport.StreamFraming
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The crypto, the frozen byte layouts and the stream framing. Each primitive is checked against the
 * published test vector for it, and the sealed box against a second implementation written here from
 * the JDK's own X25519, HMAC and ChaCha20-Poly1305, so that a mistake both in the code and in what
 * the code is believed to do would still be caught.
 *
 * The frozen layouts are written out by hand. If one of those fails, the change has broken every
 * signature ever made with it: put it back.
 */
class CryptoTest {

    private fun hex(s: String) = CryptoBox.unhex(s.replace(" ", ""))

    // ---- the primitives, against their RFCs ------------------------------

    @Test
    fun `Ed25519 gives the RFC 8032 signature`() {
        val secret = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val public = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val expected = hex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"
        )
        assertContentEquals(expected, CryptoBox.sign(ByteArray(0), secret))
        assertTrue(CryptoBox.verify(ByteArray(0), expected, public))
    }

    @Test
    fun `X25519 agrees as RFC 7748 says`() {
        val alice = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val alicePk = hex("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a")
        val bob = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val bobPk = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
        val shared = hex("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742")
        assertContentEquals(shared, CryptoBox.agree(alice, bobPk))
        assertContentEquals(shared, CryptoBox.agree(bob, alicePk))
    }

    @Test
    fun `a public key that agrees on nothing is refused`() {
        // All zeros is a point of small order: every secret agrees with it on zero.
        assertNull(CryptoBox.agree(CryptoBox.newBoxKeys().secret, ByteArray(32)))
        assertNull(CryptoBox.agree(CryptoBox.newBoxKeys().secret, ByteArray(5)))
        assertNull(LinkCipher.of(CryptoBox.newBoxKeys().secret, ByteArray(32), ByteArray(32), ByteArray(32)))
    }

    @Test
    fun `HKDF gives RFC 5869 case 1`() {
        // derive takes its info as text, which the RFC's bytes are not, so the RFC checks the
        // second implementation below and that checks derive.
        val rfc = hkdf(ByteArray(22) { 0x0b }, hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertContentEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            rfc,
        )
        val secret = CryptoBox.randomBytes(32)
        val salt = CryptoBox.randomBytes(64)
        assertContentEquals(
            hkdf(secret, salt, "subspace-link-v1".toByteArray(), 32),
            CryptoBox.derive(secret, salt, "subspace-link-v1", 32),
        )
    }

    @Test
    fun `ChaCha20-Poly1305 agrees with the JDK's`() {
        val key = CryptoBox.randomBytes(32)
        val nonce = CryptoBox.randomBytes(12)
        val text = "the quick brown fox".toByteArray()
        val ours = CryptoBox.aead(true, key, nonce, text)!!
        val jdk = Cipher.getInstance("ChaCha20-Poly1305").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
            doFinal(text)
        }
        assertContentEquals(jdk, ours)
        assertContentEquals(text, CryptoBox.aead(false, key, nonce, ours))
    }

    @Test
    fun `SHA-256 of abc`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CryptoBox.hex(CryptoBox.sha256("abc".toByteArray())),
        )
        // In parts is the same as all at once.
        assertContentEquals(CryptoBox.sha256("abc".toByteArray()), CryptoBox.sha256("a".toByteArray(), "bc".toByteArray()))
    }

    // ---- signatures ------------------------------------------------------

    @Test
    fun `a signature is the JDK's Ed25519, both ways`() {
        val keys = CryptoBox.newSignKeys()
        val text = "signed".toByteArray()
        val factory = KeyFactory.getInstance("Ed25519")
        val jdkPublic = factory.generatePublic(X509EncodedKeySpec(ED25519_SPKI + keys.public))
        val jdkSecret = factory.generatePrivate(PKCS8EncodedKeySpec(ED25519_PKCS8 + keys.secret))

        val ours = CryptoBox.sign(text, keys.secret)
        assertTrue(Signature.getInstance("Ed25519").run { initVerify(jdkPublic); update(text); verify(ours) })
        val theirs = Signature.getInstance("Ed25519").run { initSign(jdkSecret); update(text); sign() }
        assertContentEquals(theirs, ours, "Ed25519 has one signature for a key and a message")
    }

    @Test
    fun `a signature fails for any other message, key or signature, and never throws`() {
        val keys = CryptoBox.newSignKeys()
        val text = "pay Bob 5".toByteArray()
        val sig = CryptoBox.sign(text, keys.secret)
        assertTrue(CryptoBox.verify(text, sig, keys.public))
        assertFalse(CryptoBox.verify("pay Bob 6".toByteArray(), sig, keys.public))
        assertFalse(CryptoBox.verify(text, sig, CryptoBox.newSignKeys().public))
        for (i in sig.indices) {
            val bent = sig.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertFalse(CryptoBox.verify(text, bent, keys.public), "bit flipped at $i")
        }
        assertFalse(CryptoBox.verify(text, sig.copyOf(63), keys.public))
        assertFalse(CryptoBox.verify(text, ByteArray(0), keys.public))
        assertFalse(CryptoBox.verify(text, sig, ByteArray(0)))
        assertFalse(CryptoBox.verify(text, sig, ByteArray(31)))
        assertFalse(CryptoBox.verify(text, ByteArray(64), ByteArray(32)))
    }

    // ---- the sealed box --------------------------------------------------

    @Test
    fun `a sealed box opens with a second implementation of what it says it is`() {
        val keys = CryptoBox.newBoxKeys()
        val text = "meet at the hall at six".toByteArray()
        val sealed = CryptoBox.seal(text, keys.public)

        assertEquals(CryptoBox.SEAL_VERSION, sealed[0])
        val ephPk = sealed.copyOfRange(1, 33)
        val shared = KeyAgreement.getInstance("X25519").run {
            val f = KeyFactory.getInstance("X25519")
            init(f.generatePrivate(PKCS8EncodedKeySpec(X25519_PKCS8 + keys.secret)))
            doPhase(f.generatePublic(X509EncodedKeySpec(X25519_SPKI + ephPk)), true)
            generateSecret()
        }
        val okm = hkdf(shared, ephPk + keys.public, "subspace-sealedbox-v1".toByteArray(), 44)
        val opened = Cipher.getInstance("ChaCha20-Poly1305").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(okm.copyOf(32), "ChaCha20"), IvParameterSpec(okm.copyOfRange(32, 44)))
            doFinal(sealed.copyOfRange(33, sealed.size))
        }
        assertContentEquals(text, opened)
    }

    @Test
    fun `a sealed box opens for its recipient only, and only as it was`() {
        val keys = CryptoBox.newBoxKeys()
        val text = "for you".toByteArray()
        val sealed = CryptoBox.seal(text, keys.public)
        assertEquals(text.size + 49, sealed.size, "49 bytes over")
        assertContentEquals(text, CryptoBox.open(sealed, keys.secret, keys.public))

        val other = CryptoBox.newBoxKeys()
        assertNull(CryptoBox.open(sealed, other.secret, other.public))
        // The recipient's public key is in the derivation, so the right secret with the wrong public fails.
        assertNull(CryptoBox.open(sealed, keys.secret, other.public))
        for (i in sealed.indices) {
            val bent = sealed.copyOf().also { it[i] = (it[i].toInt() xor 0x40).toByte() }
            assertNull(CryptoBox.open(bent, keys.secret, keys.public), "byte $i changed")
        }
        for (n in listOf(0, 1, 33, 48, sealed.size - 1)) {
            assertNull(CryptoBox.open(sealed.copyOf(n), keys.secret, keys.public), "cut to $n")
        }
        assertNull(CryptoBox.open(sealed + 0, keys.secret, keys.public), "one byte added")
    }

    @Test
    fun `the same words sealed twice look nothing alike, and nothing is too short`() {
        val keys = CryptoBox.newBoxKeys()
        val a = CryptoBox.seal("same".toByteArray(), keys.public)
        val b = CryptoBox.seal("same".toByteArray(), keys.public)
        assertFalse(a.contentEquals(b))
        assertFalse(a.copyOfRange(1, 33).contentEquals(b.copyOfRange(1, 33)), "a fresh key each time")
        assertContentEquals(ByteArray(0), CryptoBox.open(CryptoBox.seal(ByteArray(0), keys.public), keys.secret, keys.public))
        val big = CryptoBox.randomBytes(Wire.MAX_BODY_BYTES)
        assertContentEquals(big, CryptoBox.open(CryptoBox.seal(big, keys.public), keys.secret, keys.public))
    }

    @Test
    fun `an identity opens what is sealed to it, and signs as its address says`() {
        val store = MemorySecrets()
        val me = Identity.load(store)
        assertContentEquals("x".toByteArray(), me.open(CryptoBox.seal("x".toByteArray(), me.boxPublic)))
        assertTrue(CryptoBox.verify("y".toByteArray(), me.sign("y".toByteArray()), me.signPublic))
        assertTrue(Identity.keysMatch(me.signPublic, me.boxPublic, me.mailboxId))
        assertFalse(Identity.keysMatch(me.boxPublic, me.signPublic, me.mailboxId), "the order counts")
        val joined = me.signPublic + me.boxPublic
        assertFalse(Identity.keysMatch(joined.copyOf(31), joined.copyOfRange(31, 64), me.mailboxId), "cut elsewhere")
        assertEquals(me.mailboxId, Identity.load(store).mailboxId)
    }

    // ---- one meeting's cipher --------------------------------------------

    private fun pair(): Pair<LinkCipher, LinkCipher> {
        val a = CryptoBox.newBoxKeys()
        val b = CryptoBox.newBoxKeys()
        val helloA = CryptoBox.randomBytes(32)
        val helloB = CryptoBox.randomBytes(32)
        return LinkCipher.of(a.secret, b.public, helloA, helloB)!! to LinkCipher.of(b.secret, a.public, helloB, helloA)!!
    }

    @Test
    fun `a meeting's frames open in order, both ways`() {
        val (a, b) = pair()
        repeat(5) { i ->
            assertContentEquals("a$i".toByteArray(), b.open(a.seal("a$i".toByteArray())))
            assertContentEquals("b$i".toByteArray(), a.open(b.seal("b$i".toByteArray())))
        }
        assertTrue(LinkCipher.isSealed(a.seal(ByteArray(0))))
        assertFalse(LinkCipher.isSealed("{\"t\":\"hello\"}".toByteArray()), "JSON is never taken for sealed")
    }

    @Test
    fun `a frame repeated, skipped, reordered or changed does not open`() {
        run {
            val (a, b) = pair()
            val one = a.seal("1".toByteArray())
            assertNotNull(b.open(one))
            assertNull(b.open(one), "repeated")
        }
        run {
            val (a, b) = pair()
            a.seal("1".toByteArray())
            assertNull(b.open(a.seal("2".toByteArray())), "the first was lost")
        }
        run {
            val (a, b) = pair()
            val one = a.seal("1".toByteArray())
            val two = a.seal("2".toByteArray())
            assertNull(b.open(two), "out of order")
            assertNull(b.open(one), "and the count has moved on")
        }
        run {
            val (a, b) = pair()
            val one = a.seal("1".toByteArray())
            for (i in 1 until one.size) {
                val (a2, b2) = pair()
                val bent = a2.seal("1".toByteArray()).also { it[i] = (it[i].toInt() xor 1).toByte() }
                assertNull(b2.open(bent), "byte $i changed")
            }
            assertNotNull(b.open(one))
        }
    }

    @Test
    fun `a frame goes one way only, and only in its own meeting`() {
        val (a, b) = pair()
        assertNull(a.open(a.seal("mine".toByteArray())), "our own frame sent back")
        val (c, _) = pair()
        assertNull(b.open(c.seal("other".toByteArray())), "from another meeting")
    }

    // ---- frozen layouts --------------------------------------------------

    @Test
    fun `the signing bytes are as they always were`() {
        val body = byteArrayOf(0xfb.toByte(), 0xff.toByte(), 0)
        assertEquals("-_8A", CryptoBox.b64(body), "URL-safe, no padding")
        val bytes = Wire.canonicalBytes("id1", "to1", "from1", 5, 6, "mail", body)
        assertEquals(Wire.PROTOCOL + "\nid1\nto1\nfrom1\n5\n6\nmail\n-_8A", String(bytes, Charsets.UTF_8))

        val id = Wire.idFor("to1", "from1", 5, 6, "mail", body)
        val hash = CryptoBox.hex(CryptoBox.sha256((Wire.PROTOCOL + "\n\nto1\nfrom1\n5\n6\nmail\n-_8A").toByteArray()))
        assertEquals("c0de1d" + hash.take(26), id)
        assertTrue(Wire.isMailboxId(id))
    }

    @Test
    fun `the other signed layouts are as they always were`() {
        assertEquals("homehub/1\nw\nh\n7", String(Wire.homeHubBytes("w", "h", 7)))
        assertEquals("refuse/1\nw\n7\na,b", String(Wire.refuseBytes("w", 7, listOf("a", "b"))))
        assertEquals("hello/1\nm\n-_8", String(Wire.helloBytes("m", byteArrayOf(0xfb.toByte(), 0xff.toByte()))))
        assertEquals(
            "proof/1\nf\nt\n-_8\nAA",
            String(Wire.proofBytes("f", "t", byteArrayOf(0xfb.toByte(), 0xff.toByte()), byteArrayOf(0))),
        )
        val nonce = Wire.newNonce(Wire.REVISION)
        assertTrue(Wire.saysItProves(nonce))
        assertEquals("proves/1", String(nonce.copyOf(8)))
        assertEquals(24, nonce.size)
    }

    @Test
    fun `base64 reads what Android or a person may have written`() {
        val bytes = CryptoBox.randomBytes(100)
        val standard = java.util.Base64.getEncoder().encodeToString(bytes)
        assertContentEquals(bytes, CryptoBox.unb64(standard))
        assertContentEquals(bytes, CryptoBox.unb64(CryptoBox.b64(bytes)))
        assertContentEquals(bytes, CryptoBox.unb64(standard.chunked(20).joinToString("\n")))
        assertFalse(CryptoBox.b64(bytes).any { it in "+/=\n" })
        assertFailsWith<IllegalArgumentException> { CryptoBox.unb64("not base64!") }
    }

    @Test
    fun `hex both ways, and equal only when equal`() {
        val bytes = CryptoBox.randomBytes(16)
        assertContentEquals(bytes, CryptoBox.unhex(CryptoBox.hex(bytes)))
        assertEquals("00ff10", CryptoBox.hex(byteArrayOf(0, -1, 16)))
        assertTrue(CryptoBox.constantTimeEquals(bytes, bytes.copyOf()))
        assertFalse(CryptoBox.constantTimeEquals(bytes, bytes.copyOf().also { it[15] = (it[15] + 1).toByte() }))
        assertFalse(CryptoBox.constantTimeEquals(bytes, bytes.copyOf(15)))
    }

    // ---- the name inside the envelope ------------------------------------

    @Test
    fun `the writer inside is read back exactly, and a near miss is not taken for it`() {
        val me = CryptoBox.hex(CryptoBox.randomBytes(16))
        for (text in listOf("", "hi", "a\n\nb", "‌‍‌", "x".repeat(5000))) {
            assertEquals(text, Bound.read(Bound.add(text, me), me))
        }
        val signed = Bound.add("hi", me)
        assertTrue(signed.substring(2).all { it == '‌' || it == '‍' }, "nothing visible added")
        // One bit of the address changed is somebody else.
        val last = signed.last()
        assertNull(Bound.read(signed.dropLast(1) + (if (last == '‌') '‍' else '‌'), me))
    }

    // ---- what a peer holds -----------------------------------------------

    @Test
    fun `a filter is salted, so a mistake in one meeting is not in the next`() {
        val held = List(3000) { CryptoBox.hex(CryptoBox.randomBytes(16)) }
        val absent = List(20_000) { CryptoBox.hex(CryptoBox.randomBytes(16)) }
        val one = HeldFilter.of(held, CryptoBox.randomBytes(32))
        val two = HeldFilter.of(held, CryptoBox.randomBytes(32))
        assertTrue(held.all { it in one && it in two })
        val wrongOne = absent.filter { it in one }.toSet()
        val wrongTwo = absent.filter { it in two }.toSet()
        assertTrue(wrongOne.size < 40, "about 1 in 1,700, was ${wrongOne.size} in 20,000")
        assertTrue((wrongOne intersect wrongTwo).size <= 1)
        assertFalse("anything" in HeldFilter.from(ByteArray(0), ByteArray(32)), "empty holds nothing")
    }

    // ---- framing ---------------------------------------------------------

    @Test
    fun `frames come out as they went in, and a clean end is not an error`() {
        val out = ByteArrayOutputStream()
        val frames = listOf("a".toByteArray(), ByteArray(Wire.MAX_FRAME_BYTES) { it.toByte() }, byteArrayOf(0))
        frames.forEach { StreamFraming.writeFrame(out, it) }
        val bytes = out.toByteArray()
        assertContentEquals(byteArrayOf(0, 0, 0, 1, 'a'.code.toByte()), bytes.copyOf(5), "big-endian length first")
        val input = ByteArrayInputStream(bytes)
        frames.forEach { assertContentEquals(it, StreamFraming.readFrame(input)) }
        assertNull(StreamFraming.readFrame(input))
    }

    @Test
    fun `a stream cut short or lying about its length ends the link`() {
        val out = ByteArrayOutputStream()
        StreamFraming.writeFrame(out, "hello".toByteArray())
        val whole = out.toByteArray()
        for (n in 1 until whole.size) {
            assertFailsWith<EOFException>("cut at $n") { StreamFraming.readFrame(ByteArrayInputStream(whole.copyOf(n))) }
        }
        fun header(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        for (n in listOf(0, -1, Wire.MAX_FRAME_BYTES + 1, Int.MAX_VALUE)) {
            assertFailsWith<EOFException>("length $n") { StreamFraming.readFrame(ByteArrayInputStream(header(n))) }
        }
        assertFailsWith<IllegalArgumentException> {
            StreamFraming.writeFrame(ByteArrayOutputStream(), ByteArray(Wire.MAX_FRAME_BYTES + 1))
        }
    }

    // ---- helpers ---------------------------------------------------------

    private class MemorySecrets : club.laindon.mesh.crypto.SecretStore {
        private val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun putAll(values: Map<String, String>) { map.putAll(values) }
    }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, size: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < size) {
            mac.update(t); mac.update(info); mac.update(i++.toByte())
            t = mac.doFinal()
            out.write(t)
        }
        return out.toByteArray().copyOf(size)
    }

    private companion object {
        val ED25519_SPKI = CryptoBox.unhex("302a300506032b6570032100")
        val ED25519_PKCS8 = CryptoBox.unhex("302e020100300506032b657004220420")
        val X25519_SPKI = CryptoBox.unhex("302a300506032b656e032100")
        val X25519_PKCS8 = CryptoBox.unhex("302e020100300506032b656e04220420")
    }
}
