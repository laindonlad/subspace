package club.laindon.mesh.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Turns a string into a QR bitmap. Used for the mailbox contact code, and for the hub's Wi-Fi
 * details — a randomly generated hotspot password is not something anyone should have to type.
 */
object Qr {

    fun bitmap(content: String, sizePx: Int = 640): Bitmap? = try {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(matrix.width * matrix.height)
        for (y in 0 until matrix.height) {
            val row = y * matrix.width
            for (x in 0 until matrix.width) {
                pixels[row + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    } catch (e: Exception) {
        null
    }

    /**
     * The standard Wi-Fi join format that Android and iOS cameras both understand, so a visitor
     * points their camera at the hub screen and is on the network.
     */
    fun wifiPayload(ssid: String, password: String): String {
        fun escape(s: String) = s.replace("\\", "\\\\")
            .replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
        val cleanSsid = ssid.trim().removeSurrounding("\"")
        return "WIFI:T:WPA;S:" + escape(cleanSsid) + ";P:" + escape(password) + ";;"
    }
}
