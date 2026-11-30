package club.laindon.mesh.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One append-only record. The first seven fields are the signed, wire-visible record from the
 * hand-off doc; everything after [receivedAt] is local bookkeeping and is never transmitted.
 *
 * `to` and `from` are SQL keywords, so the columns are to_mb / from_mb. The wire format keeps
 * the short names (see Wire.kt).
 *
 * The Room annotations are here in the shared plain-JVM module on purpose. `room-common` is an
 * annotations-only Java jar, pulled in `compileOnly`, and Room's processor in `:app` reads them
 * straight off these class files — so the schema is declared once, next to the field comments
 * that explain it. The desktop node ignores them entirely and writes the same columns by hand in
 * `SqliteStore`; if you add a field here, add it there too.
 */
@Entity(
    tableName = "records",
    indices = [
        Index("to_mb"), Index("from_mb"), Index("expires"), Index("kind"), Index("ref"),
    ],
)
data class MeshRecord(
    /** Random 128-bit value, hex. The only thing deduplication needs. */
    @PrimaryKey val id: String,
    @ColumnInfo(name = "to_mb") val to: String,
    @ColumnInfo(name = "from_mb") val from: String,
    val created: Long,
    val expires: Long,
    val kind: String,
    /** Sealed box for `mail`; signed plain UTF-8 for `notice`, `receipt` and `keyreg`. */
    val body: ByteArray,
    val sig: ByteArray,

    // ---- local only ----
    val receivedAt: Long = System.currentTimeMillis(),
    /** How this record reached us: "self", "peer" or "web". */
    val origin: String = ORIGIN_PEER,
    /** Decrypted or plain text, once we can read it. Null while it is someone else's mail. */
    val text: String? = null,
    /** Set on our own outbound mail when a receipt comes back. */
    val deliveredAt: Long? = null,
    val readAt: Long? = null,
    /** True when we hold this only to pass it on — first to be dropped when storage is tight. */
    val courier: Boolean = false,
    /** For receipts: the id being acknowledged, lifted out of the signed body so we can index it. */
    val ref: String? = null,
    /**
     * True once the signature has been checked against a public key we hold. False means we are
     * carrying it for someone else and cannot yet vouch for who wrote it — couriers must forward
     * mail from strangers, so this is stored rather than refused.
     */
    val verified: Boolean = false,
    /**
     * Set when the person using this device deletes it. The row stays until it expires, because
     * the id is what stops the next peer handing the same record straight back.
     */
    val deletedAt: Long? = null,

    // ---- routing hints ----
    /**
     * The hub this is heading for. Sent alongside the record but not signed, because a hub adds
     * it on the way: changing it can misdirect one copy and nothing else.
     */
    val via: String? = null,
    /** Nearest band any copy is known to have got to, see Routes. Local, as is its time. */
    @ColumnInfo(defaultValue = "99") val reached: Int = 99,
    @ColumnInfo(defaultValue = "0") val reachedAt: Long = 0,
    /**
     * Copies of this still to be given out, counting the one held here. A phone gives away half of
     * them at a time. Sent with the record but not signed, so it is capped on arrival.
     */
    @ColumnInfo(defaultValue = "1") val shares: Int = 1,
) {
    // ByteArray fields mean data-class equals/hashCode are wrong by default. The id is the
    // identity of a record anyway, so compare on that.
    //
    // Plus the local columns that can change afterwards, or a message that has been delivered is
    // "equal" to one in transit and the phone's screens never show the difference.
    override fun equals(other: Any?): Boolean = other is MeshRecord &&
        other.id == id && other.text == text && other.deliveredAt == deliveredAt &&
        other.readAt == readAt && other.courier == courier && other.verified == verified &&
        other.deletedAt == deletedAt && other.reached == reached && other.reachedAt == reachedAt &&
        other.shares == shares
    override fun hashCode(): Int = id.hashCode()

    companion object {
        const val KIND_MAIL = "mail"
        const val KIND_RECEIPT = "receipt"
        const val KIND_NOTICE = "notice"
        const val KIND_KEYREG = "keyreg"

        /** A hub saying it is one, and where it stands. Public, like a notice. */
        const val KIND_HUB = "hub"

        /** Someone's home hub, sealed to one hub. Travels exactly as mail does. */
        const val KIND_HOMEHUB = "homehub"

        const val ORIGIN_SELF = "self"
        const val ORIGIN_PEER = "peer"
        const val ORIGIN_WEB = "web"

        /** Broadcast address for notices: the hub noticeboard everyone can read. */
        const val BROADCAST = "broadcast"
    }
}
