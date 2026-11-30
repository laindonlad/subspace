package club.laindon.mesh.core

/**
 * Device settings, as the shared code sees them. Android backs this with SharedPreferences
 * (`Prefs`), the desktop node with a properties file.
 *
 * The defaults are the deliberate limits from the design and belong in the implementations:
 * 50 MB of courier storage and 30-day expiry. Change them there, not at a call site.
 */
interface Settings {
    var isHub: Boolean
    var displayName: String

    /** Set when the user has asked the node to run; survives a restart for hubs. */
    var serviceEnabled: Boolean

    /** Storage ceiling for other people's mail, in bytes. */
    var courierCapBytes: Long

    /** Default expiry for new mail, in days. */
    var expiryDays: Int
}
