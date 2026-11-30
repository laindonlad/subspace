package club.laindon.mesh.desktop.ui

import club.laindon.mesh.art.Art
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.LayoutManager
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.Timer

/* Draws what `Art` in :core describes. The phone's counterpart is `Graphics.kt` in :app. */

/** Absolute M, L, C, Q and Z, which is all `Art` uses. */
internal object SvgPath {
    private val TOKEN = Regex("[MLCQZ]|-?\\d*\\.?\\d+(?:E-?\\d+)?")
    private val cache = HashMap<String, Path2D>()

    fun of(data: String): Path2D = cache.getOrPut(data) { parse(data) }

    private fun parse(data: String): Path2D {
        val path = Path2D.Float()
        val tokens = TOKEN.findAll(data).map { it.value }.toList()
        var at = 0
        fun n() = tokens[at++].toFloat()
        while (at < tokens.size) {
            when (val command = tokens[at++]) {
                "M" -> path.moveTo(n(), n())
                "L" -> path.lineTo(n(), n())
                "Q" -> path.quadTo(n(), n(), n(), n())
                "C" -> path.curveTo(n(), n(), n(), n(), n(), n())
                "Z" -> path.closePath()
                else -> error("Not a path command: $command")
            }
        }
        return path
    }
}

internal fun Color.faded(alpha: Float) = Color(red, green, blue, (alpha * 255).toInt().coerceIn(0, 255))

/** On a copy, so that nothing set here outlives the call. */
internal fun Graphics.art(draw: (Graphics2D) -> Unit) {
    val g = create() as Graphics2D
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    try {
        draw(g)
    } finally {
        g.dispose()
    }
}

internal fun Graphics.icon(icon: Art.Icon, x: Double, y: Double, size: Double, colour: Color) = art { g ->
    g.translate(x, y)
    g.scale(size / Art.GRID, size / Art.GRID)
    g.color = colour
    g.stroke = BasicStroke(Art.STROKE, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    if (icon.line.isNotEmpty()) g.draw(SvgPath.of(icon.line))
    if (icon.solid.isNotEmpty()) g.fill(SvgPath.of(icon.solid))
}

internal fun Graphics.mark(x: Double, y: Double, size: Double) = art { g ->
    g.translate(x, y)
    g.scale(size / Art.GRID, size / Art.GRID)
    g.paint = GradientPaint(2f, 2f, Color(Art.MINT), 22f, 22f, Color(Art.TEAL))
    g.fill(SvgPath.of(Art.MARK_BUBBLE))
    g.color = Color(Art.INK)
    g.stroke = BasicStroke(Art.MARK_LINE_WIDTH, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    g.draw(SvgPath.of(Art.MARK_LINE))
    g.fill(SvgPath.of(Art.MARK_NODES))
}

/** For the title bar and the taskbar, which each want their own size. */
internal fun appIcons(): List<BufferedImage> = listOf(16, 20, 24, 32, 40, 48, 64, 128, 256).map { side ->
    BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB).also { image ->
        val g = image.createGraphics()
        g.mark(0.0, 0.0, side.toDouble())
        g.dispose()
    }
}

internal class SwingIcon(private val icon: Art.Icon, private val side: Int, private val colour: Color) : Icon {
    override fun getIconWidth() = side
    override fun getIconHeight() = side
    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) =
        g.icon(icon, x.toDouble(), y.toDouble(), side.toDouble(), colour)
}

/** Something drawn, square, at a fixed size. */
internal abstract class Drawn(protected val side: Int) : JComponent() {
    init {
        preferredSize = Dimension(side, side)
        maximumSize = preferredSize
        minimumSize = preferredSize
    }

    /** With the origin at the top left of the square, however tall the row is. */
    protected abstract fun draw(g: Graphics2D)

    override fun paintComponent(g: Graphics) = g.art {
        it.translate((width - side) / 2, (height - side) / 2)
        draw(it)
    }
}

/** An icon as a widget. */
internal class Glyph(
    private val icon: Art.Icon, side: Int = 20, private val colour: Color = Palette.PRIMARY,
) : Drawn(side) {
    override fun draw(g: Graphics2D) = g.icon(icon, 0.0, 0.0, side.toDouble(), colour)
}

/** The logo as a widget. */
internal class Logo(side: Int) : Drawn(side) {
    override fun draw(g: Graphics2D) = g.mark(0.0, 0.0, side.toDouble())
}

/** A round badge with an icon in it: what a room has where a person has initials. */
internal class IconDisc(private val icon: Art.Icon, private val colour: Color) : Drawn(40) {
    override fun draw(g: Graphics2D) {
        g.color = colour.faded(.16f)
        g.fillOval(0, 0, side, side)
        g.icon(icon, side * .225, side * .225, side * .55, colour)
    }
}

/**
 * A person's initials, or a mast for a hub. The tick is the only part of it that means anything: see
 * `Art.colourOf`.
 */
internal class Avatar(
    private val mailboxId: String,
    private val name: String,
    private val trusted: Boolean,
    private val hub: Boolean,
) : Drawn(40) {

    override fun draw(g: Graphics2D) {
        g.color = Color(Art.colourOf(mailboxId))
        if (hub) {
            g.fillRoundRect(0, 0, side, side, 16, 16)
            g.icon(Art.HUB, side * .2, side * .2, side * .6, Color(Art.INK))
        } else {
            g.fillOval(0, 0, side, side)
            val text = Art.initials(name)
            g.font = Type.TITLE.deriveFont(Font.BOLD, 15f)
            g.color = Color(Art.INK)
            val m = g.fontMetrics
            g.drawString(text, (side - m.stringWidth(text)) / 2, (side - m.height) / 2 + m.ascent)
        }
        if (trusted) {
            val d = 17.0
            g.color = Palette.PANEL
            g.fill(Ellipse2D.Double(side - d, side - d, d, d))
            g.color = Palette.PRIMARY
            g.fill(Ellipse2D.Double(side - d + 1.5, side - d + 1.5, d - 3, d - 3))
            g.icon(Art.TICK, side - d + 3, side - d + 3, d - 6, Color(Art.INK))
        }
    }
}

/** A small label with an icon, for what has become of a message. */
internal class Chip(icon: Art.Icon, text: String, private val colour: Color) :
    JLabel(text, SwingIcon(icon, 13, colour), LEADING) {

    init {
        putClientProperty("html.disable", true)
        font = Type.LABEL
        foreground = colour
        iconTextGap = 5
        border = pad(4, 8, 4, 10)
    }

    override fun paintComponent(g: Graphics) {
        g.art {
            it.color = colour.faded(.15f)
            it.fillRoundRect(0, 0, width, height, height, height)
        }
        super.paintComponent(g)
    }
}

/** What an empty list shows instead of a blank space. */
private class Emblem(private val icon: Art.Icon) : Drawn(140) {
    override fun draw(g: Graphics2D) {
        val mid = side / 2.0
        fun dot(x: Double, y: Double, r: Double, c: Color) {
            g.color = c
            g.fill(Ellipse2D.Double(mid + x - r, mid + y - r, r * 2, r * 2))
        }
        listOf(64.0, 48.0, 32.0).forEach { dot(0.0, 0.0, it, Palette.PRIMARY.faded(.10f)) }
        dot(-56.0, -24.0, 4.0, Palette.PRIMARY)
        dot(44.0, -42.0, 5.0, Palette.PRIMARY)
        dot(49.0, 33.0, 3.5, Color(Art.TEAL))
        dot(-37.0, 45.0, 3.0, Color(Art.TEAL))
        g.icon(icon, mid - 20, mid - 20, 40.0, Palette.TEXT)
    }
}

internal fun emptyState(icon: Art.Icon, text: String): JComponent =
    column(4, Emblem(icon), CentredText(text))

/**
 * The town and the mesh over it. This device is the ringed node, and one of its links is lit for each
 * peer linked now, so the picture says something true. Nothing moves except one ripple as a peer links.
 */
internal class Scene(layout: LayoutManager) : JPanel(layout) {

    private var running = false
    private var hub = false
    private var peers = 0
    private var ripple = -1f
    private val timer = Timer(33) { step() }

    init {
        isOpaque = false
    }

    fun show(running: Boolean, hub: Boolean, peers: Int) {
        if (running == this.running && hub == this.hub && peers == this.peers) return
        if (running && peers > this.peers) {
            ripple = 0f
            timer.start()
        }
        this.running = running
        this.hub = hub
        this.peers = peers
        repaint()
    }

    private fun step() {
        ripple += .04f
        if (ripple >= 1f) {
            ripple = -1f
            timer.stop()
        }
        repaint()
    }

    override fun paintComponent(g: Graphics) = g.art {
        val w = width.toFloat()
        val h = height.toFloat()
        it.clip(RoundRectangle2D.Float(0f, 0f, w, h, 24f, 24f))
        it.paint = GradientPaint(
            0f, 0f, Color(if (running) Art.SKY_TOP else Art.SKY_TOP_OFF),
            w * .4f, h, Color(if (running) Art.SKY_LOW else Art.SKY_LOW_OFF),
        )
        it.fillRect(0, 0, width, height)

        val lit = if (running) peers.coerceIn(0, Art.OWN_LINKS) else 0
        val span = minOf(w * Art.MESH_SHARE, h * Art.MESH_ASPECT)
        fun px(i: Int) = w - h * Art.MESH_MARGIN - span + Art.NODES[i].x * span
        fun py(i: Int) = Art.NODES[i].y * h
        fun dot(i: Int, r: Float, c: Color) {
            it.color = c
            it.fill(Ellipse2D.Float(px(i) - r, py(i) - r, r * 2, r * 2))
        }
        val snow = Color(Art.SNOW)
        val mint = Color(Art.MINT)
        Art.LINKS.forEachIndexed { at, (a, b) ->
            it.color = if (at < lit) mint else snow.faded(.16f)
            it.stroke = BasicStroke(if (at < lit) 2f else 1f)
            it.draw(Line2D.Float(px(a), py(a), px(b), py(b)))
        }
        for (i in 1 until Art.NODES.size) {
            if (i <= lit) {
                dot(i, 8f, mint.faded(.25f))
                dot(i, 4f, snow)
            } else {
                dot(i, 2.5f, snow.faded(.38f))
            }
        }
        val me = if (!running) snow.faded(.4f) else if (hub) Color(Art.AMBER) else mint
        if (running) {
            dot(0, 18f, me.faded(.12f))
            dot(0, 11f, me.faded(.22f))
        }
        dot(0, 5.5f, me)
        if (ripple >= 0) {
            val r = 10f + ripple * 70f
            it.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (1f - ripple) * .7f)
            it.color = me
            it.stroke = BasicStroke(2f)
            it.draw(Ellipse2D.Float(px(0) - r, py(0) - r, r * 2, r * 2))
            it.composite = AlphaComposite.SrcOver
        }

        it.color = Color(Art.TOWN)
        val tile = Path2D.Float()
        tile.moveTo(0f, h)
        Art.ROOFS.forEach { (x, y) -> tile.lineTo(x * h, h - y * h) }
        // A pixel over, so that no seam shows between one copy and the next.
        tile.lineTo(Art.ROOFS_WIDTH * h + 1, h - Art.ROOFS.last().second * h)
        tile.lineTo(Art.ROOFS_WIDTH * h + 1, h)
        tile.closePath()
        var x = 0f
        while (x < w) {
            it.fill(AffineTransform.getTranslateInstance(x.toDouble(), 0.0).createTransformedShape(tile))
            x += Art.ROOFS_WIDTH * h
        }
    }
}
