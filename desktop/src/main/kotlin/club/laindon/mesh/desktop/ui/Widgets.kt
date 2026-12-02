package club.laindon.mesh.desktop.ui

import club.laindon.mesh.art.Art
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.KeyboardFocusManager
import java.awt.LayoutManager
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextPane
import javax.swing.JToggleButton
import javax.swing.JViewport
import javax.swing.KeyStroke
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.border.Border
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.plaf.basic.BasicScrollBarUI
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.DefaultCaret
import javax.swing.text.DocumentFilter
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import javax.swing.text.StyleContext
import javax.swing.text.View
import kotlin.math.ceil

/*
 * The handful of widgets the phone gets from Material 3 and Swing does not have: cards, pill
 * buttons, a switch, text that wraps to the width it is given. Painted by hand rather than pulled
 * in as a look-and-feel library, because there are only these few.
 */

/** The phone's dark scheme, value for value (`Theme.kt` in `:app`). */
internal object Palette {
    val INK = Color(0x10, 0x17, 0x1C)
    val PANEL = Color(0x18, 0x22, 0x2A)
    val VARIANT = Color(0x22, 0x31, 0x3A)
    val OUTLINE = Color(0x5A, 0x6B, 0x66)
    val TEXT = Color(0xE8, 0xF1, 0xEC)
    val MUTED = Color(0x9F, 0xB3, 0xAA)
    val PRIMARY = Color(0x7F, 0xE0, 0xB0)
    val ON_PRIMARY = Color(0x07, 0x14, 0x0D)
    val AMBER = Color(Art.AMBER)
    val EDGE = Color(0x26, 0x35, 0x3E)
}

internal object Type {
    // Through StyleContext rather than Font(): that is what adds the fallback fonts, and messages
    // typed on a phone have emoji in them.
    private fun font(family: String, style: Int, size: Int): Font =
        StyleContext.getDefaultStyleContext().getFont(family, style, size)

    val BODY = font("Segoe UI", Font.PLAIN, 14)
    val SMALL = font("Segoe UI", Font.PLAIN, 12)
    val LABEL = font("Segoe UI", Font.PLAIN, 11)
    val TITLE = font("Segoe UI", Font.BOLD, 14)
    val HEADING = font("Segoe UI", Font.BOLD, 16)
    val CODE = font(Font.MONOSPACED, Font.PLAIN, 28)
    val MONO = font(Font.MONOSPACED, Font.PLAIN, 12)
    val BRAND = font("Segoe UI Semibold", Font.PLAIN, 20)
}

// ---- layout ---------------------------------------------------------------

/** A layout whose height depends on the width it is given, which is what wrapped text needs. */
internal abstract class WidthAware : LayoutManager {
    abstract fun heightFor(parent: Container, width: Int): Int

    override fun addLayoutComponent(name: String?, comp: Component?) = Unit
    override fun removeLayoutComponent(comp: Component?) = Unit
    override fun minimumLayoutSize(parent: Container) = Dimension(0, 0)

    override fun preferredLayoutSize(parent: Container): Dimension {
        val viewport = parent.parent as? JViewport
        val width = viewport?.width?.takeIf { it > 0 } ?: parent.width.takeIf { it > 0 } ?: 420
        return Dimension(width, heightFor(parent, width))
    }
}

private fun heightOf(c: Component, width: Int): Int {
    if (c is WrapText) return c.heightFor(width)
    if (c is CentredText) return c.heightFor(width)
    val layout = (c as? Container)?.layout
    return if (layout is WidthAware) layout.heightFor(c, width) else c.preferredSize.height
}

/** Compose's `Column`: children full width, one under another. */
internal class VStack(private val gap: Int = 0) : WidthAware() {

    override fun heightFor(parent: Container, width: Int): Int {
        val i = parent.insets
        val shown = parent.components.filter { it.isVisible }
        return i.top + i.bottom + gap * (shown.size - 1).coerceAtLeast(0) +
            shown.sumOf { heightOf(it, width - i.left - i.right) }
    }

    override fun layoutContainer(parent: Container) {
        val i = parent.insets
        val width = parent.width - i.left - i.right
        var y = i.top
        parent.components.filter { it.isVisible }.forEach {
            val h = heightOf(it, width)
            it.setBounds(i.left, y, width, h)
            y += h + gap
        }
    }
}

/** Compose's `Row` with `weight(1f)` on the first child. */
internal class FillRow(private val gap: Int = 12) : WidthAware() {

    private fun rest(parent: Container) = parent.components.drop(1).filter { it.isVisible }

    private fun firstWidth(parent: Container, width: Int): Int =
        (width - rest(parent).sumOf { it.preferredSize.width + gap }).coerceAtLeast(40)

    override fun heightFor(parent: Container, width: Int): Int {
        val i = parent.insets
        val inner = width - i.left - i.right
        val first = parent.components.firstOrNull() ?: return i.top + i.bottom
        val tallest = maxOf(
            heightOf(first, firstWidth(parent, inner)),
            rest(parent).maxOfOrNull { it.preferredSize.height } ?: 0,
        )
        return i.top + i.bottom + tallest
    }

    override fun layoutContainer(parent: Container) {
        val i = parent.insets
        val inner = parent.width - i.left - i.right
        val height = parent.height - i.top - i.bottom
        val first = parent.components.firstOrNull() ?: return
        val w = firstWidth(parent, inner)
        val h = heightOf(first, w)
        first.setBounds(i.left, i.top + (height - h) / 2, w, h)
        var x = i.left + w + gap
        rest(parent).forEach {
            val size = it.preferredSize
            it.setBounds(x, i.top + (height - size.height) / 2, size.width, size.height)
            x += size.width + gap
        }
    }
}

/**
 * Cells of one width, as many to a line as fit at [cell] or wider, so a narrow window gets one under
 * another. Each line is as tall as its tallest cell, so cards side by side line up.
 */
internal class Grid(private val cell: Int, private val gap: Int = 12, private val lineGap: Int = 6) : WidthAware() {

    private fun across(width: Int) = ((width + gap) / (cell + gap)).coerceAtLeast(1)

    private fun lines(parent: Container, width: Int): Pair<Int, List<List<Component>>> {
        val n = across(width)
        return (width - gap * (n - 1)) / n to parent.components.filter { it.isVisible }.chunked(n)
    }

    override fun heightFor(parent: Container, width: Int): Int {
        val i = parent.insets
        val (w, lines) = lines(parent, width - i.left - i.right)
        return i.top + i.bottom + lineGap * (lines.size - 1).coerceAtLeast(0) +
            lines.sumOf { line -> line.maxOf { heightOf(it, w) } }
    }

    override fun layoutContainer(parent: Container) {
        val i = parent.insets
        val (w, lines) = lines(parent, parent.width - i.left - i.right)
        var y = i.top
        lines.forEach { line ->
            val h = line.maxOf { heightOf(it, w) }
            line.forEachIndexed { n, c -> c.setBounds(i.left + n * (w + gap), y, w, h) }
            y += h + lineGap
        }
    }
}

/** The other way round: the first child at its natural size, the second in the rest. */
internal class IconRow(private val gap: Int = 12) : WidthAware() {

    private fun rest(parent: Container, width: Int) =
        (width - parent.getComponent(0).preferredSize.width - gap).coerceAtLeast(40)

    override fun heightFor(parent: Container, width: Int): Int {
        val i = parent.insets
        val inner = width - i.left - i.right
        return i.top + i.bottom + maxOf(
            parent.getComponent(0).preferredSize.height,
            heightOf(parent.getComponent(1), rest(parent, inner)),
        )
    }

    override fun layoutContainer(parent: Container) {
        val i = parent.insets
        val inner = parent.width - i.left - i.right
        val height = parent.height - i.top - i.bottom
        val (icon, other) = parent.components
        val size = icon.preferredSize
        icon.setBounds(i.left, i.top + (height - size.height) / 2, size.width, size.height)
        val w = rest(parent, inner)
        val h = heightOf(other, w)
        other.setBounds(i.left + size.width + gap, i.top + (height - h) / 2, w, h)
    }
}

/** Something small, then [rest] in what is left. */
internal fun iconRow(icon: JComponent, rest: JComponent): JPanel = JPanel(IconRow()).apply {
    isOpaque = false
    add(icon)
    add(rest)
}

internal fun pad(top: Int, left: Int, bottom: Int, right: Int): Border =
    BorderFactory.createEmptyBorder(top, left, bottom, right)

internal fun column(gap: Int, vararg children: JComponent): JPanel =
    JPanel(VStack(gap)).apply {
        isOpaque = false
        children.forEach { add(it) }
    }

internal fun fillRow(vararg children: JComponent): JPanel = JPanel(FillRow()).apply {
    isOpaque = false
    children.forEach { add(it) }
}

/** Things at their natural width, from the left. */
internal fun inline(vararg children: JComponent): JPanel = JPanel().apply {
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.X_AXIS)
    children.forEachIndexed { index, child ->
        if (index > 0) add(Box.createHorizontalStrut(8))
        add(child)
    }
    add(Box.createHorizontalGlue())
}

/** One screen: a vertically scrolling column that is always as wide as the window. */
internal class ScreenBody(vararg children: JComponent) : JPanel(VStack(8)), Scrollable {
    init {
        background = Palette.INK
        border = pad(12, 16, 24, 16)
        children.forEach { add(it) }
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = 24
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = r.height - 40
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() =
        (parent as? JViewport)?.let { it.height > preferredSize.height } ?: false
}

internal fun scrolling(view: JComponent): JScrollPane = JScrollPane(view).apply {
    border = null
    viewport.background = Palette.INK
    horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    verticalScrollBar.setUI(SlimScrollBar())
    verticalScrollBar.preferredSize = Dimension(10, 0)
    verticalScrollBar.unitIncrement = 24
}

private class SlimScrollBar : BasicScrollBarUI() {
    private fun nothing() = JButton().apply { preferredSize = Dimension(0, 0) }
    override fun createDecreaseButton(orientation: Int) = nothing()
    override fun createIncreaseButton(orientation: Int) = nothing()

    override fun paintTrack(g: Graphics, c: JComponent, r: Rectangle) {
        g.color = Palette.INK
        g.fillRect(r.x, r.y, r.width, r.height)
    }

    override fun paintThumb(g: Graphics, c: JComponent, r: Rectangle) {
        smooth(g).apply {
            color = Palette.VARIANT
            fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, 6, 6)
        }
    }
}

private fun smooth(g: Graphics): Graphics2D = (g as Graphics2D).apply {
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB,
    )
}

// ---- text -----------------------------------------------------------------

/** Text that wraps. Selectable, because on a PC people expect to be able to copy a message. */
internal open class WrapText(
    text: String = "",
    font: Font = Type.BODY,
    color: Color = Palette.TEXT,
    private val minRows: Int = 1,
) : JTextArea(text) {

    init {
        isEditable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        border = null
        this.font = font
        foreground = color
        caretColor = Palette.PRIMARY
        selectionColor = Palette.PRIMARY
        selectedTextColor = Palette.ON_PRIMARY
        // Left alone, the caret scrolls the whole screen to itself on every setText.
        (caret as? DefaultCaret)?.updatePolicy = DefaultCaret.NEVER_UPDATE
        // Tab moves to the next field, as it would in any other form.
        setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null)
        setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null)
    }

    /** Asks the text view directly, so measuring never resizes the component mid-layout. */
    fun heightFor(width: Int): Int {
        val i = insets
        val root = getUI().getRootView(this)
        root.setSize((width - i.left - i.right).coerceAtLeast(1).toFloat(), 100_000f)
        val lines = ceil(root.getPreferredSpan(View.Y_AXIS)).toInt()
        return i.top + i.bottom + maxOf(lines, minRows * getFontMetrics(font).height)
    }

    /** Leaves the text, and any selection in it, alone when nothing has changed. */
    fun put(value: String) {
        if (text != value) text = value
    }
}

// Wording rather than content, so not a stop for the keyboard and never showing a caret.
private fun wording(text: String, font: Font, color: Color) =
    WrapText(text, font, color).apply { isFocusable = false }

internal fun heading(text: String) = wording(text, Type.HEADING, Palette.TEXT)
internal fun title(text: String) = wording(text, Type.TITLE, Palette.TEXT)

/** A heading with its picture. */
internal fun section(icon: Art.Icon, text: String): JComponent = iconRow(Glyph(icon), heading(text))

/** A line or two in the middle, which a text area cannot do. */
internal class CentredText(text: String) : JTextPane() {
    init {
        isEditable = false
        isFocusable = false
        isOpaque = false
        border = null
        this.text = text
        // As attributes: a text pane does not take its font and colour from the component.
        val style = SimpleAttributeSet().apply {
            StyleConstants.setAlignment(this, StyleConstants.ALIGN_CENTER)
            StyleConstants.setFontFamily(this, Type.BODY.family)
            StyleConstants.setFontSize(this, Type.BODY.size)
            StyleConstants.setForeground(this, Palette.MUTED)
        }
        styledDocument.setParagraphAttributes(0, styledDocument.length + 1, style, false)
        styledDocument.setCharacterAttributes(0, styledDocument.length, style, false)
    }

    fun heightFor(width: Int): Int {
        val root = getUI().getRootView(this)
        root.setSize(width.coerceAtLeast(1).toFloat(), 100_000f)
        return ceil(root.getPreferredSpan(View.Y_AXIS)).toInt()
    }
}
internal fun note(text: String) = wording(text, Type.SMALL, Palette.MUTED)

internal fun label(text: String, font: Font = Type.LABEL, color: Color = Palette.MUTED): JLabel {
    val made = JLabel()
    // Names come off the air, and a JLabel renders anything starting "<html>" as HTML.
    made.putClientProperty("html.disable", true)
    made.font = font
    made.foreground = color
    made.text = text
    return made
}

/** Compose's `OutlinedTextField`: a label, a box, and a limit on what goes in it. */
internal class Field(
    caption: String,
    limit: Int,
    minRows: Int = 1,
    singleLine: Boolean = false,
) : JPanel(VStack(2)) {

    val area = WrapText(minRows = minRows)

    var value: String
        get() = area.text
        set(v) {
            area.text = v
        }

    init {
        isOpaque = false
        border = pad(8, 12, 10, 12)
        cursor = Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR)
        area.isEditable = true
        (area.caret as? DefaultCaret)?.updatePolicy = DefaultCaret.UPDATE_WHEN_ON_EDT
        area.accessibleContext.accessibleName = caption
        add(label(caption))
        add(area)

        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                area.requestFocusInWindow()
            }
        })
        area.addFocusListener(object : FocusListener {
            override fun focusGained(e: FocusEvent?) = repaint()
            override fun focusLost(e: FocusEvent?) = repaint()
        })
        (area.document as AbstractDocument).documentFilter = object : DocumentFilter() {
            override fun insertString(fb: FilterBypass, at: Int, s: String?, a: AttributeSet?) =
                replace(fb, at, 0, s, a)

            override fun replace(fb: FilterBypass, at: Int, n: Int, s: String?, a: AttributeSet?) {
                val room = (limit - fb.document.length + n).coerceAtLeast(0)
                var text = s.orEmpty()
                if (singleLine) text = text.replace("\r", "").replace("\n", "")
                if (text.length > room) {
                    text = text.take(room)
                    // Never leave half an emoji at the cut: it would not survive being sent.
                    if (text.isNotEmpty() && text.last().isHighSurrogate()) text = text.dropLast(1)
                }
                fb.replace(at, n, text, a)
            }
        }
    }

    fun onChange(action: () -> Unit) {
        area.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = action()
            override fun removeUpdate(e: DocumentEvent?) = action()
            override fun changedUpdate(e: DocumentEvent?) = action()
        })
    }

    fun onKey(stroke: String, action: () -> Unit) {
        area.inputMap.put(KeyStroke.getKeyStroke(stroke), "subspace-$stroke")
        area.actionMap.put("subspace-$stroke", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = action()
        })
    }

    override fun paintComponent(g: Graphics) {
        val focused = area.isFocusOwner
        smooth(g).apply {
            color = if (focused) Palette.PRIMARY else Palette.OUTLINE
            stroke = BasicStroke(if (focused) 2f else 1f)
            drawRoundRect(1, 1, width - 3, height - 3, 10, 10)
        }
    }
}

// ---- things to press ------------------------------------------------------

/** [accent] is a stripe down the edge, for what is new. */
internal class Card(gap: Int = 6, private val accent: Color? = null) : JPanel(VStack(gap)) {
    init {
        isOpaque = false
        border = pad(12, 14, 12, 14)
    }

    override fun paintComponent(g: Graphics) {
        smooth(g).apply {
            color = Palette.PANEL
            fillRoundRect(0, 0, width - 1, height - 1, 20, 20)
            color = Palette.EDGE
            drawRoundRect(0, 0, width - 1, height - 1, 20, 20)
            if (accent != null) {
                color = accent
                fillRoundRect(0, 14, 4, height - 28, 4, 4)
            }
        }
    }
}

/** Clicking anywhere on [target], including on the text inside it. */
internal fun onClick(target: Component, action: () -> Unit) {
    target.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    target.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) = action()
    })
    if (target is Container) target.components.forEach { onClick(it, action) }
}

/** On the second press, not the second click: a click is lost if the mouse moves at all during it. */
internal fun onDoubleClick(target: Component, action: () -> Unit) {
    target.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    target.addMouseListener(object : MouseAdapter() {
        override fun mousePressed(e: MouseEvent) {
            if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) action()
        }
    })
}

/** [quiet] has no outline, for the actions repeated on every card. */
internal class Pill(
    text: String,
    filled: Boolean = false,
    icon: Art.Icon? = null,
    private val quiet: Boolean = false,
    private val tint: Color = Palette.PRIMARY,
    action: () -> Unit,
) : JButton() {

    var art: Art.Icon? = icon
        set(value) {
            field = value
            repaint()
        }

    private val lead get() = if (art != null) 22 else 0

    var filled: Boolean = filled
        set(value) {
            field = value
            repaint()
        }

    init {
        // Before the text: a hub's name is on one of these, and Swing would render it as HTML and
        // fetch whatever it pointed at.
        putClientProperty("html.disable", true)
        this.text = text
        font = Type.TITLE
        isContentAreaFilled = false
        isBorderPainted = false
        isFocusPainted = false
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { action() }
    }

    override fun getPreferredSize(): Dimension {
        val m = getFontMetrics(font)
        return Dimension(
            m.stringWidth(text) + lead + (if (quiet) 20 else 38),
            m.height + (if (quiet) 10 else 16),
        )
    }

    override fun getMaximumSize(): Dimension = preferredSize
    override fun getMinimumSize(): Dimension = preferredSize

    override fun paintComponent(g: Graphics) {
        val g2 = smooth(g)
        val on = isEnabled
        if (filled) {
            g2.paint = if (!on) Palette.VARIANT else GradientPaint(
                0f, 0f, Palette.PRIMARY, width.toFloat(), 0f, Color(Art.TEAL),
            )
            g2.fillRoundRect(0, 0, width - 1, height - 1, height, height)
        } else {
            if (model.isRollover && on) {
                g2.color = Palette.VARIANT
                g2.fillRoundRect(0, 0, width - 1, height - 1, height, height)
            }
            if (!quiet) {
                g2.color = Palette.OUTLINE
                g2.drawRoundRect(0, 0, width - 1, height - 1, height, height)
            }
        }
        if (isFocusOwner) {
            g2.color = if (filled) Palette.ON_PRIMARY else Palette.PRIMARY
            g2.drawRoundRect(3, 3, width - 7, height - 7, height - 6, height - 6)
        }
        g2.font = font
        g2.color = when {
            !on -> Palette.MUTED
            filled -> Palette.ON_PRIMARY
            else -> tint
        }
        val m = g2.fontMetrics
        val x = (width - m.stringWidth(text) - lead) / 2
        art?.let { g2.icon(it, x.toDouble(), (height - 16) / 2.0, 16.0, g2.color) }
        g2.drawString(text, x + lead, (height - m.height) / 2 + m.ascent)
    }
}

internal class Switch(caption: String, initial: Boolean, onChange: (Boolean) -> Unit) :
    JToggleButton() {

    init {
        isSelected = initial
        isContentAreaFilled = false
        isBorderPainted = false
        isOpaque = false
        preferredSize = Dimension(52, 32)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        getAccessibleContext().accessibleName = caption
        addActionListener { onChange(isSelected) }
    }

    override fun paintComponent(g: Graphics) {
        smooth(g).apply {
            color = if (isSelected) Palette.PRIMARY else Palette.VARIANT
            fillRoundRect(2, 2, width - 4, height - 4, height, height)
            if (isFocusOwner) {
                color = Palette.TEXT
                drawRoundRect(1, 1, width - 3, height - 3, height, height)
            }
            color = if (isSelected) Palette.ON_PRIMARY else Palette.MUTED
            val d = height - 14
            fillOval(if (isSelected) width - d - 8 else 8, 7, d, d)
        }
    }
}

/** One entry in the bar along the bottom. */
internal class NavItem(
    private val icon: Art.Icon,
    private val caption: String,
    action: () -> Unit,
) : JButton() {

    var badge: Int = 0
        set(value) {
            field = value
            getAccessibleContext().accessibleName =
                if (value > 0) "$caption, $value unread" else caption
            repaint()
        }

    init {
        isContentAreaFilled = false
        isBorderPainted = false
        isFocusPainted = false
        isOpaque = false
        preferredSize = Dimension(70, 62)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        getAccessibleContext().accessibleName = caption
        addActionListener { action() }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = smooth(g)
        val mid = width / 2
        if (isSelected) {
            g2.color = Palette.VARIANT
            g2.fillRoundRect(mid - 30, 6, 60, 30, 30, 30)
        }
        if (isFocusOwner) {
            g2.color = Palette.PRIMARY
            g2.drawRoundRect(mid - 30, 6, 60, 30, 30, 30)
        }
        g2.color = if (isSelected) Palette.PRIMARY else Palette.MUTED
        g2.icon(icon, mid - 11.0, 10.0, 22.0, g2.color)
        g2.font = Type.LABEL
        g2.drawString(caption, mid - g2.fontMetrics.stringWidth(caption) / 2, 52)
        if (badge > 0) {
            val text = if (badge > 99) "99+" else badge.toString()
            val w = maxOf(16, g2.fontMetrics.stringWidth(text) + 8)
            g2.color = Palette.PRIMARY
            g2.fillRoundRect(mid + 8, 4, w, 16, 16, 16)
            g2.color = Palette.ON_PRIMARY
            g2.drawString(text, mid + 8 + (w - g2.fontMetrics.stringWidth(text)) / 2, 16)
        }
    }
}

/** The QR code, at a fixed size and never smoothed: a blurred module is one a camera misreads. */
internal class Picture(private val side: Int) : JComponent() {

    var image: BufferedImage? = null
        set(value) {
            field = value
            repaint()
        }

    init {
        preferredSize = Dimension(side, side)
        maximumSize = preferredSize
        minimumSize = preferredSize
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D
        g2.setRenderingHint(
            RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR,
        )
        image?.let { g2.drawImage(it, 0, 0, side, side, null) }
    }
}

internal fun divider(): JComponent = object : JComponent() {
    init {
        preferredSize = Dimension(10, 25)
    }

    override fun paintComponent(g: Graphics) {
        g.color = Palette.VARIANT
        g.fillRect(0, height / 2, width, 1)
    }
}
