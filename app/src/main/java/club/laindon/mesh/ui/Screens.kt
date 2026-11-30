package club.laindon.mesh.ui

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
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

    val names = contacts.associate { it.mailboxId to it.name }
    val shown = if (showSent) outbox else inbox

    Column(modifier.padding(horizontal = 16.dp)) {
        StatusStrip(vm)

        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("Received (" + inbox.size + ")", !showSent) { showSent = false }
            Toggle("Sent (" + outbox.size + ")", showSent) { showSent = true }
        }

        if (shown.isEmpty()) {
            Text(
                if (showSent) "Nothing sent yet." else "No post yet. Mail arrives when this phone meets a hub or another phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        LazyColumn {
            items(shown, key = { it.id }) { record ->
                MessageCard(
                    record = record,
                    who = names[if (showSent) record.to else record.from]
                        ?: shortOf(if (showSent) record.to else record.from),
                    outgoing = showSent,
                    onOpen = { vm.markRead(record.id) },
                )
            }
        }
    }
}

@Composable
private fun MessageCard(
    record: MeshRecord,
    who: String,
    outgoing: Boolean,
    onOpen: () -> Unit,
) {
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable(onClick = onOpen),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (outgoing) "To " else "From ") + who,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    when_(record.created),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                record.text ?: "Encrypted - this device cannot read it",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            val state = buildList {
                if (outgoing) {
                    add(if (record.deliveredAt != null) "delivered" else "in transit")
                } else if (!record.verified) {
                    add("sender not verified")
                }
                if (record.courier) add("carried for someone else")
            }
            if (state.isNotEmpty()) {
                Text(
                    state.joinToString(" / "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---- write --------------------------------------------------------------

@Composable
fun WriteScreen(vm: MeshViewModel, modifier: Modifier = Modifier) {
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<Contact?>(null) }
    var text by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }

        item {
            Text(
                "To",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
        }

        if (contacts.isEmpty()) {
            item {
                Text(
                    "No contacts yet. Add someone with their code below, or let the mesh find them: " +
                        "every phone you meet announces its key.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        items(contacts, key = { it.mailboxId }) { contact ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { selected = contact }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selected?.mailboxId == contact.mailboxId) "●" else "○",
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.size(12.dp))
                Column {
                    Text(contact.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        shortOf(contact.mailboxId) + (if (contact.clubSigned) " - registered at the club" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
            ) { Text("Queue message") }
        }

        item {
            HorizontalDivider(Modifier.padding(vertical = 20.dp))
            Text("Add a contact by code", style = MaterialTheme.typography.titleSmall)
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
            ) { Text("Add") }
        }
    }
}

// ---- noticeboard --------------------------------------------------------

@Composable
fun BoardScreen(vm: MeshViewModel, modifier: Modifier = Modifier) {
    val notices by vm.notices.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf("") }

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }
        item {
            Text(
                "Noticeboard",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
            Text(
                "Public and signed, readable by everyone on the mesh. This is where needs, supplies and roll-call notices go.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 280) text = it },
                label = { Text("Post a notice") },
                minLines = 2,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
            Button(
                onClick = { vm.postNotice(text.trim()); text = "" },
                enabled = text.isNotBlank(),
                modifier = Modifier.padding(vertical = 8.dp),
            ) { Text("Post") }
            HorizontalDivider(Modifier.padding(bottom = 8.dp))
        }

        if (notices.isEmpty()) {
            item {
                Text(
                    "The board is empty.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        items(notices, key = { it.id }) { notice ->
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(
                    when_(notice.created) + "  -  " + shortOf(notice.from),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    notice.text ?: String(notice.body, Charsets.UTF_8),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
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
) {
    val context = LocalContext.current
    val running by MeshState.running.collectAsStateWithLifecycle()
    val log by MeshState.log.collectAsStateWithLifecycle()
    val hotspot by MeshState.hotspot.collectAsStateWithLifecycle()
    val held by vm.held.collectAsStateWithLifecycle()

    var name by remember { mutableStateOf(vm.displayName) }
    var hub by remember { mutableStateOf(vm.isHub) }
    var btLink by remember { mutableStateOf(vm.bluetoothLink) }

    val code = remember(name) { vm.contactCode() }
    val qr = remember(code) { Qr.bitmap(code, 560) }

    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item { StatusStrip(vm) }

        item {
            Text(
                vm.myShortCode,
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(top = 12.dp),
            )
            Text(
                "Your mailbox code. Read it out, or let someone scan this.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it.take(24)
                    vm.displayName = name
                },
                label = { Text("Name others see") },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Changing this takes effect at the next service restart.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    Text("Hub mode", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "For a phone left on a charger: keeps every mailbox in range and serves the Wi-Fi noticeboard.",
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
                    Text("Answer a PC hub", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Lets a PC or mini-PC hub reach this phone over Bluetooth. Phone-to-phone " +
                            "does not need it — a PC cannot be seen any other way.",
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
            if (btLink) {
                Text(
                    "Pair this phone with the hub PC once, in Bluetooth settings. The PC does the " +
                        "calling; this phone only waits, so it costs very little battery. " +
                        "Restart the mesh below for the change to take effect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        item {
            Row(
                Modifier.padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (running) {
                    Button(onClick = { onStop(context) }) { Text("Stop mesh") }
                } else {
                    Button(onClick = { onStart(context) }) { Text("Start mesh") }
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
            ) { Text("Battery settings") }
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
                Text("Wi-Fi page for people without the app", style = MaterialTheme.typography.titleSmall)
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
                    ) { Text("Start hotspot") }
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
            Text("Activity log", style = MaterialTheme.typography.titleSmall)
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

// ---- shared bits --------------------------------------------------------

@Composable
private fun StatusStrip(vm: MeshViewModel) {
    val running by MeshState.running.collectAsStateWithLifecycle()
    val status by MeshState.status.collectAsStateWithLifecycle()
    val peers by MeshState.peers.collectAsStateWithLifecycle()

    Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (running) "●" else "○",
                    color = if (running) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    (if (vm.isHub) "Hub " else "Personal ") + vm.myShortCode,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (peers > 0) {
                    Text(
                        peers.toString() + " linked",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Toggle(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick) { Text(label) }
    }
}

/** Short code for display. Addresses like "broadcast" are not hex, so fall back to the raw value. */
private fun shortOf(mailboxId: String): String =
    runCatching { Identity.shortCodeFor(mailboxId) }.getOrDefault(mailboxId)
