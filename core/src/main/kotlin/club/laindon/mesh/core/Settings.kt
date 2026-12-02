package club.laindon.mesh.core

/**
 * Device settings, as the shared code sees them. Android backs this with SharedPreferences
 * (`Prefs`), the desktop node with a properties file.
 *
 * The defaults are the deliberate limits from the design and belong in the implementations:
 * 50 MB of courier storage, 30-day expiry and a week of carrying. Change them there, not at a
 * call site.
 */
interface Settings {
    var isHub: Boolean
    var displayName: String

    /** Set when the user has asked the node to run; survives a restart for hubs. */
    var serviceEnabled: Boolean

    /** Storage ceiling for other people's mail, in bytes. */
    var courierCapBytes: Long

    /**
     * Days this device carries other people's mail before letting it go. Zero means until it
     * expires, which is what a hub does whatever this says: a hub is the mailbox of record.
     */
    var courierDays: Int

    /** Default expiry for new mail, in days. */
    var expiryDays: Int

    /** Copies a message written here starts with: one of [Mailbox.COPY_CHOICES]. */
    var copies: Int

    /** Mailbox ID of the hub this person collects from. Blank means none: opt-in. */
    var homeHub: String

    /** When [homeHub] was last changed. Zero means it never has been. */
    var homeHubAt: Long

    /** When the block list last changed. Zero means it never has. */
    var blockedAt: Long

    /** Noticeboard rooms added on this device, one to a line. */
    var rooms: String

    /**
     * The rooms this device's owner owns, with who is banned from each, as `Wire.roomsText` writes them.
     * This is the copy that counts: the announcement is made from it.
     */
    var ownedRooms: String

    /**
     * Phones blocked along with an address, one to a line as "tag address": the tag, and whoever was
     * blocked when it was learnt. A new install on the same phone is blocked when its announcement comes.
     */
    var blockedDevices: String

    /**
     * What this device is, for [club.laindon.mesh.proto.Wire.deviceTag]: on Android the ANDROID_ID, which
     * stays the same when the app is reinstalled. Blank where the platform says nothing, as in tests.
     */
    val deviceId: String get() = ""

    /**
     * When this device joined the mesh, in millis. It asks peers for no notice posted before
     * then, so arriving does not mean a month of other people's board. Zero means not yet
     * stamped; `Mailbox.announce` does that on first run.
     */
    var joinedAt: Long

    /**
     * The newest app build heard in a peer's hello, and when it was heard. Zero means none.
     *
     * Read [Mailbox.newerVersion] rather than this: these two are the raw note, and that applies
     * the cap and the age-out that make an unsigned claim safe to show somebody.
     */
    var seenVersion: Int
    var seenVersionAt: Long
}
