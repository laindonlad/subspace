package club.laindon.mesh.art

import club.laindon.mesh.Version
import club.laindon.mesh.update.Updates

/** The words on the About screen, here so that the phone and the PC say the same thing. */
object About {

    class Part(val icon: Art.Icon, val title: String, val text: String)

    const val TITLE = "About Subspace"

    /** The button on the header picture. */
    const val BUTTON = "About"

    const val UPDATE = "Check for updates"
    const val UPDATE_TITLE = "Version " + Version.NAME
    const val UPDATE_NOTE =
        "Looks on GitHub for a newer version, then downloads and installs it. This is the only thing " +
            "that needs the internet, and it happens only when you press the button. It downloads up to 30 MB."

    /** The phone's: it also updates by itself, which the PC does not. */
    const val UPDATE_NOTE_PHONE =
        "Looks on GitHub for a newer version, then downloads and installs it. It downloads up to 30 MB. " +
            "Updating is the only thing that needs the internet. The app also updates by itself, on " +
            "Wi-Fi, when it meets a device running a newer version; that can be turned off in Settings."

    const val AUTO_UPDATE_NOTE =
        "When this phone meets a device running a newer version, it fetches that version from GitHub " +
            "the next time it has Wi-Fi, and installs it while the app is not on screen. Android 12 and " +
            "newer install it without asking; older ones ask with a notification. Your messages and " +
            "keys are kept."

    /** The one line a device shows when a peer's hello said it was running a later build. */
    fun newerSeen(build: Int): String =
        "A device nearby is running build " + build + ". This one is build " + Version.CODE +
            " (" + Version.NAME + ")."

    const val NEWER_TITLE = "A newer version is going round"
    private const val NEWER_WHY =
        "Devices on different versions still exchange messages, but a newer one may do things this " +
            "one cannot, so it is worth catching up when you can. "
    const val NEWER_PHONE = NEWER_WHY +
        "With Wi-Fi, this phone fetches it by itself, or the button above does it now. Without: open a hub's Wi-Fi noticeboard page and " +
            "download the app there, or ask someone who has the newer one to send it to you with " +
            "\"Pass the app on\"."
    const val NEWER_PC = NEWER_WHY +
        "With internet, the button above does it. Without, nothing reaches a PC over the mesh: the " +
            "Windows download has to be copied across by hand, or run a phone as the hub instead."

    const val SHARE = "Share download link"
    const val SHARE_COPY = "Copy download link"
    const val SHARE_TITLE = "Share Subspace"
    const val SHARE_NOTE =
        "Gives someone a link to the Android app on GitHub. Sending the link and downloading the app both " +
            "need the internet, so do it while there is some."
    const val SHARE_TEXT =
        "Subspace: short messages between people nearby, with no internet or mobile signal. " +
            "Download the Android app: " + Updates.APK_LINK

    const val PASS_ON = "Send the app"
    const val PASS_ON_TITLE = "Pass the app on"
    const val PASS_ON_NOTE =
        "Sends the app itself to a phone next to you, over Bluetooth or anything else on this phone " +
            "that carries a file. No internet, no link to follow, and nothing needed on their phone. " +
            "They will have to let Android install it, which it asks about the first time."
    const val PASS_ON_HUB =
        "A hub hands the app out as well: anyone on its Wi-Fi can open the noticeboard page and " +
            "download it there, which is quicker than Bluetooth when several people need it."

    val PARTS = listOf(
        Part(
            Art.PEOPLE, "What it is for",
            "A grid-down communication app. It helps local communities stay in touch and share " +
                "information when the usual networks are not working.",
        ),
        Part(
            Art.BLUETOOTH, "Works on Bluetooth",
            "It needs no internet, no Wi-Fi and no mobile signal. Wi-Fi and mobile data can be turned " +
                "off to save power. Just keep Bluetooth on.",
        ),
        Part(
            Art.PHONE, "What it runs on",
            "Any Android device with Bluetooth should be able to run the app, if it has Android 7 or " +
                "newer and Google Play services. Android 12 and older also need location turned on to " +
                "find other phones. A device without Play services, such as an Amazon Fire tablet, " +
                "works on Bluetooth alone: it calls other devices itself, and reaches any that are " +
                "set to answer.",
        ),
        Part(
            Art.HUB, "With a PC",
            "On a Windows PC with Bluetooth it can act as a central hub and mailbox server. It holds " +
                "messages and notices and passes them to phones as they come by.",
        ),
        Part(
            Art.HOPS, "Without a PC",
            "If no PC is set up, phones just exchange messages and notices between themselves as " +
                "people meet.",
        ),
    )
}
