package club.laindon.mesh.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import club.laindon.mesh.R
import club.laindon.mesh.service.MeshState
import club.laindon.mesh.util.MeshLog

/**
 * What Android says about an install [Updater] asked for. A success is seldom heard: the app is
 * replaced, and comes back through `BootReceiver`.
 *
 * When Android wants the person to agree, which before Android 12 is always, the question is put in
 * front of them if the app is on screen, and otherwise left as a notification: an app in the
 * background may not open a window, and nobody wants one appearing over something else.
 */
class InstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(EXTRA_NAME) ?: "the new version"
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val shown = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                val opened = shown && runCatching { context.startActivity(confirm) }.isSuccess
                if (!opened) ask(context, name, confirm)
                MeshState.setUpdateNote("Version $name is ready. Android asks before installing it.")
            }

            PackageInstaller.STATUS_SUCCESS -> MeshState.setUpdateNote("Version $name is installed.")

            PackageInstaller.STATUS_FAILURE_ABORTED ->
                MeshState.setUpdateNote("Version $name was not installed. Press the button to try again.")

            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                MeshLog.w(TAG, "install of $name failed: $status $why")
                MeshState.event("Update to $name failed")
                MeshState.setUpdateNote(
                    "Version $name could not be installed" + (if (why.isNullOrBlank()) "." else ": $why")
                )
            }
        }
    }

    private fun ask(context: Context, name: String, confirm: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Updates", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "A newer version is ready to install" },
            )
        }
        val tap = PendingIntent.getActivity(
            context, 0, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_mesh)
                .setContentTitle("Subspace $name is ready")
                .setContentText("Tap to install it. Your messages and keys are kept.")
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val TAG = "Updater"
        const val EXTRA_NAME = "club.laindon.mesh.UPDATE_NAME"
        private const val CHANNEL_ID = "updates"
        private const val NOTIFICATION_ID = 2
    }
}
