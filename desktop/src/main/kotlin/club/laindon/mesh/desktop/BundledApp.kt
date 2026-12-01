package club.laindon.mesh.desktop

import club.laindon.mesh.Version
import club.laindon.mesh.hub.AppDownload
import club.laindon.mesh.update.Updates
import java.io.IOException
import java.net.URL

/**
 * The Android app, carried inside this node's own jar so that a hub can hand it out when there is
 * no internet to fetch it from. See the bundleApp task in desktop/build.gradle.kts for how it gets
 * in there, and why it is in the jar rather than beside it.
 *
 * A build made without an APK to hand - no Android SDK, or :app never assembled - carries none.
 * That is not an error: the node says so at startup and the web page offers Bluetooth instead.
 *
 * The version is this node's own, which is right by construction: the APK was built from the same
 * gradle.properties in the same run, and an update replaces the jar and the APK inside it together.
 */
internal object BundledApp {

    private const val RESOURCE = "/" + Updates.APK

    /** Null when this build carries no copy. Worked out once: the slow path reads 16 MB. */
    val download: AppDownload? by lazy { build() }

    private fun build(): AppDownload? {
        val url = BundledApp::class.java.getResource(RESOURCE) ?: return null
        val size = size(url) ?: return null
        return AppDownload(Version.NAME, size) {
            BundledApp::class.java.getResourceAsStream(RESOURCE)
                ?: throw IOException("the app is no longer in this build")
        }
    }

    /**
     * The jar entry's length. Counted the slow way if the URL will not say, because the page
     * promises the length to the browser and a wrong one truncates the download.
     */
    private fun size(url: URL): Long? {
        runCatching { url.openConnection().contentLengthLong }.getOrNull()
            ?.takeIf { it > 0 }?.let { return it }
        return runCatching {
            BundledApp::class.java.getResourceAsStream(RESOURCE)!!.use { input ->
                var total = 0L
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                }
                total
            }
        }.getOrNull()?.takeIf { it > 0 }
    }
}
