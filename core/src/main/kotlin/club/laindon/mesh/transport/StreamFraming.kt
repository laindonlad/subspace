package club.laindon.mesh.transport

import club.laindon.mesh.proto.Wire
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Nearby Connections handed us whole payloads. Bluetooth RFCOMM and TCP are byte streams, so
 * every stream transport needs the same answer to "where does this frame end".
 *
 * A four-byte big-endian length followed by that many bytes. Both ends of every stream link —
 * the phone's RFCOMM server socket, the PC's Winsock client, and the TCP transport used to test
 * the two without a radio in the way — share this one implementation, because a framing
 * disagreement between two nodes is the sort of bug that looks like a radio fault for a day.
 *
 * The length is checked against [Wire.MAX_FRAME_BYTES] before a single byte is buffered, so a
 * peer claiming a 2 GB frame costs us nothing but the connection.
 */
object StreamFraming {

    const val HEADER_BYTES = 4

    fun writeFrame(out: OutputStream, frame: ByteArray) {
        require(frame.size <= Wire.MAX_FRAME_BYTES) { "frame too big: " + frame.size }
        val header = ByteArray(HEADER_BYTES)
        header[0] = (frame.size ushr 24).toByte()
        header[1] = (frame.size ushr 16).toByte()
        header[2] = (frame.size ushr 8).toByte()
        header[3] = frame.size.toByte()
        // One write per frame where possible: RFCOMM pays per packet, not per byte.
        synchronized(out) {
            out.write(header + frame)
            out.flush()
        }
    }

    /**
     * Read exactly one frame, blocking until it is complete.
     *
     * @return the frame, or null at a clean end of stream (the peer hung up between frames).
     * @throws java.io.IOException on a truncated frame or an absurd length, both of which mean
     *         this link is finished.
     */
    fun readFrame(input: InputStream): ByteArray? {
        val header = ByteArray(HEADER_BYTES)
        if (!readFully(input, header, allowEofAtStart = true)) return null

        val length = ((header[0].toInt() and 0xFF) shl 24) or
            ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)

        if (length <= 0 || length > Wire.MAX_FRAME_BYTES) {
            throw EOFException("peer announced a " + length + " byte frame")
        }
        val frame = ByteArray(length)
        if (!readFully(input, frame, allowEofAtStart = false)) {
            throw EOFException("stream ended " + length + " bytes into a frame")
        }
        return frame
    }

    private fun readFully(input: InputStream, into: ByteArray, allowEofAtStart: Boolean): Boolean {
        var read = 0
        while (read < into.size) {
            val n = input.read(into, read, into.size - read)
            if (n < 0) {
                // Between frames is a hang-up; part of the way into a header or a frame is a link that broke.
                if (read == 0 && allowEofAtStart) return false
                throw EOFException("stream ended " + read + " bytes into " + into.size)
            }
            read += n
        }
        return true
    }
}
