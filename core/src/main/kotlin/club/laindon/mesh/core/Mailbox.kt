package club.laindon.mesh.core

import club.laindon.mesh.Version
import club.laindon.mesh.crypto.CryptoBox
import club.laindon.mesh.crypto.Identity
import club.laindon.mesh.data.Contact
import club.laindon.mesh.data.Blocked
import club.laindon.mesh.data.Candidate
import club.laindon.mesh.data.ContactStore
import club.laindon.mesh.data.MeshRecord
import club.laindon.mesh.data.RecordStore
import club.laindon.mesh.data.Refused
import club.laindon.mesh.proto.Bound
import club.laindon.mesh.proto.Held
import club.laindon.mesh.proto.Wire
import club.laindon.mesh.util.MeshLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Everything that happens to a record on this device: creating it, taking one in from a peer,
 * acknowledging it, and letting it expire. The transport knows nothing about any of this, and
 * this class knows nothing about Bluetooth. That seam is what lets LoRa slot in later.
 *
 * Nothing in here is Android-specific, which is the point: a Windows mini PC running the desktop
 * node gets exactly this mailbox, exactly these `ingest` rules and exactly these caps. The store,
 * the settings and the keys arrive as constructor arguments so each platform can back them its
 * own way.
 */
class Mailbox(
    private val records: RecordStore,
    private val contacts: ContactStore,
    private val prefs: Settings,
    val me: Identity,
) {

    val mailboxId: String get() = me.mailboxId

    /** Called when something has just been written here. The node points this at its radios. */
    @Volatile
    var onQueued: () -> Unit = {}

    /** Called with the kind when mail to us, or somebody else's notice, has just arrived. */
    @Volatile
    var onReceived: (kind: String) -> Unit = {}

    /** Called with the build when a peer turns out to be running a newer version than this one. */
    @Volatile
    var onNewerVersion: (build: Int) -> Unit = {}

    // ---- reading --------------------------------------------------------

    fun inbox(): Flow<List<MeshRecord>> = records.inbox(mailboxId)
    fun outbox(): Flow<List<MeshRecord>> = records.outbox(mailboxId)
    fun notices(): Flow<List<MeshRecord>> = records.notices(System.currentTimeMillis(), BOARD_LIMIT)
    fun heldCount(): Flow<Int> = records.heldCount(System.currentTimeMillis())

    /** Everyone whose keys are held, for putting names to mail. [people] is who to offer. */
    fun contactList(): Flow<List<Contact>> = contacts.all()

    /** Those to offer when writing. See [People.listed]. */
    fun people(): Flow<List<Contact>> = contacts.all().map { all ->
        val now = System.currentTimeMillis()
        all.filter { People.listed(it, prefs.isHub, now) }
    }

    suspend fun waitingFor(mailbox: String): Int =
        records.waitingFor(mailbox, System.currentTimeMillis())

    suspend fun noticesNow(): List<MeshRecord> =
        records.noticesNow(System.currentTimeMillis(), BOARD_LIMIT)

    suspend fun markRead(id: String) = records.markRead(id, System.currentTimeMillis())

    suspend fun markAllRead(ids: List<String>) =
        ids.chunked(500).forEach { records.markAllRead(it, System.currentTimeMillis()) }

    /** Remove mail or a notice from this device. See [RecordStore.deleteForOwner]. */
    suspend fun delete(id: String) =
        records.deleteForOwner(id, mailboxId, System.currentTimeMillis())

    /** Roughly what the store is holding, against [courierCapBytes]. For a hub's status line. */
    suspend fun storedBytes(): Long = records.totalBytes()

    val courierCapBytes: Long get() = prefs.courierCapBytes

    val isHub: Boolean get() = prefs.isHub

    // ---- writing --------------------------------------------------------

    /** Seal a message to a contact, sign it, and drop it in the outbox. */
    suspend fun compose(to: Contact, text: String): Result<MeshRecord> {
        if (contacts.isBlocked(to.mailboxId)) {
            return Result.failure(IllegalStateException("You have blocked " + to.name + ". Unblock them first."))
        }
        val sealed = sealTo(to, Bound.add(text, mailboxId).toByteArray(Charsets.UTF_8)) ?: return Result.failure(
            IllegalStateException("The key held for " + to.name + " does not work. Meet them again, or add their code.")
        )
        if (sealed.size > Wire.MAX_BODY_BYTES) {
            return Result.failure(IllegalArgumentException("Message too long for one record"))
        }
        val r = signed(
            to = to.mailboxId,
            kind = MeshRecord.KIND_MAIL,
            body = sealed,
            ttlMillis = TimeUnit.DAYS.toMillis(prefs.expiryDays.toLong()),
        ).copy(text = text, origin = MeshRecord.ORIGIN_SELF, verified = true)

        records.insertIfNew(r)
        onQueued()
        return Result.success(r)
    }

    /** Answer a message, to whoever wrote it, starting with a line of what they said. */
    suspend fun reply(to: MeshRecord, text: String): Result<MeshRecord> {
        val sender = contacts.byId(to.from) ?: return Result.failure(
            IllegalStateException("This device does not have that person's key yet, so it cannot reply.")
        )
        val quote = Rooms.snippet(to.text.orEmpty())
        return compose(sender, if (quote.isEmpty()) text else "> " + quote + "\n" + text)
    }

    /**
     * A broadcast to one room: readable by everyone, signed so its source is provable. [own] is false
     * when somebody else wrote it, on the hub's web page: that is news to whoever runs the hub.
     */
    suspend fun postNotice(
        text: String, room: String = Rooms.GENERAL, ttlDays: Int = 7, own: Boolean = true, re: String? = null,
    ): MeshRecord {
        val body = Rooms.body(room, text, re)
        val r = signed(
            to = MeshRecord.BROADCAST,
            kind = MeshRecord.KIND_NOTICE,
            body = body.toByteArray(Charsets.UTF_8),
            ttlMillis = TimeUnit.DAYS.toMillis(ttlDays.toLong()),
        ).copy(
            text = body, origin = MeshRecord.ORIGIN_SELF, verified = true,
            readAt = if (own) System.currentTimeMillis() else null,
            courier = !own, // somebody else's, so it can be shed when storage is tight
        )
        records.insertIfNew(r)
        onQueued()
        if (!own) onReceived(r.kind)
        return r
    }

    /** Rooms added here, which stay listed while empty. Nobody else sees one until it has a notice. */
    val addedRooms: List<String> get() = prefs.rooms.lines().filter { it.isNotBlank() }

    /** @return the room's name as it will be shown. */
    fun addRoom(name: String): Result<String> {
        val room = Rooms.clean(name)
        val have = addedRooms
        val already = (have + Rooms.GENERAL).firstOrNull { Rooms.same(it, room) }
        return when {
            room.isEmpty() -> Result.failure(IllegalArgumentException("A room needs a name"))
            already != null -> Result.success(already)
            have.size >= MAX_ADDED_ROOMS -> Result.failure(
                IllegalStateException("You have added $MAX_ADDED_ROOMS rooms. Remove an empty one first.")
            )
            else -> {
                prefs.rooms = (have + room).joinToString("\n")
                Result.success(room)
            }
        }
    }

    /** Stop listing a room while it is empty. Nothing in it is deleted. */
    fun removeRoom(name: String) {
        prefs.rooms = addedRooms.filterNot { Rooms.same(it, name) }.joinToString("\n")
    }

    /**
     * Our own key announcement: body is signPk || boxPk || name. Anyone can check that the
     * mailbox ID really is the hash of those keys, so a key reaches people without a directory.
     * A registrar's signature over the same record is what later turns this into a vouched identity.
     */
    private suspend fun publishKeyReg() {
        val name = prefs.displayName.ifBlank { me.shortCode }
        val body = me.signPublic + me.boxPublic + name.toByteArray(Charsets.UTF_8)
        publishOnce(MeshRecord.KIND_KEYREG, body, name, KEYREG_TTL_MS, RENEW_KEYREG_MS)
    }

    /**
     * Change the name others see, and announce it now: the announcement is what corrects people
     * already met. The name a radio advertises is the node's to change, by starting the radio again.
     *
     * @return the name as it was kept.
     */
    suspend fun setName(name: String): String {
        prefs.displayName = cleanName(name)
        announce()
        onQueued()
        return prefs.displayName
    }

    /** "This is a hub." Only hubs say so. It does not say where it is. */
    private suspend fun publishHub() {
        if (!prefs.isHub) return
        publishOnce(MeshRecord.KIND_HUB, "{}".toByteArray(Charsets.UTF_8), "", HUB_TTL_MS, RENEW_HUB_MS)
    }

    /** Use the announcement already out there, unless it says something else or is running out. */
    private suspend fun publishOnce(kind: String, body: ByteArray, text: String, ttl: Long, renew: Long) {
        val now = System.currentTimeMillis()
        val current = records.ownOfKind(mailboxId, kind, now).firstOrNull()
        // One made before 0.13 has an id nobody takes any more, so it is made again.
        val usable = current != null && current.id.startsWith(Wire.ID_MARK)
        if (usable && current!!.body.contentEquals(body) && current.expires > now + renew) return
        val r = signed(MeshRecord.BROADCAST, kind, body, ttl)
            .copy(text = text, origin = MeshRecord.ORIGIN_SELF, verified = true)
        records.insertIfNew(r)
        dropSuperseded()
    }

    /** Only the newest announcement of each kind from each person is worth keeping. */
    private suspend fun dropSuperseded() {
        records.stubSuperseded(stubUntil())
        records.deleteSuperseded()
    }

    /** Everything this device should have announced, brought up to date. Cheap when it already is. */
    suspend fun announce() {
        stampJoined()
        publishKeyReg()
        publishHub()
        publishHomeHub()
    }

    /**
     * When this device joined the mesh, which is what [boardSince] is reckoned from. Stamped once.
     *
     * Only on a device holding nothing, which is a new install: the case this is for. An install
     * that already holds records joined before this version, and taking its board away on an
     * update would be no kindness, nor would withholding the notices still on their way to it. The
     * epoch stands for "joined before anything can have been written", which is the old behaviour,
     * and it stops the check being repeated at every sweep.
     */
    private suspend fun stampJoined() {
        if (prefs.joinedAt != 0L) return
        val now = System.currentTimeMillis()
        prefs.joinedAt = if (records.heldIds(now, 1).isEmpty()) now else 1L
    }

    /**
     * The oldest notice this device wants, which every hello says. Joining the mesh should not mean
     * a month of other people's board arriving at once: one buzz per notice, every room showing
     * unread, and nothing of it written since this person was there to care about it.
     *
     * A hub asks for everything, whatever its own age: it is the mailbox of record and it serves
     * the board on its web page to people who have no app at all, so a new hub fills up from the
     * mesh rather than starting blank. Same reason `noticesNow` ignores the owner's own deletions.
     */
    val boardSince: Long get() = if (prefs.isHub) 0L else prefs.joinedAt

    // ---- versions on the mesh -------------------------------------------

    /**
     * A build newer than this one, heard from a peer, or zero when there is nothing to say.
     *
     * Nothing here touches the internet: every hello says what build its device is running, so a
     * phone that has not seen GitHub for a month still finds out that it is behind the people it
     * meets. What to do about it is then the owner's, and each app says how: the Update button
     * where there is internet, a hub's web page or "Pass the app on" where there is not.
     *
     * Two guards, because the claim is unsigned and anybody can write anything in it. A build
     * absurdly far ahead is a lie and is ignored, so that a single peer cannot leave a phone
     * asking for ever for a version nobody will ever publish; and a claim is believed for
     * [VERSION_MEMORY_MS] only, so a lie that got through ages out while a real one, which every
     * meeting with an updated device repeats, does not.
     */
    val newerVersion: Int
        get() {
            val heard = prefs.seenVersion
            if (heard <= Version.CODE) return 0
            if (System.currentTimeMillis() - prefs.seenVersionAt > VERSION_MEMORY_MS) return 0
            return heard
        }

    /** What a peer's hello said it is running. Zero from a node too old to say, which says nothing. */
    fun noteVersion(build: Int) {
        if (build <= Version.CODE || build > Version.CODE + VERSION_AHEAD_CAP) return
        if (build <= newerVersion) return // already know of that one, or a better one
        prefs.seenVersion = build
        prefs.seenVersionAt = System.currentTimeMillis()
        onNewerVersion(build)
    }

    // ---- copies ---------------------------------------------------------

    /** Copies each message written here from now on starts with. Anything not offered is the default. */
    var copies: Int
        get() = prefs.copies.takeIf { it in COPY_CHOICES } ?: SHARES
        set(v) { prefs.copies = v }

    // ---- carrying for other people --------------------------------------

    /**
     * Days this device carries other people's mail before letting it go, or zero for until it
     * expires. Anything not offered is the default.
     */
    var courierDays: Int
        get() = prefs.courierDays.takeIf { it in CARRY_CHOICES } ?: CARRY_DAYS
        set(v) { prefs.courierDays = v }

    // ---- home hub -------------------------------------------------------

    val homeHub: String get() = prefs.homeHub

    /** Choose the hub this person collects from, or blank for none. */
    suspend fun setHomeHub(hub: String) {
        if (hub == prefs.homeHub) return
        val now = System.currentTimeMillis()
        records.ownOfKind(mailboxId, MeshRecord.KIND_HOMEHUB, now).forEach { finish(it.id) }
        prefs.homeHub = hub
        prefs.homeHubAt = now
        publishHomeHub()
        onQueued()
    }

    /**
     * Tell the hubs, and the people, whose address the owner has checked. Sealed to each, so a phone
     * carrying it cannot read it. Hubs use it to send mail the right way, and so do friends' phones,
     * before their message has reached any hub. Unconfirmed names get nothing: until a registrar
     * signs keys, anyone can call themselves a hub, or a friend.
     *
     * The hubs' copy also carries who we have blocked, so they can drop that mail for us.
     */
    private suspend fun publishHomeHub() {
        val now = System.currentTimeMillis()
        fun current(at: Long, set: Boolean) = at > 0 && (set || now - at <= HUB_TTL_MS)
        val blocked = contacts.blockedNow().map { it.mailboxId }.sorted().take(Wire.MAX_REFUSED)
        val tellHome = current(prefs.homeHubAt, prefs.homeHub.isNotBlank())
        val tellBlocked = blocked.isNotEmpty() || current(prefs.blockedAt, false)
        if (!tellHome && !tellBlocked) return

        val told = records.ownOfKind(mailboxId, MeshRecord.KIND_HOMEHUB, now).map { it.to }.toSet()
        val statement = Wire.HomeHub(
            mailboxId, me.signPublic, me.boxPublic, prefs.homeHub, now,
            me.sign(Wire.homeHubBytes(mailboxId, prefs.homeHub, now)),
        )
        // Always inside a hub's copy once there is a list, and never in a friend's.
        val refuse = if (!tellBlocked) null
            else Wire.Refuse(now, blocked, me.sign(Wire.refuseBytes(mailboxId, now, blocked)))
        trustedHubs().filter { it.mailboxId !in told }.forEach { sealStatement(statement, it, refuse) }
        if (tellHome) {
            trustedPeople().filter { it.mailboxId !in told }.forEach { sealStatement(statement, it) }
        }
    }

    private suspend fun trustedHubs(): List<Contact> = trusted().filter { it.trustedHub }.take(MAX_HUBS_TOLD)

    /** Including anyone confirmed as a person who now says they are a hub: told no more than before. */
    private suspend fun trustedPeople(): List<Contact> = trusted().filter { !it.trustedHub }.take(MAX_PEOPLE_TOLD)

    private suspend fun trusted(): List<Contact> {
        val blocked = contacts.blockedNow().map { it.mailboxId }.toSet()
        return contacts.allNow().filter { it.trusted && it.mailboxId != mailboxId && it.mailboxId !in blocked }
    }

    private suspend fun sealStatement(statement: Wire.HomeHub, to: Contact, refuse: Wire.Refuse? = null) {
        val sealed = sealTo(to, statement.encode(refuse)) ?: return
        val r = signed(to.mailboxId, MeshRecord.KIND_HOMEHUB, sealed, HUB_TTL_MS)
            .copy(origin = MeshRecord.ORIGIN_SELF, verified = true)
        records.insertIfNew(r)
    }

    /** Null if their key is not one that can be sealed to, which anybody can announce. */
    private fun sealTo(to: Contact, bytes: ByteArray): ByteArray? = try {
        CryptoBox.seal(bytes, to.boxPublic)
    } catch (e: Exception) {
        MeshLog.w(TAG, "cannot seal to " + to.mailboxId + ": " + e.message)
        null
    }

    /**
     * Learning where someone collects. A hub takes it from anyone and passes it to the hubs its
     * operator has checked. A phone takes it only from the person themselves, and passes it to nobody.
     */
    private suspend fun acceptHomeHub(record: MeshRecord) {
        val opened = me.open(record.body) ?: return
        val s = Wire.homeHubFrom(opened) ?: return
        if (prefs.isHub && record.from == s.who) Wire.refuseFrom(opened, s)?.let { acceptRefuse(s.who, it) }
        if (!prefs.isHub && (record.from != s.who || contacts.isBlocked(s.who))) return
        if (s.who == mailboxId || s.at > System.currentTimeMillis() + CLOCK_SLACK_MS) return
        val known = contacts.byId(s.who)
            ?: Contact(s.who, Identity.shortCodeFor(s.who), s.signPublic, s.boxPublic)
        if (s.at <= known.homeHubAt) return
        val isNew = contacts.byId(s.who) == null
        contacts.put(known.copy(homeHub = s.hub.ifBlank { null }, homeHubAt = s.at))
        if (isNew) recheck(s.who)
        if (!prefs.isHub) return
        trustedHubs().filter { it.mailboxId != record.from && it.mailboxId != s.who }
            .forEach { sealStatement(s, it) }
    }

    private fun signed(to: String, kind: String, body: ByteArray, ttlMillis: Long): MeshRecord {
        val created = System.currentTimeMillis()
        val expires = created + ttlMillis
        val id = Wire.idFor(to, mailboxId, created, expires, kind, body)
        val sig = me.sign(Wire.canonicalBytes(id, to, mailboxId, created, expires, kind, body))
        return MeshRecord(
            id = id, to = to, from = mailboxId,
            created = created, expires = expires, kind = kind, body = body, sig = sig, shares = copies,
        )
    }

    /**
     * A hub being asked to drop mail to someone from people they have blocked. Not passed on to
     * other hubs: who somebody has blocked goes only where they chose to send it.
     */
    private suspend fun acceptRefuse(owner: String, list: Wire.Refuse) {
        if (list.at > System.currentTimeMillis() + CLOCK_SLACK_MS || list.at <= contacts.refusedAt(owner)) return
        contacts.clearRefused(owner)
        (list.senders + "").forEach { contacts.putRefused(Refused(owner, it, list.at)) }
        list.senders.forEach { sender -> records.carriedBetween(sender, owner).forEach { finish(it) } }
    }

    // ---- taking records in ---------------------------------------------

    /** DROPPED is ours to refuse: not kept, not answered, and remembered so it is not sent again. */
    enum class Ingest { NEW, DUPLICATE, REJECTED, DROPPED }

    /**
     * Accept one record from a peer. Idempotent, order-independent and safe to call with the
     * same record a hundred times, which is what makes store-carry-forward tolerable.
     */
    suspend fun ingest(incoming: MeshRecord): Ingest {
        val now = System.currentTimeMillis()
        if (incoming.expires <= now || !Wire.wellFormed(incoming)) return Ingest.REJECTED
        // Their clock may well be wrong, but not by a month. Nor can ours be trusted to say so if it
        // has gone back to the year it was made, which is what a phone does after a flat battery.
        if (now > CLOCK_FLOOR && incoming.created > now + MAX_AHEAD_MS) return Ingest.REJECTED
        if (records.exists(incoming.id)) return Ingest.DUPLICATE

        // Its receipt got here first: somebody else has already delivered it.
        if (incoming.to != mailboxId && records.receiptsFor(incoming.id).any {
                it.verified && it.from == incoming.to && it.to == incoming.from
            }
        ) {
            finish(incoming.id)
            return Ingest.DUPLICATE
        }

        // keyreg is self-proving: the mailbox ID must be the hash of the keys it carries.
        if (incoming.kind == MeshRecord.KIND_KEYREG) return ingestKeyReg(incoming)

        val sender = contacts.byId(incoming.from)
        // We are not our own contact, but nobody else can write as us.
        val key = if (incoming.from == mailboxId) me.signPublic else sender?.signPublic
        val verified = key != null && CryptoBox.verify(Wire.canonicalBytes(incoming), incoming.sig, key)

        // Holding the key and seeing a bad signature means forgery: drop it.
        if (key != null && !verified) {
            MeshLog.w(TAG, "bad signature on " + incoming.id + " from " + incoming.from)
            return Ingest.REJECTED
        }

        val mine = incoming.to == mailboxId
        // Not mail between other people: carrying that should leave no note of who was writing.
        val heard = mine || incoming.kind == MeshRecord.KIND_NOTICE || incoming.kind == MeshRecord.KIND_HUB
        if (sender != null && heard) seen(sender, incoming.created)
        // Writing to us is as good as being met: whoever was forgotten is clearly still about.
        if (sender != null && mine && incoming.kind == MeshRecord.KIND_MAIL && verified) remembered(sender)
        // Nobody is ever given more than half, so a larger claim is not to be believed.
        var stored = incoming.copy(
            // Only mail is the owner's to keep. Anything else sent here can be shed like the rest.
            courier = !mine || incoming.kind != MeshRecord.KIND_MAIL,
            verified = verified, shares = incoming.shares.coerceIn(1, MAX_SHARES / 2),
        )

        if (mine && incoming.kind == MeshRecord.KIND_MAIL) {
            me.open(incoming.body)?.let {
                // Somebody else's envelope, with the name on the outside changed: see [Bound]. Where a
                // person collects is not a message either, and its envelope must not be read out as one.
                val text = Bound.read(String(it, Charsets.UTF_8), incoming.from)
                if (text == null || Wire.homeHubFrom(it) != null) return Ingest.REJECTED
                stored = stored.copy(text = text)
            }
        }

        // No receipt: someone blocked is told nothing. Our own stub is enough to stop it being sent
        // here again, and a hub's stub looks to the sender's phone like any other mail it is holding.
        val unwanted = incoming.kind == MeshRecord.KIND_MAIL && (
            if (mine) contacts.isBlocked(incoming.from)
            else prefs.isHub && contacts.isRefused(incoming.to, incoming.from)
        )
        if (unwanted) {
            finish(incoming.id)
            return Ingest.DROPPED
        }

        if (mine && incoming.kind == MeshRecord.KIND_HOMEHUB) {
            // It proves itself, and may be what brings the key its envelope is signed with.
            acceptHomeHub(incoming)
            val known = contacts.byId(incoming.from)
            if (known == null) {
                records.insertIfNew(stored) // [recheck] finishes it when the key comes
                return Ingest.NEW
            }
            if (!CryptoBox.verify(Wire.canonicalBytes(incoming), incoming.sig, known.signPublic)) return Ingest.REJECTED
            finishHomeHub(incoming)
            return Ingest.NEW
        }

        // A receipt to us for something that is not ours is of no use to anybody.
        if (mine && incoming.kind == MeshRecord.KIND_RECEIPT &&
            incoming.ref?.let { records.byId(it) }?.from != mailboxId
        ) {
            if (verified) finish(incoming.id)
            return Ingest.DROPPED
        }

        // Nobody confirmed is ever turned away. Not stubbed: it can come when there is room.
        if (mine && incoming.kind == MeshRecord.KIND_MAIL && !(verified && sender?.trusted == true) &&
            (records.mailBytesFrom(incoming.from, mailboxId) + incoming.body.size > ONE_STRANGER_BYTES ||
                records.strangerMailBytes(mailboxId) + incoming.body.size > ALL_STRANGERS_BYTES)
        ) {
            return Ingest.REJECTED
        }

        records.insertIfNew(stored)
        shedIfDue()

        when (incoming.kind) {
            // Mail that has reached its owner is acknowledged, which frees every copy of it. Only once
            // it is proven theirs: a receipt for a forgery would free every copy of the real one.
            MeshRecord.KIND_MAIL -> if (mine && verified) issueReceipt(incoming)
            MeshRecord.KIND_RECEIPT -> applyReceipt(stored)
            MeshRecord.KIND_HUB -> if (verified) applyHub(stored)
        }
        val news = when (incoming.kind) {
            MeshRecord.KIND_MAIL -> mine
            MeshRecord.KIND_NOTICE -> incoming.from != mailboxId && !contacts.isBlocked(incoming.from)
            else -> false
        }
        if (news) onReceived(incoming.kind)
        return Ingest.NEW
    }

    private suspend fun ingestKeyReg(r: MeshRecord): Ingest {
        if (r.body.size < 64) return Ingest.REJECTED
        val signPk = r.body.copyOfRange(0, 32)
        val boxPk = r.body.copyOfRange(32, 64)
        val name = cleanName(String(r.body, 64, r.body.size - 64, Charsets.UTF_8))

        if (Identity.mailboxIdFor(signPk, boxPk) != r.from) return Ingest.REJECTED
        if (!CryptoBox.verify(Wire.canonicalBytes(r), r.sig, signPk)) return Ingest.REJECTED

        records.insertIfNew(r.copy(courier = true, verified = true, text = name))
        shedIfDue()
        dropSuperseded()
        if (r.from == mailboxId) return Ingest.NEW
        repairKeys(r.from, signPk, boxPk)
        val known = contacts.byId(r.from)
        if (known == null) {
            contacts.put(
                Contact(r.from, name.ifBlank { Identity.shortCodeFor(r.from) }, signPk, boxPk)
            )
            recheck(r.from)
        } else if (records.byId(r.id) != null) { // not if a newer one is already here
            renamed(known, name)?.let { contacts.put(it) }
            seen(known, r.created)
        }
        return Ingest.NEW
    }

    /**
     * Somebody already known announces another name: most often a phone met before its owner had
     * typed one. It is signed, so it really is them. But a name the owner of this device has vouched
     * for stays, unless it was only a code: a ticked contact must not turn into somebody else.
     */
    private fun renamed(c: Contact, name: String): Contact? {
        val code = Identity.shortCodeFor(c.mailboxId)
        if (name.isBlank() || name == code || name == c.name) return null
        if (c.trusted && c.name != code) return null
        return c.copy(name = name)
    }

    /** Met, or heard from, on that day. Never noted by a hub, which must not log who visits it. */
    private suspend fun seen(c: Contact, at: Long) {
        if (prefs.isHub) return
        val day = People.day(minOf(at, System.currentTimeMillis())) // their clock may be ahead
        if (day > c.lastSeen) contacts.noteSeen(c.mailboxId, day)
    }

    /** Receipts are plain text so couriers, who cannot read the mail, can still act on them. */
    private suspend fun issueReceipt(delivered: MeshRecord) {
        val r = signed(
            to = delivered.from,
            kind = MeshRecord.KIND_RECEIPT,
            body = delivered.id.toByteArray(Charsets.UTF_8),
            ttlMillis = TimeUnit.DAYS.toMillis(7),
        ).copy(ref = delivered.id, origin = MeshRecord.ORIGIN_SELF, verified = true)
        records.insertIfNew(r)
    }

    /**
     * Only the recipient can say something arrived. Acting on an unproven receipt would let anyone
     * who has seen a record's id destroy every copy of it; [recheck] acts on it once the key is known.
     */
    private suspend fun applyReceipt(receipt: MeshRecord) {
        if (!receipt.verified) return
        val about = records.byId(receipt.ref ?: return) ?: return
        // And only to whoever wrote it. Ids are chosen by writers, so anybody who has seen this one can
        // send the recipient mail of their own under it; the receipt for that is addressed to them.
        if (about.to != receipt.from || about.from != receipt.to) return
        if (about.from == mailboxId) {
            records.markDelivered(about.id, System.currentTimeMillis())
        } else {
            records.putStub(about.id, stubUntil())
            records.dropCourierCopy(about.id)
        }
    }

    private suspend fun applyHub(r: MeshRecord) {
        dropSuperseded()
        if (records.byId(r.id) == null) return // a newer one is already here
        val c = contacts.byId(r.from) ?: return
        contacts.put(c.copy(isHub = true))
    }

    /** A key has arrived after things its owner signed: check them now, and act on them. */
    private suspend fun recheck(from: String) {
        val key = contacts.byId(from)?.signPublic ?: return
        records.unverifiedFrom(from).forEach { r ->
            if (!CryptoBox.verify(Wire.canonicalBytes(r), r.sig, key)) {
                MeshLog.w(TAG, "late key shows " + r.id + " was not from " + from)
                records.deleteById(r.id)
                return@forEach
            }
            records.markVerified(r.id)
            when (r.kind) {
                MeshRecord.KIND_RECEIPT -> applyReceipt(r.copy(verified = true))
                MeshRecord.KIND_HUB -> applyHub(r)
                MeshRecord.KIND_MAIL -> if (r.to == mailboxId && !contacts.isBlocked(from)) issueReceipt(r)
                MeshRecord.KIND_HOMEHUB -> if (r.to == mailboxId) finishHomeHub(r)
            }
        }
    }

    private suspend fun finishHomeHub(r: MeshRecord) {
        if (!contacts.isBlocked(r.from)) issueReceipt(r)
        finish(r.id)
    }

    /** Remove a record and remember its id, so that no peer can hand it back. */
    private suspend fun finish(id: String) {
        records.putStub(id, stubUntil())
        records.deleteById(id)
    }

    private fun stubUntil(): Long = System.currentTimeMillis() + STUB_MS

    // ---- housekeeping ---------------------------------------------------

    /** Expire old records, then shed other people's mail until we are back under the cap. */
    suspend fun sweep(): Int {
        val now = System.currentTimeMillis()
        records.stubExpired(now, stubUntil())
        val pruned = records.pruneExpired(now)
        records.pruneStubs(now)
        dropSuperseded()
        forget(now)
        announce()
        var dropped = 0
        dropped += letGo(now)
        dropped += shed()
        if (pruned > 0 || dropped > 0) {
            MeshLog.i(TAG, "sweep: " + pruned + " expired, " + dropped + " courier dropped")
        }
        return pruned + dropped
    }

    /** Other people's records, down to the cap. Who is taking most room is worked out afresh each round. */
    private suspend fun shed(): Int {
        var over = records.courierBytes() - prefs.courierCapBytes
        var dropped = 0
        while (over > 0) {
            val batch = records.shedFirst(SHED_BATCH)
            if (batch.isEmpty()) break
            for (r in batch) {
                // No stub: this was not finished with, and may be carried again when there is room.
                records.deleteById(r.id)
                dropped++
                over -= r.body.size + r.sig.size + 160
                if (over <= 0) break
            }
        }
        return dropped
    }

    /** Between sweeps too, or a flood has a quarter of an hour to fill the disk. */
    private suspend fun shedIfDue() {
        if (taken.incrementAndGet() % SHED_EVERY == 0) shed()
    }

    private val taken = AtomicInteger()

    /**
     * Let go of other people's mail this device has carried long enough.
     *
     * A phone is a courier, not a mailbox: holding a stranger's message for the full 30 days fills
     * the phone with post that will never be read on it, and leaves a record of who was writing to
     * whom for anyone who later reads the device. After [courierDays] it is stubbed and dropped.
     *
     * A hub never does this, whatever its setting says: it is the mailbox of record, and mail
     * waiting there is waiting for its owner to collect it.
     *
     * Only courier copies of `mail` go. Mail addressed to the owner, the owner's own post, notices
     * and the announcements that carry people's keys all stay until they expire.
     */
    private suspend fun letGo(now: Long): Int {
        if (prefs.isHub) return 0
        val days = courierDays
        if (days <= 0) return 0
        val before = now - TimeUnit.DAYS.toMillis(days.toLong())
        records.stubCarried(before, stubUntil())
        return records.pruneCarried(before)
    }

    /** Where people collect, and where this phone has been, kept only while it is of use. */
    private suspend fun forget(now: Long) {
        records.pruneHanded()
        contacts.forgetRefused(now - HOME_HUB_MEMORY_MS)
        contacts.allNow().forEach { c ->
            // Read again before writing: much may have changed since the list was.
            if (aged(c, now) != c) contacts.byId(c.mailboxId)?.let { contacts.put(aged(it, now)) }
        }
    }

    private suspend fun aged(c: Contact, now: Long): Contact {
        var kept = c
        if (c.lastMet > 0 && now - c.lastMet > Routes.VISIT_MEMORY_MS) kept = kept.copy(lastMet = 0)
        if (c.homeHub != null && now - c.homeHubAt > HOME_HUB_MEMORY_MS) kept = kept.copy(homeHub = null)
        if (c.lastSeen > 0 && (prefs.isHub || People.longAgo(c.lastSeen, now))) kept = kept.copy(lastSeen = 0)
        // A name announced before this version, which is the first to take one.
        if (c.name == Identity.shortCodeFor(c.mailboxId)) {
            val name = records.announcedName(c.mailboxId)?.let { cleanName(it) }.orEmpty()
            renamed(kept, name)?.let { kept = it }
        }
        return kept
    }

    // ---- contacts -------------------------------------------------------

    /**
     * Parse the payload of a QR code: subspace:1:mailbox:signPk:boxPk:name
     *
     * @param confirmed true when a person entered the code, false when a radio handed it to us.
     */
    suspend fun addContactFromString(s: String, confirmed: Boolean): Result<Contact> {
        val parts = s.trim().split(":")
        if (parts.size < 5 || parts[0] != "subspace") {
            return Result.failure(IllegalArgumentException("Not a Subspace contact code"))
        }
        return try {
            val mailbox = parts[2]
            val signPk = CryptoBox.unb64(parts[3])
            val boxPk = CryptoBox.unb64(parts[4])
            val name = cleanName(parts.drop(5).joinToString(":")).ifBlank { Identity.shortCodeFor(mailbox) }
            if (!Identity.keysMatch(signPk, boxPk, mailbox)) {
                Result.failure(IllegalArgumentException("Keys do not match the mailbox ID"))
            } else {
                // Entering a code for someone already met must not lose what we know of them.
                val known = contacts.byId(mailbox)
                val c = known?.copy(
                    name = name, signPublic = signPk, boxPublic = boxPk, confirmed = known.confirmed || confirmed,
                    forgotten = false,
                ) ?: Contact(mailbox, name, signPk, boxPk, confirmed = confirmed)
                contacts.put(c)
                if (confirmed) hubConfirmed(c)
                if (known == null) recheck(mailbox)
                if (confirmed) publishHomeHub()
                Result.success(c)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** The person using this device has checked the full address with its owner. */
    suspend fun confirmContact(mailboxId: String): Contact? =
        contacts.byId(mailboxId)?.copy(confirmed = true)?.also {
            contacts.put(it)
            hubConfirmed(it)
            publishHomeHub()
        }

    /** Confirmed by somebody who could see that it calls itself a hub. */
    private suspend fun hubConfirmed(c: Contact) {
        if (!c.isHub || c.hubConfirmed) return
        contacts.put(c.copy(hubConfirmed = true))
        // What it was told as a person leaves out what a hub is told.
        records.ownOfKind(mailboxId, MeshRecord.KIND_HOMEHUB, System.currentTimeMillis())
            .filter { it.to == c.mailboxId }.forEach { finish(it.id) }
    }

    /**
     * Keys that proved themselves, for a contact held with ones that cannot: the same bytes cut in the
     * wrong place used to be taken, and left somebody nobody could write to.
     */
    suspend fun repairKeys(id: String, signPublic: ByteArray, boxPublic: ByteArray) {
        val c = contacts.byId(id) ?: return
        if (Identity.keysMatch(c.signPublic, c.boxPublic, id) || !Identity.keysMatch(signPublic, boxPublic, id)) return
        contacts.put(c.copy(signPublic = signPublic, boxPublic = boxPublic))
    }

    /** It answered our challenge, so from now on it always has to. */
    suspend fun proved(mailboxId: String) {
        val c = contacts.byId(mailboxId) ?: return
        if (!c.proven) contacts.put(c.copy(proven = true))
    }

    /** A peer has proved who it is. Hubs do not keep a record of who visited. */
    suspend fun met(mailboxId: String, isHub: Boolean) {
        val c = contacts.byId(mailboxId) ?: return
        val visit = isHub && !prefs.isHub
        if (visit || c.isHub != isHub) {
            contacts.put(
                c.copy(isHub = isHub, lastMet = if (visit) System.currentTimeMillis() else c.lastMet)
            )
        }
        seen(c, System.currentTimeMillis())
        remembered(c)
        if (isHub && !c.isHub) publishHomeHub()
    }

    /**
     * Off the Write list, most often an old install of a phone that has a new address now. Their keys
     * stay, see [People]: what they signed still verifies and their receipts still count.
     */
    suspend fun forgetContact(id: String) = contacts.setForgotten(id, true)

    /** Everyone met nearby and not confirmed or starred, off the list. Whoever is met again comes back. */
    suspend fun forgetMetNearby(): Int =
        contacts.allNow().filter { People.clearable(it) }.onEach { contacts.setForgotten(it.mailboxId, true) }.size

    private suspend fun remembered(c: Contact) {
        if (c.forgotten) contacts.setForgotten(c.mailboxId, false)
    }

    /** Offer this person first when writing. Nobody is told, and it confirms nothing. */
    suspend fun setFavourite(id: String, on: Boolean) = contacts.setFavourite(id, on)

    // ---- the block list -------------------------------------------------

    fun blocked(): Flow<List<Blocked>> = contacts.blocked()

    suspend fun blockedNow(): List<Blocked> = contacts.blockedNow()

    /**
     * Stop showing or keeping anything this person writes. Mail and notices already here are hidden,
     * not deleted, so undoing it brings them back. It is about what the owner reads: this device
     * still meets theirs, carries their mail to other people and passes on their notices.
     */
    suspend fun block(id: String) {
        if (id == mailboxId || id == MeshRecord.BROADCAST) return
        val name = contacts.byId(id)?.name ?: runCatching { Identity.shortCodeFor(id) }.getOrDefault(id)
        contacts.block(Blocked(id, name, System.currentTimeMillis()))
        // Whatever of ours has not left yet is not for them now: where we collect, and receipts.
        val now = System.currentTimeMillis()
        records.ownOfKind(mailboxId, MeshRecord.KIND_RECEIPT, now).filter { it.to == id }.forEach { finish(it.id) }
        restateBlocked(now)
    }

    suspend fun unblock(id: String) {
        contacts.unblock(id)
        restateBlocked(System.currentTimeMillis())
    }

    /** Tell our hubs the list as it now is, instead of anything older still waiting to go. */
    private suspend fun restateBlocked(now: Long) {
        prefs.blockedAt = now
        val blocked = contacts.blockedNow().map { it.mailboxId }.toSet()
        records.ownOfKind(mailboxId, MeshRecord.KIND_HOMEHUB, now)
            .filter { it.to in blocked || contacts.byId(it.to)?.isHub == true }
            .forEach { finish(it.id) }
        publishHomeHub()
        onQueued()
    }

    suspend fun contact(mailboxId: String): Contact? = contacts.byId(mailboxId)

    /**
     * Find someone by the short code they would read out loud. Codes are 20 bits, so anyone can make an
     * address with somebody else's. One the owner has confirmed comes first; otherwise a code that
     * means two people means nobody.
     */
    suspend fun findByShortCode(code: String): Contact? {
        val found = allWithCode(code)
        return found.singleOrNull { it.trusted } ?: found.singleOrNull()
    }

    private suspend fun allWithCode(code: String): List<Contact> {
        val wanted = code.trim().uppercase()
        return contacts.allNow().filter { Identity.shortCodeFor(it.mailboxId) == wanted }
    }

    /** Messages waiting for whoever has this code. Nothing is said about whether anybody does. */
    suspend fun waitingForCode(code: String): Int = allWithCode(code).sumOf { waitingFor(it.mailboxId) }

    // ---- what a peer should get -----------------------------------------

    /**
     * A copy for the peer to carry: its band if it is nearer the destination, how many shares go with
     * the copy, and whether they come out of ours.
     */
    class Copy(val band: Int?, val shares: Int, val spend: Boolean)

    /** One meeting's load: the records, and which of them are copies to carry. */
    class Load(val records: List<MeshRecord>, val copies: Map<String, Copy>)

    /**
     * Choose what to hand this peer, given what it says it already holds.
     *
     * A hub is the mailbox of record, so it takes everything undelivered. A phone gets its own
     * mail, the public records, receipts for things it holds, and a limited courier load.
     *
     * @param carry destinations the peer says it is nearer to than we are, with its band for each.
     * @param since the peer's noticeboard cut-off, from its hello: no notice written before it.
     *   Zero is no cut-off. See [boardSince] for the one this device asks for.
     */
    suspend fun loadFor(
        peer: String,
        peerIsHub: Boolean,
        peerHas: Held,
        carry: Map<String, Int>,
        since: Long,
    ): Load {
        val now = System.currentTimeMillis()
        if (peerIsHub) {
            return Load(fetch(records.idsForHub(mailboxId, now, since).filter { it !in peerHas }.take(MEETING_LIMIT)), emptyMap())
        }
        val copies = courierLoad(peer, peerHas, carry, now)
        val wanted = LinkedHashSet<String>()
        wanted += records.idsForPeer(peer, now, since).filter { it !in peerHas }
        wanted += records.receiptRefs(now).filter { it.id !in peerHas && it.ref?.let { ref -> ref in peerHas } == true }.map { it.id }
        // Public records must not crowd out the mail, however many announcements there are.
        val base = wanted.filter { it !in copies }.take(MEETING_LIMIT - copies.size)
        return Load(fetch(base + copies.keys, copies), copies)
    }

    /** As they are to be sent: our own count of shares stays here, and the peer's goes with the copy. */
    private suspend fun fetch(ids: List<String>, copies: Map<String, Copy> = emptyMap()): List<MeshRecord> =
        ids.mapNotNull { id -> records.byId(id)?.copy(shares = copies[id]?.shares ?: 1) }

    /**
     * Which of other people's mail this phone should carry.
     *
     * Each message starts with [copies], 16 unless its writer chose more. A phone gives half of what it has left to whoever
     * passes, and once it is down to one it keeps that for the recipient or a hub. So one busy phone
     * can spread a message for someone who meets nobody else, and the number still has a limit.
     *
     * Mail with a known destination also goes to a phone nearer it than the nearest copy we know of,
     * shares or no shares. A hub has none: it loads a few phones a day.
     */
    private suspend fun courierLoad(
        peer: String,
        peerHas: Held,
        carry: Map<String, Int>,
        now: Long,
    ): Map<String, Copy> {
        val hub = prefs.isHub
        val people = contacts.allNow().associateBy { it.mailboxId }
        val hubs = people.filterValues { it.isHub }
        val towards = LinkedHashMap<String, Copy>()
        val spare = ArrayList<Candidate>()

        for (c in candidatesFor(peer, now)) {
            if (c.id in peerHas) continue
            val dest = destination(c, people)
            if (dest == mailboxId) continue // home already: it waits here for its owner

            val theirs = dest?.let { carry[it] }
            val fresh = now - c.reachedAt <= PROGRESS_LASTS_MS
            val best = dest?.let { minOf(bandTo(it, hubs, now), if (fresh) c.reached else Routes.NOWHERE) }
            if (theirs != null && best != null && theirs < best && (hub || c.already || c.copies < NEARER_COPIES)) {
                towards[c.id] = share(c, theirs)
                continue
            }
            val give = if (hub) c.copies < (if (dest == null) HUB_COPIES_PER_DAY else SPARE_COPIES) else c.shares > 1
            // Someone given a copy before who no longer has it may have it again.
            if (give || (c.already && (hub || c.origin == MeshRecord.ORIGIN_SELF))) spare += c
        }

        val out = LinkedHashMap<String, Copy>()
        towards.entries.take(COURIER_HANDOFF).forEach { out[it.key] = it.value }
        spare.sortedBy { it.copies }.take(COURIER_HANDOFF - out.size).forEach { out[it.id] = share(it, null) }
        return out
    }

    private fun share(c: Candidate, band: Int?): Copy {
        val spend = !prefs.isHub && c.shares > 1 && !c.already
        return Copy(band, if (spend) c.shares / 2 else 1, spend)
    }

    private suspend fun candidatesFor(peer: String, now: Long): List<Candidate> = records.candidates(
        peer, mailboxId, now, if (prefs.isHub) now - COPY_WINDOW_MS else 0L,
    )

    /** The hub a record is heading for, noted on it so whoever carries it knows too. */
    private suspend fun destination(c: Candidate, people: Map<String, Contact>): String? {
        val to = people[c.dest]
        val dest = if (to?.isHub == true) c.dest else to?.homeHub ?: c.via
        if (dest != null && dest != c.via) records.setVia(c.id, dest)
        return dest
    }

    private fun bandTo(dest: String, hubs: Map<String, Contact>, now: Long): Int =
        if (prefs.isHub) Routes.hubBand(mailboxId, dest)
        else Routes.phoneBand(hubs[dest]?.lastMet ?: 0, now)

    private suspend fun hubs(): Map<String, Contact> =
        contacts.allNow().filter { it.isHub }.associateBy { it.mailboxId }

    /** Where our mail for other people is heading, and how near to each hub we are. */
    suspend fun routesFor(peer: String, peerHas: Held): Map<String, Int> {
        val now = System.currentTimeMillis()
        val people = contacts.allNow().associateBy { it.mailboxId }
        val hubs = people.filterValues { it.isHub }
        return candidatesFor(peer, now).filter { it.id !in peerHas }
            .mapNotNull { destination(it, people) }.filter { it != mailboxId }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            .take(Wire.ROUTES_PAGE).associate { it.key to bandTo(it.key, hubs, now) }
    }

    /** Of a peer's routes, those we are nearer to. All it learns from us is these. */
    suspend fun carryAnswer(theirs: Map<String, Int>): Map<String, Int> {
        if (prefs.isHub) return emptyMap()
        val now = System.currentTimeMillis()
        val hubs = hubs()
        return theirs.keys.associateWith { bandTo(it, hubs, now) }
            .filter { (dest, band) -> band < Routes.UNKNOWN && band < theirs.getValue(dest) }
    }

    /**
     * Part delivery: for records the peer holds too, how near home a copy has got. Holders further
     * back then stop relaying to other phones. They keep their copy, and still give it to a hub or
     * the recipient, so a false claim slows one copy for a day and loses nothing.
     */
    suspend fun progressFor(peer: String, peerIsHub: Boolean, peerHas: Held): Map<String, Pair<Int, Int>> {
        val now = System.currentTimeMillis()
        val hubs = hubs()
        val out = HashMap<String, Pair<Int, Int>>()
        for (r in records.routed(now)) {
            if (r.id !in peerHas) continue
            if (peerIsHub) noteAtHub(r.id, r.via, peer, hubs, now)
            val age = now - r.reachedAt
            if (r.reached < Routes.UNKNOWN && age in 0..PROGRESS_LASTS_MS && out.size < Wire.PROGRESS_PAGE) {
                out[r.id] = r.reached to TimeUnit.MILLISECONDS.toMinutes(age).toInt()
            }
        }
        return out
    }

    private suspend fun noteAtHub(id: String, via: String, hub: String, hubs: Map<String, Contact>, now: Long) {
        val band = Routes.hubBand(hub, via)
        if (band < Routes.UNKNOWN) records.noteReached(id, band, now, now - PROGRESS_LASTS_MS)
    }

    suspend fun noteProgress(entries: Map<String, Pair<Int, Int>>) {
        val now = System.currentTimeMillis()
        entries.forEach { (id, e) ->
            val at = now - TimeUnit.MINUTES.toMillis(e.second.toLong())
            // Believed for two days from when this device got it, or somebody saying it over and over
            // could hold a message back for as long as it lasts.
            val since = records.byId(id)?.receivedAt ?: return@forEach
            if (now - since > HEARSAY_MS) return@forEach
            if (e.first < Routes.UNKNOWN && now - at <= PROGRESS_LASTS_MS) {
                records.noteReached(id, e.first, at, now - PROGRESS_LASTS_MS)
            }
        }
    }

    /** The peer says the whole load arrived. Only now do the copies count. */
    suspend fun confirmSent(peer: String, peerIsHub: Boolean, load: Load) {
        val now = System.currentTimeMillis()
        load.copies.forEach { (id, copy) ->
            records.markHanded(id, peer, now)
            if (copy.spend) records.spendShares(id, copy.shares)
            copy.band?.let { records.noteReached(id, it, now, now - PROGRESS_LASTS_MS) }
        }
        if (peerIsHub) {
            val hubs = hubs()
            load.records.forEach { r -> r.via?.let { noteAtHub(r.id, it, peer, hubs, now) } }
        }
    }

    /** Mail to pass on has arrived, so look for the next carrier now. At most once a minute. */
    fun relayNow() {
        val now = System.currentTimeMillis()
        if (now - lastRelay < RELAY_EVERY_MS) return
        lastRelay = now
        onQueued()
    }

    @Volatile
    private var lastRelay = 0L

    suspend fun heldIds(): List<String> = records.heldIds(System.currentTimeMillis(), HAVE_LIST_LIMIT)

    companion object {
        private const val TAG = "Mailbox"

        /** Characters in a name: what a radio can advertise. */
        const val MAX_NAME = 24

        /** One line, and short. Names come off the air as well as from the keyboard. */
        fun cleanName(name: String): String {
            val shown = StringBuilder()
            var at = 0
            while (at < name.length) {
                val c = name.codePointAt(at)
                at += Character.charCount(c)
                when (Character.getType(c).toByte()) {
                    // Invisible ones make two names that look the same, or run the line backwards.
                    Character.FORMAT -> Unit
                    Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> shown.append(' ')
                    else -> shown.appendCodePoint(c)
                }
            }
            val line = shown.toString().trim().take(MAX_NAME)
            // Never half an emoji at the cut.
            return (if (line.lastOrNull()?.isHighSurrogate() == true) line.dropLast(1) else line).trim()
        }

        /**
         * Newest notices read for the board. They are sorted into rooms afterwards, so this is high:
         * a low one would let a busy room push a quiet one off the board.
         */
        const val BOARD_LIMIT = 1_000

        private const val MAX_ADDED_ROOMS = 50

        /** How much of other people's mail a hub pushes onto a passing phone in one meeting. */
        const val COURIER_HANDOFF = 255

        /** Records one side sends, and the other accepts, in one meeting. The rest wait for the next. */
        const val MEETING_LIMIT = 400

        /** Ids the peer is told of at the start of a meeting: one frame of a filter, or ten of a list. */
        const val HAVE_LIST_LIMIT = 8000

        /** Copies of a message its writer's phone starts with, counting the one it keeps. */
        const val SHARES = 16

        /** The most a writer may choose instead. Every device believes up to half of it. */
        const val MAX_SHARES = 32
        val COPY_CHOICES = listOf(SHARES, 24, MAX_SHARES)

        /** Phones one phone gives a message to because they are nearer where it is going. */
        const val NEARER_COPIES = 8

        /** Phones a hub gives a message to in a day. */
        const val HUB_COPIES_PER_DAY = 8
        private val COPY_WINDOW_MS = TimeUnit.DAYS.toMillis(1)

        /** The same, when the destination is known but nobody nearer to it is passing. */
        const val SPARE_COPIES = 2

        /** How long a part delivery holds others back before they try again. */
        private val PROGRESS_LASTS_MS = TimeUnit.DAYS.toMillis(1)

        /** How long what others say of a copy they cannot show us counts for. */
        private val HEARSAY_MS = TimeUnit.DAYS.toMillis(2)

        /**
         * How far ahead of this build a peer's claim is still believable. An unsigned field, so
         * this is what stops one mischievous or misconfigured device telling a phone that build
         * 9999 exists, which it could never then get past.
         */
        const val VERSION_AHEAD_CAP = 20

        /** How long a newer build heard on the mesh is believed without being heard again. */
        private val VERSION_MEMORY_MS = TimeUnit.DAYS.toMillis(30)

        private const val RELAY_EVERY_MS = 60_000L

        /**
         * Days a phone carries other people's mail before letting it go. A week is long enough to
         * reach a hub by way of several meetings and short enough that a phone does not silently
         * become an archive of everyone else's post.
         */
        const val CARRY_DAYS = 7

        /** What the Settings screen offers. Zero is "until it expires", which is what a hub does. */
        val CARRY_CHOICES = listOf(2, CARRY_DAYS, 14, 0)

        /** How long a deleted or delivered record is remembered by its id. */
        private val STUB_MS = TimeUnit.DAYS.toMillis(30)

        private val KEYREG_TTL_MS = TimeUnit.DAYS.toMillis(365)
        private val RENEW_KEYREG_MS = TimeUnit.DAYS.toMillis(30)
        private val HUB_TTL_MS = TimeUnit.DAYS.toMillis(30)
        private val RENEW_HUB_MS = TimeUnit.DAYS.toMillis(10)

        /** A home hub is restated every 30 days, so silence this long means it is out of date. */
        private val HOME_HUB_MEMORY_MS = TimeUnit.DAYS.toMillis(90)
        private val CLOCK_SLACK_MS = TimeUnit.DAYS.toMillis(1)

        /** A clock that says earlier than this (1 December 2025) is one that has lost its time. */
        private const val CLOCK_FLOOR = 1_764_547_200_000L
        private val MAX_AHEAD_MS = TimeUnit.DAYS.toMillis(30)

        private const val SHED_BATCH = 100
        private const val SHED_EVERY = 64

        /** Mail kept for the owner from one person they have not confirmed, and from all of them. */
        const val ONE_STRANGER_BYTES = 2L * 1024 * 1024
        const val ALL_STRANGERS_BYTES = 20L * 1024 * 1024

        private const val MAX_HUBS_TOLD = 20
        private const val MAX_PEOPLE_TOLD = 100
    }
}
