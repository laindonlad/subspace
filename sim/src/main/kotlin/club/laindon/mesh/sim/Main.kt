package club.laindon.mesh.sim

import java.util.stream.IntStream

/**
 * subspace-sim                        the window
 * subspace-sim batch [days] [seeds] [quick]   every site, no window, results as a table
 * subspace-sim range                  how far two phones reach, by height, in the open and from a window
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "batch" -> batch(args.getOrNull(1)?.toDouble() ?: 2.0, args.getOrNull(2)?.toInt() ?: 3, args.getOrNull(3) == "quick")
        "range" -> range()
        else -> window(args)
    }
}

private fun batch(days: Double, seeds: Int, quick: Boolean) {
    val settings = listOf(
        "as set" to Config(),
        "a relay on the tallest roofs" to Config(roofRelays = true),
        "no long-range phones" to Config(longRange = false),
        "1 in 4 install it" to Config(adoption = 0.25),
    ).take(if (quick) 1 else 4)
    for (site in WORLDS.indices) for ((name, base) in settings) {
        val sims = IntStream.range(0, seeds).parallel().mapToObj { s ->
            Sim(base.copy(site = site, seed = 100L + s)).also { sim -> repeat((days * 86_400).toInt()) { sim.step() } }
        }.toList()
        println()
        println("## " + sims[0].world.title + ", " + name + ": " + sims[0].members.size + " devices, about " +
            sims.sumOf { it.letters.size } / seeds + " messages over " + days + " days")
        println("%-22s %10s %8s %8s %9s %8s %7s %7s %9s".format("scheme", "delivered", "median", "90%", "copies", "MB/dev", "lists", "busy", "stored/dev"))
        for (s in Scheme.entries) {
            val ms = sims.map { it to it.meshes[s.ordinal] }
            fun avg(f: (Sim, Mesh) -> Double) = ms.map { (a, b) -> f(a, b) }.average()
            println(
                "%-22s %9.1f%% %7.0fm %7.0fm %9.1f %8.1f %6.0f%% %6.1f%% %9.0f".format(
                    s.label,
                    avg { _, m -> 100.0 * m.delivered / m.mail },
                    avg { _, m -> m.waits.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] / 60 } },
                    avg { _, m -> m.waits.sorted().let { if (it.isEmpty()) 0.0 else it[it.size * 9 / 10] / 60 } },
                    avg { _, m -> m.passes.toDouble() / m.mail },
                    avg { a, m -> m.bytes / 1e6 / a.members.size },
                    avg { _, m -> 100 * m.listBytes / m.bytes },
                    avg { a, m -> 100 * a.busy(m) },
                    avg { a, m -> m.stored.toDouble() / a.members.size },
                )
            )
        }
        println("by height:  " + BAND_LABELS.indices.joinToString("   ") { b ->
            val t = sims.sumOf { it.bandTime[b] }
            BAND_LABELS[b] + (if (t < 3600) " none" else
                ": %.1f in range, %.2f past a wall, %.1f new/h, passes on %.2f/h (%s), %.2f/h (%s)".format(
                    sims.sumOf { it.bandRange[b] } / t, sims.sumOf { it.bandAcross[b] } / t, sims.sumOf { it.bandMeet[b] } / t * 3600,
                    sims.sumOf { it.bandPassed[0][b] } / t * 3600, "before",
                    sims.sumOf { it.bandPassed[1][b] } / t * 3600, "now",
                ))
        })
    }
}

/** Flat ground and one block, 12 storeys of 3 m: nothing else in the way. */
private class Bare : World("bare", 800.0, 400.0, listOf(0.0, 800.0), listOf(0.0, 400.0)) {
    override val lift = 1.0
    override val defaultPeople = 0
    val block = add("block", 20.0, 100.0, 60.0, 140.0, 12, 3.0, 7.0, 17.0, 0.5)
    override fun settle(p: Person, r: java.util.Random) = Unit
    override fun next(p: Person, time: Double, r: java.util.Random) = Plan(p.place, 60.0)
}

private fun range() {
    val w = Bare()
    val radio = Radio(w, heightMatters = true, longRange = true)
    fun phone(k: Kind, x: Double, y: Double, z: Double, b: Building?) =
        Person(0, k).apply { start(Place(null, x, y, 0), w); this.z = z; this.b = b; longRange = k == Kind.FLAGSHIP }
    fun reach(k: Kind, x: Double, y: Double, z: Double, b: Building?, other: Double): Int {
        val a = phone(k, x, y, z, b)
        // From the face of the block outwards along the ground.
        return (1..250).lastOrNull { d ->
            val o = phone(k, 60.0 + d, y, other, null)
            radio.margin(a, o, 0.0) >= if (radio.coded(a, o)) -CODED_GAIN_DB else 0.0
        } ?: 0
    }
    println("Metres along the ground, before the link goes. Phone in the street at 1.1 m unless it says otherwise.")
    println("%-22s %7s %16s %16s %16s %18s".format("phones", "height", "in the open", "1 m from window", "8 m from window", "open, both high"))
    for (k in listOf(Kind.OLD, Kind.MID, Kind.FLAGSHIP)) for (floor in listOf(0, 1, 2, 4, 6, 9, 11)) {
        val z = w.block.zOf(floor)
        println("%-22s %5.1f m %16d %16d %16d %18d".format(
            k.label, z, reach(k, 60.0, 300.0, z, null, CARRY), reach(k, 59.0, 120.0, z, w.block, CARRY),
            reach(k, 52.0, 120.0, z, w.block, CARRY), reach(k, 60.0, 300.0, z, null, z),
        ))
    }
}
