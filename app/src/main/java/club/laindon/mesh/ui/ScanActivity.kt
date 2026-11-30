package club.laindon.mesh.ui

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ScanIntentResult
import com.journeyapps.barcodescanner.ScanOptions

/**
 * The camera, looking for somebody's contact code. The decoding is done on the phone: the Google
 * scanner is a download from Play, which is no use with no internet.
 *
 * The library's screen, held the way up it was opened, without its blinking line, and with the
 * prompt big enough to read and clear of the navigation bar.
 */
class ScanActivity : CaptureActivity() {

    override fun initializeContent(): DecoratedBarcodeView = super.initializeContent().also { view ->
        view.viewFinder.setLaserVisibility(false)
        view.statusView.apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        }
        val gap = (24 * resources.displayMetrics.density).toInt()
        fun lift(bottom: Int) {
            val place = view.statusView.layoutParams as ViewGroup.MarginLayoutParams
            place.setMargins(gap, gap, gap, gap + bottom)
            view.statusView.layoutParams = place
        }
        lift(0)
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            lift(insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
            insets
        }
    }

    companion object {
        /** A running camera is expensive, so it gives up rather than sit open in a pocket. */
        private const val TIMEOUT_MS = 60_000L

        fun options(): ScanOptions = ScanOptions()
            .setCaptureActivity(ScanActivity::class.java)
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Point this at the code on their Me screen")
            .setBeepEnabled(false)
            .setOrientationLocked(true)
            .setTimeout(TIMEOUT_MS)
            // A refusal is explained on our own screen, not in the library's dialog.
            .addExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, false)

        /** Why nothing came back, or null if the person just pressed back. */
        fun problem(result: ScanIntentResult): String? {
            val extras = result.originalIntent ?: return null
            return when {
                extras.hasExtra(Intents.Scan.MISSING_CAMERA_PERMISSION) ->
                    "Scanning needs the camera. Allow it in Android settings for Subspace, or type the code."
                extras.hasExtra(Intents.Scan.TIMEOUT) -> "No code seen. Try again, or type it."
                else -> null
            }
        }
    }
}
