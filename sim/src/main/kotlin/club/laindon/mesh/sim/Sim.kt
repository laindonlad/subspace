package club.laindon.mesh.sim

import java.util.Random
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

data class Config(
    val site: Int = 0,
    val people: Int = 0,
    /** Of the people whose phone could take part, the share who have put the app on it. */
    val adoption: Double = 0.6,
    val perDay: Double = 8.0,
    val heightMatters: Boolean = true,
    val longRange: Boolean = true,
    /** A spare phone in hub mode on each of the tallest roofs. */
    val roofRelays: Boolean = false,
    val seed: Long = 1,
)

/** Height bands, in metres above the ground outside. */
val BANDS = doubleArrayOf(0.0, 4.0, 10.0, 20.0, 30.0)
val BAND_LABELS = listOf("0–4 m", "4–10 m", "10–20 m", "20–30 m", "over 30 m")
fun bandOf(height: Double): Int = BANDS.indices.last { height >= BANDS[it] || it == 0 }

class Sample(val at: Double, val delivered: DoubleArray)

/**
 * The people, their movements and the radio contacts they make, once; and every scheme's mesh
 * running over those same contacts, so that the only difference between two schemes is the scheme.
 */
class Sim(val config: Config) : Env {
    val world: World = WORLDS[config.site].second()
    val people = ArrayList<Person>()
    val members = ArrayList<Person>()
    val radio = Radio(world, config.heightMatters, config.longRange)
    private val rnd = Random(config.seed)
    private val traffic = Random(config.seed * 31 + 7)
    override var now = START
        private set
    private var tick = 0L

    val letters = ArrayList<Letter>()
    private val pairs = HashMap<Long, Link>()
    override val links = ArrayList<Link>()
    private val linkAt = HashMap<Link, Int>()
    private val linksOf: Array<ArrayList<Link>>
    override val hubs = ArrayList<Int>()
    private val homeHubs: IntArray
    val meshes: List<Mesh>
    val samples = ArrayList<Sample>()

    // Seconds spent on the air in each height band, in all and weighted by phones in range.
    val bandTime = DoubleArray(BANDS.size)
    val bandRange = DoubleArray(BANDS.size)
    /** Of those in range, the ones in another building, or on the other side of a wall from the street. */
    val bandAcross = DoubleArray(BANDS.size)
    val bandMeet = DoubleArray(BANDS.size)
    val bandPassed = Array(Scheme.entries.size) { DoubleArray(BANDS.size) }
    private var lastPassed: Array<IntArray>

    init {
        world.hubs.forEachIndexed { i, site ->
            val p = Person(people.size, if (site.pc) Kind.HUB_PC else Kind.HUB_PHONE)
            p.name = site.name + " hub"
            p.hub = i
            p.mid = members.size
            p.body = 0.0
            p.home = site.at
            p.base = site.at
            p.start(site.at, world)
            p.onAir = true
            people += p
            members += p
            hubs += p.mid
        }
        if (config.roofRelays) world.buildings.filter { it.top - it.base >= 13 }.sortedByDescending { it.top }.take(4).forEach { b ->
            val p = Person(people.size, Kind.HUB_PHONE)
            val at = Place(null, b.cx, b.cy, 0)
            p.name = b.name + " roof relay"
            p.hub = hubs.size
            p.mid = members.size
            p.body = 0.0
            p.home = at
            p.base = at
            p.start(at, world)
            p.z = b.top + CARRY
            p.pz = p.z
            p.height = p.z - b.base
            p.onAir = true
            people += p
            members += p
            hubs += p.mid
        }
        val count = if (config.people > 0) config.people else world.defaultPeople
        val told = ArrayList<Person>()
        repeat(count) {
            val kind = Kind.pick(rnd)
            val p = Person(people.size, kind)
            p.name = "Person " + people.size
            world.settle(p, rnd)
            val joins = rnd.nextDouble() < config.adoption
            if (kind.mesh && joins) {
                p.mid = members.size
                members += p
                told += p
            }
            p.body = 2 + rnd.nextDouble() * 6
            p.longRange = rnd.nextDouble() < kind.longRange
            p.barometer = kind == Kind.FLAGSHIP || (kind == Kind.MID && rnd.nextBoolean())
            p.heightError = error(p)
            p.start(p.home, world)
            people += p
        }
        // Half of each person's friends are near them, and half could be anyone.
        for (p in told) {
            val near = told.sortedBy { abs(it.base.x - p.base.x) + abs(it.base.y - p.base.y) + 4 * abs(it.base.floor - p.base.floor) }
            val pick = LinkedHashSet<Person>()
            var tries = 0
            while (pick.size < 4 && tries++ < 60) near[1 + rnd.nextInt(minOf(20, near.size - 1))].let { if (it !== p) pick += it }
            while (pick.size < 8 && tries++ < 120) told[rnd.nextInt(told.size)].let { if (it !== p) pick += it }
            p.friends = pick.toList()
        }
        homeHubs = IntArray(members.size) { i ->
            val p = members[i]
            if (p.isHub) -1 else hubs[p.nearest]
        }
        linksOf = Array(members.size) { ArrayList() }
        meshes = Scheme.entries.map { s -> Mesh(s, this, config.seed + s.ordinal).also { m -> m.letterAt = { letters[it].at } } }
        lastPassed = Array(meshes.size) { IntArray(members.size) }
        samples += Sample(now, DoubleArray(meshes.size))
    }

    private fun error(p: Person): Double =
        rnd.nextGaussian() * if (p.barometer) 2.0 else if (p.b != null) 14.0 else 8.0

    // ---- Env ---------------------------------------------------------------

    override val size: Int get() = members.size
    override fun homeHub(who: Int) = homeHubs[who]

    /** A confirmed friend has been told, half the time. */
    override fun knowsHome(holder: Int, who: Int): Boolean =
        holder == who || (members[holder].friends.contains(members[who]) && (holder * 31 + who) % 2 == 0)

    override fun person(i: Int): Person = members[i]
    override fun links(i: Int): List<Link> = linksOf[i]

    // ---- a second of the world -----------------------------------------------

    fun step() {
        now += DT
        tick++
        for (p in people) p.move(now, DT, world, rnd)
        for (p in members) air(p)
        if (tick % 2 == 0L) look()
        if (tick % 300 == 0L) for (p in members) p.heightError = p.heightError * 0.8 + error(p) * 0.6
        write()
        if (links.size > 400) {
            IntStream.range(0, meshes.size).parallel().forEach { meshes[it].step(DT) }
        } else {
            meshes.forEach { it.step(DT) }
        }
        if (tick % 10 == 0L) measure()
        if (tick % 120 == 0L) sample()
    }

    private fun air(p: Person) {
        if (p.isHub) return
        if (now >= p.wakeAt) {
            // Battery saving stops the app for a stretch at a time: about 30 minutes of it.
            val off = p.kind.off
            p.asleep = rnd.nextDouble() < off
            p.wakeAt = now + 600 + rnd.nextDouble() * 2400
        }
        val on = !p.asleep && (p.walking || !p.place.away)
        if (on != p.onAir) {
            p.onAir = on
            p.moved = true
        }
    }

    private fun key(a: Int, b: Int) = if (a < b) a.toLong() shl 32 or b.toLong() else b.toLong() shl 32 or a.toLong()

    private val cells = HashMap<Long, ArrayList<Person>>()

    private fun cell(x: Double, y: Double) = (x / GRID).toInt().toLong() shl 32 or (y / GRID).toInt().toLong()

    private fun look() {
        var i = 0
        while (i < links.size) {
            val l = links[i]
            if (l.a.moved || l.b.moved) {
                val reach = if (radio.coded(l.a, l.b)) -CODED_GAIN_DB else 0.0
                l.margin = if (l.a.onAir && l.b.onAir) radio.margin(l.a, l.b, l.shadow) else Radio.OUT
                l.coded = l.margin < 0
                if (l.margin < reach - 2) { // a little slack, so that links do not flicker
                    drop(l)
                    continue
                }
            }
            i++
        }
        cells.values.forEach { it.clear() }
        for (p in members) if (p.onAir) cells.getOrPut(cell(p.x, p.y)) { ArrayList() } += p
        for (p in members) {
            if (!p.moved || !p.onAir) continue
            val cx = (p.x / GRID).toInt()
            val cy = (p.y / GRID).toInt()
            for (gx in cx - 1..cx + 1) for (gy in cy - 1..cy + 1) {
                val others = cells[gx.toLong() shl 32 or (gy.toLong() and 0xffffffffL)] ?: continue
                for (o in others) {
                    if (o === p || (o.moved && o.mid < p.mid) || !radio.canTalk(p, o)) continue
                    val k = key(p.mid, o.mid)
                    val known = pairs[k]
                    if (known != null && known.up) continue
                    val shadow = known?.shadow ?: Random(k * 1_000_003 + config.seed).apply { nextDouble() }.nextGaussian() * SHADOW_DB
                    val m = radio.margin(p, o, shadow)
                    if (m >= (if (radio.coded(p, o)) -CODED_GAIN_DB else 0.0)) {
                        raise(known ?: Link(p, o, meshes.size, k * 1_000_003 + config.seed).also { pairs[k] = it }, m)
                    }
                }
            }
        }
        for (p in members) p.moved = false
    }

    private fun raise(l: Link, margin: Double) {
        l.up = true
        l.margin = margin
        l.coded = margin < 0
        var mean = minOf(l.a.kind.discover, l.b.kind.discover)
        if (l.a.kind.discover > l.b.kind.discover) mean = (mean + l.a.kind.discover) / 2
        if (dozing(l.a) && dozing(l.b)) mean *= 2.5 // screens off, so the radio listens less often
        l.foundAt = now + 1 - ln(1 - rnd.nextDouble()) * mean
        if (now - l.lastUp > 1800) {
            l.a.reach += 1
            l.b.reach += 1
            bandMeet[bandOf(l.a.height)] += 1.0
            bandMeet[bandOf(l.b.height)] += 1.0
        }
        l.meetings.fill(0)
        linkAt[l] = links.size
        links += l
        linksOf[l.a.mid] += l
        linksOf[l.b.mid] += l
        l.a.degree++
        l.b.degree++
    }

    private fun drop(l: Link) {
        l.up = false
        l.lastUp = now
        val i = linkAt.remove(l)!!
        val last = links.removeAt(links.size - 1)
        if (last !== l) {
            links[i] = last
            linkAt[last] = i
        }
        linksOf[l.a.mid] -= l
        linksOf[l.b.mid] -= l
        l.a.degree--
        l.b.degree--
    }

    private fun dozing(p: Person) = !p.isHub && now - p.stillSince > 300

    // ---- traffic ---------------------------------------------------------------

    private fun write() {
        val hour = hourOf(now)
        if (hour < 7.5 || hour > 21.5) return
        val chance = config.perDay / (14 * 3600) * DT * members.size
        if (traffic.nextDouble() >= 1 - exp(-chance)) return
        val from = members[traffic.nextInt(members.size)]
        val to = traffic.nextInt(8)
        val who = if (from.isHub || (!from.walking && from.place.away) || from.friends.isEmpty()) null
            else from.friends[to % from.friends.size]
        if (who != null) send(from, who)
    }

    /** Returns the number of the new message. */
    fun send(from: Person, to: Person): Int {
        opened(from)
        val size = (420 + exp(5.3 + traffic.nextGaussian() * 0.7) * 1.4).toInt().coerceAtMost(16_000)
        val l = Letter(letters.size, from.mid, to.mid, size, now, false)
        letters += l
        meshes.forEach { it.write(l) }
        return l.index
    }

    /** Nobody writes without opening the app, and opening it starts it again if the phone had stopped it. */
    private fun opened(p: Person) {
        if (p.isHub || !p.asleep) return
        p.asleep = false
        p.wakeAt = now + 600 + traffic.nextDouble() * 2400
        air(p)
    }

    fun notice(from: Person): Int {
        val l = Letter(letters.size, from.mid, -1, 900, now, true)
        letters += l
        meshes.forEach { it.write(l) }
        return l.index
    }

    // ---- keeping count -----------------------------------------------------------

    private val fade = exp(-10 * DT / 3600.0)

    private fun measure() {
        for (l in links) if (l.a.b !== l.b.b) for (p in listOf(l.a, l.b)) {
            if (!p.isHub) bandAcross[bandOf(p.height)] += 10 * DT
        }
        for (p in members) {
            p.reach *= fade
            if (!p.isHub && p.onAir) {
                val b = bandOf(p.height)
                bandTime[b] += 10 * DT
                bandRange[b] += p.degree * 10 * DT
            }
            meshes.forEachIndexed { i, m ->
                val done = m.boxes[p.mid].passed
                if (!p.isHub) bandPassed[i][bandOf(p.height)] += (done - lastPassed[i][p.mid]).toDouble()
                lastPassed[i][p.mid] = done
            }
        }
    }

    private fun sample() {
        samples += Sample(now, DoubleArray(meshes.size) { meshes[it].let { m -> if (m.mail == 0) 0.0 else 100.0 * m.delivered / m.mail } })
    }

    fun median(m: Mesh): Double = if (m.waits.isEmpty()) Double.NaN else m.waits.sorted()[m.waits.size / 2]

    /** Share of its time on the air the average phone spends in meetings. */
    fun busy(m: Mesh): Double {
        val total = bandTime.sum()
        if (total == 0.0) return 0.0
        return members.filter { !it.isHub }.sumOf { m.boxes[it.mid].busy } / total
    }

    fun distance(a: Person, b: Person) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) + (a.z - b.z) * (a.z - b.z))

    companion object {
        const val DT = 1.0
        private const val GRID = MAX_RANGE
        const val START = 7.9 * 3600
    }
}
