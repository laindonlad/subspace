package club.laindon.mesh.desktop.ui

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

/** Run by the build: the logo as a Windows .ico for the exe, drawn from `Art` so there is no copy to keep in step. */
internal object IconFile {

    @JvmStatic
    fun main(args: Array<String>) = File(args[0]).run { parentFile.mkdirs(); writeBytes(ico(appIcons())) }

    fun ico(images: List<BufferedImage>): ByteArray {
        // Windows expects a PNG at 256 and a plain bitmap below that.
        val bodies = images.map { if (it.width >= 256) png(it) else bitmap(it) }
        val header = little(6 + 16 * images.size)
        header.putShort(0).putShort(1).putShort(images.size.toShort())
        var at = header.capacity()
        images.zip(bodies).forEach { (image, body) ->
            val side = if (image.width >= 256) 0 else image.width
            header.put(side.toByte()).put(side.toByte()).put(0).put(0)
            header.putShort(1).putShort(32).putInt(body.size).putInt(at)
            at += body.size
        }
        return bodies.fold(header.array()) { all, body -> all + body }
    }

    private fun png(image: BufferedImage) =
        ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()

    private fun bitmap(image: BufferedImage): ByteArray {
        val w = image.width
        val h = image.height
        // The mask after the pixels is left at zero: the alpha channel says what is see-through.
        val mask = (w + 31) / 32 * 4 * h
        val out = little(40 + w * h * 4 + mask)
        out.putInt(40).putInt(w).putInt(h * 2).putShort(1).putShort(32).putInt(0).putInt(w * h * 4 + mask)
        out.position(40)
        for (y in h - 1 downTo 0) for (x in 0 until w) out.putInt(image.getRGB(x, y))
        return out.array()
    }

    private fun little(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
