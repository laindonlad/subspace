package club.laindon.mesh.sim

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.UIManager
import kotlin.concurrent.withLock
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private fun theme() {
    UIManager.put("control", Color(0x22, 0x25, 0x29))
    UIManager.put("info", Color(0x2a, 0x2e, 0x33))
    UIManager.put("nimbusBase", Color(0x1d, 0x2b, 0x3c))
    UIManager.put("nimbusBlueGrey", Color(0x3a, 0x42, 0x4c))
    UIManager.put("nimbusLightBackground", Color(0x1c, 0x1f, 0x23))
    UIManager.put("nimbusFocus", Color(0x33, 0x8c, 0xed))
    UIManager.put("text", Look.INK)
    UIManager.put("defaultFont", Look.PLAIN)
    runCatching { UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel") }
}

fun window(args: Array<String>) {
    theme()
    if (args.firstOrNull() == "shot") return shot(args)
    SwingUtilities.invokeLater {
        val run = Runner(Config())
        val ui = Screen(run)
        JFrame("Subspace simulator").apply {
            defaultCloseOperation = JFrame.EXIT_ON_CLOSE
            contentPane = ui
            size = Dimension(1760, 980)
            extendedState = JFrame.MAXIMIZED_BOTH
            setLocationRelativeTo(null)
            isVisible = true
        }
        run.load(run.sim.config)
        run.start()
        Timer(33) { ui.refresh() }.start()
    }
}

/** shot <site> <hours> <file> [show] [scheme]: one picture of the window, for checking it without watching it. */
private fun shot(args: Array<String>) {
    val run = Runner(Config(site = args[1].toInt()))
    run.loading = null
    run.shown(args.getOrNull(5)?.let { Scheme.valueOf(it) } ?: Scheme.NOW)
    while (run.sim.now < Runner.WATCH_FROM) run.sim.step()
    run.sendOne()
    args.getOrNull(4)?.let { run.show = Show.valueOf(it) }
    repeat((args[2].toDouble() * 3600).toInt()) { run.sim.step() }
    SwingUtilities.invokeAndWait {
        val ui = Screen(run)
        val f = JFrame()
        f.contentPane = ui
        f.size = Dimension(1920, 1040)
        f.addNotify()
        f.validate()
        ui.refresh()
        val img = BufferedImage(ui.width, ui.height, BufferedImage.TYPE_INT_RGB)
        ui.printAll(img.createGraphics())
        ImageIO.write(img, "png", File(args[3]))
        f.dispose()
    }
}

private class Screen(private val run: Runner) : JPanel(BorderLayout()) {
    private val map = MapView(run)
    private val play = JButton("Pause")
    private val speedLabel = JLabel()
    private val shows = LinkedHashMap<Show, JToggleButton>()
    private var config = run.sim.config

    init {
        background = Look.BACK
        add(controls(), BorderLayout.WEST)
        add(map, BorderLayout.CENTER)
        val right = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = Look.BACK
            listOf(Scores(run), DeliveredChart(run), SpreadChart(run), HeightBars(run)).forEach { add(it) }
            preferredSize = Dimension(500, 800)
        }
        add(right, BorderLayout.EAST)
    }

    fun refresh() {
        play.text = if (run.playing) "Pause" else "Play"
        shows[run.show]?.let { if (!it.isSelected) it.isSelected = true }
        repaint()
    }

    private fun reload(change: (Config) -> Config) {
        config = change(config)
        run.load(config)
    }

    private fun controls(): JComponent {
        val p = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = Look.PANEL
            border = BorderFactory.createEmptyBorder(14, 14, 14, 14)
        }
        fun add(c: JComponent) {
            c.alignmentX = Component.LEFT_ALIGNMENT
            c.maximumSize = Dimension(232, c.preferredSize.height)
            p.add(c)
            p.add(Box.createVerticalStrut(5))
        }
        fun head(t: String) {
            p.add(Box.createVerticalStrut(8))
            add(JLabel(t).apply { font = Look.BOLD; foreground = Look.INK })
        }
        fun note(t: String) = add(JLabel("<html><div style='width:165px'>$t</div></html>").apply { font = Look.SMALL; foreground = Look.SOFT })
        fun slide(low: Int, high: Int, at: Int, label: JLabel, text: (Int) -> String, done: (Int) -> Unit, live: Boolean) {
            label.text = text(at)
            label.foreground = Look.INK
            add(label)
            add(JSlider(low, high, at).apply {
                isOpaque = false
                addChangeListener {
                    label.text = text(value)
                    if (live || !valueIsAdjusting) done(value)
                }
            })
        }

        head("Site")
        val sites = ButtonGroup()
        WORLDS.forEachIndexed { i, (name, _) ->
            add(JToggleButton("${i + 1}  $name", i == config.site).apply {
                sites.add(this)
                addActionListener {
                    if (config.site != i) {
                        map.fit()
                        reload { it.copy(site = i, people = 0) }
                    }
                }
            })
        }

        head("Time")
        add(play.apply { addActionListener { run.playing = !run.playing } })
        slide(0, 100, (ln(run.speed) / ln(TOP) * 100).roundToInt(), speedLabel, { "Speed ×%.0f".format(TOP.pow(it / 100.0)) }, { run.speed = TOP.pow(it / 100.0) }, true)
        add(JButton("Start the day again").apply { addActionListener { reload { it.copy(seed = it.seed + 1) } } })

        head("Watch")
        val group = ButtonGroup()
        Show.entries.forEach { s ->
            add(JToggleButton(s.label, s == run.show).apply {
                group.add(this)
                shows[s] = this
                addActionListener { run.show = s }
            })
        }
        add(JButton("Send a message").apply { addActionListener { run.sendOne() } })
        add(JButton("Post a hub notice").apply { addActionListener { run.postNotice() } })
        add(JButton("From above").apply { addActionListener { map.fromAbove() } })
        add(JButton("From the side").apply { addActionListener { map.fromTheSide() } })

        head("What if")
        fun check(t: String, on: Boolean, f: (Boolean) -> Unit) =
            add(JCheckBox(t, on).apply { isOpaque = false; foreground = Look.INK; addActionListener { f(isSelected) } })
        check("Some phones reach further", config.longRange) { on -> reload { it.copy(longRange = on) } }
        check("Height changes radio reach", config.heightMatters) { on -> reload { it.copy(heightMatters = on) } }
        check("Relay on the tallest roofs", config.roofRelays) { on -> reload { it.copy(roofRelays = on) } }
        slide(10, 100, (config.adoption * 100).roundToInt(), JLabel(), { "$it% of Android owners install it" }, { v -> if ((config.adoption * 100).roundToInt() != v) reload { it.copy(adoption = v / 100.0) } }, false)
        slide(1, 40, config.perDay.roundToInt(), JLabel(), { "$it messages a person a day" }, { v -> if (config.perDay.roundToInt() != v) reload { it.copy(perDay = v.toDouble()) } }, false)
        slide(2, 40, 10, JLabel(), { "Crowd ×%.1f".format(it / 10.0) }, { v ->
            val n = (run.lock.withLock { WORLDS[config.site].second().defaultPeople } * v / 10)
            if (config.people != n) reload { it.copy(people = n) }
        }, false)
        p.add(Box.createVerticalStrut(6))
        note("Drag to turn, right-drag to slide, wheel to zoom. Click a person, then Send. Click a scheme on the right to see it on the map.")
        return JScrollPane(p).apply {
            border = null
            preferredSize = Dimension(268, 800)
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            verticalScrollBar.unitIncrement = 16
        }
    }

    private companion object {
        const val TOP = 3000.0
    }
}
