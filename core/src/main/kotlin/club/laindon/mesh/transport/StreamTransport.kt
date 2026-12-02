package club.laindon.mesh.transport

import club.laindon.mesh.util.MeshLog
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Everything a byte-stream transport needs that is not specific to the radio underneath it.
 *
 * Nearby Connections gave us peer discovery, connection management and whole payloads for free.
 * RFCOMM and TCP give us a pair of streams and nothing else, so all three stream transports —
 * the phone's Bluetooth server socket, the PC's Bluetooth dialler and the TCP transport used to
 * test a node without a radio in the way — share this: framing, the name exchange, a reader
 * thread per link, and the bookkeeping that lets [send] and [disconnect] find a peer again.
 *
 * ### The name exchange
 *
 * [Transport.Peer] carries the advertised name, the hub flag and the short code, which Nearby
 * supplied from its discovery layer. A stream has no discovery layer, so the **first frame on
 * every link, in both directions, is the advertise string** — the same `H|LDN-7K3F|Main hub`
 * form [Transport.advertiseName] builds. It is positional rather than tagged, because both sides
 * write it before reading anything, so there is nothing it could be confused with.
 *
 * None of it is trusted. It decides whether we offer this peer a courier load and what the log
 * calls it; the signed hello that follows is what establishes who the peer actually is.
 */
abstract class StreamTransport(override val name: String) : Transport {

    @Volatile
    protected var listener: Transport.Listener? = null
        private set

    /** Our own advertise string, sent as the first frame of every link. */
    @Volatile
    protected var advertiseAs: String = ""
        private set

    private val links = ConcurrentHashMap<String, Link>()

    private class Link(val out: OutputStream, val close: () -> Unit)

    // ---- Transport ------------------------------------------------------

    final override fun start(advertiseAs: String, listener: Transport.Listener) {
        this.advertiseAs = advertiseAs
        this.listener = listener
        onStart()
    }

    final override fun stop() {
        onStop()
        links.keys.toList().forEach { drop(it, "transport stopped") }
        listener?.onStatus("Radio off")
        listener = null
    }

    final override fun send(peerId: String, frame: ByteArray) {
        val link = links[peerId] ?: return
        try {
            StreamFraming.writeFrame(link.out, frame)
        } catch (e: Exception) {
            // Fire-and-forget by contract: a dead link is the sync engine's problem next meeting.
            MeshLog.d(name, "send to " + peerId + " failed: " + e.message)
            drop(peerId, "write failed")
        }
    }

    final override fun disconnect(peerId: String) = drop(peerId, "done")

    /** Start listening, dialling, or both. Called once, from [start]. */
    protected abstract fun onStart()

    /** Stop listening and dialling. Open links are closed for you afterwards. */
    protected abstract fun onStop()

    val connected: Int get() = links.size

    // ---- for subclasses -------------------------------------------------

    /**
     * Drive one open stream to its end. Call this from a thread of the subclass's own — it blocks
     * until the link closes — and it will have reported [Transport.Listener.onPeerConnected] and
     * [Transport.Listener.onPeerLost] by the time it returns.
     *
     * @param peerId transport-scoped and short-lived; a MAC address or a socket address will do.
     * @param onAdvert given the peer's advertise string when it arrives, for a list of who is about.
     */
    protected fun runLink(
        peerId: String,
        input: InputStream,
        output: OutputStream,
        onAdvert: (String) -> Unit = {},
        close: () -> Unit,
    ) {
        var announced = false
        try {
            // Our name first, so a peer that reads before writing cannot deadlock us.
            StreamFraming.writeFrame(output, advertiseAs.toByteArray(Charsets.UTF_8))

            val banner = StreamFraming.readFrame(input)
                ?: return // hung up without saying anything: not a Subspace node, or a port scan
            val advertised = String(banner, Charsets.UTF_8).take(90)
            val (isHub, shortCode) = Transport.parseAdvertiseName(advertised)
            runCatching { onAdvert(advertised) }

            links[peerId] = Link(output, close)
            announced = true
            listener?.onPeerConnected(
                Transport.Peer(
                    id = peerId,
                    advertisedName = advertised,
                    isHub = isHub,
                    shortCode = shortCode,
                )
            )

            while (links.containsKey(peerId)) {
                val frame = StreamFraming.readFrame(input) ?: break
                listener?.onFrame(peerId, frame)
            }
        } catch (e: Exception) {
            MeshLog.d(name, "link " + peerId + " ended: " + e.message)
        } finally {
            links.remove(peerId)
            runCatching { close() }
            if (announced) listener?.onPeerLost(peerId)
        }
    }

    protected fun isLinked(peerId: String): Boolean = links.containsKey(peerId)

    protected fun status(message: String) {
        listener?.onStatus(message)
    }

    private fun drop(peerId: String, why: String) {
        links.remove(peerId)?.let {
            MeshLog.d(name, "closing " + peerId + ": " + why)
            runCatching { it.close() }
        }
    }
}
