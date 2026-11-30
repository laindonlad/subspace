# Subspace — grid-down mesh messaging for Laindon Club

The communications layer described in
[Grid-Down Mesh Messaging — Hand-off.md](Grid-Down%20Mesh%20Messaging%20—%20Hand-off.md).
Ordinary phones, no extra hardware, no internet, no mains power assumed. Messages hop between
phones and wait in mailboxes until the owner collects them. An Android app, plus a Windows node
that shares the same mesh code and makes a sturdier permanent hub than a phone does.

This is a **test build**, meant for the 4–6 phone trial in the hand-off doc. It is not ready to
hand to residents — see [What is not done yet](#what-is-not-done-yet).

## What it does

- **Two modes, one app.** Personal mode on a phone in a pocket; hub mode on an old phone on a
  charger. Both run the same foreground service (type `connectedDevice`, as Android 14+ requires).
- **Mailboxes.** Every install generates its own keys on first run and gets a mailbox code like
  `LDN-7K3F`, shown as a QR code on the **Me** tab.
- **Store-carry-forward.** Phones carry other people's sealed mail as couriers. Hubs hold
  everything in their area. Receipts travel back the same way, and every copy of an acknowledged
  message is dropped.
- **Encrypted end to end.** Ed25519 signatures, and a sealed box only the recipient can open.
  A hub cannot read the post it is holding, and nor can a courier.
- **Noticeboard.** Public signed notices for needs, supplies and roll call — the records that
  will later feed the club's emergency hub system.
- **A web page in hub mode.** The hub serves a plain HTML noticeboard over its own Wi-Fi, for
  iPhones and for anyone without the app. It also answers "is there post waiting for LDN-XXXX?",
  which is all it honestly can answer, since it cannot decrypt anything.

## Build it

You need **Android Studio** (Ladybug or newer) with its bundled JDK 17. The Java 8 that is
probably already on your `PATH` will not build this.

1. Open the `subspace` folder in Android Studio and let it sync. On first sync it will offer to
   create the Gradle wrapper — accept, or run `gradle wrapper` once if you have Gradle installed.
2. **Run** on a connected phone, or build a sideloadable APK:

```powershell
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

Install on each test phone over USB:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

All test phones can take the same debug APK — same signing key, so updates install over the top.
Watch what the mesh is doing with:

```powershell
adb logcat -s NearbyTransport:V SyncEngine:V Mailbox:V MeshService:V
```

### The PC node

The same mesh runs on a Windows PC, which makes a better permanent hub than a phone does. It
needs no Android SDK — only a JDK 17 — so it builds on its own:

```powershell
./gradlew :desktop:installDist
./desktop/build/install/subspace/bin/subspace.bat

# or straight from Gradle, which is easier while you are changing things
./gradlew :desktop:run
```

It opens a window if there is a display and drops to a console REPL if there is not; `--console`
and `--window` force either. `--paired` lists the Bluetooth devices Windows is paired with and
exits, which is the first thing to run when a phone is not being called.

Settings, keys and records live in `%LOCALAPPDATA%\Subspace` (`--data <dir>` to move them).
`settings.properties` is plain text — edit it with the node stopped. The log is `subspace.log`
in the same folder, which is the desktop equivalent of the `adb logcat` line above.

## First run on a test phone

1. **Accept the permissions prompt.** Bluetooth scan/advertise/connect on Android 12+, nearby
   Wi-Fi devices and notifications on 13+, and location on older versions because BLE scanning
   used to imply it. Nearby Connections will not work with any of these missing.
2. **Turn Bluetooth, Wi-Fi and location on.** Nearby needs all three available even though
   nothing touches the internet.
3. **Me tab → Battery settings → unrestricted.** On Samsung and Xiaomi also do it in their own
   battery screens; see dontkillmyapp.com. Without this the service dies overnight, which is
   itself one of the things the test plan measures.
4. **Me tab → Start mesh.** The status line should say it is advertising and listening.
5. **Pair up.** You do not have to do anything: two running phones that meet exchange verified
   key announcements and appear in each other's contacts. To add someone deliberately, read the
   `subspace:1:...` line under their QR code on the **Me** tab into the box on the **Write** tab.

Google Play services is required (it is what provides Nearby). Huawei phones without it, and
de-Googled ROMs, will not work until there is a raw BLE transport.

## Setting up a hub phone

1. **Me tab → Hub mode on**, then start the mesh. The hub announces itself as `H|...`, so other
   phones prefer it, and it accepts every record rather than only its own post.
2. Leave it on a charger with the screen off. **Cap charging at 80%** (Pixel and Samsung both
   have the setting) or use a timer plug: a phone held at 100% for weeks can swell.
3. For the web page, tap **Start hotspot**. Android's local-only hotspot invents a random name
   and password each time, so the screen shows them as a Wi-Fi QR code — point a camera at it,
   join, then open the URL shown. Needs Android 8 or newer.

The hotspot only exists while the service holds the reservation; if the service is killed, the
network drops. A normal tethering hotspot with a fixed name has to be configured by hand on the
phone and is the better choice for a hub that will sit in one place for weeks.

## Setting up the PC hub

1. **Pair each phone with the PC**, once, in Windows Settings → Bluetooth & devices → Add device.
   Do it at the club at the same time as registering keys in person; it is the only manual step
   and it does not need repeating.
2. On each phone: **Me tab → Answer a PC hub → on**, then restart the mesh. Without this the
   phone is not listening and the PC has nothing to call.
3. On the PC, run the node. `hub = true` is the default, so it takes everything from every peer
   and serves the noticeboard on <http://localhost:8080>.
4. Check the **Bluetooth** tab (or type `bluetooth`). Every paired device is listed with what
   happened when it was last called. `linked` or `finished` is right; `service not found (10108)`
   means that phone is paired but is not listening, which is step 2.

If a phone never appears in that list at all, run `subspace --paired`. If it is missing there,
Windows does not think it is paired. If it is listed as `[not a phone or computer]`, set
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
| Service survival | Leave idle overnight; the log is empty and the status says stopped if it was killed |

Deliberate limits in this build, worth knowing before you read the numbers: a message body is
capped at **16 KB** (no photos), one record per Nearby frame, a hub hands a passing phone at most
**50** courier messages per meeting, at most **400** records are accepted from one peer per
meeting, a link is abandoned after **90 seconds**, and the same peer is not retried for **60
seconds** after a sync so the radio goes quiet.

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
  hub/         The noticeboard web page. Both platforms serve the same one.

:app       Android
  transport/   Nearby Connections (P2P_CLUSTER), and Bluetooth RFCOMM so a PC can reach us.
  data/        Room: the append-only records table and known contacts.
  service/     Foreground service, boot restart, and the state the UI watches.
  hub/         The local-only Wi-Fi hotspot.
  ui/          Compose screens: inbox, write, board, me.

:desktop   Windows
  bt/          Windows Bluetooth over JNA: the paired-device list and RFCOMM sockets.
  store/       SQLite over JDBC, and settings and keys in properties files.
  (top level)  NodeWindow and Console — a Swing window, or a REPL on a headless box, both
               driving the same Commands.
```

### Why a PC can join at all

Nearby Connections is Google Play services and has no PC implementation, so a PC is simply
invisible through it. The two platforms therefore share a second transport, **Bluetooth Classic
RFCOMM**, and the roles are asymmetric on purpose:

- the **phone listens** on a server socket with an SDP service record, and never scans or dials.
  Listening needs only `BLUETOOTH_CONNECT` — no `BLUETOOTH_SCAN`, no location — and an idle
  server socket costs almost nothing.
- the **PC dials** each paired device in turn. Windows resolves the service UUID to an RFCOMM
  channel over SDP by itself, which is why the Android side can use the stable public
  `listenUsingInsecureRfcommWithServiceRecord` API.

So the end that does the work is the end on mains power, and there is no tiebreak needed for who
calls whom. Each phone must be paired to the hub PC once in Windows Bluetooth settings — a
one-off at the club, on the same visit as registering the key in person.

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
keys, so a stranger's key can be checked with no directory and no club signature — which is what
lets two phones that have never met exchange mail at all.

## What is not done yet

- **No club key signing.** `keyreg` records exist and are self-proving, but nothing yet signs
  them as "registered at the club", and hubs accept mail from any key rather than only vouched
  ones. The abuse controls in the doc depend on this.
- **Secret keys are in app-private storage**, not the Android Keystore. Fine for a field test,
  not for real messages. Marked `TODO` in `crypto/Identity.kt`.
- **No QR scanning**, only QR display plus pasting a contact code. Adding the camera is small;
  in practice the automatic exchange on meeting covers most of it.
- **Unverified senders are stored, not refused.** A courier has to carry mail from strangers, so
  a record whose sender is unknown is kept and shown as "sender not verified" instead of dropped.
  Once a key arrives the signature is checkable, but the stored record is not re-verified.
- **No assisted mailboxes.** The web page can show that post is waiting, but staff cannot read or
  print it for someone without a smartphone.
- **No home hub.** Mail goes to whoever will take it; nothing yet routes towards a particular hub.
- **No tests.** The crypto, the `ingest` decision table and the stream framing are the obvious
  first candidates — and the framing especially, now that two separately written implementations
  have to agree on it.
- **None of this has been compiled.** The machine it was written on has no Android SDK, no
  Gradle and no JDK 17. Expect to spend the first session fixing whatever the compiler finds,
  the desktop module included.
- **The PC node is Windows only.** `WinBluetooth.kt` calls Winsock and `bthprops.cpl` directly,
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
