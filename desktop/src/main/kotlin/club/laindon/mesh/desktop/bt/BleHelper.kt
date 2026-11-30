package club.laindon.mesh.desktop.bt

import club.laindon.mesh.util.MeshLog
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Runs `subspace-ble.exe` and speaks its protocol, which is written out at the top of
 * `SubspaceBle.cs`.
 *
 * The program is built by Gradle and carried in this jar, then copied into the node's data
 * directory to run, so there is nothing separate to install.
 */
internal class BleHelper(private val directory: File, private val events: Events) {

    interface Events {
        fun onStatus(message: String)
        fun onFound(address: Long, addressType: Int, dbm: Int)
        fun onConnected(link: Int)
        fun onData(link: Int, bytes: ByteArray)
        fun onWritten(link: Int)
        fun onClosed(link: Int, reason: String)
    }

    private var process: Process? = null
    private var out: DataOutputStream? = null

    /** Start it and read from it until it ends. Blocks, so give it a thread. */
    fun run() {
        val started = ProcessBuilder(unpack().absolutePath)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        synchronized(this) {
            process = started
            out = DataOutputStream(started.outputStream.buffered())
        }
        try {
            val input = DataInputStream(started.inputStream.buffered())
            while (true) {
                val type = input.read()
                if (type < 0) return
                val link = input.readInt()
                val length = input.readInt()
                if (length < 0 || length > MAX_MESSAGE) throw IOException("bad message from the helper")
                val body = ByteArray(length)
                input.readFully(body)
                try {
                    handle(type.toChar(), link, body)
                } catch (e: Exception) {
                    MeshLog.w(TAG, "helper message failed", e)
                }
            }
        } finally {
            stop()
        }
    }

    private fun handle(type: Char, link: Int, body: ByteArray) {
        when (type) {
            'S' -> events.onStatus(String(body, Charsets.UTF_8))
            'F' -> {
                val b = ByteBuffer.wrap(body)
                events.onFound(b.getLong(), b.get().toInt(), b.get().toInt())
            }
            'C' -> events.onConnected(link)
            'D' -> events.onData(link, body)
            'A' -> events.onWritten(link)
            'X' -> events.onClosed(link, String(body, Charsets.UTF_8))
        }
    }

    fun open(link: Int, address: Long, addressType: Int) =
        send('O', link, ByteBuffer.allocate(9).putLong(address).put(addressType.toByte()).array())

    fun write(link: Int, bytes: ByteArray) = send('W', link, bytes)

    fun close(link: Int) {
        runCatching { send('X', link, ByteArray(0)) }
    }

    /** Closing its input is how the helper is told to go. */
    @Synchronized
    fun stop() {
        runCatching { out?.close() }
        out = null
        process?.destroy()
        process = null
    }

    @Synchronized
    private fun send(type: Char, link: Int, body: ByteArray) {
        val to = out ?: throw IOException("the Bluetooth LE helper is not running")
        to.writeByte(type.code)
        to.writeInt(link)
        to.writeInt(body.size)
        to.write(body)
        to.flush()
    }

    private fun unpack(): File {
        val bytes = BleHelper::class.java.getResourceAsStream("/" + PROGRAM)?.use { it.readBytes() }
            ?: throw IOException("this build has no Bluetooth LE helper; build it on Windows")
        val file = File(directory, PROGRAM)
        if (!file.exists() || !file.readBytes().contentEquals(bytes)) file.writeBytes(bytes)
        return file
    }

    companion object {
        private const val TAG = "BleHelper"
        private const val PROGRAM = "subspace-ble.exe"
        private const val MAX_MESSAGE = 1 shl 20

        /** @return null when it can be used here, or a sentence saying why not. */
        fun available(): String? = when {
            !System.getProperty("os.name", "").startsWith("Windows") ->
                "this Bluetooth LE transport is Windows only"
            BleHelper::class.java.getResource("/" + PROGRAM) == null ->
                "this build has no Bluetooth LE helper; build it on Windows"
            else -> null
        }
    }
}
