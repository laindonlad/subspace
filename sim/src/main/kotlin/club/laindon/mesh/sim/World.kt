package club.laindon.mesh.sim

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How high a phone is held above whatever its owner is standing on. */
const val CARRY = 1.1

/** A box. Losses are in dB: for an outside wall, a floor slab, and each metre of rooms inside. */
class Building(
    val name: String,
    val x0: Double, val y0: Double, val x1: Double, val y1: Double,
    val floors: Int, val storey: Double, val base: Double,
    val wallDb: Double, val slabDb: Double, val roomDb: Double,
) {
    val top get() = base + floors * storey
    val cx get() = (x0 + x1) / 2
    val cy get() = (y0 + y1) / 2
    var doorX = cx
    var doorY = y0
    fun zOf(floor: Int) = base + floor * storey + CARRY
    fun floorAt(z: Double) = ((z - base) / storey).toInt().coerceIn(0, floors - 1)
}

/** Somewhere to be. [b] is null outdoors. [away] is off the edge of the map, out of everyone's reach. */
class Place(val b: Building?, val x: Double, val y: Double, val floor: Int, val away: Boolean = false)

class Way(val x: Double, val y: Double, val z: Double, val b: Building?)

class HubSite(val name: String, val at: Place, val pc: Boolean)

/** What a person wants to do next: go there, and stay this many seconds. */
class Plan(val to: Place, val stay: Double)

enum class Role(val label: String) {
    WORKER("worker"), RESIDENT("resident"), ELDER("elderly resident"), TEEN("teenager"), RUNNER("volunteer on a bike")
}

/** A site: streets on a grid at [xs] and [ys], buildings, hubs, and what people do all day. */
abstract class World(val title: String, val w: Double, val h: Double, val xs: List<Double>, val ys: List<Double>) {
    val buildings = ArrayList<Building>()
    val hubs = ArrayList<HubSite>()

    /** How much the drawing stretches height. Nothing but the drawing uses it. */
    abstract val lift: Double
    abstract val defaultPeople: Int
    open fun ground(x: Double, y: Double): Double = 0.0

    abstract fun settle(p: Person, r: Random)
    abstract fun next(p: Person, time: Double, r: Random): Plan

    protected fun add(
        name: String, x0: Double, y0: Double, x1: Double, y1: Double, floors: Int, storey: Double,
        wall: Double, slab: Double, room: Double,
    ): Building {
        val b = Building(
            name, x0, y0, x1, y1, floors, storey, ground((x0 + x1) / 2, (y0 + y1) / 2), wall, slab, room,
        )
        // The door is on the side nearest a street.
        val sides = listOf(
            Triple(b.cx, y0 - 0.5, ys.minOf { abs(it - y0) }), Triple(b.cx, y1 + 0.5, ys.minOf { abs(it - y1) }),
            Triple(x0 - 0.5, b.cy, xs.minOf { abs(it - x0) }), Triple(x1 + 0.5, b.cy, xs.minOf { abs(it - x1) }),
        )
        val best = sides.minByOrNull { it.third }!!
        b.doorX = best.first
        b.doorY = best.second
        buildings += b
        return b
    }

    fun inside(b: Building, floor: Int, r: Random): Place = Place(
        b, b.x0 + 1.5 + r.nextDouble() * (b.x1 - b.x0 - 3), b.y0 + 1.5 + r.nextDouble() * (b.y1 - b.y0 - 3), floor,
    )

    /** By a door: where a hub usually is. */
    protected fun lobby(b: Building): Place =
        Place(b, b.doorX + (b.cx - b.doorX) * 0.3, b.doorY + (b.cy - b.doorY) * 0.3, 0)

    fun zAt(p: Place) = p.b?.zOf(p.floor) ?: (ground(p.x, p.y) + CARRY)

    // ---- getting from one place to another --------------------------------

    private fun out(x: Double, y: Double) = Way(x, y, ground(x, y) + CARRY, null)

    fun path(from: Place, to: Place, r: Random): List<Way> {
        val ways = ArrayList<Way>()
        val a = from.b
        val b = to.b
        if (a != null && a === b) {
            if (from.floor != to.floor) {
                ways += Way(a.cx, a.cy, a.zOf(from.floor), a)
                ways += Way(a.cx, a.cy, a.zOf(to.floor), a)
            }
            ways += Way(to.x, to.y, a.zOf(to.floor), a)
            return ways
        }
        var sx = from.x
        var sy = from.y
        if (a != null) {
            if (from.floor > 0) {
                ways += Way(a.cx, a.cy, a.zOf(from.floor), a)
                ways += Way(a.cx, a.cy, a.zOf(0), a)
            }
            ways += Way(a.doorX, a.doorY, a.base + CARRY, a)
            sx = a.doorX
            sy = a.doorY
        }
        val ex = b?.doorX ?: to.x
        val ey = b?.doorY ?: to.y
        streets(sx, sy, ex, ey, r, ways)
        ways += out(ex, ey)
        if (b != null) {
            if (to.floor > 0) {
                ways += Way(b.cx, b.cy, b.zOf(0), b)
                ways += Way(b.cx, b.cy, b.zOf(to.floor), b)
            }
            ways += Way(to.x, to.y, b.zOf(to.floor), b)
        }
        return ways
    }

    /** Along the street grid, in an L or a Z. */
    private fun streets(sx: Double, sy: Double, ex: Double, ey: Double, r: Random, ways: MutableList<Way>) {
        fun snap(x: Double, y: Double): Triple<Boolean, Double, Double> {
            val nx = xs.minByOrNull { abs(it - x) }!!
            val ny = ys.minByOrNull { abs(it - y) }!!
            return if (abs(ny - y) <= abs(nx - x)) Triple(true, x.coerceIn(xs.first(), xs.last()), ny)
            else Triple(false, nx, y.coerceIn(ys.first(), ys.last()))
        }
        val a = snap(sx, sy)
        val b = snap(ex, ey)
        ways += out(a.second, a.third)
        if (a.first && b.first && a.third != b.third) {
            val v = cheapest(xs, a.second, b.second, r)
            ways += out(v, a.third)
            ways += out(v, b.third)
        } else if (!a.first && !b.first && a.second != b.second) {
            val v = cheapest(ys, a.third, b.third, r)
            ways += out(a.second, v)
            ways += out(b.second, v)
        } else if (a.first && !b.first) {
            ways += out(b.second, a.third)
        } else if (!a.first && b.first) {
            ways += out(a.second, b.third)
        }
        ways += out(b.second, b.third)
    }

    private fun cheapest(lines: List<Double>, a: Double, b: Double, r: Random): Double {
        val best = lines.minOf { abs(it - a) + abs(it - b) }
        val ties = lines.filter { abs(it - a) + abs(it - b) < best + 1 }
        return ties[r.nextInt(ties.size)]
    }

    // ---- what a straight line through it costs a radio ------------------------

    private val gw by lazy { (w / CELL).toInt() + 1 }
    private val gh by lazy { (h / CELL).toInt() + 1 }
    private val grid: Array<List<Building>> by lazy {
        Array(gw * gh) { i ->
            val gx = (i % gw) * CELL
            val gy = (i / gw) * CELL
            buildings.filter { it.x1 >= gx && it.x0 <= gx + CELL && it.y1 >= gy && it.y0 <= gy + CELL }
        }
    }

    private fun column(x: Double) = (x / CELL).toInt().coerceIn(0, gw - 1)
    private fun row(y: Double) = (y / CELL).toInt().coerceIn(0, gh - 1)

    /** dB lost to buildings on the straight line between two points. */
    fun blocked(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double): Double {
        var loss = 0.0
        val c0 = column(min(ax, bx))
        val c1 = column(max(ax, bx))
        val r0 = row(min(ay, by))
        val r1 = row(max(ay, by))
        for (cy in r0..r1) for (cx in c0..c1) for (b in grid[cy * gw + cx]) {
            // A building in several cells counts once, in the first of them that is being looked at.
            if (cx == max(c0, column(b.x0)) && cy == max(r0, row(b.y0))) loss += through(b, ax, ay, az, bx, by, bz)
        }
        return loss
    }

    private fun through(
        b: Building, ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double,
    ): Double {
        var t0 = 0.0
        var t1 = 1.0
        var into = 0
        var outOf = 0
        for (axis in 0..2) {
            val o = if (axis == 0) ax else if (axis == 1) ay else az
            val e = if (axis == 0) bx else if (axis == 1) by else bz
            val lo = if (axis == 0) b.x0 else if (axis == 1) b.y0 else b.base - 5
            val hi = if (axis == 0) b.x1 else if (axis == 1) b.y1 else b.top
            val d = e - o
            if (abs(d) < 1e-9) {
                if (o < lo || o > hi) return 0.0
            } else {
                val p = (lo - o) / d
                val q = (hi - o) / d
                if (min(p, q) > t0) { t0 = min(p, q); into = axis }
                if (max(p, q) < t1) { t1 = max(p, q); outOf = axis }
                if (t0 >= t1) return 0.0
            }
        }
        val startsIn = t0 <= 0.0
        val endsIn = t1 >= 1.0
        val dx = bx - ax
        val dy = by - ay
        val run = sqrt(dx * dx + dy * dy) * (t1 - t0)
        val slabs = abs(b.floorAt(az + (bz - az) * t0) - b.floorAt(az + (bz - az) * t1))
        var loss = run * b.roomDb + slabs * b.slabDb
        if (!startsIn) loss += if (into == 2) b.slabDb else b.wallDb // through the roof, or a wall
        if (!endsIn) loss += if (outOf == 2) b.slabDb else b.wallDb
        // Past a certain point less of it goes through than round the sides and over the top.
        return if (!startsIn && !endsIn) min(loss, 26.0) else loss
    }

    private companion object {
        const val CELL = 60.0
    }
}

// ---- the three sites ---------------------------------------------------------

private fun hours(h: Double) = h * 3600
private fun minutes(m: Double) = m * 60

/** Roughly exponential, with nothing silly at either end. */
private fun about(mean: Double, r: Random) = (-Math.log(1 - r.nextDouble()) * mean).coerceIn(mean * 0.2, mean * 3)

fun hourOf(time: Double) = time / 3600 % 24

/** One ten-storey block, with a cafe over the road. */
class Office : World("One office block", 150.0, 120.0, listOf(6.0, 144.0), listOf(8.0, 80.0)) {
    override val lift = 2.6
    override val defaultPeople = 320
    private val block = add("Office", 38.0, 22.0, 110.0, 66.0, 10, 3.6, 7.0, 17.0, 0.5)
    private val cafe = add("Cafe", 60.0, 90.0, 84.0, 104.0, 1, 3.5, 5.0, 17.0, 0.3)

    init { hubs += HubSite("Reception", lobby(block), true) }

    override fun settle(p: Person, r: Random) {
        p.role = Role.WORKER
        p.home = Place(null, xs[r.nextInt(2)], ys[r.nextInt(2)], 0, away = true)
        p.base = inside(block, r.nextInt(block.floors), r)
        p.arrive = 8.7 + r.nextGaussian() * 0.35
        p.leave = 17.4 + r.nextGaussian() * 0.6
    }

    override fun next(p: Person, time: Double, r: Random): Plan {
        val hour = hourOf(time)
        if (hour < p.arrive) return Plan(p.home, hours(p.arrive - hour))
        if (hour > p.leave) return Plan(p.home, hours(24 - hour + p.arrive))
        if (p.place.away) return Plan(p.base, about(minutes(25.0), r))
        if (hour < 11) p.lunched = false
        if (!p.lunched && hour > 12 && hour < 14 && r.nextDouble() < 0.5) {
            p.lunched = true
            return Plan(inside(if (r.nextBoolean()) cafe else block, 0, r), about(minutes(25.0), r))
        }
        if (p.place !== p.base) return Plan(p.base, about(minutes(28.0), r))
        val f = p.base.floor
        val x = r.nextDouble()
        return when {
            x < 0.40 -> Plan(inside(block, f, r), about(minutes(8.0), r)) // a colleague
            x < 0.65 -> Plan(Place(block, block.cx + 8 + r.nextDouble() * 4, block.cy + 4, f), about(minutes(4.0), r)) // kitchen
            x < 0.85 -> Plan(inside(block, r.nextInt(block.floors), r), about(minutes(25.0), r)) // a meeting
            x < 0.93 -> Plan(inside(block, 0, r), about(minutes(6.0), r))
            else -> Plan(Place(null, 50 + r.nextDouble() * 50, 74.0, 0), about(minutes(8.0), r)) // out for air
        }
    }
}

/** Seven buildings of different heights, within sight of each other. */
class Campus : World(
    "Several buildings", 340.0, 250.0, listOf(8.0, 118.0, 222.0, 332.0), listOf(8.0, 124.0, 242.0),
) {
    override val lift = 1.7
    override val defaultPeople = 420
    private val tower = add("Office tower", 24.0, 24.0, 100.0, 58.0, 12, 3.5, 7.0, 17.0, 0.5)
    private val low = add("Low offices", 24.0, 74.0, 102.0, 108.0, 4, 3.5, 8.0, 17.0, 0.5)
    private val flats = add("Flats", 136.0, 22.0, 206.0, 40.0, 8, 2.8, 10.0, 16.0, 0.6)
    private val works = add("Workshop", 138.0, 64.0, 204.0, 108.0, 2, 4.5, 9.0, 14.0, 0.3)
    private val hall = add("Community hall", 240.0, 30.0, 296.0, 62.0, 1, 4.5, 9.0, 12.0, 0.2)
    private val clinic = add("Clinic", 240.0, 140.0, 290.0, 176.0, 3, 3.3, 10.0, 17.0, 0.6)
    private val college = add("College", 134.0, 142.0, 208.0, 200.0, 5, 3.6, 9.0, 17.0, 0.5)
    private val jobs = listOf(tower, tower, tower, low, works, clinic, college, college)

    init {
        hubs += HubSite("Community hall", lobby(hall), true)
        hubs += HubSite("College", lobby(college), false)
    }

    override fun settle(p: Person, r: Random) {
        if (r.nextDouble() < 0.3) {
            p.role = if (r.nextDouble() < 0.3) Role.ELDER else Role.RESIDENT
            p.home = inside(flats, r.nextInt(flats.floors), r)
            p.base = p.home
            p.arrive = 7.5 + r.nextDouble()
            p.leave = 22.0
        } else {
            p.role = Role.WORKER
            p.home = Place(null, xs[r.nextInt(4)], if (r.nextBoolean()) ys[0] else ys[2], 0, away = true)
            val b = jobs[r.nextInt(jobs.size)]
            p.base = inside(b, r.nextInt(b.floors), r)
            p.arrive = 8.7 + r.nextGaussian() * 0.4
            p.leave = 17.4 + r.nextGaussian() * 0.7
        }
        p.nearest = hubs.indices.minByOrNull { abs(hubs[it].at.x - p.base.x) + abs(hubs[it].at.y - p.base.y) }!!
    }

    override fun next(p: Person, time: Double, r: Random): Plan {
        val hour = hourOf(time)
        if (hour < p.arrive) return Plan(p.home, hours(p.arrive - hour))
        if (hour > p.leave) return Plan(p.home, hours(24 - hour + p.arrive))
        if (p.place.away) return Plan(p.base, about(minutes(25.0), r))
        if (p.place !== p.base) return Plan(p.base, about(minutes(if (p.role == Role.ELDER) 90.0 else 30.0), r))
        val b = p.base.b!!
        val x = r.nextDouble()
        return when {
            x < 0.45 -> Plan(inside(b, p.base.floor, r), about(minutes(8.0), r))
            x < 0.65 -> Plan(inside(b, r.nextInt(b.floors), r), about(minutes(20.0), r))
            x < 0.78 -> Plan(Place(null, 224 + r.nextDouble() * 90, 78 + r.nextDouble() * 36, 0), about(minutes(15.0), r)) // the green
            x < 0.88 -> Plan(inside(hall, 0, r), about(minutes(20.0), r))
            else -> jobs[r.nextInt(jobs.size)].let { Plan(inside(it, r.nextInt(it.floors), r), about(minutes(35.0), r)) }
        }
    }
}

/** About 1.2 km by 0.9 km: terraces, a high street, tower blocks, a school and a park, on a slope. */
class Town : World("A small town", 1248.0, 880.0, List(13) { it * 104.0 }, List(11) { it * 88.0 }) {
    override val lift = 2.4
    override val defaultPeople = 1100
    private val homes = ArrayList<Building>()
    private val tall = ArrayList<Building>()
    private val shops = ArrayList<Building>()
    private lateinit var club: Building
    private lateinit var pharmacy: Building
    private lateinit var church: Building
    private lateinit var school: Building

    override fun ground(x: Double, y: Double): Double {
        val dx = (x - 950) / 380
        val dy = (y - 230) / 280
        return 16 * Math.exp(-dx * dx - dy * dy) + x * 0.003
    }

    init {
        for (by in 0 until 10) for (bx in 0 until 12) {
            val x = xs[bx]
            val y = ys[by]
            when (bx to by) {
                2 to 4 -> club = add("Community centre", x + 22, y + 18, x + 74, y + 56, 1, 4.5, 9.0, 12.0, 0.2)
                9 to 5 -> pharmacy = add("Pharmacy", x + 30, y + 12, x + 62, y + 34, 2, 3.4, 8.0, 14.0, 0.5)
                6 to 1 -> church = add("Church hall", x + 30, y + 16, x + 66, y + 44, 1, 6.0, 12.0, 12.0, 0.2)
                4 to 7 -> school = add("School", x + 14, y + 14, x + 90, y + 62, 2, 3.6, 9.0, 16.0, 0.5)
                4 to 8, 7 to 7, 8 to 7, 7 to 8, 8 to 8 -> Unit // the school field and the park
                1 to 8, 2 to 8, 10 to 2 ->
                    tall += add("Tower block", x + 34, y + 26, x + 64, y + 54, 13, 2.8, 10.0, 17.0, 0.6)
                1 to 6, 10 to 7 ->
                    tall += add("Flats", x + 14, y + 16, x + 90, y + 32, 5, 2.8, 10.0, 16.0, 0.6)
                4 to 4, 5 to 4, 6 to 4, 7 to 4 -> for (k in 0..3) {
                    shops += add("Shop", x + 10 + k * 21, y + 58, x + 29 + k * 21, y + 80, 3, 3.3, 6.0, 14.0, 0.4)
                    if (k % 2 == 0) shops += add("Shop", x + 10 + k * 21, y + 8, x + 40 + k * 21, y + 28, 2, 3.3, 6.0, 14.0, 0.4)
                }
                else -> for (k in 0..2) for (row in 0..1) {
                    val y0 = if (row == 0) y + 9 else y + 70
                    homes += add("Houses", x + 9 + k * 30, y0, x + 35 + k * 30, y0 + 9, 2, 2.7, 9.0, 8.0, 0.6)
                }
            }
        }
        hubs += HubSite("Community centre", lobby(club), true)
        hubs += HubSite("Pharmacy", lobby(pharmacy), false)
        hubs += HubSite("Church hall", lobby(church), false)
    }

    private fun park(r: Random) = Place(null, 760 + r.nextDouble() * 140, 640 + r.nextDouble() * 120, 0)

    override fun settle(p: Person, r: Random) {
        val b = if (r.nextDouble() < 0.22) tall[r.nextInt(tall.size)] else homes[r.nextInt(homes.size)]
        p.home = inside(b, r.nextInt(b.floors), r)
        val x = r.nextDouble()
        p.role = when {
            x < 0.02 -> Role.RUNNER
            x < 0.20 -> Role.ELDER
            x < 0.34 -> Role.TEEN
            x < 0.64 -> Role.WORKER
            else -> Role.RESIDENT
        }
        p.base = when (p.role) {
            Role.WORKER -> (if (r.nextDouble() < 0.7) shops[r.nextInt(shops.size)] else school)
                .let { inside(it, r.nextInt(it.floors), r) }
            Role.TEEN -> inside(school, r.nextInt(school.floors), r)
            else -> p.home
        }
        p.arrive = 8.4 + r.nextGaussian() * 0.6
        p.leave = if (p.role == Role.TEEN) 15.5 else 17.2 + r.nextGaussian() * 0.5
        if (p.role == Role.RUNNER) p.speed = 4.2
        if (p.role == Role.ELDER) p.speed = 0.9
        p.nearest = hubs.indices.minByOrNull { abs(hubs[it].at.x - p.home.x) + abs(hubs[it].at.y - p.home.y) }!!
    }

    private fun hub(i: Int, r: Random) = inside(hubs[i].at.b!!, 0, r)
    private fun shop(r: Random) = inside(shops[r.nextInt(shops.size)], 0, r)
    private fun friend(p: Person, r: Random) =
        if (p.friends.isEmpty()) p.home else p.friends[r.nextInt(p.friends.size)].home

    override fun next(p: Person, time: Double, r: Random): Plan {
        val hour = hourOf(time)
        val rise = 7 + p.arrive % 1
        if (hour < rise) return Plan(p.home, hours(rise - hour))
        if (hour > 14.5 + rise) return Plan(p.home, hours(24 - hour + rise))
        val x = r.nextDouble()
        return when (p.role) {
            Role.RUNNER -> if (hour in 9.0..18.0) {
                p.round = (p.round + 1) % hubs.size
                Plan(hub(p.round, r), about(minutes(12.0), r))
            } else Plan(p.home, about(minutes(60.0), r))
            Role.ELDER -> when {
                p.place !== p.home -> Plan(p.home, about(minutes(150.0), r))
                x < 0.35 -> Plan(hub(p.nearest, r), about(minutes(30.0), r))
                x < 0.65 -> Plan(shop(r), about(minutes(15.0), r))
                x < 0.85 -> Plan(friend(p, r), about(minutes(50.0), r))
                else -> Plan(park(r), about(minutes(25.0), r))
            }
            Role.WORKER, Role.TEEN -> when {
                hour in p.arrive..p.leave - 0.2 -> when {
                    p.place !== p.base -> Plan(p.base, about(minutes(50.0), r))
                    x < 0.7 -> p.base.b!!.let { Plan(inside(it, r.nextInt(it.floors), r), about(minutes(15.0), r)) }
                    else -> Plan(shop(r), about(minutes(15.0), r))
                }
                p.place !== p.home && x < 0.6 -> Plan(p.home, about(minutes(80.0), r))
                x < 0.75 -> Plan(hub(p.nearest, r), about(minutes(25.0), r))
                x < 0.85 -> Plan(friend(p, r), about(minutes(45.0), r))
                p.role == Role.TEEN -> Plan(park(r), about(minutes(40.0), r))
                else -> Plan(p.home, about(minutes(80.0), r))
            }
            Role.RESIDENT -> when {
                p.place !== p.home && x < 0.6 -> Plan(p.home, about(minutes(90.0), r))
                x < 0.30 -> Plan(hub(if (r.nextDouble() < 0.8) p.nearest else r.nextInt(hubs.size), r), about(minutes(25.0), r))
                x < 0.60 -> Plan(shop(r), about(minutes(20.0), r))
                x < 0.80 -> Plan(friend(p, r), about(minutes(45.0), r))
                else -> Plan(park(r), about(minutes(30.0), r))
            }
        }
    }
}

val WORLDS: List<Pair<String, () -> World>> = listOf(
    "Office" to { Office() }, "Buildings" to { Campus() }, "Town" to { Town() },
)
