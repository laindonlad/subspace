package club.laindon.mesh.desktop

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.desktop.bt.WindowsBluetoothTransport
import club.laindon.mesh.desktop.store.FileSecretStore
import club.laindon.mesh.desktop.store.FileSettings
import club.laindon.mesh.desktop.store.NodeFiles
import club.laindon.mesh.desktop.store.SqliteStore
import club.laindon.mesh.hub.HubWebServer
import club.laindon.mesh.sync.SyncEngine
import club.laindon.mesh.transport.MultiTransport
import club.laindon.mesh.transport.TcpTransport
import club.laindon.mesh.transport.Transport
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * A Subspace node on a PC: the Android `MeshService` without Android.
 *
 * Same mailbox, same sync exchange, same wire bytes — they all come from `:core`. What differs is
 * everything around them, and all of it is in this file: SQLite instead of Room, a properties
 * file instead of SharedPreferences, Windows Bluetooth instead of Nearby Connections, and a
 * console or a window instead of Compose.
 *
 * ### Why bother with a PC at all
 *
 * A phone makes a poor permanent hub. It gets killed by the vendor's battery manager, it swells
 * if it is held at 100% charge on a charger for months, and its radio is wherever the handset
 * happens to be lying. A mini PC answers all three: nothing kills a desktop process, there is no
 * battery to swell, and a USB Bluetooth adapter with an external antenna can be put up high with
 * clear air around it, which is where the range actually comes from — not from the PC being a PC.
 *
 * The cost is watts. An N100 mini PC draws 6–10 W against a phone's 1–2, so on a battery bank
 * that is a real trade and the club should size the bank for it.
 */
class DesktopNode(dataDirectory: File) {

    val files = NodeFiles(dataDirectory)
    val settings = FileSettings(files.settings)
    val state = NodeState()

    private val store = SqliteStore(files.database)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val mailbox: Mailbox = Mailbox(
        records = store.records,
        contacts = store.contacts,
        prefs = settings,
        me = Identity.load(FileSecretStore(files.identity)),
    )

    private var transport: Transport? = null
    private var engine: SyncEngine? = null
    private var web: HubWebServer? = null

    /** Kept so the UI can show the pairing list and ask for an immediate dial. */
    var bluetooth: WindowsBluetoothTransport? = null
        private set

    val displayName: String get() = settings.displayName.ifBlank { mailbox.me.shortCode }

    // ---- running --------------------------------------------------------

    fun start() {
        if (transport != null) return

        val hub = settings.isHub
        val radios = buildList<Transport> {
            if (settings.bluetooth) {
                val bt = WindowsBluetoothTransport(phonesOnly = settings.bluetoothPhonesOnly)
                bluetooth = bt
                add(bt)
            }
            val tcpPort = settings.tcpPort.takeIf { it > 0 }
            val tcpDial = TcpTransport.addresses(settings.tcpDial, TcpTransport.DEFAULT_PORT)
            if (tcpPort != null || tcpDial.isNotEmpty()) {
                add(TcpTransport(listenPort = tcpPort, dial = tcpDial))
            }
        }

        if (radios.isEmpty()) {
            state.event("No transports enabled — set bluetooth=true or tcp.port in settings")
            return
        }

        val combined = if (radios.size == 1) radios.first() else MultiTransport(radios)
        val syncEngine = SyncEngine(mailbox, combined, scope) { message ->
            state.event(message)
            state.setPeers(engine?.connectedPeers ?: 0)
        }
        syncEngine.iAmHub = hub

        transport = combined
        engine = syncEngine
        combined.start(
            Transport.advertiseName(hub, mailbox.me.shortCode, displayName),
            syncEngine,
        )

        state.setRunning(true)
        state.event((if (hub) "Hub mode" else "Personal mode") + " running on " + combined.name)

        scope.launch {
            // Make sure our own key announcement exists, so anyone who meets us can write back.
            runCatching { mailbox.publishKeyReg() }
                .onFailure { MeshLog.w(TAG, "keyreg failed", it) }
        }

        if (hub && settings.webPort > 0) {
            runCatching {
                web = HubWebServer(mailbox, settings.webPort).also { it.start() }
                state.event("Noticeboard page on http://localhost:" + settings.webPort)
            }.onFailure {
                state.event("Noticeboard page could not start: " + it.message)
            }
        }

        scope.launch {
            while (isActive) {
                delay(SWEEP_INTERVAL_MS)
                runCatching { mailbox.sweep() }.onFailure { MeshLog.w(TAG, "sweep failed", it) }
                state.setPeers(engine?.connectedPeers ?: 0)
            }
        }
    }

    fun stop() {
        transport?.stop()
        transport = null
        engine = null
        bluetooth = null
        web?.stop()
        web = null
        state.setRunning(false)
    }

    /** Stop everything and let the process end. Called from both UIs and the shutdown hook. */
    fun shutdown() {
        stop()
        scope.cancel()
        store.close()
        logFile?.flush()
    }

    val connectedPeers: Int get() = engine?.connectedPeers ?: 0

    val transportName: String get() = transport?.name ?: "none"

    // ---- logging --------------------------------------------------------

    private var logFile: PrintWriter? = null

    /**
     * Everything `:core` logs goes to the node's log view and to a file in the data directory,
     * which is the desktop equivalent of `adb logcat -s SyncEngine:V Mailbox:V`. Debug lines go
     * to the file only: there are a lot of them during an exchange and they would push everything
     * useful off the screen.
     */
    private fun installLogSink() {
        logFile = runCatching {
            PrintWriter(File(files.directory, "subspace.log").outputStream().bufferedWriter(), true)
        }.getOrNull()

        val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.UK)
        MeshLog.sink = object : MeshLog.Sink {
            override fun log(level: Char, tag: String, message: String, error: Throwable?) {
                val line = clock.format(Date()) + " " + level + "/" + tag + ": " + message
                logFile?.println(line)
                logFile?.let { file -> error?.printStackTrace(file) }
                if (level != 'D') state.event(tag + ": " + message)
            }
        }
    }

    // Last in the class body on purpose: property initialisers run in declaration order, so
    // installing the log sink any earlier would be undone by `logFile = null` below it.
    init {
        installLogSink()
    }

    private companion object {
        const val TAG = "DesktopNode"
        val SWEEP_INTERVAL_MS = TimeUnit.MINUTES.toMillis(15)
    }
}
