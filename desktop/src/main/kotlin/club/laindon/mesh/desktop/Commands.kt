package club.laindon.mesh.desktop

import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.Version
import club.laindon.mesh.core.People
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.data.MeshRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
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
        home <n>|none           the hub you collect from (number from contacts)
        copies 16|24|32         copies each message you write starts with
        carry <days>|forever    how long to hold mail carried for other people
        contacts [name]         everyone we can write to, or those whose name matches
        star <n>                make a contact a favourite, or stop
        add <contact code>      add a contact from a pasted subspace:1:... code
        confirm <n> [yes]       check a contact met nearby really is who they say
        block <n> [yes]         stop hearing from a contact (number from contacts)
        unblock <n>             number from blocked
        blocked                 everyone you have blocked
        send <n|LDN-XXXX> <msg> seal a message to a contact and put it in the outbox
        inbox                   mail addressed to this node
        read <n>                show one message in full and mark it read
        reply <n> <msg>         answer it (number from inbox)
        outbox                  mail we have sent, and whether it has been acknowledged
        rooms                   the noticeboard's rooms
        notices [room]          the noticeboard, or one room of it
        post <text>             put something in the General room
        post-to <room> | <text> put something in another room, new or not
        bluetooth               phones heard nearby, and what happened when we last called them
        call                    call every phone in range now, ignoring the cooldown
        sweep                   expire old records and shed courier mail over the cap
        start | stop            the radios
        log [n]                 the last n events (default 20)
        keys <file>             write a copy of this mailbox's secret keys, to keep safe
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
                "home" -> home(rest)
                "copies" -> copies(rest)
                "carry" -> carry(rest)
                "contacts" -> contacts(rest)
                "star" -> star(rest)
                "add" -> addContact(rest)
                "confirm" -> confirm(rest)
                "block" -> block(rest)
                "unblock" -> unblock(rest)
                "blocked" -> blocked()
                "send" -> send(rest)
                "inbox" -> inbox()
                "read" -> read(rest)
                "reply" -> reply(rest)
                "outbox" -> outbox()
                "rooms" -> rooms()
                "notices" -> notices(rest)
                "post" -> post(Rooms.GENERAL, rest)
                "post-to" -> postTo(rest)
                "bluetooth", "bt" -> bluetooth()
                "call" -> call()
                "sweep" -> sweep()
                "start" -> { node.start(); "Started." }
                "stop" -> { node.stop(); "Stopped." }
                "keys" -> keys(rest)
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
            if (!node.settings.isHub) {
                val days = mailbox.courierDays
                line("Carrying", if (days <= 0) "until it expires" else days.toString() + " days")
            }
            // Heard from a peer's hello, so this works with no internet at all.
            mailbox.newerVersion.takeIf { it > 0 }?.let {
                line("Newer version", "build " + it + " seen on the mesh, this is build " + Version.CODE)
            }
            line("Data", node.files.directory.absolutePath)
            if (node.settings.isHub && node.settings.webPort > 0) {
                line("Noticeboard", "http://localhost:" + node.settings.webPort)
                line(
                    "App download",
                    if (BundledApp.download != null) "http://localhost:" + node.settings.webPort + "/app"
                    else "none in this build",
                )
            }
            append('\n').append(node.state.status.value)
        }
    }

    fun me(): String {
        val code = mailbox.me.contactString(node.displayName)
        return buildString {
            appendLine("Mailbox " + mailbox.me.shortCode)
            appendLine("Address " + Identity.groupedAddress(mailbox.mailboxId))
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
        val kept = runBlocking { mailbox.setName(name) }
        return "Name set to " + kept + (if (node.restart()) ". The mesh has been restarted." else ".")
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

    private fun copies(rest: String): String {
        if (rest.isNotBlank()) {
            val n = rest.trim().toIntOrNull()?.takeIf { it in Mailbox.COPY_CHOICES }
                ?: return "copies " + Mailbox.COPY_CHOICES.joinToString("|")
            mailbox.copies = n
        }
        return "New messages start with " + mailbox.copies + " copies."
    }

    /** A hub ignores this, so say so rather than letting someone set it and wonder. */
    private fun carry(rest: String): String {
        if (rest.isNotBlank()) {
            val word = rest.trim().lowercase()
            val n = if (word == "forever") 0 else word.toIntOrNull()?.takeIf { it in Mailbox.CARRY_CHOICES }
                ?: return "carry " + Mailbox.CARRY_CHOICES.filter { it > 0 }.joinToString("|") + "|forever"
            mailbox.courierDays = n
        }
        val days = mailbox.courierDays
        val said = if (days <= 0) {
            "Other people's mail is held until it expires."
        } else {
            "Other people's mail is let go after " + days + " days."
        }
        return if (node.settings.isHub) said + " A hub ignores this: it holds everything." else said
    }

    private fun home(rest: String): String {
        if (rest.isBlank()) {
            return "Home hub: " + (if (mailbox.homeHub.isBlank()) "none" else nameOf(mailbox.homeHub))
        }
        if (rest.lowercase() == "none") {
            runBlocking { mailbox.setHomeHub("") }
            return "No home hub."
        }
        val contact = resolve(rest) ?: return "home <number from contacts, or none>"
        if (!contact.isHub) return contact.name + " is not a hub."
        if (!contact.trusted) return "Confirm " + contact.name + " first: confirm " + rest
        runBlocking { mailbox.setHomeHub(contact.mailboxId) }
        return "Home hub: " + contact.name + ". Everyone you have confirmed is told, and phones carrying\n" +
            "your mail can see which hub it is going to."
    }

    // ---- contacts -------------------------------------------------------

    fun contactList(): List<Contact> = runBlocking {
        val hidden = mailbox.blockedNow().map { it.mailboxId }.toSet()
        mailbox.people().first().filter { it.mailboxId !in hidden }.sortedByDescending { it.favourite }
    }

    private fun star(rest: String): String {
        val contact = resolve(rest) ?: return "star <number from contacts, or LDN-XXXX>"
        runBlocking { mailbox.setFavourite(contact.mailboxId, !contact.favourite) }
        return contact.name + (if (contact.favourite) " is no longer a favourite." else " is now a favourite.")
    }

    private fun block(rest: String): String {
        val which = rest.substringBefore(' ')
        val contact = resolve(which) ?: return "block <number from contacts, or LDN-XXXX>"
        if (rest.substringAfter(' ', "").trim().lowercase() != "yes") {
            return "You will not see messages or notices from " + contact.name + ". Anything they send you\n" +
                "while blocked is thrown away and never answered. They are not told. Hubs you have\n" +
                "confirmed are, so that they can drop it sooner.\n\n" +
                "To go ahead: block " + which + " yes"
        }
        runBlocking { mailbox.block(contact.mailboxId) }
        return "Blocked " + contact.name + "."
    }

    private fun unblock(rest: String): String {
        val person = rest.toIntOrNull()?.let { n -> runBlocking { mailbox.blockedNow() }.getOrNull(n - 1) }
            ?: return "unblock <number from blocked>"
        runBlocking { mailbox.unblock(person.mailboxId) }
        return "Unblocked " + person.name + "."
    }

    private fun blocked(): String {
        val all = runBlocking { mailbox.blockedNow() }
        if (all.isEmpty()) return "Nobody is blocked."
        return all.mapIndexed { i, b ->
            pad((i + 1).toString() + ".", 4) + pad(Identity.shortCodeFor(b.mailboxId), 10) + b.name
        }.joinToString("\n")
    }

    private fun contacts(search: String): String {
        val all = contactList()
        if (all.isEmpty()) {
            return "No contacts yet. Nodes exchange keys when they meet, or paste a code with: add <code>"
        }
        // Numbered as in the whole list, which is what the other commands count along.
        val found = if (search.isBlank()) all else People.search(all, search)
        if (found.isEmpty()) return "Nobody by that name."
        return found.map { c ->
            pad((all.indexOf(c) + 1).toString() + ".", 4) + pad(Identity.shortCodeFor(c.mailboxId), 10) +
                pad((if (c.favourite) "* " else "") + c.name, 26) + (if (c.isHub) "hub  " else "") + when {
                    c.clubSigned -> "registered in person"
                    c.confirmed -> ""
                    else -> "met nearby, not confirmed"
                }
        }.joinToString("\n")
    }

    private fun addContact(code: String): String {
        if (code.isBlank()) return "Paste the whole code: add subspace:1:..."
        val result = runBlocking { mailbox.addContactFromString(code, confirmed = true) }
        return result.fold(
            onSuccess = { "Added " + it.name + " (" + Identity.shortCodeFor(it.mailboxId) + ")" },
            onFailure = { "Not added: " + it.message },
        )
    }

    private fun confirm(rest: String): String {
        val contact = resolve(rest.substringBefore(' '))
            ?: return "confirm <number from contacts, or LDN-XXXX>"
        if (rest.substringAfter(' ', "").trim().lowercase() != "yes") {
            return "Anyone nearby can use any name. Ask " + contact.name + " to read out the full\n" +
                "address on their Me screen, and check it against this one:\n\n  " +
                Identity.groupedAddress(contact.mailboxId) + "\n\n" +
                "Confirming also tells them your home hub, if you have chosen one. A hub is also told\n" +
                "who you have blocked, so that it can drop their messages to you.\n" +
                "If it matches: confirm " + rest.substringBefore(' ') + " yes"
        }
        runBlocking { mailbox.confirmContact(contact.mailboxId) }
        return "Confirmed " + contact.name + "."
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

    private fun reply(rest: String): String {
        val text = rest.substringAfter(' ', "").trim()
        val index = rest.substringBefore(' ').toIntOrNull()
        if (index == null || text.isEmpty()) return "reply <number from inbox> <message>"
        val record = inboxList().getOrNull(index - 1) ?: return "No message " + index
        return runBlocking { mailbox.reply(record, text) }.fold(
            onSuccess = { "Sealed to " + nameOf(record.from) + ". It leaves when a peer turns up." },
            onFailure = { "Not sent: " + it.message },
        )
    }

    private fun outbox(): String {
        val mail = runBlocking { mailbox.outbox().first() }
        if (mail.isEmpty()) return "Nothing sent yet."
        return mail.mapIndexed { i, r ->
            pad((i + 1).toString() + ".", 4) +
                pad(stamp.format(Date(r.created)), 14) +
                pad("to " + nameOf(r.to), 22) +
                (r.deliveredAt?.let { "delivered " + stamp.format(Date(it)) } ?: "waiting")
        }.joinToString("\n")
    }

    fun noticeList(): List<MeshRecord> = runBlocking { mailbox.notices().first() }

    private fun rooms(): String = Rooms.list(noticeList(), mailbox.addedRooms).joinToString("\n") { room ->
        pad(room.label, Rooms.MAX_NAME + 2) + pad(room.count.toString(), 6) +
            (room.latest?.let { "latest " + stamp.format(Date(it)) } ?: "") +
            (room.owner?.let { "  kept by " + Identity.shortCodeFor(it) } ?: "")
    }

    private fun notices(room: String): String {
        val all = noticeList()
        val board = if (room.isBlank()) all else Rooms.contents(all, room)
        if (board.isEmpty()) return if (room.isBlank()) "Nothing on the noticeboard." else "Nothing in that room."
        return board.joinToString("\n") { r ->
            val post = Rooms.read(r)
            pad(stamp.format(Date(r.created)), 14) +
                (if (room.isBlank()) "[" + Rooms.label(post.room) + "] " else "") + post.text +
                (if (r.verified) "" else "   [" + Rooms.NOT_VERIFIED + "]")
        }
    }

    private fun postTo(rest: String): String {
        val room = Rooms.clean(rest.substringBefore('|'))
        val text = rest.substringAfter('|', "").trim()
        if (room.isEmpty() || text.isEmpty()) return "post-to <room> | <what to put in it>"
        // By the name people see: an owned room is spelt with its owner's address, which nobody types.
        val known = Rooms.list(noticeList(), mailbox.addedRooms).firstOrNull { Rooms.same(it.label, room) }
        return post(known?.name ?: room, text)
    }

    private fun post(room: String, text: String): String {
        if (text.isBlank()) return "post <what to put on the board>"
        runCatching { runBlocking { mailbox.postNotice(text, room) } }.onFailure { return "Not posted. " + it.message }
        return "Posted in " + Rooms.label(room) + ". It is public, signed by this node, and spreads to every peer we meet."
    }

    // ---- radios ---------------------------------------------------------

    fun bluetooth(): String {
        val ble = node.ble
        val bt = node.bluetooth
        if (ble == null && bt == null) {
            return "Bluetooth is not running. Set bluetooth.le=true in settings and restart."
        }
        return buildString {
            if (ble != null) {
                appendLine("Phones nearby: " + ble.state)
                val nearby = ble.nearby
                if (nearby.isEmpty()) {
                    appendLine("  None heard yet. No pairing is needed; the phone needs its mesh started")
                    appendLine("  with \"Answer a PC hub\" on.")
                }
                nearby.forEach { appendLine("  " + pad(it.title, 28) + pad(it.signal, 10) + it.outcome) }
            }
            val devices = bt?.lastSeen.orEmpty()
            if (devices.isNotEmpty()) {
                val outcomes = bt?.lastOutcomes.orEmpty()
                appendLine("Paired in Windows:")
                devices.forEach { d ->
                    appendLine(
                        "  " + pad(d.mac, 20) + pad(d.name.ifBlank { "(unnamed)" }, 26) +
                            pad(if (d.isPhoneOrComputer) "phone/pc" else "other", 10) +
                            (outcomes[d.mac] ?: "not called yet")
                    )
                }
            }
        }
    }

    private fun call(): String {
        if (node.bluetooth == null && node.ble == null) return "Bluetooth is not running."
        node.callNow()
        return "Cooldowns cleared — every phone in range will be called."
    }

    private fun sweep(): String {
        val n = runBlocking { mailbox.sweep() }
        return if (n == 0) "Nothing to clear." else "Cleared " + n + " records."
    }

    /** The one copy that opens on another PC. Anyone who has it can read this mailbox and write as it. */
    private fun keys(rest: String): String {
        if (rest.isBlank()) return "keys <file to write>"
        val to = File(rest)
        if (to.exists()) return "There is already a file there."
        to.writeText(
            "# Subspace keys for " + mailbox.mailboxId + "\n# Put this in place of identity.properties to be " +
                "this mailbox again. Anyone who has it is this mailbox.\n" +
                mailbox.me.export().entries.joinToString("") { (k, v) -> "$k=$v\n" }
        )
        return "Written to " + to.absolutePath + ". Anyone who has that file can read your mail and write as you."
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
