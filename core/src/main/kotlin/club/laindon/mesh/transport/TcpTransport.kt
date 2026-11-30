package club.laindon.mesh.transport

import club.laindon.mesh.util.MeshLog
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The mesh over TCP, on whatever local network exists — the hub's own hotspot, a club router on
 * 12 volts, or an Ethernet cable between two machines on a bench.
 *
 * This is not a replacement for Bluetooth and it is emphatically not for the internet. It exists
 * for two reasons:
 *
 *  1. **It makes the Bluetooth work debuggable.** Porting the mailbox and the sync exchange to a
 *     second platform while bringing up a new radio means that when nothing happens, you cannot
 *     tell which half is wrong. Over TCP a phone and the PC node sync in seconds on hardware
 *     that cannot lie about range, which proves the shared core before anyone stands in a car
 *     park holding two phones.
 *  2. It is genuinely the better link once a hotspot is up. Wi-Fi beats Bluetooth on both range
 *     and throughput. It costs more power, which is why it is not the default.
 *
 * Roles follow the topology rather than needing a tiebreak: a node given a [listenPort] accepts
 * links, a node given [dial] addresses opens them. A hub does the former, a phone the latter,
 * and a machine on a bench can do both.
 */
class TcpTransport(
    private val listenPort: Int?,
    private val dial: List<InetSocketAddress>,
    private val dialIntervalMs: Long = 15_000L,
) : StreamTransport("TCP") {

    private val running = AtomicBoolean(false)
    private val cooldown = PeerCooldown()
    private var server: ServerSocket? = null

    override fun onStart() {
        running.set(true)

        listenPort?.let { port ->
            Thread({ acceptLoop(port) }, "subspace-tcp-accept").apply { isDaemon = true }.start()
        }
        if (dial.isNotEmpty()) {
            Thread({ dialLoop() }, "subspace-tcp-dial").apply { isDaemon = true }.start()
        }

        val said = buildString {
            if (listenPort != null) append("Listening on TCP ").append(listenPort)
            if (listenPort != null && dial.isNotEmpty()) append("; ")
            if (dial.isNotEmpty()) append("calling ").append(dial.joinToString(", ") { pretty(it) })
        }
        status(said.ifBlank { "Nothing to do: no listen port and no addresses" })
    }

    override fun onStop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        cooldown.clear()
    }

    private fun acceptLoop(port: Int) {
        try {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port))
                server = socket
                while (running.get()) {
                    val accepted = socket.accept()
                    handle(accepted, peerId = "tcp:" + accepted.remoteSocketAddress)
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                MeshLog.w(name, "accept loop stopped", e)
                status("Could not listen on TCP " + port + ": " + e.message)
            }
        }
    }

    private fun dialLoop() {
        while (running.get()) {
            for (address in dial) {
                if (!running.get()) return
                val peerId = "tcp:" + pretty(address)
                if (isLinked(peerId) || !cooldown.ready(peerId)) continue
                cooldown.note(peerId)
                try {
                    val socket = Socket()
                    socket.connect(address, CONNECT_TIMEOUT_MS)
                    handle(socket, peerId)
                } catch (e: Exception) {
                    MeshLog.d(name, "no answer from " + pretty(address) + ": " + e.message)
                }
            }
            Thread.sleep(dialIntervalMs)
        }
    }

    private fun handle(socket: Socket, peerId: String) {
        socket.tcpNoDelay = true
        socket.soTimeout = SESSION_READ_TIMEOUT_MS
        val worker = Thread({
            socket.use { open ->
                runLink(peerId, open.getInputStream(), open.getOutputStream()) {
                    runCatching { open.close() }
                }
            }
        }, "subspace-tcp-" + peerId)
        worker.isDaemon = true
        worker.start()
    }

    private fun pretty(a: InetSocketAddress): String = a.hostString + ":" + a.port

    companion object {
        /** The hub's port, sitting next to the noticeboard page on 8080. */
        const val DEFAULT_PORT = 8081

        private const val CONNECT_TIMEOUT_MS = 4_000

        /** Slightly over the sync layer's own 90-second session timeout. */
        private const val SESSION_READ_TIMEOUT_MS = 120_000

        /** Parse `host`, `host:port`, or a comma-separated list of either. */
        fun addresses(spec: String, defaultPort: Int): List<InetSocketAddress> =
            spec.split(',').mapNotNull { raw ->
                val part = raw.trim()
                if (part.isEmpty()) return@mapNotNull null
                val colon = part.lastIndexOf(':')
                if (colon > 0) {
                    val port = part.substring(colon + 1).toIntOrNull()
                    if (port != null) {
                        InetSocketAddress(part.substring(0, colon), port)
                    } else {
                        InetSocketAddress(part, defaultPort)
                    }
                } else {
                    InetSocketAddress(part, defaultPort)
                }
            }
    }
}
