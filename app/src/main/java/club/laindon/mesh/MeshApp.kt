package club.laindon.mesh

import android.app.Application
import club.laindon.mesh.core.Mailbox

/**
 * Holds the one Mailbox the whole process shares, so the service and the UI are always looking
 * at the same store and the same identity.
 */
class MeshApp : Application() {

    val mailbox: Mailbox by lazy { Mailbox(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: MeshApp
            private set
    }
}
