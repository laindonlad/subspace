package club.laindon.mesh.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import club.laindon.mesh.core.Prefs

/**
 * Brings a hub phone back by itself after a power cut or an app update. The mesh is on
 * unless the user has pressed Stop, and a phone that was stopped stays stopped.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        if (Prefs(context).serviceEnabled) MeshService.start(context)
    }
}
