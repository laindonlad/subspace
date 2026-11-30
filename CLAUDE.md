# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

An Android app, plus a Windows PC node sharing the same mesh code, that lets Laindon residents
exchange short messages with no mobile network, no internet and no mains power. Messages hop between phones and wait in mailboxes until the owner
collects them. Low power is the design aim throughout. The club (Laindon Community Centre) runs
as an emergency hub when the grid is down, and this app is the communications layer feeding it.

Two documents hold the context the code cannot:

- `Grid-Down Mesh Messaging — Hand-off.md` — the design session that produced this app, including
  the research findings on Bluetooth range, iOS limitations, LoRa and solar. **Treat its decisions
  as settled unless the user says otherwise.**
- `README.md` — build and install steps, the field-test procedure, and the honest list of what is
  not implemented yet.

Status: a **test build** for a 4–6 phone trial, plus a PC node for the club hub. All
three modules compile and lint passes, but nothing has been field-tested. There are no tests.

## Commands

Requires JDK 17 or 21 (`JAVA_HOME` if the one on `PATH` differs). Java 8 is too old, and Gradle 8.9
does not run on Java newer than 22.

```powershell
./gradlew assembleDebug          # APK at app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug           # build and push to the attached phone
./gradlew lint                   # Android lint (catches NewApi against minSdk 24)
adb install -r app/build/outputs/apk/debug/app-debug.apk

# the single most useful thing during a field test
adb logcat -s NearbyTransport:V SyncEngine:V Mailbox:V MeshService:V

# the PC node. :core and :desktop need only a JDK 17 or 21, no Android SDK, so this is also the
# fastest way to find out whether a change to the shared mesh compiles at all.
./gradlew :desktop:run
./gradlew :desktop:installDist   # desktop/build/install/subspace/bin/subspace.bat
./gradlew :core:compileKotlin
```

The Gradle wrapper is committed. `local.properties` (the SDK path) is not.

Versions are pinned in the root `build.gradle.kts`: AGP 8.6.1, Gradle 8.9, Kotlin 2.0.20,
KSP 2.0.20-1.0.25, compileSdk 35, minSdk 24. Core library desugaring is on in `:app` because `:core`
uses `java.util.Base64`, which Android only has from API 26.

## Architecture

Three Gradle modules. `:core` is plain Kotlin/JVM and **must not import `android.*`** — that
restriction is what lets the phone and the PC run one copy of the mesh instead of two that have
to be kept in agreement.

```
:core        the mesh. No Android, no platform.
  sync/        SyncEngine: the exchange script, driven off whatever Transport is connected
  core/        Mailbox (compose, ingest, receipts, expiry, courier cap) + Settings interface
  data/        MeshRecord, Contact, and the RecordStore / ContactStore interfaces
  proto/       Wire: canonical signing bytes and the frame encodings
  crypto/      CryptoBox (primitives) + Identity + SecretStore interface
  transport/   Transport interface; StreamTransport, StreamFraming, TcpTransport,
               MultiTransport, PeerCooldown
  hub/         HubWebServer (noticeboard page) — both platforms serve the same one
  util/        MeshLog (each platform installs a sink)

:app         Android
  ui/          Compose screens, watching MeshState and MeshViewModel
  service/     MeshService (foreground, type connectedDevice) + MeshState
  data/        Room: MeshDb and the DAOs implementing the :core store interfaces
  transport/   NearbyTransport + BluetoothSppTransport
  core/        Prefs (implements Settings)
  hub/         LocalHotspot
  AndroidMesh  the factory that hands :core Room, SharedPreferences and logcat

:desktop     Windows
  bt/          WinBluetooth (JNA: paired devices + RFCOMM) + WindowsBluetoothTransport
  store/       SqliteStore, FileSettings, FileSecretStore, NodeFiles
  DesktopNode  the MeshService equivalent; Commands, NodeWindow, Console, NodeState
```

**`Mailbox` knows nothing about radios, and `Transport` knows nothing about records.** Everything
above `Transport` deals in opaque byte frames. That seam is what lets raw BLE GATT (needed later
for iOS and ESP32 nodes), BLE Coded PHY and a LoRa bridge be added as further `Transport`
implementations without touching the mailbox or the sync logic. Resist any change that reaches
across it.

### The two transports, and why the roles are asymmetric

Nearby Connections is Google Play services and has no PC implementation, so a PC is invisible
through it. Phones and the PC therefore also share **Bluetooth Classic RFCOMM**, where:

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

`MultiTransport` runs Nearby and RFCOMM under one `SyncEngine`, prefixing peer ids with the
index of the transport they arrived on.

### How a message travels

`Mailbox.compose()` seals to the recipient's X25519 key, signs, and stores with `origin = self`.
Nothing is sent at that moment. When `NearbyTransport` connects to a peer, `SyncEngine` runs the
same script on both sides (there is no client and no server in a cluster):

1. **hello** — mailbox ID, both public keys, a nonce and a signature. The mailbox ID is the hash
   of the two keys, so the address proves its own keys with no directory and no club signature.
   A verified hello is itself a key announcement and becomes a contact.
2. **have** — the ids we already hold, so nothing is sent twice.
3. **rec** — one record per frame, chosen by `Mailbox.recordsFor()`: a hub takes everything, a
   personal phone gets its own mail plus the public kinds, plus a courier load if we are a hub.
4. **done** — both sides done means hang up, so the radio is free for the next phone.

`Mailbox.ingest()` is the only way a record enters the store. It dedupes by `id`, rejects expired
records, rejects a bad signature when we hold the sender's key, decrypts anything addressed to us,
issues a receipt for mail that has arrived, and acts on an incoming receipt by marking our own
outbound record delivered and dropping any courier copy.

### Invariants

- **`Wire.canonicalBytes()` is frozen.** Field order and separators define every signature ever
  made. Changing it silently invalidates all existing records.
- **Records are append-only.** `insertIfNew` uses `OnConflictStrategy.IGNORE`, so late,
  out-of-order and repeated delivery are all no-ops. Local bookkeeping columns (`text`,
  `deliveredAt`, `readAt`, `courier`, `verified`, `origin`) are never transmitted.
- **A receipt's `ref` lives inside its signed body**, not in the JSON. The column is derived on
  parse. Sending it separately would let a courier retarget an acknowledgement at other mail.
- **`to` and `from` are SQL keywords**, so the columns are `to_mb` / `from_mb` while the wire
  format keeps the short names.
- **`MeshRecord` and `Contact` override `equals`/`hashCode`** on the id, because `ByteArray`
  fields make the data-class defaults wrong.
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
- **The Subspace RFCOMM service UUID appears in two files** — `BluetoothSppTransport` and
  `WindowsBluetoothTransport`. Change one only and the two platforms never see each other.
- **Unverified senders are stored, not refused.** A courier has to carry mail from strangers, so
  an unknown sender means `verified = false` and a UI note, not a drop. A *known* key with a bad
  signature is forgery and is dropped.
- **Mailbox ID is the hash of both public keys** (signing and encryption), 128 bits, hex. The
  `LDN-XXXX` short code is 20 bits of it and is display only — never route on it.

### Deliberate limits

Body 16 KB (no photos), one record per Nearby frame, 50 courier messages handed to a passing
phone per meeting, 400 records accepted from one peer per meeting, 90 s session timeout, 60 s
per-peer reconnect cooldown, 50 MB courier storage cap, 30-day default expiry. They are named
constants in `Wire`, `Mailbox`, `SyncEngine`, `NearbyTransport` and `Prefs` — change them there,
not inline.

## Things that will bite

- **Nearby needs different permissions on every Android generation**, and silently does nothing
  if any are missing: Bluetooth scan/advertise/connect from API 31, `NEARBY_WIFI_DEVICES` and
  notifications from 33, plain location before that. See `MainActivity.requiredPermissions()`.
- **Google Play services is required.** Huawei phones without it and de-Googled ROMs are excluded
  until there is a raw BLE transport.
- **Brands kill background services.** Samsung and Xiaomi need their own battery screens, not
  just Android's. dontkillmyapp.com has the per-brand steps. `BootReceiver` restarts the service
  only if the user had switched it on.
- **No default arguments on Room DAO methods** — callers pass the limits explicitly.
- **`LocalHotspot` is `@RequiresApi(O)`**; `MeshService.hotspotController()` gates on SDK level
  and returns null below Android 8.
- **Hub phones held at 100% charge swell.** The UI says so; keep saying so.
- **`INTERNET` is needed to open a socket at all on Android**, not to reach the internet. Hub
  mode binds one for the noticeboard page; without the permission NanoHTTPD fails with
  "Permission denied". The manifest comment explains why it is there, and it should stay.
- **A PC hub needs each phone paired once in Windows**, and the phone's "Answer a PC hub" switch
  on. `service not found (10108)` in the node's Bluetooth tab means paired but not listening.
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
- **Bluetooth Classic RFCOMM, not BLE GATT, for the PC link.** BLE GATT is the better long-term
  answer and is still what iOS and ESP32 nodes will need, but it means ~247-byte frames to chunk
  and reassemble, and native WinRT interop on Windows. RFCOMM is a plain stream on both sides and
  needs only pairing, which the club already does in person for keys.
- **Swing, not Compose Desktop, for the PC window.** Swing is in the JDK; Compose Desktop brings
  ~80 MB of Skia natives, and no widget code is shared with the phone's Compose UI anyway.
- **The PC dials and the phone listens.** See the architecture note above.

## Known gaps, in rough priority order

1. No club key signing: `keyreg` records are self-proving but nothing marks them "registered at
   the club", and hubs accept mail from any key, so the anti-spam design is not implemented.
2. Secret keys sit in app-private `SharedPreferences` on Android and a plain properties file on
   Windows, not the Keystore or DPAPI (`TODO` on `SecretStore`).
3. No tests. The crypto round-trip, the `ingest` decision table and `StreamFraming` are the
   obvious first ones — framing especially, since two implementations now have to agree on it.
4. No QR scanning, only display plus pasting a contact code.
5. No home-hub routing: mail goes to whoever will take it.
6. No assisted mailboxes for people without a smartphone.

The open questions in the hand-off doc that are still open — message limits beyond the current
16 KB, retention, distribution via Play, the DPIA for UK GDPR, and which LoRa network is active
locally — are decisions for the user, not defaults to pick quietly.
