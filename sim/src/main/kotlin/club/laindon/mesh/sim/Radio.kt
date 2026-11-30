package club.laindon.mesh.sim

import java.util.Random
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

const val SHADOW_DB = 4.0
const val MAX_RANGE = 320.0
const val CODED_GAIN_DB = 9.0
private const val FADE_DB = 5.0
private const val CLUTTER_M = 3.0
private const val CLUTTER_DB = 0.08
private const val WAVELENGTH = 0.125

/** Two devices that have come near each other. One object per pair, with a slot for each scheme. */
class Link(val a: Person, val b: Person, schemes: Int, seed: Long) {
    var up = false
    var margin = 0.0
    var coded = false
    var foundAt = 0.0
    var lastUp = -1e9
    val notBefore = DoubleArray(schemes)
    val meetings = IntArray(schemes)
    val busy = BooleanArray(schemes)

    /** Furniture, weather, how it is held: the part of a link's strength that is just luck. */
    val shadow: Double = Random(seed).apply { nextDouble() }.nextGaussian() * SHADOW_DB
}

/**
 * Will two phones hear each other? Nothing here says "high is good". Height only matters through
 * three things that are true of 2.4 GHz radio: the ground reflection, which cuts in sooner for low
 * antennas; the cars, fences and people that fill the bottom few metres; and whether the straight
 * line clears the rooftops. Against that, every concrete floor between two people costs 17 dB.
 */
class Radio(private val world: World, private val heightMatters: Boolean, private val longRange: Boolean) {

    fun canTalk(a: Person, b: Person): Boolean = when {
        a.kind == Kind.HUB_PC && b.kind == Kind.HUB_PC -> false // two PCs cannot meet over the air
        a.kind == Kind.NO_PLAY || b.kind == Kind.NO_PLAY -> a.kind == Kind.HUB_PC || b.kind == Kind.HUB_PC
        else -> true
    }

    fun coded(a: Person, b: Person) = longRange && a.longRange && b.longRange

    /** The weaker direction decides, because a meeting needs both. */
    private fun budget(a: Person, b: Person) =
        min(a.kind.tx - b.kind.sens, b.kind.tx - a.kind.sens) - a.body - b.body - FADE_DB

    /** dB to spare on an ordinary link. Below zero is out of range, though a coded pair reaches -9. */
    fun margin(a: Person, b: Person, shadow: Double): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val flat2 = dx * dx + dy * dy
        if (flat2 > MAX_RANGE * MAX_RANGE) return OUT
        val sameBuilding = a.b != null && a.b === b.b
        var az = a.z
        var bz = b.z
        val ga = a.b?.base ?: world.ground(a.x, a.y)
        val gb = b.b?.base ?: world.ground(b.x, b.y)
        if (!heightMatters && !sameBuilding) {
            az = ga + CARRY
            bz = gb + CARRY
        }
        val d = max(1.0, sqrt(flat2 + (az - bz) * (az - bz)))
        val room = budget(a, b) + shadow
        var loss = 40.2 + 20 * log10(d)
        if (loss > room + CODED_GAIN_DB) return OUT

        if (!sameBuilding) {
            // Standing on a hill is height too, as seen from the bottom of it.
            val ha = max(0.5, max(az - ga, az - gb))
            val hb = max(0.5, max(bz - gb, bz - ga))
            val bend = 4 * ha * hb / WAVELENGTH
            if (d > bend) loss += 20 * log10(d / bend)
            loss += CLUTTER_DB * d * below(az - ga, bz - gb)
            if (loss > room + CODED_GAIN_DB) return OUT
            for (i in 1..4) {
                val f = i / 5.0
                if (world.ground(a.x - dx * f, a.y - dy * f) > az + (bz - az) * f) {
                    loss += 12 // over the brow of a hill
                    break
                }
            }
        }
        return room - loss - world.blocked(a.x, a.y, az, b.x, b.y, bz)
    }

    /** How much of the path runs through the clutter near the ground. */
    private fun below(h1: Double, h2: Double): Double {
        val lo = min(h1, h2)
        val hi = max(h1, h2)
        return if (hi <= CLUTTER_M) 1.0 else if (lo >= CLUTTER_M) 0.0 else (CLUTTER_M - lo) / (hi - lo)
    }

    companion object {
        const val OUT = -99.0

        /** Kilobytes a second the app gets, [seconds] into the meeting. */
        fun rate(l: Link, seconds: Double): Double {
            if (l.coded) return 8.0 * ((l.margin + CODED_GAIN_DB) / 9.0).coerceIn(0.25, 1.0)
            // Two good phones close together are moved up to Wi-Fi after a few seconds.
            if (l.a.kind.wifi && l.b.kind.wifi && l.margin > 25 && seconds > 6) return 900.0
            return min(l.a.kind.kbs, l.b.kind.kbs) * (l.margin / 15.0).coerceIn(0.12, 1.0)
        }
    }
}
