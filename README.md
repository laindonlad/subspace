# Subspace — grid-down mesh messaging

The communications layer described in
[Grid-Down Mesh Messaging — Hand-off.md](Grid-Down%20Mesh%20Messaging%20—%20Hand-off.md).
Ordinary phones, no extra hardware, no internet, no mains power assumed. Messages hop between
phones and wait in mailboxes until the owner collects them. An Android app, plus a Windows node
that shares the same mesh code and makes a sturdier permanent hub than a phone does.

This is a **test build**, meant for the 4–6 phone trial in the hand-off doc. It is not ready to
hand to residents — see [What is not done yet](#what-is-not-done-yet).

## Downloads

| For | File | What you need |
| --- | --- | --- |
| **Android phone** | [**subspace-android.apk**](https://github.com/laindonlad/subspace-downloads/raw/main/subspace-android.apk) | Android 7 or newer. Google Play services for phone-to-phone over Nearby; without it (an Amazon Fire tablet) Bluetooth LE only — see [First run](#first-run-on-a-test-phone) |
| **Windows PC** | [**subspace-windows.zip**](https://github.com/laindonlad/subspace-downloads/raw/main/subspace-windows.zip) | 64-bit Windows 10 version 2004 or newer, and Java 17 or newer. Carries the Android app inside it, for handing out when there is no internet |

- **Phone:** open the APK on the phone and allow the install when Android asks. Then follow
  [First run on a test phone](#first-run-on-a-test-phone).
- **PC:** unzip it and double-click `subspacein\subspace.bat`. Then follow
  [Setting up the PC hub](#setting-up-the-pc-hub).

These are test builds. The APK is signed with the debug key of the PC that built it, so one built on
another PC will not install over it, and uninstalling first deletes that phone's keys and messages.

**To update:** press **About** on the picture at the top, then press **Check for updates**. It reads
`version.json` in the public [subspace-downloads](https://github.com/laindonlad/subspace-downloads) repository, which holds
the built apps and none of this source. Versions before 0.2 have no such button.

**From 0.18 a phone also updates by itself**, once it meets a device running a newer build: it fetches
that version from GitHub the next time it is on Wi-Fi, and installs it while the app is not on screen.
Android 12 and newer install it with no question; older ones ask with a notification. The mesh starts
again by itself. Turn it off in Settings under **Update by itself**. Nothing looks on a timer, and the PC
node does not do this.

**Being told you are behind needs no internet.** Every hello says which build the device is running,
so a phone that meets a newer one says so on the Me screen and on About, with the ways of catching
up that work grid down: a hub's noticeboard page hands out the app, and so does **Pass the app on**
from a phone that already has it. A device that only ever meets the same old builds is told nothing,
and a phone fetches it by itself only once there is Wi-Fi. Builds before 0.8 do not say
which version they are, so they are neither told nor counted.

To publish a version, put up `subspace.version` in `gradle.properties`, run this (JDK 21), then commit
and push the `subspace-downloads` clone, which sits beside this folder, and commit `gradle.properties`
here. Every PC that publishes needs the same `.android\debug.keystore` in its user folder, for the signing
reason above. Versions 0.4 to 0.8 were built with a different one, so nobody could install across 0.3 to
0.4 or 0.8 to 0.9 without losing their identity. `updateDownloads` now refuses any key but
`subspace.signer`, and runs the tests that an old identity still loads. Publishing for
Windows needs that key as well: `version.json` is signed with it, and from 0.12 the Update button refuses
anything else. Both Windows downloads keep the identity in `%LOCALAPPDATA%\Subspace`, which no update touches:

```powershell
./gradlew updateDownloads
```

## What it does

- **Two modes, one app.** Personal mode on a phone in a pocket; hub mode on an old phone on a
  charger. Both run the same foreground service (type `connectedDevice`, as Android 14+ requires).
- **Mailboxes.** Every install generates its own keys on first run and gets a mailbox code like
  `LDN-7K3F`, shown as a QR code on the **Me** tab.
- **Store-carry-forward.** Phones carry other people's sealed mail as couriers. Hubs hold
  everything in their area. Receipts travel back the same way, and every copy of an acknowledged
  message is dropped.
- **A phone is a courier, not an archive.** Mail it is only carrying for somebody else is let go
  after a week, so a phone does not fill up with post that will never be read on it and does not
  quietly become a record of who was writing to whom. Your own messages, mail sent to you and the
  noticeboard are untouched; a hub keeps everything until it expires, because it is the mailbox of
  record. Settings offers 2, 7 or 14 days, or until it expires.
- **Home hubs, if you want one.** Choose the hub you collect from and your mail heads for it. Hubs
  say where they stand; phones do not. Mail is passed only to phones nearer its hub than the
  nearest copy known, and a note of how far it has got stops those further back passing it on.
- **Encrypted end to end.** Ed25519 signatures, and a sealed box only the recipient can open.
  A hub cannot read the post it is holding, and nor can a courier.
- **Noticeboard.** Public signed notices for needs, supplies and roll call — the records that
  will later feed an emergency hub system.
- **Rooms.** The board is split into rooms, starting with General. Choose one to read, search and
  post in it, or add your own. A notice carries its room's name as the first line of its text
  (`Room: First aid`), so a room needs no setting up anywhere else: others see it when the first
  notice in it arrives. Rooms only sort the board; every room is public to read.
- **Rooms have owners.** A room you add is yours. Only you can **Close room** (for everyone) or **Ban**
  somebody from posting in it, and everyone can see who is banned. A ban covers a new install of the app
  on the same phone too. General, and rooms from before 0.16, belong to nobody.
- **A new phone starts with today's board, not last month's.** Notices written before a phone joined
  are not sent to it, so a first meeting does not arrive as a month of other people's history with a
  buzz for every line of it. A hub still takes everything: it is the board the people with no app
  read, on its web page.
- **Replies.** **Reply** on a message writes back to whoever sent it, starting with a line of what they
  said. **Reply** on a notice starts a thread under it, in public, up to four levels deep.
- **The picture at the top is live.** The ringed dot is this device, amber for a hub, and one link lights
  for each device linked now, up to five. It goes grey when the mesh is stopped. A tick on somebody's
  disc means you, or a registrar, have confirmed them; the colour and letters are only decoration.
- **Unread counts.** The Inbox and Board icons show how many items are new. A message is read when you
  tap it; a notice when you open its room.
- **Buzz and pip.** The phone vibrates and pips once for a new notice and twice for mail to you. What
  arrives together makes one alert, and the phone's silent and Do Not Disturb settings apply.
- **Block list.** Anyone can write to you unless you block them: **Block** is next to **Delete** on their
  messages and notices, and **Me tab → Blocked** undoes it. Their mail is thrown
  away and never answered, and they are not told. Hubs you have confirmed are, so they can drop it
  before it travels any further. Reinstalling the app does not get round it: the phone is blocked too,
  unless it is somebody you have confirmed.
- **A web page in hub mode.** The hub serves a plain HTML noticeboard over its own Wi-Fi, for
  iPhones and for anyone without the app. It also answers "is there post waiting for LDN-XXXX?",
  which is all it honestly can answer, since it cannot decrypt anything.
- **Getting the app without the internet.** The thing the app is for is the week when nobody can
  reach GitHub or an app store, so it hands itself out two ways. A hub's web page carries the
  installer: anyone on its Wi-Fi opens the page and downloads it, which is the quick way when
  several people need it at once. A PC hub carries a copy inside its own download, and a phone hub
  hands out the APK it is itself running. And on any phone, **About → Pass the app on** sends the
  app to someone beside you over Bluetooth, through Android's own file transfer: nothing is needed
  on their phone, not even Google Play services. Either way they have to let Android install an
  app from outside the Play Store, which it asks about the first time.

## Build it

You need **Android Studio** (Ladybug or newer), or a JDK 17 or 21 plus the Android SDK. Set
`JAVA_HOME` if the Java on your `PATH` is another version: 8 is too old and 23+ is too new.

1. Open the `subspace` folder in Android Studio and let it sync. The Gradle wrapper is
   included.
2. **Run** on a connected phone, or build a sideloadable APK:

```powershell
./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Install on each test phone over USB:

```powershell
adb install -r app/build/outputs/apk/release/app-release.apk
```

All test phones can take the same debug APK — same signing key, so updates install over the top.
Watch what the mesh is doing with:

```powershell
adb logcat -s NearbyTransport:V SyncEngine:V Mailbox:V MeshService:V
```

### The PC node

The same mesh runs on a Windows PC, which makes a better permanent hub than a phone does. It
needs no Android SDK — only a JDK 17 or 21 — so it builds on its own:

```powershell
./gradlew :desktop:installDist
./desktop/build/install/subspace/bin/subspace.bat

# or straight from Gradle, which is easier while you are changing things
./gradlew :desktop:run
```

A node built that way carries no Android app to hand out, because nothing has built one. It says so
at startup and `status` shows `App download  none in this build`; run `./gradlew assembleRelease`
first, or `./gradlew updateDownloads`, which builds the APK before packing it. The node is
deliberately not made to depend on `:app`, so that `:core` and `:desktop` keep building with no
Android SDK anywhere.

A PC with no Java at all runs the other download. `./gradlew :desktop:nativeZip` wraps the node as
`Subspace.exe` with a cut-down Java runtime inside, about 76 MB, published beside the zip as
`subspace-windows-exe.zip`. It carries the Android app the same way, so it still hands it out as a
hub, but it is the one layout that cannot replace itself: `Updater` and `Swap` know only the zip's
`desktop.jar` beside `bin/subspace.bat`, so its Update button says this copy was not started from
the Windows download and asks for a fresh one by hand.

The window is a client as well as a hub: the phone's Inbox, Write, Board and Me screens, plus a
**Node** screen with the phones in range, the activity log and the console's commands.

It opens a window if there is a display and drops to a console REPL if there is not; `--console`
and `--window` force either. `--paired` lists the Bluetooth devices Windows is paired with and
exits; pairing is optional, so this only matters for the fallback link.

Bluetooth LE needs Windows 10 version 2004 or newer. Windows 11's Smart App Control may refuse the
unsigned helper program the node unpacks; the Node screen says so, and paired phones still work.

Settings, keys and records live in `%LOCALAPPDATA%\Subspace` (`--data <dir>` to move them).
`settings.properties` is plain text — edit it with the node stopped. The log is `subspace.log`
in the same folder, which is the desktop equivalent of the `adb logcat` line above.

## First run on a test phone

1. **Accept the permissions prompt.** Bluetooth scan/advertise/connect on Android 12+, nearby
   Wi-Fi devices and notifications on 13+. Nearby Connections will not work with any of these
   missing. Android 13 and newer are never asked for location at all. On Android 12 and older a
   Bluetooth scan still counts as location, so a device that cannot scan without it — any phone
   using Nearby, and a Fire tablet or de-Googled ROM scanning for itself — is asked separately, on
   the Me tab, with the reason next to the button. Refusing costs that device the ability to find
   others; a PC hub can still collect from it. The app never asks where the phone is.
2. **Turn Bluetooth and Wi-Fi on**, and location too on Android 12 and older if you granted it
   above, since the scan needs the system switch as well. Nothing touches the internet.
3. **Me tab → Battery settings → unrestricted.** On Samsung and Xiaomi also do it in their own
   battery screens; see dontkillmyapp.com. Without this the service dies overnight, which is
   itself one of the things the test plan measures.
4. **The mesh starts by itself** once the permissions prompt is answered, and again whenever the
   app is opened or the phone restarts. The status line should say it is advertising and listening.
   **Me tab → Stop mesh** turns it off, and it then stays off until **Start mesh** is pressed.
5. **Give yourself a name**: **Me tab → Name others see → Save name**. It asks, restarts the mesh and
   announces the name at once. People who already knew you by your code get it at the next meeting;
   anyone who has confirmed you under a name keeps that one.
6. **Nothing to pair.** Two running phones that meet exchange verified key announcements and
   appear in each other's contacts as "met nearby, not confirmed", because the keys are proven but
   the name is only what that phone calls itself. Tap the contact on **Write** to check their full
   address with them in person and confirm it. To add someone deliberately, press
   **Scan their code** on the **Write** tab and point the camera at the QR code on their **Me** tab
   (or on a PC node's screen). That confirms them too. The camera permission is asked for the first
   time you scan and used for nothing else. Without a camera, type the `subspace:1:...` line under
   their QR code into the box.

   **Write** shows your favourites (the star beside a name). Search finds anyone else by name, and
   **Show everyone** lists them. Anyone not seen for 30 days is left off unless starred or confirmed,
   and comes back when met or heard from. A hub leaves nobody off, because it keeps no note of visits.

**Without Google Play services** — an Amazon Fire tablet, a Huawei phone without it, a de-Googled
ROM — there is no Nearby at all, and a build before this was handled said
`Nearby Connections API is not available` over and over. Such a device now takes the PC's role
instead: it **scans for other devices and calls them over Bluetooth LE**, which needs no pairing,
and the Mesh tab says so. Two things follow:

- it reaches only devices that are **advertising**, which on a phone means one with
  **Answer a PC hub** on (the default). Turn that off on a phone and a Fire tablet cannot see it;
- it does the calling, so it does the work. On a tablet left on a shelf that is fine; on a battery
  being carried about, expect it to cost more than an ordinary phone does.

A phone *with* Play services still uses Nearby to find other phones and never calls over BLE, so
nothing changes for the rest of the trial fleet.

## Setting up a hub phone

1. **Me tab → Hub mode on**, then **Stop mesh** and **Start mesh**. The hub announces itself as `H|...`, so other
   phones prefer it, and it accepts every record rather than only its own post.
2. Leave it on a charger with the screen off. **Cap charging at 80%** (Pixel and Samsung both
   have the setting) or use a timer plug: a phone held at 100% for weeks can swell.
3. For the web page, tap **Start hotspot**. Android's local-only hotspot invents a random name
   and password each time, so the screen shows them as a Wi-Fi QR code — point a camera at it,
   join, then open the URL shown. Needs Android 8 or newer.

The hotspot only exists while the service holds the reservation; if the service is killed, the
network drops. A normal tethering hotspot with a fixed name has to be configured by hand on the
phone and is the better choice for a hub that will sit in one place for weeks.

## Home hubs and routing

Routing goes by the hubs a phone has visited lately. Nothing measures or sends anyone's position.

1. Hub operators confirm each other on the **Write** screen. Hubs pass home-hub choices only to
   hubs they have confirmed.
2. Each person who wants one meets their hub, confirms it on **Write**, then picks it on
   **Me tab → Home hub**. Everyone they have confirmed is told, so
   friends' phones can route to them. Phones carrying their mail can see which hub it is going to.

Without any of this, messages still travel. Each has 16 copies, or 24 or 32 if its writer chooses on
the **Me** tab (`copies` on the PC; not shown in hub mode): a phone gives half of those it has
left to whoever it meets, and they do the same, until each phone has one. Hubs load 8 passing phones
a day with each message.

## Setting up the PC hub

1. **Nothing to pair.** Open the app once on each phone. **Me tab → Answer a PC hub** is on unless
   someone has switched it off; without it the phone does not broadcast and the PC cannot find it.
2. On the PC, run the node. `hub = true` is the default, so it takes everything from every peer
   and serves the noticeboard on <http://localhost:8080>, with the Android app itself on
   <http://localhost:8080/app> for anyone who has not got it yet. `status` shows both addresses.
   Use the PC's own address rather than `localhost` when telling people where to go.
3. Check the **Node** screen (or type `bluetooth`). Every phone heard nearby is listed with its
   signal and what happened when it was last called. `linked`, `finished` or `the phone hung up`
   are all right.

A phone's Bluetooth address is random and changes every quarter of an hour or so, so one phone can
be listed twice for a few minutes. If a phone never appears, its activity log should say
"Broadcasting to PC hubs". A phone that says it cannot broadcast has to be paired instead, in
Windows Settings → Bluetooth & devices: the PC also calls every paired phone. For those,
`service not found (10108)` means paired but not running the app, and if `subspace --paired` lists
one as `[not a phone or computer]`, set
`bluetooth.phones.only = false` in `settings.properties` and restart.

Antenna placement matters more than anything else here. A USB class-1 adapter on a short
extension, standing clear of the metal case and up high, is worth far more than any setting.

## Running the first test plan

The **Me** tab's activity log is the thing to watch — every connection, handshake rejection,
record count and timeout lands there with a timestamp. Against the test table in the doc:

| Test | Where to read the result |
| --- | --- |
| Discovery time | Log: "Connected to LDN-…" after starting the mesh on both phones |
| Range | Walk apart; the log shows the link dropping and recovering |
| Sync speed | Queue messages, then read the "Sent N records" line |
| Battery, personal mode | Android's own battery screen, over 4 hours with the service running |
| Hub endurance | Whether the service is still running after 72 hours, and the record count |
| Courier delivery | Write A→C with no direct link; watch B pick it up and the receipt come back |
| Home hub routing | Two hubs, C's home hub confirmed and chosen; only a phone that visits C's hub should pick it up |
| Service survival | Leave idle overnight; the log is empty and the status says stopped if it was killed |

Deliberate limits in this build, worth knowing before you read the numbers: a message body is
capped at **16 KB** (no photos), one record per Nearby frame, a hub hands a passing phone at most
**255** courier messages per meeting, at most **400** records are accepted from one peer per
meeting, a message has **16** copies (**24** or **32** if chosen) and a hub gives it to **8** phones a day, a phone lets go of
mail it is only carrying after **7 days**, a link is abandoned after **90 seconds**, and the same peer is not retried for **60
seconds** after a sync so the radio goes quiet.

## Watching it on a PC

`./gradlew :sim:run` opens a simulator: an office block, seven buildings, or a small town. People walk
about with a mixture of phones, and six ways of passing messages on run over the same meetings.

- Drag to turn, right-drag to slide, wheel to zoom. Click a person, then **Send a message**.
- Click a scheme on the right to see it on the map.
- `--args="batch 2 4"` prints tables instead (days, then runs). `--args="range"` prints reach by height.

The radio figures are assumptions (`Devices.kt`, `Radio.kt`). Put the field-test ranges and times in
there before believing any absolute number. Comparisons between schemes are safer than the numbers.
It leaves out blocking, expiry, the storage cap, the spread of keys, flat batteries and interference.

## How it is put together

Three Gradle modules. The mesh is in `:core`, which is plain Kotlin/JVM and imports nothing from
Android, so the phone and the PC run **the same** mailbox, sync exchange and wire format rather
than two implementations that have to be kept in agreement.

```
:core      the mesh, shared by both platforms
  transport/   Transport interface. The only part that knows about radios, and the seam that
               lets raw BLE, Coded PHY or a LoRa bridge slot in later. Also the stream
               transports: framing, the name exchange, TCP, and the many-radios fan-out.
  proto/       Wire format: canonical signing bytes, records, hello/have/rec/done frames.
  crypto/      Ed25519 signing, X25519 sealed boxes, mailbox IDs and short codes.
  data/        The record and contact models, and the store interfaces behind them.
  core/        Mailbox — compose, ingest, receipts, expiry, courier cap. No radios here.
  sync/        The sync exchange, driven off whatever transport is connected.
  hub/         The noticeboard web page, and the Android app download on it. Both platforms
               serve the same page.

:app       Android
  transport/   Nearby Connections (P2P_CLUSTER), and BLE and RFCOMM so a PC can reach us.
  data/        Room: the append-only records table and known contacts.
  service/     Foreground service, boot restart, and the state the UI watches.
  hub/         The local-only Wi-Fi hotspot, and this phone's own APK for handing on.
  ui/          Compose screens: inbox, write, board, me.

:desktop   Windows
  bt/          Windows Bluetooth: BLE through a small C# helper (src/main/csharp), and RFCOMM
               to paired phones over JNA.
  store/       SQLite over JDBC, and settings and keys in properties files.
  (top level)  NodeWindow and Console — a Swing window, or a REPL on a headless box, both
               driving the same Commands.
```

### Why a PC can join at all

Nearby Connections is Google Play services and has no PC implementation, so a PC is simply
invisible through it. The two platforms therefore share **Bluetooth LE**, with **Bluetooth Classic
RFCOMM** as a fallback for paired phones, and the roles are asymmetric on purpose:

- the **phone answers**. It broadcasts the Subspace service over BLE about once a second, and
  listens on an RFCOMM server socket. It never scans or dials for a PC.
- the **PC listens for broadcasts and dials** each phone it hears, with no pairing. Over RFCOMM it
  dials each paired device in turn. Windows resolves the service UUID to an RFCOMM
  channel over SDP by itself, which is why the Android side can use the stable public
  `listenUsingInsecureRfcommWithServiceRecord` API.

So the end that does the work is the end on mains power, and there is no tiebreak needed for who
calls whom. BLE bytes are one stream per direction with the same framing as RFCOMM and TCP on top,
so the mesh cannot tell the three apart.

Windows BLE is WinRT, which the JVM cannot reach, so Gradle builds `SubspaceBle.cs` with the C#
compiler that comes with Windows and the jar carries the result. A build made on another system
has no BLE helper and says so.

There is also a **TCP transport** in `:core`, off by default. It is not for the internet; it is
there so a phone and the PC can sync over a hotspot in seconds on hardware that cannot lie about
range. Bring that up first when something is not working, and you know whether the problem is the
shared core or the radio.

### Is a PC really a better node?

Mostly, but not for the reason it first appears. Built-in PC Bluetooth is usually the same
class-2 ~4 dBm radio as a phone's. The real gains are:

- a **USB adapter with an external antenna** (class 1, up to +20 dBm), put up high with clear
  air around it — that is where range actually comes from;
- nothing kills a desktop process, so the "Brands kill background services" problem disappears;
- no battery to swell at 100% charge, and room for a far bigger courier store.

The cost is watts: an N100 mini PC draws 6–10 W against a phone's 1–2, and a desktop tower far
more. Size the battery bank for it, or keep a hub phone as the low-power fallback.

Two choices were made here that the hand-off doc left open:

- **Jetpack Compose, not React via Capacitor.** The background service and transport had to be
  Kotlin regardless, and a second runtime would buy nothing for four screens.
- **BouncyCastle, not libsodium.** Same primitives, pure Java, no JNI and no native libraries to
  carry per architecture. The sealed box is built from X25519 + HKDF-SHA256 + ChaCha20-Poly1305
  rather than being libsodium's `crypto_box_seal` byte for byte; the construction is documented in
  `crypto/CryptoBox.kt`. It is **not** wire-compatible with libsodium, which matters only if a
  future ESP32 or iOS node uses libsodium — that is a deliberate thing to decide before go-live.

Identity is also slightly different from the doc: a mailbox ID is the hash of **both** public
keys (signing and encryption), not one. The useful consequence is that an address proves its own
keys, so a stranger's key can be checked with no directory and no central signature — which is what
lets two phones that have never met exchange mail at all.

## What is not done yet

- **No registrar key signing.** `keyreg` records exist and are self-proving, but nothing yet signs
  them as "registered in person", and hubs accept mail from any key rather than only vouched
  ones. The abuse controls in the doc depend on this.
- **Secret keys are encrypted with the Android Keystore and Windows DPAPI**, which stops a copy of the
  files being any use, but not something running as the owner. A phone's keys cannot be backed up; a PC's
  can, with the `keys` command, and that copy opens anywhere.
- **No QR scanning on the PC**, which takes a pasted contact code. Phones can scan.
- **A device without Play services can be invisible to its peers.** `BleCallerTransport` lets it
  call over Bluetooth LE, but only devices that advertise can be called, so two Fire tablets
  reach each other while a phone with **Answer a PC hub** switched off is invisible to both. Two
  callers in range of each other can also link twice at once, which costs a repeated exchange and
  is otherwise harmless. Neither has been tried on real hardware yet.
- **Unverified senders are stored, not refused.** A courier has to carry mail from strangers, so
  a record whose sender is unknown is kept and shown as "sender not verified" instead of dropped.
  Once the key arrives the stored record is checked again: kept and marked verified if it was theirs,
  dropped if it was not.
- **No assisted mailboxes.** The web page can show that post is waiting, but staff cannot read or
  print it for someone without a smartphone.
- **Passing the app on over Bluetooth has not been tried on real phones.** It hands the APK to
  Android's own share list, which is where Bluetooth file transfer and Quick Share live, so there
  is no transfer code here to go wrong — but some makers' Bluetooth share refuses to *receive* an
  `.apk`, and that can only be found out by trying it on the test handsets. The hub's web page
  does not have the problem and is quicker anyway.
- **A hub hands out whatever version it was built with.** A PC hub's copy is replaced when the
  node updates itself, since both live in the same jar, and a phone hub hands out its own running
  install, so neither goes stale on its own. But a hub that has not been updated for months is
  handing out a months-old app, and the page names the version so people can see which.
- **Anyone can call their phone a hub**, which is why home hubs have to be confirmed by hand.
- **Blocking and room bans follow the phone, by its own word.** Each app announces a hash of its phone's
  ANDROID_ID, which survives reinstalling. A modified app, an emulator or a factory reset gets round it,
  and it is a lasting tag that follows a person about the mesh.
- **Tests stop short of the radios.** `./gradlew :desktop:test` covers the mailbox, exchange,
  routing, crypto and stream framing, not the Android database upgrades.
- **Not field-tested.** All four modules compile and lint passes, but no message has yet been
  carried between real devices.
- **The PC node is Windows only.** `WinBluetooth.kt` calls Winsock and `BluetoothApis.dll` directly,
  and it is the single file that would need replacing to run the node on Linux — BlueZ over
  D-Bus, which is a pleasanter API than this one. Everything else in `:desktop` is portable, so
  moving the node onto a Linux N100 is one file, not a rewrite.
- **Two PC nodes cannot meet over Bluetooth.** The PC only dials and the phone only listens, so
  PC-to-PC needs the TCP transport (`tcp.port` on one, `tcp.dial` on the other).
- **The desktop store is a hand translation of the Room schema.** `SqliteStore.kt` and
  `MeshDao.kt` have to be changed together. A mismatch cannot corrupt a signature, but it would
  make one node hand a peer the wrong records.
- **UK GDPR.** A directory, mailboxes and roll-call data are personal data. The DPIA question in
  the doc is still open and is not a code change.
