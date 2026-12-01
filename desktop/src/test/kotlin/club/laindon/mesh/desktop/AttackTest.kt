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
import club.laindon.mesh.proto.Wire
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
        signer: Identity, to: String, kind: String, body: ByteArray, id: String = newId(),
        from: String = signer.mailboxId, created: Long = System.currentTimeMillis(), lasts: Long = 5 * DAY,
    ): MeshRecord {
        val expires = if (lasts == Long.MAX_VALUE) lasts else created + lasts
        return MeshRecord(
            id, to, from, created, expires, kind, body,
            signer.sign(Wire.canonicalBytes(id, to, from, created, expires, kind, body)),
        )
    }

    private fun hello(who: Identity, mode: String): JSONObject {
        val nonce = CryptoBox.randomBytes(16)
        return JSONObject(
            String(
                Wire.hello(
                    who.mailboxId, who.signPublic, who.boxPublic, mode == "hub", nonce,
                    who.sign(Wire.helloBytes(who.mailboxId, nonce)), 0, 1,
                )
            )
        )
    }

    private val nothingHeld = JSONObject().put("t", "have").put("ids", JSONArray()).toString()

    private class Link(node: Node, advert: String) {
        val heard = ConcurrentLinkedQueue<JSONObject>()
        val hungUp = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine: SyncEngine = SyncEngine(
            node.mailbox,
            object : Transport {
                override val name = "test"
                override fun start(advertiseAs: String, listener: Transport.Listener) = Unit
                override fun stop() = Unit
                override fun send(peerId: String, frame: ByteArray) { heard.add(JSONObject(String(frame))) }
                override fun disconnect(peerId: String) { hungUp.incrementAndGet() }
            },
            scope,
        )

        init {
            engine.iAmHub = node.settings.isHub
            engine.onPeerConnected(Transport.Peer("x", advert, false, ""))
        }

        fun send(frame: String) = engine.onFrame("x", frame.toByteArray())
    }

    private suspend fun attack(node: Node, vararg frames: String, advert: String = "P|X|x") {
        val link = Link(node, advert)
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
            Wire.have(listOf(newId(), newId())).single(),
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
        many.send(hello(identity(), "personal").toString())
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

        bob.hears(record(evil.me, bob.id, "mail", CryptoBox.seal("hi".toByteArray(), bob.me.boxPublic), id = m.id))
        val receipt = bob.store.records.receiptsFor(m.id).single() // genuine, but it is Evil's
        assertEquals(evil.id, receipt.to)
        courier.hears(receipt)
        alice.hears(receipt)
        assertNotNull(courier.store.records.byId(m.id))
        assertNull(alice.store.records.byId(m.id)!!.deliveredAt)

        // Nor when it comes first.
        val late = Node("late")
        late.knows(bob)
        late.hears(receipt)
        assertEquals(Mailbox.Ingest.NEW, late.hears(m))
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

    // ---- who is told what --------------------------------------------------

    @Test
    fun `a person confirmed as a person cannot get the block list by becoming a hub`() = runBlocking<Unit> {
        val me = Node("me")
        val friend = Node("friend")
        val ex = Node("ex")
        me.knows(friend, confirmed = true)
        me.knows(ex)
        me.mailbox.block(ex.id)
        attack(me, hello(friend.me, "hub").toString(), nothingHeld)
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
        attack(me, hello(friend.me, "hub").toString(), nothingHeld)
        me.mailbox.confirmContact(friend.id)
        assertTrue(ex.id in String(friend.me.open(me.homeHubs().single().body)!!))
    }

    // ---- keys --------------------------------------------------------------

    @Test
    fun `the same key bytes cut in another place are refused, and mended`() = runBlocking<Unit> {
        val victim = Node("victim")
        val phone = Node("phone")
        val all = victim.me.signPublic + victim.me.boxPublic
        val cut = hello(victim.me, "personal")
            .put("signPk", CryptoBox.b64(all.copyOf(40))).put("boxPk", CryptoBox.b64(all.copyOfRange(40, 64)))
        attack(phone, cut.toString(), nothingHeld)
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
        attack(phone, hello(victim.me, "personal").toString(), nothingHeld)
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
            phone, hello(hub.me, "hub").toString(), nothingHeld,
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
    fun `the page says when a notice is not proven`() = serving { hub, port ->
        hub.hears(record(identity(), MeshRecord.BROADCAST, "notice", "from nobody known".toByteArray()))
        val page = URI("http://localhost:$port/room?room=General").toURL().readText()
        assertTrue("from nobody known" in page && Rooms.NOT_VERIFIED in page)
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
