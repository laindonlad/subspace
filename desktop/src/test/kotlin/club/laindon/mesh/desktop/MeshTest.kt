package club.laindon.mesh.desktop

import club.laindon.mesh.Version
import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.People
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.core.Routes
import club.laindon.mesh.core.Settings
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.SecretStore
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.hub.AppDownload
import club.laindon.mesh.hub.HubWebServer
import club.laindon.mesh.desktop.store.SqliteStore
import club.laindon.mesh.proto.HeldFilter
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.sync.SyncEngine
import club.laindon.mesh.transport.Transport
import club.laindon.mesh.update.Updates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real mailbox, store and exchange, with the radio replaced by a queue. */
class MeshTest {

    private class TestSettings(override var isHub: Boolean) : Settings {
        override var displayName = ""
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

    private class Node(val label: String, hub: Boolean = false) {
        val store = SqliteStore(
            File(Files.createTempDirectory("subspace-test").toFile().apply { deleteOnExit() }, "mesh.db")
        )
        val settings = TestSettings(hub).apply { displayName = label }
        val mailbox = Mailbox(
            store.records, store.contacts, settings,
            Identity.load(object : SecretStore {
                private val kept = HashMap<String, String>()
                override fun get(key: String) = kept[key]
                override fun putAll(values: Map<String, String>) = kept.putAll(values)
            }),
        )
        val id get() = mailbox.mailboxId
        suspend fun holds(record: String) = store.records.byId(record) != null
        suspend fun knows(other: Node, confirmed: Boolean = false) =
            mailbox.addContactFromString(other.mailbox.me.contactString(other.label), confirmed).getOrThrow()
        suspend fun hasVisited(hub: Node, daysAgo: Long = 0) {
            knows(hub)
            store.contacts.put(
                store.contacts.byId(hub.id)!!.copy(
                    isHub = true,
                    lastMet = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(daysAgo),
                )
            )
        }
    }

    /** Two nodes meet; frames are checked against the real limit and dropped if the link is down. */
    private fun meet(
        a: Node,
        b: Node,
        oldB: Boolean = false,
        aheadB: Int = 0,
        onFrame: (ByteArray) -> Unit = {},
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        var tooBig = 0
        val ends = arrayOfNulls<SyncEngine>(2)
        val wires = List(2) { Executors.newSingleThreadExecutor() }
        // Neither end hears anything until both know they are connected.
        val up = java.util.concurrent.CountDownLatch(1)
        fun side(mine: Int) = object : Transport {
            override val name = "test"
            override fun start(advertiseAs: String, listener: Transport.Listener) = Unit
            override fun stop() = Unit
            override fun send(peerId: String, frame: ByteArray) {
                if (frame.size > Wire.MAX_FRAME_BYTES) { tooBig++; return }
                onFrame(frame)
                runCatching { wires[mine].execute { up.await(); if (open.get()) ends[1 - mine]!!.onFrame("x", frame) } }
            }
            // Harsh on purpose: whatever is still on its way is lost, as with Nearby.
            override fun disconnect(peerId: String) {
                if (open.getAndSet(false)) {
                    ends[1 - mine]!!.onPeerLost("x")
                }
            }
        }
        listOf(a, b).forEachIndexed { i, n ->
            // The second can be a version from before 0.13, or one not published yet.
            ends[i] = SyncEngine(
                n.mailbox, side(i), scope,
                revision = if (i == 1 && oldB) 2 else Wire.REVISION,
                build = Version.CODE + (if (i == 1) aheadB else 0),
            ).also { it.iAmHub = n.settings.isHub }
        }
        listOf(a to b, b to a).forEachIndexed { i, (_, peer) ->
            ends[i]!!.onPeerConnected(Transport.Peer("x", "", peer.settings.isHub, ""))
        }
        up.countDown()
        withTimeout(60_000) { while (open.get()) delay(5) }
        delay(100) // the side that was hung up on finishes what it has
        assertEquals(0, ends.sumOf { it!!.connectedPeers })
        assertEquals(0, tooBig, "frames over the limit")
        wires.forEach { it.shutdown() }
    }

    private suspend fun write(from: Node, to: Node, text: String = "hello"): MeshRecord =
        from.mailbox.compose(from.knows(to), text).getOrThrow()

    private suspend fun inbox(n: Node) = n.mailbox.inbox().first()

    private fun days(n: Long) = TimeUnit.DAYS.toMillis(n)

    /**
     * A record as it looks after this device has been holding it for a while. `receivedAt` is local
     * and never sent, so `ingest` keeps whatever it is given: backdating it here is what lets a
     * test reach [Mailbox.sweep]'s decision without waiting a week.
     */
    private fun MeshRecord.carriedFor(ago: Long) =
        copy(text = null, receivedAt = System.currentTimeMillis() - ago)

    // ---- names, favourites and who is offered ------------------------------

    private suspend fun nameOf(other: Node, at: Node) = at.store.contacts.byId(other.id)?.name

    @Test
    fun `a name added later replaces the code people already know`() = runBlocking {
        val alice = Node("")
        val bob = Node("Bob")
        listOf(alice, bob).forEach { it.mailbox.announce() }
        meet(alice, bob)
        assertEquals(alice.mailbox.me.shortCode, nameOf(alice, bob))

        assertEquals("Alice", alice.mailbox.setName("  Alice\n"))
        meet(alice, bob)
        assertEquals("Alice", nameOf(alice, bob))

        // And again, since nobody has vouched for the first one.
        alice.mailbox.setName("Alice B")
        meet(alice, bob)
        assertEquals("Alice B", nameOf(alice, bob))

        // Taking the name away does not take it from those who know it.
        alice.mailbox.setName("")
        meet(alice, bob)
        assertEquals("Alice B", nameOf(alice, bob))
    }

    @Test
    fun `a later name reaches people by way of somebody else`() = runBlocking {
        val alice = Node("")
        val bob = Node("Bob")
        val carol = Node("Carol")
        listOf(alice, bob, carol).forEach { it.mailbox.announce() }
        meet(alice, bob)
        meet(bob, carol)
        assertEquals(alice.mailbox.me.shortCode, nameOf(alice, carol))
        alice.mailbox.setName("Alice")
        meet(alice, bob)
        meet(bob, carol)
        assertEquals("Alice", nameOf(alice, carol))
    }

    @Test
    fun `a confirmed name is not changed over the air, unless it was only a code`() = runBlocking {
        val alice = Node("Alice")
        val bob = Node("Bob")
        val plain = Node("")
        bob.knows(alice, confirmed = true)
        bob.mailbox.addContactFromString(plain.mailbox.me.contactString(""), confirmed = true).getOrThrow()
        alice.mailbox.setName("Mallory")
        plain.mailbox.setName("Pat")
        meet(alice, bob)
        meet(plain, bob)
        assertEquals("Alice", nameOf(alice, bob))
        assertEquals("Pat", nameOf(plain, bob))
        assertTrue(bob.store.contacts.byId(plain.id)!!.confirmed)
    }

    @Test
    fun `an older announcement does not bring an old name back`() = runBlocking {
        val alice = Node("Old")
        val bob = Node("Bob")
        alice.mailbox.announce()
        val old = alice.store.records.ownOfKind(alice.id, MeshRecord.KIND_KEYREG, 0).single()
        delay(5)
        alice.mailbox.setName("New")
        val new = alice.store.records.ownOfKind(alice.id, MeshRecord.KIND_KEYREG, 0).single()
        bob.mailbox.ingest(new)
        bob.mailbox.ingest(old)
        assertEquals("New", nameOf(alice, bob))
    }

    @Test
    fun `a name announced before the update is picked up at the next sweep`() = runBlocking {
        val alice = Node("Alice")
        val bob = Node("Bob")
        alice.mailbox.announce()
        bob.mailbox.ingest(alice.store.records.ownOfKind(alice.id, MeshRecord.KIND_KEYREG, 0).single())
        val c = bob.store.contacts.byId(alice.id)!!
        bob.store.contacts.put(c.copy(name = alice.mailbox.me.shortCode))
        bob.mailbox.sweep()
        assertEquals("Alice", nameOf(alice, bob))
    }

    private suspend fun offered(at: Node) = at.mailbox.people().first().map { it.mailboxId }

    /** As though [other] had last been met that long ago. */
    private suspend fun lastMetAgo(at: Node, other: Node, ago: Long) {
        val then = System.currentTimeMillis() - ago
        at.store.contacts.delete(other.id)
        val keys = other.mailbox.me
        at.store.contacts.put(
            Contact(other.id, other.label, keys.signPublic, keys.boxPublic, addedAt = then, lastSeen = People.day(then))
        )
    }

    @Test
    fun `someone not seen for thirty days is left off, and comes back when met`() = runBlocking {
        val bob = Node("Bob")
        val alice = Node("Alice")
        lastMetAgo(bob, alice, days(30))
        assertEquals(listOf(alice.id), offered(bob))
        lastMetAgo(bob, alice, days(31))
        assertEquals(emptyList(), offered(bob))

        // Their keys stay, so what they write still verifies and can be answered.
        bob.mailbox.sweep()
        assertEquals(0L, bob.store.contacts.byId(alice.id)!!.lastSeen)
        val mail = write(alice, bob)
        assertEquals(Mailbox.Ingest.NEW, bob.mailbox.ingest(mail))
        assertTrue(inbox(bob).single().verified)
        assertEquals(listOf(alice.id), offered(bob), "heard from")

        lastMetAgo(bob, alice, days(40))
        meet(alice, bob)
        assertEquals(listOf(alice.id), offered(bob), "met")
        val seen = bob.store.contacts.byId(alice.id)!!.lastSeen
        assertEquals(People.day(System.currentTimeMillis()), seen, "the day, and not the time")
    }

    @Test
    fun `favourites and confirmed people are never left off`() = runBlocking {
        val bob = Node("Bob")
        val alice = Node("Alice")
        lastMetAgo(bob, alice, days(90))
        bob.mailbox.setFavourite(alice.id, true)
        assertEquals(listOf(alice.id), offered(bob))
        assertFalse(bob.store.contacts.byId(alice.id)!!.trusted, "a star vouches for nobody")
        bob.mailbox.setFavourite(alice.id, false)
        assertEquals(emptyList(), offered(bob))
        bob.mailbox.confirmContact(alice.id)
        assertEquals(listOf(alice.id), offered(bob))
    }

    @Test
    fun `a hub notes no visit, and leaves nobody off`() = runBlocking {
        val hub = Node("Hub", hub = true)
        val alice = Node("Alice")
        lastMetAgo(hub, alice, days(90))
        meet(alice, hub)
        hub.mailbox.sweep()
        assertEquals(0L, hub.store.contacts.byId(alice.id)!!.lastSeen)
        assertEquals(listOf(alice.id), offered(hub))
    }

    @Test
    fun `someone forgotten is off the list, even on a hub, until met again`() = runBlocking {
        for (isHub in listOf(false, true)) {
            val bob = Node("Bob", hub = isHub)
            val alice = Node("Alice")
            bob.knows(alice, confirmed = true)
            bob.mailbox.setFavourite(alice.id, true)
            bob.mailbox.forgetContact(alice.id)
            assertEquals(emptyList(), offered(bob), "neither a tick nor a star keeps them")

            // An old announcement passed on by somebody else is not them being about.
            alice.mailbox.announce()
            bob.mailbox.ingest(alice.store.records.ownOfKind(alice.id, MeshRecord.KIND_KEYREG, 0).single())
            assertEquals(emptyList(), offered(bob))

            // The keys stay: what they write still verifies, and writing brings them back.
            assertEquals(Mailbox.Ingest.NEW, bob.mailbox.ingest(write(alice, bob)))
            assertTrue(inbox(bob).single().verified)
            assertEquals(listOf(alice.id), offered(bob), "wrote to us")
            assertTrue(bob.store.contacts.byId(alice.id)!!.confirmed, "and still confirmed")

            bob.mailbox.forgetContact(alice.id)
            meet(alice, bob)
            assertEquals(listOf(alice.id), offered(bob), "met")
        }
    }

    @Test
    fun `clearing people met nearby keeps the confirmed and the starred`() = runBlocking {
        val bob = Node("Bob")
        val (ann, cat, dan) = listOf("Ann", "Cat", "Dan").map { Node(it) }
        ann.mailbox.announce()
        listOf(ann, cat, dan).forEach { bob.knows(it) }
        bob.mailbox.confirmContact(cat.id)
        bob.mailbox.setFavourite(dan.id, true)
        assertEquals(1, bob.mailbox.forgetMetNearby())
        assertEquals(setOf(cat.id, dan.id), offered(bob).toSet())
        assertEquals(0, bob.mailbox.forgetMetNearby(), "nothing left to clear")
        assertTrue(bob.store.contacts.byId(ann.id) != null, "forgotten, not deleted")
        meet(ann, bob)
        assertEquals(setOf(ann.id, cat.id, dan.id), offered(bob).toSet())
    }

    @Test
    fun `carrying mail leaves no note of who wrote it, and a clock ahead does not count`() = runBlocking {
        val bob = Node("Bob")
        val alice = Node("Alice")
        val carol = Node("Carol")
        lastMetAgo(bob, alice, days(40))
        assertEquals(Mailbox.Ingest.NEW, bob.mailbox.ingest(write(alice, carol)))
        assertEquals(emptyList(), offered(bob))
        assertEquals(Mailbox.Ingest.NEW, bob.mailbox.ingest(alice.mailbox.postNotice("here")))
        assertEquals(listOf(alice.id), offered(bob))
        assertTrue(bob.store.contacts.byId(alice.id)!!.lastSeen <= System.currentTimeMillis())
    }

    @Test
    fun `only favourites are shown until a search or everyone is asked for`() {
        fun person(n: Int, name: String, star: Boolean = false) =
            Contact((n + 1).toString(16).repeat(32), name, ByteArray(0), ByteArray(0), favourite = star)
        val names = listOf("Ann Lee", "Bob", "Cat", "Dan", "Eve", "Fay Lee")
        val people = names.mapIndexed { i, n -> person(i, n, star = n == "Fay Lee") }
        fun rows(query: String = "", everyone: Boolean = false, chosen: String? = null) =
            People.offer(people, query, everyone, chosen).map { it.name }

        assertEquals(listOf("Fay Lee"), rows())
        assertEquals(listOf("Fay Lee", "Bob"), rows(chosen = people[1].mailboxId))
        assertEquals(listOf("Fay Lee", "Ann Lee"), rows("lee"))
        assertEquals(listOf("Ann Lee"), rows(" LEE  an "))
        assertEquals(listOf("Fay Lee", "Ann Lee"), rows("l"), "and not everyone, by the LDN- of their codes")
        assertEquals(emptyList(), rows("zed"))
        assertEquals(listOf("Bob"), rows("zed", chosen = people[1].mailboxId), "never sent out of sight")
        assertEquals(listOf("Fay Lee") + names.dropLast(1), rows(everyone = true))
        assertEquals(listOf("Bob"), rows(Identity.shortCodeFor(people[1].mailboxId)))

        // With no favourites, a short list is simply shown.
        val plain = people.map { it.copy(favourite = false) }
        assertEquals(5, People.offer(plain.take(5), "", false, null).size)
        assertEquals(0, People.offer(plain, "", false, null).size)
    }

    @Test
    fun `a database from before favourites keeps its contacts, all of them offered`() = runBlocking {
        val file = File(Files.createTempDirectory("subspace-old").toFile().apply { deleteOnExit() }, "mesh.db")
        val alice = Node("Alice").mailbox.me
        java.sql.DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath).use { db ->
            db.createStatement().use {
                it.execute(
                    "CREATE TABLE contacts (mailboxId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, " +
                        "signPublic BLOB NOT NULL, boxPublic BLOB NOT NULL, homeHub TEXT, " +
                        "clubSigned INTEGER NOT NULL, addedAt INTEGER NOT NULL, confirmed INTEGER NOT NULL DEFAULT 0, " +
                        "isHub INTEGER NOT NULL DEFAULT 0, lastMet INTEGER NOT NULL DEFAULT 0, " +
                        "homeHubAt INTEGER NOT NULL DEFAULT 0)"
                )
                it.execute(
                    "INSERT INTO contacts (mailboxId, name, signPublic, boxPublic, clubSigned, addedAt) " +
                        "VALUES ('" + alice.mailboxId + "', 'Alice', x'00', x'00', 0, 0)"
                )
            }
        }
        repeat(2) { // the second opening must not mark anyone as seen again
            val store = SqliteStore(file)
            val c = store.contacts.byId(alice.mailboxId)!!
            assertEquals(People.day(System.currentTimeMillis()), c.lastSeen)
            assertFalse(c.favourite)
            assertTrue(People.listed(c, hub = false, now = System.currentTimeMillis()))
            store.close()
        }
    }

    // ---- the four bugs ---------------------------------------------------

    @Test
    fun `a hub holding thousands of records still syncs`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        repeat(2500) { hub.store.records.putStub(CryptoBox.hex(CryptoBox.randomBytes(16)), Long.MAX_VALUE) }
        val m = write(ann, bob)
        meet(ann, hub)
        assertTrue(hub.holds(m.id))
    }

    @Test
    fun `couriers get 255 and then the next ones`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        repeat(300) { write(ann, bob, "n$it") }
        meet(ann, hub)
        meet(carol, hub)
        assertEquals(255, carol.store.records.candidates("", carol.id, 0, 0).size)
        meet(carol, hub)
        // One in 1,700 is wrongly taken for held and waits for the next meeting. See HeldFilter.
        assertTrue(carol.store.records.candidates("", carol.id, 0, 0).size >= 297)
        meet(carol, hub)
        assertEquals(300, carol.store.records.candidates("", carol.id, 0, 0).size)
    }

    @Test
    fun `delivered mail does not come back`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        val m = write(ann, bob)
        ann.mailbox.announce()
        bob.mailbox.announce()
        meet(ann, hub)
        meet(hub, carol)
        meet(bob, hub)
        assertEquals(1, inbox(bob).size)
        meet(bob, hub) // the receipt was written after the first exchange began
        assertFalse(hub.holds(m.id))
        assertTrue(hub.store.records.exists(m.id))

        assertTrue(carol.holds(m.id))
        meet(carol, hub)
        assertFalse(hub.holds(m.id), "the courier must not bring it back")
        assertFalse(carol.holds(m.id), "the receipt reaches the courier")
        meet(ann, hub)
        assertNotNull(ann.mailbox.outbox().first().single().deliveredAt)
        assertFalse(hub.holds(m.id), "nor must the sender")
        meet(bob, hub)
        assertFalse(hub.holds(m.id), "nor must the recipient's own copy")
    }

    @Test
    fun `only the recipient's receipt counts`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val mallory = Node("mallory")
        val carol = Node("carol")
        val m = write(ann, bob)
        carol.knows(mallory)
        carol.mailbox.ingest(m.copy(text = null))
        val now = System.currentTimeMillis()
        // A different time for each, or the genuine one would have the forgery's id and wait for the next meeting.
        var at = now
        fun receipt(signer: Node, from: String): MeshRecord {
            val body = m.id.toByteArray()
            val created = at++
            val id = Wire.idFor(ann.id, from, created, created + 99_999, MeshRecord.KIND_RECEIPT, body)
            val sig = signer.mailbox.me.sign(
                Wire.canonicalBytes(id, ann.id, from, created, created + 99_999, MeshRecord.KIND_RECEIPT, body)
            )
            return MeshRecord(id, ann.id, from, created, created + 99_999, MeshRecord.KIND_RECEIPT, body, sig, ref = m.id)
        }
        carol.mailbox.ingest(receipt(mallory, mallory.id))
        assertTrue(carol.holds(m.id), "somebody else's")
        carol.mailbox.ingest(receipt(mallory, bob.id))
        assertTrue(carol.holds(m.id), "forged, before the key is known")
        carol.mailbox.ingest(receipt(bob, bob.id))
        assertTrue(carol.holds(m.id), "genuine, but not provable yet")
        carol.knows(bob)
        assertFalse(carol.holds(m.id), "the key arrived, so the genuine one counts")
        assertTrue(carol.store.records.exists(m.id))
    }

    @Test
    fun `a receipt that arrives before the mail still counts`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        carol.knows(bob)
        bob.knows(ann) // or it is not proven hers, and not acknowledged
        val m = write(ann, bob)
        bob.mailbox.ingest(m.copy(text = null))
        val receipt = bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_RECEIPT, 0).single()
        carol.mailbox.ingest(receipt)
        assertEquals(Mailbox.Ingest.DUPLICATE, carol.mailbox.ingest(m.copy(text = null)))
        assertFalse(carol.holds(m.id))
    }

    @Test
    fun `an expired message leaves a stub`() = runBlocking<Unit> {
        val bob = Node("bob")
        val ann = Node("ann")
        val m = write(ann, bob).copy(expires = 5, text = null)
        bob.store.records.insertIfNew(m)
        bob.mailbox.sweep()
        assertFalse(bob.holds(m.id))
        assertTrue(bob.store.records.exists(m.id))
        assertTrue(m.id in bob.mailbox.heldIds())
        bob.store.records.pruneStubs(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(29))
        assertTrue(bob.store.records.exists(m.id))
        bob.store.records.pruneStubs(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(31))
        assertFalse(bob.store.records.exists(m.id))
    }

    // ---- letting go of what we only carry --------------------------------

    @Test
    fun `a phone lets go of mail it has carried long enough`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        carol.settings.courierDays = 2
        val m = write(ann, bob)

        assertEquals(Mailbox.Ingest.NEW, carol.mailbox.ingest(m.carriedFor(days(1))))
        carol.mailbox.sweep()
        assertTrue(carol.holds(m.id), "two days of carrying is what was asked for")

        val older = Node("older")
        older.settings.courierDays = 2
        older.mailbox.ingest(m.carriedFor(days(3)))
        older.mailbox.sweep()
        assertFalse(older.holds(m.id))
        // Stubbed, or the next peer hands it back and spends another of its copies on this phone.
        assertTrue(older.store.records.exists(m.id))
        assertTrue(m.id in older.mailbox.heldIds())
    }

    @Test
    fun `letting go keeps our own post and our own mail`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        bob.settings.courierDays = 2

        val mine = write(bob, ann)                                  // bob wrote this one
        val forMe = write(ann, bob)                                 // and this one is addressed to bob
        val notice = ann.mailbox.postNotice("hall is open")
        ann.mailbox.announce()
        val keyreg = ann.store.records.ownOfKind(ann.id, MeshRecord.KIND_KEYREG, 0).single()
        bob.mailbox.ingest(forMe.carriedFor(days(30)))
        bob.mailbox.ingest(notice.carriedFor(days(30)))
        bob.mailbox.ingest(keyreg.carriedFor(days(30)))

        bob.mailbox.sweep()

        assertTrue(bob.holds(mine.id), "our own post is not somebody else's mail")
        assertTrue(bob.holds(forMe.id), "mail to us is ours to keep")
        assertTrue(bob.holds(notice.id), "a notice is for the board, not a delivery")
        assertTrue(bob.holds(keyreg.id), "dropping keys would stop us checking signatures")
    }

    @Test
    fun `a hub holds other people's mail however long it has had it`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val hub = Node("hub", hub = true)
        hub.settings.courierDays = 2 // ignored: a hub is the mailbox of record

        val m = write(ann, bob)
        hub.mailbox.ingest(m.carriedFor(days(30)))
        hub.mailbox.sweep()
        assertTrue(hub.holds(m.id), "mail at a hub is waiting to be collected")
    }

    @Test
    fun `zero days means carry it until it expires`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        carol.settings.courierDays = 0

        val m = write(ann, bob)
        carol.mailbox.ingest(m.carriedFor(days(29)))
        carol.mailbox.sweep()
        assertTrue(carol.holds(m.id))
    }

    @Test
    fun `announcements do not pile up`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        repeat(5) { ann.mailbox.announce() }
        val first = ann.store.records.ownOfKind(ann.id, MeshRecord.KIND_KEYREG, 0).single()
        bob.mailbox.ingest(first)
        delay(5)
        ann.settings.displayName = "annie"
        ann.mailbox.announce()
        val second = ann.store.records.ownOfKind(ann.id, MeshRecord.KIND_KEYREG, 0).single()
        assertTrue(second.id != first.id)
        bob.mailbox.ingest(second)
        assertFalse(bob.holds(first.id))
        assertTrue(bob.holds(second.id))
        bob.mailbox.ingest(first)
        assertFalse(bob.holds(first.id), "the old one must not come back")
    }

    // ---- limits ----------------------------------------------------------

    @Test
    fun `each hand-over gives away half of the copies, until there is one`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val m = write(ann, bob)
        suspend fun shares(n: Node) = n.store.records.byId(m.id)?.shares
        assertEquals(Mailbox.SHARES, shares(ann))
        val others = List(6) { Node("p$it") }
        others.forEach { meet(ann, it) }
        assertEquals(listOf(8, 4, 2, 1, null, null), others.map { shares(it) })
        assertEquals(1, shares(ann))

        // Someone who met Ann once can spread it for her.
        val second = List(5) { Node("q$it") }
        second.forEach { meet(others[0], it) }
        assertEquals(listOf(4, 2, 1, null, null), second.map { shares(it) })
        assertEquals(listOf(1, 4), listOf(shares(others[0]), shares(second[0])))

        val stranger = Node("stranger")
        meet(others[3], stranger)
        assertFalse(stranger.holds(m.id), "the last one is kept")
        meet(others[3], bob)
        assertEquals("hello", inbox(bob).single().text)
    }

    @Test
    fun `sixteen copies however they are shared out, and meeting again costs nothing`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val m = write(ann, bob)
        val all = listOf(ann) + List(19) { Node("p$it") }
        repeat(2) { for (i in all.indices) for (j in i + 1 until minOf(all.size, i + 5)) meet(all[i], all[j]) }
        val held = all.mapNotNull { it.store.records.byId(m.id)?.shares }
        assertEquals(Mailbox.SHARES, held.sum())
    }

    @Test
    fun `a writer may choose more copies, and only those offered`() = runBlocking<Unit> {
        val bob = Node("bob")
        for ((chosen, given) in listOf(16 to listOf(8, 4, 2, 1), 24 to listOf(12, 6, 3, 1, 1), 32 to listOf(16, 8, 4, 2, 1))) {
            val ann = Node("ann")
            val before = write(ann, bob)
            ann.mailbox.copies = chosen
            val m = write(ann, bob)
            val others = List(6) { Node("p$it") }
            others.forEach { meet(ann, it) }
            assertEquals(given, others.mapNotNull { it.store.records.byId(m.id)?.shares })
            assertEquals(listOf(8, 4, 2, 1), others.mapNotNull { it.store.records.byId(before.id)?.shares })
        }
        val odd = Node("odd")
        odd.mailbox.copies = 1_000
        assertEquals(Mailbox.SHARES, odd.mailbox.copies)
        assertEquals(Mailbox.SHARES, write(odd, bob).shares)
    }

    @Test
    fun `a phone that lost its copy is given another, which costs nothing`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        val m = write(ann, bob)
        meet(ann, carol)
        carol.store.records.deleteById(m.id) // shed for space, so there is no stub
        meet(ann, carol)
        assertEquals(listOf(8, 1), listOf(ann, carol).map { it.store.records.byId(m.id)?.shares })
    }

    @Test
    fun `a phone nearer the home hub gets its half of the copies too`() = runBlocking<Unit> {
        val east = Node("east", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        val m = write(ann, bob)
        ann.store.contacts.put(ann.store.contacts.byId(bob.id)!!.copy(homeHub = east.id, homeHubAt = 1))
        val regular = Node("regular").apply { hasVisited(east) }
        meet(ann, regular)
        assertEquals(listOf(8, 8), listOf(ann, regular).map { it.store.records.byId(m.id)?.shares })
    }

    @Test
    fun `a count of copies too large to be true is not believed`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        val m = write(ann, bob)
        carol.mailbox.ingest(m.copy(shares = 1_000_000, text = null, origin = MeshRecord.ORIGIN_PEER))
        assertEquals(Mailbox.MAX_SHARES / 2, carol.store.records.byId(m.id)?.shares)
        val dave = Node("dave")
        dave.mailbox.ingest(m.copy(shares = -5, text = null, origin = MeshRecord.ORIGIN_PEER))
        assertEquals(1, dave.store.records.byId(m.id)?.shares)
        assertEquals(1, Wire.recordFromJson(Wire.recordToJson(m.copy(shares = 1)))?.shares)
        assertEquals(8, Wire.recordFromJson(Wire.recordToJson(m.copy(shares = 8)))?.shares)
    }

    @Test
    fun `a hub and the recipient are not given shares, and take none`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val hub = Node("hub", hub = true)
        val m = write(ann, bob)
        meet(ann, hub)
        assertEquals(listOf(16, 1), listOf(ann, hub).map { it.store.records.byId(m.id)?.shares })
        val passer = Node("passer")
        meet(hub, passer)
        assertEquals(1, passer.store.records.byId(m.id)?.shares)
        meet(ann, bob)
        assertEquals(1, bob.store.records.byId(m.id)?.shares)
    }

    // ---- what is held ------------------------------------------------------

    @Test
    fun `a filter never misses, seldom mistakes, and fits in a frame`() {
        fun ids(n: Int) = List(n) { CryptoBox.hex(CryptoBox.randomBytes(16)) }
        val held = ids(Mailbox.HAVE_LIST_LIMIT)
        val mine = CryptoBox.randomBytes(16)
        val theirs = CryptoBox.randomBytes(16)
        val f = HeldFilter.of(held, HeldFilter.salt(mine, theirs))
        val frame = Wire.have(f)
        assertTrue(frame.size <= Wire.MAX_FRAME_BYTES, "${frame.size} bytes")
        val back = HeldFilter.from(CryptoBox.unb64(JSONObject(String(frame)).getString("bits")), HeldFilter.salt(mine, theirs))
        assertTrue(held.all { it in back })
        val wrong = ids(100_000).filter { it in back }
        assertTrue(wrong.size in 10..150, "${wrong.size} in 100,000")
        // The next meeting makes different mistakes.
        val next = HeldFilter.of(held, HeldFilter.salt(CryptoBox.randomBytes(16), theirs))
        assertTrue(wrong.count { it in next } <= 3)
        assertFalse(ids(1)[0] in HeldFilter.of(emptyList(), mine))
        assertFalse(ids(1)[0] in HeldFilter.from(ByteArray(0), mine))
    }

    @Test
    fun `a version that cannot prove itself is not met, and what is held goes as a filter`() = runBlocking<Unit> {
        val ann = Node("ann")
        val old = Node("old")
        val mail = write(ann, old)
        val reply = write(old, ann)
        var haves = 0
        meet(ann, old, oldB = true) { f -> if (Wire.parse(f)?.optString("t") == Wire.T_HAVE) haves++ }
        assertEquals(0, haves)
        assertFalse(old.holds(mail.id) || ann.holds(reply.id))
        meet(ann, old)
        assertTrue(old.holds(mail.id) && ann.holds(reply.id))
        repeat(300) { ann.store.records.putStub(CryptoBox.hex(CryptoBox.randomBytes(16)), Long.MAX_VALUE) }
        val bytes = Wire.have(HeldFilter.of(ann.mailbox.heldIds(), ByteArray(32))).size
        assertTrue(bytes < 1250, "$bytes")
    }

    @Test
    fun `a hub limits the phones it loads in a day`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        val m = write(ann, bob)
        meet(ann, hub)
        val others = List(10) { Node("p$it") }
        others.forEach { meet(hub, it) }
        assertEquals(Mailbox.HUB_COPIES_PER_DAY, others.count { it.holds(m.id) })
    }

    // ---- versions on the mesh --------------------------------------------

    @Test
    fun `every hello says which build it is running`() = runBlocking<Unit> {
        val ann = Node("ann")
        var said = 0
        meet(ann, Node("bob")) { f ->
            val o = Wire.parse(f) ?: return@meet // sealed
            if (o.getString("t") == Wire.T_HELLO) {
                assertEquals(Version.CODE, Wire.appFrom(o))
                said += 1
            }
        }
        assertEquals(2, said)
        // Both ends are this build, so neither has anything to tell its owner.
        assertEquals(0, ann.mailbox.newerVersion)
    }

    @Test
    fun `meeting a newer device is how a phone with no internet finds out`() = runBlocking<Unit> {
        val ann = Node("ann")
        meet(ann, Node("bob"), aheadB = 2)
        assertEquals(Version.CODE + 2, ann.mailbox.newerVersion)
        // An older one says nothing, and does not undo what a newer one said.
        meet(ann, Node("old"), aheadB = -1)
        assertEquals(Version.CODE + 2, ann.mailbox.newerVersion)
    }

    @Test
    fun `a wild claim is ignored, and a believed one ages out`() {
        val ann = Node("ann")
        ann.mailbox.noteVersion(Version.CODE + Mailbox.VERSION_AHEAD_CAP + 1)
        assertEquals(0, ann.mailbox.newerVersion, "nobody will ever publish that")
        ann.mailbox.noteVersion(Version.CODE + 1)
        assertEquals(Version.CODE + 1, ann.mailbox.newerVersion)
        // Heard a month ago and never since: the device that said it was wrong, or has gone.
        ann.settings.seenVersionAt = System.currentTimeMillis() - days(31)
        assertEquals(0, ann.mailbox.newerVersion)
    }

    // ---- home hubs -------------------------------------------------------

    @Test
    fun `only confirmed hubs are told, and they tell hubs they trust`() = runBlocking<Unit> {
        val club = Node("club", hub = true)
        val rogue = Node("rogue", hub = true)
        val station = Node("station", hub = true)
        val bob = Node("bob")
        meet(bob, club)
        meet(bob, rogue)
        meet(club, station)
        bob.mailbox.confirmContact(club.id)
        club.mailbox.confirmContact(station.id)
        bob.mailbox.setHomeHub(club.id)
        meet(bob, club)
        meet(bob, rogue)
        meet(club, station)
        assertEquals(club.id, club.mailbox.contact(bob.id)?.homeHub)
        assertEquals(club.id, station.mailbox.contact(bob.id)?.homeHub)
        assertNull(rogue.mailbox.contact(bob.id)?.homeHub)

        delay(5)
        bob.mailbox.setHomeHub("")
        meet(bob, club)
        assertNull(club.mailbox.contact(bob.id)?.homeHub)
    }

    @Test
    fun `a forged or older home hub statement is ignored`() = runBlocking<Unit> {
        val club = Node("club", hub = true)
        val bob = Node("bob")
        val mallory = Node("mallory")
        val me = bob.mailbox.me
        val forged = Wire.HomeHub(
            bob.id, me.signPublic, me.boxPublic, mallory.id, 5,
            mallory.mailbox.me.sign(Wire.homeHubBytes(bob.id, mallory.id, 5)),
        )
        assertNull(Wire.homeHubFrom(forged.encode()))
        val good = Wire.HomeHub(
            bob.id, me.signPublic, me.boxPublic, club.id, 5, me.sign(Wire.homeHubBytes(bob.id, club.id, 5)),
        )
        assertNotNull(Wire.homeHubFrom(good.encode()))
    }

    @Test
    fun `mail at its home hub waits there`() = runBlocking<Unit> {
        val club = Node("club", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        meet(bob, club)
        bob.mailbox.confirmContact(club.id)
        bob.mailbox.setHomeHub(club.id)
        meet(bob, club)
        val m = write(ann, bob)
        meet(ann, club)
        val passer = Node("passer")
        meet(club, passer)
        assertFalse(passer.holds(m.id))
        meet(club, bob)
        assertEquals(1, inbox(bob).size)
    }

    // ---- routing ---------------------------------------------------------

    @Test
    fun `closeness is by how lately a phone was at the hub`() {
        val now = System.currentTimeMillis()
        fun band(daysAgo: Long) = Routes.phoneBand(now - TimeUnit.DAYS.toMillis(daysAgo), now)
        assertEquals(1, band(0))
        assertEquals(1, Routes.phoneBand(now + 60_000, now), "a clock that is a little out")
        assertTrue(band(0) < band(4))
        assertTrue(band(4) < band(30))
        assertTrue(band(30) < Routes.UNKNOWN)
        assertEquals(Routes.UNKNOWN, band(31))
        assertEquals(Routes.UNKNOWN, Routes.phoneBand(0, now), "never met")
        assertEquals(0, Routes.hubBand("a", "a"))
        assertEquals(Routes.UNKNOWN, Routes.hubBand("a", "b"))
    }

    @Test
    fun `a hub does not say where it is, and what one used to say is dropped`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        hub.mailbox.announce()
        assertEquals("{}", String(hub.store.records.ownOfKind(hub.id, MeshRecord.KIND_HUB, 0).single().body))

        val file = File(Files.createTempDirectory("subspace-test").toFile(), "mesh.db")
        SqliteStore(file).close()
        fun columns(sql: String? = null) = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file.path).use { c ->
            c.createStatement().use { s ->
                if (sql != null) s.execute(sql)
                s.executeQuery("PRAGMA table_info(contacts)").use { r ->
                    generateSequence { if (r.next()) r.getString("name") else null }.toList()
                }
            }
        }
        assertTrue("place" in columns("ALTER TABLE contacts ADD COLUMN place TEXT"))
        SqliteStore(file).close()
        assertFalse("place" in columns())
    }

    @Test
    fun `mail hops only to phones nearer its destination`() = runBlocking<Unit> {
        val west = Node("west", hub = true)
        val mid = Node("mid", hub = true)
        val east = Node("east", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        listOf(west, mid, east).forEach { h -> listOf(west, mid, east).forEach { if (it !== h) h.hasVisited(it) } }
        // West already knows that Bob collects at east.
        west.knows(bob)
        west.store.contacts.put(west.store.contacts.byId(bob.id)!!.copy(homeHub = east.id, homeHubAt = 1))
        val m = write(ann, bob)
        meet(ann, west)

        // Use up the copies that go to anyone, then see who else is given one.
        repeat(Mailbox.SPARE_COPIES) { meet(west, Node("spare$it")) }
        val idle = Node("idle")
        meet(west, idle)
        assertFalse(idle.holds(m.id), "knows no way there")

        val local = Node("local").apply { hasVisited(west); hasVisited(mid) }
        meet(west, local)
        assertFalse(local.holds(m.id), "only ever at other hubs")

        fun visitor(label: String, daysAgo: Long) = Node(label).also { runBlocking { it.hasVisited(east, daysAgo) } }
        val halfway = visitor("halfway", 20)
        meet(west, halfway)
        assertTrue(halfway.holds(m.id), "nearer")
        assertEquals(east.id, halfway.store.records.byId(m.id)?.via, "and told where it is going")

        val another = visitor("another", 20)
        meet(west, another)
        assertFalse(another.holds(m.id), "no nearer than the copy already sent")

        val regular = visitor("regular", 0)
        meet(halfway, regular)
        assertTrue(regular.holds(m.id), "phone to phone, towards the destination")
        meet(regular, visitor("behind", 20).also { meet(halfway, it); assertFalse(it.holds(m.id)) })

        meet(regular, east)
        assertTrue(east.holds(m.id))
        meet(east, bob)
        assertEquals("hello", inbox(bob).single().text)
    }

    @Test
    fun `part delivery stops a holder further back`() = runBlocking<Unit> {
        val east = Node("east", hub = true)
        fun visitor(label: String, daysAgo: Long) = Node(label).also { runBlocking { it.hasVisited(east, daysAgo) } }
        val ann = Node("ann")
        val bob = Node("bob")
        val m = write(ann, bob).copy(via = east.id, origin = MeshRecord.ORIGIN_PEER, text = null, shares = 1)
        val behind = Node("behind").apply { knows(east) }
        val ahead = visitor("ahead", 0)
        behind.mailbox.ingest(m)
        ahead.mailbox.ingest(m)
        val band = Routes.phoneBand(ahead.store.contacts.byId(east.id)!!.lastMet, System.currentTimeMillis())
        ahead.store.records.noteReached(m.id, 0, System.currentTimeMillis(), 0)
        assertEquals(1, band)
        meet(ahead, behind)
        assertEquals(0, behind.store.records.byId(m.id)?.reached)
        val halfway = visitor("halfway", 20)
        meet(behind, halfway)
        assertFalse(halfway.holds(m.id), "a copy has already got further than this phone would take it")

        // A day later, with no receipt, it may try again.
        behind.store.records.noteReached(m.id, 0, System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25), Long.MAX_VALUE)
        meet(behind, halfway)
        assertTrue(halfway.holds(m.id))
    }

    @Test
    fun `progress too old to matter is not believed, and cannot be kept alive`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        val m = write(ann, bob).copy(via = bob.id, text = null)
        carol.mailbox.ingest(m)
        carol.mailbox.noteProgress(mapOf(m.id to (1 to 60 * 25)))
        assertEquals(Routes.NOWHERE, carol.store.records.byId(m.id)?.reached)
        carol.mailbox.noteProgress(mapOf(m.id to (1 to 60)))
        val at = carol.store.records.byId(m.id)!!.reachedAt
        carol.mailbox.noteProgress(mapOf(m.id to (1 to 0)))
        assertEquals(at, carol.store.records.byId(m.id)!!.reachedAt)
    }

    // ---- home hubs among friends -----------------------------------------

    @Test
    fun `confirmed friends learn a home hub, and route by it before any hub is met`() = runBlocking<Unit> {
        val east = Node("east", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        val stranger = Node("stranger")
        bob.hasVisited(east)
        bob.mailbox.confirmContact(east.id)
        bob.knows(ann, confirmed = true)
        meet(bob, stranger)
        bob.mailbox.setHomeHub(east.id)
        meet(bob, ann)
        meet(bob, stranger)
        assertEquals(east.id, ann.mailbox.contact(bob.id)?.homeHub)
        assertNull(stranger.mailbox.contact(bob.id)?.homeHub, "met, but not confirmed")

        val m = write(ann, bob)
        repeat(4) { meet(ann, Node("spare$it")) }
        val idle = Node("idle")
        meet(ann, idle)
        assertFalse(idle.holds(m.id))
        val regular = Node("regular").apply { hasVisited(east) }
        meet(ann, regular)
        assertEquals(east.id, regular.store.records.byId(m.id)?.via)
    }

    @Test
    fun `a phone takes a home hub only from its owner`() = runBlocking<Unit> {
        val bob = Node("bob")
        val mallory = Node("mallory")
        val ann = Node("ann")
        bob.knows(mallory, confirmed = true)
        bob.mailbox.setHomeHub("ab".repeat(16))
        val told = bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).single()
        val inner = mallory.mailbox.me.open(told.body)!!
        assertNotNull(Wire.homeHubFrom(inner))
        // Mallory passes Bob's genuine statement on, sealed to Ann.
        val now = System.currentTimeMillis()
        val body = CryptoBox.seal(inner, ann.mailbox.me.boxPublic)
        val id = Wire.idFor(ann.id, mallory.id, now, now + 99_999, MeshRecord.KIND_HOMEHUB, body)
        val sig = mallory.mailbox.me.sign(
            Wire.canonicalBytes(id, ann.id, mallory.id, now, now + 99_999, MeshRecord.KIND_HOMEHUB, body)
        )
        ann.mailbox.ingest(
            MeshRecord(id, ann.id, mallory.id, now, now + 99_999, MeshRecord.KIND_HOMEHUB, body, sig)
        )
        assertNull(ann.mailbox.contact(bob.id)?.homeHub)
    }

    // ---- the noticeboard's rooms ------------------------------------------

    @Test
    fun `a room's heading is read back, and nothing else is taken for one`() {
        for (room in listOf("General", "First aid", "Côté", "a".repeat(Rooms.MAX_NAME))) {
            for (text in listOf("hello", "two\nlines", "Room: Food\nnot a heading", "Room: Food", "[x]\n\n y")) {
                val post = Rooms.read(Rooms.body(room, text))
                assertEquals(room, post.room)
                assertEquals(text, post.text)
            }
        }
        assertEquals("hello", Rooms.body("general", "hello"), "General needs no heading")
        for (plain in listOf("hello", "Room: Food", "Room: Food\n ", "Room: \nx", "Room: " + "a".repeat(31) + "\nx")) {
            assertEquals("General", Rooms.read(plain).room)
            assertEquals(plain, Rooms.read(plain).text)
        }
        assertEquals("First aid", Rooms.clean("  First \u200b\n\t aid\u202e "))
        assertTrue(Rooms.same("First  AID", "first aid"))
        val long = Rooms.clean("a".repeat(29) + "\uD83D\uDE00")
        assertEquals("a".repeat(29), long, "not half an emoji")
        assertEquals("", Rooms.clean("\u200b \n"))
    }

    @Test
    fun `a notice arrives in its room, and can be searched for there`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        ann.mailbox.postNotice("bus at noon")
        ann.mailbox.postNotice("Bandages at the hall", "First aid")
        ann.mailbox.postNotice("plasters wanted at noon", "first AID")
        meet(ann, bob)

        val held = bob.mailbox.notices().first()
        val rooms = Rooms.list(held, listOf("Food", "FIRST aid"))
        assertEquals(listOf("general" to 1, "first aid" to 2, "food" to 0), rooms.map { Rooms.key(it.name) to it.count })
        fun found(room: String, search: String = "") = Rooms.contents(held, room, search).map { Rooms.read(it).text }.toSet()
        assertEquals(setOf("bus at noon"), found("General"))
        assertEquals(setOf("Bandages at the hall", "plasters wanted at noon"), found("First Aid"))
        assertEquals(setOf("Bandages at the hall"), found("First aid", " HALL  band"))
        assertEquals(emptySet(), found("First aid", "bus"))
        assertEquals(2, Rooms.contents(held, "First aid", ann.mailbox.me.shortCode).size, "by sender")
        assertTrue(held.all { it.verified })
    }

    @Test
    fun `notices are unread until seen, except your own`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        repeat(3) { ann.mailbox.postNotice("bandages $it", "First aid") }
        ann.mailbox.postNotice("bus")
        bob.mailbox.postNotice("mine")
        bob.mailbox.postNotice("Jo: from the web page", own = false)
        meet(ann, bob)

        suspend fun unread(n: Node) = Rooms.list(n.mailbox.notices().first(), emptyList()).associate { it.name to it.unread }
        assertEquals(mapOf("General" to 2, "First aid" to 3), unread(bob))
        // Bob's two, which Ann has not seen: one is under his name but from a browser.
        assertEquals(mapOf("General" to 2, "First aid" to 0), unread(ann))

        bob.mailbox.markAllRead(Rooms.contents(bob.mailbox.notices().first(), "First aid").map { it.id })
        assertEquals(mapOf("General" to 2, "First aid" to 0), unread(bob))
        meet(ann, bob)
        assertEquals(0, unread(bob)["First aid"], "meeting again does not make them new")
        bob.mailbox.markAllRead(emptyList())
        bob.mailbox.markAllRead(List(1200) { "x$it" } + bob.mailbox.notices().first().map { it.id })
        assertEquals(setOf(0), unread(bob).values.toSet())
    }

    /**
     * A notice from [n] written [daysAgo], signed as the real thing. The signature has to be
     * genuine or a peer would drop it as forgery and the test would pass for the wrong reason.
     */
    private suspend fun oldNotice(n: Node, daysAgo: Long, text: String): MeshRecord {
        val created = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(daysAgo)
        val expires = created + TimeUnit.DAYS.toMillis(30)
        val body = Rooms.body(Rooms.GENERAL, text).toByteArray()
        val id = Wire.idFor(MeshRecord.BROADCAST, n.id, created, expires, MeshRecord.KIND_NOTICE, body)
        val r = MeshRecord(
            id, MeshRecord.BROADCAST, n.id, created, expires, MeshRecord.KIND_NOTICE, body,
            n.mailbox.me.sign(
                Wire.canonicalBytes(id, MeshRecord.BROADCAST, n.id, created, expires, MeshRecord.KIND_NOTICE, body)
            ),
            origin = MeshRecord.ORIGIN_SELF, verified = true, text = String(body),
        )
        n.store.records.insertIfNew(r)
        return r
    }

    @Test
    fun `a phone that has just joined is sent no notice written before it`() = runBlocking<Unit> {
        val ann = Node("ann")
        val old = oldNotice(ann, 3, "water on Tuesday")
        ann.mailbox.announce()

        val bob = Node("bob")
        bob.mailbox.announce() // a new phone, starting up for the first time
        assertTrue(bob.settings.joinedAt > 1L)
        val fresh = ann.mailbox.postNotice("water again today")
        meet(ann, bob)
        assertFalse(bob.holds(old.id), "written before bob was there to care about it")
        assertTrue(bob.holds(fresh.id))
        assertEquals(1, bob.mailbox.notices().first().size)

        // A hub takes the history whatever its own age: it serves the board to everyone, including
        // people with no app, so a new one fills up from the mesh rather than starting blank.
        val east = Node("east", hub = true)
        east.mailbox.announce()
        meet(ann, east)
        assertTrue(east.holds(old.id))

        // An install that already holds something joined before this version. Taking its board
        // away on an update would be no kindness, nor would withholding what is still on its way.
        val carol = Node("carol")
        carol.mailbox.postNotice("mine, from before the update")
        carol.mailbox.announce()
        assertEquals(1L, carol.settings.joinedAt)
        meet(ann, carol)
        assertTrue(carol.holds(old.id))

        // Notices only. A key announcement is reused rather than reissued, so it is nearly always
        // older than the newcomer, and without it nothing that person signs can be verified.
        val keyreg = ann.store.records.ownOfKind(ann.id, MeshRecord.KIND_KEYREG, 0).single()
        val offered = ann.store.records.idsForPeer(bob.id, System.currentTimeMillis(), Long.MAX_VALUE)
        assertTrue(keyreg.id in offered, "the key still goes")
        assertTrue(
            offered.none { ann.store.records.byId(it)?.kind == MeshRecord.KIND_NOTICE },
            "and not one notice, however short the peer's history",
        )
    }

    @Test
    fun `a reply's heading is read back`() {
        val id = "0123456789abcdef".repeat(2)
        for (room in listOf("General", "First aid")) {
            for (text in listOf("hi", "Room: Food\nx", "Re: $id\nx", "Re: -\nx", "Re: -", "Re: hello\nx", "two\nlines")) {
                for (re in listOf(null, id)) {
                    val post = Rooms.read(Rooms.body(room, text, re))
                    assertEquals(listOf(room, text, re), listOf(post.room, post.text, post.re))
                }
            }
        }
    }

    private fun notice(n: Int, re: Int? = null, room: String = "General", text: String = "n$n"): MeshRecord {
        fun id(i: Int) = "%032x".format(i)
        return MeshRecord(
            id(n), MeshRecord.BROADCAST, "a".repeat(32), n.toLong(), Long.MAX_VALUE, MeshRecord.KIND_NOTICE,
            Rooms.body(room, text, re?.let { id(it) }).toByteArray(), ByteArray(0),
        )
    }

    private fun tree(vararg notices: MeshRecord, search: String = "") =
        Rooms.threads(notices.sortedByDescending { it.created }, "General", search).map { it.post.text to it.level }

    @Test
    fun `replies sit under what they answer, to four levels`() {
        // 2 is newer than 1, but 1's thread was added to last.
        assertEquals(
            listOf("n1" to 0, "n3" to 1, "n5" to 2, "n4" to 1, "n2" to 0),
            tree(notice(1), notice(2), notice(3, re = 1), notice(4, re = 1), notice(5, re = 3)),
        )
        val chain = (2..7).map { notice(it, re = it - 1) } + notice(1)
        assertEquals(listOf(0, 1, 2, 3, 4, 4, 4), tree(*chain.toTypedArray()).map { it.second })
        val items = Rooms.threads(chain, "General")
        assertEquals(listOf(true, true, true, true, false, false, false), items.map { it.canReply })
    }

    @Test
    fun `odd replies are all shown once`() {
        // Missing parent, parent in another room, itself, and circles with something hanging off one.
        val odd = listOf(
            notice(1, re = 99), notice(2, room = "Food"), notice(3, re = 2), notice(4, re = 4),
            notice(5, re = 7), notice(6, re = 5), notice(7, re = 6), notice(8, re = 6),
        )
        val shown = tree(*odd.toTypedArray())
        assertEquals(listOf("n1", "n3", "n4", "n5", "n6", "n7", "n8"), shown.map { it.first }.sorted())
        assertEquals(0, shown.first { it.first == "n1" }.second)
        assertEquals(0, shown.first { it.first == "n3" }.second)
        val long = (1..1000).map { notice(it, re = if (it > 1) it - 1 else 1000) }
        assertEquals(1000, tree(*long.toTypedArray()).size)
        // Whatever order the circles and tails are met in.
        val random = java.util.Random(1)
        repeat(500) {
            val some = (1..12).map { notice(it, re = random.nextInt(14)) }.shuffled(random)
            val ids = Rooms.threads(some, "General").map { it.record.id }
            assertEquals(some.map { it.id }.sorted(), ids.sorted())
        }
    }

    @Test
    fun `searching finds replies and says what they answer`() {
        val all = listOf(notice(1, text = "Bus at noon"), notice(2, re = 1, text = "which stop?"), notice(3, re = 9, text = "what stop"))
        val found = Rooms.threads(all, "General", "stop").associate { it.post.text to it.answers(true) }
        assertEquals(mapOf("which stop?" to "reply to Bus at noon", "what stop" to "reply to a notice not here"), found)
        assertNull(Rooms.threads(all, "General").first { it.post.text == "which stop?" }.answers(false))
    }

    @Test
    fun `a thread travels, in any order of arrival`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val first = ann.mailbox.postNotice("bandages?", "First aid")
        meet(ann, bob)
        val answer = bob.mailbox.postNotice("at the hall", "First aid", re = first.id)
        bob.mailbox.delete(first.id)
        assertEquals("reply to a notice not here", Rooms.threads(bob.mailbox.notices().first(), "First aid").single().answers(false))
        meet(ann, bob)
        val thread = Rooms.threads(ann.mailbox.notices().first(), "First aid")
        assertEquals(listOf(first.id to 0, answer.id to 1), thread.map { it.record.id to it.level })
    }

    @Test
    fun `a reply goes to the sender with a line of what they said`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        write(ann, bob, "Are you in?\nBring tea")
        assertTrue(bob.mailbox.reply(notice(1), "x").isFailure, "nobody's key")
        meet(ann, bob)
        bob.mailbox.reply(inbox(bob).single(), "Yes").getOrThrow()
        meet(ann, bob)
        val got = inbox(ann).single()
        assertEquals("> Are you in?\nYes", got.text)
        ann.mailbox.reply(got, "Good").getOrThrow()
        meet(ann, bob)
        assertTrue(inbox(bob).any { it.text == "> Yes\nGood" }, "the quote is of the reply, not of what it quotes")
        assertEquals("a".repeat(80) + "...", Rooms.snippet("\n > \n".trim() + "\n" + "a".repeat(90)))
        val last = inbox(bob).first()
        bob.mailbox.block(ann.id)
        assertTrue(bob.mailbox.reply(last, "x").isFailure, "blocked")
    }

    @Test
    fun `a busy room does not hide a quiet one`() = runBlocking<Unit> {
        val ann = Node("ann")
        ann.mailbox.postNotice("quiet", "First aid")
        repeat(150) { ann.mailbox.postNotice("busy $it") }
        assertEquals(1, Rooms.contents(ann.mailbox.notices().first(), "First aid").size)
        assertEquals(1, Rooms.contents(ann.mailbox.noticesNow(), "First aid").size)
    }

    @Test
    fun `rooms are added once, owned, and closed`() = runBlocking<Unit> {
        val ann = Node("ann")
        val room = "First aid @" + ann.id
        assertEquals(room, ann.mailbox.addRoom(" First  aid ").getOrThrow())
        assertEquals(room, ann.mailbox.addRoom("FIRST AID").getOrThrow())
        assertEquals("General", ann.mailbox.addRoom("general").getOrThrow())
        assertTrue(ann.mailbox.addRoom(" \n ").isFailure)
        assertEquals(listOf(room), ann.mailbox.addedRooms)
        ann.mailbox.removeRoom(room)
        assertEquals(listOf(room), ann.mailbox.addedRooms, "an owned room is closed, not removed")
        ann.mailbox.closeRoom(room).getOrThrow()
        assertEquals(emptyList(), ann.mailbox.addedRooms)
        // One added before rooms had owners can still be taken off the list.
        ann.settings.rooms = "Old room"
        assertEquals(listOf("Old room"), ann.mailbox.addedRooms)
        ann.mailbox.removeRoom("old room")
        assertEquals(emptyList(), ann.mailbox.addedRooms)
        repeat(12) { ann.mailbox.addRoom("room $it") }
        assertEquals(Wire.MAX_OWNED_ROOMS, ann.mailbox.addedRooms.size)
    }

    @Test
    fun `the hub's web page keeps rooms apart`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val port = java.net.ServerSocket(0).use { it.localPort }
        val web = HubWebServer(hub.mailbox, port)
        web.start()
        try {
            fun get(path: String) = java.net.URI("http://localhost:$port$path").toURL().readText()
            fun post(fields: String): String {
                val c = java.net.URI("http://localhost:$port/post").toURL().openConnection() as java.net.HttpURLConnection
                c.doOutput = true
                c.outputStream.use { it.write(fields.toByteArray()) }
                return c.inputStream.reader().readText()
            }
            assertTrue("General" in get("/"))
            val reply = post("room=Caf%C3%A9+%26+%22tea%22&name=Jo&text=kettle+on")
            assertTrue("Jo: kettle on" in reply)
            post("name=Jo&text=no+room+given")

            val named = Rooms.read(hub.mailbox.noticesNow().first { "kettle" in it.text!! })
            assertEquals("Café & \"tea\"", named.room)
            assertEquals("Jo: kettle on", named.text)

            val home = get("/")
            assertTrue("Café &amp; &quot;tea&quot;" in home)
            assertFalse("kettle" in home)
            val link = Regex("href=\"(/room[^\"]*Caf[^\"]*)\"").find(home)!!.groupValues[1]
            val room = get(link)
            assertTrue("kettle on" in room)
            assertFalse("no room given" in room)
            assertTrue("Nothing found." in get("$link&q=missing"))
            assertTrue("kettle on" in get("$link&q=KETTLE"))
            assertTrue("no room given" in get("/room?room=General"))

            val reply2 = Regex("href=\"(/room[^\"]*re=[0-9a-f]{32})").find(room)!!.groupValues[1].replace("&amp;", "&")
            val form = get(reply2)
            assertTrue("to: Jo: kettle on" in form)
            val re = Regex("name=re value=([0-9a-f]{32})").find(form)!!.groupValues[1]
            assertTrue("<li class=l1>" in post("room=Caf%C3%A9+%26+%22tea%22&re=$re&name=Al&text=coming"))
            assertFalse("name=re" in get("$link&re=\"><script>".replace("\"", "%22").replace("<", "%3C").replace(">", "%3E")))
        } finally {
            web.stop()
        }
    }

    @Test
    fun `the hub hands out the app, exactly, when it carries one`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val port = java.net.ServerSocket(0).use { it.localPort }
        // Not a real APK: nothing here parses it, and the point is that every byte comes back.
        val bytes = ByteArray(9000) { (it * 31).toByte() }
        val web = HubWebServer(
            hub.mailbox, port, AppDownload("9.9-test", bytes.size.toLong()) { bytes.inputStream() },
        )
        web.start()
        try {
            fun get(path: String) = java.net.URI("http://localhost:$port$path").toURL().readText()
            // Offered on the front page, where someone standing in the room will see it.
            assertTrue("/app" in get("/"))
            val page = get("/app")
            assertTrue("9.9-test" in page)
            assertTrue(AppDownload.FILE in page)

            val connection = java.net.URI("http://localhost:$port/" + AppDownload.FILE).toURL()
                .openConnection() as java.net.HttpURLConnection
            assertTrue(connection.contentType.startsWith(Updates.APK_MIME))
            // Named, or a browser saves the app as "subspace-android.apk.htm" and Android
            // refuses to install it.
            assertTrue(AppDownload.FILE in connection.getHeaderField("Content-Disposition"))
            assertEquals(bytes.size.toLong(), connection.contentLengthLong)
            assertContentEquals(bytes, connection.inputStream.use { it.readBytes() })
        } finally {
            web.stop()
        }
    }

    @Test
    fun `a hub carrying no app says so rather than offering one`() = runBlocking<Unit> {
        val hub = Node("hub", hub = true)
        val port = java.net.ServerSocket(0).use { it.localPort }
        val web = HubWebServer(hub.mailbox, port)
        web.start()
        try {
            fun get(path: String) = java.net.URI("http://localhost:$port$path").toURL().readText()
            assertFalse("/app" in get("/"))
            assertTrue("no copy of the app" in get("/app"))
            val connection = java.net.URI("http://localhost:$port/" + AppDownload.FILE).toURL()
                .openConnection() as java.net.HttpURLConnection
            assertEquals(404, connection.responseCode)
        } finally {
            web.stop()
        }
    }

    // ---- the block list --------------------------------------------------

    @Test
    fun `blocking hides what is here, refuses what comes, and undoes`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        bob.knows(ann) // so that there is a name to block
        write(ann, bob, "before")
        ann.mailbox.postNotice("board before")
        meet(ann, bob)
        assertEquals(1, inbox(bob).size)
        assertEquals(1, bob.mailbox.notices().first().size)

        bob.mailbox.block(ann.id)
        assertEquals(0, inbox(bob).size)
        assertEquals(0, bob.mailbox.notices().first().size)
        assertTrue(bob.mailbox.compose(bob.knows(ann), "x").isFailure)
        assertEquals("ann", bob.mailbox.blocked().first().single().name)

        val during = write(ann, bob, "during")
        ann.mailbox.postNotice("board during")
        write(carol, bob, "from carol")
        meet(ann, bob)
        meet(carol, bob)
        assertEquals("from carol", inbox(bob).single().text, "others still get through")
        assertFalse(bob.holds(during.id), "not kept")
        meet(ann, bob)
        assertNull(ann.store.records.byId(during.id)?.deliveredAt, "never answered")
        assertTrue(during.id in bob.mailbox.heldIds(), "so that nobody sends it here again")

        // The board still travels: blocking is about what Bob reads.
        assertEquals(0, bob.mailbox.notices().first().size)
        meet(bob, carol)
        assertEquals(2, carol.mailbox.notices().first().size)

        bob.mailbox.unblock(ann.id)
        assertEquals(setOf("before", "from carol"), inbox(bob).map { it.text }.toSet())
        assertEquals(2, bob.mailbox.notices().first().size)
        assertTrue(bob.mailbox.blocked().first().isEmpty())
        write(ann, bob, "after")
        meet(ann, bob)
        assertTrue(inbox(bob).any { it.text == "after" })
        assertNull(ann.store.records.byId(during.id)?.deliveredAt, "nor answered later")
    }

    @Test
    fun `a blocked stranger is refused, and a blocked phone still carries mail`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val mule = Node("mule")
        bob.mailbox.block(mule.id) // never met, no key held
        val m = write(ann, bob, "carried")
        meet(ann, mule)
        assertTrue(mule.holds(m.id))
        write(mule, bob, "unwanted")
        meet(mule, bob)
        assertEquals("carried", inbox(bob).single().text)
    }

    @Test
    fun `a blocked friend is not told a home hub`() = runBlocking<Unit> {
        val bob = Node("bob")
        val ann = Node("ann")
        bob.knows(ann, confirmed = true)
        bob.mailbox.setHomeHub("ab".repeat(16))
        bob.mailbox.block(ann.id)
        assertTrue(bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).isEmpty())
        bob.mailbox.announce()
        assertTrue(bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).isEmpty())
        bob.mailbox.unblock(ann.id)
        assertEquals(1, bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).size)
        bob.mailbox.block(bob.id)
        assertTrue(bob.mailbox.blockedNow().isEmpty(), "not oneself")
    }

    @Test
    fun `a receipt not yet sent is withdrawn by a block`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        bob.knows(ann)
        val m = write(ann, bob)
        bob.mailbox.ingest(m.copy(text = null))
        assertEquals(1, bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_RECEIPT, 0).size)
        bob.mailbox.block(ann.id)
        meet(ann, bob)
        meet(ann, bob)
        assertNull(ann.store.records.byId(m.id)?.deliveredAt)
    }

    @Test
    fun `a confirmed hub drops refused mail, held or new, and only that`() = runBlocking<Unit> {
        val club = Node("club", hub = true)
        val other = Node("other", hub = true)
        val ann = Node("ann")
        val bob = Node("bob")
        val carol = Node("carol")
        meet(bob, club)
        meet(bob, other)
        meet(club, other)
        bob.mailbox.confirmContact(club.id)
        club.mailbox.confirmContact(other.id)

        val before = write(ann, bob, "before")
        meet(ann, club)
        assertTrue(club.holds(before.id))
        bob.mailbox.block(ann.id)
        meet(bob, club)
        assertFalse(club.holds(before.id), "what it held is dropped")

        val during = write(ann, bob, "during")
        val wanted = write(carol, bob, "wanted")
        val elsewhere = write(ann, carol, "elsewhere")
        meet(ann, club)
        meet(carol, club)
        assertFalse(club.holds(during.id), "dropped at the hub")
        assertTrue(during.id in club.mailbox.heldIds(), "which looks to Ann like any mail it holds")
        assertTrue(club.holds(wanted.id))
        assertTrue(club.holds(elsewhere.id))
        val passer = Node("passer")
        meet(club, passer)
        assertFalse(passer.holds(during.id), "so it goes no further")

        meet(club, other)
        assertFalse(other.store.contacts.isRefused(bob.id, ann.id), "the list is not passed on")
        assertNull(ann.store.records.byId(during.id)?.deliveredAt)

        delay(5)
        bob.mailbox.unblock(ann.id)
        meet(bob, club)
        val after = write(ann, bob, "after")
        meet(ann, club)
        assertTrue(club.holds(after.id))
    }

    @Test
    fun `an unconfirmed hub, a blocked hub and a friend are not told who is blocked`() = runBlocking<Unit> {
        val club = Node("club", hub = true)
        val bob = Node("bob")
        val ann = Node("ann")
        val friend = Node("friend")
        meet(bob, club)
        bob.knows(friend, confirmed = true)
        bob.mailbox.block(ann.id)
        assertTrue(bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).isEmpty())
        bob.mailbox.confirmContact(club.id)
        assertEquals(club.id, bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).single().to)
        bob.mailbox.setHomeHub("ab".repeat(16))
        val toFriend = bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).single { it.to == friend.id }
        val opened = friend.mailbox.me.open(toFriend.body)!!
        assertNull(Wire.refuseFrom(opened, Wire.homeHubFrom(opened)!!))
        bob.mailbox.block(club.id)
        assertTrue(bob.store.records.ownOfKind(bob.id, MeshRecord.KIND_HOMEHUB, 0).none { it.to == club.id })
    }

    @Test
    fun `only mail to us and notices from others are reported as received`() = runBlocking<Unit> {
        val ann = Node("ann")
        val bob = Node("bob")
        val mule = Node("mule")
        val heard = mutableListOf<String>()
        val muleHeard = mutableListOf<String>()
        bob.mailbox.onReceived = { heard += it }
        mule.mailbox.onReceived = { muleHeard += it }

        bob.knows(ann)
        ann.knows(bob)
        suspend fun mail() =
            ann.mailbox.compose(ann.store.contacts.byId(bob.id)!!, "hello").getOrThrow().copy(text = null)
        val mail = mail()
        val notice = ann.mailbox.postNotice("soup at six").copy(text = null)
        repeat(2) {
            bob.mailbox.ingest(mail)
            bob.mailbox.ingest(notice)
            mule.mailbox.ingest(mail)
        }
        assertEquals(listOf(MeshRecord.KIND_MAIL, MeshRecord.KIND_NOTICE), heard)
        assertTrue(muleHeard.isEmpty())

        bob.mailbox.postNotice("mine")
        assertEquals(2, heard.size)
        bob.mailbox.postNotice("from the web page", own = false)
        assertEquals(3, heard.size)
        bob.mailbox.block(ann.id)
        bob.mailbox.ingest(ann.mailbox.postNotice("again").copy(text = null))
        bob.mailbox.ingest(mail())
        assertEquals(3, heard.size)
    }

    @Test
    fun `nobody can refuse mail for someone else`() = runBlocking<Unit> {
        val bob = Node("bob")
        val mallory = Node("mallory")
        val me = bob.mailbox.me
        val home = Wire.HomeHub(bob.id, me.signPublic, me.boxPublic, "", 5, me.sign(Wire.homeHubBytes(bob.id, "", 5)))
        val list = listOf("cd".repeat(16))
        fun signedBy(n: Node) = Wire.Refuse(5, list, n.mailbox.me.sign(Wire.refuseBytes(bob.id, 5, list)))
        assertNull(Wire.refuseFrom(home.encode(signedBy(mallory)), home))
        assertEquals(list, Wire.refuseFrom(home.encode(signedBy(bob)), home)?.senders)
        val most = List(Wire.MAX_REFUSED) { CryptoBox.hex(CryptoBox.randomBytes(16)) }
        val full = home.encode(Wire.Refuse(5, most, me.sign(Wire.refuseBytes(bob.id, 5, most))))
        assertTrue(CryptoBox.seal(full, me.boxPublic).size < Wire.MAX_BODY_BYTES)
    }
}
