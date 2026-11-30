package club.laindon.mesh.transport

import java.util.concurrent.ConcurrentHashMap

/**
 * Stops a dialling transport hammering the same peer.
 *
 * Without this, a phone that is out of range, switched off or simply not running the app turns
 * into a tight reconnect loop, and on a Bluetooth radio that is both a flat battery and a
 * saturated channel that the peers who *are* in range then have to share.
 *
 * [DEFAULT_MS] is the 60-second per-peer reconnect cooldown from the design.
 */
class PeerCooldown(private val millis: Long = DEFAULT_MS) {

    private val until = ConcurrentHashMap<String, Long>()

    fun ready(peerId: String): Boolean = (until[peerId] ?: 0L) <= System.currentTimeMillis()

    fun note(peerId: String) {
        // BLE addresses change every quarter of an hour, so on a hub left running this would
        // otherwise gain an entry per phone per address for ever.
        if (until.size > PRUNE_ABOVE) {
            val now = System.currentTimeMillis()
            until.forEach { (peer, at) -> if (at <= now) until.remove(peer, at) }
        }
        until[peerId] = System.currentTimeMillis() + millis
    }

    fun clear() = until.clear()

    companion object {
        const val DEFAULT_MS = 60_000L
        private const val PRUNE_ABOVE = 256
    }
}
