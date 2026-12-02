package club.laindon.mesh.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.produceState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import club.laindon.mesh.art.About
import club.laindon.mesh.art.Art
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.People
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.transport.Heard
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.service.MeshState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val stamp = SimpleDateFormat("d MMM HH:mm", Locale.UK)

private fun when_(millis: Long): String = stamp.format(Date(millis))

// ---- inbox --------------------------------------------------------------

@Composable
fun InboxScreen(vm: MeshViewModel, modifier: Modifier = Modifier) {
    val inbox by vm.inbox.collectAsStateWithLifecycle()
    val outbox by vm.outbox.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    var showSent by remember { mutableStateOf(false) }

    val known = contacts.associateBy { it.mailboxId }
    val names = contacts.associate { it.mailboxId to it.name }
    val unconfirmed = contacts.filter { !it.trusted }.map { it.mailboxId }.toSet()
    val shown = if (showSent) outbox else inbox

    Column(modifier.padding(horizontal = 16.dp)) {
        StatusStrip(vm)

        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle(Art.MAIL, "Received (" + inbox.size + ")", !showSent) { showSent = false }
            Toggle(Art.SEND, "Sent (" + outbox.size + ")", showSent) { showSent = true }
        }

        if (shown.isEmpty()) {
            EmptyState(
                if (showSent) Art.SEND else Art.MAIL,
                if (showSent) "Nothing sent yet." else "No post yet. Mail arrives when this phone meets a hub or another phone.",
            )
            return@Column
        }

        LazyColumn {
            items(shown, key = { it.id }) { record ->
                MessageCard(
                    record = record,
                    contact = known[if (showSent) record.to else record.from],
                    who = names[if (showSent) record.to else record.from]
                        ?: shortOf(if (showSent) record.to else record.from),
                    outgoing = showSent,
                    unconfirmed = !showSent && record.from in unconfirmed,
                    onOpen = { vm.markRead(record.id) },
                    onDelete = { vm.delete(record.id) },
                    onBlock = { vm.block(record.from) },
                    // Nothing can be sealed to somebody whose key has not come this way yet.
                    onReply = if (record.from in names) ({ vm.startAnswer(record) }) else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageCard(
    record: MeshRecord,
    contact: Contact?,
    who: String,
    outgoing: Boolean,
    unconfirmed: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onBlock: () -> Unit,
    onReply: (() -> Unit)?,
) {
    val unread = !outgoing && record.readAt == null
    val scheme = MaterialTheme.colorScheme
    Panel(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable(onClick = onOpen),
        accent = if (unread) scheme.primary else null,
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    mailboxId = if (outgoing) record.to else record.from,
                    name = who,
                    // No tick on mail whose signature has not been checked: that sender is only claimed.
                    trusted = contact?.trusted == true && (outgoing || record.verified),
                    hub = contact?.isHub == true,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (outgoing) "To " else "From ") + who,
                        color = if (unread) scheme.primary else Color.Unspecified,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        when_(record.created) + (if (unread) "  -  new" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                record.text ?: "Encrypted - this device cannot read it",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when {
                    outgoing && record.deliveredAt != null -> Chip(Art.TICK, "delivered", scheme.primary)
                    outgoing -> Chip(Art.HOPS, "in transit", scheme.onSurfaceVariant)
                    !record.verified -> Chip(Art.WARNING, "sender not verified", scheme.tertiary)
                    unconfirmed -> Chip(Art.WARNING, "sender met nearby, not confirmed", scheme.tertiary)
                }
                if (record.courier) Chip(Art.HOPS, "carried for someone else", scheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (!outgoing) {
                    TextButton(onClick = { onReply?.invoke() }, enabled = onReply != null) { Labelled(Art.REPLY, "Reply") }
                    BlockButton(record.verified, onBlock)
                }
                AskButton("Delete", Art.BIN, if (outgoing) DELETE_SENT else DELETE_MAIL, onDelete)
            }
        }
    }
}

// ---- write --------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WriteScreen(vm: MeshViewModel, onScan: () -> Unit, modifier: Modifier = Modifier) {
    val people by vm.people.collectAsStateWithLifecycle()
    val blocked by vm.blocked.collectAsStateWithLifecycle()
    val contacts = people.filter { c -> blocked.none { it.mailboxId == c.mailboxId } }
    val heard by vm.heard.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    // Ticks so that a BLE device no longer heard drops off without anything else changing.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(HEARD_TICK_MS)
            value = System.currentTimeMillis()
        }
    }
    var search by remember { mutableStateOf("") }
    var everyone by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Contact?>(null) }
    // Only while they are still listed: blocked or forgotten, nothing may go to them out of sight.
    val selected = picked?.takeIf { p -> contacts.any { it.mailboxId == p.mailboxId } }
    val offered = remember(contacts, search, everyone, selected) {
        People.offer(contacts, search, everyone, selected?.mailboxId)
    }
    var text by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val context = LocalContext.current
    val hasCamera = remember {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }

    // As many people to a line as fit, so a tablet on its side is not one long column of names.
    val across = ((LocalConfiguration.current.screenWidthDp - 32 + 8) / (PERSON_WIDTH + 8)).coerceAtLeast(1)

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }

        item {
            Section(Art.PEN, "To", Modifier.padding(top = 16.dp, bottom = 4.dp))
        }

        if (contacts.isEmpty()) {
            item {
                EmptyState(
                    Art.PEOPLE,
                    "No contacts yet. Add someone with their code below, or let the mesh find them: " +
                        "every phone you meet announces its key.",
                )
            }
        } else {
            item(key = "search") {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search by name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                )
                val about = when {
                    search.isNotBlank() && People.search(contacts, search).isEmpty() -> "Nobody by that name."
                    search.isBlank() && contacts.none { it.favourite } ->
                        if (vm.isHub) FAVOURITE_NOTE_HUB else FAVOURITE_NOTE
                    else -> null
                }
                if (about != null) Text(
                    about,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }

        items(offered.chunked(across), key = { line -> line.first().mailboxId }) { line ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                line.forEach { contact ->
                    PersonCard(
                        contact = contact,
                        chosen = selected?.mailboxId == contact.mailboxId,
                        onPick = {
                            picked = contact
                            search = ""
                            everyone = false
                        },
                        onStar = { vm.favourite(contact, it) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
                repeat(across - line.size) { Spacer(Modifier.weight(1f)) }
            }
            // Under the line rather than inside a card, which would stretch every card beside it.
            line.firstOrNull { it.mailboxId == selected?.mailboxId }?.let { PersonDetails(it, vm) }
        }

        if (search.isBlank() && contacts.isNotEmpty()) {
            item {
                FlowRow {
                    if (!People.fewEnough(contacts)) {
                        TextButton(onClick = { everyone = !everyone }) {
                            Labelled(Art.PEOPLE, if (everyone) "Show fewer" else "Show everyone (" + contacts.size + ")")
                        }
                    }
                    if (contacts.any { People.clearable(it) }) {
                        AskButton("Clear people met nearby", Art.PEOPLE, CLEAR_QUESTION) { vm.forgetMetNearby() }
                    }
                }
            }
        }

        if (running && search.isBlank()) {
            item(key = "heard") {
                HeardNearby(heard, contacts, now, across) { contact ->
                    picked = contact
                    everyone = false
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.meetNow() }) { Labelled(Art.PEOPLE, "Meet everyone in range now") }
                }
            }
        }

        item {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 1000) text = it },
                label = { Text("Message") },
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                supportingText = { Text(text.length.toString() + " / 1000 characters") },
            )
        }

        item {
            Button(
                onClick = {
                    selected?.let { vm.send(it, text.trim()); text = "" }
                },
                enabled = selected != null && text.isNotBlank(),
                modifier = Modifier.padding(top = 8.dp),
            ) { Labelled(Art.SEND, "Queue message") }
        }

        item {
            HorizontalDivider(Modifier.padding(vertical = 20.dp))
            Section(Art.PLUS, "Add a contact by code")
            if (hasCamera) {
                Text(
                    "Ask them to open their Me screen and hold it up. Or type the line under their code.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Button(onClick = onScan, modifier = Modifier.padding(top = 8.dp)) {
                    Labelled(Art.SCAN, "Scan their code")
                }
            }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("subspace:1:...") },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
            OutlinedButton(
                onClick = { vm.addContact(code); code = "" },
                enabled = code.isNotBlank(),
                modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
            ) { Labelled(Art.PLUS, "Add") }
        }
    }
}

/**
 * Who the radios have heard lately, whether or not a meeting has come of it. Somebody heard can be
 * written to only once the two have met, because the meeting is what brings their keys. So a device
 * already on the list gets a Write button, and one that is not says what it is waiting for. The
 * code in an advert is the device's own word: it picks the person whose keys are already here,
 * and mail is sealed to those keys, so a false one can only mislabel the row.
 */
@Composable
private fun HeardNearby(
    heard: List<Heard.Device>,
    contacts: List<Contact>,
    now: Long,
    across: Int,
    onWrite: (Contact) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shown = heard.filter { !it.fades || now - it.at < HEARD_FADE_MS }
    Section(Art.PEOPLE, "Heard nearby", Modifier.padding(top = 16.dp, bottom = 4.dp))
    if (shown.isEmpty()) {
        Text(
            "Nothing heard yet. Another phone appears here as soon as this one hears it, before the two " +
                "have met. Both need the mesh running and Bluetooth on.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        return
    }
    // The same grid as the people above, so a tile is no wider than a person's card.
    shown.chunked(across).forEach { line ->
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            line.forEach { device ->
                HeardCard(device, contacts, now, onWrite, Modifier.weight(1f).fillMaxHeight())
            }
            repeat(across - line.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun HeardCard(
    device: Heard.Device,
    contacts: List<Contact>,
    now: Long,
    onWrite: (Contact) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val known = contacts.firstOrNull { device.shortCode.isNotBlank() && shortOf(it.mailboxId) == device.shortCode }
    val title = known?.name ?: device.name.ifBlank { device.shortCode.ifBlank { "A device not yet linked" } }
    val detail = listOfNotNull(
        device.shortCode.ifBlank { null },
        if (device.isHub) "hub" else null,
        device.via,
        device.state,
        ago(now - device.at),
    ).joinToString(" - ")
    Panel(modifier.padding(vertical = 4.dp), outline = scheme.outlineVariant) {
        Row(
            Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(detail, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                if (known == null) Text(
                    "Not on your list yet. They can be written to once the two of you have met, " +
                        "which swaps keys. Keep both phones close.",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (known != null) TextButton(onClick = { onWrite(known) }) { Labelled(Art.PEN, "Write") }
        }
    }
}

private fun ago(ms: Long): String = when {
    ms < 60_000L -> "just now"
    ms < 3_600_000L -> (ms / 60_000L).toString() + " min ago"
    else -> (ms / 3_600_000L).toString() + " h ago"
}

/** A BLE device not heard for this long has gone, or has a new address. Matches `Heard`. */
private const val HEARD_FADE_MS = 5 * 60_000L
private const val HEARD_TICK_MS = 30_000L

/** The narrowest, in dp, a person's card gets before the Write screen puts fewer to a line. */
private const val PERSON_WIDTH = 300

@Composable
private fun PersonCard(
    contact: Contact,
    chosen: Boolean,
    onPick: () -> Unit,
    onStar: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Panel(
        modifier
            .padding(vertical = 4.dp)
            .semantics { this.selected = chosen }
            .clickable(onClick = onPick),
        outline = if (chosen) scheme.primary else scheme.outlineVariant,
    ) {
        Row(
            Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(contact.mailboxId, contact.name, contact.trusted, contact.isHub)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    contact.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (chosen) scheme.primary else Color.Unspecified,
                )
                Text(
                    shortOf(contact.mailboxId) + (if (contact.isHub) " - hub" else "") + when {
                        contact.clubSigned -> " - registered in person"
                        contact.confirmed -> ""
                        else -> " - met nearby, not confirmed"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            IconToggleButton(
                checked = contact.favourite,
                onCheckedChange = onStar,
                modifier = Modifier.semantics { contentDescription = "Favourite " + contact.name },
            ) {
                Glyph(
                    if (contact.favourite) Art.STARRED else Art.STAR,
                    size = 24.dp,
                    tint = if (contact.favourite) scheme.primary else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** What can be done about whoever is chosen: confirm them if they are not, or forget them. */
@Composable
private fun PersonDetails(contact: Contact, vm: MeshViewModel) {
    Panel(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)) {
            if (contact.toConfirm) {
                Text(
                    "Anyone nearby can use any name. To confirm this is really them, ask " +
                        "them to read out the address on their Me screen and check it " +
                        "against this one:",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    Identity.groupedAddress(contact.mailboxId),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                Text(CONFIRM_TELLS, style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (contact.toConfirm) {
                    OutlinedButton(onClick = { vm.confirmContact(contact) }) {
                        Labelled(Art.TICK, "It matches")
                    }
                    Spacer(Modifier.width(8.dp))
                }
                AskButton("Forget", Art.BIN, forgetQuestion(contact)) { vm.forget(contact) }
            }
        }
    }
}

// ---- noticeboard --------------------------------------------------------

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

@Composable
fun BoardScreen(vm: MeshViewModel, modifier: Modifier = Modifier) {
    val notices by vm.notices.collectAsStateWithLifecycle()
    val added = vm.addedRooms
    val rooms = remember(notices, added) { Rooms.list(notices, added) }
    val open = vm.room
    if (open == null) {
        RoomList(vm, rooms, modifier)
    } else {
        // Spelt as the list spells it, which can differ from what was typed to add it.
        val room = rooms.firstOrNull { Rooms.same(it.name, open) } ?: Rooms.Room(open, 0, null)
        RoomScreen(vm, room, notices, modifier)
    }
}

@Composable
private fun RoomList(vm: MeshViewModel, rooms: List<Rooms.Room>, modifier: Modifier) {
    var name by remember { mutableStateOf("") }

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }
        item {
            Section(Art.BOARD, "Noticeboard", Modifier.padding(top = 16.dp, bottom = 4.dp))
            Text(
                BOARD_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        items(rooms, key = { "room " + Rooms.key(it.name) }) { room ->
            val scheme = MaterialTheme.colorScheme
            Panel(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { vm.room = room.name },
                accent = if (room.unread > 0) scheme.primary else null,
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconDisc(Art.roomIcon(room.label), if (room.unread > 0) scheme.primary else scheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            roomTitle(room, vm.myMailboxId),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (room.unread > 0) scheme.primary else Color.Unspecified,
                        )
                        Text(
                            (if (room.count == 1) "1 notice" else room.count.toString() + " notices") +
                                (room.latest?.let { ", latest " + when_(it) } ?: "") +
                                (if (room.unread > 0) "  -  " + room.unread + " unread" else ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Section(Art.PLUS, "Add a room")
            Text(
                ROOM_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= Rooms.MAX_NAME) name = it },
                label = { Text("Room name") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
            OutlinedButton(
                onClick = { vm.addRoom(name) { if (it) name = "" } },
                enabled = name.isNotBlank(),
                modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
            ) { Labelled(Art.PLUS, "Add room") }
        }
    }
}

@Composable
private fun RoomScreen(vm: MeshViewModel, room: Rooms.Room, notices: List<MeshRecord>, modifier: Modifier) {
    val key = Rooms.key(room.name)
    var search by remember(key) { mutableStateOf("") }
    val shown = remember(notices, key, search) { Rooms.threads(notices, key, search) }
    val text = vm.drafts[key].orEmpty()
    val mine = vm.owns(room.name)
    // What decides it comes in announcements, which arrive alongside notices.
    var refused by remember(room.name) { mutableStateOf<String?>(null) }
    LaunchedEffect(room.name, notices) { refused = vm.whyNotPost(room.name) }

    BackHandler { vm.room = null }

    // Nothing new is collected while the app is in the background, so this only marks what is on show.
    LaunchedEffect(shown) {
        val seen = shown.map { it.record }.filter { it.readAt == null }.map { it.id }
        if (seen.isNotEmpty()) vm.markAllRead(seen)
    }

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Section(Art.roomIcon(room.label), roomTitle(room, vm.myMailboxId), Modifier.weight(1f))
                if (!mine && room.count == 0 && vm.addedRooms.any { Rooms.same(it, room.name) }) {
                    TextButton(onClick = { vm.removeRoom(room.name) }) { Text("Remove room") }
                }
                if (mine) AskButton("Close room", Art.BIN, CLOSE_QUESTION) { vm.closeRoom(room.name) }
                TextButton(onClick = { vm.room = null }) { Labelled(Art.BACK, "All rooms") }
            }
            val why = refused
            if (why != null) {
                Text(
                    why,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= 280) vm.drafts[key] = it },
                    label = { Text("Post in " + room.label) },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                Button(
                    onClick = { vm.postNotice(text.trim(), room.name); vm.drafts.remove(key) },
                    enabled = text.isNotBlank(),
                    modifier = Modifier.padding(vertical = 8.dp),
                ) { Labelled(Art.SEND, "Post") }
            }
            val banned = if (mine) vm.bannedFrom(room.name) else emptyList()
            if (banned.isNotEmpty()) {
                Text(
                    "Banned from this room:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                banned.forEach { id ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(shortOf(id), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { vm.unban(room.name, id) }) { Text("Lift ban") }
                    }
                }
            }
            HorizontalDivider()
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("Search this room") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            )
        }

        if (shown.isEmpty()) {
            item {
                EmptyState(
                    if (search.isBlank()) Art.BOARD else Art.SEARCH,
                    if (search.isBlank()) "Nothing in this room yet." else "Nothing found.",
                )
            }
        }

        items(shown, key = { it.record.id }) { item ->
            val notice = item.record
            val level = if (search.isBlank()) item.level else 0
            val about = (if (notice.verified) "" else "  -  " + Rooms.NOT_VERIFIED) +
                (item.answers(search.isNotBlank())?.let { "  -  $it" } ?: "")
            Panel(
                Modifier
                    .fillMaxWidth()
                    .padding(start = (level * 16).dp, top = 8.dp),
                accent = if (level > 0) MaterialTheme.colorScheme.outline else null,
            ) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
                    Text(
                        (if (level > 0) "↳ " else "") + when_(notice.created) + "  -  " + shortOf(notice.from) + about,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(item.post.text, style = MaterialTheme.typography.bodyMedium)
                    Row {
                        if (item.canReply) TextButton(onClick = { vm.startAnswer(notice) }) { Labelled(Art.REPLY, "Reply") }
                        if (notice.from != vm.myMailboxId) {
                            BlockButton(notice.verified) { vm.block(notice.from) }
                            if (mine) AskButton("Ban", Art.BLOCK, BAN_QUESTION) { vm.ban(room.name, notice.from) }
                        }
                        AskButton("Delete", Art.BIN, DELETE_NOTICE) { vm.delete(notice.id) }
                    }
                }
            }
        }
    }
}

/** For a message or a notice. Only its buttons close it, so a stray tap cannot lose what was typed. */
@Composable
fun ReplyDialog(vm: MeshViewModel) {
    val to = vm.answering ?: return
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val notice = to.kind == MeshRecord.KIND_NOTICE
    val limit = if (notice) 280 else 1_000
    val said = if (notice) Rooms.read(to).text else to.text.orEmpty()
    val who = contacts.firstOrNull { it.mailboxId == to.from }?.name?.takeIf { !notice } ?: shortOf(to.from)
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Reply to $who", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column {
                Text(
                    Rooms.snippet(said),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = vm.answer,
                    onValueChange = { if (it.length <= limit) vm.answer = it },
                    label = { Text(if (notice) "Public reply" else "Private reply") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.sendAnswer() }, enabled = vm.answer.isNotBlank() && !vm.answerSending) {
                Text(if (notice) "Post" else "Send")
            }
        },
        dismissButton = { TextButton(onClick = { vm.startAnswer(null) }) { Text("Cancel") } },
    )
}

// ---- me and the device ---------------------------------------------------

@Composable
fun MeScreen(
    vm: MeshViewModel,
    modifier: Modifier = Modifier,
    onStart: (Context) -> Unit,
    onStop: (Context) -> Unit,
    onHotspot: (Context, Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onBatterySettings: () -> Unit,
    locationWanted: Boolean = false,
    onRequestLocation: () -> Unit = {},
) {
    val context = LocalContext.current
    val running by MeshState.running.collectAsStateWithLifecycle()
    val log by MeshState.log.collectAsStateWithLifecycle()
    val hotspot by MeshState.hotspot.collectAsStateWithLifecycle()
    val held by vm.held.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val blocked by vm.blocked.collectAsStateWithLifecycle()

    var hub by remember { mutableStateOf(vm.isHub) }
    var btLink by remember { mutableStateOf(vm.bluetoothLink) }
    var autoUpdate by remember { mutableStateOf(vm.autoUpdate) }

    val code = remember(vm.displayName) { vm.contactCode() }
    val qr = remember(code) { Qr.bitmap(code, 560) }

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }

        item {
            Panel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                        Logo(40.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            vm.myShortCode,
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        "Your mailbox code. Read it out, or let someone scan this.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Full address, for someone confirming you:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        Identity.groupedAddress(vm.myMailboxId),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    qr?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = "Mailbox QR code",
                            modifier = Modifier
                                .padding(vertical = 12.dp)
                                .size(220.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(androidx.compose.ui.graphics.Color.White),
                        )
                    }
                    Text(
                        code,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            NameBox(vm, running)
        }

        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Section(Art.HUB, "Hub mode")
                    Text(
                        "For a phone left on a charger: keeps every mailbox in range and serves the Wi-Fi noticeboard, " +
                            "which also hands out the app itself. Restart the mesh below after changing this.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = hub,
                    onCheckedChange = {
                        hub = it
                        vm.isHub = it
                    },
                )
            }
            if (hub) {
                Text(
                    "Battery safety: cap charging at 80% or use a timer plug. A phone held at 100% " +
                        "for weeks can swell.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            } else {
                HomeHub(vm, contacts.filter { c -> c.isHub && blocked.none { it.mailboxId == c.mailboxId } })
                Copies(vm)
                Carrying(vm)
            }
        }

        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Section(Art.BLUETOOTH, "Answer a PC hub")
                    Text(
                        if (vm.hasNearby) {
                            "Lets a PC or mini-PC hub find this phone over Bluetooth, with no pairing. " +
                                "Phone-to-phone does not need it — a PC cannot be seen any other way."
                        } else {
                            "Lets a PC hub find this device over Bluetooth, with no pairing. This device " +
                                "has no Google Play services, so Bluetooth is the only radio it has — it " +
                                "calls other phones itself, but nothing can call it with this off."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = btLink,
                    onCheckedChange = {
                        btLink = it
                        vm.bluetoothLink = it
                    },
                )
            }
            Text(
                "The PC does the calling; this phone only waits, so it costs very little battery. " +
                    "Restart the mesh below after changing this.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Section(Art.DOWNLOAD, "Update by itself")
                    Text(
                        About.AUTO_UPDATE_NOTE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoUpdate,
                    onCheckedChange = {
                        autoUpdate = it
                        vm.autoUpdate = it
                    },
                )
            }
        }

        // Only on the old devices that genuinely cannot scan without it, and never at first run:
        // see MainActivity.locationNeeded. Everywhere else this is not even asked.
        if (locationWanted) {
            item {
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                Section(Art.SEARCH, "Finding other devices")
                Text(
                    "Finding other devices means scanning, and Android 12 and older count a " +
                        "Bluetooth scan as working out where you are. So the scan finds nothing " +
                        "here until the location permission is granted, with location switched " +
                        "on in Android's settings. Newer Android needs none of this.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "Nothing here asks where this device is, and no position is measured, stored " +
                        "or sent. Without it the mesh still runs: a PC hub can collect from this " +
                        "device and it still answers anyone who calls it. It just cannot find " +
                        "anybody by itself.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
                OutlinedButton(
                    onClick = onRequestLocation,
                    modifier = Modifier.padding(top = 8.dp),
                ) { Labelled(Art.SEARCH, "Allow scanning") }
            }
        }

        item {
            Row(
                Modifier.padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (running) {
                    Button(onClick = { onStop(context) }) { Labelled(Art.STOP, "Stop mesh") }
                } else {
                    Button(onClick = { onStart(context) }) { Labelled(Art.PLAY, "Start mesh") }
                }
                OutlinedButton(onClick = onRequestPermissions) { Text("Permissions") }
            }
            Text(
                "Holding " + held + " records",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { vm.sweep() }) { Text("Clear expired") }
                OutlinedButton(onClick = { vm.republishKey() }) { Text("Republish key") }
            }
            OutlinedButton(
                onClick = onBatterySettings,
                modifier = Modifier.padding(top = 8.dp),
            ) { Labelled(Art.BATTERY, "Battery settings") }
            Text(
                "Set battery use to unrestricted, or Android will eventually stop the service. " +
                    "Samsung and Xiaomi need this doing in their own battery screens too.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (hub) {
            item {
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                Section(Art.WIFI, "Wi-Fi page for people without the app")
                val info = hotspot
                if (info == null) {
                    Text(
                        "Starts a local Wi-Fi network with no internet. Android picks a random name and password, so show the QR code to visitors.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = { onHotspot(context, true) },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Labelled(Art.WIFI, "Start hotspot") }
                } else {
                    val wifiQr = remember(info) { Qr.bitmap(Qr.wifiPayload(info.ssid, info.password), 560) }
                    wifiQr?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = "Wi-Fi join code",
                            modifier = Modifier
                                .padding(vertical = 12.dp)
                                .size(220.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(androidx.compose.ui.graphics.Color.White),
                        )
                    }
                    Text("Network: " + info.ssid, fontFamily = FontFamily.Monospace)
                    Text("Password: " + info.password, fontFamily = FontFamily.Monospace)
                    Text("Then open: " + info.url, fontFamily = FontFamily.Monospace)
                    OutlinedButton(
                        onClick = { onHotspot(context, false) },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Stop hotspot") }
                }
            }
        }

        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Section(Art.BLOCK, "Blocked")
            Text(
                if (blocked.isEmpty()) "Nobody is blocked." else BLOCKED_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        items(blocked, key = { it.mailboxId }) { person ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(person.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        shortOf(person.mailboxId) + " - blocked " + when_(person.at),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = { vm.unblock(person) }) { Text("Unblock") }
            }
        }

        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Section(Art.LOG, "Activity log")
            Text(
                "What the radio has been doing. This is the thing to read during a field test.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        items(log) { line ->
            Text(
                line,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(vertical = 1.dp),
            )
        }

        item { Spacer(Modifier.height(32.dp)) }
    }
}

/** Saved by a button, not as it is typed: half a name must not go out to everyone. */
@Composable
private fun NameBox(vm: MeshViewModel, running: Boolean) {
    var asking by remember { mutableStateOf(false) }
    val changed = vm.nameChanged
    OutlinedTextField(
        value = vm.nameDraft,
        onValueChange = { vm.nameDraft = it.take(Mailbox.MAX_NAME) },
        label = { Text("Name others see") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (changed) asking = true else defaultKeyboardAction(ImeAction.Done) }),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        when {
            changed -> NAME_UNSAVED
            vm.displayName.isBlank() -> NAME_NONE
            else -> NAME_SAVED
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (changed || vm.displayName.isBlank()) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    if (changed) {
        Button(onClick = { asking = true }, modifier = Modifier.padding(top = 8.dp)) {
            Labelled(Art.TICK, "Save name")
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            icon = { Glyph(Art.PERSON, size = 28.dp) },
            text = { Text(if (running) NAME_RESTARTS else NAME_QUESTION) },
            confirmButton = {
                TextButton(onClick = { asking = false; vm.saveName() }) { Text("Save name") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HomeHub(vm: MeshViewModel, hubs: List<Contact>) {
    Section(Art.HOME, "Home hub", Modifier.padding(top = 16.dp))
    Text(
        HOME_HUB_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // A hub chosen earlier is always listed, so that it can be seen and unchosen.
    val choices = hubs.filter { it.trusted || it.mailboxId == vm.homeHub }
    (listOf(null) + choices).forEach { hub ->
        val id = hub?.mailboxId.orEmpty()
        Text(
            (if (vm.homeHub == id) "●  " else "○  ") + (hub?.name ?: "None"),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { vm.chooseHomeHub(id) }
                .padding(vertical = 8.dp),
        )
    }
    if (hubs.any { !it.trusted }) {
        Text(
            HOME_HUB_CONFIRM,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun Copies(vm: MeshViewModel) {
    Section(Art.COPY, "Copies of each message", Modifier.padding(top = 16.dp))
    Text(
        COPIES_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Mailbox.COPY_CHOICES.forEach { n ->
        Text(
            (if (vm.copies == n) "●  " else "○  ") + n + (if (n == Mailbox.SHARES) " (normal)" else ""),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { vm.chooseCopies(n) }
                .padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun Carrying(vm: MeshViewModel) {
    Section(Art.HOPS, "Carrying for other people", Modifier.padding(top = 16.dp))
    Text(
        CARRY_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Mailbox.CARRY_CHOICES.forEach { n ->
        Text(
            (if (vm.courierDays == n) "●  " else "○  ") + carryLabel(n) +
                (if (n == Mailbox.CARRY_DAYS) " (normal)" else ""),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { vm.chooseCourierDays(n) }
                .padding(vertical = 8.dp),
        )
    }
}

private fun carryLabel(days: Int): String = if (days <= 0) "Until it expires" else days.toString() + " days"

// ---- about --------------------------------------------------------------

/** Drawn over the tabs rather than instead of them, so that a half-written message is still there after. */
@Composable
fun AboutScreen(vm: MeshViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val newer by MeshState.newer.collectAsStateWithLifecycle()
    val updateStatus by vm.updateStatus.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus() } // or the keyboard stays up over it
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            TextButton(onClick = onBack) { Labelled(Art.BACK, "Back") }
            LazyColumn {
                item {
                    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Logo(40.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(About.TITLE, style = MaterialTheme.typography.headlineSmall)
                    }
                }
                items(About.PARTS) { part ->
                    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Section(part.icon, part.title)
                            Text(
                                part.text,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
                item {
                    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Section(Art.BLUETOOTH, About.PASS_ON_TITLE)
                            Text(
                                About.PASS_ON_NOTE,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                            Text(
                                About.PASS_ON_HUB,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                            Button(onClick = { vm.passOn() }, enabled = !vm.passingOn) {
                                Labelled(Art.BLUETOOTH, About.PASS_ON)
                            }
                            if (vm.passOnStatus.isNotEmpty()) Text(
                                vm.passOnStatus,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
                item {
                    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Section(Art.SHARE, About.SHARE_TITLE)
                            Text(
                                About.SHARE_NOTE,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                            Button(onClick = { shareLink(context) }) { Labelled(Art.SHARE, About.SHARE) }
                        }
                    }
                }
                item {
                    Panel(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Section(Art.DOWNLOAD, About.UPDATE_TITLE)
                            Text(
                                About.UPDATE_NOTE_PHONE,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                            Button(onClick = { vm.update() }, enabled = !vm.updating) {
                                Labelled(Art.DOWNLOAD, About.UPDATE)
                            }
                            if (updateStatus.isNotEmpty()) Text(
                                updateStatus,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                            // Learnt from a peer's hello, not from the internet: the ways of acting
                            // on it that need no internet are the ones that matter here.
                            if (newer > 0) {
                                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                                Section(Art.DOWNLOAD, About.NEWER_TITLE)
                                Text(
                                    About.newerSeen(newer) + " " + About.NEWER_PHONE,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Android's own share list: texts, email and whatever else is on the phone. */
private fun shareLink(context: Context) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, About.SHARE_TITLE)
        .putExtra(Intent.EXTRA_TEXT, About.SHARE_TEXT)
    context.startActivity(Intent.createChooser(send, About.SHARE_TITLE))
}

// ---- shared bits --------------------------------------------------------

@Composable
private fun StatusStrip(vm: MeshViewModel) {
    val running by MeshState.running.collectAsStateWithLifecycle()
    val status by MeshState.status.collectAsStateWithLifecycle()
    val peers by MeshState.peers.collectAsStateWithLifecycle()
    val newer by MeshState.newer.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(MaterialTheme.shapes.large),
        ) {
            Scene(running, vm.isHub, peers, Modifier.matchParentSize())
            // Over the picture, which is dark whatever the theme, so these colours do not follow it.
            Row(
                Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Logo(
                    40.dp,
                    Modifier
                        .pointerInput(vm) { detectTapGestures(onDoubleTap = { vm.about = true }) },
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        "Subspace",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFF2FFF8),
                    )
                    Text(
                        (if (running) "●  " else "○  ") + (if (vm.isHub) "Hub " else "Personal ") + vm.myShortCode,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (running) Color(0xFF7FE0B0) else Color(0xFF9FB3AA),
                    )
                    // Always a line, so that the picture does not change height as phones come and go.
                    Text(
                        if (peers > 0) peers.toString() + " linked" else " ",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFF2FFF8),
                    )
                }
            }
            // Small and plain, down on the rooftops. A finger gets 48dp, more than is drawn.
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .clip(MaterialTheme.shapes.large)
                    .clickable(role = Role.Button) { vm.about = true }
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .padding(end = 12.dp, bottom = 5.dp),
                contentAlignment = Alignment.BottomEnd,
            ) {
                Text(
                    About.BUTTON,
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(Art.SNOW).copy(alpha = .7f),
                )
            }
        }
        Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )
        // A build heard from somebody nearby. Quiet, and only here and on About: nobody grid down
        // wants a dialog about software, but nor should they find out months later that they were
        // the last one on an old version.
        if (newer > 0) Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable { vm.about = true }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(Art.DOWNLOAD, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                About.newerSeen(newer) + " Tap to update.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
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
private const val CARRY_NOTE =
    "How long this phone holds mail it is only carrying for other people, before letting it go. " +
        "Shorter keeps the phone emptier and leaves less behind if it is lost; longer gives a " +
        "message more chances to reach a hub. Your own messages and mail sent to you are not " +
        "touched, and nor is the noticeboard. A hub keeps everything until it expires."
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

@Composable
private fun BlockButton(verified: Boolean, onBlock: () -> Unit) =
    AskButton("Block", Art.BLOCK, if (verified) BLOCK_QUESTION else BLOCK_QUESTION + BLOCK_UNPROVEN, onBlock)

/** Asks first: a slip of the thumb must not lose a message that exists nowhere else. */
@Composable
private fun AskButton(label: String, icon: Art.Icon, question: String, onYes: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    TextButton(onClick = { asking = true }) { Labelled(icon, label) }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            icon = { Glyph(icon, size = 28.dp) },
            text = { Text(question) },
            confirmButton = {
                TextButton(onClick = { asking = false; onYes() }) { Text(label) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun Toggle(icon: Art.Icon, label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick) { Labelled(icon, label) }
    } else {
        OutlinedButton(onClick = onClick) { Labelled(icon, label) }
    }
}

/** A card with an edge, and a stripe down it for what is new. */
@Composable
private fun Panel(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    outline: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, outline),
    ) {
        if (accent == null) {
            content()
        } else {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(
                    Modifier
                        .padding(vertical = 14.dp)
                        .fillMaxHeight()
                        .width(4.dp)
                        .background(accent, RoundedCornerShape(2.dp)),
                )
                Column(Modifier.weight(1f), content = content)
            }
        }
    }
}

/** Short code for display. Never the raw value: it came off the air, and could say anything. */
private fun shortOf(mailboxId: String): String =
    runCatching { Identity.shortCodeFor(mailboxId) }.getOrDefault("unknown")
