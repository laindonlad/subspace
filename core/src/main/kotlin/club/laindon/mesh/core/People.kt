package club.laindon.mesh.core

import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import java.util.concurrent.TimeUnit

/**
 * Who the Write screen offers, here so that the phone and the PC offer the same people.
 *
 * Leaving somebody off is only about the list. Their keys stay: without them nothing they signed
 * verifies, a receipt from them counts for nothing, and mail from them could not be answered.
 */
object People {

    /** Days without meeting or hearing from somebody before they are left off. */
    const val DROP_DAYS = 30L

    /** With no favourites, this many people or fewer are simply listed. */
    const val FEW = 5

    private const val PREFIX = "LDN-"
    private val DAY_MS = TimeUnit.DAYS.toMillis(1)

    /** The day something happened, as its midnight. The time of day is nobody's business. */
    fun day(millis: Long): Long = millis - Math.floorMod(millis, DAY_MS)

    /** More than [DROP_DAYS] ago. */
    fun longAgo(at: Long, now: Long): Boolean = day(now) - day(at) > DROP_DAYS * DAY_MS

    /**
     * Whether somebody is still offered. A favourite, or someone whose name is vouched for, always is:
     * the owner chose them. A hub keeps no note of who it meets, so it has nothing to go by. Somebody
     * the owner has forgotten is not, whatever else is true of them, until they are met again.
     */
    fun listed(c: Contact, hub: Boolean, now: Long): Boolean = !c.forgotten && (
        hub || c.favourite || c.trusted || !longAgo(maxOf(c.lastSeen, c.addedAt), now))

    /** Who "Clear people met nearby" takes off: nobody the owner has vouched for or starred. */
    fun clearable(c: Contact): Boolean = !c.forgotten && !c.trusted && !c.favourite

    /**
     * By any part of the name, or the start of the short code. Every code begins LDN- and a letter or
     * two of one matches strangers, so a code needs three of its own. Favourites first.
     */
    fun search(people: List<Contact>, query: String): List<Contact> {
        val words = query.trim().split(' ').filter { it.isNotBlank() }
        return people.filter { c ->
            val code = Identity.shortCodeFor(c.mailboxId).removePrefix(PREFIX)
            words.all { word ->
                val typed = word.uppercase().removePrefix(PREFIX)
                c.name.contains(word, ignoreCase = true) || (typed.length >= 3 && code.startsWith(typed))
            }
        }.sortedByDescending { it.favourite }
    }

    /**
     * The rows to show: what a search finds, everyone if asked, and otherwise only the favourites.
     * Whoever is already [chosen] is always there, or a message could go to somebody out of sight.
     */
    fun offer(people: List<Contact>, query: String, everyone: Boolean, chosen: String?): List<Contact> {
        if (query.isNotBlank()) {
            val found = search(people, query)
            return people.filter { it.mailboxId == chosen && it !in found } + found
        }
        val sorted = people.sortedByDescending { it.favourite }
        if (everyone || fewEnough(people)) return sorted
        return sorted.filter { it.favourite || it.mailboxId == chosen }
    }

    /** So few that there is no clutter to hide. */
    fun fewEnough(people: List<Contact>): Boolean = people.size <= FEW && people.none { it.favourite }
}
