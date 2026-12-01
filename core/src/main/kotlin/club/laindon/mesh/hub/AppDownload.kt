package club.laindon.mesh.hub

import club.laindon.mesh.update.Updates
import java.io.InputStream

/**
 * A copy of the Android app that a hub can hand out over its own Wi-Fi.
 *
 * The Update button needs GitHub, which is the one thing nobody has in the situation this app is
 * for. So a hub carries the installer itself: a phone hub hands out the APK it is running, and a
 * PC hub hands out the one packed into its own download. No internet, no account, and nothing
 * anyone had to think of beforehand.
 *
 * [open] is called once per download and the stream is closed afterwards, so it has to return a
 * fresh one each time. [size] must be the exact length of what [open] gives, because the page
 * promises it to the browser as the content length.
 */
class AppDownload(
    val version: String,
    val size: Long,
    val open: () -> InputStream,
) {
    companion object {
        /** The name a browser saves it as, and the path it is served on. */
        const val FILE = Updates.APK
    }
}
