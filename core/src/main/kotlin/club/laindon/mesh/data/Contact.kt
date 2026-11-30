package club.laindon.mesh.data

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
    /** True once the club's signing key has vouched for this identity (keyreg record seen). */
    val clubSigned: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
) {
    override fun equals(other: Any?): Boolean = other is Contact && other.mailboxId == mailboxId
    override fun hashCode(): Int = mailboxId.hashCode()
}
