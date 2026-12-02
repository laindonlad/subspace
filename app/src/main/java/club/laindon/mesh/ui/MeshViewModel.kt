package club.laindon.mesh.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import club.laindon.mesh.MeshApp
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.data.Blocked
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.service.MeshService
import club.laindon.mesh.service.MeshState
import club.laindon.mesh.transport.Heard
import club.laindon.mesh.transport.NearbyTransport
import club.laindon.mesh.update.Updater
import club.laindon.mesh.update.Updates
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MeshViewModel(app: Application) : AndroidViewModel(app) {

    private val mailbox = (app as MeshApp).mailbox
    private val prefs = Prefs(app)

    /**
     * False where there is no Google Play services and so no Nearby: an Amazon Fire tablet, a
     * de-Googled ROM. Such a device reaches other phones over Bluetooth LE alone, which changes
     * what the Bluetooth setting means, so the wording has to change with it.
     */
    val hasNearby: Boolean = NearbyTransport.isAvailable(app)

    init {
        // The service puts this up as peers arrive. Seeded here as well, because a build heard
        // yesterday is remembered in the settings and the mesh may be stopped right now.
        MeshState.setNewer(mailbox.newerVersion)
    }

    val myShortCode: String = mailbox.me.shortCode
    val myMailboxId: String = mailbox.mailboxId

    val inbox: StateFlow<List<MeshRecord>> =
        mailbox.inbox().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val outbox: StateFlow<List<MeshRecord>> =
        mailbox.outbox().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val notices: StateFlow<List<MeshRecord>> =
        mailbox.notices().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val contacts: StateFlow<List<Contact>> =
        mailbox.contactList().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Those to offer on the Write screen. [contacts] is everyone, for putting names to mail. */
    val people: StateFlow<List<Contact>> =
        mailbox.people().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val blocked: StateFlow<List<Blocked>> =
        mailbox.blocked().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val held: StateFlow<Int> =
        mailbox.heldCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast

    var isHub: Boolean
        get() = prefs.isHub
        set(value) {
            prefs.isHub = value
        }

    /**
     * Whether this phone answers a PC hub over Bluetooth. Nearby Connections cannot see a PC at
     * all, so without this a Windows or N100 hub is invisible to this handset.
     */
    var bluetoothLink: Boolean
        get() = prefs.bluetoothLink
        set(value) {
            prefs.bluetoothLink = value
        }

    /** The name in use. [nameDraft] is what is in the box, which nobody sees until it is saved. */
    var displayName by mutableStateOf(prefs.displayName)
        private set

    var nameDraft by mutableStateOf(prefs.displayName)

    val nameChanged: Boolean get() = Mailbox.cleanName(nameDraft) != displayName

    fun saveName() = viewModelScope.launch {
        displayName = mailbox.setName(nameDraft)
        nameDraft = displayName
        if (MeshState.running.value) {
            // Refused only if the app is no longer in front, in which case say what is left to do.
            runCatching { MeshService.restart(getApplication()) }
                .onSuccess { _toast.value = "Name saved. Restarting the mesh." }
                .onFailure { _toast.value = "Name saved. Stop and start the mesh to use it." }
        } else {
            _toast.value = "Name saved. It goes out when the mesh is started."
        }
    }

    val serviceWanted: Boolean get() = prefs.serviceEnabled

    /** The About screen is up. */
    var about by mutableStateOf(false)

    private val updater = Updater(app)

    var updating by mutableStateOf(false)
        private set

    /** Shared with AutoUpdate, which may have got there first. */
    val updateStatus: StateFlow<String> = MeshState.updateNote

    /** Whether a newer version heard of from a peer is fetched and installed by itself. */
    var autoUpdate: Boolean
        get() = prefs.autoUpdate
        set(value) {
            prefs.autoUpdate = value
        }

    fun update() {
        if (updating) return
        updating = true
        viewModelScope.launch {
            try {
                // Waits if AutoUpdate is fetching, and then uses what it fetched.
                Updater.lock.withLock {
                    val download = Updater.ready?.takeIf { it.apk.exists() } ?: withContext(Dispatchers.IO) {
                        updater.fetch { MeshState.setUpdateNote(it) }
                    }
                    if (download != null) withContext(Dispatchers.IO) { updater.install(download) }
                }
            } catch (e: Exception) {
                MeshLog.w("MeshViewModel", "update failed", e)
                Updater.ready = null
                MeshState.setUpdateNote(Updates.reason(e))
            } finally {
                updating = false
            }
        }
    }

    private val sender = AppSender(app)

    var passingOn by mutableStateOf(false)
        private set

    var passOnStatus by mutableStateOf("")
        private set

    /**
     * Hand the app itself to whoever is standing next to you. The copy takes a moment, so say so
     * before Android's share list comes up over the top of it.
     */
    fun passOn() {
        if (passingOn) return
        passingOn = true
        passOnStatus = "Getting the app ready..."
        viewModelScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { sender.prepare() }
                passOnStatus = "Ready: " + apk.length() / 1_048_576 + " MB. Choose Bluetooth, or " +
                    "Quick Share if both phones have it."
                sender.send(apk)
            } catch (e: Exception) {
                MeshLog.w("MeshViewModel", "passing the app on failed", e)
                passOnStatus = e.message ?: "The app could not be sent."
            } finally {
                passingOn = false
            }
        }
    }

    fun contactCode(): String = mailbox.me.contactString(displayName.ifBlank { myShortCode })

    fun send(to: Contact, text: String) = viewModelScope.launch {
        mailbox.compose(to, text)
            .onSuccess { _toast.value = "Queued for " + to.name + ". It goes at the next meeting." }
            .onFailure { _toast.value = it.message ?: "Could not queue that message" }
    }

    /** The message or notice being answered, or null. */
    var answering by mutableStateOf<MeshRecord?>(null)
        private set

    var answer by mutableStateOf("")

    var answerSending by mutableStateOf(false)
        private set

    /** Null puts it away. What was typed is kept only until something else is answered. */
    fun startAnswer(record: MeshRecord?) {
        if (record != null) {
            if (record.id != lastAnswered) answer = ""
            lastAnswered = record.id
            if (record.readAt == null) markRead(record.id)
        }
        answering = record
    }

    private var lastAnswered = ""

    fun sendAnswer() {
        val to = answering ?: return
        val text = answer.trim()
        if (text.isEmpty() || answerSending) return
        answerSending = true // off until it is stored, or a double tap sends it twice
        viewModelScope.launch {
            val sent = if (to.kind == MeshRecord.KIND_NOTICE) {
                runCatching { mailbox.postNotice(text, Rooms.read(to).room, re = to.id) }
            } else {
                mailbox.reply(to, text)
            }
            sent.onSuccess {
                answer = ""
                answering = null
                _toast.value = if (to.kind == MeshRecord.KIND_NOTICE) "Reply posted"
                    else "Reply queued. It goes at the next meeting."
            }.onFailure { _toast.value = it.message ?: "Could not send that reply" }
            answerSending = false
        }
    }

    fun postNotice(text: String, room: String) = viewModelScope.launch {
        runCatching { mailbox.postNotice(text, room) }
            .onSuccess { _toast.value = "Posted in " + Rooms.label(room) }
            .onFailure { _toast.value = it.message ?: "Could not post that" }
    }

    /** The room being read, or null for the list. Here, so that changing tabs does not lose it. */
    var room by mutableStateOf<String?>(null)

    /** A half-written notice stays with its own room. */
    val drafts = mutableStateMapOf<String, String>()

    var addedRooms by mutableStateOf(mailbox.addedRooms)
        private set

    /** Makes it, this person's own, and opens it. [done] is told whether it was made. */
    fun addRoom(name: String, done: (Boolean) -> Unit = {}) = viewModelScope.launch {
        mailbox.addRoom(name)
            .onSuccess {
                addedRooms = mailbox.addedRooms
                room = it
            }
            .onFailure { _toast.value = it.message ?: "Could not add that room" }
            .let { done(it.isSuccess) }
    }

    fun removeRoom(name: String) {
        mailbox.removeRoom(name)
        addedRooms = mailbox.addedRooms
        room = null
    }

    fun owns(room: String): Boolean = mailbox.owns(room)

    fun bannedFrom(room: String): List<String> = mailbox.bannedFrom(room)

    /** Why this phone may not post in [room], or null if it may. */
    suspend fun whyNotPost(room: String): String? = runCatching { mailbox.cannotPost(room) }.getOrNull()

    fun ban(room: String, who: String) = viewModelScope.launch {
        mailbox.banFromRoom(room, who)
            .onSuccess { _toast.value = "Banned from " + Rooms.label(room) }
            .onFailure { _toast.value = it.message ?: "Could not ban them" }
    }

    fun unban(room: String, who: String) = viewModelScope.launch {
        mailbox.unbanFromRoom(room, who)
        _toast.value = "Ban lifted"
    }

    fun closeRoom(room: String) = viewModelScope.launch {
        mailbox.closeRoom(room)
            .onSuccess {
                addedRooms = mailbox.addedRooms
                this@MeshViewModel.room = null
                _toast.value = "Closed " + Rooms.label(room)
            }
            .onFailure { _toast.value = it.message ?: "Could not close it" }
    }

    fun addContact(code: String) = viewModelScope.launch {
        mailbox.addContactFromString(code, confirmed = true)
            .onSuccess { _toast.value = "Added " + it.name }
            .onFailure { _toast.value = it.message ?: "That code did not parse" }
    }

    fun confirmContact(contact: Contact) = viewModelScope.launch {
        mailbox.confirmContact(contact.mailboxId)
        _toast.value = "Confirmed " + contact.name
    }

    fun favourite(contact: Contact, on: Boolean) = viewModelScope.launch {
        mailbox.setFavourite(contact.mailboxId, on)
    }

    fun forget(contact: Contact) = viewModelScope.launch {
        mailbox.forgetContact(contact.mailboxId)
        _toast.value = "Forgot " + contact.name + ", " + Identity.shortCodeFor(contact.mailboxId)
    }

    /** Devices the radios have heard lately, met or not. See [Heard]. */
    val heard: StateFlow<List<Heard.Device>> = Heard.devices

    val running: StateFlow<Boolean> = MeshState.running

    /** Call everyone in range now: the meeting is what swaps keys, so it makes them writable. */
    fun meetNow() {
        MeshService.wake(getApplication())
        _toast.value = "Calling everyone in range. Anyone met appears on the list above."
    }

    fun forgetMetNearby() = viewModelScope.launch {
        val n = mailbox.forgetMetNearby()
        _toast.value = if (n == 1) "Took 1 person off the list." else "Took $n people off the list."
    }

    fun markRead(id: String) = viewModelScope.launch { mailbox.markRead(id) }

    fun markAllRead(ids: List<String>) = viewModelScope.launch { mailbox.markAllRead(ids) }

    fun delete(id: String) = viewModelScope.launch {
        mailbox.delete(id)
        _toast.value = "Deleted"
    }

    fun block(mailboxId: String) = viewModelScope.launch {
        mailbox.block(mailboxId)
        _toast.value = "Blocked"
    }

    fun unblock(person: Blocked) = viewModelScope.launch {
        mailbox.unblock(person.mailboxId)
        _toast.value = "Unblocked " + person.name
    }

    fun republishKey() = viewModelScope.launch {
        mailbox.announce()
        _toast.value = "Key announcement is up to date"
    }

    var homeHub by mutableStateOf(mailbox.homeHub)
        private set

    fun chooseHomeHub(hub: String) = viewModelScope.launch {
        mailbox.setHomeHub(hub)
        homeHub = mailbox.homeHub
        _toast.value = if (hub.isBlank()) "No home hub" else "Home hub set"
    }

    var copies by mutableStateOf(mailbox.copies)
        private set

    fun chooseCopies(n: Int) {
        mailbox.copies = n
        copies = mailbox.copies
        _toast.value = "New messages start with " + copies + " copies"
    }

    var courierDays by mutableStateOf(mailbox.courierDays)
        private set

    fun chooseCourierDays(n: Int) {
        mailbox.courierDays = n
        courierDays = mailbox.courierDays
        _toast.value = if (n <= 0) {
            "Other people's mail is kept until it expires"
        } else {
            "Other people's mail is let go after " + n + " days"
        }
    }

    fun sweep() = viewModelScope.launch {
        val n = mailbox.sweep()
        _toast.value = if (n == 0) "Nothing to clear" else "Cleared " + n + " records"
    }

    fun say(text: String) {
        _toast.value = text
    }

    fun clearToast() {
        _toast.value = null
    }
}
