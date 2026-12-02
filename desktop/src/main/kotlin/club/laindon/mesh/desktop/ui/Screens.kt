package club.laindon.mesh.desktop.ui

import club.laindon.mesh.art.About
import club.laindon.mesh.art.Art
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.People
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Blocked
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.desktop.AsciiQr
import club.laindon.mesh.desktop.Commands
import club.laindon.mesh.desktop.Updater
import club.laindon.mesh.update.Updates
import club.laindon.mesh.util.MeshLog
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Graphics
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/*
 * The phone's screens (`Screens.kt` in `:app`), in the same order with the same words, plus the
 * Node screen a hub needs. Each is built once and updated in place, so a record arriving over the
 * radio never takes the cursor out of a half-written message.
 */

private val stamp = SimpleDateFormat("d MMM HH:mm", Locale.UK)

/** Swing builds several widgets per message. Past this the list is history nobody is reading. */
private const val MAX_SHOWN = 200

private fun shortOf(mailboxId: String): String =
    runCatching { Identity.shortCodeFor(mailboxId) }.getOrDefault("unknown")

private fun JPanel.replaceWith(children: List<JComponent>) {
    removeAll()
    children.forEach { add(it) }
    revalidate()
    repaint()
}

private const val FAVOURITE_NOTE =
    "Press the star beside someone to keep them here. Anyone not seen for " + People.DROP_DAYS +
        " days is left off, unless you have starred or confirmed them."
private const val FAVOURITE_NOTE_HUB =
    "Press the star beside someone to keep them here. A hub keeps no note of who it meets, so nobody " +
        "is left off by age. Forget anyone you no longer need."

private fun forgetQuestion(c: Contact): String =
    "Forget " + c.name + ", " + shortOf(c.mailboxId) + "? They come off this list. Do this for an old " +
        "install of a phone that now has a new address. If they are met again or write to you, they come back."
private const val CLEAR_QUESTION =
    "Take everyone met nearby and not confirmed or starred off this list? Whoever is met again comes back."

/** The narrowest a person's card gets before the Write screen puts fewer to a line. */
private const val PERSON_WIDTH = 420

private const val NAME_QUESTION = "Save this name? It is announced to people nearby when the mesh is next started."
private const val NAME_RESTARTS =
    "Save this name and restart the mesh? It is announced to people nearby at once. The mesh is off " +
        "for a few seconds, and anything being exchanged is finished at the next meeting."
private const val NAME_UNSAVED = "Not saved yet. Nobody sees this name until you save it."
private const val NAME_NONE = "You have no name yet, so other people see only your code."
private const val NAME_SAVED = "This is the name people see. Anyone who has confirmed you keeps the name they know."

private const val COPIES_NOTE =
    "How many copies of each message you write can be handed from phone to phone. More can arrive " +
        "sooner, and costs other phones more battery and space. It applies to new messages. Hubs " +
        "and the person it is for are not counted."
private fun carryLabel(days: Int): String = if (days <= 0) "Until it expires" else days.toString() + " days"

private const val CARRY_NOTE =
    "How long this node holds mail it is only carrying for other people, before letting it go. " +
        "Shorter keeps it emptier; longer gives a message more chances to reach a hub. Your own " +
        "messages and mail sent to you are not touched, and nor is the noticeboard. A hub keeps " +
        "everything until it expires."
private const val HOME_HUB_NOTE =
    "Where you collect your mail. Optional. Mail for you then heads for that hub instead of going " +
        "anywhere. Everyone you have confirmed is told, hubs and people, and hubs pass it to hubs " +
        "they trust. Phones carrying your mail can see which hub it is going to, so it hints at " +
        "where you live."
private const val HOME_HUB_CONFIRM =
    "A hub you have met is not listed until you confirm it: choose it on the Write screen and check its address."

private const val BLOCK_QUESTION =
    "Block this person? You will not see their messages or notices. Anything they send you while " +
        "blocked is thrown away and never answered. They are not told. Hubs you have confirmed are, " +
        "so that they can drop it sooner. Blocking a hub also hides notices posted on its web page. " +
        "A new install of the app on the same phone is blocked too, unless you have confirmed it. " +
        "You can undo this on the Me screen."
private const val BLOCK_UNPROVEN =
    "\n\nThis sender is not verified, so it may really be somebody else using their address."
private const val BLOCKED_NOTE =
    "People you do not hear from. Unblocking brings back what was here before, but not what they " +
        "sent while blocked."
private const val CONFIRM_TELLS =
    "Confirming also tells them your home hub, if you have chosen one. A hub is also told who you " +
        "have blocked, so that it can drop their messages to you."

private const val DELETE_MAIL = "Delete this message? It cannot be got back."
private const val DELETE_SENT =
    "Delete your copy of this message? If it is still in transit, it carries on to its owner."
private const val DELETE_NOTICE =
    "Delete this notice from your board? It stays on everyone else's until it expires."

private fun deleteButton(question: String, onDelete: () -> Unit) = askButton("Delete", Art.BIN, question, onDelete)

private fun blockButton(verified: Boolean, onBlock: () -> Unit) =
    askButton("Block", Art.BLOCK, if (verified) BLOCK_QUESTION else BLOCK_QUESTION + BLOCK_UNPROVEN, onBlock)

/** Asks first, as the phone does: a slip must not lose a message that exists nowhere else. */
private fun askButton(label: String, icon: Art.Icon, question: String, onYes: () -> Unit): JComponent {
    val button = Pill(label, icon = icon, quiet = true) {}
    button.addActionListener { if (asked(button, label, icon, question)) onYes() }
    return button
}

private fun asked(over: JComponent, label: String, icon: Art.Icon, question: String): Boolean {
    // Wrapped by hand: an option pane shows a long line as one very wide window.
    val lines = question.split('\n').joinToString("\n") { it.replace(Regex("(.{1,70})(\\s+|$)"), "$1\n").trimEnd() }
    val answer = JOptionPane.showOptionDialog(
        SwingUtilities.getWindowAncestor(over), lines, label,
        JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, SwingIcon(icon, 32, Color(0x2F, 0x7D, 0x58)),
        arrayOf(label, "Cancel"), "Cancel",
    )
    return answer == 0
}

/**
 * After everything else that is waiting: setting the text of a field moves its caret, and the caret
 * then scrolls the screen to where the field was before the layout changed.
 */
private fun JScrollPane.toTop() {
    validate()
    SwingUtilities.invokeLater { SwingUtilities.invokeLater { verticalScrollBar.value = 0 } }
}

internal interface Screen {
    val view: JComponent

    /** Once a second while this screen is the one showing. */
    fun tick() = Unit
}

// ---- about ----------------------------------------------------------------

internal class AboutScreen(
    private val updater: Updater,
    private val newerVersion: () -> Int,
    onBack: () -> Unit,
    private val onQuit: () -> Unit,
) : Screen {

    private val status = note(" ")
    private val update: Pill = Pill(About.UPDATE, filled = true, icon = Art.DOWNLOAD) { update() }

    /** A build heard from a peer over the mesh, which needs no internet. Filled in by [top]. */
    private val newer = WrapText(" ", Type.SMALL, Palette.PRIMARY).apply {
        isFocusable = false
        isVisible = false
    }

    private val copied = note(" ")
    private val share = Pill(About.SHARE_COPY, filled = true, icon = Art.COPY) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(About.SHARE_TEXT), null)
        copied.put("Copied. Paste it into an email or a message.")
    }

    private val parts = scrolling(
        ScreenBody(
            heading(About.TITLE),
            *About.PARTS.map { part ->
                Card().apply {
                    add(section(part.icon, part.title))
                    add(WrapText(part.text).apply { isFocusable = false })
                }
            }.toTypedArray(),
            Card().apply {
                add(section(Art.SHARE, About.SHARE_TITLE))
                add(WrapText(About.SHARE_NOTE).apply { isFocusable = false })
                add(inline(share))
                add(copied)
            },
            Card().apply {
                add(section(Art.DOWNLOAD, About.UPDATE_TITLE))
                add(WrapText(About.UPDATE_NOTE).apply { isFocusable = false })
                add(inline(update))
                add(status)
                add(newer)
            },
        )
    )

    // Back stays put while the rest scrolls.
    override val view: JComponent = JPanel(BorderLayout()).apply {
        background = Palette.INK
        add(inline(Pill("Back", icon = Art.BACK, action = onBack)).apply { border = pad(12, 16, 4, 16) }, BorderLayout.NORTH)
        add(parts, BorderLayout.CENTER)
    }

    fun top() {
        val build = newerVersion()
        newer.isVisible = build > 0
        if (build > 0) newer.put(About.newerSeen(build) + " " + About.NEWER_PC)
        parts.toTop()
    }

    private fun update() {
        update.isEnabled = false
        thread(name = "update", isDaemon = true) {
            val say = { text: String -> SwingUtilities.invokeLater { status.put(text) } }
            val ready = try {
                updater.run(say)
            } catch (e: Exception) {
                MeshLog.d("Updater", "update failed: $e")
                say(Updates.reason(e))
                false
            }
            SwingUtilities.invokeLater { if (ready) onQuit() else update.isEnabled = true }
        }
    }
}

// ---- inbox ----------------------------------------------------------------

internal class InboxScreen(
    private val model: ClientModel,
    private val onUnread: (Int) -> Unit,
) : Screen {

    private var inbox = emptyList<MeshRecord>()
    private var outbox = emptyList<MeshRecord>()
    private var names = emptyMap<String, String>()
    private var unconfirmed = emptySet<String>()
    private var known = emptyMap<String, Contact>()
    private var showSent = false
    private var drawn = ""

    private val received: Pill = Pill("Received (0)", filled = true) { pick(false) }
    private val sent: Pill = Pill("Sent (0)") { pick(true) }
    private val list = column(8)

    /** What is being answered. The box stays put above the list, so new mail does not disturb it. */
    private var answering: MeshRecord? = null
    private var sending = false
    private val drafts = HashMap<String, String>()
    private val replyTitle = title("")
    private val quote = note("")
    private val text = Field("Reply", limit = 1_000, minRows = 3)
    private val send: Pill = Pill("Send reply", filled = true, icon = Art.SEND) { submit() }
    private val replyBox = Card().apply {
        add(replyTitle)
        add(quote)
        add(text)
        add(inline(send, Pill("Cancel") { answer(null) }))
        isVisible = false
    }

    private val scroll = scrolling(ScreenBody(inline(received, sent), replyBox, list))
    override val view: JComponent = scroll

    init {
        text.onChange { enable() }
        model.watch(model.inbox) { mail ->
            inbox = mail
            onUnread(mail.count { it.readAt == null })
            draw()
        }
        model.watch(model.outbox) { mail ->
            outbox = mail
            draw()
        }
        model.watch(model.contacts) { people ->
            known = people.associateBy { it.mailboxId }
            names = people.associate { it.mailboxId to it.name }
            unconfirmed = people.filter { !it.trusted }.map { it.mailboxId }.toSet()
            draw()
        }
        draw()
    }

    private fun enable() {
        send.isEnabled = !sending && text.value.isNotBlank()
    }

    private fun answer(r: MeshRecord?) {
        answering?.let { drafts[it.id] = text.value }
        answering = r
        text.value = r?.let { drafts[it.id] }.orEmpty()
        replyBox.isVisible = r != null
        if (r != null) {
            if (r.readAt == null) model.markRead(r.id)
            replyTitle.put("Reply to " + (names[r.from] ?: shortOf(r.from)))
            quote.put("> " + Rooms.snippet(r.text.orEmpty()))
            scroll.toTop()
            text.area.requestFocusInWindow()
        }
        enable()
        scroll.revalidate()
    }

    private fun submit() {
        val r = answering ?: return
        val typed = text.value
        if (typed.isBlank()) return
        // Off until it is stored, or a double click sends it twice.
        sending = true
        enable()
        model.reply(r, typed.trim()) { ok ->
            sending = false
            if (ok && answering?.id == r.id && text.value == typed) {
                text.value = ""
                answer(null)
            }
            if (ok && drafts[r.id].let { it == typed || it == "" }) drafts.remove(r.id)
            enable()
        }
    }

    private fun pick(sentOnes: Boolean) {
        showSent = sentOnes
        draw()
    }

    private fun who(r: MeshRecord): String {
        val id = if (showSent) r.to else r.from
        return names[id] ?: shortOf(id)
    }

    private fun draw() {
        received.text = "Received (" + inbox.size + ")"
        sent.text = "Sent (" + outbox.size + ")"
        received.filled = !showSent
        sent.filled = showSent

        val all = if (showSent) outbox else inbox
        val shown = all.take(MAX_SHOWN)
        // Whether anything visible has changed is worked out from what is on the cards. Redrawing regardless would throw away a text
        // selection every time any record at all passed through the node.
        val key = showSent.toString() + all.size + shown.joinToString {
            it.id + it.readAt + it.deliveredAt + it.verified + who(it) + (it.from in unconfirmed) + (it.from in names) +
                known[if (showSent) it.to else it.from].let { c -> "" + c?.trusted + c?.isHub }
        }
        if (key == drawn) return
        drawn = key

        if (shown.isEmpty()) {
            val text = if (showSent) "Nothing sent yet."
            else "No post yet. Mail arrives when this PC meets a phone."
            list.replaceWith(listOf(emptyState(if (showSent) Art.SEND else Art.MAIL, text)))
            return
        }
        val cards = shown.map { card(it) }
        val older = all.size - shown.size
        list.replaceWith(if (older > 0) cards + note("and $older older") else cards)
    }

    private fun card(r: MeshRecord): JComponent {
        val unread = !showSent && r.readAt == null
        val card = Card(accent = if (unread) Palette.PRIMARY else null)
        val other = if (showSent) r.to else r.from
        val contact = known[other]
        // No tick on mail whose signature has not been checked: that sender is only claimed.
        val trusted = contact?.trusted == true && (showSent || r.verified)
        card.add(
            iconRow(
                Avatar(other, who(r), trusted, contact?.isHub == true),
                column(
                    0,
                    label(
                        (if (showSent) "To " else "From ") + who(r),
                        Type.TITLE,
                        if (unread) Palette.PRIMARY else Palette.TEXT,
                    ),
                    label(stamp.format(Date(r.created)) + if (unread) "  -  new" else ""),
                ),
            )
        )
        card.add(WrapText(r.text ?: "Encrypted - this device cannot read it"))
        // Before the Delete button goes in, so that pressing Delete is not also a click on the card.
        if (unread) onClick(card) { model.markRead(r.id) }
        val state = when {
            showSent && r.deliveredAt != null -> Chip(Art.TICK, "delivered", Palette.PRIMARY)
            showSent -> Chip(Art.HOPS, "in transit", Palette.MUTED)
            !r.verified -> Chip(Art.WARNING, "sender not verified", Palette.AMBER)
            r.from in unconfirmed -> Chip(Art.WARNING, "sender met nearby, not confirmed", Palette.AMBER)
            else -> null
        }
        val question = if (showSent) DELETE_SENT else DELETE_MAIL
        val delete = deleteButton(question) { model.delete(r.id) }
        if (state != null) card.add(inline(state))
        // Nothing can be sealed to somebody whose key has not come this way yet.
        val reply = Pill("Reply", icon = Art.REPLY, quiet = true) { answer(r) }.apply { isEnabled = r.from in names }
        card.add(
            if (showSent) inline(delete) else inline(reply, blockButton(r.verified) { model.block(r.from) }, delete)
        )
        return card
    }
}

// ---- write ----------------------------------------------------------------

internal class WriteScreen(private val model: ClientModel) : Screen {

    private var everyone = emptyList<Contact>()
    private var blocked = emptySet<String>()
    private var contacts = emptyList<Contact>()
    private var drawn: String? = null
    private var selected: String? = null
    private var sending = false

    /** Everyone is listed because the button was pressed, rather than the favourites alone. */
    private var all = false

    private val search = Field("Search by name", limit = 100, singleLine = true)
    private val about = note("")
    private val more: Pill = Pill("Show everyone", icon = Art.PEOPLE, quiet = true) {
        all = !all
        draw()
    }
    private val people = column(6)
    private val clear = askButton("Clear people met nearby", Art.PEOPLE, CLEAR_QUESTION) { model.forgetMetNearby() }
    private val message = Field("Message", limit = MESSAGE_LIMIT, minRows = 4)
    private val count = label("0 / $MESSAGE_LIMIT characters")
    private val send: Pill = Pill("Queue message", filled = true, icon = Art.SEND) { submit() }
    private val code = Field("subspace:1:...", limit = 2_000, singleLine = true)
    private val add: Pill = Pill("Add", icon = Art.PLUS) {
        model.addContact(code.value) { ok -> if (ok) code.value = "" }
    }

    override val view: JComponent = scrolling(
        ScreenBody(
            section(Art.PEN, "To"),
            search,
            about,
            people,
            inline(more, clear),
            message,
            count,
            inline(send),
            divider(),
            section(Art.PLUS, "Add a contact by code"),
            code,
            inline(add),
        )
    )

    init {
        message.onChange {
            count.text = message.value.length.toString() + " / $MESSAGE_LIMIT characters"
            enable()
        }
        code.onChange { enable() }
        search.onChange { draw() }
        model.watch(model.people) {
            everyone = it
            listPeople()
        }
        model.watch(model.blocked) { list ->
            blocked = list.map { it.mailboxId }.toSet()
            listPeople()
        }
        enable()
    }

    private fun listPeople() {
        contacts = everyone.filter { it.mailboxId !in blocked }
        if (contacts.none { it.mailboxId == selected }) selected = null
        draw()
        enable()
    }

    private fun enable() {
        send.isEnabled = !sending && selected != null && message.value.isNotBlank()
        add.isEnabled = code.value.isNotBlank()
    }

    private fun submit() {
        val to = contacts.firstOrNull { it.mailboxId == selected } ?: return
        val typed = message.value
        if (typed.isBlank()) return
        // Off until it is stored, or a double click sends it twice.
        sending = true
        enable()
        model.send(to, typed.trim()) { ok ->
            sending = false
            if (ok && message.value == typed) message.value = ""
            enable()
        }
    }

    private fun draw() {
        val shown = People.offer(contacts, search.value, all, selected)
        val searching = search.value.isNotBlank()
        val few = contacts.isEmpty() || People.fewEnough(contacts)
        search.isVisible = contacts.isNotEmpty()
        more.isVisible = !searching && !few
        more.text = if (all) "Show fewer" else "Show everyone (" + contacts.size + ")"
        clear.isVisible = !searching && contacts.any { People.clearable(it) }
        val words = when {
            searching && People.search(contacts, search.value).isEmpty() -> "Nobody by that name."
            !searching && contacts.isNotEmpty() && contacts.none { it.favourite } ->
                if (model.isHub) FAVOURITE_NOTE_HUB else FAVOURITE_NOTE
            else -> ""
        }
        about.put(words)
        about.isVisible = words.isNotEmpty()

        val key = selected + contacts.isEmpty() +
            shown.joinToString { it.mailboxId + it.name + it.clubSigned + it.confirmed + it.isHub + it.hubConfirmed + it.favourite }
        if (key == drawn) return
        drawn = key
        if (contacts.isEmpty()) {
            val text = "No contacts yet. Add someone with their code below, or let the mesh find " +
                "them: every phone you meet announces its key."
            people.replaceWith(listOf(emptyState(Art.PEOPLE, text)))
            return
        }
        val listed = shown.take(MAX_SHOWN)
        val cells = listed.map { c ->
            val chosen = c.mailboxId == selected
            val about = shortOf(c.mailboxId) + (if (c.isHub) " - hub" else "") + when {
                c.clubSigned -> " - registered in person"
                c.confirmed -> ""
                else -> " - met nearby, not confirmed"
            }
            val colour = if (chosen) Palette.PRIMARY else Palette.TEXT
            val choice = Choice(
                Avatar(c.mailboxId, c.name, c.trusted, c.isHub), c.name, about,
                c.name + (if (chosen) ", chosen" else ""), colour, chosen,
            ) {
                selected = c.mailboxId
                all = false
                search.value = "" // which draws, unless it was blank already
                draw()
                enable()
                message.area.requestFocusInWindow()
            }
            val star = Pill("", icon = if (c.favourite) Art.STARRED else Art.STAR, quiet = true) {
                model.favourite(c, !c.favourite)
            }
            star.accessibleContext.accessibleName =
                (if (c.favourite) "Remove from favourites: " else "Add to favourites: ") + c.name
            fillRow(choice, star)
        }
        val grid = JPanel(Grid(PERSON_WIDTH)).apply {
            isOpaque = false
            cells.forEach { add(it) }
        }
        // Under the grid rather than inside a card, which would stretch every card beside it.
        val chosen = listed.firstOrNull { it.mailboxId == selected }?.let { details(it) }
        val rest = shown.size - listed.size
        people.replaceWith(
            listOfNotNull(grid, chosen, if (rest > 0) note("and $rest more. Search to find them.") else null)
        )
    }

    private fun details(c: Contact): JComponent = Card(6).apply {
        if (c.toConfirm) {
            add(
                note(
                    "Anyone nearby can use any name. To confirm this is really them, ask them to " +
                        "read out the address on their Me screen and check it against this one:"
                )
            )
            add(WrapText(Identity.groupedAddress(c.mailboxId), Type.MONO))
            add(note(CONFIRM_TELLS))
        }
        val forget = askButton("Forget", Art.BIN, forgetQuestion(c)) { model.forget(c) }
        add(if (c.toConfirm) inline(Pill("It matches") { model.confirmContact(c) }, forget) else inline(forget))
    }

    private companion object {
        const val MESSAGE_LIMIT = 1_000
    }
}

/** One person or room in a list, which can be chosen with the keyboard as well as the mouse. */
private class Choice(
    icon: JComponent, title: String, about: String, spoken: String, colour: Color = Palette.TEXT,
    private val chosen: Boolean = false, pick: () -> Unit,
) : JPanel(IconRow()) {
    init {
        isOpaque = false
        border = pad(8, 12, 8, 12)
        add(icon)
        add(
            column(
                0,
                label(title, Type.BODY, colour),
                label(about),
            )
        )
        onClick(this, pick)
        isFocusable = true
        getAccessibleContext().accessibleName = spoken
        listOf("SPACE", "ENTER").forEach { inputMap.put(KeyStroke.getKeyStroke(it), "pick") }
        actionMap.put("pick", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = pick()
        })
        addFocusListener(object : FocusListener {
            override fun focusGained(e: FocusEvent?) = repaint()
            override fun focusLost(e: FocusEvent?) = repaint()
        })
    }

    override fun paintComponent(g: Graphics) = g.art {
        it.color = if (chosen) Palette.VARIANT else Palette.PANEL
        it.fillRoundRect(0, 0, width - 1, height - 1, 20, 20)
        it.color = if (isFocusOwner || chosen) Palette.PRIMARY else Palette.EDGE
        it.drawRoundRect(0, 0, width - 1, height - 1, 20, 20)
    }
}

// ---- noticeboard ----------------------------------------------------------

private const val BOARD_NOTE =
    "Public and signed, readable by everyone on the mesh. This is where needs, supplies and " +
        "roll-call notices go. Choose a room."
private const val ROOM_NOTE =
    "A room you add is yours: only you can close it, or stop somebody posting in it. Other people " +
        "see it once something is posted in it."
private const val BAN_QUESTION =
    "Stop this person posting in your room? What they have posted here goes from everyone's board " +
        "as your announcement reaches them, and so does anything they post later, from this phone or " +
        "a new install on it. Everyone can see who you have banned. You can lift it here."
private const val CLOSE_QUESTION =
    "Close this room for everyone? It leaves every list, and what is in it goes, as your " +
        "announcement reaches each phone. Nobody else can close it, or open it again."

/** A room as people see it: its name, and whose it is unless it is nobody's. */
private fun roomTitle(room: Rooms.Room, me: String): String = room.label + when (room.owner) {
    null -> ""
    me -> "  (yours)"
    else -> "  (kept by " + shortOf(room.owner!!) + ")"
}

internal class BoardScreen(
    private val model: ClientModel,
    private val onUnread: (Int) -> Unit,
) : Screen {

    private var notices = emptyList<MeshRecord>()
    private var open: String? = null
    private var drawnRooms: String? = null
    private var drawn: String? = null
    private var posting = false
    private var answering: MeshRecord? = null

    /** A half-written notice stays with its own room, or with what it answers. */
    private val drafts = HashMap<String, String>()

    private val rooms = column(6)
    private val newRoom = Field("Room name", limit = Rooms.MAX_NAME, singleLine = true)
    private val add: Pill = Pill("Add room", icon = Art.PLUS) { addRoom() }

    private val name = heading("")
    private val text = Field("Post in this room", limit = 280, minRows = 2)
    private val post: Pill = Pill("Post", filled = true, icon = Art.SEND) { submit() }
    private val quote = note("")
    private val cancel: Pill = Pill("Cancel reply") { answer(null) }
    private val search = Field("Search this room", limit = 100, singleLine = true)
    private val remove: Pill = Pill("Remove room") { removeRoom() }
    private val close: JComponent = askButton("Close room", Art.BIN, CLOSE_QUESTION) {
        open?.let { room -> model.closeRoom(room) { ok -> if (ok) show(null) } }
    }
    private val refused = note("")
    private val banned = column(6)
    private val list = column(8)

    private val roomsPane = column(
        8,
        section(Art.BOARD, "Noticeboard"),
        note(BOARD_NOTE),
        rooms,
        divider(),
        section(Art.PLUS, "Add a room"),
        note(ROOM_NOTE),
        newRoom,
        inline(add),
    )
    private val roomPane = column(
        8,
        fillRow(name, remove, close, Pill("All rooms", icon = Art.BACK) { show(null) }),
        refused,
        quote,
        text,
        inline(post, cancel),
        banned,
        divider(),
        search,
        list,
    )

    private val scroll = scrolling(ScreenBody(roomsPane, roomPane))
    override val view: JComponent = scroll

    init {
        text.onChange { enable() }
        newRoom.onChange { enable() }
        newRoom.onKey("ENTER") { addRoom() }
        search.onChange { draw() }
        model.watch(model.notices) {
            notices = it
            onUnread(it.count { r -> r.readAt == null })
            draw()
            checkPosting() // what decides it arrives with announcements, which come with notices
        }
        show(null)
    }

    /**
     * What is in the open room has been read, but only if somebody is at the window: a hub left on
     * this screen behind something else must still show what came in.
     */
    override fun tick() {
        val room = open ?: return
        if (!view.isShowing || SwingUtilities.getWindowAncestor(view)?.isActive != true) return
        val seen = Rooms.contents(notices, room, search.value).filter { it.readAt == null }
        if (seen.isNotEmpty()) model.markAllRead(seen.map { it.id })
    }

    private fun enable() {
        post.isEnabled = !posting && text.value.isNotBlank()
        add.isEnabled = newRoom.value.isNotBlank()
    }

    private fun addRoom() {
        if (newRoom.value.isBlank()) return
        model.addRoom(newRoom.value) { room ->
            if (room != null) {
                newRoom.value = ""
                show(room)
            }
        }
    }

    /** Whether the owner of the open room lets this device post in it. */
    private fun checkPosting() {
        val room = open ?: return
        model.whyNotPost(room) { why ->
            if (open != room) return@whyNotPost
            refused.put(why.orEmpty())
            refused.isVisible = why != null
            text.isVisible = why == null
            post.isVisible = why == null
            roomPane.revalidate()
        }
    }

    private fun removeRoom() {
        open?.let { model.removeRoom(it) }
        show(null)
    }

    private fun show(room: String?) {
        keepDraft()
        open = room
        answering = null
        showDraft()
        search.value = ""
        roomsPane.isVisible = room == null
        roomPane.isVisible = room != null
        refused.isVisible = false
        text.isVisible = true
        post.isVisible = true
        draw()
        enable()
        scroll.toTop()
        tick()
        checkPosting()
        if (room != null) text.area.requestFocusInWindow()
    }

    private fun draftKey(): String? = open?.let { Rooms.key(it) + "\n" + (answering?.id ?: "") }

    private fun keepDraft() {
        draftKey()?.let { drafts[it] = text.value }
    }

    private fun showDraft() {
        text.value = draftKey()?.let { drafts[it] }.orEmpty()
        answering?.let { quote.put("Reply to " + shortOf(it.from) + ": " + Rooms.snippet(Rooms.read(it).text)) }
        quote.isVisible = answering != null
        cancel.isVisible = answering != null
        roomPane.revalidate()
    }

    private fun answer(r: MeshRecord?) {
        keepDraft()
        answering = r
        showDraft()
        enable()
        if (r != null) {
            scroll.toTop()
            text.area.requestFocusInWindow()
        }
    }

    private fun submit() {
        val key = draftKey() ?: return
        val re = answering?.id
        val typed = text.value
        if (typed.isBlank()) return
        posting = true
        enable()
        model.postNotice(typed.trim(), open ?: return, re) { ok ->
            posting = false
            val still = draftKey() == key
            if (ok && still && text.value == typed) {
                text.value = ""
                if (re != null) answer(null)
            }
            if (ok && drafts[key].let { it == typed || it == "" }) drafts.remove(key)
            enable()
        }
    }

    private fun draw() {
        val all = Rooms.list(notices, model.addedRooms)
        val room = open
        if (room == null) {
            drawRooms(all)
            return
        }
        // Spelt as the list spells it, which can differ from what was typed to add it.
        val shown = all.firstOrNull { Rooms.same(it.name, room) } ?: Rooms.Room(room, 0, null)
        name.put(roomTitle(shown, model.myMailboxId))
        val mine = model.owns(room)
        remove.isVisible = !mine && shown.count == 0 && model.addedRooms.any { Rooms.same(it, room) }
        close.isVisible = mine
        drawBanned(room)
        drawNotices(room)
    }

    /** For the owner: who is banned, each with a way to lift it. */
    private fun drawBanned(room: String) {
        val who = model.bannedFrom(room)
        banned.isVisible = who.isNotEmpty()
        banned.replaceWith(
            if (who.isEmpty()) emptyList()
            else listOf(note("Banned from this room:")) + who.map { id ->
                inline(label(shortOf(id)), Pill("Lift ban", quiet = true) { model.unban(room, id) })
            }
        )
    }

    private fun drawRooms(all: List<Rooms.Room>) {
        val key = all.joinToString()
        if (key == drawnRooms) return
        drawnRooms = key
        rooms.replaceWith(all.map { room ->
            val count = if (room.count == 1) "1 notice" else room.count.toString() + " notices"
            val latest = room.latest?.let { ", latest " + stamp.format(Date(it)) } ?: ""
            val news = if (room.unread > 0) "  -  " + room.unread + " unread" else ""
            Choice(
                IconDisc(Art.roomIcon(room.label), if (room.unread > 0) Palette.PRIMARY else Palette.MUTED),
                roomTitle(room, model.myMailboxId), count + latest + news, room.label + news,
                if (room.unread > 0) Palette.PRIMARY else Palette.TEXT,
            ) { show(room.name) }
        })
    }

    private fun drawNotices(room: String) {
        val found = Rooms.threads(notices, room, search.value)
        val shown = found.take(MAX_SHOWN)
        val searching = search.value.isNotBlank()
        val key = Rooms.key(room) + searching + found.size +
            shown.joinToString { it.record.id + it.record.verified + it.level + it.answers(searching) }
        if (key == drawn) return
        drawn = key
        if (shown.isEmpty()) {
            val none = if (searching) "Nothing found." else "Nothing in this room yet."
            list.replaceWith(listOf(emptyState(if (searching) Art.SEARCH else Art.BOARD, none)))
            return
        }
        val rows = shown.map { row(it, searching) }
        val more = found.size - shown.size
        list.replaceWith(if (more > 0) rows + note("and $more more") else rows)
    }

    private fun row(item: Rooms.Item, searching: Boolean): JComponent {
        val r = item.record
        val level = if (searching) 0 else item.level
        val about = (if (r.verified) "" else "  -  " + Rooms.NOT_VERIFIED) +
            (item.answers(searching)?.let { "  -  $it" } ?: "")
        val buttons = buildList<JComponent> {
            if (item.canReply) add(Pill("Reply", icon = Art.REPLY, quiet = true) { answer(r) })
            if (r.from != model.myMailboxId) add(blockButton(r.verified) { model.block(r.from) })
            val room = open
            if (room != null && r.from != model.myMailboxId && model.owns(room)) {
                add(askButton("Ban", Art.BLOCK, BAN_QUESTION) { model.ban(room, r.from) })
            }
            add(deleteButton(DELETE_NOTICE) { model.delete(r.id) })
        }
        val card = Card(4, if (level > 0) Palette.OUTLINE else null)
        listOf(
            label((if (level > 0) "↳  " else "") + stamp.format(Date(r.created)) + "  -  " + shortOf(r.from) + about),
            WrapText(item.post.text),
            inline(*buttons.toTypedArray()),
        ).forEach { card.add(it) }
        return column(0, card).apply { border = pad(0, level * 20, 0, 0) }
    }
}

// ---- me -------------------------------------------------------------------

internal class MeScreen(private val model: ClientModel) : Screen {

    private val qr = Picture(220)
    private val code = WrapText("", Type.MONO, Palette.MUTED)
    private val name = Field("Name others see", limit = Mailbox.MAX_NAME, singleLine = true)
    private val nameNote = note("")
    private val saveName: Pill = Pill("Save name", filled = true, icon = Art.TICK) { askName() }
    private val run: Pill = Pill("Start mesh", filled = true, icon = Art.PLAY) {
        if (model.running.value) model.stop() else model.start()
    }
    private val held = label("Holding 0 records", Type.SMALL)
    private val page = note("")
    private val homeHub = column(6)
    private val copies = column(6)
    private val carry = column(6)
    private var hubs = emptyList<Contact>()
    private var blocked = emptyList<Blocked>()
    private val blockedList = column(6)
    private val hub: Switch = Switch("Hub mode", model.isHub) {
        model.setHub(it)
        showPage(it)
        showRouting(it)
    }

    override val view: JComponent = scrolling(
        ScreenBody(
            Card(8).apply {
                add(iconRow(Logo(44), WrapText(model.myShortCode, Type.CODE, Palette.PRIMARY)))
                add(note("Your mailbox code. Read it out, or let someone scan this."))
                add(note("Full address, for someone confirming you:"))
                add(WrapText(Identity.groupedAddress(model.myMailboxId), Type.MONO))
                add(inline(qr))
                add(code)
                add(inline(Pill("Copy code", icon = Art.COPY) { copy() }))
            },
            divider(),
            name,
            nameNote,
            inline(saveName),
            fillRow(
                column(
                    2,
                    section(Art.HUB, "Hub mode"),
                    note(
                        "Keeps every mailbox in range and serves the noticeboard page. You can " +
                            "read and write messages either way."
                    ),
                ),
                hub,
            ),
            page,
            homeHub,
            copies,
            carry,
            inline(run),
            held,
            inline(
                Pill("Clear expired", icon = Art.BIN) { model.sweep() },
                Pill("Republish key", icon = Art.KEY) { model.republishKey() },
            ),
            divider(),
            blockedList,
        )
    )

    init {
        name.value = model.displayName
        name.onChange { showName() }
        name.onKey("ENTER") { askName() }
        showName()
        showCode()
        showPage(model.isHub)
        showRouting(model.isHub)
        drawCopies()
        drawCarry()
        model.watch(model.contacts) { people ->
            hubs = people.filter { it.isHub }
            drawHomeHub()
        }
        model.watch(model.blocked) {
            blocked = it
            drawBlocked()
            drawHomeHub()
        }
        model.watch(model.running) {
            run.text = if (it) "Stop mesh" else "Start mesh"
            run.art = if (it) Art.STOP else Art.PLAY
            run.filled = !it
        }
        model.watch(model.held) { held.text = "Holding $it records" }
    }

    private fun nameChanged() = Mailbox.cleanName(name.value) != model.displayName

    /** Saved by a button, not as it is typed: half a name must not go out to everyone. */
    private fun showName() {
        val changed = nameChanged()
        saveName.isVisible = changed
        nameNote.put(
            when {
                changed -> NAME_UNSAVED
                model.displayName.isBlank() -> NAME_NONE
                else -> NAME_SAVED
            }
        )
    }

    private fun askName() {
        if (!nameChanged()) return
        val question = if (model.running.value) NAME_RESTARTS else NAME_QUESTION
        if (!asked(saveName, "Save name", Art.PERSON, question)) return
        val typed = name.value
        model.setName(typed) { ok ->
            if (ok && name.value == typed) name.value = model.displayName
            showName()
            showCode()
        }
    }

    private fun showCode() {
        val text = model.contactCode()
        code.put(text)
        qr.image = AsciiQr.image(text, 660)
    }

    private fun showRouting(isHub: Boolean) {
        homeHub.isVisible = !isHub
        copies.isVisible = !isHub
        carry.isVisible = !isHub
    }

    private fun drawBlocked() {
        val rows = blocked.map { person ->
            fillRow(
                column(
                    2,
                    label(person.name, Type.BODY, Palette.TEXT),
                    label(shortOf(person.mailboxId) + " - blocked " + stamp.format(Date(person.at))),
                ),
                Pill("Unblock") { model.unblock(person) },
            )
        }
        val words = note(if (blocked.isEmpty()) "Nobody is blocked." else BLOCKED_NOTE)
        blockedList.replaceWith(listOf(section(Art.BLOCK, "Blocked"), words) + rows)
    }

    private fun drawHomeHub() {
        val mine = model.homeHub
        // A hub chosen earlier is always listed, so that it can be seen and unchosen.
        val hubs = hubs.filter { hub -> blocked.none { it.mailboxId == hub.mailboxId } }
        val choices = listOf(null) + hubs.filter { it.trusted || it.mailboxId == mine }
        val rows = choices.map { hub ->
            val id = hub?.mailboxId.orEmpty()
            inline(Pill(hub?.name ?: "None", filled = id == mine) {
                model.chooseHomeHub(id) { drawHomeHub() }
            })
        }
        val confirm = if (hubs.any { !it.trusted }) listOf(note(HOME_HUB_CONFIRM)) else emptyList()
        homeHub.replaceWith(listOf(section(Art.HOME, "Home hub"), note(HOME_HUB_NOTE)) + rows + confirm)
    }

    private fun drawCopies() {
        val choices = Mailbox.COPY_CHOICES.map { n ->
            Pill(n.toString() + (if (n == Mailbox.SHARES) " (normal)" else ""), filled = n == model.copies) {
                model.chooseCopies(n) { drawCopies() }
            }
        }
        copies.replaceWith(
            listOf(section(Art.COPY, "Copies of each message"), note(COPIES_NOTE), inline(*choices.toTypedArray()))
        )
    }

    private fun drawCarry() {
        val choices = Mailbox.CARRY_CHOICES.map { n ->
            Pill(
                carryLabel(n) + (if (n == Mailbox.CARRY_DAYS) " (normal)" else ""),
                filled = n == model.courierDays,
            ) { model.chooseCourierDays(n) { drawCarry() } }
        }
        carry.replaceWith(
            listOf(
                section(Art.HOPS, "Carrying for other people"),
                note(CARRY_NOTE),
                inline(*choices.toTypedArray()),
            )
        )
    }

    private fun showPage(isHub: Boolean) {
        page.isVisible = isHub && model.webPort > 0
        page.put("Noticeboard page: http://localhost:" + model.webPort)
    }

    private fun copy() {
        Toolkit.getDefaultToolkit().systemClipboard
            .setContents(StringSelection(model.contactCode()), null)
        model.onToast("Copied")
    }
}

// ---- the node itself ------------------------------------------------------

/**
 * What a phone does not need and a hub does: which phones were reached, what happened
 * when they were not, the log, and the console's commands.
 */
internal class NodeScreen(
    private val model: ClientModel,
    private val commands: Commands,
    private val onQuit: () -> Unit,
) : Screen {

    private val devices = column(8)
    private var drawn = ""
    private val entry = Field("Command - type help", limit = 4_000, singleLine = true)
    private val output = WrapText("", Type.MONO)
    private val log = WrapText("", Type.MONO, Palette.MUTED)

    private val history = ArrayList<String>()
    private var historyAt = 0

    override val view: JComponent = scrolling(
        ScreenBody(
            section(Art.BLUETOOTH, "Bluetooth"),
            devices,
            inline(Pill("Call now", icon = Art.HUB) { call() }),
            divider(),
            entry,
            output,
            divider(),
            section(Art.LOG, "Activity log"),
            note("What the radio has been doing. This is the thing to read during a field test."),
            log,
        )
    )

    init {
        output.isVisible = false
        entry.onKey("ENTER") { submit() }
        // Up-arrow recalls the last command, because during a field test you type the same three
        // over and over.
        entry.onKey("UP") {
            if (history.isNotEmpty()) {
                historyAt = (historyAt - 1).coerceAtLeast(0)
                entry.value = history[historyAt]
            }
        }
        model.watch(model.log) {
            log.put(it.take(MAX_SHOWN).joinToString("\n").ifBlank { "Nothing logged yet." })
        }
        tick()
    }

    override fun tick() {
        val ble = model.ble
        val nearby = ble?.nearby.orEmpty()
        val bt = model.bluetooth
        val outcomes = bt?.lastOutcomes.orEmpty()
        // Only those that have been called: a headset in the pairing list is noise.
        val seen = bt?.lastSeen.orEmpty().filter { it.mac in outcomes }
        val key = (bt == null).toString() + ble?.state + nearby + seen + outcomes
        if (key == drawn) return
        drawn = key
        devices.replaceWith(
            if (bt == null && ble == null) {
                listOf(note("Bluetooth is not running."))
            } else buildList<JComponent> {
                if (ble != null) add(note("Phones nearby: " + ble.state))
                if (ble != null && nearby.isEmpty()) {
                    add(
                        note(
                            "None heard yet. No pairing is needed: a phone in range is called by " +
                                "itself, once its mesh is started with \"Answer a PC hub\" on."
                        )
                    )
                }
                nearby.forEach { n ->
                    add(Card(2).apply {
                        add(fillRow(label(n.title, Type.TITLE, Palette.TEXT), label(n.signal)))
                        add(note(n.outcome))
                    })
                }
                if (seen.isNotEmpty()) add(note("Paired in Windows:"))
                seen.forEach { d ->
                    add(Card(2).apply {
                        add(
                            fillRow(
                                label(d.name.ifBlank { "(unnamed)" }, Type.TITLE, Palette.TEXT),
                                label(d.mac),
                            )
                        )
                        add(note(outcomes[d.mac].orEmpty()))
                    })
                }
            }
        )
    }

    private fun call() {
        if (model.bluetooth == null && model.ble == null) {
            model.onToast("Bluetooth is not running")
            return
        }
        model.callNow()
        model.onToast("Every phone in range will be called")
    }

    private fun submit() {
        val line = entry.value.trim()
        if (line.isEmpty()) return
        entry.value = ""
        history += line
        historyAt = history.size
        if (line.lowercase() in setOf("quit", "exit")) {
            onQuit()
            return
        }
        // Commands touch SQLite and sometimes a radio, so never on the event thread: a blocked
        // EDT is a window that stops repainting, which looks exactly like a crashed node.
        Thread({
            val result = runCatching { commands.run(line) }
                .getOrElse { "Failed: " + (it.message ?: it.toString()) }
            SwingUtilities.invokeLater {
                output.isVisible = true
                output.put("> " + line + "\n" + result.orEmpty().trimEnd())
            }
        }, "subspace-command").start()
    }
}
