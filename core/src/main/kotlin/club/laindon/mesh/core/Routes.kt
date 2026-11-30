package club.laindon.mesh.core

import java.util.concurrent.TimeUnit

/**
 * Coarse routing: which of two devices is nearer a destination hub.
 *
 * It goes by visits and nothing else. A phone remembers which hubs it has met and when, and one that
 * was at the destination lately is the likeliest to be there again. Nobody's position is measured,
 * typed in, stored or sent, not even a hub's.
 *
 * Closeness is a band, smaller is nearer, each wide enough that it does not say when anyone was where.
 * A copy is only handed to a phone in a strictly smaller band, so a chain of hand-overs always ends.
 */
object Routes {

    /** Band of a device that knows no way to the destination. */
    const val UNKNOWN = 15

    /** Value of `MeshRecord.reached` when nothing is known. */
    const val NOWHERE = 99

    /** Visits this far apart are in different bands. */
    private val BAND_MS = TimeUnit.DAYS.toMillis(3)

    /** Hub visits older than this count for nothing, and are forgotten. */
    val VISIT_MEMORY_MS: Long = TimeUnit.DAYS.toMillis(30)

    /** How near a phone is to a hub it last met at [lastMet], zero if it never has. Never 0: that is the hub. */
    fun phoneBand(lastMet: Long, now: Long): Int {
        val age = now - lastMet
        if (lastMet <= 0 || age > VISIT_MEMORY_MS) return UNKNOWN
        return 1 + (age.coerceAtLeast(0) / BAND_MS).toInt()
    }

    /** Hubs stand still, so one is at the destination or it is no help in getting there. */
    fun hubBand(hub: String, destination: String): Int = if (hub == destination) 0 else UNKNOWN
}
