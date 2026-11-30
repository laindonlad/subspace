package club.laindon.mesh.desktop

import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.MeshRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything a person can ask the node to do, in one place.
 *
 * Both front ends drive this: the window's command box and the console REPL are two ways of
 * typing the same words, so there is one implementation of "send" and one place a bug in it can
 * be. It returns plain text, which both a terminal and a Swing text pane can show.
 *
 * Everything blocks. A node does a handful of these a minute and a person is waiting for the
 * answer, so there is nothing to gain from making the caller deal with coroutines.
 */
class Commands(private val node: DesktopNode) {

    private val mailbox get() = node.mailbox
    private val stamp = SimpleDateFormat("d MMM HH:mm", Locale.UK)

    /** Short lines of help, also used as the window's placeholder text. */
    val help: String = """
        status                  what this node is and what it can see
        me                      this mailbox's contact code, as text and as a QR block
        name <text>             set the name peers see
        hub on | off            hub mode: take everything, serve the noticeboard
        contacts                everyone we can write to
        add <contact code>      add a contact from a pasted subspace:1:... code
        send <n|LDN-XXXX> <msg> seal a message to a contact and put it in the outbox
        inbox                   mail addressed to this node
        read <n>                show one message in full and mark it read
        outbox                  mail we have sent, and whether it has been acknowledged
        notices                 the noticeboard
        post <text>             put something on the noticeboard
        bluetooth               paired devices and what happened when we last called them
        call                    call every paired phone now, ignoring the cooldown
        sweep                   expire old records and shed courier mail over the cap
        start | stop            the radios
        log [n]                 the last n events (default 20)
        quit                    stop the node and exit
    """.trimIndent()

    /** @return text to show, or null for "quit". */
    fun run(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return ""
        val verb = trimmed.substringBefore(' ').lowercase()
        val rest = trimmed.substringAfter(' ', "").trim()

        return try {
            when (verb) {
                "help", "?" -> help
                "status" -> status()
                "me" -> me()
                "name" -> setName(rest)
                "hub" -> setHub(rest)
                "contacts" -> contacts()
                "add" -> addContact(rest)
                "send" -> send(rest)
                "inbox" -> inbox()
                "read" -> read(rest)
                "outbox" -> outbox()
                "notices" -> notices()
                "post" -> post(rest)
                "bluetooth", "bt" -> bluetooth()
                "call" -> call()
                "sweep" -> sweep()
                "start" -> { node.start(); "Started." }
                "stop" -> { node.stop(); "Stopped." }
                "log" -> log(rest.toIntOrNull() ?: 20)
                "quit", "exit" -> null
                else -> "I do not know \"" + verb + "\". Type help."
            }
        } catch (e: Exception) {
            "Failed: " + (e.message ?: e.toString())
        }
    }

    // ---- this node ------------------------------------------------------

    fun status(): String = runBlocking {
        val held = mailbox.heldCount().first()
        val used = mailbox.storedBytes()
        buildString {
            line("Mailbox", mailbox.me.shortCode + "   " + mailbox.mailboxId)
            line("Name", node.displayName)
            line("Mode", if (node.settings.isHub) "hub" else "personal")
            line("Radios", node.transportName)
            line("Running", if (node.state.running.value) "yes" else "no")
            line("Peers now", node.connectedPeers.toString())
            line("Records held", held.toString())
            line("Store", megabytes(used) + " of " + megabytes(mailbox.courierCapBytes) + " cap")
            line("Data", node.files.directory.absolutePath)
            if (node.settings.isHub && node.settings.webPort > 0) {
                line("Noticeboard", "http://localhost:" + node.settings.webPort)
            }
            append('\n').append(node.state.status.value)
        }
    }

    fun me(): String {
        val code = mailbox.me.contactString(node.displayName)
        return buildString {
            appendLine("Mailbox " + mailbox.me.shortCode)
            appendLine()
            appendLine(code)
            appendLine()
            appendLine("Read out the short code; scan or paste the long one. The address is the")
            appendLine("hash of both keys, so it proves itself — no directory needed.")
            appendLine()
            append(AsciiQr.render(code))
        }
    }

    private fun setName(name: String): String {
        if (name.isBlank()) return "Current name: " + node.displayName
        node.settings.displayName = name.take(24)
        return "Name set to " + node.settings.displayName + " (restart the radios to re-advertise)."
    }

    private fun setHub(value: String): String = when (value.lowercase()) {
        "on", "true", "yes" -> {
            node.settings.isHub = true
            "Hub mode on. Restart the radios for it to take effect."
        }
        "off", "false", "no" -> {
            node.settings.isHub = false
            "Hub mode off. Restart the radios for it to take effect."
        }
        else -> "Hub mode is " + (if (node.settings.isHub) "on" else "off") + ". Say: hub on | hub off"
    }

    // ---- contacts -------------------------------------------------------

    fun contactList(): List<Contact> = runBlocking { mailbox.contactList().first() }

    private fun contacts(): String {
        val all = contactList()
        if (all.isEmpty()) {
            return "No contacts yet. Nodes exchange keys when they meet, or paste a code with: add <code>"
        }
        return all.mapIndexed { i, c ->
            pad((i + 1).toString() + ".", 4) + pad(Identity.shortCodeFor(c.mailboxId), 10) +
                pad(c.name, 24) + (if (c.clubSigned) "club-signed" else "")
        }.joinToString("\n")
    }

    private fun addContact(code: String): String {
        if (code.isBlank()) return "Paste the whole code: add subspace:1:..."
        val result = runBlocking { mailbox.addContactFromString(code) }
        return result.fold(
            onSuccess = { "Added " + it.name + " (" + Identity.shortCodeFor(it.mailboxId) + ")" },
            onFailure = { "Not added: " + it.message },
        )
    }

    // ---- mail -----------------------------------------------------------

    private fun send(rest: String): String {
        val who = rest.substringBefore(' ')
        val text = rest.substringAfter(' ', "").trim()
        if (who.isBlank() || text.isBlank()) return "send <number from contacts, or LDN-XXXX> <message>"

        val contact = resolve(who) ?: return "No contact matches \"" + who + "\". Try: contacts"
        val result = runBlocking { mailbox.compose(contact, text) }
        return result.fold(
            onSuccess = {
                "Sealed to " + contact.name + ". It leaves when a peer turns up — nothing is sent now."
            },
            onFailure = { "Not sent: " + it.message },
        )
    }

    private fun resolve(who: String): Contact? {
        who.toIntOrNull()?.let { index -> return contactList().getOrNull(index - 1) }
        return runBlocking { mailbox.findByShortCode(who) }
    }

    fun inboxList(): List<MeshRecord> = runBlocking { mailbox.inbox().first() }

    private fun inbox(): String {
        val mail = inboxList()
        if (mail.isEmpty()) return "Nothing in the inbox."
        return mail.mapIndexed { i, r -> summary(i + 1, r, unreadMarker = r.readAt == null) }
            .joinToString("\n")
    }

    private fun read(which: String): String {
        val index = which.toIntOrNull() ?: return "read <number from inbox>"
        val record = inboxList().getOrNull(index - 1) ?: return "No message " + index
        runBlocking { mailbox.markRead(record.id) }
        return buildString {
            line("From", nameOf(record.from) + "  (" + Identity.shortCodeFor(record.from) + ")")
            line("Sent", stamp.format(Date(record.created)))
            line("Expires", stamp.format(Date(record.expires)))
            line("Signature", if (record.verified) "verified" else "UNVERIFIED — we hold no key for this sender")
            appendLine()
            append(record.text ?: "(still sealed: this one is not addressed to us)")
        }
    }

    private fun outbox(): String {
        val mail = runBlocking { mailbox.outbox().first() }
        if (mail.isEmpty()) return "Nothing sent yet."
        return mail.mapIndexed { i, r ->
            pad((i + 1).toString() + ".", 4) +
                pad(stamp.format(Date(r.created)), 14) +
                pad("to " + nameOf(r.to), 22) +
                (if (r.deliveredAt != null) "delivered " + stamp.format(Date(r.deliveredAt)) else "waiting")
        }.joinToString("\n")
    }

    fun noticeList(): List<MeshRecord> = runBlocking { mailbox.noticesNow() }

    private fun notices(): String {
        val board = noticeList()
        if (board.isEmpty()) return "Nothing on the noticeboard."
        return board.joinToString("\n") { r ->
            pad(stamp.format(Date(r.created)), 14) + (r.text ?: String(r.body, Charsets.UTF_8))
        }
    }

    private fun post(text: String): String {
        if (text.isBlank()) return "post <what to put on the board>"
        runBlocking { mailbox.postNotice(text, 7) }
        return "Posted. It is public, signed by this node, and spreads to every peer we meet."
    }

    // ---- radios ---------------------------------------------------------

    fun bluetooth(): String {
        val bt = node.bluetooth
            ?: return "Bluetooth is not running. Set bluetooth=true in settings and restart."
        val devices = bt.lastSeen
        if (devices.isEmpty()) {
            return "Nothing paired yet.\n\n" +
                "Pair each phone once in Windows Settings > Bluetooth & devices. The phone needs\n" +
                "the app's Bluetooth link switch on; this node does the calling."
        }
        val outcomes = bt.lastOutcomes
        return devices.joinToString("\n") { d ->
            pad(d.mac, 20) + pad(d.name.ifBlank { "(unnamed)" }, 26) +
                pad(if (d.isPhoneOrComputer) "phone/pc" else "other", 10) +
                (outcomes[d.mac] ?: "not called yet")
        }
    }

    private fun call(): String {
        val bt = node.bluetooth ?: return "Bluetooth is not running."
        bt.dialNow()
        return "Cooldowns cleared — every paired device will be called on the next pass."
    }

    private fun sweep(): String {
        val n = runBlocking { mailbox.sweep() }
        return if (n == 0) "Nothing to clear." else "Cleared " + n + " records."
    }

    private fun log(count: Int): String {
        val lines = node.state.log.value.take(count.coerceIn(1, 400))
        return if (lines.isEmpty()) "Nothing logged yet." else lines.joinToString("\n")
    }

    // ---- formatting -----------------------------------------------------

    private fun summary(index: Int, r: MeshRecord, unreadMarker: Boolean): String =
        pad(index.toString() + ".", 4) +
            (if (unreadMarker) "* " else "  ") +
            pad(stamp.format(Date(r.created)), 14) +
            pad(nameOf(r.from), 20) +
            (r.text ?: "(sealed)").replace('\n', ' ').take(44) +
            (if (!r.verified) "   [unverified sender]" else "")

    fun nameOf(mailboxId: String): String {
        if (mailboxId == MeshRecord.BROADCAST) return "everyone"
        if (mailboxId == mailbox.mailboxId) return "me"
        return runBlocking { mailbox.contact(mailboxId) }?.name
            ?: Identity.shortCodeFor(mailboxId)
    }

    private fun StringBuilder.line(label: String, value: String) {
        append(pad(label, 14)).append(value).append('\n')
    }

    private fun pad(s: String, width: Int): String =
        if (s.length >= width) s.take(width - 1) + " " else s.padEnd(width)

    private fun megabytes(bytes: Long): String =
        String.format(Locale.UK, "%.1f MB", bytes / (1024.0 * 1024.0))
}
