package club.laindon.mesh.desktop.store

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Settings
import club.laindon.mesh.crypto.SecretStore
import java.io.File
import java.util.Properties

/**
 * Where a desktop node keeps its state: one directory, three files.
 *
 *   settings.properties   what this node is and does — readable, editable, commented
 *   identity.properties   the secret keys. Back this up; losing it means a new mailbox address.
 *   mesh.db               the records
 *
 * Under `%LOCALAPPDATA%\Subspace` on Windows by default, overridable with `--data <dir>` so a
 * hub can keep everything on a USB stick that moves between machines.
 */
class NodeFiles(val directory: File) {

    init {
        directory.mkdirs()
    }

    val settings = File(directory, "settings.properties")
    val identity = File(directory, "identity.properties")
    val database = File(directory, "mesh.db")

    companion object {
        fun default(): File {
            val local = System.getenv("LOCALAPPDATA")
            return if (!local.isNullOrBlank()) {
                File(local, "Subspace")
            } else {
                File(System.getProperty("user.home"), ".subspace")
            }
        }
    }
}

/** A properties file that writes itself out as soon as anything changes. */
open class PropertyFile(private val file: File, private val comment: String) {

    protected val values = Properties()

    init {
        if (file.exists()) file.inputStream().use { values.load(it) }
    }

    protected fun string(key: String, fallback: String): String =
        values.getProperty(key) ?: fallback

    protected fun boolean(key: String, fallback: Boolean): Boolean =
        values.getProperty(key)?.toBooleanStrictOrNull() ?: fallback

    protected fun int(key: String, fallback: Int): Int =
        values.getProperty(key)?.toIntOrNull() ?: fallback

    protected fun long(key: String, fallback: Long): Long =
        values.getProperty(key)?.toLongOrNull() ?: fallback

    protected fun set(key: String, value: String) {
        values.setProperty(key, value)
        save()
    }

    protected fun save() {
        file.parentFile?.mkdirs()
        file.outputStream().use { values.store(it, comment) }
    }
}

/**
 * The desktop [Settings], plus the handful of options that only mean something on a PC.
 *
 * The defaults repeat the numbers from Android's `Prefs` rather than sharing a constant, because
 * they are policy for one node, not protocol: a mini PC with a 500 GB disk may well want a far
 * larger courier cap than a phone, and nothing breaks if the two disagree.
 */
class FileSettings(file: File) : PropertyFile(file, "Subspace node settings"), Settings {

    init {
        // A hub used to be able to say where it stood.
        if (values.remove("hub.place") != null) save()
    }

    /**
     * A PC node is almost always a hub — that is the entire reason to run one — so unlike the
     * phone this defaults to true.
     */
    override var isHub: Boolean
        get() = boolean(K_HUB, true)
        set(v) = set(K_HUB, v.toString())

    override var displayName: String
        get() = string(K_NAME, "")
        set(v) = set(K_NAME, v)

    override var serviceEnabled: Boolean
        get() = boolean(K_SERVICE, true)
        set(v) = set(K_SERVICE, v.toString())

    /** 2 GB by default: a hub on a mini PC has disk to spare, and it is the mailbox of record. */
    override var courierCapBytes: Long
        get() = long(K_CAP, 2L * 1024 * 1024 * 1024)
        set(v) = set(K_CAP, v.toString())

    /**
     * Zero: a PC node holds other people's mail until it expires. It is almost always a hub, which
     * ignores this anyway, and a node on mains with a disk has no reason to let go early.
     */
    override var courierDays: Int
        get() = int(K_CARRY, 0)
        set(v) = set(K_CARRY, v.toString())

    override var expiryDays: Int
        get() = int(K_EXPIRY, 30)
        set(v) = set(K_EXPIRY, v.toString())

    override var copies: Int
        get() = int(K_COPIES, Mailbox.SHARES)
        set(v) = set(K_COPIES, v.toString())

    override var homeHub: String
        get() = string(K_HOME_HUB, "")
        set(v) = set(K_HOME_HUB, v)

    override var homeHubAt: Long
        get() = long(K_HOME_HUB_AT, 0L)
        set(v) = set(K_HOME_HUB_AT, v.toString())

    override var blockedAt: Long
        get() = long(K_BLOCKED_AT, 0L)
        set(v) = set(K_BLOCKED_AT, v.toString())

    override var rooms: String
        get() = string(K_ROOMS, "")
        set(v) = set(K_ROOMS, v)

    override var joinedAt: Long
        get() = long(K_JOINED, 0L)
        set(v) = set(K_JOINED, v.toString())

    override var seenVersion: Int
        get() = int(K_SEEN_VERSION, 0)
        set(v) = set(K_SEEN_VERSION, v.toString())

    override var seenVersionAt: Long
        get() = long(K_SEEN_VERSION_AT, 0L)
        set(v) = set(K_SEEN_VERSION_AT, v.toString())

    // ---- desktop only ---------------------------------------------------

    /** Find and call phones over Bluetooth Low Energy, with no pairing. The reason this node exists. */
    var ble: Boolean
        get() = boolean(K_BLE, true)
        set(v) = set(K_BLE, v.toString())

    /** Also dial phones paired in Windows, over Bluetooth RFCOMM. */
    var bluetooth: Boolean
        get() = boolean(K_BT, true)
        set(v) = set(K_BT, v.toString())

    /**
     * Only call paired devices whose Bluetooth class of device says they are a phone or a
     * computer. Set false to try everything that is paired, which is worth doing exactly once
     * when a phone is not being called and you want to know whether Windows is reporting its
     * class oddly. Leaving it false makes the node dial headsets and keyboards every minute.
     */
    var bluetoothPhonesOnly: Boolean
        get() = boolean(K_BT_FILTER, true)
        set(v) = set(K_BT_FILTER, v.toString())

    /** The noticeboard page. 0 switches it off. */
    var webPort: Int
        get() = int(K_WEB_PORT, 8080)
        set(v) = set(K_WEB_PORT, v.toString())

    /**
     * Accept mesh links over TCP on this port. 0 switches it off.
     *
     * This is the link to bring up first when something is not working: it proves the mailbox and
     * the sync exchange are talking to each other before the Bluetooth radio is in the picture.
     */
    var tcpPort: Int
        get() = int(K_TCP_PORT, 0)
        set(v) = set(K_TCP_PORT, v.toString())

    /** Other nodes to call over TCP, as `host` or `host:port`, comma separated. */
    var tcpDial: String
        get() = string(K_TCP_DIAL, "")
        set(v) = set(K_TCP_DIAL, v)

    private companion object {
        const val K_HUB = "hub"
        const val K_NAME = "name"
        const val K_SERVICE = "autostart"
        const val K_CAP = "courier.cap.bytes"
        const val K_CARRY = "courier.days"
        const val K_EXPIRY = "expiry.days"
        const val K_COPIES = "copies"
        const val K_HOME_HUB = "home.hub"
        const val K_HOME_HUB_AT = "home.hub.at"
        const val K_BLOCKED_AT = "blocked.at"
        const val K_ROOMS = "rooms"
        const val K_JOINED = "joined.at"
        const val K_SEEN_VERSION = "seen.version"
        const val K_SEEN_VERSION_AT = "seen.version.at"
        const val K_BLE = "bluetooth.le"
        const val K_BT = "bluetooth"
        const val K_BT_FILTER = "bluetooth.phones.only"
        const val K_WEB_PORT = "web.port"
        const val K_TCP_PORT = "tcp.port"
        const val K_TCP_DIAL = "tcp.dial"
    }
}

/**
 * The secret keys, in a file of their own so it is obvious what to back up and what to guard.
 *
 * On Windows the directory is under the user profile, so another user account cannot read it, but
 * anything running as this user can. The [SecretStore] TODO applies here as much as on Android:
 * the proper fix on Windows is DPAPI (`CryptProtectData`), which ties the file to this user
 * account so a copy of it is useless elsewhere. Worth doing before the hub holds real traffic.
 */
class FileSecretStore(file: File) : PropertyFile(file, "Subspace keys - BACK THIS UP, GUARD IT"),
    SecretStore {

    override fun get(key: String): String? = values.getProperty(key)

    override fun putAll(entries: Map<String, String>) {
        entries.forEach { (key, value) -> values.setProperty(key, value) }
        save()
    }
}
