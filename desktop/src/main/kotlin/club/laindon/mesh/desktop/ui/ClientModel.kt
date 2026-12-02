package club.laindon.mesh.desktop.ui

import club.laindon.mesh.core.Rooms
import club.laindon.mesh.data.Blocked
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.desktop.DesktopNode
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import javax.swing.SwingUtilities

/**
 * The phone's `MeshViewModel`, for the PC window: the same lists, the same actions and the same
 * words when they succeed or fail.
 *
 * Everything that touches SQLite or a radio runs on [scope]; everything that touches a widget
 * arrives through [watch], [onToast] or a `done` callback, always on the Swing thread.
 */
internal class ClientModel(private val node: DesktopNode) {

    private val mailbox = node.mailbox
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Called on the Swing thread with something to tell the person. */
    var onToast: (String) -> Unit = {}

    val myShortCode: String = mailbox.me.shortCode
    val myMailboxId: String = mailbox.mailboxId

    val inbox: Flow<List<MeshRecord>> = mailbox.inbox()
    val outbox: Flow<List<MeshRecord>> = mailbox.outbox()
    val notices: Flow<List<MeshRecord>> = mailbox.notices()
    val contacts: Flow<List<Contact>> = mailbox.contactList()

    /** Those to offer on the Write screen. [contacts] is everyone, for putting names to mail. */
    val people: Flow<List<Contact>> = mailbox.people()
    val blocked: Flow<List<Blocked>> = mailbox.blocked()
    val held: Flow<Int> = mailbox.heldCount()

    val running get() = node.state.running
    val status get() = node.state.status
    val log get() = node.state.log

    val connectedPeers: Int get() = node.connectedPeers
    val isHub: Boolean get() = node.settings.isHub
    val webPort: Int get() = node.settings.webPort
    val bluetooth get() = node.bluetooth
    val ble get() = node.ble

    val displayName: String get() = node.settings.displayName

    /** A newer build heard from a phone or another node, or zero. See `Mailbox.newerVersion`. */
    val newerVersion: Int get() = mailbox.newerVersion

    fun contactCode(): String = mailbox.me.contactString(displayName.ifBlank { myShortCode })

    fun <T> watch(flow: Flow<T>, show: (T) -> Unit) {
        scope.launch {
            flow.catch { MeshLog.w(TAG, "view stopped updating", it) }
                .collect { value -> SwingUtilities.invokeLater { show(value) } }
        }
    }

    // ---- actions --------------------------------------------------------

    /** [done] is told whether the message really was stored. */
    fun send(to: Contact, text: String, done: (Boolean) -> Unit) = act(done) {
        mailbox.compose(to, text).getOrThrow()
        "Queued for " + to.name + ". It goes at the next meeting."
    }

    fun reply(to: MeshRecord, text: String, done: (Boolean) -> Unit) = act(done) {
        mailbox.reply(to, text).getOrThrow()
        "Reply queued. It goes at the next meeting."
    }

    /** [re] is the notice this answers, if it answers one. */
    fun postNotice(text: String, room: String, re: String?, done: (Boolean) -> Unit) = act(done) {
        mailbox.postNotice(text, room, re = re)
        "Posted in " + Rooms.label(room)
    }

    val addedRooms: List<String> get() = mailbox.addedRooms

    /** [done] is given the room as listed, or null once the person has been told why not. */
    fun addRoom(name: String, done: (String?) -> Unit) {
        scope.launch {
            val made = runCatching { mailbox.addRoom(name).getOrThrow() }
            SwingUtilities.invokeLater {
                made.onFailure { onToast(it.message ?: "Could not add that room") }
                done(made.getOrNull())
            }
        }
    }

    fun removeRoom(name: String) = mailbox.removeRoom(name)

    fun owns(room: String): Boolean = mailbox.owns(room)

    fun bannedFrom(room: String): List<String> = mailbox.bannedFrom(room)

    /** [show] is given why this device may not post in [room], or null if it may. */
    fun whyNotPost(room: String, show: (String?) -> Unit) {
        scope.launch {
            val why = runCatching { mailbox.cannotPost(room) }.getOrNull()
            SwingUtilities.invokeLater { show(why) }
        }
    }

    fun ban(room: String, who: String) = act {
        mailbox.banFromRoom(room, who).getOrThrow()
        "Banned from " + Rooms.label(room)
    }

    fun unban(room: String, who: String) = act {
        mailbox.unbanFromRoom(room, who)
        "Ban lifted"
    }

    fun closeRoom(room: String, done: (Boolean) -> Unit) = act(done) {
        mailbox.closeRoom(room).getOrThrow()
        "Closed " + Rooms.label(room)
    }

    fun addContact(code: String, done: (Boolean) -> Unit) = act(done) {
        "Added " + mailbox.addContactFromString(code, confirmed = true).getOrThrow().name
    }

    fun confirmContact(contact: Contact) = act {
        mailbox.confirmContact(contact.mailboxId)
        "Confirmed " + contact.name
    }

    fun markRead(id: String) = act {
        mailbox.markRead(id)
        null
    }

    fun markAllRead(ids: List<String>) = act {
        mailbox.markAllRead(ids)
        null
    }

    fun delete(id: String) = act {
        mailbox.delete(id)
        "Deleted"
    }

    fun block(mailboxId: String) = act {
        mailbox.block(mailboxId)
        "Blocked"
    }

    fun unblock(person: Blocked) = act {
        mailbox.unblock(person.mailboxId)
        "Unblocked " + person.name
    }

    fun republishKey() = act {
        mailbox.announce()
        "Key announcement is up to date"
    }

    val homeHub: String get() = mailbox.homeHub

    fun chooseHomeHub(hub: String, done: (Boolean) -> Unit) = act(done) {
        mailbox.setHomeHub(hub)
        if (hub.isBlank()) "No home hub" else "Home hub set"
    }

    val copies: Int get() = mailbox.copies

    fun chooseCopies(n: Int, done: (Boolean) -> Unit) = act(done) {
        mailbox.copies = n
        "New messages start with " + mailbox.copies + " copies"
    }

    val courierDays: Int get() = mailbox.courierDays

    fun chooseCourierDays(n: Int, done: (Boolean) -> Unit) = act(done) {
        mailbox.courierDays = n
        if (n <= 0) {
            "Other people's mail is kept until it expires"
        } else {
            "Other people's mail is let go after " + n + " days"
        }
    }

    fun sweep() = act {
        val n = mailbox.sweep()
        if (n == 0) "Nothing to clear" else "Cleared $n records"
    }

    fun start() = act {
        node.start()
        null
    }

    fun stop() = act {
        node.stop()
        null
    }

    /** The name is in what the radios advertise, so they start again to say the new one. */
    fun setName(name: String, done: (Boolean) -> Unit) = act(done) {
        mailbox.setName(name)
        if (node.restart()) "Name saved. Restarting the mesh." else "Name saved. It goes out when the mesh is started."
    }

    fun favourite(contact: Contact, on: Boolean) = act {
        mailbox.setFavourite(contact.mailboxId, on)
        null
    }

    fun forget(contact: Contact) = act {
        mailbox.forgetContact(contact.mailboxId)
        "Forgot " + contact.name + ", " + Identity.shortCodeFor(contact.mailboxId)
    }

    fun forgetMetNearby() = act {
        when (val n = mailbox.forgetMetNearby()) {
            1 -> "Took 1 person off the list."
            else -> "Took $n people off the list."
        }
    }

    /** Takes effect at once: there is no service to restart by hand here as there is on a phone. */
    fun setHub(on: Boolean) = act {
        node.settings.isHub = on
        node.restart()
        null
    }

    /** The button. Writing something does this by itself, through `Mailbox.onQueued`. */
    fun callNow() = node.callNow()

    /** Run [block] off the Swing thread and show what it returns, if anything. */
    private fun act(done: (Boolean) -> Unit = {}, block: suspend () -> String?) {
        scope.launch {
            val result = runCatching { block() }
            result.onFailure { MeshLog.w(TAG, "action failed", it) }
            val message = result.getOrElse { it.message ?: it.toString() }
            SwingUtilities.invokeLater {
                done(result.isSuccess)
                message?.let { onToast(it) }
            }
        }
    }

    private companion object {
        const val TAG = "ClientModel"
    }
}
