package club.laindon.mesh.hub

import android.content.Context
import club.laindon.mesh.Version
import java.io.File
import java.io.IOException

/**
 * The APK this phone is running, so that the app can hand itself to somebody standing next to you.
 *
 * Both ways out of here read the same installed file: the hub's web page streams it
 * ([forDownload]), and the Pass-it-on button sends a copy over Bluetooth ([forSending]). Neither
 * needs the internet, which is the point - the Update button's GitHub is exactly what is missing
 * when this app is wanted.
 *
 * The version is always right, because this is the running install rather than a download that may
 * have been sitting about.
 */
internal object OwnApk {

    /**
     * The one file this app was installed from, or null if there is no such single file. A split
     * install (Play delivers those) is several APKs that only Android's own installer can put back
     * together, and handing one of them on would produce a broken install rather than an error.
     */
    fun file(context: Context): File? {
        val info = context.applicationInfo
        if (!info.splitSourceDirs.isNullOrEmpty()) return null
        return File(info.sourceDir).takeIf { it.isFile && it.canRead() }
    }

    /** For the hub's web page. Null when this install cannot be handed on as one file. */
    fun forDownload(context: Context): AppDownload? {
        val apk = file(context) ?: return null
        return AppDownload(Version.NAME, apk.length()) { apk.inputStream() }
    }

    /**
     * A copy in the cache, because Bluetooth and the rest reach it through a FileProvider and the
     * install directory is not somewhere a FileProvider may point. Named after the version so that
     * whoever receives it can tell what they have got, and so that a copy left over from an older
     * version is never handed on by mistake.
     *
     * Blocks: it is about 16 MB.
     */
    fun forSending(context: Context): File {
        val apk = file(context) ?: throw IOException(
            "This install is in several parts, so the app cannot send itself on. Share the " +
                "download link instead."
        )
        val folder = File(context.cacheDir, "share")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The app could not be copied.")
        val copy = File(folder, "subspace-" + Version.NAME + ".apk")
        folder.listFiles()?.forEach { if (it != copy) it.delete() }
        if (copy.length() != apk.length()) apk.copyTo(copy, overwrite = true)
        return copy
    }
}
