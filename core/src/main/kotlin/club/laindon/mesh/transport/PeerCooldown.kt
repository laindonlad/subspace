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
        until[peerId] = System.currentTimeMillis() + millis
    }

    fun clear() = until.clear()

    companion object {
        const val DEFAULT_MS = 60_000L
    }
}
