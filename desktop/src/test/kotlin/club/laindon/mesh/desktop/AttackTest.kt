package club.laindon.mesh.desktop

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.core.Settings
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.SecretStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.desktop.store.SqliteStore
import club.laindon.mesh.desktop.ui.Pill
import club.laindon.mesh.hub.HubWebServer
import club.laindon.mesh.proto.Bound
import club.laindon.mesh.proto.HeldFilter
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.crypto.LinkCipher
import club.laindon.mesh.sync.SyncEngine
import club.laindon.mesh.transport.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Attacks that worked, from the security audit of December 2026. Each sends what a hostile device in
 * range could send, to the real mailbox, exchange, store or web page, and must go on failing.
 */
class AttackTest {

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

    private fun identity() = Identity.load(object : SecretStore {
        private val kept = HashMap<String, String>()
        override fun get(key: String) = kept[key]
        override fun putAll(values: Map<String, String>) = kept.putAll(values)
    })

    private inner class Node(val label: String, hub: Boolean = false) {
        val store = SqliteStore(File(Files.createTempDirectory("subspace-attack").toFile(), "mesh.db"))
        val settings = TestSettings(hub).apply { displayName = label }
        val mailbox = Mailbox(store.records, store.contacts, settings, identity())
        val id get() = mailbox.mailboxId
        val me get() = mailbox.me
        suspend fun knows(other: Node, confirmed: Boolean = false) =
            mailbox.addContactFromString(other.me.contactString(other.label), confirmed).getOrThrow()
        suspend fun contact(other: Node) = store.contacts.byId(other.id)
        suspend fun write(to: Node, text: String) = mailbox.compose(knows(to), text).getOrThrow()
        suspend fun hears(r: MeshRecord) = mailbox.ingest(wire(r))
        suspend fun homeHubs() = store.records.ownOfKind(id, MeshRecord.KIND_HOMEHUB, System.currentTimeMillis())
    }

    private fun newId() = CryptoBox.hex(CryptoBox.randomBytes(16))

    /** As another device would read it: nothing local comes with it. */
    private fun wire(r: MeshRecord) = Wire.recordFromJson(JSONObject(Wire.recordToJson(r).toString()))!!

    /** Signed by [signer], whatever it says about who it is from. */
    private fun record(
        signer: Identity, to: String, kind: String, body: ByteArray, id: String? = null,
        from: String = signer.mailboxId, created: Long = System.currentTimeMillis(), lasts: Long = 5 * DAY,
    ): MeshRecord {
        val expires = if (lasts == Long.MAX_VALUE) lasts else created + lasts
        // A proper id unless the attack is about the id, so that what is refused is refused for the reason tested.
        val id = id ?: Wire.idFor(to, from, created, expires, kind, body)
        return MeshRecord(
            id, to, from, created, expires, kind, body,
            signer.sign(Wire.canonicalBytes(id, to, from, created, expires, kind, body)),
        )
    }

    /** As an app from before 0.13 said it: no proof, and so refused now. */
    private fun hello(who: Identity, mode: String): JSONObject {
        val nonce = CryptoBox.randomBytes(16)
        return JSONObject(
            String(
                Wire.hello(
                    who.mailboxId, who.signPublic, who.boxPublic, mode == "hub", nonce,
                    who.sign(Wire.helloBytes(who.mailboxId, nonce)), 0, 1, revision = 3,
                )
            )
        )
    }

    private val nothingHeld = String(Wire.have(HeldFilter.of(emptyList(), ByteArray(32))))

    /**
     * A hostile device on the other end of a real engine. It can prove who it is, as any device that holds
     * its own keys can, and from then on its frames are sealed as an honest one's would be: what it says
     * after that is what the attacks are about, and must not be stopped by the handshake instead.
     */
    private class Link(val node: Node, advert: String) {
        val heard = ConcurrentLinkedQueue<JSONObject>()
        val hungUp = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val theirHello = ConcurrentLinkedQueue<ByteArray>()
        @Volatile private var cipher: LinkCipher? = null
        val engine: SyncEngine = SyncEngine(
            node.mailbox,
            object : Transport {
                override val name = "test"
                override fun start(advertiseAs: String, listener: Transport.Listener) = Unit
                override fun stop() = Unit
                override fun send(peerId: String, frame: ByteArray) {
                    if (theirHello.isEmpty()) theirHello.add(frame)
                    val plain = if (LinkCipher.isSealed(frame)) cipher?.open(frame) else frame
                    heard.add(plain?.let { Wire.parse(it) } ?: JSONObject().put("t", "sealed"))
                }
                override fun disconnect(peerId: String) { hungUp.incrementAndGet() }
            },
            scope,
        )

        init {
            engine.iAmHub = node.settings.isHub
            engine.onPeerConnected(Transport.Peer("x", advert, false, ""))
        }

        /** Sealed once this side has proved itself. */
        fun send(frame: String) = engine.onFrame("x", cipher?.seal(frame.toByteArray()) ?: frame.toByteArray())

        /** Says it is [who], and proves it, with whatever [change] does to the hello on the way. */
        fun prove(who: Identity, mode: String, change: (JSONObject) -> Unit = {}) {
            val theirs = theirHello.first()
            val eph = CryptoBox.newBoxKeys()
            val nonce = Wire.newNonce(Wire.REVISION)
            val json = JSONObject(String(Wire.hello(
                who.mailboxId, who.signPublic, who.boxPublic, mode == "hub", nonce,
                who.sign(Wire.helloBytes(who.mailboxId, nonce)), 0, 1, meeting = eph.public,
            ))).also(change)
            val hello = json.toString().toByteArray()
            val mine = CryptoBox.sha256(hello)
            val heardHash = CryptoBox.sha256(theirs)
            engine.onFrame("x", hello)
            val sig = who.sign(Wire.proofBytes(who.mailboxId, node.id, mine, heardHash))
            val theirEph = CryptoBox.unb64(JSONObject(String(theirs)).getString("eph"))
            val next = LinkCipher.of(eph.secret, theirEph, mine, heardHash)!!
            engine.onFrame("x", Wire.proof(sig))
            cipher = next
        }
    }

    private suspend fun attack(
        node: Node, who: Identity, mode: String, vararg frames: String,
        advert: String = "P|X|x", change: (JSONObject) -> Unit = {},
    ) {
        val link = Link(node, advert)
        link.prove(who, mode, change)
        frames.forEach { link.send(it) }
        delay(800)
        link.engine.onPeerLost("x")
        delay(100)
        link.scope.cancel()
    }

    // ---- frames ------------------------------------------------------------

    @Test
    fun `nesting that would overflow Android's parser never reaches it`() {
        assertFalse(Wire.plainJson("{\"a\":" + "[".repeat(30_000)))
        assertFalse(Wire.plainJson("{\"a\":".repeat(6_000)))
        assertNull(Wire.parse(("{\"a\":" + "[".repeat(50) + "]".repeat(50) + "}").toByteArray()))
        val deep = "[".repeat(50)
        // Ways the lenient parsers have of hiding a bracket from a count that believes in strings.
        listOf(
            "{\"a\":['\"',$deep", "{\"a\":[a\",$deep", "{\"a\":[/*\"*/$deep", "{\"a\":[#\"\n$deep",
            "{\"a\":[//\"\n$deep", "{\"a\"=$deep", "{\"a\":[1 \",$deep", "{\"a\":[\"x\"\",$deep",
            "{\"a\":[;\"$deep", "﻿{\"a\":$deep", "{\"a\":[\"]\",\"]\",$deep",
        ).forEach { assertFalse(Wire.plainJson(it), it.take(20)) }
        assertFalse(Wire.plainJson("{\"a\":" + "9".repeat(20_000) + "}"), "a number that takes for ever to read")
    }

    @Test
    fun `every frame there is still gets through`() {
        val me = identity()
        val frames = listOf(
            hello(me, "hub").toString().toByteArray(),
            Wire.have(HeldFilter.of(listOf(newId(), newId()), ByteArray(32))),
            Wire.progress(mapOf(newId() to (1 to 5))), Wire.routes(mapOf(newId() to 2)), Wire.carry(emptyMap()),
            Wire.rec(record(me, MeshRecord.BROADCAST, "notice", "[[\"{'hello'}".toByteArray())), Wire.done(), Wire.bye(),
            // Android writes a slash with a backslash before it.
            "{\"t\":\"hello\",\"p\":\"subspace\\/1\",\"since\":1764547200000}".toByteArray(),
            "{ \"a\" : [ 1 , -2.5e+3, true, null, \"\\\"[[[\" ] }".toByteArray(),
        )
        frames.forEach { assertNotNull(Wire.parse(it), String(it)) }
        val at = 5L
        val h = Wire.HomeHub(
            me.mailboxId, me.signPublic, me.boxPublic, "", at, me.sign(Wire.homeHubBytes(me.mailboxId, "", at)),
        )
        val list = listOf(newId())
        val refuse = Wire.Refuse(at, list, me.sign(Wire.refuseBytes(me.mailboxId, at, list)))
        assertEquals(list, Wire.refuseFrom(h.encode(refuse), h)?.senders)
        assertNotNull(Wire.homeHubFrom(h.encode(refuse)))
        assertNull(Wire.homeHubFrom("{\"a\":".repeat(3_000).toByteArray()))
    }

    @Test
    fun `a peer that sends without end is hung up on`() = runBlocking<Unit> {
        val phone = Node("phone")
        val many = Link(phone, "")
        many.prove(identity(), "personal")
        repeat(1_500) { many.send("{\"t\":\"done\"}") }
        assertTrue(many.hungUp.get() >= 1, "too many frames")
        assertEquals(0, many.engine.connectedPeers)
        many.scope.cancel()

        val big = Link(phone, "")
        big.scope.cancel() // nothing is read, as if the store were slow
        val frame = "x".repeat(30_000)
        repeat(600) { big.send(frame) }
        assertEquals(1, big.hungUp.get(), "too many bytes")
        assertEquals(0, big.engine.connectedPeers)
    }

    // ---- receipts ----------------------------------------------------------

    @Test
    fun `mail under somebody else's id cannot make a receipt for theirs`() = runBlocking<Unit> {
        val alice = Node("alice")
        val bob = Node("bob")
        val courier = Node("courier")
        val nodes = listOf(alice, bob, courier)
        nodes.forEach { a -> nodes.forEach { if (a !== it) a.knows(it) } }
        val evil = Node("evil")
        bob.knows(evil)
        val m = alice.write(bob, "meet at noon")
        courier.hears(m)

        // An id is the hash of what it is on, so Evil's mail cannot have Alice's.
        val reused = record(evil.me, bob.id, "mail", CryptoBox.seal(Bound.add("hi", evil.id).toByteArray(), bob.me.boxPublic), id = m.id)
        assertEquals(Mailbox.Ingest.REJECTED, bob.hears(reused))
        assertTrue(bob.store.records.receiptsFor(m.id).isEmpty())
        // And an id of the kind made before 0.13, which nothing could check, is not taken at all.
        val random = record(evil.me, bob.id, "mail", reused.body, id = newId())
        assertEquals(Mailbox.Ingest.REJECTED, bob.hears(random))
        assertEquals(Mailbox.Ingest.NEW, bob.hears(m))
        assertNotNull(courier.store.records.byId(m.id))
    }

    @Test
    fun `mail is acknowledged only once it is proven`() = runBlocking<Unit> {
        val alice = Node("alice")
        val bob = Node("bob")
        val m = alice.write(bob, "hello")
        // Forged as Alice, whose key Bob has yet to hear.
        val forged = record(identity(), bob.id, "mail", CryptoBox.seal("x".toByteArray(), bob.me.boxPublic), from = alice.id)
        bob.hears(forged)
        bob.hears(m)
        assertTrue(bob.store.records.receiptsFor(forged.id).isEmpty())
        assertTrue(bob.store.records.receiptsFor(m.id).isEmpty())
        bob.knows(alice)
        assertTrue(bob.store.records.receiptsFor(forged.id).isEmpty())
        alice.hears(bob.store.records.receiptsFor(m.id).single())
        assertNotNull(alice.store.records.byId(m.id)!!.deliveredAt)
        assertEquals(listOf("hello"), bob.mailbox.inbox().first().map { it.text })
    }

    @Test
    fun `an id has to match what it is on`() = runBlocking<Unit> {
        val alice = Node("alice")
        val bob = Node("bob")
        val hub = Node("hub", hub = true)
        bob.knows(alice)
        val m = alice.write(bob, "meet at noon")
        assertTrue(m.id.startsWith(Wire.ID_MARK))
        val evil = identity()
        val bait = record(evil, bob.id, "mail", CryptoBox.seal("hi".toByteArray(), bob.me.boxPublic), id = m.id)
        assertEquals(Mailbox.Ingest.REJECTED, bob.hears(bait))
        assertEquals(Mailbox.Ingest.REJECTED, hub.hears(record(evil, MeshRecord.BROADCAST, "notice", "x".toByteArray(), id = m.id)))
        assertEquals(Mailbox.Ingest.NEW, hub.hears(m))
        assertEquals(Mailbox.Ingest.NEW, bob.hears(m))
        assertEquals(listOf("meet at noon"), bob.mailbox.inbox().first().map { it.text })
    }

    // ---- inside the envelope -----------------------------------------------

    @Test
    fun `a courier cannot put its own name on somebody else's envelope`() = runBlocking<Unit> {
        val alice = Node("alice")
        val bob = Node("bob")
        val evil = Node("evil")
        bob.knows(evil)
        bob.knows(alice)
        val m = alice.write(bob, "The gate code is 4471")
        val resigned = record(evil.me, bob.id, "mail", m.body)
        assertEquals(Mailbox.Ingest.REJECTED, bob.hears(resigned))
        assertTrue(bob.store.records.receiptsFor(resigned.id).isEmpty())
        assertEquals(Mailbox.Ingest.NEW, bob.hears(m))
        assertEquals("The gate code is 4471", bob.mailbox.inbox().first().single().text, "and nothing shows")

        // Where somebody collects, sealed to a friend, read out as a message.
        bob.mailbox.addContactFromString(evil.me.contactString("evil"), true)
        bob.mailbox.setHomeHub(newId())
        val told = bob.homeHubs().single { it.to == evil.id }
        val asMail = record(identity(), evil.id, "mail", told.body)
        assertEquals(Mailbox.Ingest.REJECTED, evil.hears(asMail))

        // Nor can the name inside be left off: that is mail from before 0.13, or with the name cut away.
        val body = CryptoBox.seal("from 0.12".toByteArray(), bob.me.boxPublic)
        val now = System.currentTimeMillis()
        val unnamed = record(alice.me, bob.id, "mail", body, created = now,
            id = Wire.idFor(bob.id, alice.id, now, now + 5 * DAY, "mail", body))
        assertEquals(Mailbox.Ingest.REJECTED, bob.hears(unnamed))
        val named = CryptoBox.seal(Bound.add("from 0.13", alice.id).toByteArray(), bob.me.boxPublic)
        assertEquals(Mailbox.Ingest.NEW, bob.hears(record(alice.me, bob.id, "mail", named, created = now,
            id = Wire.idFor(bob.id, alice.id, now, now + 5 * DAY, "mail", named))), "the same, named, is taken")
    }

    @Test
    fun `the name inside is invisible to an older app, and exact`() {
        val me = newId()
        val text = Bound.add("hello", me)
        assertTrue(text.startsWith("hello") && text.drop(5).all { it == '\u200C' || it == '\u200D' })
        assertEquals("hello", Bound.read(text, me))
        assertNull(Bound.read(text, newId()))
        assertNull(Bound.read("hello\u200D", me), "not one, so not taken")
        assertNull(Bound.read("hello", me), "nobody named")
        assertEquals("", Bound.read(Bound.add("", me), me))
    }

    // ---- meetings ----------------------------------------------------------

    /** Two real engines, with whatever is in between able to change what passes. */
    private inner class Pair(val a: Node, val b: Node, val between: (from: Int, frame: ByteArray, count: Int) -> List<ByteArray>) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ends = arrayOfNulls<SyncEngine>(2)
        val seen = listOf(ConcurrentLinkedQueue<ByteArray>(), ConcurrentLinkedQueue<ByteArray>())
        val hungUp = AtomicInteger()
        private val wires = List(2) { java.util.concurrent.Executors.newSingleThreadExecutor() }
        private val counts = List(2) { AtomicInteger() }

        init {
            val up = java.util.concurrent.CountDownLatch(1)
            listOf(a, b).forEachIndexed { i, n ->
                ends[i] = SyncEngine(n.mailbox, object : Transport {
                    override val name = "test"
                    override fun start(advertiseAs: String, listener: Transport.Listener) = Unit
                    override fun stop() = Unit
                    override fun send(peerId: String, frame: ByteArray) {
                        seen[i].add(frame)
                        between(i, frame, counts[i].getAndIncrement()).forEach { passed ->
                            wires[i].execute { up.await(); ends[1 - i]!!.onFrame("x", passed) }
                        }
                    }
                    override fun disconnect(peerId: String) { hungUp.incrementAndGet() }
                }, scope)
            }
            ends[0]!!.onPeerConnected(Transport.Peer("x", "", false, ""))
            ends[1]!!.onPeerConnected(Transport.Peer("x", "", false, ""))
            up.countDown()
        }

        suspend fun end() {
            delay(1_500)
            scope.cancel()
            wires.forEach { it.shutdown() }
        }
    }

    @Test
    fun `everything after the proofs is sealed`() = runBlocking<Unit> {
        val alice = Node("alice")
        val bob = Node("bob")
        val m = alice.write(bob, "private")
        val pair = Pair(alice, bob) { _, f, _ -> listOf(f) }
        pair.end()
        assertTrue(bob.store.records.byId(m.id) != null)
        assertEquals(0, pair.hungUp.get() - 2, "both hung up only when finished")
        pair.seen.forEach { frames ->
            val plain = frames.filter { !LinkCipher.isSealed(it) }.map { JSONObject(String(it)).getString("t") }
            assertEquals(listOf("hello", "proof"), plain)
        }
        assertFalse(pair.seen.flatten().any { String(it).contains(m.id) }, "nobody listening sees what was sent")
        assertTrue(alice.contact(bob)!!.proven && bob.contact(alice)!!.proven)
    }

    @Test
    fun `a frame changed or added in between ends the meeting`() = runBlocking<Unit> {
        listOf<(Int, ByteArray, Int) -> List<ByteArray>>(
            { from, f, n -> listOf(if (from == 0 && n == 3) f.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() } else f) },
            { from, f, n -> if (from == 0 && n == 3) listOf(Wire.have(HeldFilter.of(listOf(newId()), ByteArray(32))), f) else listOf(f) },
            { from, f, n -> if (from == 0 && n == 3) emptyList() else listOf(f) }, // lost, so the next is out of turn
        ).forEach { between ->
            val alice = Node("alice")
            val bob = Node("bob")
            val m = alice.write(bob, "private")
            val pair = Pair(alice, bob, between)
            pair.end()
            assertTrue(pair.hungUp.get() >= 1)
            assertNull(bob.store.records.byId(m.id))
        }
    }

    @Test
    fun `a recorded hello gets nothing`() = runBlocking<Unit> {
        val phone = Node("phone")
        val hub = Node("hub", hub = true)
        phone.knows(hub, confirmed = true)
        phone.mailbox.met(hub.id, true)
        val x = Node("x")
        phone.hears(x.write(Node("y"), "a"))
        phone.store.contacts.put(phone.contact(hub)!!.copy(lastMet = 0))

        // Recorded from a real meeting.
        val pair = Pair(hub, Node("someone")) { _, f, _ -> listOf(f) }
        pair.end()
        val recorded = String(pair.seen[0].first())
        assertTrue(Wire.saysItProves(CryptoBox.unb64(JSONObject(recorded).getString("nonce"))))

        val link = Link(phone, "H|X|x")
        link.send(recorded)
        link.send(Wire.proof(CryptoBox.randomBytes(64)).let { String(it) }) // and a guess at the answer
        link.send(nothingHeld)
        delay(800)
        assertEquals(listOf("hello", "proof"), link.heard.map { it.getString("t") }, "nothing but the challenge")
        assertEquals(1, link.hungUp.get())
        assertEquals(0L, phone.contact(hub)!!.lastMet)
        link.scope.cancel()

        // Nor can it be passed off as one from an older app.
        val older = Link(phone, "H|X|x")
        older.send(recorded.replace("\"v\":${Wire.REVISION}", "\"v\":3"))
        older.send(nothingHeld)
        delay(800)
        assertEquals(1, older.hungUp.get())
        assertEquals(listOf("hello"), older.heard.map { it.getString("t") })
        older.scope.cancel()
    }

    @Test
    fun `an app that cannot prove itself is not met at all`() = runBlocking<Unit> {
        val phone = Node("phone")
        val friend = Node("friend")
        phone.knows(friend)
        val link = Link(phone, "P|X|x")
        link.send(hello(friend.me, "hub").toString()) // as an app before 0.13 would
        link.send(nothingHeld)
        delay(800)
        assertEquals(1, link.hungUp.get())
        assertEquals(listOf("hello"), link.heard.map { it.getString("t") }, "not even a proof is asked for")
        assertFalse(phone.contact(friend)!!.isHub)
        link.scope.cancel()

        // Nor one that says it is new, and is not: the mark that it proves is inside its signature.
        val faked = Link(phone, "P|X|x")
        val nonce = CryptoBox.randomBytes(16)
        faked.send(hello(friend.me, "hub").put("v", Wire.REVISION)
            .put("nonce", CryptoBox.b64(nonce)).put("sig", CryptoBox.b64(friend.me.sign(Wire.helloBytes(friend.id, nonce))))
            .toString())
        delay(500)
        assertEquals(1, faked.hungUp.get())
        faked.scope.cancel()
    }

    @Test
    fun `an id without the mark is from an older app, and refused`() = runBlocking<Unit> {
        val phone = Node("phone")
        val evil = identity()
        assertEquals(Mailbox.Ingest.REJECTED, phone.hears(record(evil, MeshRecord.BROADCAST, "notice", "x".toByteArray(), id = newId())))
    }

    @Test
    fun `what others say of a copy counts for two days`() = runBlocking<Unit> {
        val phone = Node("phone")
        val fresh = Node("x").write(Node("y"), "a")
        val old = Node("x").write(Node("y"), "b")
        phone.hears(fresh)
        phone.hears(old)
        phone.store.records.deleteById(old.id)
        phone.store.records.insertIfNew(wire(old).copy(receivedAt = System.currentTimeMillis() - 3 * DAY))
        phone.mailbox.noteProgress(mapOf(fresh.id to (0 to 0), old.id to (0 to 0)))
        assertEquals(0, phone.store.records.byId(fresh.id)!!.reached)
        assertEquals(99, phone.store.records.byId(old.id)!!.reached)
    }

    @Test
    fun `a short code that means two people means nobody`() = runBlocking<Unit> {
        val phone = Node("phone")
        val real = Node("real")
        phone.knows(real)
        val code = real.me.shortCode
        var twin: Identity
        do twin = identity() while (twin.shortCode != code)
        phone.mailbox.addContactFromString(twin.contactString("twin"), false)
        assertNull(phone.mailbox.findByShortCode(code))
        phone.mailbox.confirmContact(real.id)
        assertEquals(real.id, phone.mailbox.findByShortCode(code)!!.mailboxId)
    }

    // ---- keys --------------------------------------------------------------

    @Test
    fun `half an identity is never replaced by a new one`() {
        val kept = HashMap(identity().export())
        kept.remove("box_sk")
        val store = object : SecretStore {
            override fun get(key: String) = kept[key]
            override fun putAll(values: Map<String, String>) = kept.putAll(values)
        }
        assertTrue(runCatching { Identity.load(store) }.isFailure)
        assertEquals(3, kept.size)
    }

    @Test
    fun `keys on Windows are tied to the account, and a copy of them still loads`() {
        val protection = club.laindon.mesh.desktop.store.WindowsProtection.available() ?: return
        val file = File(Files.createTempDirectory("subspace-keys").toFile(), "identity.properties")
        val first = Identity.load(club.laindon.mesh.desktop.store.FileSecretStore(file, protection))
        assertFalse(first.export().values.any { it in file.readText() }, "nothing readable on disk")
        assertEquals(first.mailboxId, Identity.load(club.laindon.mesh.desktop.store.FileSecretStore(file, protection)).mailboxId)
        assertTrue(runCatching { Identity.load(club.laindon.mesh.desktop.store.FileSecretStore(file)) }.isFailure,
            "never taken for a new device")

        // A copy made with the keys command, put back.
        file.writeText(first.export().entries.joinToString("") { (k, v) -> "$k=$v\n" })
        assertEquals(first.mailboxId, Identity.load(club.laindon.mesh.desktop.store.FileSecretStore(file, protection)).mailboxId)
        assertFalse(first.export().values.any { it in file.readText() }, "and protected again")
    }

    // ---- who is told what --------------------------------------------------

    @Test
    fun `a person confirmed as a person cannot get the block list by becoming a hub`() = runBlocking<Unit> {
        val me = Node("me")
        val friend = Node("friend")
        val ex = Node("ex")
        me.knows(friend, confirmed = true)
        me.knows(ex)
        me.mailbox.block(ex.id)
        attack(me, friend.me, "hub", nothingHeld)
        assertTrue(me.contact(friend)!!.isHub)
        me.mailbox.announce()
        assertTrue(me.homeHubs().isEmpty())
        // The owner is asked about it as a hub, and only then is it told.
        assertTrue(me.contact(friend)!!.toConfirm)
        me.mailbox.confirmContact(friend.id)
        assertFalse(me.contact(friend)!!.toConfirm)
        assertTrue(ex.id in String(friend.me.open(me.homeHubs().single().body)!!))
    }

    @Test
    fun `a hub confirmed late is told again, with the list this time`() = runBlocking<Unit> {
        val me = Node("me")
        val friend = Node("friend")
        val ex = Node("ex")
        me.knows(friend, confirmed = true)
        me.mailbox.setHomeHub(newId())
        me.mailbox.block(ex.id)
        assertFalse(ex.id in String(friend.me.open(me.homeHubs().single().body)!!))
        attack(me, friend.me, "hub", nothingHeld)
        me.mailbox.confirmContact(friend.id)
        assertTrue(ex.id in String(friend.me.open(me.homeHubs().single().body)!!))
    }

    // ---- keys --------------------------------------------------------------

    @Test
    fun `the same key bytes cut in another place are refused, and mended`() = runBlocking<Unit> {
        val victim = Node("victim")
        val phone = Node("phone")
        val all = victim.me.signPublic + victim.me.boxPublic
        attack(phone, victim.me, "personal", nothingHeld) {
            it.put("signPk", CryptoBox.b64(all.copyOf(40))).put("boxPk", CryptoBox.b64(all.copyOfRange(40, 64)))
        }
        assertNull(phone.contact(victim))
        val code = listOf("subspace", "1", victim.id, CryptoBox.b64(all.copyOf(40)), CryptoBox.b64(all.copyOfRange(40, 64)), "v")
        assertTrue(phone.mailbox.addContactFromString(code.joinToString(":"), true).isFailure)

        // Already held, from before this was checked. Each way of hearing the real ones puts it right.
        suspend fun spoil() = phone.store.contacts.put(
            phone.contact(victim)!!.copy(signPublic = all.copyOf(40), boxPublic = all.copyOfRange(40, 64))
        )
        suspend fun mended() = phone.contact(victim)!!.boxPublic.contentEquals(victim.me.boxPublic)
        phone.knows(victim)
        spoil()
        assertTrue(phone.mailbox.compose(phone.contact(victim)!!, "hi").isFailure, "says so, and does not throw")
        phone.settings.homeHub = newId()
        phone.settings.homeHubAt = System.currentTimeMillis()
        phone.store.contacts.put(phone.contact(victim)!!.copy(confirmed = true))
        phone.mailbox.sweep() // nor does this
        phone.hears(record(victim.me, MeshRecord.BROADCAST, "keyreg", all + "victim".toByteArray()))
        assertTrue(mended(), "announcement")
        spoil()
        attack(phone, victim.me, "personal", nothingHeld)
        assertTrue(mended(), "meeting")
        spoil()
        phone.knows(victim, confirmed = true)
        assertTrue(mended(), "code")
    }

    // ---- what a record may say ---------------------------------------------

    @Test
    fun `a sender is an address, and never our own`() = runBlocking<Unit> {
        val phone = Node("phone")
        val evil = identity()
        val text = "Go to the stadium".toByteArray()
        suspend fun refused(r: MeshRecord) = assertEquals(Mailbox.Ingest.REJECTED, phone.hears(r))
        refused(record(evil, MeshRecord.BROADCAST, "notice", text, from = "OFFICIAL - Emergency Services"))
        refused(record(evil, "someone", "mail", text))
        refused(record(evil, MeshRecord.BROADCAST, "notice", text, from = phone.id))
        refused(record(evil, newId(), "mail", text, from = phone.id))
        refused(record(evil, newId(), "receipt", "not an id".toByteArray()))
        refused(record(evil, MeshRecord.BROADCAST, "Bad kind", text))
        assertTrue(phone.mailbox.notices().first().isEmpty())
        assertTrue(phone.mailbox.outbox().first().isEmpty())
        // Our own, coming home to a device that has lost it.
        assertEquals(Mailbox.Ingest.NEW, phone.hears(record(phone.me, MeshRecord.BROADCAST, "notice", text)))
        assertTrue(phone.mailbox.notices().first().single().verified)
    }

    @Test
    fun `nothing lasts for ever or comes from next year`() = runBlocking<Unit> {
        val phone = Node("phone")
        val evil = identity()
        val now = System.currentTimeMillis()
        suspend fun notice(created: Long, lasts: Long) =
            phone.hears(record(evil, MeshRecord.BROADCAST, "notice", "x".toByteArray(), created = created, lasts = lasts))
        assertEquals(Mailbox.Ingest.REJECTED, notice(now, Long.MAX_VALUE))
        assertEquals(Mailbox.Ingest.REJECTED, notice(now, 400 * DAY))
        assertEquals(Mailbox.Ingest.REJECTED, notice(7_258_118_400_000L, 5 * DAY))
        assertEquals(Mailbox.Ingest.REJECTED, notice(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(Mailbox.Ingest.NEW, notice(now + 5 * DAY, 5 * DAY), "a clock can be wrong")
        assertEquals(Mailbox.Ingest.NEW, notice(now - DAY, 365 * DAY))
    }

    @Test
    fun `names off the air are cleaned`() = runBlocking<Unit> {
        val phone = Node("phone")
        val hub = Node("hub", hub = true)
        attack(
            phone, hub.me, "hub", nothingHeld,
            advert = "H|LDN-XXXX|Main‮gnp​\u001B[2J hub, and a great deal more than fits",
        )
        val name = phone.contact(hub)!!.name
        assertTrue(name.length <= Mailbox.MAX_NAME)
        assertTrue(name.startsWith("Maingnp [2J hub"), name)
        assertEquals("LDN-7K3F", Transport.parseAdvertiseName("H|LDN-7K3F\u001B\n|x").second)
        assertEquals("Zoë 🙂", Mailbox.cleanName("Zoë 🙂"))
    }

    @Test
    fun `a name on a button is not HTML`() {
        val name = "<html><img src=http://127.0.0.1/a>"
        val pill = Pill(name) {}
        assertNull(pill.getClientProperty("html"))
        assertEquals(name, pill.text)
    }

    // ---- room --------------------------------------------------------------

    @Test
    fun `a flood is shed before what honest people sent`() = runBlocking<Unit> {
        val phone = Node("phone")
        phone.settings.courierCapBytes = 2L * 1024 * 1024
        val x = Node("x")
        val y = Node("y")
        phone.knows(x)
        val honest = x.write(y, "important")
        phone.hears(honest)
        val known = Node("known")
        phone.knows(known)
        listOf(identity(), known.me).forEach { evil ->
            repeat(200) { phone.hears(record(evil, newId(), "mail", ByteArray(16_000), created = System.currentTimeMillis() + 20 * DAY)) }
            assertTrue(phone.store.records.courierBytes() < 3L * 1024 * 1024 + 512 * 1024, "shed without waiting for a sweep")
        }
        phone.mailbox.sweep()
        assertTrue(phone.store.records.courierBytes() <= phone.settings.courierCapBytes)
        assertNotNull(phone.store.records.byId(honest.id))
    }

    @Test
    fun `mail to the owner from strangers is limited, and pushes nothing out`() = runBlocking<Unit> {
        val phone = Node("phone")
        phone.settings.courierCapBytes = 1024 * 1024
        val x = Node("x")
        val carried = x.write(Node("y"), "for somebody else")
        phone.hears(carried)
        val evil = identity()
        val answers = List(200) { phone.hears(record(evil, phone.id, "mail", ByteArray(16_000))) }
        assertTrue(Mailbox.Ingest.REJECTED in answers)
        assertTrue(phone.store.records.mailBytesFrom(evil.mailboxId, phone.id) <= Mailbox.ONE_STRANGER_BYTES + 1024)
        phone.mailbox.sweep()
        assertNotNull(phone.store.records.byId(carried.id))

        // However many of them there are.
        repeat(12) { val other = identity(); repeat(130) { phone.hears(record(other, phone.id, "mail", ByteArray(16_000))) } }
        assertTrue(phone.store.records.strangerMailBytes(phone.id) <= Mailbox.ALL_STRANGERS_BYTES + 1024)
        val friend = Node("friend")
        phone.knows(friend, confirmed = true)
        assertEquals(Mailbox.Ingest.NEW, phone.hears(friend.write(phone, "still gets through")))
    }

    @Test
    fun `receipts for nothing are not kept`() = runBlocking<Unit> {
        val phone = Node("phone")
        val evil = Node("evil")
        assertEquals(Mailbox.Ingest.DROPPED, phone.hears(record(evil.me, phone.id, "receipt", newId().toByteArray())))
        assertEquals(0, phone.store.records.totalBytes())
    }

    // ---- the web page ------------------------------------------------------

    private fun serving(use: suspend (Node, Int) -> Unit) = runBlocking {
        val hub = Node("hub", hub = true)
        val port = ServerSocket(0).use { it.localPort }
        val web = HubWebServer(hub.mailbox, port)
        web.start()
        try {
            use(hub, port)
        } finally {
            web.stop()
        }
    }

    private fun post(port: Int, fields: String, type: String = "application/x-www-form-urlencoded"): Int {
        val c = URI("http://localhost:$port/post").toURL().openConnection() as HttpURLConnection
        c.doOutput = true
        c.setRequestProperty("Content-Type", type)
        c.outputStream.use { it.write(fields.toByteArray()) }
        return c.responseCode
    }

    @Test
    fun `the page takes only so many posts, and they can be shed`() = serving { hub, port ->
        repeat(30) { post(port, "name=Jo&text=spam+$it") }
        val held = hub.mailbox.noticesNow()
        assertEquals(HubWebServer.POSTS_EACH, held.size)
        assertTrue(held.all { it.courier })
    }

    @Test
    fun `the page never reads a huge request`() = serving { hub, port ->
        val reply = Socket("localhost", port).use { s ->
            s.soTimeout = 10_000
            s.getOutputStream().write(
                ("POST /post HTTP/1.1\r\nHost: x\r\nContent-Type: application/x-www-form-urlencoded\r\n" +
                    "Content-Length: 2000000000\r\n\r\n").toByteArray()
            )
            s.getInputStream().bufferedReader().readLine() // at once, without the body it promised
        }
        assertTrue("400" in reply, reply)
        assertEquals(400, post(port, "x", "multipart/form-data; boundary=b"))
        assertEquals(400, post(port, "text=" + "a".repeat(20_000)))
        assertEquals(200, post(port, "name=Jo&text=" + "%F0%9F%99%82".repeat(140)), "the longest real notice")
        assertEquals(1, hub.mailbox.noticesNow().size)
    }

    @Test
    fun `the page holds only so many connections`() = serving { _, port ->
        val open = List(150) { Socket("localhost", port) }
        delay(800)
        val threads = Thread.getAllStackTraces().keys.count { it.name.startsWith("NanoHttpd Request") }
        assertTrue(threads <= HubWebServer.MAX_CONNECTIONS + 5, "$threads threads")
        open.forEach { it.close() }
    }

    @Test
    fun `the page is for local networks`() {
        listOf("127.0.0.1", "192.168.43.7", "10.1.2.3", "172.16.0.9", "169.254.1.1", "fe80::1", "fd12::1", "::1")
            .forEach { assertTrue(HubWebServer.isLocal(it), it) }
        listOf("8.8.8.8", "100.64.1.1", "2a00:1450::1", "", null).forEach { assertFalse(HubWebServer.isLocal(it), it) }
    }

    @Test
    fun `the page says nothing of who has a code`() = serving { hub, port ->
        val pat = Node("pat")
        hub.knows(pat)
        val s = Node("s")
        hub.hears(s.write(pat, "x"))
        fun look(code: String) = URI("http://localhost:$port/m?code=$code").toURL().readText()
        val known = look(pat.me.shortCode)
        assertTrue("1 message waiting" in known)
        assertFalse("pat" in known)
        assertTrue("0 messages waiting" in look("LDN-0000"))
        repeat(20) { look("LDN-0000") }
        assertTrue("Too many checks" in look("LDN-0000"))
    }

    @Test
    fun `the page says when a notice is not proven`() = serving { hub, port ->
        hub.hears(record(identity(), MeshRecord.BROADCAST, "notice", "from nobody known".toByteArray()))
        val page = URI("http://localhost:$port/room?room=General").toURL().readText()
        assertTrue("from nobody known" in page && Rooms.NOT_VERIFIED in page)
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
