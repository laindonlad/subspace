package club.laindon.mesh.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Someone we can write to: their public keys, learned from a QR code or a hub directory. */
@Entity(tableName = "contacts")
data class Contact(
    @PrimaryKey val mailboxId: String,
    val name: String,
    val signPublic: ByteArray,
    val boxPublic: ByteArray,
    val homeHub: String? = null,
    /** True once the registrar's signing key has vouched for this identity (keyreg record seen). */
    val clubSigned: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
    /**
     * True once the person using this device has deliberately added or checked this contact.
     * Anyone met on the mesh becomes a contact, under whatever name they chose: the keys prove
     * the address, and nothing proves the name. Local only, never transmitted.
     */
    @ColumnInfo(defaultValue = "0") val confirmed: Boolean = false,
    /** True for a hub, by its own word. */
    @ColumnInfo(defaultValue = "0") val isHub: Boolean = false,
    /** When this phone last met this hub. Kept to the day for people, see [lastSeen]. Never transmitted. */
    @ColumnInfo(defaultValue = "0") val lastMet: Long = 0,
    /** When [homeHub] was declared, so that an old declaration cannot replace a newer one. */
    @ColumnInfo(defaultValue = "0") val homeHubAt: Long = 0,
    /** Starred by the owner, to be offered first when writing. It proves nothing. Never transmitted. */
    @ColumnInfo(defaultValue = "0") val favourite: Boolean = false,
    /**
     * The day this person was last met or heard from, as that day's midnight: all that is needed to
     * leave somebody long gone off the Write screen. Never kept by a hub, and never transmitted.
     */
    @ColumnInfo(defaultValue = "0") val lastSeen: Long = 0,
    /**
     * True when the owner confirmed this contact while it was a hub, so knowing that it was one.
     * [isHub] alone is the other device's word, and confirming a person must not be enough for them
     * to call themselves a hub and be told what hubs are told. Local only, never transmitted.
     */
    @ColumnInfo(defaultValue = "0") val hubConfirmed: Boolean = false,
    /**
     * True once this device has answered our own challenge, see Wire.PROOF. From then on it always has
     * to: a hello recorded when it ran an older app must not pass for it. Local only, never transmitted.
     */
    @ColumnInfo(defaultValue = "0") val proven: Boolean = false,
    /**
     * Taken off the Write list by the owner: most often an old install of a phone that now has a new
     * address. The keys stay, see People. Cleared when they are met again or write to us. Local only.
     */
    @ColumnInfo(defaultValue = "0") val forgotten: Boolean = false,
) {
    /** A hub the owner has vouched for as a hub: the only kind told who is blocked. */
    val trustedHub: Boolean get() = isHub && hubConfirmed && trusted

    /** Worth asking the owner to confirm: a stranger, or a hub confirmed before it was known as one. */
    val toConfirm: Boolean get() = !trusted || (isHub && !hubConfirmed)

    /** Someone vouches for the name as well as the keys: the owner of this device, or the registrar. */
    val trusted: Boolean get() = confirmed || clubSigned

    // The mailbox ID is the hash of both keys, so the arrays need no comparing. Everything that can
    // change does: the phone's screens skip an update that is equal to what they already show.
    override fun equals(other: Any?): Boolean = other is Contact &&
        other.mailboxId == mailboxId && other.name == name && other.homeHub == homeHub &&
        other.clubSigned == clubSigned && other.confirmed == confirmed && other.isHub == isHub &&
        other.lastMet == lastMet && other.homeHubAt == homeHubAt &&
        other.favourite == favourite && other.lastSeen == lastSeen &&
        other.hubConfirmed == hubConfirmed &&
        other.proven == proven && other.forgotten == forgotten
    override fun hashCode(): Int = mailboxId.hashCode()
}
