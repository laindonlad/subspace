package club.laindon.mesh.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import club.laindon.mesh.util.MeshLog
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Classic Bluetooth RFCOMM, so a PC can reach this phone.
 *
 * Nearby Connections is Google Play services and has no PC implementation, so a Windows or N100
 * hub cannot see a phone through it at all. This is the transport the two platforms share. It
 * runs *alongside* [NearbyTransport] under a [MultiTransport], because Nearby is still the right
 * way for two phones to find each other.
 *
 * ### The phone only ever listens
 *
 * This opens a server socket with an SDP service record and waits. It never scans, never
 * discovers and never dials, which is deliberate on three counts:
 *
 *  - **Permissions.** Listening needs only `BLUETOOTH_CONNECT`. Classic discovery would drag in
 *    `BLUETOOTH_SCAN` and, below Android 12, location — the permission minefield that already
 *    makes Nearby silently do nothing when one is missing.
 *  - **Power.** An idle server socket costs almost nothing. A discovery loop is a 12-second
 *    inquiry that saturates the channel for everyone else in the room.
 *  - **It removes the tiebreak problem.** If both ends dialled, every meeting would open two
 *    sockets and need a rule for which to keep. Here the PC dials and the phone answers, which
 *    is also the right way round for power: the hub is the thing on mains.
 *
 * Windows resolves the service UUID to an RFCOMM channel over SDP by itself, so the record this
 * registers is the whole of the addressing.
 *
 * ### Pairing
 *
 * The devices must be paired before Windows can open *this* link. Nobody needs to: a PC finds
 * phones over [BleGattTransport] with no pairing at all. This one stays as the faster link for
 * phones that happen to be paired, and for PCs or phones whose BLE does not work.
 *
 * The listen is *insecure* in Bluetooth's sense (no link-level authentication demanded on the
 * incoming connection), which stops a pairing dialog appearing on a phone in someone's pocket
 * halfway through a field test. It costs nothing that matters here: every record is signed, mail
 * is sealed to the recipient's key, and the signed hello is what decides whether a peer is real.
 * An attacker who gets a socket open gets to exchange public records and nothing else.
 */
class BluetoothSppTransport(context: Context) : StreamTransport("Bluetooth RFCOMM") {

    private val app = context.applicationContext
    private val running = AtomicBoolean(false)
    private var server: BluetoothServerSocket? = null

    @Suppress("DEPRECATION") // getDefaultAdapter: the BluetoothManager route needs API 18+ anyway
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()

    @SuppressLint("MissingPermission") // MainActivity gathers BLUETOOTH_CONNECT before we start
    override fun onStart() {
        val adapter = this.adapter
        if (adapter == null) {
            status("No Bluetooth hardware on this phone")
            return
        }
        running.set(true)
        val thread = Thread({ acceptLoop(adapter) }, "subspace-rfcomm-accept")
        thread.isDaemon = true
        thread.start()
    }

    override fun onStop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
    }

    @SuppressLint("MissingPermission")
    private fun acceptLoop(adapter: BluetoothAdapter) {
        while (running.get()) {
            try {
                if (!adapter.isEnabled) {
                    // Not fatal: the service outlives this, and it may be switched on later.
                    say("Bluetooth is off — a PC hub cannot reach this phone until it is on")
                    Thread.sleep(RETRY_MS)
                    continue
                }
                val socket = adapter.listenUsingInsecureRfcommWithServiceRecord(
                    SERVICE_NAME, SERVICE_UUID,
                )
                server = socket
                say("Reachable from a paired PC hub")

                while (running.get()) {
                    // Blocks until a PC calls. accept() may be called again straight away, so
                    // more than one hub could in principle be talking to us at once.
                    val link = socket.accept()
                    handle(link)
                }
            } catch (e: Exception) {
                if (!running.get()) return
                MeshLog.w(TAG, "RFCOMM accept failed", e)
                say("Bluetooth listen failed: " + e.message)
                // Usually the radio being cycled. Wait, then re-register the service record.
                Thread.sleep(RETRY_MS)
            } finally {
                runCatching { server?.close() }
                server = null
            }
        }
    }

    private var said = ""

    /** Retries would otherwise fill the activity log with the same line every ten seconds. */
    private fun say(message: String) {
        if (message == said) return
        said = message
        status(message)
    }

    @SuppressLint("MissingPermission")
    private fun handle(socket: BluetoothSocket) {
        // The remote address is stable and unique, which is exactly what a peer id wants.
        val peerId = runCatching { socket.remoteDevice.address }.getOrNull() ?: "unknown"
        if (isLinked(peerId)) {
            MeshLog.d(TAG, "already linked to " + peerId + ", dropping the second socket")
            runCatching { socket.close() }
            return
        }
        val worker = Thread({
            try {
                runLink(peerId, socket.inputStream, socket.outputStream) {
                    runCatching { socket.close() }
                }
            } catch (e: Exception) {
                MeshLog.d(TAG, "link to " + peerId + " failed: " + e.message)
                runCatching { socket.close() }
            }
        }, "subspace-rfcomm-" + peerId)
        worker.isDaemon = true
        worker.start()
    }

    companion object {
        private const val TAG = "BluetoothSpp"

        /** What Windows shows in the SDP browse. */
        const val SERVICE_NAME = "Subspace Mesh"

        /**
         * The service UUID, shared with the desktop node's `WindowsBluetoothTransport`. Random,
         * not the standard Serial Port 0x1101, so a generic SPP scanner is not mistaken for a
         * mesh node and nothing else on the phone claims it.
         *
         * Change it on one side only and the two will never see each other.
         */
        val SERVICE_UUID: UUID = UUID.fromString("7a3f0b52-5c41-4e8d-9b6a-1d2e3f4a5b6c")

        private const val RETRY_MS = 10_000L
    }
}
