package club.laindon.mesh.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.PowerManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import club.laindon.mesh.Version
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.service.MeshState
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Updates the app by itself once a peer's hello has said that a newer build is going round.
 *
 * The hello is unsigned, so all it can do is start a look at GitHub: what is installed is still only
 * what `version.json` offers, signed with the publishing key, and Android takes only an APK signed
 * with the key this one was. A peer that lies costs one look at a small file, at most once a day for
 * each build it names, and `Mailbox.noteVersion` caps how far ahead it can name.
 *
 * It waits for Wi-Fi or anything else unmetered, because the download is the size of the app and
 * mobile data may be paid for; the button works on any connection. It waits too while the app is on
 * screen, so that nobody loses half a message to the restart. From Android 12 the install needs
 * nobody to agree; before that Android asks, through a notification. Off in Settings.
 */
internal class AutoUpdate(context: Context, private val scope: CoroutineScope) {

    private val context = context.applicationContext
    private val prefs = Prefs(context)
    private val updater = Updater(context)
    private var running: Job? = null

    /** A peer said [build] exists. Called from the exchange, so it only starts the work. */
    fun heard(build: Int) {
        if (build <= Version.CODE || !prefs.autoUpdate) return
        if (running?.isActive == true) return
        if (build <= prefs.autoUpdateTried &&
            System.currentTimeMillis() - prefs.autoUpdateTriedAt < RETRY_MS
        ) {
            return
        }
        running = scope.launch { run(build) }
    }

    private suspend fun run(build: Int) {
        try {
            unmetered()
            val download = Updater.lock.withLock {
                // Whatever happens next, this build is not looked for again until a day has gone.
                prefs.autoUpdateTried = build
                prefs.autoUpdateTriedAt = System.currentTimeMillis()
                Updater.ready?.takeIf { it.apk.exists() } ?: run {
                    MeshState.event("A newer version is going round. Fetching it from GitHub")
                    awake { withContext(Dispatchers.IO) { updater.fetch { MeshState.setUpdateNote(it) } } }
                } ?: return
            }
            // Remember what was published, which may be ahead of what was heard.
            prefs.autoUpdateTried = maxOf(build, download.version)
            // Not holding the lock while it waits: pressing the button meanwhile installs this same copy.
            offScreen()
            Updater.lock.withLock {
                if (Updater.ready !== download || !download.apk.exists()) return // the button has done it
                withContext(Dispatchers.IO) { updater.install(download) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MeshLog.w(TAG, "automatic update failed", e)
            MeshState.event("Automatic update failed: " + Updates.reason(e))
            MeshState.setUpdateNote(Updates.reason(e))
        }
    }

    /** Returns once there is a network that reaches the internet and costs nothing by the megabyte. */
    private suspend fun unmetered() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .build()
        callbackFlow {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    trySend(Unit)
                }
            }
            manager.registerNetworkCallback(request, callback)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }.first()
    }

    /** Returns once nothing of the app is on screen. */
    private suspend fun offScreen() {
        ProcessLifecycleOwner.get().lifecycle.currentStateFlow
            .first { !it.isAtLeast(Lifecycle.State.STARTED) }
    }

    /** The service keeps the process alive, not the processor: with the screen off it may sleep mid-download. */
    private suspend fun <T> awake(work: suspend () -> T): T {
        val lock = context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subspace:update")
        lock?.acquire(WAKE_MS)
        try {
            return work()
        } finally {
            if (lock?.isHeld == true) lock.release()
        }
    }

    private companion object {
        const val TAG = "Updater"
        val RETRY_MS = TimeUnit.DAYS.toMillis(1)
        val WAKE_MS = TimeUnit.MINUTES.toMillis(10)
    }
}
