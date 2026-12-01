package club.laindon.mesh.desktop

import club.laindon.mesh.art.About
import club.laindon.mesh.art.Art
import club.laindon.mesh.desktop.ui.AboutScreen
import club.laindon.mesh.desktop.ui.BoardScreen
import club.laindon.mesh.desktop.ui.ClientModel
import club.laindon.mesh.desktop.ui.InboxScreen
import club.laindon.mesh.desktop.ui.Logo
import club.laindon.mesh.desktop.ui.MeScreen
import club.laindon.mesh.desktop.ui.NavItem
import club.laindon.mesh.desktop.ui.NodeScreen
import club.laindon.mesh.desktop.ui.Palette
import club.laindon.mesh.desktop.ui.Pill
import club.laindon.mesh.desktop.ui.Scene
import club.laindon.mesh.desktop.ui.Screen
import club.laindon.mesh.desktop.ui.Type
import club.laindon.mesh.desktop.ui.VStack
import club.laindon.mesh.desktop.ui.WrapText
import club.laindon.mesh.desktop.ui.WriteScreen
import club.laindon.mesh.desktop.ui.appIcons
import club.laindon.mesh.desktop.ui.column
import club.laindon.mesh.desktop.ui.faded
import club.laindon.mesh.desktop.ui.iconRow
import club.laindon.mesh.desktop.ui.label
import club.laindon.mesh.desktop.ui.note
import club.laindon.mesh.desktop.ui.onDoubleClick
import club.laindon.mesh.desktop.ui.pad
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.GridLayout
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.Timer
import kotlin.system.exitProcess

/**
 * The PC as a client: the phone's four screens, so somebody at the hub can read and write
 * messages like anyone else on the mesh, plus a Node screen for looking after the hub itself.
 *
 * The same shape as the phone on purpose — status at the top, tabs along the bottom, the same
 * words on the buttons — because the people using this will have learnt it on their phone.
 *
 * ### Why Swing
 *
 * It is in the JDK. Compose Desktop would read more like the Android UI, but it brings about
 * 80 MB of Skia native libraries per platform, and a hub on an N100 should not need a
 * graphics toolkit download. The few Material-looking widgets are in `ui/Widgets.kt`.
 */
class NodeWindow(
    private val node: DesktopNode,
    private val commands: Commands,
    /** What this was started with, so that an update can start the new version the same way. */
    private val arguments: List<String>,
) {

    private val model = ClientModel(node)
    private val frame = JFrame("Subspace — " + node.mailbox.me.shortCode)

    private val mode = label("", Type.TITLE, Palette.PRIMARY)
    private val linked = label(" ", Type.SMALL, Palette.TEXT)
    private val scene = Scene(VStack())
    private val status = note(" ")

    /** A newer build heard over the mesh. Nothing here asks the internet; a peer's hello said so. */
    private val newer = note(" ").apply { foreground = Palette.PRIMARY; isVisible = false }
    private val toast = WrapText("", Type.SMALL)
    private val toastBar = JPanel(VStack())
    private val toastTimer = Timer(TOAST_MS) { toastBar.isVisible = false }.apply { isRepeats = false }

    private val nav = JPanel(GridLayout(1, 0))
    private val deck = JPanel(CardLayout())
    private val screens = LinkedHashMap<String, Screen>()
    private val navItems = LinkedHashMap<String, NavItem>()
    private var current = ""
    private var before = ""

    fun show() {
        frame.iconImages = appIcons()
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = quit()
        })
        model.onToast = { text ->
            toast.put(text)
            toastBar.isVisible = true
            toastTimer.restart()
        }

        nav.background = Palette.PANEL
        nav.border = pad(2, 8, 4, 8)
        deck.background = Palette.INK
        screen("Inbox", Art.MAIL, InboxScreen(model) { navItems["Inbox"]?.badge = it })
        screen("Write", Art.PEN, WriteScreen(model))
        screen("Board", Art.BOARD, BoardScreen(model) { navItems["Board"]?.badge = it })
        screen("Me", Art.PERSON, MeScreen(model))
        screen("Node", Art.HUB, NodeScreen(model, commands) { quit() })
        // Not in the bar along the bottom: reached from the button on the header.
        val about = AboutScreen(Updater(arguments), { model.newerVersion }, { open(before) }, { quit() })
        screens[ABOUT] = about
        deck.add(about.view, ABOUT)

        toastBar.background = Palette.VARIANT
        toastBar.border = pad(10, 16, 10, 16)
        toastBar.add(toast)
        toastBar.isVisible = false

        val south = JPanel(BorderLayout())
        south.background = Palette.PANEL
        south.add(toastBar, BorderLayout.NORTH)
        south.add(nav, BorderLayout.CENTER)

        frame.contentPane.background = Palette.INK
        frame.layout = BorderLayout()
        frame.add(statusStrip(), BorderLayout.NORTH)
        frame.add(deck, BorderLayout.CENTER)
        frame.add(south, BorderLayout.SOUTH)

        val room = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        frame.minimumSize = Dimension(400, 480)
        frame.size = Dimension(500, minOf(860, room.height))
        frame.setLocationRelativeTo(null)

        model.watch(model.status) { status.put(it.ifBlank { " " }) }
        Timer(REFRESH_MS) { refresh() }.start()
        open("Inbox")
        frame.isVisible = true
        navItems["Inbox"]?.requestFocusInWindow() // or it starts on About, the first button there is
    }

    private fun statusStrip(): JComponent {
        scene.border = pad(14, 18, 2, 6)
        val logo = Logo(44).apply { toolTipText = "Double-click: " + About.TITLE }
        onDoubleClick(logo) { openAbout() }
        scene.add(iconRow(logo, column(0, label("Subspace", Type.BRAND, Palette.TEXT), mode, linked)))
        // Small and plain, down on the rooftops.
        scene.add(JPanel(BorderLayout()).apply {
            isOpaque = false
            border = pad(14, 0, 0, 0)
            val about = Pill(About.BUTTON, quiet = true, tint = Color(Art.SNOW).faded(.7f)) { openAbout() }
            about.font = Type.LABEL
            add(about, BorderLayout.EAST)
        })
        status.border = pad(6, 4, 0, 4)
        return JPanel(VStack()).apply {
            background = Palette.INK
            border = pad(12, 16, 0, 16)
            add(scene)
            add(status)
            add(newer)
        }
    }

    private fun screen(name: String, icon: Art.Icon, screen: Screen) {
        val item = NavItem(icon, name) { open(name) }
        screens[name] = screen
        navItems[name] = item
        deck.add(screen.view, name)
        nav.add(item)
    }

    private fun open(name: String) {
        if (name == ABOUT && current != ABOUT) before = current
        current = name
        (deck.layout as CardLayout).show(deck, name)
        navItems.forEach { (key, item) ->
            item.isSelected = key == name
            item.repaint()
        }
        refresh()
    }

    private fun openAbout() {
        open(ABOUT)
        (screens[ABOUT] as AboutScreen).top()
    }

    /** The peer count has no flow behind it, and the dial outcomes are a plain map: so, a timer. */
    private fun refresh() {
        val running = model.running.value
        mode.text = (if (running) "●  " else "○  ") +
            (if (model.isHub) "Hub " else "Personal ") + model.myShortCode
        mode.foreground = if (running) Palette.PRIMARY else Palette.MUTED
        val peers = model.connectedPeers
        linked.text = if (peers > 0) "$peers linked" else " "
        scene.show(running, model.isHub, peers)
        val build = model.newerVersion
        if ((build > 0) != newer.isVisible) newer.isVisible = build > 0
        if (build > 0) newer.put(About.newerSeen(build) + " Press About for how to update.")
        screens[current]?.tick()
    }

    private fun quit() {
        node.shutdown()
        frame.dispose()
        exitProcess(0)
    }

    private companion object {
        const val ABOUT = "About"
        const val REFRESH_MS = 1_000
        const val TOAST_MS = 4_000
    }
}
