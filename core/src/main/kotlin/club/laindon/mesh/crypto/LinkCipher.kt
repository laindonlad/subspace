package club.laindon.mesh.crypto

/**
 * One meeting's encryption, from the moment each side has proved who it is. Every frame is sealed with a
 * key that only these two devices have and only for this meeting, so that nobody listening sees who is
 * writing to whom, and nobody in between can add a frame of their own to somebody else's meeting.
 *
 * The links are ordered and lossless, so the count of frames is the nonce and is not sent: a frame lost,
 * repeated or changed fails to open, and that is the end of the link. Not thread safe; one reader uses it.
 */
class LinkCipher private constructor(private val sendKey: ByteArray, private val receiveKey: ByteArray) {

    private var sent = 0L
    private var received = 0L

    fun seal(frame: ByteArray): ByteArray =
        byteArrayOf(MARK) + CryptoBox.aead(true, sendKey, nonce(sent++), frame)!!

    /** Null if it is not the next frame from the other side. */
    fun open(frame: ByteArray): ByteArray? {
        if (!isSealed(frame)) return null
        return CryptoBox.aead(false, receiveKey, nonce(received++), frame.copyOfRange(1, frame.size))
    }

    private fun nonce(count: Long) = ByteArray(12).also { java.nio.ByteBuffer.wrap(it).putLong(4, count) }

    companion object {
        /** Never the first byte of JSON. */
        private const val MARK: Byte = 1

        fun isSealed(frame: ByteArray): Boolean = frame.isNotEmpty() && frame[0] == MARK

        /**
         * @param mine our secret for this meeting, and [theirs] the public one in the peer's hello.
         * @param helloOut,helloIn the hashes of both hellos, which are what both sides signed.
         * @return null if the peer's key is not one that can be agreed with.
         */
        fun of(mine: ByteArray, theirs: ByteArray, helloOut: ByteArray, helloIn: ByteArray): LinkCipher? {
            val shared = CryptoBox.agree(mine, theirs) ?: return null
            fun key(from: ByteArray, to: ByteArray) =
                CryptoBox.derive(shared, from + to, "subspace-link-v1", CryptoBox.KEY_BYTES)
            return LinkCipher(key(helloOut, helloIn), key(helloIn, helloOut)).also { shared.fill(0) }
        }
    }
}
