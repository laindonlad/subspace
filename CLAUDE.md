# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

An Android app that lets Laindon residents exchange short messages with no mobile network, no
internet and no mains power. Messages hop between phones and wait in mailboxes until the owner
collects them. Low power is the design aim throughout. The club (Laindon Community Centre) runs
as an emergency hub when the grid is down, and this app is the communications layer feeding it.

Two documents hold the context the code cannot:

- `Grid-Down Mesh Messaging — Hand-off.md` — the design session that produced this app, including
  the research findings on Bluetooth range, iOS limitations, LoRa and solar. **Treat its decisions
  as settled unless the user says otherwise.**
- `README.md` — build and install steps, the field-test procedure, and the honest list of what is
  not implemented yet.

Status: a **test build** for a 4–6 phone trial. It has never been compiled (the machine it was
written on had no Android SDK). There are no tests.

## Commands

Requires Android Studio's bundled JDK 17. A system Java 8 will not build this.

```powershell
./gradlew assembleDebug          # APK at app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug           # build and push to the attached phone
./gradlew lint                   # Android lint (catches NewApi against minSdk 24)
adb install -r app/build/outputs/apk/debug/app-debug.apk

# the single most useful thing during a field test
adb logcat -s NearbyTransport:V SyncEngine:V Mailbox:V MeshService:V
```

`gradle-wrapper.jar` is not committed (a binary could not be authored). Android Studio regenerates
it on first sync, or run `gradle wrapper` once.

Versions are pinned in the root `build.gradle.kts`: AGP 8.6.1, Gradle 8.9, Kotlin 2.0.20,
KSP 2.0.20-1.0.25, compileSdk 35, minSdk 24.

## Architecture

The layering is the whole point of the design, and it is the one thing not to break:

```
ui/          Compose screens, watching MeshState and MeshViewModel
service/     MeshService (foreground, type connectedDevice) + MeshState (what the UI watches)
sync/        SyncEngine: the exchange script, driven off whatever Transport is connected
core/        Mailbox: compose, ingest, receipts, expiry, courier cap
data/        Room: append-only records table + known contacts
proto/       Wire: canonical signing bytes and the frame encodings
crypto/      CryptoBox (primitives) + Identity (this device's keys)
transport/   Transport interface + NearbyTransport
hub/         HubWebServer (noticeboard page) + LocalHotspot
```

**`Mailbox` knows nothing about radios, and `Transport` knows nothing about records.** Everything
above `Transport` deals in opaque byte frames. That seam is what lets raw BLE GATT (needed later
for iOS and ESP32 nodes), BLE Coded PHY and a LoRa bridge be added as further `Transport`
implementations without touching the mailbox or the sync logic. Resist any change that reaches
across it.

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

## Known gaps, in rough priority order

1. No club key signing: `keyreg` records are self-proving but nothing marks them "registered at
   the club", and hubs accept mail from any key, so the anti-spam design is not implemented.
2. Secret keys sit in app-private `SharedPreferences`, not the Android Keystore (`TODO` in
   `Identity.kt`).
3. No tests. The crypto round-trip and the `ingest` decision table are the obvious first ones.
4. No QR scanning, only display plus pasting a contact code.
5. No home-hub routing: mail goes to whoever will take it.
6. No assisted mailboxes for people without a smartphone.

The open questions in the hand-off doc that are still open — message limits beyond the current
16 KB, retention, distribution via Play, the DPIA for UK GDPR, and which LoRa network is active
locally — are decisions for the user, not defaults to pick quietly.
