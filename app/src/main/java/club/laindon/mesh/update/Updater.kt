package club.laindon.mesh.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import club.laindon.mesh.service.MeshState
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.io.IOException

/**
 * Fetches a newer APK and installs it over this one, for the Update button and for [AutoUpdate].
 *
 * The install goes through a [PackageInstaller] session. From Android 12 an app may update itself that
 * way without asking, so the app closes, the new version takes its place and the mesh comes back by
 * itself (`BootReceiver` on `MY_PACKAGE_REPLACED`). Before 12 Android always asks, and [InstallReceiver]
 * puts the question in front of the person. Android refuses an APK signed with another key, and any
 * older version, whoever asks: that, not anything here, is what makes installing safe.
 */
internal class Updater(context: Context) {

    private val context = context.applicationContext

    class Download(val name: String, val version: Int, val apk: File)

    /** The APK, or null if nothing newer is published. Blocks. Only one at a time: see [lock]. */
    fun fetch(say: (String) -> Unit): Download? {
        say("Checking...")
        val offer = Updates.check(Updates.APK)
        if (offer == null) {
            say("This is the newest version.")
            return null
        }
        val folder = File(context.cacheDir, "updates")
        ready = null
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
        return Download(offer.name, offer.version, apk).also { ready = it }
    }

    /** Hands [download] to Android. What happens next arrives at [InstallReceiver]. Blocks while copying. */
    fun install(download: Download) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(download.apk.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Granted only to an app updating itself, or the one that installed it; otherwise Android asks.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                download.apk.inputStream().use { input ->
                    session.openWrite(Updates.APK, 0, download.apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val result = Intent(context, InstallReceiver::class.java)
                    .setPackage(context.packageName)
                    .putExtra(InstallReceiver.EXTRA_NAME, download.name)
                // Mutable: the installer writes the outcome into it.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                MeshState.setUpdateNote("Installing version " + download.name + ". Subspace will close and start again.")
                session.commit(PendingIntent.getBroadcast(context, id, result, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw IOException("Android would not take the update: " + (e.message ?: e.javaClass.simpleName), e)
        }
    }

    /** Only to explain early. Android checks for itself, so an APK this cannot read is let through. */
    @Suppress("DEPRECATION", "PackageManagerGetSignatures")
    private fun sameSigner(apk: File): Boolean {
        val pm = context.packageManager
        val theirs = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)?.signatures ?: return true
        val ours = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures ?: return true
        return theirs.toSet() == ours.toSet()
    }

    companion object {
        /** The button and [AutoUpdate] share one download folder, so only one of them fetches at a time. */
        val lock = Mutex()

        /** Downloaded and checked, and not installed yet. Read and written under [lock]. */
        @Volatile
        var ready: Download? = null
    }
}
