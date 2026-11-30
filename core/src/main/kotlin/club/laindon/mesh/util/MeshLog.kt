package club.laindon.mesh.util

/**
 * The one thing `:core` needed from Android that has no plain-JVM equivalent: a log.
 *
 * `android.util.Log` is a static class, so the shared code calls this instead and each platform
 * installs a sink at startup — the Android app forwards to logcat so
 * `adb logcat -s SyncEngine:V Mailbox:V` keeps working unchanged, and the desktop node writes to
 * the console and a rolling file. Tags are the same strings either way.
 */
object MeshLog {

    interface Sink {
        fun log(level: Char, tag: String, message: String, error: Throwable?)
    }

    /** Until a platform installs its own, go to stderr so nothing is silently lost. */
    @Volatile
    var sink: Sink = object : Sink {
        override fun log(level: Char, tag: String, message: String, error: Throwable?) {
            System.err.println(level + "/" + tag + ": " + message)
            error?.printStackTrace()
        }
    }

    fun d(tag: String, message: String) = sink.log('D', tag, message, null)
    fun i(tag: String, message: String) = sink.log('I', tag, message, null)
    fun w(tag: String, message: String) = sink.log('W', tag, message, null)
    fun w(tag: String, message: String, error: Throwable?) = sink.log('W', tag, message, error)
    fun e(tag: String, message: String, error: Throwable?) = sink.log('E', tag, message, error)
}
