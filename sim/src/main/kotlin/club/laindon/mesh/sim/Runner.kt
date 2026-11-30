package club.laindon.mesh.sim

import java.util.Random
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** What the map colours people by. */
enum class Show(val label: String) {
    MESSAGE("One message"), LOAD("All messages"), HEIGHT("Height"), PHONE("Phone type")
}

/** Keeps a simulation going at a chosen speed. Everything that reads [sim] holds [lock]. */
class Runner(config: Config) {
    val lock = ReentrantLock()
    var sim = Sim(config)
        private set

    @Volatile var speed = 30.0
    @Volatile var playing = true
    @Volatile var actual = 0.0
    @Volatile var loading: String? = "Getting everyone to where they spend the morning…"

    /** How far into the current step the drawing should be, 0 to 1. */
    @Volatile var fraction = 1.0
    @Volatile var shown = Scheme.NOW
    @Volatile var show = Show.MESSAGE

    /** The message being followed, or -1. */
    @Volatile var followed = -1

    /** Who the next message comes from. */
    @Volatile var chosen: Person? = null
    private val pick = Random()
    private var job = 0

    fun load(config: Config) {
        loading = "Getting everyone to where they spend the morning…"
        val mine = lock.withLock { ++job }
        thread(isDaemon = true) {
            val fresh = Sim(config)
            while (fresh.now < WATCH_FROM && job == mine) fresh.step()
            lock.withLock {
                if (job != mine) return@thread
                sim = fresh
                chosen = null
                followed = -1
                shown(shown)
                sendOne()
                loading = null
            }
        }
    }

    fun shown(s: Scheme) = lock.withLock {
        shown = s
        sim.meshes.forEach { it.fresh = if (it.scheme == s) ArrayList() else null }
    }

    /** From the chosen person, or from anyone who is here. */
    fun sendOne() = lock.withLock {
        val here = sim.members.filter { !it.isHub && it.onAir && it.friends.isNotEmpty() }
        val from = chosen?.takeIf { it.mid >= 0 && !it.isHub && it.friends.isNotEmpty() }
            ?: here.ifEmpty { null }?.let { it[pick.nextInt(it.size)] } ?: return@withLock
        // Someone well away from them makes the better show.
        val to = from.friends.filter { it.onAir }.ifEmpty { from.friends }.maxByOrNull { sim.distance(from, it) }!!
        followed = sim.send(from, to)
        show = Show.MESSAGE
    }

    fun postNotice() = lock.withLock {
        followed = sim.notice(sim.members[0])
        show = Show.MESSAGE
    }

    fun start() = thread(isDaemon = true, name = "simulation") {
        var owed = 0.0
        var last = System.nanoTime()
        var since = last
        var done = 0
        while (true) {
            val t = System.nanoTime()
            val secs = ((t - last) / 1e9).coerceAtMost(0.1)
            last = t
            if (playing && loading == null) {
                owed += secs * speed
                val stop = t + 22_000_000
                while (owed >= Sim.DT) {
                    if (System.nanoTime() > stop) { owed = 0.0; break } // as fast as this PC goes
                    lock.withLock { sim.step() }
                    owed -= Sim.DT
                    done++
                }
                fraction = if (speed < 20) owed / Sim.DT else 1.0
            }
            if (t - since > 500_000_000) {
                actual = done * Sim.DT / ((t - since) / 1e9)
                done = 0
                since = t
            }
            Thread.sleep(4)
        }
    }

    companion object {
        const val WATCH_FROM = 10 * 3600.0
    }
}
