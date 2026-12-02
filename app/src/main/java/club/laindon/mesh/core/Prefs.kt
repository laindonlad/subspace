package club.laindon.mesh.core

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings.Secure

/**
 * Android's [Settings]. Small enough to stay in SharedPreferences.
 *
 * The defaults live here rather than in the interface, so the desktop node's `FileSettings` can
 * hold the same numbers in one obvious place on its own side.
 */
class Prefs(context: Context) : Settings {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /**
     * From Android 8 the same for this app on this phone until a factory reset, through uninstalling and
     * installing again, because it goes with the signing key. Only ever sent as a hash (Wire.deviceTag).
     */
    @SuppressLint("HardwareIds")
    override val deviceId: String =
        runCatching { Secure.getString(context.applicationContext.contentResolver, Secure.ANDROID_ID) }.getOrNull().orEmpty()

    init {
        // A hub used to be able to say where it stood.
        if (p.contains("hub_place")) p.edit().remove("hub_place").apply()
    }

    override var isHub: Boolean
        get() = p.getBoolean(K_HUB, false)
        set(v) = p.edit().putBoolean(K_HUB, v).apply()

    override var displayName: String
        get() = p.getString(K_NAME, "") ?: ""
        set(v) = p.edit().putString(K_NAME, v).apply()

    /**
     * Whether the mesh should be running. On until someone presses Stop, so a new phone meshes
     * without being set up; Stop is remembered across restarts of the app and the phone.
     */
    override var serviceEnabled: Boolean
        get() = p.getBoolean(K_SERVICE, true)
        set(v) = p.edit().putBoolean(K_SERVICE, v).apply()

    /** Storage ceiling for other people's mail, in bytes. */
    override var courierCapBytes: Long
        get() = p.getLong(K_CAP, 50L * 1024 * 1024)
        set(v) = p.edit().putLong(K_CAP, v).apply()

    /**
     * Days this phone carries other people's mail before letting it go. A week by default: a
     * phone is a courier, not an archive, and nobody should have to think about this.
     */
    override var courierDays: Int
        get() = p.getInt(K_CARRY, Mailbox.CARRY_DAYS)
        set(v) = p.edit().putInt(K_CARRY, v).apply()

    /** Default expiry for new mail, in days. */
    override var expiryDays: Int
        get() = p.getInt(K_EXPIRY, 30)
        set(v) = p.edit().putInt(K_EXPIRY, v).apply()

    override var copies: Int
        get() = p.getInt(K_COPIES, Mailbox.SHARES)
        set(v) = p.edit().putInt(K_COPIES, v).apply()

    override var homeHub: String
        get() = p.getString(K_HOME_HUB, "") ?: ""
        set(v) = p.edit().putString(K_HOME_HUB, v).apply()

    override var homeHubAt: Long
        get() = p.getLong(K_HOME_HUB_AT, 0L)
        set(v) = p.edit().putLong(K_HOME_HUB_AT, v).apply()

    override var blockedAt: Long
        get() = p.getLong(K_BLOCKED_AT, 0L)
        set(v) = p.edit().putLong(K_BLOCKED_AT, v).apply()

    override var rooms: String
        get() = p.getString(K_ROOMS, "") ?: ""
        set(v) = p.edit().putString(K_ROOMS, v).apply()

    override var ownedRooms: String
        get() = p.getString(K_OWNED_ROOMS, "") ?: ""
        set(v) = p.edit().putString(K_OWNED_ROOMS, v).apply()

    override var blockedDevices: String
        get() = p.getString(K_BLOCKED_DEVICES, "") ?: ""
        set(v) = p.edit().putString(K_BLOCKED_DEVICES, v).apply()

    override var joinedAt: Long
        get() = p.getLong(K_JOINED, 0L)
        set(v) = p.edit().putLong(K_JOINED, v).apply()

    override var seenVersion: Int
        get() = p.getInt(K_SEEN_VERSION, 0)
        set(v) = p.edit().putInt(K_SEEN_VERSION, v).apply()

    override var seenVersionAt: Long
        get() = p.getLong(K_SEEN_VERSION_AT, 0L)
        set(v) = p.edit().putLong(K_SEEN_VERSION_AT, v).apply()

    /**
     * Whether this phone lets a PC hub find and call it.
     *
     * On by default, so that meeting a hub needs no setup: one low-power BLE advert a second and
     * an idle server socket is what it costs. Not part of [Settings], because the desktop
     * node is always the dialling side and so has no equivalent switch.
     */
    var bluetoothLink: Boolean
        get() = p.getBoolean(K_BT_LINK, true)
        set(v) = p.edit().putBoolean(K_BT_LINK, v).apply()

    /**
     * Whether a newer version heard of from a peer is fetched from GitHub and installed by itself, on
     * Wi-Fi and while the app is not on screen. On by default. See `AutoUpdate`.
     */
    var autoUpdate: Boolean
        get() = p.getBoolean(K_AUTO_UPDATE, true)
        set(v) = p.edit().putBoolean(K_AUTO_UPDATE, v).apply()

    /** The build `AutoUpdate` last went looking for, and when, so that it looks once a day at most. */
    var autoUpdateTried: Int
        get() = p.getInt(K_AUTO_TRIED, 0)
        set(v) = p.edit().putInt(K_AUTO_TRIED, v).apply()

    var autoUpdateTriedAt: Long
        get() = p.getLong(K_AUTO_TRIED_AT, 0L)
        set(v) = p.edit().putLong(K_AUTO_TRIED_AT, v).apply()

    private companion object {
        const val K_HUB = "hub_mode"
        const val K_NAME = "display_name"
        const val K_SERVICE = "service_enabled"
        const val K_CAP = "courier_cap"
        const val K_CARRY = "courier_days"
        const val K_EXPIRY = "expiry_days"
        const val K_COPIES = "copies"
        const val K_HOME_HUB = "home_hub"
        const val K_HOME_HUB_AT = "home_hub_at"
        const val K_BLOCKED_AT = "blocked_at"
        const val K_ROOMS = "rooms"
        const val K_OWNED_ROOMS = "owned_rooms"
        const val K_BLOCKED_DEVICES = "blocked_devices"
        const val K_JOINED = "joined_at"
        const val K_SEEN_VERSION = "seen_version"
        const val K_SEEN_VERSION_AT = "seen_version_at"
        const val K_BT_LINK = "bluetooth_link"
        const val K_AUTO_UPDATE = "auto_update"
        const val K_AUTO_TRIED = "auto_update_tried"
        const val K_AUTO_TRIED_AT = "auto_update_tried_at"
    }
}
