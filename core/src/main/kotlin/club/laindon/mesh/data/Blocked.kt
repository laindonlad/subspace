package club.laindon.mesh.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Someone the owner of this device does not want to hear from. Kept by address rather than on the
 * contact, because a sender need not be a contact. Told to nobody but the owner's confirmed
 * hubs, sealed, so that they can drop the mail early.
 */
@Entity(tableName = "blocked")
data class Blocked(
    @PrimaryKey val mailboxId: String,
    /** What they were called at the time, for the list they can be unblocked from. */
    val name: String,
    val at: Long,
)

/**
 * On a hub: mail from [sender] that [owner] has asked it to drop. One row with a blank sender
 * carries the time of the list, so that an empty list still replaces an older one.
 */
@Entity(tableName = "refused", primaryKeys = ["owner", "sender"])
data class Refused(
    val owner: String,
    val sender: String,
    val at: Long,
)
