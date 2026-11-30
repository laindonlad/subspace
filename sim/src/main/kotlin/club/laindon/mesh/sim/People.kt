package club.laindon.mesh.sim

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Anything on the map: a person, whether or not their phone takes part, or a hub. */
class Person(val id: Int, val kind: Kind) {
    var name = ""
    var role = Role.RESIDENT
    lateinit var home: Place
    lateinit var base: Place
    lateinit var place: Place
    var arrive = 8.0
    var leave = 17.0
    var lunched = false
    var round = 0
    var nearest = 0
    var speed = 1.3
    var friends: List<Person> = emptyList()

    /** Number within the mesh, or -1 for someone whose phone takes no part. */
    var mid = -1
    var hub = -1
    val isHub get() = hub >= 0

    var x = 0.0
    var y = 0.0
    var z = 0.0

    /** Where they were a step ago, so that the drawing can move smoothly. */
    var px = 0.0
    var py = 0.0
    var pz = 0.0
    var b: Building? = null

    /** Height above the ground outside. */
    var height = CARRY

    /** Off the map, or stopped by the phone's battery saving: either way the radio is off. */
    var onAir = false
    var asleep = false
    var wakeAt = 0.0
    var stillSince = 0.0

    /** Since the radio last looked. */
    var moved = true

    /** dB lost to whoever is carrying it: in a hand, a pocket or a bag. */
    var body = 5.0
    var longRange = false
    var barometer = false

    /** How wrong this phone is about its own height, in metres. */
    var heightError = 0.0

    /** Fresh meetings, fading over an hour: how well placed this phone is to spread things. */
    var reach = 0.0
    var degree = 0

    private var ways: List<Way> = emptyList()
    private var step = 0
    private var until = 0.0
    private var stay = 0.0
    private var going: Place? = null

    val walking get() = going != null

    fun start(at: Place, world: World) {
        place = at
        x = at.x; y = at.y; z = world.zAt(at); b = at.b
        px = x; py = y; pz = z
        height = z - (b?.base ?: world.ground(x, y))
    }

    fun move(now: Double, dt: Double, world: World, r: Random) {
        px = x; py = y; pz = z
        if (isHub) return
        if (going == null) {
            if (now < until) return
            val plan = world.next(this, now, r)
            if (plan.to === place) {
                until = now + max(60.0, plan.stay)
                return
            }
            ways = world.path(place, plan.to, r)
            step = 0
            stay = plan.stay
            going = plan.to
        }
        var left = dt
        while (left > 0 && step < ways.size) {
            val w = ways[step]
            val dx = w.x - x
            val dy = w.y - y
            val dz = w.z - z
            // Stairs are slow, and lifts need power.
            val secs = max(sqrt(dx * dx + dy * dy) / speed, if (w.b != null) abs(dz) / 0.35 else 0.0)
            b = w.b
            if (secs <= left) {
                x = w.x; y = w.y; z = w.z
                left -= secs
                step++
            } else {
                val f = left / secs
                x += dx * f; y += dy * f; z += dz * f
                left = 0.0
            }
        }
        if (b == null) z = world.ground(x, y) + CARRY
        height = z - (b?.base ?: world.ground(x, y))
        moved = true
        stillSince = now
        if (step >= ways.size) {
            place = going!!
            going = null
            until = now + stay
        }
    }

    /** What the phone itself would report as its height above ground, errors and all. */
    fun measuredHeight(): Double = (height + heightError).coerceAtLeast(0.0)
}
