package club.laindon.mesh.sim

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints

/** Colours and type. The scheme colours are in a fixed order, checked for colour blindness. */
object Look {
    val BACK = Color(0x11, 0x13, 0x16)
    val PANEL = Color(0x19, 0x19, 0x19)
    val LINE = Color(0x33, 0x36, 0x3a)
    val INK = Color(0xef, 0xef, 0xef)
    val SOFT = Color(0x9c, 0x9c, 0x9c)
    val GOOD = Color(0x0a, 0xac, 0x23)
    val HOT = Color(0xff, 0x8a, 0x3d)
    /** Carrying it, but not allowed to give it to just anyone. */
    val HELD = Color(0xc7, 0x7d, 0xff)

    val SERIES = listOf(0x338ced, 0xe76624, 0x00a888, 0xd28e05, 0xe24d8b, 0x0aac23).map { Color(it) }
    fun of(s: Scheme) = SERIES[s.ordinal]

    private val RAMP = listOf(0x1757ac, 0x2370cd, 0x338ced, 0x6aabf1, 0x9dc8f7, 0xcce3fd).map { Color(it) }
    fun ramp(f: Double) = RAMP[(f.coerceIn(0.0, 0.999) * RAMP.size).toInt()]

    val PLAIN = Font("Segoe UI", Font.PLAIN, 12)
    val SMALL = Font("Segoe UI", Font.PLAIN, 11)
    val BOLD = Font("Segoe UI", Font.BOLD, 13)
    val BIG = Font("Segoe UI", Font.BOLD, 20)

    val THIN = BasicStroke(1f)
    val TWO = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)

    fun smooth(g: Graphics): Graphics2D = (g as Graphics2D).apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB)
        setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    }

    fun faint(c: Color, alpha: Int) = Color(c.red, c.green, c.blue, alpha.coerceIn(0, 255))

    fun clock(t: Double): String {
        val m = (t / 60).toInt()
        return "Day %d  %02d:%02d".format(m / 1440 + 1, m / 60 % 24, m % 60)
    }

    fun span(secs: Double): String = when {
        secs.isNaN() -> "–"
        secs < 90 -> "%.0f s".format(secs)
        secs < 5400 -> "%.0f min".format(secs / 60)
        else -> "%.1f h".format(secs / 3600)
    }
}
