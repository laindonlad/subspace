package club.laindon.mesh.sim

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimTest {

    private class Field(vararg boxes: DoubleArray) : World("field", 400.0, 400.0, listOf(0.0, 400.0), listOf(0.0, 400.0)) {
        override val lift = 1.0
        override val defaultPeople = 0
        init { boxes.forEach { add("b", it[0], it[1], it[2], it[3], it[4].toInt(), 3.5, 9.0, 17.0, 0.5) } }
        override fun settle(p: Person, r: Random) = Unit
        override fun next(p: Person, time: Double, r: Random): Plan = Plan(p.place, 60.0)
    }

    private fun at(w: World, x: Double, y: Double, height: Double = CARRY, b: Building? = null) =
        Person(0, Kind.MID).apply { start(Place(null, x, y, 0), w); z = height; this.b = b; this.height = height }

    /** Metres until an ordinary phone at [height], in the open, loses one in the street. */
    private fun range(height: Double): Int {
        val w = Field()
        val r = Radio(w, heightMatters = true, longRange = false)
        return (1..300).last { r.margin(at(w, 20.0, 20.0, height), at(w, 20.0 + it, 20.0), 0.0) >= 0 }
    }

    @Test fun `higher reaches further in the open`() {
        assertTrue(range(CARRY) in 25..80, "street level " + range(CARRY))
        assertTrue(range(10.0) > range(CARRY), "${range(10.0)} against ${range(CARRY)}")
    }

    @Test fun `a concrete floor costs more than open air, and height sees over a roof`() {
        val w = Field(doubleArrayOf(100.0, 100.0, 130.0, 120.0, 8.0), doubleArrayOf(150.0, 100.0, 160.0, 130.0, 2.0))
        val r = Radio(w, true, false)
        val b = w.buildings[0]
        val low = at(w, 110.0, 110.0, b.zOf(1), b)
        val oneUp = at(w, 110.0, 110.0, b.zOf(2), b)
        val along = at(w, 113.5, 110.0, b.zOf(1), b)
        assertTrue(r.margin(low, along, 0.0) - r.margin(low, oneUp, 0.0) in 15.0..19.0)
        val behind = at(w, 175.0, 110.0, 20.0)
        val behindLow = at(w, 175.0, 110.0)
        val over = at(w, 140.0, 110.0, 20.0)
        val overLow = at(w, 140.0, 110.0)
        assertTrue(r.margin(over, behind, 0.0) > r.margin(overLow, behindLow, 0.0) + 15)
    }

    @Test fun `the same seed gives the same day`() {
        fun day() = Sim(Config(site = 0, people = 120, seed = 5)).apply { repeat(6000) { step() } }
        val a = day()
        val b = day()
        assertTrue(a.letters.size > 5)
        assertEquals(a.meshes.map { it.passes to it.delivered }, b.meshes.map { it.passes to it.delivered })
    }

    @Test fun `people stay on the map and inside their buildings`() {
        for (site in WORLDS.indices) {
            val s = Sim(Config(site = site, people = 150))
            repeat(8000) { s.step() }
            for (p in s.people) {
                assertTrue(p.x in -10.0..s.world.w + 10 && p.y in -10.0..s.world.h + 10, "${p.name} at ${p.x},${p.y}")
                p.b?.let { assertTrue(p.x in it.x0 - 1..it.x1 + 1 && p.y in it.y0 - 1..it.y1 + 1 && p.z <= it.top, "${p.name} outside ${it.name}") }
            }
        }
    }

    @Test fun `copies are shared out, never made up`() {
        val s = Sim(Config(site = 1, people = 300, seed = 2))
        repeat(20_000) { s.step() }
        val m = s.meshes[Scheme.SHARE.ordinal]
        // A link that drops between arriving and being counted leaves an extra copy: a few, not many.
        val over = s.letters.count { l ->
            s.members.indices.filter { !s.members[it].isHub && it != l.to }.sumOf { i ->
                m.boxes[i].live[m.letterRec[l.index]]?.takeIf { !it.delivered }?.budget ?: 0
            } > Mesh.SHARES + 8 + 4 // the writer's, and a day's worth from a hub
        }
        assertTrue(over <= s.letters.size / 20, "$over of ${s.letters.size}")
    }
}
