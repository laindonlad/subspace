package club.laindon.mesh.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import club.laindon.mesh.art.About
import club.laindon.mesh.hub.OwnApk
import club.laindon.mesh.update.Updates
import java.io.File

/**
 * Hands the app itself to a phone next to you, through whatever on this phone can carry a file:
 * Bluetooth on any Android, Quick Share where there is Google Play services, a cable, an SD card.
 *
 * Android's own share list does the work, so there is no transfer code here and nothing new to ask
 * permission for. Bluetooth file transfer is the Android system's, not this app's: the receiving
 * phone needs no app, no pairing beyond accepting the file, and no Play services.
 */
internal class AppSender(private val context: Context) {

    /** Blocks while ~16 MB is copied out of the install. */
    fun prepare(): File = OwnApk.forSending(context)

    fun send(apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", apk)
        val send = Intent(Intent.ACTION_SEND)
            .setType(Updates.APK_MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, About.PASS_ON_TITLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The grant rides on clipData as well, because not every share target reads the
            // permission off an extra.
            .apply { clipData = ClipData.newRawUri(apk.name, uri) }
        context.startActivity(
            Intent.createChooser(send, About.PASS_ON_TITLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }
}
