package club.laindon.mesh.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * All that is left of a record this device has finished with: enough to know it again. Without it,
 * the next peer still holding a copy hands a delivered or deleted message straight back.
 */
@Entity(tableName = "stubs", indices = [Index("until")])
data class Stub(
    @PrimaryKey val id: String,
    val until: Long,
)

/** One copy of one record given to one phone, so the number of copies can be limited. Local only. */
@Entity(tableName = "handed", primaryKeys = ["recordId", "peer"])
data class Handed(
    val recordId: String,
    val peer: String,
    val at: Long,
)

/** What choosing a courier load needs to know about a record, without reading its body. */
data class Candidate(
    val id: String,
    val dest: String,
    val via: String?,
    val origin: String,
    val reached: Int,
    val reachedAt: Long,
    /** Phones given a copy since the cut-off the query was asked about. */
    val copies: Int,
    /** True when this peer is already one of them. */
    val already: Boolean,
    /** Copies left to give out, counting our own. */
    val shares: Int,
)

/** A record on its way to a known hub, and how near its best copy is known to have got. */
data class Routed(
    val id: String,
    val via: String,
    val reached: Int,
    val reachedAt: Long,
)

/** A receipt, and the record it acknowledges. */
data class ReceiptRef(val id: String, val ref: String?)
