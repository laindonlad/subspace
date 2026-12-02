package club.laindon.mesh.sim

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Settings
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.SecretStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.desktop.store.SqliteStore
import club.laindon.mesh.sync.SyncEngine
import club.laindon.mesh.transport.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The model of "today's app" against the app: the same meetings must leave the same copies. */
class ParityTest {

    private class TestSettings(override var isHub: Boolean) : Settings {
        override var displayName = "n"
        override var serviceEnabled = true
        override var courierCapBytes = 50L * 1024 * 1024
        override var courierDays = 0
        override var expiryDays = 30
        override var homeHub = ""
        override var homeHubAt = 0L
        override var blockedAt = 0L
        override var rooms = ""
        override var ownedRooms = ""
        override var blockedDevices = ""
        override var deviceId = ""
        override var copies = Mailbox.SHARES
        override var joinedAt = 0L
        override var seenVersion = 0
        override var seenVersionAt = 0L
    }

    private class Node(hub: Boolean) {
        val store = SqliteStore(File(Files.createTempDirectory("subspace-sim").toFile(), "mesh.db"))
        val settings = TestSettings(hub)
        val mailbox = Mailbox(
            store.records, store.contacts, settings,
            Identity.load(object : SecretStore {
                private val kept = HashMap<String, String>()
                override fun get(key: String) = kept[key]
                override fun putAll(values: Map<String, String>) = kept.putAll(values)
            }),
        )
        val id get() = mailbox.mailboxId
    }

    private fun meet(a: Node, b: Node) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val open = AtomicBoolean(true)
        val ends = arrayOfNulls<SyncEngine>(2)
        val wires = List(2) { Executors.newSingleThreadExecutor() }
        val up = CountDownLatch(1)
        fun side(mine: Int) = object : Transport {
            override val name = "test"
            override fun start(advertiseAs: String, listener: Transport.Listener) = Unit
            override fun stop() = Unit
            override fun send(peerId: String, frame: ByteArray) {
                runCatching { wires[mine].execute { up.await(); if (open.get()) ends[1 - mine]!!.onFrame("x", frame) } }
            }
            override fun disconnect(peerId: String) {
                if (open.getAndSet(false)) ends[1 - mine]!!.onPeerLost("x")
            }
        }
        listOf(a, b).forEachIndexed { i, n -> ends[i] = SyncEngine(n.mailbox, side(i), scope).also { it.iAmHub = n.settings.isHub } }
        listOf(b, a).forEachIndexed { i, peer -> ends[i]!!.onPeerConnected(Transport.Peer("x", "", peer.settings.isHub, "")) }
        up.countDown()
        withTimeout(60_000) { while (open.get()) delay(5) }
        delay(60)
        wires.forEach { it.shutdown() }
    }

    private class TestEnv(override val size: Int, override val hubs: List<Int>, val homes: Boolean) : Env {
        override var now = 1000.0
        override fun homeHub(who: Int) = if (homes && who >= hubs.size && who % 3 != 0) hubs[who % hubs.size] else -1
        override fun knowsHome(holder: Int, who: Int) = holder == who || (holder * 7 + who) % 3 == 0
        override fun person(i: Int): Person? = null
        override fun links(i: Int): List<Link> = emptyList()
        override val links: List<Link> = emptyList()
    }

    private fun compare(seed: Long, homes: Boolean) = runBlocking<Unit> {
        val hubs = 3
        val n = 15
        val env = TestEnv(n, List(hubs) { it }, homes)
        val mesh = Mesh(Scheme.NOW, env, seed)
        val nodes = List(n) { Node(it < hubs) }
        for (a in nodes.indices) for (b in nodes.indices) if (a != b) {
            val c = nodes[a].mailbox.addContactFromString(nodes[b].mailbox.me.contactString("n$b"), false).getOrThrow()
            val knows = a < hubs || env.knowsHome(a, b)
            nodes[a].store.contacts.put(
                c.copy(
                    isHub = b < hubs,
                    homeHub = env.homeHub(b).takeIf { it >= 0 && knows }?.let { nodes[it].id },
                    homeHubAt = System.currentTimeMillis(),
                )
            )
        }
        val r = Random(seed)
        val letters = ArrayList<Letter>()
        val real = ArrayList<MeshRecord>()
        repeat(90) { turn ->
            if (turn < 24) {
                val from = r.nextInt(n)
                val to = (from + 1 + r.nextInt(n - 1)) % n
                val l = Letter(letters.size, from, to, 500, env.now, false)
                letters += l
                mesh.write(l)
                real += nodes[from].mailbox.compose(nodes[from].mailbox.contact(nodes[to].id)!!, "m$turn").getOrThrow()
            }
            val a = r.nextInt(n)
            val b = (a + 1 + r.nextInt(n - 1)) % n
            // Twice: whether a receipt written during the first exchange makes it into that exchange
            // depends on which side was quicker.
            repeat(2) { meet(nodes[a], nodes[b]); mesh.meetNow(a, b); env.now += 1 }
            for (l in letters) for (i in nodes.indices) {
                val rec = mesh.letterRec[l.index]
                val receipt = mesh.recs[rec].receipt
                val at = "seed $seed homes $homes turn $turn meeting $a-$b letter ${l.index} (${l.from} to ${l.to}) at $i"
                assertEquals(
                    nodes[i].store.records.byId(real[l.index].id) != null, mesh.boxes[i].live.containsKey(rec), "copy: $at",
                )
                assertEquals(
                    nodes[i].store.records.receiptsFor(real[l.index].id).isNotEmpty(),
                    receipt >= 0 && mesh.boxes[i].live.containsKey(receipt), "receipt: $at",
                )
            }
        }
        assertTrue(mesh.delivered > 5, "a test that delivers nothing proves nothing")
    }

    @Test fun `the model leaves the same copies as the app, with no home hubs`() { for (s in 1L..3) compare(s, false) }

    @Test fun `and with home hubs, bands and part delivery`() { for (s in 4L..7) compare(s, true) }
}
