package club.laindon.mesh.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import club.laindon.mesh.update.Updates
import java.io.File
import java.io.IOException

/** Fetches a newer APK and shows it to Android's installer, which asks the person before replacing anything. */
internal class Updater(private val context: Context) {

    /** The APK, or null if this is the newest. Blocks. */
    fun fetch(say: (String) -> Unit): File? {
        say("Checking...")
        val offer = Updates.check(Updates.APK)
        if (offer == null) {
            say("This is the newest version.")
            return null
        }
        val folder = File(context.cacheDir, "updates")
        folder.deleteRecursively()
        if (!folder.mkdirs()) throw IOException("The download could not be saved.")
        val apk = File(folder, Updates.APK)
        Updates.download(offer, apk) { say("Downloading " + offer.name + ": " + it + "%") }
        if (!sameSigner(apk)) {
            apk.delete()
            // Android would only say "not installed", and the obvious next step loses everything.
            throw IOException(
                "Version " + offer.name + " was signed with a different key, so it cannot update this " +
                    "one. Uninstalling this one first would delete your keys and messages."
            )
        }
        say("Version " + offer.name + " is ready to install.")
        return apk
    }

    fun install(apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Only to explain early. Android checks for itself, so an APK this cannot read is let through. */
    @Suppress("DEPRECATION", "PackageManagerGetSignatures")
    private fun sameSigner(apk: File): Boolean {
        val pm = context.packageManager
        val theirs = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)?.signatures ?: return true
        val ours = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures ?: return true
        return theirs.toSet() == ours.toSet()
    }
}
