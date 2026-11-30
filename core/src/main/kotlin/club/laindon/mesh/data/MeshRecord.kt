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
) {
    // ByteArray fields mean data-class equals/hashCode are wrong by default. The id is the
    // identity of a record anyway, so compare on that.
    override fun equals(other: Any?): Boolean = other is MeshRecord && other.id == id
    override fun hashCode(): Int = id.hashCode()

    companion object {
        const val KIND_MAIL = "mail"
        const val KIND_RECEIPT = "receipt"
        const val KIND_NOTICE = "notice"
        const val KIND_KEYREG = "keyreg"

        const val ORIGIN_SELF = "self"
        const val ORIGIN_PEER = "peer"
        const val ORIGIN_WEB = "web"

        /** Broadcast address for notices: the hub noticeboard everyone can read. */
        const val BROADCAST = "broadcast"
    }
}
