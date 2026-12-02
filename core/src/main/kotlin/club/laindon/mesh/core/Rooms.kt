package club.laindon.mesh.core

import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.proto.Wire
import java.text.Normalizer

/**
 * The noticeboard's rooms. A notice says which room it belongs in on the first line of its own
 * signed body:
 *
 *     Room: First aid
 *     Bandages at the hall.
 *
 * A reply says what it answers on the next line, as "Re: " and that notice's id.
 *
 * No heading means General, so notices from before rooms still have a place, and an older app shows
 * the heading as text. There is no list of rooms on the mesh: a room is there for as long as a notice
 * in it is, plus whatever rooms the owner of this device has added ([Mailbox.addedRooms]).
 *
 * A room made from 0.16 on belongs to whoever made it, and its name carries their address:
 *
 *     Room: First aid @3f2a...
 *
 * Two people's "First aid" are then two rooms, and what the owner announces about theirs, who is
 * banned and whether it is closed, is signed by them alone ([Wire.RoomRule], [Mailbox.roomRules]).
 * General and the rooms from before belong to nobody. Show [label], never the name itself.
 */
object Rooms {

    const val GENERAL = "General"
    const val MAX_NAME = 30

    /** Levels of replies under a notice. */
    const val MAX_LEVEL = 4

    /** Said beside a notice whose signature nobody here can check, in both apps and on the web page. */
    const val NOT_VERIFIED = "sender not verified"

    private const val HEADING = "Room: "
    private const val REPLY = "Re: "

    /** In place of an id: the next line only looks like a reply's heading. */
    private const val NO_REPLY = "-"
    private val SPACES = Regex("\\s+")

    /** A notice's room, the notice it answers if any, and what it says without the headings. */
    class Post(val room: String, val text: String, val re: String? = null)

    /**
     * One line of a room. [level] is 0 for a notice and up to [MAX_LEVEL] for a reply. [re] without a
     * [parent] answers something that is not here: expired, deleted, blocked, or yet to arrive.
     */
    class Item(val record: MeshRecord, val post: Post, val level: Int, val parent: MeshRecord?) {
        val canReply: Boolean get() = level < MAX_LEVEL

        /** What this answers, in words, for where the indent does not show it. */
        fun answers(searching: Boolean): String? = when {
            post.re == null -> null
            parent == null -> "reply to a notice not here"
            searching -> "reply to " + snippet(read(parent).text)
            else -> null
        }
    }

    data class Room(val name: String, val count: Int, val latest: Long?, val unread: Int = 0) {
        val label: String get() = label(name)
        val owner: String? get() = owner(name)
    }

    private val OWNED = Regex("^(.*) @([0-9a-f]{32})$", RegexOption.DOT_MATCHES_ALL)

    /** Whose room this is, or null for one that belongs to nobody. */
    fun owner(room: String): String? = OWNED.find(room)?.groupValues?.get(2)

    /** The room's name without its owner, to show. */
    fun label(room: String): String = OWNED.find(room)?.groupValues?.get(1) ?: room

    /** [owner]'s room of that name. */
    fun owned(name: String, owner: String): String = cleanName(label(name)) + " @" + owner

    /** A room fit to show and compare, or "" if there is nothing left of its name. Names come off the air. */
    fun clean(room: String): String {
        val owner = owner(room) ?: return cleanName(room)
        val name = cleanName(label(room))
        return if (name.isEmpty()) "" else "$name @$owner"
    }

    /** The name alone, whatever it says: one typed as "x @<address>" stays a name, and is cut to fit. */
    fun cleanName(name: String): String {
        // Invisible characters would make two rooms that look the same.
        val visible = name.replace(SPACES, " ").filter {
            val type = Character.getType(it)
            type != Character.CONTROL.toInt() && type != Character.FORMAT.toInt()
        }
        val s = Normalizer.normalize(visible, Normalizer.Form.NFC).replace(SPACES, " ").trim().take(MAX_NAME)
        // Never leave half an emoji at the cut.
        return (if (s.isNotEmpty() && s.last().isHighSurrogate()) s.dropLast(1) else s).trim()
    }

    /** What decides whether two names are one room: "First Aid" and "first aid" are. */
    fun key(name: String): String = clean(name).lowercase()

    fun same(a: String, b: String): Boolean = key(a) == key(b)

    /** What to sign. A heading is left out unless it is needed, or the text would read as one. */
    fun body(room: String, text: String, re: String? = null): String {
        val said = when {
            re != null -> REPLY + re + "\n" + text
            splitReply(text) != null -> REPLY + NO_REPLY + "\n" + text
            else -> text
        }
        val name = clean(room).ifEmpty { GENERAL }
        return if (same(name, GENERAL) && splitRoom(said) == null) said else HEADING + name + "\n" + said
    }

    /** Always from the body, because that is what was signed. */
    fun read(notice: MeshRecord): Post = read(String(notice.body, Charsets.UTF_8))

    fun read(body: String): Post {
        val (room, said) = splitRoom(body) ?: (GENERAL to body)
        val (re, text) = splitReply(said) ?: (NO_REPLY to said)
        return Post(room, text, re.takeIf { it != NO_REPLY })
    }

    private fun splitRoom(body: String): Pair<String, String>? {
        val (raw, rest) = heading(HEADING, body) ?: return null
        // Too long to be a room's name, so it is somebody's sentence.
        if (label(raw).trim().length > MAX_NAME) return null
        val name = clean(raw).ifEmpty { return null }
        return (if (same(name, GENERAL)) GENERAL else name) to rest
    }

    private fun splitReply(body: String): Pair<String, String>? =
        heading(REPLY, body)?.takeIf { (id, _) -> id == NO_REPLY || Wire.isMailboxId(id) }

    /** A first line starting with [mark], and the rest, which has to say something. */
    private fun heading(mark: String, body: String): Pair<String, String>? {
        val end = body.indexOf('\n')
        if (!body.startsWith(mark) || end < 0) return null
        val rest = body.substring(end + 1)
        return if (rest.isBlank()) null else body.substring(mark.length, end) to rest
    }

    /** The start of a message on one line, passing over anything it quotes itself. */
    fun snippet(text: String): String {
        val line = text.lines().firstOrNull { it.isNotBlank() && !it.startsWith(">") } ?: return ""
        val s = line.replace(SPACES, " ").trim()
        if (s.length <= SNIPPET) return s
        val kept = s.take(SNIPPET)
        return (if (kept.last().isHighSurrogate()) kept.dropLast(1) else kept) + "..."
    }

    private const val SNIPPET = 80

    /**
     * A room as threads: the thread last added to first, and in each the replies under what they
     * answer, oldest first. Replies come off the air, so one can answer something missing, or nothing
     * sensible, or a chain of any length; all of them are still shown, once.
     */
    fun threads(notices: List<MeshRecord>, room: String, search: String = ""): List<Item> {
        val here = contents(notices, room)
        val byId = here.associateBy { it.id }
        val posts = here.associate { it.id to read(it) }
        val parent = HashMap<String, String>()
        posts.forEach { (id, p) -> p.re?.let { if (it in byId) parent[id] = it } }
        // Nothing honest makes a circle. Each is cut where it is found, so every walk up now ends.
        val top = HashMap<String, String>()
        here.forEach { r ->
            val path = LinkedHashSet<String>()
            var at = r.id
            while (at !in top) {
                path.add(at)
                val up = parent[at] ?: break
                if (up in path) {
                    parent.remove(at)
                    break
                }
                at = up
            }
            val root = top[at] ?: at
            path.forEach { top[it] = root }
        }
        val latest = HashMap<String, Long>()
        here.forEach { r -> latest.merge(top.getValue(r.id), r.created) { a, b -> maxOf(a, b) } }

        val replies = here.filter { it.id in parent }.sortedByDescending { it.created }.groupBy { parent.getValue(it.id) }
        val items = ArrayList<Item>()
        // A stack rather than recursion: a chain can be as long as the board.
        val waiting = ArrayDeque<Pair<MeshRecord, Int>>()
        here.filter { it.id !in parent }.sortedByDescending { latest.getValue(it.id) }.forEach { root ->
            waiting.add(root to 0)
            while (waiting.isNotEmpty()) {
                val (r, level) = waiting.removeLast()
                items += Item(r, posts.getValue(r.id), level, parent[r.id]?.let { byId[it] })
                replies[r.id]?.forEach { waiting.add(it to minOf(level + 1, MAX_LEVEL)) }
            }
        }
        if (search.isBlank()) return items
        val found = contents(here, room, search).mapTo(HashSet()) { it.id }
        return items.filter { it.record.id in found }
    }

    /**
     * Every room there is: General first, the rest by name, so that nothing moves under a finger as
     * notices arrive. A room is spelt the way its oldest notice spells it.
     */
    fun list(notices: List<MeshRecord>, added: List<String>): List<Room> {
        val found = LinkedHashMap<String, Room>()
        found[key(GENERAL)] = Room(GENERAL, 0, null)
        notices.sortedBy { it.created }.forEach { r ->
            val name = read(r).room
            val was = found[key(name)]
            found[key(name)] = Room(was?.name ?: name, (was?.count ?: 0) + 1, r.created, (was?.unread ?: 0) + (if (r.readAt == null) 1 else 0))
        }
        added.forEach { found.getOrPut(key(it)) { Room(it, 0, null) } }
        val general = found.remove(key(GENERAL))!!
        return listOf(general) + found.entries.sortedBy { it.key }.map { it.value }
    }

    /** One room's notices, in the order given, that have every word of [search] in them. */
    fun contents(notices: List<MeshRecord>, room: String, search: String = ""): List<MeshRecord> {
        val wanted = key(room)
        val words = search.lowercase().split(SPACES).filter { it.isNotEmpty() }
        return notices.filter { r ->
            val post = read(r)
            if (key(post.room) != wanted) return@filter false
            val from = runCatching { Identity.shortCodeFor(r.from) }.getOrDefault("")
            val all = (post.text + "\n" + from).lowercase()
            words.all { it in all }
        }
    }
}
