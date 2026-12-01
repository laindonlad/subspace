package club.laindon.mesh.desktop

import club.laindon.mesh.desktop.bt.WinBluetooth
import club.laindon.mesh.desktop.store.NodeFiles
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.system.exitProcess

/**
 * Starting a PC node.
 *
 *     subspace                      a window if there is a display, the console if not
 *     subspace --console            the console regardless
 *     subspace --window             insist on the window; fails loudly if there is no display
 *     subspace --data <dir>         keep settings, keys and records somewhere else
 *     subspace --no-start           open the UI but leave the radios off
 *     subspace --paired             list the paired Bluetooth devices and exit
 */
fun main(rawArguments: Array<String>) {
    val arguments = Arguments(rawArguments)

    if (arguments.has("--help", "-h")) {
        println(USAGE)
        return
    }

    // Worth having before anything else starts: if this says no, nothing else explains why no
    // phone is ever called.
    if (arguments.has("--paired")) {
        listPairedDevices()
        return
    }

    val dataDirectory = arguments.value("--data")?.let { File(it) } ?: NodeFiles.default()
    val node = DesktopNode(dataDirectory)
    val commands = Commands(node)

    // A hub is going to be shut down by its power going off as often as by anyone asking, but
    // when someone does ask, close the database cleanly.
    Runtime.getRuntime().addShutdownHook(Thread({ node.shutdown() }, "subspace-shutdown"))

    if (!arguments.has("--no-start")) node.start()

    val wantsWindow = when {
        arguments.has("--console") -> false
        arguments.has("--window") -> true
        else -> !GraphicsEnvironment.isHeadless()
    }

    if (wantsWindow) {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("No display available, so there is no window to show. Use --console.")
            exitProcess(2)
        }
        SwingUtilities.invokeLater {
            // Windows' own look and feel: a volunteer should not have to wonder whether this
            // is a real application.
            runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            NodeWindow(node, commands, rawArguments.toList()).show()
        }
    } else {
        Console(node, commands).run()
    }
}

private fun listPairedDevices() {
    val problem = WinBluetooth.available()
    if (problem != null) {
        println("Bluetooth is not usable: " + problem)
        return
    }
    val devices = WinBluetooth.pairedDevices()
    if (devices.isEmpty()) {
        println("Nothing is paired with this PC.")
        println()
        println("That is fine: phones in range are found over Bluetooth Low Energy without pairing.")
        println("The phone needs the mesh started and the app's \"Answer a PC hub\" switch on.")
        return
    }
    println("Paired devices:")
    devices.forEach { println("  " + it) }
    println()
    println("Only devices marked phone/pc are called, unless bluetooth.phones.only = false.")
}

/** Flags and `--name value` pairs, without pulling in an argument-parsing library for six of them. */
private class Arguments(private val raw: Array<String>) {

    fun has(vararg names: String): Boolean = raw.any { it in names }

    fun value(name: String): String? {
        val at = raw.indexOf(name)
        return if (at >= 0 && at + 1 < raw.size) raw[at + 1] else null
    }
}

private val USAGE = """
    Subspace — the mesh, on a PC.

      subspace                 open a window, or the console if there is no display
      subspace --console       console only
      subspace --window        window only
      subspace --data <dir>    settings, keys and records directory
      subspace --no-start      open the UI with the radios off
      subspace --paired        list paired Bluetooth devices and exit
      subspace --help          this

    Settings live in settings.properties in the data directory and are plain text; edit them
    with the node stopped. The ones that matter:

      bluetooth.le = true      find and call phones in range, no pairing needed
      bluetooth = true         also call paired phones over Bluetooth RFCOMM
      bluetooth.phones.only    skip paired devices that are not a phone or a computer
      hub = true               take everything from every peer; serve the noticeboard
      web.port = 8080          the noticeboard page, 0 to switch it off
      tcp.port = 8081          also accept mesh links over the local network
      tcp.dial = host:8081     also call another node over the local network
""".trimIndent()
