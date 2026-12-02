package club.laindon.mesh.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import club.laindon.mesh.AndroidMesh
import club.laindon.mesh.R
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.hub.HubWebServer
import club.laindon.mesh.hub.LocalHotspot
import club.laindon.mesh.hub.OwnApk
import club.laindon.mesh.sync.SyncEngine
import club.laindon.mesh.transport.BleCallerTransport
import club.laindon.mesh.transport.BleGattTransport
import club.laindon.mesh.transport.BluetoothSppTransport
import club.laindon.mesh.transport.MultiTransport
import club.laindon.mesh.transport.NearbyTransport
import club.laindon.mesh.transport.Transport
import club.laindon.mesh.ui.MainActivity
import club.laindon.mesh.update.AutoUpdate
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * The part of the app that keeps working with the screen off. Foreground service type
 * `connectedDevice`, which is what Android 14+ requires for Bluetooth work in the background.
 *
 * In personal mode it is cheap: the radio is handled by Nearby, and all this service does is
 * stay alive so Nearby keeps running and sweep the store now and then. In hub mode the same
 * code runs on a phone left on a charger, plus the local web page for people without the app.
 */
class MeshService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var prefs: Prefs
    private lateinit var mailbox: Mailbox
    /** Everything the radios and the exchange are doing, so that a restart can end all of it. */
    private var radioScope: CoroutineScope? = null
    private var restarting: Job? = null
    private var transport: Transport? = null
    private var engine: SyncEngine? = null
    private var web: HubWebServer? = null
    private var hotspot: LocalHotspot? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        mailbox = AndroidMesh.mailbox(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.serviceEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RESTART -> {
                // Already between stopping and starting: it will start with whatever is set by then.
                if (restarting?.isActive == true) return START_STICKY
                if (transport == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                restartMesh()
                return START_STICKY
            }

            ACTION_WAKE -> {
                // Asked for from the Write screen: call everyone in range now, not after a cooldown.
                val radios = transport
                if (radios == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                radios.wake()
                MeshState.event("Calling everyone in range now")
                return START_STICKY
            }

            ACTION_HOTSPOT_START -> {
                startInForeground(MeshState.status.value)
                if (transport == null) startMesh()
                val controller = hotspotController()
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || controller == null) {
                    MeshState.event("This phone is too old for an app-controlled hotspot (needs Android 8)")
                } else {
                    controller.start { MeshState.event(it) }
                }
                return START_STICKY
            }

            ACTION_HOTSPOT_STOP -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) hotspot?.stop()
                return START_STICKY
            }
        }

        startInForeground("Starting")
        if (transport == null) startMesh()
        // START_STICKY matters most on hub phones: if the system does kill us, come back.
        return START_STICKY
    }

    /**
     * Off and on again, for a setting the radios read only when they start: the name is in the
     * advert. The gap is there because Android stops an advert in its own time, and Nearby asked to
     * start while still advertising answers "already advertising" and goes on using the old name.
     */
    private fun restartMesh() {
        stopRadios()
        MeshState.event("Restarting the mesh")
        restarting = scope.launch(Dispatchers.Main) {
            delay(RESTART_GAP_MS)
            if (transport == null) startMesh()
        }
    }

    private fun stopRadios() {
        mailbox.onQueued = {}
        mailbox.onReceived = {}
        mailbox.onNewerVersion = {}
        transport?.stop()
        transport = null
        engine = null
        web?.stop()
        web = null
        radioScope?.cancel()
        radioScope = null
        MeshState.setPeers(0)
    }

    private fun startMesh() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        radioScope = scope
        val hub = prefs.isHub
        val name = prefs.displayName.ifBlank { mailbox.me.shortCode }

        // Nearby finds other phones. Nearby does not exist off Android, so a PC hub finds this
        // phone by its BLE advert, or calls the RFCOMM socket if the two happen to be paired. One
        // sync engine drives all three: MultiTransport keeps the peer ids apart.
        //
        // On a device with no Google Play services — an Amazon Fire tablet, a de-Googled ROM —
        // Nearby is absent, so it is left out rather than failing for ever, and BleCallerTransport
        // takes the PC's role instead: everything else here answers but never calls, so without a
        // caller such a device could be collected by a PC hub and reach nothing else.
        val nearby = NearbyTransport.isAvailable(this)
        val radios = buildList<Transport> {
            if (nearby) add(NearbyTransport(this@MeshService))
            if (prefs.bluetoothLink) {
                add(BleGattTransport(this@MeshService))
                add(BluetoothSppTransport(this@MeshService))
            }
            if (!nearby) add(BleCallerTransport(this@MeshService))
        }
        val combined = if (radios.size == 1) radios.first() else MultiTransport(radios)

        val syncEngine = SyncEngine(mailbox, combined, scope) { message ->
            MeshState.event(message)
            MeshState.setPeers(engine?.connectedPeers ?: 0)
            updateNotification(message)
        }
        syncEngine.iAmHub = hub

        transport = combined
        engine = syncEngine
        mailbox.onQueued = { combined.wake() }
        val alerter = Alerter(this, scope)
        mailbox.onReceived = { alerter.received(it) }
        // A peer's hello says what build it is running, which is the only way a phone that never
        // sees the internet learns that it is behind. The screens watch this, and AutoUpdate fetches
        // it the next time there is Wi-Fi. Also for one heard before this start, perhaps offline.
        val autoUpdate = AutoUpdate(this, scope)
        mailbox.onNewerVersion = {
            MeshState.setNewer(it)
            autoUpdate.heard(it)
        }
        MeshState.setNewer(mailbox.newerVersion)
        autoUpdate.heard(mailbox.newerVersion)

        combined.start(Transport.advertiseName(hub, mailbox.me.shortCode, name), syncEngine)
        MeshState.setRunning(true)
        MeshState.event(if (hub) "Hub mode running" else "Personal mode running")
        if (!nearby) MeshState.event(noPlayServices(prefs.bluetoothLink))

        scope.launch {
            // Make sure our own announcements exist, so anyone who meets us can write back.
            runCatching { mailbox.announce() }
                .onFailure { MeshLog.w(TAG, "keyreg failed", it) }
        }

        if (hub) {
            runCatching {
                // The page hands out this very APK, so a phone that turns up with nothing
                // installed can leave with the app and no internet is involved anywhere.
                web = HubWebServer(mailbox, HubWebServer.PORT, OwnApk.forDownload(this))
                    .also { it.start() }
                MeshState.event("Noticeboard page on port " + HubWebServer.PORT)
            }.onFailure {
                MeshLog.w(TAG, "web server failed to start", it)
                MeshState.event("Noticeboard page could not start: " + it.message)
            }
        }

        scope.launch {
            while (isActive) {
                delay(SWEEP_INTERVAL_MS)
                runCatching { mailbox.sweep() }.onFailure { MeshLog.w(TAG, "sweep failed", it) }
                MeshState.setPeers(engine?.connectedPeers ?: 0)
            }
        }
    }

    /**
     * What to tell someone on a device with no Google Play services. Nothing can make Nearby
     * appear there, so say what it does instead, and what it can and cannot reach: calling over
     * Bluetooth LE only finds a device that advertises, which is what the Bluetooth setting does.
     */
    private fun noPlayServices(bluetoothLink: Boolean): String = if (bluetoothLink) {
        "No Google Play services, so this device calls over Bluetooth LE instead of Nearby. It " +
            "reaches PC hubs and phones that have \"Answer a PC hub\" on."
    } else {
        "No Google Play services, so this device calls over Bluetooth LE instead of Nearby. Turn " +
            "on \"Answer a PC hub\" in Settings so that a PC hub can reach it too."
    }

    /** Local-only hotspot arrived in Android 8. Older hubs still work, just without the web page. */
    private fun hotspotController(): LocalHotspot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return hotspot ?: LocalHotspot(this).also { hotspot = it }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) hotspot?.stop()
        stopRadios()
        scope.cancel()
        MeshState.setRunning(false)
        MeshState.setHotspot(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- notification ---------------------------------------------------

    private fun startInForeground(text: String) {
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(text),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            },
        )
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MeshService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (prefs.isHub) "Subspace hub" else "Subspace")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, notification(text))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID, "Mesh service", NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the mesh running with the screen off"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "MeshService"
        private const val CHANNEL_ID = "mesh"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "club.laindon.mesh.STOP"
        const val ACTION_RESTART = "club.laindon.mesh.RESTART"
        const val ACTION_WAKE = "club.laindon.mesh.WAKE"
        const val ACTION_HOTSPOT_START = "club.laindon.mesh.HOTSPOT_START"
        const val ACTION_HOTSPOT_STOP = "club.laindon.mesh.HOTSPOT_STOP"

        private val SWEEP_INTERVAL_MS = TimeUnit.MINUTES.toMillis(15)
        private const val RESTART_GAP_MS = 2_000L

        fun start(context: Context) {
            Prefs(context).serviceEnabled = true
            ContextCompat.startForegroundService(
                context, Intent(context, MeshService::class.java),
            )
        }

        fun stop(context: Context) {
            Prefs(context).serviceEnabled = false
            context.startService(
                Intent(context, MeshService::class.java).setAction(ACTION_STOP)
            )
        }

        /** Only while it is running. One that is stopped picks up every setting when it starts. */
        fun restart(context: Context) {
            context.startService(
                Intent(context, MeshService::class.java).setAction(ACTION_RESTART)
            )
        }

        /** Only while it is running: call whoever is in range now. */
        fun wake(context: Context) {
            context.startService(Intent(context, MeshService::class.java).setAction(ACTION_WAKE))
        }

        fun hotspot(context: Context, on: Boolean) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, MeshService::class.java)
                    .setAction(if (on) ACTION_HOTSPOT_START else ACTION_HOTSPOT_STOP),
            )
        }
    }
}
