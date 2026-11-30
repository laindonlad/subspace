package club.laindon.mesh.transport

import android.content.Context
import android.util.Log
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.util.concurrent.ConcurrentHashMap

/**
 * Nearby Connections in P2P_CLUSTER mode: every device advertises and discovers at once, and
 * many-to-many links are allowed. Google Play services picks between Bluetooth, BLE and Wi-Fi
 * on its own, and none of it needs the internet.
 *
 * Two things worth knowing when reading this:
 *
 *  - Nearby asks *both* sides to accept a connection. We accept automatically, because the
 *    meaningful check is the signed handshake the sync layer runs over the link afterwards.
 *  - When two devices discover each other simultaneously they both call requestConnection.
 *    Nearby resolves that itself; the duplicate simply fails, which is why failures here are
 *    logged at debug level rather than surfaced.
 */
class NearbyTransport(context: Context) : Transport {

    override val name = "Nearby Connections"

    private val app = context.applicationContext
    private val client = Nearby.getConnectionsClient(app)

    private var listener: Transport.Listener? = null
    private var myName: String = "P|unknown|"

    /** endpointId -> advertised name, for endpoints we have met but not yet connected to. */
    private val pending = ConcurrentHashMap<String, String>()
    private val connected = ConcurrentHashMap<String, Transport.Peer>()

    /** endpointId -> earliest time we should try this endpoint again. Stops hot reconnect loops. */
    private val cooldown = ConcurrentHashMap<String, Long>()

    override fun start(advertiseAs: String, listener: Transport.Listener) {
        this.listener = listener
        this.myName = advertiseAs

        val options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        client.startAdvertising(advertiseAs, SERVICE_ID, lifecycle, options)
            .addOnSuccessListener { listener.onStatus("Advertising as " + advertiseAs) }
            .addOnFailureListener { e ->
                Log.w(TAG, "startAdvertising failed", e)
                listener.onStatus("Could not advertise: " + describe(e))
            }

        val discovery = DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, discovery)
            .addOnSuccessListener { listener.onStatus("Listening for nearby phones") }
            .addOnFailureListener { e ->
                Log.w(TAG, "startDiscovery failed", e)
                listener.onStatus("Could not discover: " + describe(e))
            }
    }

    override fun stop() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        pending.clear()
        connected.clear()
        cooldown.clear()
        listener?.onStatus("Radio off")
        listener = null
    }

    override fun send(peerId: String, frame: ByteArray) {
        client.sendPayload(peerId, Payload.fromBytes(frame))
            .addOnFailureListener { e -> Log.w(TAG, "sendPayload to " + peerId + " failed", e) }
    }

    override fun disconnect(peerId: String) {
        cooldown[peerId] = System.currentTimeMillis() + RECONNECT_COOLDOWN_MS
        client.disconnectFromEndpoint(peerId)
        connected.remove(peerId)
    }

    // ---- Nearby callbacks ----------------------------------------------

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val until = cooldown[endpointId] ?: 0L
            if (System.currentTimeMillis() < until) return
            if (connected.containsKey(endpointId)) return

            pending[endpointId] = info.endpointName
            Log.i(TAG, "found " + endpointId + " (" + info.endpointName + ")")
            client.requestConnection(myName, endpointId, lifecycle)
                .addOnFailureListener { e ->
                    // Usually the symmetric-discovery duplicate. Harmless.
                    Log.d(TAG, "requestConnection to " + endpointId + ": " + describe(e))
                }
        }

        override fun onEndpointLost(endpointId: String) {
            pending.remove(endpointId)
        }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            pending[endpointId] = info.endpointName
            // Accept everyone: the identity check is the signed handshake, one layer up.
            client.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { e -> Log.w(TAG, "acceptConnection failed", e) }
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            if (resolution.status.statusCode != ConnectionsStatusCodes.STATUS_OK) {
                pending.remove(endpointId)
                cooldown[endpointId] = System.currentTimeMillis() + RECONNECT_COOLDOWN_MS
                Log.d(TAG, "connection to " + endpointId + " not established: " + resolution.status.statusCode)
                return
            }
            val advertised = pending.remove(endpointId).orEmpty()
            val (isHub, shortCode) = Transport.parseAdvertiseName(advertised)
            val peer = Transport.Peer(endpointId, advertised, isHub, shortCode)
            connected[endpointId] = peer
            listener?.onPeerConnected(peer)
        }

        override fun onDisconnected(endpointId: String) {
            connected.remove(endpointId)
            cooldown[endpointId] = System.currentTimeMillis() + RECONNECT_COOLDOWN_MS
            listener?.onPeerLost(endpointId)
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            payload.asBytes()?.let { listener?.onFrame(endpointId, it) }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // Only BYTES payloads are used, which arrive whole. Nothing to track.
        }
    }

    private fun describe(e: Exception): String = e.message ?: e.javaClass.simpleName

    companion object {
        private const val TAG = "NearbyTransport"

        /** Must match on every device, and must not collide with any other app. */
        const val SERVICE_ID = "club.laindon.mesh"

        private val STRATEGY = Strategy.P2P_CLUSTER

        /** Long enough that two phones sitting together do not sync in a tight loop. */
        private const val RECONNECT_COOLDOWN_MS = 60_000L
    }
}
