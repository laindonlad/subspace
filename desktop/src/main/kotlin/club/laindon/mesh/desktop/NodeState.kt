package club.laindon.mesh.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the node is doing, for whatever is watching — the window, the console, or nothing at all.
 *
 * The same shape as the Android app's `MeshState`, for the same reason: the mesh runs whether or
 * not anyone is looking at it, so the UI is only ever a window onto this.
 */
class NodeState {

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _status = MutableStateFlow("Stopped")
    val status: StateFlow<String> = _status

    private val _peers = MutableStateFlow(0)
    val peers: StateFlow<Int> = _peers

    /** Newest first, capped. The single most useful thing to have on screen during a field test. */
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    fun setRunning(value: Boolean) {
        _running.value = value
        if (!value) {
            _peers.value = 0
            _status.value = "Stopped"
        }
    }

    fun setPeers(count: Int) {
        _peers.value = count
    }

    fun event(text: String) {
        _status.value = text
        _log.value = (listOf(timestamp() + "  " + text) + _log.value).take(MAX_LOG)
    }

    private val clock = SimpleDateFormat("HH:mm:ss", Locale.UK)

    private fun timestamp(): String = synchronized(clock) { clock.format(Date()) }

    private companion object {
        const val MAX_LOG = 400
    }
}
