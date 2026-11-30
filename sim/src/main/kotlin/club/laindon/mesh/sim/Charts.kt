package club.laindon.mesh.sim

import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import kotlin.concurrent.withLock
import kotlin.math.abs

abstract class Card(private val title: () -> String, height: Int) : JComponent() {
    protected var mx = -1
    protected var my = -1

    init {
        preferredSize = Dimension(440, height)
        minimumSize = Dimension(300, height / 2)
        val m = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) { mx = e.x; my = e.y }
            override fun mouseExited(e: MouseEvent) { mx = -1; my = -1 }
        }
        addMouseListener(m)
        addMouseMotionListener(m)
    }

    override fun paintComponent(g0: Graphics) {
        val g = Look.smooth(g0)
        g.color = Look.PANEL
        g.fillRect(0, 0, width, height)
        g.color = Look.INK
        g.font = Look.BOLD
        g.drawString(title(), 14, 22)
        draw(g)
        g.color = Look.BACK
        g.fillRect(0, height - 4, width, 4)
    }

    abstract fun draw(g: Graphics2D)

    protected fun tip(g: Graphics2D, x: Int, y: Int, lines: List<Pair<Color?, String>>) {
        g.font = Look.SMALL
        val w = lines.maxOf { g.fontMetrics.stringWidth(it.second) } + 34
        val h = lines.size * 16 + 10
        val left = if (x + w + 14 > width) x - w - 12 else x + 12
        val top = y.coerceIn(2, maxOf(2, height - h - 6))
        g.color = Color(0x2a, 0x2e, 0x33, 245)
        g.fill(RoundRectangle2D.Double(left.toDouble(), top.toDouble(), w.toDouble(), h.toDouble(), 8.0, 8.0))
        lines.forEachIndexed { i, (c, s) ->
            c?.let { g.color = it; g.fillRect(left + 9, top + 10 + i * 16, 8, 8) }
            g.color = Look.INK
            g.drawString(s, left + 24, top + 18 + i * 16)
        }
    }
}

/** The schemes side by side. Doubles as the legend, and as the choice of which the map shows. */
class Scores(private val run: Runner) : Card({ "Every scheme, over the same people and the same meetings" }, 222) {
    private val rowTop = 54
    private val rowH = 25

    init {
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                val i = (e.y - rowTop) / rowH
                if (e.y >= rowTop && i in Scheme.entries.indices) run.shown(Scheme.entries[i])
            }
        })
    }

    override fun draw(g: Graphics2D) = run.lock.withLock {
        val sim = run.sim
        g.font = Look.SMALL
        g.color = Look.SOFT
        val heads = listOf("delivered", "typical wait", "hand-overs", "MB each", "radio busy")
        val right = IntArray(5) { 14 + 135 + ((width - 28 - 135) * (it + 1) / 5.0).toInt() }
        heads.forEachIndexed { i, h -> g.drawString(h, right[i] - g.fontMetrics.stringWidth(h), 46) }
        Scheme.entries.forEachIndexed { i, s ->
            val y = rowTop + i * rowH
            if (s == run.shown || (my in y until y + rowH)) {
                g.color = if (s == run.shown) Color(0x2c, 0x33, 0x3b) else Color(0x22, 0x25, 0x29)
                g.fill(RoundRectangle2D.Double(6.0, y.toDouble(), width - 12.0, rowH - 2.0, 6.0, 6.0))
            }
            g.color = Look.of(s)
            g.fill(RoundRectangle2D.Double(14.0, y + 7.0, 10.0, 10.0, 3.0, 3.0))
            g.color = Look.INK
            g.font = Look.PLAIN
            g.drawString(s.label, 30, y + 16)
            val m = sim.meshes[i]
            val cells = listOf(
                if (m.mail == 0) "–" else "%.0f%%".format(100.0 * m.delivered / m.mail),
                Look.span(sim.median(m)),
                if (m.mail == 0) "–" else "%.1f".format(m.passes.toDouble() / m.mail),
                "%.1f".format(m.bytes / 1e6 / sim.members.size),
                "%.0f%%".format(100 * sim.busy(m)),
            )
            cells.forEachIndexed { k, t -> g.drawString(t, right[k] - g.fontMetrics.stringWidth(t), y + 16) }
        }
    }
}

/** Lines, one for each scheme, with the values under the pointer. */
abstract class Lines(private val run: Runner, title: () -> String, height: Int) : Card(title, height) {
    /** For each scheme, its points in order. Null when there is nothing to draw. */
    protected abstract fun data(sim: Sim): List<List<Pair<Double, Double>>>?
    protected abstract fun xLabel(sim: Sim, x: Double): String
    protected abstract fun yLabel(y: Double): String
    protected open val top: Double? = null
    protected open val empty = ""
    protected open val xStart: Double? = null

    override fun draw(g: Graphics2D) = run.lock.withLock {
        val sim = run.sim
        val l = 46.0
        val t = 36.0
        val w = width - l - 18
        val h = height - t - 34
        val d = data(sim)
        g.font = Look.SMALL
        if (d == null || d.all { it.isEmpty() }) {
            g.color = Look.SOFT
            g.drawString(empty, 14, 48)
            return@withLock
        }
        val x0 = d.minOf { s -> s.firstOrNull()?.first ?: 1e12 }
        val x1 = maxOf(x0 + 60, d.maxOf { s -> s.lastOrNull()?.first ?: -1e12 })
        val y1 = top ?: nice(d.maxOf { s -> s.maxOfOrNull { it.second } ?: 0.0 })
        fun px(x: Double) = l + (x - x0) / (x1 - x0) * w
        fun py(y: Double) = t + h - y / y1 * h
        g.stroke = Look.THIN
        for (i in 0..4) {
            val y = y1 * i / 4
            g.color = Look.LINE
            g.draw(Line2D.Double(l, py(y), l + w, py(y)))
            g.color = Look.SOFT
            val s = yLabel(y)
            g.drawString(s, (l - 7 - g.fontMetrics.stringWidth(s)).toFloat(), (py(y) + 4).toFloat())
        }
        for (i in 0..3) {
            val x = x0 + (x1 - x0) * i / 3
            val s = xLabel(sim, x)
            val sw = g.fontMetrics.stringWidth(s)
            g.drawString(s, (px(x) - sw * i / 3.0).toFloat(), (t + h + 17).toFloat())
        }
        g.stroke = Look.TWO
        for (s in Scheme.entries.sortedBy { it == run.shown }) {
            val pts = d[s.ordinal]
            if (pts.isEmpty()) continue
            val p = Path2D.Double()
            val every = maxOf(1, pts.size / 400)
            pts.forEachIndexed { i, (x, y) ->
                if (i == 0) p.moveTo(px(x), py(y)) else if (i % every == 0 || i == pts.size - 1) p.lineTo(px(x), py(y))
            }
            g.color = Look.of(s)
            g.draw(p)
        }
        if (mx > l && mx < l + w && my > t && my < t + h) {
            val x = x0 + (mx - l) / w * (x1 - x0)
            g.stroke = Look.THIN
            g.color = Look.SOFT
            g.draw(Line2D.Double(mx.toDouble(), t, mx.toDouble(), t + h))
            val lines = ArrayList<Pair<Color?, String>>()
            lines += null to xLabel(sim, x)
            Scheme.entries.map { s -> s to (d[s.ordinal].lastOrNull { it.first <= x }?.second ?: 0.0) }
                .sortedByDescending { it.second }
                .forEach { (s, y) ->
                    lines += Look.of(s) to s.label + "  " + yLabel(y)
                    g.color = Look.PANEL
                    g.fill(Ellipse2D.Double(mx - 5.0, py(y) - 5, 10.0, 10.0))
                    g.color = Look.of(s)
                    g.fill(Ellipse2D.Double(mx - 4.0, py(y) - 4, 8.0, 8.0))
                }
            tip(g, mx, 30, lines)
        }
    }

    private fun nice(v: Double): Double {
        var step = 1.0
        while (true) {
            for (m in listOf(4.0, 8.0, 12.0, 20.0)) if (v <= m * step) return m * step
            step *= 10
        }
    }
}

class DeliveredChart(run: Runner) : Lines(run, { "Delivered so far, of everything written" }, 200) {
    override val top = 100.0
    override val empty = "Nothing has been written yet."
    override fun data(sim: Sim) = List(Scheme.entries.size) { i -> sim.samples.map { it.at to it.delivered[i] } }
    override fun xLabel(sim: Sim, x: Double) = Look.clock(x)
    override fun yLabel(y: Double) = "%.0f%%".format(y)
}

class SpreadChart(private val run: Runner) : Lines(run, { "Devices the followed message has reached" }, 200) {
    override val empty = "Press Send to follow a message."
    override fun data(sim: Sim): List<List<Pair<Double, Double>>>? {
        val l = sim.letters.getOrNull(run.followed) ?: return null
        return sim.meshes.map { m ->
            val pts = ArrayList<Pair<Double, Double>>()
            pts += l.at to 1.0
            m.hops[l.index].forEachIndexed { i, h ->
                pts += h.at to i + 1.0
                pts += h.at to i + 2.0
            }
            pts += sim.now to pts.last().second
            pts
        }
    }
    override fun xLabel(sim: Sim, x: Double): String {
        val l = sim.letters.getOrNull(run.followed) ?: return ""
        return if (x - l.at < 1) "sent" else Look.span(x - l.at)
    }
    override fun yLabel(y: Double) = if (abs(y - Math.rint(y)) < 0.01) "%.0f".format(y) else "%.1f".format(y)
}

/** Does being higher up help? Measured, not assumed. */
class HeightBars(private val run: Runner) : Card({ "By height above the ground (phones only, so far)" }, 190) {
    override fun draw(g: Graphics2D) = run.lock.withLock {
        val sim = run.sim
        val sets = listOf(
            "in range" to DoubleArray(BANDS.size) { if (sim.bandTime[it] < 1800) Double.NaN else sim.bandRange[it] / sim.bandTime[it] },
            "past a wall" to DoubleArray(BANDS.size) { if (sim.bandTime[it] < 1800) Double.NaN else sim.bandAcross[it] / sim.bandTime[it] },
            "met an hour" to DoubleArray(BANDS.size) { if (sim.bandTime[it] < 1800) Double.NaN else sim.bandMeet[it] / sim.bandTime[it] * 3600 },
            "passed on/hour" to DoubleArray(BANDS.size) { if (sim.bandTime[it] < 1800) Double.NaN else sim.bandPassed[run.shown.ordinal][it] / sim.bandTime[it] * 3600 },
        )
        val left = 72
        val each = (width - left - 14) / sets.size
        g.font = Look.SMALL
        BAND_LABELS.forEachIndexed { i, s ->
            g.color = Look.SOFT
            g.drawString(s, left - 8 - g.fontMetrics.stringWidth(s), 64 + (BANDS.size - 1 - i) * 24 + 4)
        }
        sets.forEachIndexed { k, (name, v) ->
            val x = left + k * each
            g.color = Look.SOFT
            g.drawString(name, x, 44)
            val most = v.filter { !it.isNaN() }.maxOrNull()?.coerceAtLeast(0.01) ?: 1.0
            v.forEachIndexed { i, value ->
                val y = 64 + (BANDS.size - 1 - i) * 24 // highest at the top, as in the building
                if (value.isNaN()) {
                    g.color = Look.SOFT
                    g.drawString("nobody", x, y + 4)
                } else {
                    val w = (each - 48) * value / most
                    g.color = Look.SERIES[0]
                    g.fill(RoundRectangle2D.Double(x - 4.0, y - 7.0, w + 4, 14.0, 8.0, 8.0))
                    g.color = Look.PANEL
                    g.fillRect(x - 5, y - 8, 5, 16)
                    g.color = Look.INK
                    g.drawString(if (value < 10) "%.1f".format(value) else "%.0f".format(value), (x + w + 5).toFloat(), y + 4f)
                }
            }
        }
    }
}
