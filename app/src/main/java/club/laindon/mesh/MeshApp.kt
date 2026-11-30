package club.laindon.mesh

import android.app.Application
import club.laindon.mesh.core.Mailbox

/**
 * Holds the one Mailbox the whole process shares, so the service and the UI are always looking
 * at the same store and the same identity.
 */
class MeshApp : Application() {

    val mailbox: Mailbox by lazy { AndroidMesh.mailbox(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Before anything in :core has a chance to log, so nothing goes to stderr unseen.
        AndroidMesh.installLogSink()
    }

    companion object {
        lateinit var instance: MeshApp
            private set
    }
}
