package club.laindon.mesh.transport

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Devices the radios have heard, whether or not a meeting has come of it, for the Write screen.
 *
 * A device can be heard and still not be writable: its keys arrive in the signed hello, so until
 * the two have met it is only an advert. Showing it anyway says what is going on — heard but never
 * linking is a radio problem, never heard is a distance or settings one — and lets the owner ask
 * for a meeting now. Everything here is the advert's word: the name and code are hints, never
 * identity, and nothing is ever kept or sent.
 */
object Heard {

    /**
     * @param key transport-scoped and short-lived, like a Nearby endpoint or a BLE address.
     * @param advert the advertise string, `P|LDN-7K3F|Name`, or blank when the radio does not
     *   carry one until a link is open, as with Bluetooth LE.
     */
    data class Device(
        val key: String,
        val via: String,
        val advert: String,
        val state: String,
        val at: Long,
        /** Ages out when not heard again. False where the radio says when a device has gone. */
        val fades: Boolean,
    ) {
        val isHub: Boolean get() = Transport.parseAdvertiseName(advert).first
        val shortCode: String get() = Transport.parseAdvertiseName(advert).second
        val name: String get() = advert.split("|").getOrNull(2).orEmpty().trim()
    }

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices

    private val lock = Any()
    private val byKey = LinkedHashMap<String, Device>()

    /** Heard, or heard again. Keeps a known advert and state unless new ones are given. */
    fun heard(key: String, via: String, advert: String = "", state: String? = null, fades: Boolean = false) = synchronized(lock) {
        val now = System.currentTimeMillis()
        val old = byKey[key]
        val next = Device(
            key, via, advert.ifBlank { old?.advert.orEmpty() },
            state ?: old?.state ?: "heard", now, fades,
        )
        // A BLE scan reports the same device several times a second: only publish what changed.
        if (old != null && old.copy(at = now) == next && now - old.at < QUIET_MS) return
        byKey[key] = next
        publish(now)
    }

    /** What is happening with a device already heard. Ignored for one not heard. */
    fun state(key: String, state: String, advert: String = "") = synchronized(lock) {
        val old = byKey[key] ?: return
        byKey[key] = old.copy(state = state, advert = advert.ifBlank { old.advert }, at = System.currentTimeMillis())
        publish(System.currentTimeMillis())
    }

    fun gone(key: String) = synchronized(lock) {
        if (byKey.remove(key) != null) publish(System.currentTimeMillis())
    }

    fun clear(via: String) = synchronized(lock) {
        if (byKey.values.removeAll { it.via == via }) publish(System.currentTimeMillis())
    }

    private fun publish(now: Long) {
        byKey.values.removeAll { it.fades && now - it.at > FORGET_MS }
        while (byKey.size > MAX) byKey.remove(byKey.keys.first())
        _devices.value = byKey.values.sortedByDescending { it.at }
    }

    /** Nothing heard from it for this long and it has gone, or changed its BLE address. */
    private const val FORGET_MS = 5 * 60_000L
    private const val QUIET_MS = 30_000L
    private const val MAX = 40
}
