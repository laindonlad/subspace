package club.laindon.mesh.proto

import club.laindon.mesh.crypto.CryptoBox
import java.nio.ByteBuffer

/** What a peer says it holds. */
fun interface Held {
    operator fun contains(id: String): Boolean
}

/**
 * The same, in two bytes an id instead of thirty-five: a Bloom filter. It never misses an id that is
 * there, and about one in 1,700 that are not there look as if they are. Such a record waits for the
 * next meeting, where [salt] is different and so is which one that happens to.
 *
 * The salt is also what stops anyone making up an id that hides somebody else's message: it comes
 * from both phones' hellos, so the id would have to be chosen before either was known.
 */
class HeldFilter private constructor(private val salt: ByteArray, val bits: ByteArray) : Held {

    override fun contains(id: String): Boolean {
        var found = bits.isNotEmpty()
        eachBit(id) { if (bits[it ushr 3].toInt() and (1 shl (it and 7)) == 0) found = false }
        return found
    }

    private fun add(id: String) = eachBit(id) {
        bits[it ushr 3] = (bits[it ushr 3].toInt() or (1 shl (it and 7))).toByte()
    }

    private inline fun eachBit(id: String, use: (Int) -> Unit) {
        val size = bits.size * 8L
        if (size == 0L) return
        val hash = ByteBuffer.wrap(CryptoBox.sha256(salt, id.toByteArray(Charsets.UTF_8)))
        val start = hash.getLong()
        val step = hash.getLong() or 1L
        for (i in 0 until HASHES) use(java.lang.Math.floorMod(start + i * step, size).toInt())
    }

    companion object {
        const val BITS_PER_ID = 16
        private const val HASHES = 8

        /** So that up to a hundred or so ids there are as good as no mistakes at all. */
        private const val MIN_BYTES = 512

        fun of(ids: List<String>, salt: ByteArray): HeldFilter =
            HeldFilter(salt, ByteArray(bytesFor(ids.size))).also { f -> ids.forEach(f::add) }

        fun bytesFor(ids: Int): Int = maxOf(MIN_BYTES, ids * BITS_PER_ID / 8)

        fun from(bits: ByteArray, salt: ByteArray) = HeldFilter(salt, bits)

        /** [owner] is the nonce in the hello of whoever made the filter, [reader] the other one's. */
        fun salt(owner: ByteArray, reader: ByteArray): ByteArray = CryptoBox.sha256(
            ("held/1\n" + CryptoBox.b64(owner) + "\n" + CryptoBox.b64(reader)).toByteArray(Charsets.UTF_8)
        )
    }
}
