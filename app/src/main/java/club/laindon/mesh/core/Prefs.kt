package club.laindon.mesh.core

import android.content.Context

/** Device settings. Small enough to stay in SharedPreferences. */
class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var isHub: Boolean
        get() = p.getBoolean(K_HUB, false)
        set(v) = p.edit().putBoolean(K_HUB, v).apply()

    var displayName: String
        get() = p.getString(K_NAME, "") ?: ""
        set(v) = p.edit().putString(K_NAME, v).apply()

    /** Set when the user has asked the service to run; survives reboot for hub phones. */
    var serviceEnabled: Boolean
        get() = p.getBoolean(K_SERVICE, false)
        set(v) = p.edit().putBoolean(K_SERVICE, v).apply()

    /** Storage ceiling for other people's mail, in bytes. */
    var courierCapBytes: Long
        get() = p.getLong(K_CAP, 50L * 1024 * 1024)
        set(v) = p.edit().putLong(K_CAP, v).apply()

    /** Default expiry for new mail, in days. */
    var expiryDays: Int
        get() = p.getInt(K_EXPIRY, 30)
        set(v) = p.edit().putInt(K_EXPIRY, v).apply()

    private companion object {
        const val K_HUB = "hub_mode"
        const val K_NAME = "display_name"
        const val K_SERVICE = "service_enabled"
        const val K_CAP = "courier_cap"
        const val K_EXPIRY = "expiry_days"
    }
}
