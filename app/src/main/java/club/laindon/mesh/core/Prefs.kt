package club.laindon.mesh.core

import android.content.Context

/**
 * Android's [Settings]. Small enough to stay in SharedPreferences.
 *
 * The defaults live here rather than in the interface, so the desktop node's `FileSettings` can
 * hold the same numbers in one obvious place on its own side.
 */
class Prefs(context: Context) : Settings {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    override var isHub: Boolean
        get() = p.getBoolean(K_HUB, false)
        set(v) = p.edit().putBoolean(K_HUB, v).apply()

    override var displayName: String
        get() = p.getString(K_NAME, "") ?: ""
        set(v) = p.edit().putString(K_NAME, v).apply()

    /** Set when the user has asked the service to run; survives reboot for hub phones. */
    override var serviceEnabled: Boolean
        get() = p.getBoolean(K_SERVICE, false)
        set(v) = p.edit().putBoolean(K_SERVICE, v).apply()

    /** Storage ceiling for other people's mail, in bytes. */
    override var courierCapBytes: Long
        get() = p.getLong(K_CAP, 50L * 1024 * 1024)
        set(v) = p.edit().putLong(K_CAP, v).apply()

    /** Default expiry for new mail, in days. */
    override var expiryDays: Int
        get() = p.getInt(K_EXPIRY, 30)
        set(v) = p.edit().putInt(K_EXPIRY, v).apply()

    /**
     * Whether this phone also listens on a Bluetooth server socket for the PC hub to call.
     *
     * Off by default: it is one more radio to keep awake, and a phone-only cluster has no use for
     * it. Turn it on for the phones that should be able to reach a Windows or N100 hub, which in
     * practice means all of them once there is one. Not part of [Settings], because the desktop
     * node is always the dialling side and so has no equivalent switch.
     */
    var bluetoothLink: Boolean
        get() = p.getBoolean(K_BT_LINK, false)
        set(v) = p.edit().putBoolean(K_BT_LINK, v).apply()

    private companion object {
        const val K_HUB = "hub_mode"
        const val K_NAME = "display_name"
        const val K_SERVICE = "service_enabled"
        const val K_CAP = "courier_cap"
        const val K_EXPIRY = "expiry_days"
        const val K_BT_LINK = "bluetooth_link"
    }
}
