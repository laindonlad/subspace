# Subspace — grid-down mesh messaging for Laindon Club

Android v1 of the communications layer described in
[Grid-Down Mesh Messaging — Hand-off.md](Grid-Down%20Mesh%20Messaging%20—%20Hand-off.md).
Ordinary phones, no extra hardware, no internet, no mains power assumed. Messages hop between
phones and wait in mailboxes until the owner collects them.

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

```
transport/   Transport interface + Nearby Connections (P2P_CLUSTER). The only part that
             knows about radios. Raw BLE, Coded PHY or a LoRa bridge slot in here.
proto/       Wire format: canonical signing bytes, records, and the hello/have/rec/done frames.
crypto/      Ed25519 signing, X25519 sealed boxes, mailbox IDs and short codes.
data/        Room: the append-only records table and known contacts.
core/        Mailbox — compose, ingest, receipts, expiry, courier cap. Knows nothing about radios.
sync/        The sync exchange, driven off whatever transport is connected.
service/     Foreground service, boot restart, and the state the UI watches.
hub/         The hub's web page and its local-only Wi-Fi hotspot.
ui/          Compose screens: inbox, write, board, me.
```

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
- **No tests.** The crypto and the ingest rules are the obvious first candidates.
- **UK GDPR.** A directory, mailboxes and roll-call data are personal data. The DPIA question in
  the doc is still open and is not a code change.
