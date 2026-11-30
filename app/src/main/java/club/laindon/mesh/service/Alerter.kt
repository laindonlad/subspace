package club.laindon.mesh.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * One buzz and pip for a notice, two for mail. A meeting can bring dozens of records at once, so
 * they are gathered into one alert, and mail among them makes it two. Both are played as
 * notifications, so the phone's own silent, vibrate and Do Not Disturb settings apply.
 */
class Alerter(context: Context, scope: CoroutineScope) {

    private val app = context.applicationContext
    private val pending = AtomicInteger(0)
    private val arrived = Channel<Unit>(Channel.CONFLATED)

    // With the screen off the phone may sleep between a record arriving and the alert being played.
    private val awake = app.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subspace:alert")
        ?.apply { setReferenceCounted(false) }

    init {
        scope.launch {
            for (signal in arrived) {
                try {
                    delay(GATHER_MS)
                    val times = pending.getAndSet(0)
                    if (times > 0) play(times)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    MeshLog.w(TAG, "alert failed", e)
                } finally {
                    // Something that came while this one played still has the gap to wait out.
                    if (pending.get() == 0 && awake?.isHeld == true) awake.release()
                }
                delay(GAP_MS)
            }
        }
    }

    /** Called from the exchange, so it only takes a note. */
    fun received(kind: String) {
        val times = if (kind == MeshRecord.KIND_MAIL) 2 else 1
        while (true) {
            val was = pending.get()
            if (was >= times || pending.compareAndSet(was, times)) break
        }
        awake?.acquire(WAKE_MS)
        arrived.trySend(Unit)
    }

    private suspend fun play(times: Int) {
        val mode = app.getSystemService(AudioManager::class.java)?.ringerMode
        if (mode == AudioManager.RINGER_MODE_SILENT) return
        vibrate(times)
        if (mode == AudioManager.RINGER_MODE_NORMAL) pip(times)
    }

    @Suppress("DEPRECATION") // the replacements need API 31 and 33
    private fun vibrate(times: Int) {
        val vibrator = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!vibrator.hasVibrator()) return
        // Marked as a notification: Android 10 and later ignore anything else from the background.
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pattern = if (times > 1) longArrayOf(0, ON_MS, OFF_MS, ON_MS) else longArrayOf(0, ON_MS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1), attributes)
        } else {
            vibrator.vibrate(pattern, -1, attributes)
        }
    }

    private suspend fun pip(times: Int) {
        val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, ToneGenerator.MAX_VOLUME)
        try {
            repeat(times) {
                tone.startTone(ToneGenerator.TONE_DTMF_C, ON_MS.toInt())
                delay(ON_MS + OFF_MS)
            }
        } finally {
            tone.release()
        }
    }

    private companion object {
        const val TAG = "Alerter"
        const val ON_MS = 150L
        const val OFF_MS = 150L
        const val GATHER_MS = 1_500L

        /** The least time between alerts. What arrives in it sounds at the end of it. */
        const val GAP_MS = 10_000L

        /** Longer than a gap, a gathering and an alert together. */
        const val WAKE_MS = 15_000L
    }
}
