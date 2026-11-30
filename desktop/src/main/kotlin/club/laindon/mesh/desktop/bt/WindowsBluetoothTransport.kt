package club.laindon.mesh.desktop.bt

import club.laindon.mesh.transport.PeerCooldown
import club.laindon.mesh.transport.StreamTransport
import club.laindon.mesh.util.MeshLog
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The PC half of the paired Bluetooth link: the hub calls each paired phone in turn. Phones that
 * are not paired are found and called by [WindowsBleTransport]; nobody has to pair anything.
 *
 * All the initiative is on this side. The phone opens a server socket and waits
 * (`BluetoothSppTransport`), and this walks the Windows pairing list once a minute and dials
 * anything that is not already linked. That split is deliberate — the dialling end is the end
 * doing the work, and the hub is the one plugged into the wall.
 *
 * What a cycle looks like: list paired devices, skip anything linked or still inside its cooldown,
 * open a socket, let [StreamTransport] exchange names and run the sync exchange, hang up. A phone
 * that is out of range, switched off or not running the app costs one failed connect and then
 * sixty seconds of silence.
 *
 * ### If a phone is never called
 *
 * In order of likelihood: it is not paired to this PC in Windows Bluetooth settings; the app's
 * Bluetooth link switch is off on the phone; the phone reports a class of device that is not
 * "phone", in which case set `bluetooth.phones.only = false`; or Bluetooth is off at one end.
 * The status line says which, because [WinBluetooth.describe] turns the Winsock code into a
 * sentence instead of a number.
 */
class WindowsBluetoothTransport(
    private val serviceUuid: UUID = SERVICE_UUID,
    private val phonesOnly: Boolean = true,
    private val dialIntervalMs: Long = 20_000L,
) : StreamTransport("Bluetooth RFCOMM") {

    private val running = AtomicBoolean(false)
    private val cooldown = PeerCooldown()
    private var saidEmpty = false

    /** What the last pass saw, for the UI's Bluetooth tab. */
    @Volatile
    var lastSeen: List<WinBluetooth.PairedDevice> = emptyList()
        private set

    /** mac -> why the last attempt ended, so the window can show it without reading the log. */
    private val outcomes = LinkedHashMap<String, String>()

    val lastOutcomes: Map<String, String> get() = synchronized(outcomes) { LinkedHashMap(outcomes) }

    override fun onStart() {
        val problem = WinBluetooth.available()
        if (problem != null) {
            status("Bluetooth unavailable: " + problem)
            return
        }
        running.set(true)
        val thread = Thread({ dialLoop() }, "subspace-rfcomm-dial")
        thread.isDaemon = true
        thread.start()
        status("Calling paired phones every " + (dialIntervalMs / 1000) + "s")
    }

    override fun onStop() {
        running.set(false)
        cooldown.clear()
    }

    override fun wake() = dialNow()

    /** Try every paired device right now, ignoring the cooldown. The UI's "call now" button. */
    fun dialNow() {
        cooldown.clear()
    }

    private fun dialLoop() {
        while (running.get()) {
            try {
                val devices = WinBluetooth.pairedDevices()
                lastSeen = devices
                if (devices.isEmpty()) {
                    if (!saidEmpty) status("No paired devices, which is fine: phones are found over Bluetooth LE")
                    saidEmpty = true
                }

                for (device in devices) {
                    if (!running.get()) return
                    if (phonesOnly && !device.isPhoneOrComputer) continue
                    if (isLinked(device.mac) || !cooldown.ready(device.mac)) continue
                    cooldown.note(device.mac)
                    dial(device)
                }
            } catch (e: Exception) {
                MeshLog.w(name, "dial pass failed", e)
            }
            Thread.sleep(dialIntervalMs)
        }
    }

    private fun dial(device: WinBluetooth.PairedDevice) {
        val link = try {
            WinBluetooth.connect(device.address, serviceUuid, SESSION_READ_TIMEOUT_MS)
        } catch (e: IOException) {
            note(device, e.message ?: "failed")
            MeshLog.d(name, "no link to " + device.mac + ": " + e.message)
            return
        }

        note(device, "linked")
        // One thread per link. A hub may be talking to several phones at once, and an exchange
        // takes as long as it takes.
        val worker = Thread({
            try {
                runLink(
                    peerId = device.mac,
                    input = RfcommInput(link),
                    output = RfcommOutput(link),
                ) { link.close() }
                note(device, "finished")
            } catch (e: Exception) {
                note(device, e.message ?: "dropped")
            }
        }, "subspace-rfcomm-" + device.mac)
        worker.isDaemon = true
        worker.start()
    }

    private fun note(device: WinBluetooth.PairedDevice, outcome: String) {
        synchronized(outcomes) {
            outcomes[device.mac] = outcome
            while (outcomes.size > 32) outcomes.remove(outcomes.keys.first())
        }
    }

    // ---- streams over a raw socket ---------------------------------------

    /**
     * Winsock gives us `recv`, and the shared framing wants an [InputStream]. `recv` returns 0 at
     * a graceful close, which is the stream's end of file, and -1 on anything else.
     */
    private class RfcommInput(private val link: WinBluetooth.Rfcomm) : InputStream() {

        private val one = ByteArray(1)

        override fun read(): Int {
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            // JNA copies a primitive array back after the call, but it cannot write at an offset,
            // so a read into the middle of a buffer needs a staging array.
            val staging = if (offset == 0) buffer else ByteArray(length)
            val n = link.receive(staging, length)
            if (n == 0) return -1
            if (n < 0) throw IOException(WinBluetooth.describe(link.lastError()))
            if (staging !== buffer) System.arraycopy(staging, 0, buffer, offset, n)
            return n
        }
    }

    private class RfcommOutput(private val link: WinBluetooth.Rfcomm) : OutputStream() {

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            val payload = if (offset == 0 && length == buffer.size) {
                buffer
            } else {
                buffer.copyOfRange(offset, offset + length)
            }
            var written = 0
            while (written < length) {
                // send may take fewer bytes than offered; RFCOMM has a small MTU underneath.
                val chunk = if (written == 0) payload else payload.copyOfRange(written, length)
                val n = link.send(chunk, length - written)
                if (n <= 0) throw IOException(WinBluetooth.describe(link.lastError()))
                written += n
            }
        }
    }

    companion object {
        /**
         * Must be identical to `BluetoothSppTransport.SERVICE_UUID` on the Android side. Change
         * it in one place only and the two will never find each other.
         */
        val SERVICE_UUID: UUID = UUID.fromString("7a3f0b52-5c41-4e8d-9b6a-1d2e3f4a5b6c")

        /** A little over the sync layer's own 90-second session timeout. */
        private const val SESSION_READ_TIMEOUT_MS = 120_000
    }
}
