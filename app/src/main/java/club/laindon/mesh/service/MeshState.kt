package club.laindon.mesh.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the service is doing, for whatever happens to be on screen. Deliberately a singleton:
 * the service outlives the activity, and the UI is only ever a window onto it.
 */
object MeshState {

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _status = MutableStateFlow("Stopped")
    val status: StateFlow<String> = _status

    private val _peers = MutableStateFlow(0)
    val peers: StateFlow<Int> = _peers

    /** Newest first, capped. The single most useful thing to have on a phone during a field test. */
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    /**
     * A newer app build heard from a peer, or zero. From `Mailbox.newerVersion`, which is a
     * setting rather than a flow, so whatever learns of one puts it here for the screens.
     */
    private val _newer = MutableStateFlow(0)
    val newer: StateFlow<Int> = _newer

    /** How updating is going, from the button or from `AutoUpdate`, for the About screen. */
    private val _updateNote = MutableStateFlow("")
    val updateNote: StateFlow<String> = _updateNote

    private val _hotspot = MutableStateFlow<Hotspot?>(null)
    val hotspot: StateFlow<Hotspot?> = _hotspot

    data class Hotspot(val ssid: String, val password: String, val url: String)

    fun setRunning(value: Boolean) {
        _running.value = value
        if (!value) {
            _peers.value = 0
            _status.value = "Stopped"
        }
    }

    fun setStatus(text: String) {
        _status.value = text
    }

    fun setPeers(count: Int) {
        _peers.value = count
    }

    fun setNewer(build: Int) {
        _newer.value = build
    }

    fun setUpdateNote(text: String) {
        _updateNote.value = text
    }

    fun setHotspot(hotspot: Hotspot?) {
        _hotspot.value = hotspot
    }

    fun event(text: String) {
        _status.value = text
        val stamp = timestamp()
        _log.value = (listOf(stamp + "  " + text) + _log.value).take(MAX_LOG)
    }

    private val clock = SimpleDateFormat("HH:mm:ss", Locale.UK)

    private fun timestamp(): String = synchronized(clock) { clock.format(Date()) }

    private const val MAX_LOG = 200
}
