# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

An Android app, plus a Windows PC node sharing the same mesh code, that lets people nearby
exchange short messages with no mobile network, no internet and no mains power. Messages hop between phones and wait in mailboxes until the owner
collects them. Low power is the design aim throughout. **The product names no organisation**: no "Laindon Club" or "the club" in screens,
web pages, help or comments. The package name and the `LDN-` code prefix are only identifiers.

Two documents hold the context the code cannot:

- `Grid-Down Mesh Messaging — Hand-off.md` — the design session that produced this app, including
  the research findings on Bluetooth range, iOS limitations, LoRa and solar. **Treat its decisions
  as settled unless the user says otherwise.**
- `README.md` — build and install steps, the field-test procedure, and the honest list of what is
  not implemented yet.

Status: a **test build** for a 4–6 phone trial, plus a PC node for a hub. All four
modules compile and lint passes, but nothing has been field-tested. The mesh has tests, in
`desktop/src/test`, because `:desktop` has a real store to run it on, and in `sim/src/test`.

## Commands

Requires JDK 17 or newer (`JAVA_HOME` if the one on `PATH` differs). Java 8 is too old: Gradle
9.7.1 takes 17 as its minimum. Last built here with JDK 21.

```powershell
./gradlew assembleRelease          # APK at app/build/outputs/apk/release/app-release.apk
./gradlew installRelease         # build what is published and push it to the attached phone
./gradlew installDebug           # the same with a debugger allowed. Same key, so either replaces the other
./gradlew lint                   # Android lint (catches NewApi against minSdk 24)
adb install -r app/build/outputs/apk/release/app-release.apk

# the single most useful thing during a field test
adb logcat -s NearbyTransport:V BleGatt:V SyncEngine:V Mailbox:V MeshService:V

# the PC node. :core and :desktop need only a JDK 17 or 21, no Android SDK, so this is also the
# fastest way to find out whether a change to the shared mesh compiles at all.
./gradlew :desktop:run
./gradlew :desktop:installDist   # desktop/build/install/subspace/bin/subspace.bat
./gradlew :desktop:nativeZip     # Subspace.exe and a cut-down runtime, in build/distributions
./gradlew :core:compileKotlin
./gradlew :desktop:test          # the mailbox and exchange, two or more real nodes, no radio
./gradlew :sim:run               # watch the mesh: office, buildings, town
./gradlew :sim:run --args="batch 2 4"   # the same without a window, as tables (about 10 minutes)
./gradlew :sim:test              # includes the model against real mailboxes, about 2 minutes
```

The Gradle wrapper is committed. `local.properties` (the SDK path) is not.

Versions are pinned in the root `build.gradle.kts`: AGP 8.6.1, Kotlin 2.0.20, KSP 2.0.20-1.0.25,
compileSdk 35, minSdk 24. Gradle is 9.7.1, in `gradle/wrapper/gradle-wrapper.properties`. Core library desugaring is on in `:app` because `:core`
uses `java.util.Base64`, which Android only has from API 26.

## Saving and publishing

Standing instructions from the user, so there is no need to ask each time:

- **Save project changes here**: when a piece of work is done and its tests pass, commit it and push to
  `origin` (`laindonlad/subspace`, private).
- **When the apps are compiled, publish them too**: raise `subspace.version`, run `./gradlew updateDownloads`,
  then commit and push `../subspace-downloads` (public). It holds only the two apps, its README and
  `version.json`. Without a higher version no app sees the build as newer. A build made only to check that
  something compiles is not a release.

## Architecture

Four Gradle modules, three of them shipped. `:core` is plain Kotlin/JVM and **must not import
`android.*`** — that restriction is what lets the phone and the PC run one copy of the mesh
instead of two that have to be kept in agreement.

```
:core        the mesh. No Android, no platform.
  sync/        SyncEngine: the exchange script, driven off whatever Transport is connected
  core/        Mailbox (compose, ingest, receipts, expiry, courier load) + Routes (which of two
               devices is nearer a hub) + People (who the Write screen offers) + Rooms (the noticeboard) + Settings interface
  data/        MeshRecord, Contact, and the RecordStore / ContactStore interfaces
  proto/       Wire: canonical signing bytes and the frame encodings
  crypto/      CryptoBox (primitives) + Identity + SecretStore interface
  transport/   Transport interface; StreamTransport, StreamFraming, QueueInputStream,
               TcpTransport, MultiTransport, PeerCooldown
  hub/         HubWebServer (noticeboard page) — both platforms serve the same one — and
               AppDownload, the copy of the Android app a hub hands out on it
  update/      Updates: the About screen's Update button. Reads version.json in the public downloads repo
  util/        MeshLog (each platform installs a sink)
  art/         Art: icons, logo, the scene and its colours, as path data. Nothing in it draws.
               About: the words of the About screen (the About button on the header), for both apps

:app         Android
  ui/          Compose screens, watching MeshState and MeshViewModel
  update/      Updater (fetch, then a PackageInstaller session), AutoUpdate, InstallReceiver
  service/     MeshService (foreground, type connectedDevice) + MeshState + Alerter (buzz and pip)
  data/        Room: MeshDb and the DAOs implementing the :core store interfaces
  transport/   NearbyTransport + BleGattTransport + BleCallerTransport (only where there is no
               Play services, and the one place a phone dials) + BluetoothSppTransport
  core/        Prefs (implements Settings)
  hub/         LocalHotspot + OwnApk (this phone's own APK, for the hub page and for passing on)
  AndroidMesh  the factory that hands :core Room, SharedPreferences and logcat

:desktop     Windows
  bt/          WindowsBleTransport + BleHelper (drives src/main/csharp/SubspaceBle.cs), and
               WinBluetooth (JNA: paired devices + RFCOMM) + WindowsBluetoothTransport
  store/       SqliteStore, FileSettings, FileSecretStore, NodeFiles
  ui/          Widgets, ClientModel (the MeshViewModel equivalent) and Screens (the phone's four
               plus Node). Keep the wording in step with the phone's Screens.kt
  DesktopNode  the MeshService equivalent; Commands, NodeWindow, Console, NodeState
  BundledApp   the Android APK carried inside desktop.jar, for the hub page to hand out
```

**`Mailbox` knows nothing about radios, and `Transport` knows nothing about records.** Everything
above `Transport` deals in opaque byte frames. That seam is what lets raw BLE GATT (needed later
for iOS and ESP32 nodes), BLE Coded PHY and a LoRa bridge be added as further `Transport`
implementations without touching the mailbox or the sync logic. Resist any change that reaches
across it.

:sim is a fourth module, a simulator that ships with nothing. It runs several forwarding schemes over
the same people and radio contacts. `Mesh.kt` models `Mailbox.loadFor`, `courierLoad`, `ingest` and
`confirmSent` (the real ones use the wall clock), and uses the real `Routes` and limits. **Change those
rules and `ParityTest` fails until the model is changed too.** Radio figures are in `Devices.kt` and
`Radio.kt`; they are assumptions until the field test.

### The transports, and why the roles are asymmetric

Nearby Connections is Google Play services and has no PC implementation, so a PC is invisible
through it. Phones and the PC therefore also share **BLE GATT, which needs no pairing**: the phone
(`BleGattTransport`) advertises the Subspace service and answers, the PC (`WindowsBleTransport`)
scans and calls every phone it hears. GATT writes and notifications are ordered and lossless, so
each direction is treated as a byte stream under `StreamFraming`; there is no chunk protocol.
Windows BLE is WinRT, so a small C# helper, built by Gradle with the csc.exe that ships with Windows
(C# 5, no SDK) and carried in the jar, does the radio work over stdin/stdout.

**Bluetooth Classic RFCOMM** stays as the link to phones that happen to be paired, where:

- the **phone only listens** (`BluetoothSppTransport`), on a server socket with an SDP service
  record. It never scans and never dials, which keeps it to `BLUETOOTH_CONNECT` alone — no
  `BLUETOOTH_SCAN`, no location — and costs almost no power;
- the **PC only dials** (`WindowsBluetoothTransport`), walking the Windows pairing list.

That removes the duplicate-connection tiebreak entirely and puts the work on the mains-powered
end. The consequence to remember: **two PC nodes cannot meet over Bluetooth**, only over TCP.

`WinBluetooth.connect` leaves the RFCOMM `port` at zero and sets a `serviceClassId`, which makes
Windows run the SDP query itself. That is what lets the Android side use the stable public
`listenUsingInsecureRfcommWithServiceRecord` API, and it is the reason there is no
`WSALookupServiceBegin` marshalling in there.

Nearby reports an endpoint once, when it comes into range, so `NearbyTransport` schedules its own
repeat meetings: 60 s, doubling to 5 minutes, reset by `Transport.wake()`. `Mailbox.onQueued` is
what calls `wake`; it is a bare callback, and the mailbox still knows nothing about radios.

`MultiTransport` runs Nearby, BLE and RFCOMM under one `SyncEngine`, prefixing peer ids with the
index of the transport they arrived on.

`Heard` (in `:app`) lists what the radios have heard, met or not, for the Write screen's "Heard
nearby". Nearby and the BLE caller feed it; `StreamTransport.runLink`'s `onAdvert` gives a BLE link's
name, which no BLE advert carries. A heard device becomes writable only once a meeting brings its
keys, and its advertised code only picks a contact already held: it is never identity.

### Handing out the app, with no internet

The Update button needs GitHub, which is the one thing nobody has in the week the app is for. So
the app hands itself out two ways, neither of which touches the internet:

- **The hub web page** serves it at `/app`, with `/subspace-android.apk` for the bytes. `:core`'s
  `AppDownload` is the seam: version, exact length and a `() -> InputStream`. A phone hub supplies
  `OwnApk.forDownload`, which is the install it is itself running; a PC hub supplies
  `BundledApp.download`, the APK carried **inside desktop.jar** by the `bundleApp` task.
  `AppDownload.size` must equal what `open()` yields — it is promised to the browser as the
  content length, and a wrong one truncates the download into an APK Android refuses.
- **About → Pass the app on** (`AppSender`) copies `applicationInfo.sourceDir` into
  `cacheDir/share` and hands it to `ACTION_SEND`. Android's own share list does the transfer, so
  Bluetooth file transfer and Quick Share both appear and there is no transfer code here. The
  receiving phone needs no app, no pairing beyond accepting the file and no Play services.
  `OwnApk` returns null for a split install, because handing on one APK of several makes a broken
  install rather than an error.

**The APK is inside desktop.jar, not beside it.** The jar is the one file both Windows layouts have
(the zip's `lib/`, the exe's `app/`), so nothing has to guess a path the way `Updater.home()` does,
and `Swap` replaces `lib` wholesale, so a PC that updates itself hands out the matching app
afterwards with nothing further to do.

**`:desktop` must not depend on `:app`.** `bundleApp` copies the APK if one happens to have been
built and `mustRunAfter(":app:assembleRelease")` orders the two when something has asked for both,
which `updateDownloads` does. A `dependsOn` would make `:core` and `:desktop` need the Android SDK
and take away the fastest check that a change to the shared mesh compiles. A build with no APK
carries none, says so at startup and in `status`, and the page offers Bluetooth instead.

### How a message travels

`Mailbox.compose()` seals to the recipient's X25519 key, signs, and stores with `origin = self`.
Nothing is sent at that moment. When `NearbyTransport` connects to a peer, `SyncEngine` runs the
same script on both sides (there is no client and no server in a cluster):

1. **hello** — mailbox ID, both public keys, a nonce and a signature. The mailbox ID is the hash
   of the two keys, so the address proves its own keys with no directory and no club signature.
   A verified hello is itself a key announcement and becomes a contact. It also carries `since`,
   the oldest notice this device wants (`Mailbox.boardSince`); absent, as from an older node,
   means no cut-off. And `app`, the build it is running, which is how a device that never sees
   the internet finds out that it is behind. From `v` 4 also `eph`, a key for this meeting only.
   **proof** — from `v` 4: each side signs both hellos (`Wire.proofBytes`), so a recorded hello is no
   use, and everything after is sealed with `LinkCipher`, keyed from the two `eph`. A device that can
   prove says so in its nonce (`Wire.newNonce`), which the hello's signature covers. **A peer that
   cannot prove, an app before 0.13, is refused at its hello** (`Wire.PROOF`): its hellos could be
   replayed and its mail re-signed. The user chose this on 2 December 2026, with only test phones about.
2. **have** — what we already hold, so nothing is sent twice: a `HeldFilter`, 2 bytes an id.
3. **prog** — part delivery: how near home a copy of something both hold has got.
4. **routes** / **carry** — to a phone, the hubs our mail is heading for with our band for each; it
   answers with the ones it is nearer to. Skipped when there is nothing to ask.
5. **rec** — one record per frame, chosen by `Mailbox.loadFor()`: a hub takes everything
   undelivered, a phone gets its own mail, the public kinds, receipts for what it holds, and a
   limited courier load.
6. **done**, then **bye** — bye means "your done reached me", so everything before it did. Hang up
   only after both have said it; hanging up on done cut off whatever Nearby was still sending.

`SyncEngine` is given a revision other than its own only by tests, to play an older app. A frame that fails to open ends the meeting, and
nothing queued behind it is read. Frames from one peer are handled by one reader in
order; a coroutine per frame would let `done` overtake records.

### Who carries what

- **Home hub** (opt-in): a `homehub` record, sealed to each hub and person the owner has *confirmed*.
  A hub passes it on to hubs its operator has confirmed. A phone takes one only from its owner and
  passes it to nobody; it is how a friend's phone can route before its message meets a hub.
- **Destination** (`MeshRecord.via`): a hub writes the recipient's home hub on the record as it
  hands it out. Unsigned, so it must never decide anything but where a copy goes.
- **Band** (`Routes`): how near a device is to a hub, from how lately the phone met that hub and
  nothing else. No position is measured, typed, stored or sent, not even a hub's: the user removed
  it because people would distrust it. Do not bring it back.
- **The rule**: mail with a destination goes to a phone in a strictly smaller band than both ours and
  the nearest copy known (`reached`, believed for 24 hours). So every chain ends. Beyond that a
  message has 16 copies, or 24 or 32 if its writer chose (`Settings.copies`,
  `MeshRecord.shares`): a phone gives half of what it has left to whoever
  passes, and keeps its last for the recipient or a hub. A hub gives 8 a day, or 2 when a destination
  is known. Mail at its home hub waits there. A nearer phone may take an extra copy at no cost.
- **`shares` is unsigned and capped on arrival** at half of 32 (the most anyone can
  choose), and sent only by `Mailbox.fetch`, which
  replaces our own count. Shares are spent on `confirmSent`, so a dropped link can add a copy or two.
- **Part delivery is gossip**, so it only stops phone-to-phone relaying. It must never delete a copy
  or stop one going to a hub or the recipient.
- **A phone lets go of what it only carries**, after `Settings.courierDays` (7 by default, 0 for
  never). `Mailbox.letGo` in `sweep` stubs then drops courier copies of `mail` by `receivedAt`,
  which is local and never sent, so `ingest` keeps whatever it is given. Only `kind = 'mail'` with
  `courier = 1`: mail to the owner, the owner's own post, notices and the `keyreg`/`hub`
  announcements that carry people's keys all stay. **A hub never does it at all** — it is the
  mailbox of record, so `letGo` returns early on `isHub` whatever the setting says. The stub is
  needed or the next peer hands the record straight back and spends another of its copies here;
  it is capped at `STUB_MS` so a flood of far-dated records cannot leave a phone refusing real
  mail for ever. `:sim` does not model `sweep`, so its tables are optimistic for any run longer
  than the retention — the default `batch 2 4` is two days, well inside it.

`Mailbox.ingest()` is the only way a record enters the store. It dedupes by `id`, rejects expired
records, rejects a bad signature when we hold the sender's key, decrypts anything addressed to us,
issues a receipt for mail that has arrived, and acts on an incoming receipt by marking our own
outbound record delivered and dropping any courier copy.

### Invariants

- **`Wire.canonicalBytes()` is frozen.** Field order and separators define every signature ever
  made. Changing it silently invalidates all existing records.
- **Records are append-only.** `insertIfNew` uses `OnConflictStrategy.IGNORE`, so late,
  out-of-order and repeated delivery are all no-ops. Local bookkeeping columns (`text`,
  `deliveredAt`, `readAt`, `courier`, `verified`, `origin`, `deletedAt`) are never
  transmitted.
- **Deleting is a tombstone, not a `DELETE`.** Without the id, the next peer hands the record
  straight back. Deleted mail *to us* has its body cut to one byte and must never be offered to
  a peer (the signature no longer matches, hence the `LENGTH(body) > 1` checks). Deleted mail *from
  us* loses only its text and still travels; a deleted notice keeps its body, still travels, and stays on the hub web page.
- **A finished record leaves a stub** (`stubs` table, 30 days), which `exists` and `heldIds` count:
  delivered, deleted, expired, or replaced by a newer announcement. Mail shed for space does not,
  so that a flood cannot make a hub refuse real mail for a month.
- **A receipt counts only if it is verified, from the record's recipient and to its writer.** Anything
  less lets anyone who has seen an id destroy the message: ids are chosen by writers, so they can send
  the recipient their own mail under it and use the receipt. For the same reason mail is acknowledged
  only once its sender is proven (`recheck` does it when the key comes late). One that arrives before its sender's key is
  acted on by `Mailbox.recheck` later, which is why `keyreg` still goes to every phone.
- **Filter before limiting.** Offers are chosen by id, what the peer holds is taken out, and only
  then is a limit applied. The other way round, the first 50 hid everything behind them for ever.
- **`HeldFilter` is salted with both hellos' nonces.** Without that, an id could be made up to look
  like somebody else's message and hide it. It can wrongly say "held" (1 in 1,700, never the reverse),
  which delays a record to the next meeting. So never delete anything because a filter says a peer has it.
- **Announcements (`keyreg`, `hub`) are reused**, not made afresh at each start. See `publishOnce`.
- **A `keyreg` body is signPk || boxPk || name, a zero byte, then JSON** (`Wire.keyRegBody`, read only by
  `Wire.keyRegName` / `keyRegExtra`): `dev`, this phone's tag, and `rooms`, what its owner says about the
  rooms they own. It rides on the `keyreg` on purpose: that already goes to every phone, is replaced by a
  newer one, and proves itself, so neither schema nor `:sim` had to learn a new kind. A name from an app
  before 0.16 runs to the end of the body; 0.15 shows the JSON as part of the name until it is updated.
- **The device tag is `Wire.deviceTag` of ANDROID_ID** (Windows: `MachineGuid`), a hash and never the value.
  ANDROID_ID stays the same through uninstalling and installing again, which is the point: the user chose
  it on 2 December 2026 so that a reinstall does not get round a block or a room ban, knowing it is a
  lasting tag that follows a person about the mesh. It is the phone's own word: a rebuilt app can say
  anything, and a factory reset changes it. So someone can claim another's tag to get them blocked with
  themselves, which is why **a confirmed contact is never blocked by tag** (`blockSamePhone`), only by hand.
- **`Wire.homeHubBytes()` is frozen** too.
- **A notice's room is the first line of its signed body** (`Room: First aid`), and a reply's parent
  the next (`Re: <id>`), read and written only by `Rooms`. `Rooms.threads` trusts neither: a parent can be
  missing, in another room, or part of a circle, and four levels is enforced only by how it is shown. No heading is General. There is no column, no record kind and no room list on the mesh, so
  always show `Rooms.read(r).text`, never `r.text`. Rooms are sorted out after the query, hence the high
  `Mailbox.BOARD_LIMIT`. Rooms someone adds are a local setting; nobody is told until a notice is in one.
- **A room made from 0.16 on belongs to whoever made it**, and its name carries their address
  (`Room: First aid @<address>`, `Rooms.owned`); show `Rooms.label`, never the name. Only the owner's own
  `keyreg` says who is banned from it (by address and by device tag) or that it is closed, so nobody else
  can do either: another person's announcement about "First aid" is about their own room. A notice that a
  rule forbids is dropped and stubbed at `ingest`, and `purgeRooms` drops what is already held whenever an
  announcement arrives, since the rule and the notice come in either order. Closing takes the owner's own
  notices too. General, and rooms from before, belong to nobody. Bans are public, unlike blocks: every app
  has to know one to keep to it. `Wire.MAX_OWNED_ROOMS` and `MAX_BANNED` keep the `keyreg` inside 16 KB.
  `readAt` on a notice is local and set when its room is seen; your own start read, web posts do not.
- **A device is sent no notice written before it joined.** `Settings.joinedAt` is stamped by
  `announce()` on first run, and only on a device holding nothing, so an install that predates the
  setting keeps its board and the notices still reaching it. The hello declares it and
  `idsForPeer` / `idsForHub` apply it to `notice` alone: a `keyreg` is reused rather than reissued,
  so it is nearly always older than a newcomer, and without it nothing that person signs verifies.
  A hub declares zero and so backfills — it serves the board on its web page to people with no app.
  Unsigned, because the only person a lie about it can cost anything is the peer that told it.
- **A notice whose signature cannot be checked says so** on both boards and the web page.
- **Blocking is about what the owner reads, never what the device carries.** It filters the inbox
  and own board (not the hub web page), and drops new mail *to us* with a stub and **no receipt**:
  someone blocked learns nothing. The `blocked` table is by address, since a sender need not be a
  contact. Blocking also notes the phone's tag (`Settings.blockedDevices`), and any other address whose
  `keyreg` says the same phone is blocked when it arrives, named "(same phone as ...)". A block is
  private and a room ban public, so blocking never bans anyone from the owner's rooms.
- **The block list leaves the device only inside the sealed `homehub` record to a confirmed hub**, so
  a carrier cannot tell a block from a home hub. The hub drops that mail (`refused` table) and stubs
  it, which looks like holding it. It is never passed to another hub, or to a friend.
- **`Wire.refuseBytes()` is frozen** too, and so are `Wire.proofBytes`, `Wire.idFor`, the nonce mark and
  `Bound`.
- **A record id is `Wire.idFor`, the hash of what it is on**, and is refused when it is not. Ids used to
  be random, so anyone who had seen one could send something else under it first. An id without
  `Wire.ID_MARK` is from an app before 0.13 and is refused; `publishOnce` remakes our own announcement
  if it is one of those. Two records saying the same thing have one id, so a forged copy that reaches a
  device before the writer's key does holds the genuine one off until `recheck` drops it: a delay only.
  Test records must be made with `idFor`, or they are refused for their id and the test proves nothing.
- **Mail carries its writer's address inside the envelope** (`Bound`), in characters that show as
  nothing, and a message whose inside names somebody else, or nobody, is refused. Without it, a
  courier could re-sign an envelope it cannot open as its own, and read a reply quoting it.
- **A newer version is learnt from peers, never from the internet.** `app` in the hello says which
  build each side is running; `Mailbox.noteVersion` keeps the highest heard and `newerVersion` is
  what the screens show. Unsigned, like `since`, so it is capped at `VERSION_AHEAD_CAP` builds
  ahead — nobody can point a phone at a version that will never exist — and believed for 30 days
  only, so a lie ages out while a real one is heard again at the next meeting. It decides nothing
  in the exchange, which is what the revision is for. Grid down each app only says how to catch
  up: a hub's web page or "Pass the app on".
- **A phone updates itself once a peer says a newer build exists** (`AutoUpdate`, chosen by the user on
  2 December 2026; Settings → "Update by itself", on by default). The hello only starts a look at
  `version.json`, at most once a day per build; what installs is still only what is signed with
  `subspace.signer`, and Android refuses another key or an older build whoever asks. It waits for an
  unmetered network and for the app to be off screen, then installs through a `PackageInstaller`
  session: from Android 12 with no prompt, before that through a notification (`InstallReceiver`).
  The mesh comes back by `MY_PACKAGE_REPLACED`. Nothing looks on a timer, and the PC does not do it.
- **`AttackTest` is the audit of December 2026**, each attack against the real code. Never weaken one to
  get a change past it.
- **JSON from anybody else is read only through `Wire.json`**, which checks `plainJson` first. Android's
  parser recurses, so one frame of brackets is a stack overflow, which `catch (e: Exception)` misses.
- **`Wire.wellFormed` decides what a record may say**: above all that `from` is an address, because
  screens show it. Never show a raw `from`. Check our own signature on anything from our own address.
- **Keys are checked with `Identity.keysMatch`, never the hash alone.** The hash runs both keys together,
  so the same bytes cut elsewhere give the same address and a key that does not work.
- **`isHub` is the other device's word.** What only hubs are told goes to `Contact.trustedHub`, which
  needs the owner to have confirmed it while it was a hub (`hubConfirmed`).
- **The storage cap counts and sheds courier records only**, unproven senders first, then whoever takes
  most room, and by `receivedAt`: `created` is whatever the writer put. Mail to the owner from people
  not confirmed has its own limits. Web posts are `courier`, so a hub can shed them.
- **`lastMet` is kept for hubs only, by phones only**, and forgotten after 30 days. For people there
  is only `lastSeen`, a day with no time in it, forgotten after 30 days too. A hub must not log who
  visits it, so it keeps neither, and its Write list leaves nobody off.
- **Not seen for 30 days means off the Write list, never deleted** (`People.listed`). The keys have to
  stay, or that person's signatures and receipts stop counting. Favourites and trusted contacts are
  always listed. Seen means met, or a public record or something to us from them; never mail being
  carried, which would leave a note of who was writing.
- **Forgetting is a flag, not a delete** (`Contact.forgotten`), for the old address a reinstall leaves
  behind. It takes anyone off the Write list, even a favourite, a trusted contact or on a hub, and is
  cleared only by meeting them or verified mail to us, never by a `keyreg`: those are reused and passed
  on for ever. A reinstall is never matched to the old entry by name, since anyone can use any name.
- **A `keyreg` renames somebody already known**, unless the contact is trusted and has a real name: a
  ticked contact must not turn into somebody else. Blank or a bare code never replaces a name.
- **A name is saved by a button and a confirmation**, never as it is typed, and that restarts the
  radios (`MeshService.restart`, `DesktopNode.restart`) because the advert carries it.
- **A receipt's `ref` lives inside its signed body**, not in the JSON. The column is derived on
  parse. Sending it separately would let a courier retarget an acknowledgement at other mail.
- **`to` and `from` are SQL keywords**, so the columns are `to_mb` / `from_mb` while the wire
  format keeps the short names.
- **`MeshRecord` and `Contact` override `equals`/`hashCode`**, because `ByteArray` fields make the
  data-class defaults wrong. `equals` is the id plus the local columns that can change: on the id
  alone, `StateFlow` and Compose drop updates such as "delivered". Add new mutable columns to it.
- **`:core` must not import `android.*`.** `MeshLog` replaces `android.util.Log`, `CryptoBox`
  uses the JDK's base64 rather than `android.util.Base64` (byte-identical output — and it has to
  be, because `canonicalBytes` base64s the body before signing it), and `Context` is gone in
  favour of the `RecordStore` / `ContactStore` / `Settings` / `SecretStore` interfaces. The one
  exception is the Room annotations on `MeshRecord` and `Contact`, pulled in `compileOnly`.
- **`StreamFraming` is shared on purpose.** Four-byte big-endian length, then the frame. Two
  separately written nodes have to agree on it exactly, so neither end gets its own copy.
- **The first frame on every stream link is the advertise string.** Nearby supplied the peer name
  and hub flag from its discovery layer; a stream has none, so both sides write their
  `Transport.advertiseName` before reading anything. It is untrusted — the signed hello that
  follows is what establishes identity.
- **`SqliteStore` and `MeshDao` are two hand-kept copies of one schema.** Change a column or a
  query in one and change the other in the same commit. A mismatch cannot break a signature; it
  makes one node hand a peer the wrong records, which is worse to debug.
- **Meeting someone proves their keys, not their name.** A contact added by a radio has
  `confirmed = false` and is labelled "met nearby, not confirmed". Only a person entering a code
  or checking the full address sets it. Never confirm on the short code: 20 bits is forgeable.
- **Pictures are `Art` path data in `:core`, drawn by a `Graphics.kt` in each app.** No image files, no
  looping animation (battery). Only absolute M, L, C, Q, Z: the PC's parser knows no others. The launcher
  icons are hand copies of the logo; the exe's is drawn by the build (`IconFile`). An avatar's colour and initials prove nothing; only its tick does,
  shown for a trusted contact and, on mail received, a verified signature. Lit links are real linked peers.
- **The three BLE UUIDs appear in two files** — `BleGattTransport.kt` and `SubspaceBle.cs`.
  `BleCallerTransport` and `WindowsBleTransport` both read them from there; keep it that way.
- **Changing a Room entity needs a migration.** `fallbackToDestructiveMigration` would wipe mail.
- **The Subspace RFCOMM service UUID appears in two files** — `BluetoothSppTransport` and
  `WindowsBluetoothTransport`. Change one only and the two platforms never see each other.
- **Unverified senders are stored, not refused.** A courier has to carry mail from strangers, so
  an unknown sender means `verified = false` and a UI note, not a drop. A *known* key with a bad
  signature is forgery and is dropped.
- **Mailbox ID is the hash of both public keys** (signing and encryption), 128 bits, hex. The
  `LDN-XXXX` short code is 20 bits of it and is display only — never route on it.

### Deliberate limits

Body 16 KB (no photos), one record per Nearby frame, 255 courier messages handed to a passing
phone per meeting, 400 records sent to or accepted from one peer per meeting, 8000 ids listed, 90 s session timeout, 60 s
per-peer reconnect cooldown, 50 MB courier storage cap, 30-day default expiry, 366 days the longest, 7 days carrying
other people's mail, 1,000 frames and 12 MB waiting per meeting, 2 MB of mail from one unconfirmed person
and 20 MB from all. On the web page: 16 KB a post, 10 posts an address and 60 in all per 10 minutes, 40
connections, local addresses only. They are named
constants in `Wire`, `Mailbox`, `SyncEngine`, `NearbyTransport` and `Prefs` — change them there,
not inline.

## Things that will bite

- **Nearby needs different permissions on every Android generation**, and silently does nothing
  if any are missing: Bluetooth scan/advertise/connect from API 31, `NEARBY_WIFI_DEVICES` and
  notifications from 33, plain location up to 32 only. See `MainActivity.requiredPermissions()`.
- **No Google Play services means no Nearby, so the device calls instead.** Amazon Fire tablets,
  Huawei phones without it and de-Googled ROMs get `Nearby Connections API is not available`, so
  `NearbyTransport.isAvailable` leaves that transport out rather than retrying for ever and
  `MeshService` adds `BleCallerTransport`, which takes the PC's role: scan for the Subspace service
  and call what it hears. Only `SERVICE_MISSING`, `SERVICE_INVALID` and `SERVICE_DISABLED` count as
  a no, because an old or mid-update Play services may still serve Nearby. **A phone that has
  Nearby never calls over BLE**, so the asymmetry holds everywhere else. Two consequences: a caller
  reaches only devices that advertise, so a phone with "Answer a PC hub" off is invisible to it; and
  two callers in range can link twice at once, costing a repeated exchange and a copy or two of
  `shares`, since neither knows who the other is before the hello.
- **Brands kill background services.** Samsung and Xiaomi need their own battery screens, not
  just Android's. dontkillmyapp.com has the per-brand steps. `MainActivity` and `BootReceiver`
  start the service unless the user has pressed Stop (`serviceEnabled`, on by default).
- **No default arguments on Room DAO methods** — callers pass the limits explicitly.
- **`LocalHotspot` is `@RequiresApi(O)`**; `MeshService.hotspotController()` gates on SDK level
  and returns null below Android 8.
- **Hub phones held at 100% charge swell.** The UI says so; keep saying so.
- **`INTERNET` is needed to open a socket at all on Android**, not to reach the internet. Hub
  mode binds one for the noticeboard page; without the permission NanoHTTPD fails with
  "Permission denied". The manifest comment explains why it is there, and it should stay. Updating
  is the only thing that uses the internet: the button, and on a phone `AutoUpdate` once a peer's
  hello has named a newer build. Never check on a timer: the hello is how a device knows it is behind.
- **Publishing**: raise `subspace.version` in `gradle.properties`, then `./gradlew updateDownloads`, which
  writes to `../subspace-downloads`, a clone of the **public** repository, then commit and push that one. This
  source is **private**: never push any of it, or its commit email, there. On
  the PC `Swap.java` replaces `lib` after the app closes; it must need nothing but the JDK.
  The Windows zip is **about 40 MB**, not 29, because it carries the APK; that is the price of a PC
  hub being able to hand the app out grid down, and it is paid on a download people make while
  there is still internet.
- **A PC hub needs no pairing, but the phone's "Answer a PC hub" switch must be on** (the default).
  On the paired fallback, `service not found (10108)` means paired but not listening.
- **Only one signing key may ever publish.** An APK signed with another key will not install over the
  last, and uninstalling deletes the identity. It happened at 0.4 and again at 0.9, from building on two
  PCs. `updateDownloads` checks the APK against `subspace.signer`; never change that value to get past it.
  **`version.json` is signed with it too**: `Updates` believes only the `signed` copy inside, checked against
  `Version.SIGNER`, so the GitHub account alone cannot put code on a PC. The open copy beside it is for 0.11
  and older; never read it. A Windows download fetched by hand has no such check. The zip and the exe both keep keys in `%LOCALAPPDATA%\Subspace`, outside the
  program folder. `IdentityTest` fixes that path, the key names and a 0.2 identity, and `updateDownloads`
  runs it. **The release build is what is published**, and `updateDownloads` refuses a debuggable one, which would
  let anybody with the unlocked phone copy its keys out. Never move or rename any of those without carrying the old keys across.
- **The exe cannot update itself.** `./gradlew :desktop:nativeZip` wraps the node as `Subspace.exe`
  with a jlink runtime inside, so a PC needs no Java at all, and `updateDownloads` publishes it
  **beside** the zip as `subspace-windows-exe.zip`, about 75 MB against the zip's 40. It is beside
  and not instead: the Update button is tied to the jar layout, because `Updater.home()` wants
  `desktop.jar` beside `bin/subspace.bat`, `unpack` checks for both, and `Swap` moves `lib` and
  `bin` and restarts through `javaw.exe`. An app image has `app/` and `runtime/` and neither of
  those files, so `home()` returns null and that copy says "not started from the Windows download"
  and asks to be downloaded again by hand — a dead end, not a broken install. Teach `Updater` and
  `Swap` the app-image layout before making the exe what the button fetches (`Updates.ZIP`). A
  third file in `version.json` is safe because `Updates.check` looks up its own file by name, so
  nothing else sees it; every release now adds about 135 MB to the public repository's history.
- **Every build of the exe is copied to `C:\Subspace`** (`subspace.install`, task `installExe`), where the user
  runs and pins it. If it is running there the build only warns, so look for `NOT COPIED` and say so. Never
  close the user's copy without asking.
- **A build that fails with `25.0.4.1`** has been given an editor's Java 25 Kotlin daemon. Add
  `-Pkotlin.compiler.execution.strategy=in-process`.
- **A phone's BLE address changes about every 15 minutes.** Never key anything lasting on it.
- **The BLE helper is an unsigned exe**, so Smart App Control or antivirus may block it.
- **`WinBluetooth` is x64 Windows only.** `SOCKET` is declared as a Kotlin `Long`, the struct
  offsets are x64 layouts, and `available()` says so rather than crashing. One file to replace
  for a Linux node (BlueZ over D-Bus).
- **A PC draws 6–10 W (N100) against a phone's 1–2.** Better node, worse on a battery bank.
  Say so rather than quietly recommending one.

## Settled decisions

From the hand-off doc: Android only for v1 (iOS cannot do background phone-to-phone discovery);
no custom hardware; one app with personal and hub modes; mailboxes rather than live chat;
store-carry-forward; append-only records merged by union; Nearby Connections behind a transport
interface; end-to-end encryption with in-person key registration at the club.

Made while writing this code, and recorded in the README:

- **Jetpack Compose, not React via Capacitor** — the service and transport had to be Kotlin anyway.
- **BouncyCastle, not libsodium** — same primitives, pure Java, no JNI, no per-architecture native
  libraries. The sealed box is X25519 + HKDF-SHA256 + ChaCha20-Poly1305 and is **not** wire
  compatible with libsodium's `crypto_box_seal`. That only matters if a future ESP32 or iOS node
  uses libsodium, and it should be settled before go-live.
- **Mailbox ID hashes both keys**, which is what makes addresses self-proving.
- **BLE GATT for the PC link, RFCOMM as the paired fallback.** RFCOMM came first; the user then
  decided nobody should have to pair a phone, and BLE is the only link where a PC can find one
  without. It is also what iOS and ESP32 nodes will need.
- **Swing, not Compose Desktop, for the PC window.** Swing is in the JDK; Compose Desktop brings
  ~80 MB of Skia natives, and no widget code is shared with the phone's Compose UI anyway.
- **The PC dials and the phone listens.** See the architecture note above.

## Known gaps, in rough priority order

1. No club key signing: `keyreg` records are self-proving but nothing marks them "registered at
   the club", and hubs accept mail from any key, so the anti-spam design is not implemented. Any
   phone can also call itself a hub; confirming hubs by hand is the stand-in.
2. Secret keys are encrypted with the Keystore on Android and DPAPI on Windows, except in a folder named
   with `--data`, which may move between PCs. Neither stops anything running as the owner. A Windows
   backup is made with the `keys` command; a phone's cannot be made at all.
3. Tests cover the mailbox, exchange, routing, crypto (`CryptoTest`: RFC vectors and the JDK's own
   implementations) and `StreamFraming`, but not the Room migrations or any radio.
4. No QR scanning on the PC, only pasting a contact code. Phones scan with `ScanActivity`.
5. Fake identities are free, a Windows download
   fetched by hand is unsigned, and mail has no forward secrecy: a stolen key opens everything sent to it.
6. Blocking and room bans follow the phone by its device tag, which is its own word: a rebuilt app, an
   emulator or a factory reset gets round them. Club key signing is the real answer.
7. No assisted mailboxes for people without a smartphone.

**Outstanding, deferred by the user on 2 December 2026, from the security audit:** whether to build club
key signing, which is the real answer to free fake identities (gap 1), and who may post on a hub's web
page (anyone, anonymously, at present, within the limits in `HubWebServer`). Both are the user's to decide;
raise them, do not settle them. Later the same day the user chose device tags (ANDROID_ID) and owned rooms
for the reinstall and room-spam problems; club key signing is still open as the answer to fake identities.

The open questions in the hand-off doc that are still open — message limits beyond the current
16 KB, retention, distribution via Play, the DPIA for UK GDPR, and which LoRa network is active
locally — are decisions for the user, not defaults to pick quietly.
