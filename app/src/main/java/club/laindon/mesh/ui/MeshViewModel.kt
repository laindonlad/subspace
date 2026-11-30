package club.laindon.mesh.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import club.laindon.mesh.MeshApp
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.MeshRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MeshViewModel(app: Application) : AndroidViewModel(app) {

    private val mailbox = (app as MeshApp).mailbox
    private val prefs = Prefs(app)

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

    var displayName: String
        get() = prefs.displayName
        set(value) {
            prefs.displayName = value
        }

    val serviceWanted: Boolean get() = prefs.serviceEnabled

    fun contactCode(): String = mailbox.me.contactString(displayName.ifBlank { myShortCode })

    fun send(to: Contact, text: String) = viewModelScope.launch {
        mailbox.compose(to, text)
            .onSuccess { _toast.value = "Queued for " + to.name + ". It goes at the next meeting." }
            .onFailure { _toast.value = it.message ?: "Could not queue that message" }
    }

    fun postNotice(text: String) = viewModelScope.launch {
        mailbox.postNotice(text)
        _toast.value = "Posted to the board"
    }

    fun addContact(code: String) = viewModelScope.launch {
        mailbox.addContactFromString(code)
            .onSuccess { _toast.value = "Added " + it.name }
            .onFailure { _toast.value = it.message ?: "That code did not parse" }
    }

    fun markRead(id: String) = viewModelScope.launch { mailbox.markRead(id) }

    fun republishKey() = viewModelScope.launch {
        mailbox.publishKeyReg()
        _toast.value = "Key announcement refreshed"
    }

    fun sweep() = viewModelScope.launch {
        val n = mailbox.sweep()
        _toast.value = if (n == 0) "Nothing to clear" else "Cleared " + n + " records"
    }

    fun clearToast() {
        _toast.value = null
    }
}
