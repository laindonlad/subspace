package club.laindon.mesh.transport

/**
 * Several radios, one sync engine.
 *
 * A phone needs Nearby Connections to reach other phones *and* a Bluetooth server socket to be
 * reachable from the PC hub, both at the same time. Running a second
 * [club.laindon.mesh.sync.SyncEngine] per transport would split the session map and the peer
 * count, so instead this presents many transports as one.
 *
 * Peer ids are prefixed with the index of the transport they arrived on, so two transports that
 * both happen to name a peer "1" cannot collide, and a send or a disconnect always goes back out
 * of the radio that peer came in on.
 */
class MultiTransport(private val children: List<Transport>) : Transport {

    override val name: String = children.joinToString(" + ") { it.name }

    override fun start(advertiseAs: String, listener: Transport.Listener) {
        children.forEachIndexed { index, child ->
            child.start(advertiseAs, Relay(index, listener))
        }
    }

    override fun stop() {
        children.forEach { runCatching { it.stop() } }
    }

    override fun send(peerId: String, frame: ByteArray) {
        route(peerId) { child, inner -> child.send(inner, frame) }
    }

    override fun disconnect(peerId: String) {
        route(peerId) { child, inner -> child.disconnect(inner) }
    }

    override fun wake() = children.forEach { child -> runCatching { child.wake() } }

    private fun route(peerId: String, action: (Transport, String) -> Unit) {
        val split = peerId.indexOf(SEPARATOR)
        if (split <= 0) return
        val index = peerId.substring(0, split).toIntOrNull() ?: return
        val child = children.getOrNull(index) ?: return
        action(child, peerId.substring(split + 1))
    }

    private inner class Relay(
        private val index: Int,
        private val upstream: Transport.Listener,
    ) : Transport.Listener {

        private fun tag(peerId: String) = index.toString() + SEPARATOR + peerId

        override fun onPeerConnected(peer: Transport.Peer) =
            upstream.onPeerConnected(peer.copy(id = tag(peer.id)))

        override fun onPeerLost(peerId: String) = upstream.onPeerLost(tag(peerId))

        override fun onFrame(peerId: String, frame: ByteArray) =
            upstream.onFrame(tag(peerId), frame)

        // Prefixed with the radio's name, because "could not advertise" means something quite
        // different depending on which one is saying it.
        override fun onStatus(message: String) =
            upstream.onStatus(children[index].name + ": " + message)
    }

    private companion object {
        const val SEPARATOR = '/'
    }
}
