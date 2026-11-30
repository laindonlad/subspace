package club.laindon.mesh.transport

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Turns bytes that arrive in callbacks into the stream [StreamTransport] reads.
 *
 * BLE GATT delivers writes and notifications in order and without loss, so pouring them into one
 * stream and letting [StreamFraming] find the frame boundaries is all the reassembly there is.
 * Both ends of the BLE link use this, for the same reason the framing is shared.
 *
 * @param timeoutMs how long a read waits for a peer that has gone silent. A little over the sync
 *        layer's 90-second session timeout, so it is the backstop and not the rule.
 */
class QueueInputStream(private val timeoutMs: Long = 120_000L) : InputStream() {

    private val queue = LinkedBlockingQueue<ByteArray>()
    private val waiting = AtomicInteger()
    private var current = END
    private var at = 0

    @Volatile
    private var closed = false

    /** @return false when the peer is sending faster than we can read: hang up on it. */
    fun offer(bytes: ByteArray): Boolean {
        if (closed) return false
        if (bytes.isEmpty()) return true // an empty array is the end marker below
        if (waiting.addAndGet(bytes.size) > MAX_WAITING_BYTES) return false
        queue.put(bytes)
        return true
    }

    /** End of stream, once whatever has already arrived has been read. */
    override fun close() {
        closed = true
        queue.put(END)
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (at >= current.size) {
            val next = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
                ?: throw IOException("nothing heard for " + (timeoutMs / 1000) + "s")
            if (next.isEmpty()) {
                queue.put(END) // stay at end of stream for the next read too
                return -1
            }
            waiting.addAndGet(-next.size)
            current = next
            at = 0
        }
        val n = minOf(length, current.size - at)
        current.copyInto(buffer, offset, at, at + n)
        at += n
        return n
    }

    private companion object {
        val END = ByteArray(0)

        /** Many of the largest frames there are. A well-behaved peer never comes close. */
        const val MAX_WAITING_BYTES = 4 * 1024 * 1024
    }
}
