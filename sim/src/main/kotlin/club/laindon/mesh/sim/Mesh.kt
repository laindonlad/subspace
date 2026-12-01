package club.laindon.mesh.sim

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Routes
import club.laindon.mesh.data.Contact
import club.laindon.mesh.proto.HeldFilter
import java.util.BitSet
import java.util.Random
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** How a phone decides who else should carry a message. */
enum class Scheme(val label: String, val detail: String) {
    BEFORE("Before sharing", "As the app was: the writer gives out 4 copies, or 2 when it knows the home hub, and full lists"),
    NOW("Today's app", "16 copies, halved at each hand-over, and extra ones to phones nearer the home hub"),
    SHARE("Share, no routing", "16 copies, halved at each hand-over, whoever it is"),
    HEIGHT("Share, favour height", "As Share, but a higher phone is given more of the copies"),
    FLOOD("Copy to everyone", "Every meeting copies everything"),
    NONE("No carriers", "Only the writer, hubs and the recipient hold it"),
}

/** A message, the same one under every scheme. */
class Letter(val index: Int, val from: Int, val to: Int, val bytes: Int, val at: Double, val notice: Boolean)

class Hop(val from: Int, val to: Int, val at: Double, val fx: Float, val fy: Float, val fz: Float, val tx: Float, val ty: Float, val tz: Float)

/** What the mesh needs to know that is not its own business. */
interface Env {
    val now: Double
    val size: Int

    val hubs: List<Int>

    /** The hub this person collects from, or -1. */
    fun homeHub(who: Int): Int
    fun knowsHome(holder: Int, who: Int): Boolean
    fun person(i: Int): Person?
    fun links(i: Int): List<Link>
    val links: List<Link>
}

/**
 * One copy of the mesh running one scheme.
 *
 * [loadFor], [ingest] and [confirm] follow Mailbox.loadFor, courierLoad, ingest and confirmSent, and
 * ParityTest holds them to it. Keys and signatures are left out: everyone is taken to know everyone's
 * keys already, as they would after the first day. So are blocking, expiry and the storage cap.
 */
class Mesh(val scheme: Scheme, private val env: Env, seed: Long) {

    enum class What { MAIL, RECEIPT, NOTICE }

    class Rec(val id: Int, val what: What, val from: Int, val to: Int, val ref: Int, val bytes: Int, val letter: Int) {
        var receipt = -1
    }

    class Copy(val rec: Rec, val own: Boolean, var via: Int, var budget: Int) {
        var reached = Routes.NOWHERE
        var reachedAt = -1e12
        /** When this device got it. */
        var since = 0.0
        var delivered = false
        val peers = ArrayList<Int>(2)
        val times = ArrayList<Double>(2)
        fun copies(since: Double): Int {
            var n = 0
            for (t in times) if (t > since) n++
            return n
        }
        fun hand(peer: Int, at: Double) {
            val i = peers.indexOf(peer)
            if (i >= 0) times[i] = at else { peers += peer; times += at }
        }
        fun reach(band: Int, at: Double, staleBefore: Double) {
            if (reached > band || reachedAt < staleBefore) { reached = band; reachedAt = at }
        }
    }

    /** What one device holds. [has] includes what it has finished with, [live] does not. */
    class Box {
        val has = BitSet()
        val bits = BitSet()
        val live = HashMap<Int, Copy>()
        var seen: HashMap<String, Contact>? = null
        var lastRelay = -1e9
        var sessions = 0
        var busy = 0.0
        var passed = 0
        val bandAt = DoubleArray(MAX_HUBS) { -1e9 }
        val band = IntArray(MAX_HUBS)
        fun add(c: Copy) { has.set(c.rec.id); bits.set(c.rec.id); live[c.rec.id] = c }
        fun drop(id: Int) { has.set(id); bits.clear(id); live.remove(id) }
    }

    class Item(val rec: Rec, val via: Int, val courier: Boolean, val band: Int, val share: Int, val spend: Boolean = false)

    class Session(val link: Link, val a: Int, val b: Int) {
        var phase = 0
        var left = 0.0
        var age = 0.0
        var out = emptyList<Item>()
        var back = emptyList<Item>()
        var i = 0
        var j = 0
        var iLeft = 0.0
        var jLeft = 0.0
        var mailA = 0
        var mailB = 0
    }

    private val rnd = Random(seed)
    val boxes = Array(env.size) { Box() }
    val recs = ArrayList<Rec>()
    private val hubIndex = HashMap<Int, Int>()
    private val hubIds = ArrayList<String>()
    val sessions = ArrayList<Session>()

    // What happened, for the screen.
    val letterRec = ArrayList<Int>()
    val hops = ArrayList<ArrayList<Hop>>()
    val deliveredAt = ArrayList<Double>()
    val waits = ArrayList<Double>()
    var mail = 0
    var delivered = 0
    var known = 0
    var passes = 0L
    var bytes = 0.0
    var meetings = 0L
    var broken = 0L
    var fresh: ArrayList<Hop>? = null
    /** Of [bytes], what went on saying hello and listing what is held. */
    var listBytes = 0.0
    /** Seconds spent in meetings that finished. */
    var meetSecs = 0.0
    var finished = 0L

    init {
        env.hubs.forEachIndexed { i, who -> hubIndex[who] = i; hubIds += "hub$i" }
    }

    fun isHub(i: Int) = hubIndex.containsKey(i)

    // ---- writing -----------------------------------------------------------

    fun write(l: Letter) {
        val what = if (l.notice) What.NOTICE else What.MAIL
        val r = Rec(recs.size, what, l.from, l.to, -1, l.bytes, l.index)
        recs += r
        while (letterRec.size <= l.index) { letterRec += -1; hops += ArrayList<Hop>(); deliveredAt += -1.0 }
        letterRec[l.index] = r.id
        boxes[l.from].add(Copy(r, true, -1, SHARES).also { it.since = env.now })
        if (!l.notice) mail++
        wake(l.from)
    }

    private fun wake(who: Int) {
        for (l in env.links(who)) {
            l.meetings[scheme.ordinal] = 0
            l.notBefore[scheme.ordinal] = env.now + rnd.nextDouble() * 3
        }
    }

    // ---- who carries what ----------------------------------------------------

    private fun nowMs() = BASE_MS + (env.now * 1000).toLong()

    private fun contacts(who: Int): HashMap<String, Contact> = boxes[who].seen ?: HashMap<String, Contact>().also { m ->
        env.hubs.indices.forEach { i ->
            m[hubIds[i]] = Contact(hubIds[i], hubIds[i], NOTHING, NOTHING, addedAt = 0, isHub = true)
        }
        boxes[who].seen = m
    }

    private fun met(who: Int, peer: Int) {
        val h = hubIndex[peer] ?: return
        if (isHub(who)) return
        val m = contacts(who)
        m[hubIds[h]] = m.getValue(hubIds[h]).copy(lastMet = nowMs())
        boxes[who].bandAt.fill(-1e9)
    }

    private fun bandTo(who: Int, hub: Int): Int {
        val b = boxes[who]
        val h = hubIndex.getValue(hub)
        if (env.now - b.bandAt[h] > 60) {
            b.band[h] = hubIndex[who]?.let { Routes.hubBand(hubIds[it], hubIds[h]) }
                ?: Routes.phoneBand(contacts(who).getValue(hubIds[h]).lastMet, nowMs())
            b.bandAt[h] = env.now
        }
        return b.band[h]
    }

    private fun destination(who: Int, c: Copy): Int {
        val d = destinationOf(who, c)
        if (d >= 0) c.via = d
        return d
    }

    private fun destinationOf(who: Int, c: Copy): Int {
        val to = c.rec.to
        return if (isHub(to)) to
            else if (env.homeHub(to) >= 0 && (isHub(who) || env.knowsHome(who, to))) env.homeHub(to)
            else c.via
    }

    /**
     * For the screen: how many more copies phone [who] may give to phones that are no nearer a hub and
     * not the recipient, or [NO_LIMIT]. At 0 it only waits for those. Changes nothing.
     */
    fun spare(who: Int, c: Copy): Int = when {
        c.rec.what == What.NOTICE || scheme == Scheme.FLOOD -> NO_LIMIT
        scheme == Scheme.NONE -> 0
        scheme != Scheme.BEFORE -> max(0, c.budget - 1)
        !c.own -> 0
        else -> max(0, (if (destinationOf(who, c) < 0) 4 else 2) - c.copies(-1.0))
    }

    /** What [me] sends [peer]. */
    fun loadFor(me: Int, peer: Int): List<Item> {
        val mine = boxes[me]
        val theirs = boxes[peer]
        val lacks = mine.bits.clone() as BitSet
        lacks.andNot(theirs.has)
        if (lacks.isEmpty) return emptyList()

        if (isHub(peer)) {
            if (routes) progressAtHub(me, peer)
            val out = ArrayList<Item>()
            var id = lacks.length() - 1
            while (id >= 0 && out.size < Mailbox.MEETING_LIMIT) {
                val c = mine.live.getValue(id)
                val ok = c.rec.what != What.MAIL || (!c.delivered && c.rec.to != me)
                if (ok) out += Item(c.rec, c.via, false, NO_BAND, 1)
                id = lacks.previousSetBit(id - 1)
            }
            return out
        }

        val courier = courierLoad(me, peer, lacks)
        val taken = HashSet<Int>()
        courier.forEach { taken += it.rec.id }
        val base = ArrayList<Item>()
        val room = Mailbox.MEETING_LIMIT - courier.size
        var id = lacks.nextSetBit(0)
        while (id >= 0 && base.size < room) {
            val c = mine.live.getValue(id)
            val r = c.rec
            val wanted = r.to == peer || r.what == What.NOTICE || (r.what == What.RECEIPT && theirs.has.get(r.ref))
            if (wanted && id !in taken) base += Item(r, c.via, false, NO_BAND, 1)
            id = lacks.nextSetBit(id + 1)
        }
        return base + courier
    }

    private fun courierLoad(me: Int, peer: Int, lacks: BitSet): List<Item> {
        if (scheme == Scheme.NONE) return emptyList()
        val mine = boxes[me]
        val hub = isHub(me)
        val since = if (hub) env.now - DAY else -1.0
        val towards = ArrayList<Item>()
        val spare = ArrayList<Pair<Copy, Int>>()
        var id = lacks.nextSetBit(0)
        while (id >= 0) {
            val c = mine.live.getValue(id)
            id = lacks.nextSetBit(id + 1)
            val r = c.rec
            if (r.what == What.NOTICE || c.delivered || r.to == peer || r.from == peer || r.to == me) continue
            if (scheme == Scheme.FLOOD) {
                if (towards.size < Mailbox.COURIER_HANDOFF) towards += Item(r, c.via, true, NO_BAND, 1)
                continue
            }
            val dest = destination(me, c)
            if (dest == me) continue // home already: it waits here for its owner
            val copies = c.copies(since)
            val already = peer in c.peers
            if (routes) {
                if (dest >= 0 && !isHub(peer)) {
                    val ours = bandTo(me, dest)
                    val band = bandTo(peer, dest)
                    if (band < Routes.UNKNOWN && band < ours) {
                        val best = min(ours, if (env.now - c.reachedAt <= DAY) c.reached else Routes.NOWHERE)
                        if (band < best && (hub || already || copies < (if (scheme == Scheme.BEFORE) 4 else Mailbox.NEARER_COPIES))) {
                            towards += item(me, peer, c, band)
                            continue
                        }
                    }
                }
            }
            val limit = when {
                hub -> if (dest < 0) Mailbox.HUB_COPIES_PER_DAY else Mailbox.SPARE_COPIES
                scheme != Scheme.BEFORE -> if (c.budget > 1) Int.MAX_VALUE else 0
                !c.own -> 0
                else -> if (dest < 0) 4 else 2
            }
            if (copies < limit || (already && (hub || c.own))) spare += c to copies
        }
        val out = ArrayList<Item>()
        towards.take(Mailbox.COURIER_HANDOFF).forEach { out += it }
        spare.sortedBy { it.second }.take(Mailbox.COURIER_HANDOFF - out.size).forEach { (c, _) ->
            out += item(me, peer, c, NO_BAND)
        }
        return out
    }

    /** A phone with copies to spare gives some of them; anyone else gives the one, and spends nothing. */
    private fun item(me: Int, peer: Int, c: Copy, band: Int): Item {
        val spend = scheme != Scheme.BEFORE && !isHub(me) && c.budget > 1 && peer !in c.peers
        return Item(c.rec, c.via, true, band, if (spend) shareOf(me, peer, c.budget) else 1, spend)
    }

    private val routes get() = scheme == Scheme.BEFORE || scheme == Scheme.NOW

    private fun shareOf(me: Int, peer: Int, budget: Int): Int {
        val a = env.person(me)
        val b = env.person(peer)
        val part = when {
            a == null || b == null -> 0.5
            scheme == Scheme.HEIGHT -> part(1 + min(60.0, a.measuredHeight()) / 5, 1 + min(60.0, b.measuredHeight()) / 5)
            else -> 0.5
        }
        return (budget * part).toInt().coerceIn(1, budget - 1)
    }

    private fun part(mine: Double, theirs: Double) = theirs / (mine + theirs)

    private fun progressAtHub(me: Int, hub: Int) {
        for (c in boxes[me].live.values) {
            if (c.via < 0 || c.delivered || !boxes[hub].has.get(c.rec.id)) continue
            noteAtHub(c, me, hub)
        }
    }

    private fun noteAtHub(c: Copy, me: Int, hub: Int) {
        val band = Routes.hubBand(hubIds[hubIndex.getValue(hub)], hubIds[hubIndex.getValue(c.via)])
        if (band < Routes.UNKNOWN) c.reach(band, env.now, env.now - DAY)
    }

    /** Part delivery, as both sides tell it before either chooses what to send. */
    private fun gossip(a: Int, b: Int) {
        if (!routes) return
        val told = ArrayList<Triple<Copy, Int, Double>>()
        fun from(me: Int, peer: Int) {
            for (c in boxes[me].live.values) {
                if (c.via < 0 || c.delivered || !boxes[peer].has.get(c.rec.id)) continue
                if (isHub(peer)) noteAtHub(c, me, peer)
                if (c.reached < Routes.UNKNOWN && env.now - c.reachedAt <= DAY) {
                    boxes[peer].live[c.rec.id]?.let { told += Triple(it, c.reached, c.reachedAt) }
                }
            }
        }
        from(a, b)
        from(b, a)
        told.forEach { (c, band, at) -> if (env.now - c.since <= 2 * DAY) c.reach(band, at, env.now - DAY) }
    }

    // ---- what arrives ----------------------------------------------------------

    /** Returns true if it was new mail to pass on. */
    fun ingest(me: Int, from: Int, item: Item): Boolean {
        val box = boxes[me]
        val r = item.rec
        if (box.has.get(r.id)) return false
        if (r.to != me && r.receipt >= 0 && box.has.get(r.receipt)) {
            box.has.set(r.id) // somebody has already delivered it
            return false
        }
        box.add(Copy(r, false, item.via, item.share.coerceIn(1, Mailbox.MAX_SHARES / 2)).also { it.since = env.now })
        when (r.what) {
            What.MAIL -> {
                hop(r, from, me)
                if (r.to == me) {
                    delivered++
                    deliveredAt[r.letter] = env.now
                    waits += env.now - letterAt(r.letter)
                    val receipt = Rec(recs.size, What.RECEIPT, me, r.from, r.id, RECEIPT_BYTES, r.letter)
                    recs += receipt
                    r.receipt = receipt.id
                    box.add(Copy(receipt, true, -1, SHARES).also { it.since = env.now })
                } else {
                    return true
                }
            }
            What.RECEIPT -> {
                val about = box.live[r.ref]
                if (about != null) {
                    if (about.rec.from == me) {
                        if (!about.delivered) known++
                        about.delivered = true
                    } else box.drop(r.ref)
                }
            }
            What.NOTICE -> hop(r, from, me)
        }
        return false
    }

    var letterAt: (Int) -> Double = { 0.0 }

    private fun hop(r: Rec, from: Int, to: Int) {
        passes++
        boxes[from].passed++
        val a = env.person(from) ?: return
        val b = env.person(to) ?: return
        val h = Hop(from, to, env.now, a.x.toFloat(), a.y.toFloat(), a.z.toFloat(), b.x.toFloat(), b.y.toFloat(), b.z.toFloat())
        hops[r.letter] += h
        fresh?.let { if (it.size < 600) it += h }
    }

    /** The whole load arrived. Only now do the copies count. */
    fun confirm(me: Int, peer: Int, load: List<Item>) {
        for (item in load) {
            val c = boxes[me].live[item.rec.id] ?: continue
            if (item.courier) {
                c.hand(peer, env.now)
                if (item.band != NO_BAND) c.reach(item.band, env.now, env.now - DAY)
                if (item.spend) c.budget = max(1, c.budget - item.share)
            }
            if (routes && isHub(peer) && c.via >= 0) noteAtHub(c, me, peer)
        }
    }

    /** A whole meeting in no time at all, for the tests. */
    fun meetNow(a: Int, b: Int) {
        met(a, b)
        met(b, a)
        gossip(a, b)
        val out = loadFor(a, b)
        val back = loadFor(b, a)
        out.forEach { ingest(b, a, it) }
        back.forEach { ingest(a, b, it) }
        confirm(a, b, out)
        confirm(b, a, back)
    }

    // ---- meetings that take time ---------------------------------------------------

    private var turn = 0

    fun step(dt: Double) {
        var k = 0
        while (k < sessions.size) {
            val s = sessions[k]
            if (run(s, dt)) k++ else {
                sessions[k] = sessions[sessions.size - 1]
                sessions.removeAt(sessions.size - 1)
            }
        }
        val all = env.links
        val n = all.size
        if (n == 0) return
        turn = (turn + 7919) % n
        for (q in 0 until n) {
            val l = all[(q + turn) % n]
            if (env.now < l.notBefore[scheme.ordinal] || env.now < l.foundAt || l.busy[scheme.ordinal]) continue
            val a = boxes[l.a.mid]
            val b = boxes[l.b.mid]
            if (a.sessions >= limit(l.a) || b.sessions >= limit(l.b)) continue
            l.busy[scheme.ordinal] = true
            a.sessions++
            b.sessions++
            sessions += Session(l, l.a.mid, l.b.mid).apply { left = 2.5 + rnd.nextDouble() * 3.5 }
        }
    }

    private fun limit(p: Person) = if (p.isHub) 6 else 3

    private fun end(s: Session, wait: Double): Boolean {
        s.link.busy[scheme.ordinal] = false
        s.link.notBefore[scheme.ordinal] = env.now + wait
        boxes[s.a].sessions--
        boxes[s.b].sessions--
        if (s.mailA > 0) relay(s.a)
        if (s.mailB > 0) relay(s.b)
        return false
    }

    private fun relay(who: Int) {
        if (env.now - boxes[who].lastRelay < 60) return
        boxes[who].lastRelay = env.now
        wake(who)
    }

    private fun run(s: Session, dt: Double): Boolean {
        val a = boxes[s.a]
        val b = boxes[s.b]
        a.busy += dt / a.sessions
        b.busy += dt / b.sessions
        s.age += dt
        if (!s.link.up) { // walked out of range: what arrived is kept, and nothing is counted
            broken++
            return end(s, 60.0)
        }
        if (s.age > 90) {
            broken++
            return end(s, 60.0)
        }
        var time = dt
        if (s.phase == 0) {
            if (s.left > time) { s.left -= time; return true }
            time -= s.left
            val m = if (s.link.coded) s.link.margin + CODED_GAIN_DB else s.link.margin
            if (rnd.nextDouble() < 0.08 + 0.3 * Math.exp(-m / 3)) return end(s, 10 + rnd.nextDouble() * 20)
            s.phase = 1
            // Hello, then the list of everything held, with everyone's keys in it, both ways.
            s.left = 1.8 + (listBytes(a) + listBytes(b)) / 1024.0
        }
        val speed = Radio.rate(s.link, s.age) / max(1, max(a.sessions, b.sessions))
        var room = speed * time
        if (s.phase == 1) {
            val used = min(room, s.left)
            s.left -= used
            room -= used
            bytes += used * 1024
            listBytes += used * 1024
            if (s.left > 0) return true
            s.phase = 2
            meetings++
            met(s.a, s.b)
            met(s.b, s.a)
            gossip(s.a, s.b)
            s.out = loadFor(s.a, s.b)
            s.back = loadFor(s.b, s.a)
            if (s.out.isNotEmpty()) s.iLeft = kb(s.out[0])
            if (s.back.isNotEmpty()) s.jLeft = kb(s.back[0])
        }
        if (s.phase == 2) {
            var first = true
            while (room > 0 && (s.i < s.out.size || s.j < s.back.size)) {
                val outward = s.j >= s.back.size || (s.i < s.out.size && first)
                first = !first
                if (outward) {
                    val used = min(room, s.iLeft)
                    s.iLeft -= used; room -= used; bytes += used * 1024
                    if (s.iLeft <= 1e-9) {
                        if (ingest(s.b, s.a, s.out[s.i])) s.mailB++
                        if (++s.i < s.out.size) s.iLeft = kb(s.out[s.i])
                    }
                } else {
                    val used = min(room, s.jLeft)
                    s.jLeft -= used; room -= used; bytes += used * 1024
                    if (s.jLeft <= 1e-9) {
                        if (ingest(s.a, s.b, s.back[s.j])) s.mailA++
                        if (++s.j < s.back.size) s.jLeft = kb(s.back[s.j])
                    }
                }
            }
            if (s.i < s.out.size || s.j < s.back.size) return true
            s.phase = 3
            s.left = 0.8
        }
        s.left -= time
        if (s.left > 0) return true
        confirm(s.a, s.b, s.out)
        confirm(s.b, s.a, s.back)
        finished++
        meetSecs += s.age
        val again = s.link.meetings[scheme.ordinal]++
        return end(s, min(300.0, ceil(60.0 * (1 shl min(again, 8)))) + rnd.nextDouble() * 3)
    }

    private fun listBytes(b: Box): Double {
        val ids = min(Mailbox.HAVE_LIST_LIMIT, b.has.cardinality() + env.size)
        return if (scheme == Scheme.BEFORE) ids * 35.0 else HeldFilter.bytesFor(ids) * 4 / 3.0 // in base64
    }

    private fun kb(i: Item) = i.rec.bytes / 1024.0

    val stored: Int get() = boxes.sumOf { it.live.size }

    companion object {
        const val SHARES = Mailbox.SHARES
        const val NO_BAND = -1
        const val NO_LIMIT = Int.MAX_VALUE
        const val RECEIPT_BYTES = 520
        const val MAX_HUBS = 16
        private const val DAY = 86_400.0
        private const val BASE_MS = 1_700_000_000_000L
        private val NOTHING = ByteArray(0)
    }
}
