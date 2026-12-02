package club.laindon.mesh.transport

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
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
import kotlin.random.Random

/**
 * Nearby Connections in P2P_CLUSTER mode: every device advertises and discovers at once, and
 * many-to-many links are allowed. Google Play services picks between Bluetooth, BLE and Wi-Fi
 * on its own, and none of it needs the internet or any pairing.
 *
 * Three things worth knowing when reading this:
 *
 *  - Nearby asks *both* sides to accept a connection. We accept automatically, because the
 *    meaningful check is the signed handshake the sync layer runs over the link afterwards.
 *  - When two devices discover each other simultaneously they both call requestConnection, and
 *    one or both of those can fail. Hence the random part of every delay below: two phones that
 *    hung up together would otherwise collide again every time.
 *  - Nearby reports an endpoint once, when it comes into range, and says nothing more until it
 *    leaves. So meeting it a second time is our job: [visible] remembers who is still here and
 *    [Sighting.next] when to call them.
 */
class NearbyTransport(context: Context) : Transport {

    override val name = "Nearby Connections"

    private val app = context.applicationContext
    private val client = Nearby.getConnectionsClient(app)

    /** Nearby calls back on the main thread. Everything below that keeps state stays on it too. */
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var listener: Transport.Listener? = null
    private var myName: String = "P|unknown|"

    private var advertising = false
    private var discovering = false
    private var said = ""

    /** endpointId -> advertised name, for endpoints we are in the middle of connecting to. */
    private val pending = ConcurrentHashMap<String, String>()
    private val connected = ConcurrentHashMap<String, Transport.Peer>()

    /** Endpoints in range, whether or not we are connected to them. */
    private val visible = HashMap<String, Sighting>()

    /**
     * endpointId -> earliest time to call it again. Outlives the sighting, so a phone flickering
     * in and out at the edge of range is not called afresh every time it reappears.
     */
    private val notBefore = HashMap<String, Long>()

    private class Sighting(val name: String) {
        /** Meetings or failures in a row, for backing off from a phone with nothing new to say. */
        var meetings = 0
        var failures = 0
        var requesting = false
        var next: Runnable? = null
    }

    override fun start(advertiseAs: String, listener: Transport.Listener) {
        this.listener = listener
        this.myName = advertiseAs
        // Not exported: the Bluetooth state broadcast comes from the system, which is exempt.
        ContextCompat.registerReceiver(
            app, radioChanged, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        main.post { ensureRunning() }
    }

    override fun stop() {
        val was = listener ?: return
        listener = null
        main.removeCallbacksAndMessages(null)
        runCatching { app.unregisterReceiver(radioChanged) }
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        advertising = false
        discovering = false
        pending.clear()
        connected.clear()
        visible.clear()
        notBefore.clear()
        Heard.clear(VIA)
        was.onStatus("Radio off")
    }

    override fun send(peerId: String, frame: ByteArray) {
        client.sendPayload(peerId, Payload.fromBytes(frame))
            .addOnFailureListener { e -> Log.w(TAG, "sendPayload to " + peerId + " failed", e) }
    }

    override fun disconnect(peerId: String) {
        client.disconnectFromEndpoint(peerId)
        if (connected.containsKey(peerId)) main.post {
            if (visible.containsKey(peerId)) Heard.state(peerId, "met") else Heard.gone(peerId)
        }
        // Nearby does not call onDisconnected for the side that hangs up.
        if (connected.remove(peerId) != null) main.post { met(peerId) }
    }

    /** Something has just been written on this phone: call everyone in range now. */
    override fun wake() {
        main.post {
            visible.forEach { (endpointId, sighting) ->
                sighting.meetings = 0
                if (!connected.containsKey(endpointId)) callIn(endpointId, 0L)
            }
        }
    }

    // ---- getting and staying on the air ----------------------------------

    /**
     * A missing permission, or Bluetooth or location being off, makes these fail, and the user
     * then fixes it without ever coming back to press Start. So keep asking until both are up.
     */
    private fun ensureRunning() {
        main.removeCallbacks(tryAgain)
        if (listener == null) return

        if (!advertising) {
            val options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
            client.startAdvertising(myName, SERVICE_ID, lifecycle, options)
                .addOnSuccessListener {
                    advertising = true
                    say("Advertising as " + myName)
                }
                .addOnFailureListener { e ->
                    if (code(e) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                        advertising = true
                    } else {
                        Log.w(TAG, "startAdvertising failed", e)
                        say("Could not advertise, will keep trying: " + describe(e))
                    }
                }
        }
        if (!discovering) {
            val options = DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
            client.startDiscovery(SERVICE_ID, discoveryCallback, options)
                .addOnSuccessListener {
                    discovering = true
                    say("Listening for nearby phones")
                }
                .addOnFailureListener { e ->
                    if (code(e) == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                        discovering = true
                    } else {
                        Log.w(TAG, "startDiscovery failed", e)
                        say("Could not discover, will keep trying: " + describe(e))
                    }
                }
        }
        main.postDelayed(tryAgain, RETRY_START_MS)
    }

    private val tryAgain = Runnable { if (!advertising || !discovering) ensureRunning() }

    private val radioChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) != BluetoothAdapter.STATE_ON) return
            // Nearby is still registered, but not reliably on the radio that has just come back.
            client.stopAdvertising()
            client.stopDiscovery()
            visible.values.forEach { it.next?.let(main::removeCallbacks) }
            visible.clear()
            Heard.clear(VIA)
            advertising = false
            discovering = false
            said = ""
            ensureRunning()
        }
    }

    // ---- when to call whom -----------------------------------------------

    private fun callIn(endpointId: String, delayMs: Long) {
        val sighting = visible[endpointId] ?: return
        sighting.next?.let(main::removeCallbacks)
        val call = Runnable { call(endpointId) }
        sighting.next = call
        main.postDelayed(call, delayMs + Random.nextLong(JITTER_MS))
    }

    private fun call(endpointId: String) {
        val sighting = visible[endpointId] ?: return
        if (listener == null || sighting.requesting || connected.containsKey(endpointId)) return
        sighting.requesting = true
        pending[endpointId] = sighting.name
        Heard.state(endpointId, "calling")
        // Nearby should always report how this ends. If it does not, do not wait for ever.
        val giveUp = Runnable { failed(endpointId) }
        sighting.next = giveUp
        main.postDelayed(giveUp, REQUEST_TIMEOUT_MS)
        client.requestConnection(myName, endpointId, lifecycle)
            .addOnFailureListener { e ->
                // Usually the symmetric-discovery duplicate: the other phone's request got there.
                Log.d(TAG, "requestConnection to " + endpointId + ": " + describe(e))
                Heard.state(endpointId, "could not link: " + describe(e))
                failed(endpointId)
            }
    }

    /** A meeting is over. The next one waits longer each time, until either phone writes something. */
    private fun met(endpointId: String) {
        val sighting = visible[endpointId]
        if (sighting == null) {
            notBefore[endpointId] = System.currentTimeMillis() + RECONNECT_COOLDOWN_MS
            return
        }
        sighting.requesting = false
        sighting.failures = 0
        waitThenCall(endpointId, backoff(RECONNECT_COOLDOWN_MS, sighting.meetings++))
    }

    private fun failed(endpointId: String) {
        val sighting = visible[endpointId] ?: return
        sighting.requesting = false
        if (connected.containsKey(endpointId)) return
        waitThenCall(endpointId, backoff(RETRY_CALL_MS, sighting.failures++))
    }

    private fun waitThenCall(endpointId: String, delayMs: Long) {
        val now = System.currentTimeMillis()
        if (notBefore.size > MAX_REMEMBERED) notBefore.values.removeAll { it <= now }
        notBefore[endpointId] = now + delayMs
        callIn(endpointId, delayMs)
    }

    private fun backoff(first: Long, repeats: Int): Long =
        (first shl repeats.coerceAtMost(8)).coerceAtMost(MAX_WAIT_MS)

    // ---- Nearby callbacks ----------------------------------------------

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            Log.i(TAG, "found " + endpointId + " (" + info.endpointName + ")")
            if (visible.containsKey(endpointId)) return
            visible[endpointId] = Sighting(info.endpointName)
            Heard.heard(endpointId, VIA, info.endpointName, "heard")
            val wait = (notBefore[endpointId] ?: 0L) - System.currentTimeMillis()
            callIn(endpointId, wait.coerceIn(0L, MAX_WAIT_MS))
        }

        override fun onEndpointLost(endpointId: String) {
            visible.remove(endpointId)?.next?.let(main::removeCallbacks)
            if (!connected.containsKey(endpointId)) Heard.gone(endpointId)
            if (!connected.containsKey(endpointId)) pending.remove(endpointId)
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
                Log.d(TAG, "connection to " + endpointId + " not established: " + resolution.status.statusCode)
                Heard.state(
                    endpointId,
                    "could not link: " + ConnectionsStatusCodes.getStatusCodeString(resolution.status.statusCode),
                )
                failed(endpointId)
                return
            }
            visible[endpointId]?.requesting = false
            val advertised = pending.remove(endpointId).orEmpty()
            val (isHub, shortCode) = Transport.parseAdvertiseName(advertised)
            val peer = Transport.Peer(endpointId, advertised, isHub, shortCode)
            connected[endpointId] = peer
            // A phone that called us may not have been discovered here yet.
            Heard.heard(endpointId, VIA, advertised, "linked")
            listener?.onPeerConnected(peer)
        }

        override fun onDisconnected(endpointId: String) {
            connected.remove(endpointId)
            listener?.onPeerLost(endpointId)
            if (visible.containsKey(endpointId)) Heard.state(endpointId, "met") else Heard.gone(endpointId)
            met(endpointId)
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

    private fun say(message: String) {
        if (message == said) return
        said = message
        listener?.onStatus(message)
    }

    private fun code(e: Exception): Int = (e as? ApiException)?.statusCode ?: -1

    private fun describe(e: Exception): String = e.message ?: e.javaClass.simpleName

    companion object {
        private const val TAG = "NearbyTransport"
        private const val VIA = "Nearby"

        /**
         * Nearby is part of Google Play services, so on an Amazon Fire tablet, a de-Googled ROM or
         * a Huawei phone without it the API is simply not there: every advert fails with "Nearby
         * Connections API is not available on this device", for ever. Asking first lets the service
         * leave this transport out and say something true instead of retrying every 15 seconds.
         *
         * Only a definite no counts. A Play services that is merely old or mid-update may still
         * serve Nearby, and a wrong "unavailable" would take a working radio away.
         */
        fun isAvailable(context: Context): Boolean {
            val status = runCatching {
                GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
            }.getOrDefault(ConnectionResult.SUCCESS)
            return status != ConnectionResult.SERVICE_MISSING &&
                status != ConnectionResult.SERVICE_INVALID &&
                status != ConnectionResult.SERVICE_DISABLED
        }

        /** Must match on every device, and must not collide with any other app. */
        const val SERVICE_ID = "club.laindon.mesh"

        private val STRATEGY = Strategy.P2P_CLUSTER

        /** Long enough that two phones sitting together do not sync in a tight loop. */
        private const val RECONNECT_COOLDOWN_MS = 60_000L

        /** After a failed call, and the ceiling both kinds of waiting back off to. */
        private const val RETRY_CALL_MS = 10_000L
        private const val MAX_WAIT_MS = 5 * 60_000L

        private const val REQUEST_TIMEOUT_MS = 60_000L
        private const val MAX_REMEMBERED = 64

        private const val JITTER_MS = 3_000L
        private const val RETRY_START_MS = 15_000L
    }
}
