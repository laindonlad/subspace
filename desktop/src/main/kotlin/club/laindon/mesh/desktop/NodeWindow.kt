package club.laindon.mesh.desktop

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.system.exitProcess

/**
 * A window onto a node that would otherwise be invisible.
 *
 * A hub lives in a cupboard and does nothing most of the time, which makes "is it working?" a
 * genuinely hard question to answer — and the honest answer during a field test is usually
 * "nearly, but one phone is not being called". So the window shows the things that tell you
 * which: what the radios are doing, which paired devices were reached and what happened when
 * they were not, and a live log.
 *
 * ### Why Swing
 *
 * It is in the JDK. Compose Desktop would read more like the Android UI, but it brings about
 * 80 MB of Skia native libraries per platform, and a club hub on an N100 should not need a
 * graphics toolkit download to tell someone whether Bluetooth is up. Nothing here is shared with
 * the phone's Compose code in any case — the two have no widget in common.
 *
 * Everything the window can do, [Commands] does, driven from the same typed words as the console.
 * The window adds no behaviour of its own; it only shows and asks.
 */
class NodeWindow(private val node: DesktopNode, private val commands: Commands) {

    private val frame = JFrame("Subspace — " + node.mailbox.me.shortCode)

    private val statusLine = JLabel(" ")
    private val peerLabel = JLabel("0 peers")
    private val runButton = JButton("Stop")

    private val details = monospace()
    private val tabs = JTabbedPane()
    private val views = LinkedHashMap<String, () -> String>()
    private val panes = LinkedHashMap<String, JTextArea>()

    private val commandBox = JTextField()
    private val output = monospace()

    fun show() {
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                node.shutdown()
                frame.dispose()
                exitProcess(0)
            }
        })

        frame.contentPane.background = BACKGROUND
        frame.layout = BorderLayout(0, 0)
        frame.add(header(), BorderLayout.NORTH)
        frame.add(sidebar(), BorderLayout.WEST)
        frame.add(centre(), BorderLayout.CENTER)
        frame.add(commandBar(), BorderLayout.SOUTH)

        frame.minimumSize = Dimension(900, 560)
        frame.size = Dimension(1060, 700)
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        commandBox.requestFocusInWindow()

        // One timer, one repaint. A node changes a few times a minute; a second is plenty, and it
        // keeps every query on the one thread so nothing has to be thread-safe for the UI's sake.
        Timer(REFRESH_MS) { refresh() }.apply { isRepeats = true }.start()
        refresh()
    }

    // ---- layout ---------------------------------------------------------

    private fun header(): JComponent {
        val panel = JPanel(BorderLayout(12, 0))
        panel.background = PANEL
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER),
            BorderFactory.createEmptyBorder(10, 14, 10, 14),
        )

        val title = JLabel("Subspace  " + node.mailbox.me.shortCode)
        title.foreground = ACCENT
        title.font = title.font.deriveFont(Font.BOLD, 15f)

        statusLine.foreground = MUTED
        statusLine.font = statusLine.font.deriveFont(12f)

        val left = JPanel(BorderLayout())
        left.isOpaque = false
        left.add(title, BorderLayout.NORTH)
        left.add(statusLine, BorderLayout.SOUTH)

        peerLabel.foreground = TEXT
        runButton.addActionListener {
            if (node.state.running.value) node.stop() else node.start()
            refresh()
        }

        val right = JPanel()
        right.isOpaque = false
        right.add(peerLabel)
        right.add(runButton)

        panel.add(left, BorderLayout.WEST)
        panel.add(right, BorderLayout.EAST)
        return panel
    }

    private fun sidebar(): JComponent {
        val panel = JPanel(BorderLayout(0, 10))
        panel.background = BACKGROUND
        panel.border = BorderFactory.createEmptyBorder(12, 14, 12, 8)
        panel.preferredSize = Dimension(330, 0)

        details.rows = 10
        panel.add(scroll(details), BorderLayout.NORTH)

        // The contact code, for someone standing at the machine with a phone. This is how a key
        // gets registered in person, which the design requires and which no amount of radio work
        // replaces.
        val code = node.mailbox.me.contactString(node.displayName)
        val qr = AsciiQr.image(code, 260)
        if (qr != null) {
            val holder = JPanel(GridBagLayout())
            holder.background = BACKGROUND
            val caption = JLabel("Scan to add this mailbox")
            caption.foreground = MUTED
            caption.font = caption.font.deriveFont(11f)

            val constraints = GridBagConstraints()
            constraints.gridx = 0
            constraints.insets = Insets(0, 0, 6, 0)
            holder.add(ImagePanel(qr), constraints)
            constraints.gridy = 1
            holder.add(caption, constraints)
            panel.add(holder, BorderLayout.CENTER)
        }
        return panel
    }

    private fun centre(): JComponent {
        tabs.background = BACKGROUND
        tabs.foreground = TEXT
        tabs.border = BorderFactory.createEmptyBorder(8, 0, 0, 12)

        // Each tab is a command, so what the window shows and what the console prints can never
        // drift apart.
        tab("Log") { node.state.log.value.joinToString("\n").ifBlank { "Nothing logged yet." } }
        tab("Inbox") { commands.run("inbox").orEmpty() }
        tab("Outbox") { commands.run("outbox").orEmpty() }
        tab("Noticeboard") { commands.run("notices").orEmpty() }
        tab("Contacts") { commands.run("contacts").orEmpty() }
        tab("Bluetooth") { commands.bluetooth() }
        return tabs
    }

    private fun tab(name: String, source: () -> String) {
        val area = monospace()
        views[name] = source
        panes[name] = area
        tabs.addTab(name, scroll(area))
    }

    private fun commandBar(): JComponent {
        val panel = JPanel(BorderLayout(8, 6))
        panel.background = PANEL
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER),
            BorderFactory.createEmptyBorder(8, 14, 10, 14),
        )

        output.rows = 7
        output.text = "Type a command, or help. " +
            "Everything the console can do, this box can do.\n"

        commandBox.background = BACKGROUND
        commandBox.foreground = TEXT
        commandBox.caretColor = ACCENT
        commandBox.font = Font(Font.MONOSPACED, Font.PLAIN, 13)
        commandBox.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(BORDER),
            BorderFactory.createEmptyBorder(6, 8, 6, 8),
        )
        commandBox.addActionListener { submit() }
        // Up-arrow recalls the last command, because during a field test you type the same three
        // over and over.
        commandBox.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "subspace-history")
        commandBox.actionMap.put("subspace-history", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) = history()
        })

        val prompt = JLabel(">")
        prompt.foreground = ACCENT
        prompt.font = Font(Font.MONOSPACED, Font.BOLD, 14)

        val entry = JPanel(BorderLayout(6, 0))
        entry.isOpaque = false
        entry.add(prompt, BorderLayout.WEST)
        entry.add(commandBox, BorderLayout.CENTER)

        panel.add(entry, BorderLayout.NORTH)
        panel.add(scroll(output), BorderLayout.CENTER)
        return panel
    }

    // ---- behaviour ------------------------------------------------------

    private val history = ArrayList<String>()
    private var historyAt = 0

    private fun history() {
        if (history.isEmpty()) return
        historyAt = (historyAt - 1).coerceAtLeast(0)
        commandBox.text = history[historyAt]
    }

    private fun submit() {
        val line = commandBox.text.trim()
        if (line.isEmpty()) return
        commandBox.text = ""
        history += line
        historyAt = history.size
        append("> " + line)

        if (line.lowercase() in setOf("quit", "exit")) {
            node.shutdown()
            frame.dispose()
            exitProcess(0)
        }

        // Commands touch SQLite and sometimes a radio, so never on the event thread: a blocked
        // EDT is a window that stops repainting, which looks exactly like a crashed node.
        Thread({
            val result = runCatching { commands.run(line) }
                .getOrElse { "Failed: " + (it.message ?: it.toString()) }
            SwingUtilities.invokeLater {
                append(result.orEmpty())
                refresh()
            }
        }, "subspace-command").start()
    }

    private fun append(text: String) {
        output.append(text.trimEnd() + "\n")
        output.caretPosition = output.document.length
    }

    private fun refresh() {
        val running = node.state.running.value
        runButton.text = if (running) "Stop" else "Start"
        peerLabel.text = node.connectedPeers.toString() +
            (if (node.connectedPeers == 1) " peer" else " peers")
        peerLabel.foreground = if (node.connectedPeers > 0) ACCENT else MUTED
        statusLine.text = node.state.status.value

        details.text = runCatching { commands.status() }
            .getOrElse { "Status unavailable: " + it.message }
        details.caretPosition = 0

        // Only the visible tab, so a hub with ten thousand records is not re-querying six views
        // every second for nobody's benefit.
        val name = tabs.getTitleAt(tabs.selectedIndex.coerceAtLeast(0))
        val pane = panes[name] ?: return
        val text = runCatching { views[name]?.invoke().orEmpty() }
            .getOrElse { "Unavailable: " + it.message }
        if (pane.text != text) {
            val caret = pane.caretPosition
            pane.text = text
            pane.caretPosition = caret.coerceAtMost(pane.document.length)
        }
    }

    // ---- small widgets --------------------------------------------------

    private fun monospace(): JTextArea = JTextArea().apply {
        isEditable = false
        lineWrap = false
        background = BACKGROUND
        foreground = TEXT
        caretColor = ACCENT
        font = Font(Font.MONOSPACED, Font.PLAIN, 13)
        border = BorderFactory.createEmptyBorder(6, 8, 6, 8)
    }

    private fun scroll(view: JComponent): JScrollPane = JScrollPane(view).apply {
        border = BorderFactory.createLineBorder(BORDER)
        background = BACKGROUND
        viewport.background = BACKGROUND
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
    }

    private class ImagePanel(private val image: BufferedImage) : JPanel() {
        init {
            preferredSize = Dimension(image.width, image.height)
            background = BACKGROUND
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            g.drawImage(image, 0, 0, width, height, null)
        }
    }

    private companion object {
        const val REFRESH_MS = 1_000

        // The same palette as the hub's noticeboard page, so the two look like one system.
        val BACKGROUND = Color(0x10, 0x17, 0x1C)
        val PANEL = Color(0x0B, 0x11, 0x15)
        val BORDER = Color(0x22, 0x31, 0x3A)
        val TEXT = Color(0xE8, 0xF1, 0xEC)
        val MUTED = Color(0x9F, 0xB3, 0xAA)
        val ACCENT = Color(0x7F, 0xE0, 0xB0)
    }
}
