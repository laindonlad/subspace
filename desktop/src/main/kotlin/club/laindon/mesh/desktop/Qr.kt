package club.laindon.mesh.desktop

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.awt.image.BufferedImage

/**
 * The mailbox contact code as something a phone camera can read off this screen.
 *
 * Key registration happens in person at the club, which means someone standing in front of the
 * hub machine with a phone. A QR code on the screen is the whole of that exchange, so it is worth
 * having in both front ends: a real image in the window, and a block of characters in the console
 * for when the node is being driven over SSH or from a terminal on a headless box.
 */
object AsciiQr {

    /**
     * Render as terminal characters, two columns per module so the result is square rather than
     * stretched.
     *
     * Polarity is the thing that catches people out: a scanner needs dark modules dark, and a
     * terminal is usually light text on a dark background, so the **light** modules are the ones
     * drawn with a block character. On a light-background terminal pass `invert = true` or the
     * code will not scan.
     */
    fun render(content: String, invert: Boolean = false): String {
        val matrix = try {
            QRCodeWriter().encode(
                content, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                    EncodeHintType.MARGIN to 2,
                ),
            )
        } catch (e: Exception) {
            return "(could not render a QR code: " + e.message + ")"
        }

        val light = if (invert) "  " else "██"
        val dark = if (invert) "██" else "  "

        return buildString {
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    append(if (matrix.get(x, y)) dark else light)
                }
                append('\n')
            }
        }
    }

    /** The same code as an image, for the window. */
    fun image(content: String, pixels: Int): BufferedImage? = try {
        val matrix = QRCodeWriter().encode(
            content, BarcodeFormat.QR_CODE, pixels, pixels,
            mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                EncodeHintType.MARGIN to 2,
            ),
        )
        BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB).also { image ->
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    // Dark on white regardless of the window theme: a scanner is not themed.
                    image.setRGB(x, y, if (matrix.get(x, y)) 0x000000 else 0xFFFFFF)
                }
            }
        }
    } catch (e: Exception) {
        null
    }
}
