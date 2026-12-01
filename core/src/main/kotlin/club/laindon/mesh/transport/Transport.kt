package club.laindon.mesh.transport

/**
 * The only thing the rest of the app knows about radios.
 *
 * Nearby Connections sits behind this today. Raw BLE GATT (for iOS and ESP32 nodes), BLE Coded
 * PHY and a LoRa bridge can each be added as another implementation without the sync exchange
 * or the mailbox changing at all. Everything above this line deals in opaque byte frames.
 */
interface Transport {

    /** For logs and the service notification. */
    val name: String

    /**
     * Start advertising and looking for peers at the same time: in a cluster every device is
     * both, because there is no server anywhere.
     *
     * @param advertiseAs what peers see before any connection exists. Keep it short.
     */
    fun start(advertiseAs: String, listener: Listener)

    fun stop()

    /** Fire-and-forget. Delivery is the sync exchange's problem, not the transport's. */
    fun send(peerId: String, frame: ByteArray)

    /** Hang up, so the radio can go quiet and the next peer gets a turn. */
    fun disconnect(peerId: String)

    /**
     * Something new is waiting, so call whoever is in range now instead of sitting out a cooldown.
     * Transports that only answer have nothing to do.
     */
    fun wake() {}

    /**
     * A device we are currently connected to. [id] is transport-scoped and short-lived; the
     * mailbox ID it claims in the handshake is the only identity that means anything.
     */
    data class Peer(
        val id: String,
        val advertisedName: String,
        val isHub: Boolean,
        val shortCode: String,
    )

    interface Listener {
        fun onPeerConnected(peer: Peer)
        fun onPeerLost(peerId: String)
        fun onFrame(peerId: String, frame: ByteArray)
        fun onStatus(message: String)
    }

    companion object {
        /**
         * What a device advertises before any bytes are exchanged: mode, short code and name,
         * e.g. "H|LDN-7K3F|Main hub". Mode lets a phone prefer hubs over other phones, and the
         * short code is a hint only — nothing is trusted until the signed handshake.
         */
        fun advertiseName(isHub: Boolean, shortCode: String, displayName: String): String {
            val mode = if (isHub) "H" else "P"
            val safe = displayName.replace('|', ' ').take(24)
            return listOf(mode, shortCode, safe).joinToString("|").take(90)
        }

        private const val MAX_CODE = 12

        fun parseAdvertiseName(raw: String): Pair<Boolean, String> {
            val parts = raw.split("|")
            val isHub = parts.getOrNull(0) == "H"
            // Off the air, and shown in the log and the notification.
            val code = parts.getOrNull(1).orEmpty()
                .filter { it in 'A'..'Z' || it in '0'..'9' || it == '-' }.take(MAX_CODE)
            return isHub to code
        }
    }
}
