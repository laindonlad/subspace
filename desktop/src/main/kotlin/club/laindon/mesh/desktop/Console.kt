package club.laindon.mesh.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.SupervisorJob

/**
 * The node over a terminal, for a hub with no screen, an SSH session, or a machine where the
 * window would be one more thing to go wrong.
 *
 * Status lines print as they happen rather than on a timer, because in a terminal there is
 * nowhere to put a dashboard that does not scroll away.
 */
class Console(private val node: DesktopNode, private val commands: Commands) {

    /** A message can hold the codes that move a terminal's cursor, change its title or clear it. */
    private fun plain(text: String): String =
        text.map { if (it.isISOControl() && it != '\n' && it != '\t') ' ' else it }.joinToString("")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun run() {
        println()
        println("Subspace node " + node.mailbox.me.shortCode + "  (" + node.displayName + ")")
        println("Data in " + node.files.directory.absolutePath)
        println("Type help for commands, quit to stop.")
        println()
        println(commands.status())
        println()

        // drop(1) so the line already shown by status() above is not immediately repeated.
        node.state.status
            .drop(1)
            .onEach { println("   * " + plain(it)) }
            .launchIn(scope)

        while (true) {
            print("> ")
            System.out.flush()
            val line = readlnOrNull() ?: break
            val result = commands.run(line) ?: break
            if (result.isNotBlank()) println(plain(result))
        }

        println("Stopping.")
        node.shutdown()
    }
}
