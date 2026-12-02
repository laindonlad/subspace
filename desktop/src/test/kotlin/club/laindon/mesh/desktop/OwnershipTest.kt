package club.laindon.mesh.desktop

import club.laindon.mesh.core.Mailbox
import club.laindon.mesh.core.Rooms
import club.laindon.mesh.core.Settings
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.crypto.SecretStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.desktop.store.SqliteStore
import club.laindon.mesh.proto.Wire
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Who a phone is across reinstalls, and rooms that belong to whoever made them. Each record goes from one
 * real mailbox to another as a peer would hand it over; the exchange itself is [MeshTest]'s business.
 */
class OwnershipTest {

    private class TestSettings(override var deviceId: String) : Settings {
        override var isHub = false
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
        override var copies = Mailbox.SHARES
        override var joinedAt = 0L
        override var seenVersion = 0
        override var seenVersionAt = 0L
    }

    /** [phone] is what the platform says the device is: two nodes with the same one are two installs on it. */
    private class Node(val label: String, phone: String = label) {
        val store = SqliteStore(File(Files.createTempDirectory("subspace-own").toFile().apply { deleteOnExit() }, "mesh.db"))
        val settings = TestSettings(phone).apply { displayName = label }
        val mailbox = Mailbox(store.records, store.contacts, settings, Identity.load(object : SecretStore {
            private val kept = HashMap<String, String>()
            override fun get(key: String) = kept[key]
            override fun putAll(values: Map<String, String>) = kept.putAll(values)
        }))
        val id get() = mailbox.mailboxId
        suspend fun holds(id: String) = store.records.byId(id) != null
        suspend fun keyregs() = store.records.ownOfKind(id, MeshRecord.KIND_KEYREG, 0).sortedBy { it.created }
    }

    /** Everything [from] has announced about itself, handed to [to]. */
    private suspend fun announce(from: Node, vararg to: Node) {
        from.mailbox.announce()
        to.forEach { n -> from.keyregs().forEach { n.mailbox.ingest(it.copy(text = null, origin = MeshRecord.ORIGIN_PEER)) } }
    }

    /** As a peer hands it over: nothing local comes with it. */
    private suspend fun hand(r: MeshRecord, to: Node) = to.mailbox.ingest(r.copy(text = null, readAt = null, origin = MeshRecord.ORIGIN_PEER))

    /** Announcements made in the same millisecond cannot say which is newer. */
    private suspend fun tick() = delay(3)

    // ---- the phone -------------------------------------------------------------

    @Test
    fun `the tag is a hash of the phone, the same for every install on it and nothing else`() {
        val a = Wire.deviceTag("8af3b1c2d4e5f607")
        assertEquals(a, Wire.deviceTag("8af3b1c2d4e5f607"))
        assertFalse(a == Wire.deviceTag("8af3b1c2d4e5f608"))
        assertTrue(Wire.isMailboxId(a))
        assertFalse("8af3b1c2d4e5f607" in a)
        assertEquals("", Wire.deviceTag(""))
        assertEquals("", Wire.deviceTag(null))
    }

    @Test
    fun `an announcement says the name, the phone and the rooms, and an old one still reads`() = runBlocking<Unit> {
        val ann = Node("Ann")
        ann.mailbox.addRoom("First aid").getOrThrow()
        ann.mailbox.announce()
        val body = ann.keyregs().last().body
        assertEquals("Ann", Wire.keyRegName(body))
        val extra = Wire.keyRegExtra(body)
        assertEquals(ann.mailbox.deviceTag, extra.device)
        assertEquals(listOf("First aid"), extra.rooms.map { it.name })

        val old = ann.mailbox.me.signPublic + ann.mailbox.me.boxPublic + "Ann".toByteArray()
        assertEquals("Ann", Wire.keyRegName(old))
        assertEquals("", Wire.keyRegExtra(old).device)
        // Whatever follows the name is somebody's word, and nonsense there is nothing said.
        val junk = old + byteArrayOf(0) + "[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[".toByteArray()
        assertEquals("Ann", Wire.keyRegName(junk))
        assertTrue(Wire.keyRegExtra(junk).rooms.isEmpty())
    }

    @Test
    fun `a name read by an app before 0_16, with the JSON in it, is put right at the next start`() = runBlocking<Unit> {
        val ann = Node("Ann")
        val bob = Node("Bob")
        announce(ann, bob)
        // As 0.15 left it: the name ran to the end of the announcement, the zero byte made a space.
        val keyreg = bob.store.records.announcement(ann.id, 0)!!
        val old = Mailbox.cleanName(String(keyreg.body, 64, keyreg.body.size - 64))
        assertTrue(old.startsWith("Ann {\"dev\":"))
        bob.store.records.setText(keyreg.id, old)
        bob.store.contacts.put(bob.store.contacts.byId(ann.id)!!.copy(name = old))
        // And one typed in by hand is left alone.
        val cy = Node("Cy")
        announce(cy, bob)
        bob.store.contacts.put(bob.store.contacts.byId(cy.id)!!.copy(name = "Cy from the shop"))

        bob.mailbox.announce()
        assertEquals("Ann", bob.store.contacts.byId(ann.id)!!.name)
        assertEquals("Ann", bob.store.records.announcedName(ann.id))
        assertEquals("Cy from the shop", bob.store.contacts.byId(cy.id)!!.name)
    }

    @Test
    fun `blocking someone blocks a new install on the same phone`() = runBlocking<Unit> {
        val me = Node("me")
        val ex = Node("ex", phone = "ex-phone")
        announce(ex, me)
        me.mailbox.block(ex.id)

        // Uninstalled and installed again: new keys, new address, the same phone.
        val again = Node("ex again", phone = "ex-phone")
        announce(again, me)
        assertTrue(me.mailbox.blockedNow().any { it.mailboxId == again.id && "same phone" in it.name })
        val m = again.mailbox.compose(again.mailbox.addContactFromString(me.mailbox.me.contactString("me"), false).getOrThrow(), "hi")
            .getOrThrow()
        assertEquals(Mailbox.Ingest.DROPPED, hand(m, me))
        assertTrue(me.store.records.receiptsFor(m.id).isEmpty(), "and not told")

        // Somebody else's phone is not.
        val other = Node("other")
        announce(other, me)
        assertFalse(me.mailbox.blockedNow().any { it.mailboxId == other.id })

        // Unblocking the first lets later installs through again.
        me.mailbox.unblock(ex.id)
        val third = Node("ex third", phone = "ex-phone")
        announce(third, me)
        assertFalse(me.mailbox.blockedNow().any { it.mailboxId == third.id })
    }

    @Test
    fun `claiming somebody's phone cannot get a confirmed friend blocked`() = runBlocking<Unit> {
        val me = Node("me")
        val friend = Node("friend", phone = "friends-phone")
        me.mailbox.addContactFromString(friend.mailbox.me.contactString("friend"), confirmed = true)
        announce(friend, me)
        // Evil says it is on the friend's phone, and gets itself blocked.
        val evil = Node("evil", phone = "friends-phone")
        announce(evil, me)
        me.mailbox.block(evil.id)
        assertFalse(me.mailbox.blockedNow().any { it.mailboxId == friend.id })
    }

    @Test
    fun `a phone that says nothing is blocked by its address alone`() = runBlocking<Unit> {
        val me = Node("me")
        val quiet = Node("quiet", phone = "")
        val other = Node("other", phone = "")
        announce(quiet, me)
        announce(other, me)
        me.mailbox.block(quiet.id)
        assertEquals(listOf(quiet.id), me.mailbox.blockedNow().map { it.mailboxId })
        assertEquals("", me.settings.blockedDevices)
    }

    // ---- rooms -----------------------------------------------------------------

    @Test
    fun `a room belongs to whoever made it, and its name says so`() = runBlocking<Unit> {
        val ann = Node("ann")
        val room = ann.mailbox.addRoom("First aid").getOrThrow()
        assertEquals("First aid @" + ann.id, room)
        assertEquals(ann.id, Rooms.owner(room))
        assertEquals("First aid", Rooms.label(room))
        assertTrue(ann.mailbox.owns(room))
        assertTrue(room in ann.mailbox.addedRooms)
        assertEquals(room, ann.mailbox.addRoom("first AID").getOrThrow(), "the same room")
        assertEquals(Rooms.GENERAL, ann.mailbox.addRoom("General").getOrThrow(), "nobody owns General")

        // A name typed to look like somebody else's room is only a name, in a room of ours.
        val bob = Node("bob")
        val fake = bob.mailbox.addRoom("x @" + ann.id).getOrThrow()
        assertEquals(bob.id, Rooms.owner(fake))

        // Read back from a notice exactly, and two people's rooms of one name are two rooms.
        val n = ann.mailbox.postNotice("Bandages at the hall", room)
        assertEquals(room, Rooms.read(n).room)
        assertEquals("Bandages at the hall", Rooms.read(n).text)
        val bobs = bob.mailbox.addRoom("First aid").getOrThrow()
        assertFalse(Rooms.same(room, bobs))
        val board = listOf(n, bob.mailbox.postNotice("Plasters", bobs))
        assertEquals(1, Rooms.contents(board, room).size)
        assertEquals(3, Rooms.list(board, emptyList()).size)
    }

    @Test
    fun `the owner can ban someone, everywhere, and from a new install too`() = runBlocking<Unit> {
        val owner = Node("owner")
        val spammer = Node("spammer", phone = "spam-phone")
        val reader = Node("reader")
        val room = owner.mailbox.addRoom("Swaps").getOrThrow()
        announce(owner, spammer, reader)
        announce(spammer, owner, reader)

        val fine = owner.mailbox.postNotice("Bring what you can spare", room)
        val spam = spammer.mailbox.postNotice("BUY NOW", room)
        listOf(fine, spam).forEach { hand(it, reader) }
        hand(spam, owner)
        assertTrue(reader.holds(spam.id))

        tick()
        owner.mailbox.banFromRoom(room, spammer.id).getOrThrow()
        assertFalse(owner.holds(spam.id), "gone at once from the owner's own board")
        assertEquals(listOf(spammer.id), owner.mailbox.bannedFrom(room))
        assertTrue(reader.holds(spam.id), "until the announcement arrives")
        announce(owner, reader, spammer)
        assertFalse(reader.holds(spam.id))
        assertTrue(reader.holds(fine.id))
        assertTrue(reader.store.records.exists(spam.id), "stubbed, so nobody hands it back")

        // Nor can they post again, nor get a new post carried, nor come back as a new install.
        assertNotNull(spammer.mailbox.cannotPost(room))
        assertTrue(runCatching { spammer.mailbox.postNotice("again", room) }.isFailure)
        val again = Node("new me", phone = "spam-phone")
        announce(again, reader)
        val sneaky = again.mailbox.postNotice("hello again", room.let { it }) // its app has not heard yet
        assertEquals(Mailbox.Ingest.DROPPED, hand(sneaky, reader))
        // General and other rooms are untouched.
        assertNull(spammer.mailbox.cannotPost(Rooms.GENERAL))
        assertEquals(Mailbox.Ingest.NEW, hand(spammer.mailbox.postNotice("in general"), reader))

        // Lifted, they can post again.
        tick()
        owner.mailbox.unbanFromRoom(room, spammer.id)
        announce(owner, reader, spammer)
        assertNull(spammer.mailbox.cannotPost(room))
        assertEquals(Mailbox.Ingest.NEW, hand(spammer.mailbox.postNotice("sorry", room), reader))
    }

    @Test
    fun `a post that arrives after the ban is refused, in either order`() = runBlocking<Unit> {
        val owner = Node("owner")
        val spammer = Node("spammer")
        val reader = Node("reader")
        val room = owner.mailbox.addRoom("Swaps").getOrThrow()
        announce(owner, spammer)
        val spam = spammer.mailbox.postNotice("BUY NOW", room)
        announce(spammer, owner)
        owner.mailbox.banFromRoom(room, spammer.id).getOrThrow()
        // The reader hears the ban first, and then the post.
        announce(owner, reader)
        assertEquals(Mailbox.Ingest.DROPPED, hand(spam, reader))
        assertFalse(reader.holds(spam.id))
    }

    @Test
    fun `only the owner can close a room, and closing it takes it away everywhere`() = runBlocking<Unit> {
        val owner = Node("owner")
        val other = Node("other")
        val reader = Node("reader")
        val room = owner.mailbox.addRoom("Lost and found").getOrThrow()
        announce(owner, other, reader)
        val post = other.mailbox.postNotice("Found: keys", room)
        hand(post, reader)
        hand(owner.mailbox.postNotice("Ask at the desk", room), reader)

        assertTrue(other.mailbox.closeRoom(room).isFailure)
        assertTrue(other.mailbox.banFromRoom(room, owner.id).isFailure)
        // Somebody else's announcement about a room of that name is about their own room, not this one.
        val evil = Node("evil")
        evil.mailbox.addRoom("Lost and found").getOrThrow()
        evil.mailbox.closeRoom(evil.mailbox.addedRooms.single()).getOrThrow()
        announce(evil, reader)
        assertTrue(reader.holds(post.id))
        assertEquals(2, Rooms.contents(reader.mailbox.noticesNow(), room).size)

        tick()
        owner.mailbox.closeRoom(room).getOrThrow()
        assertFalse(room in owner.mailbox.addedRooms)
        announce(owner, reader, other)
        assertTrue(Rooms.contents(reader.mailbox.noticesNow(), room).isEmpty())
        assertTrue(Rooms.list(reader.mailbox.noticesNow(), reader.mailbox.addedRooms).none { Rooms.same(it.name, room) })
        assertNotNull(other.mailbox.cannotPost(room))

        // Opened again by its owner, it is a fresh room.
        tick()
        assertEquals(room, owner.mailbox.addRoom("Lost and found").getOrThrow())
        announce(owner, other)
        assertNull(other.mailbox.cannotPost(room))
    }

    @Test
    fun `a forged announcement cannot close or ban in somebody's room`() = runBlocking<Unit> {
        val owner = Node("owner")
        val reader = Node("reader")
        val evil = Node("evil")
        val room = owner.mailbox.addRoom("Rota").getOrThrow()
        announce(owner, reader)
        val post = owner.mailbox.postNotice("Monday: Sam", room)
        hand(post, reader)
        val other = reader.mailbox.postNotice("I can do Tuesday", room)

        // The owner's keys, with a closing in it, signed by somebody else.
        val now = System.currentTimeMillis()
        val body = Wire.keyRegBody(
            owner.mailbox.me.signPublic, owner.mailbox.me.boxPublic, "owner",
            Wire.KeyRegExtra("", listOf(Wire.RoomRule("Rota", setOf(reader.id), emptySet(), true))),
        )
        val expires = now + 99_999
        val id = Wire.idFor(MeshRecord.BROADCAST, owner.id, now, expires, MeshRecord.KIND_KEYREG, body)
        val forged = MeshRecord(
            id, MeshRecord.BROADCAST, owner.id, now, expires, MeshRecord.KIND_KEYREG, body,
            evil.mailbox.me.sign(Wire.canonicalBytes(id, MeshRecord.BROADCAST, owner.id, now, expires, MeshRecord.KIND_KEYREG, body)),
        )
        assertEquals(Mailbox.Ingest.REJECTED, reader.mailbox.ingest(forged))
        assertTrue(reader.holds(post.id) && reader.holds(other.id))
        assertNull(reader.mailbox.cannotPost(room))
    }

    @Test
    fun `an owner's own notices are never taken out of their own room`() = runBlocking<Unit> {
        val owner = Node("owner")
        val room = owner.mailbox.addRoom("News").getOrThrow()
        val mine = owner.mailbox.postNotice("Water at 3", room)
        owner.mailbox.sweep()
        assertTrue(owner.holds(mine.id))
        assertTrue(owner.mailbox.banFromRoom(room, owner.id).isFailure)
    }

    @Test
    fun `there is a limit to rooms and bans, so the announcement always fits`() = runBlocking<Unit> {
        val owner = Node("owner")
        repeat(Wire.MAX_OWNED_ROOMS) { owner.mailbox.addRoom("Room $it").getOrThrow() }
        assertTrue(owner.mailbox.addRoom("One more").isFailure)
        val room = owner.mailbox.addedRooms.first()
        repeat(Wire.MAX_BANNED) { owner.mailbox.banFromRoom(room, CryptoBox.hex(CryptoBox.randomBytes(16))).getOrThrow() }
        assertTrue(owner.mailbox.banFromRoom(room, CryptoBox.hex(CryptoBox.randomBytes(16))).isFailure)
        owner.mailbox.announce()
        assertTrue(owner.keyregs().last().body.size <= Wire.MAX_BODY_BYTES)
    }
}
