# Grid-Down Mesh Messaging — Hand-off

Nov 30, 2026 · @Brian

## Purpose and context

The goal is an Android app that lets Laindon residents swap short messages with no mobile network, internet or mains power. Messages hop between phones and wait in mailboxes until the owner collects them. Low power is the main design aim throughout.

- **Owner:** Brian, manager of Laindon Club (Laindon Community Centre, Aston Road, Laindon SS15 6NX). He builds the club's web platform in Next.js and also works on embedded electronics and firmware.
- **Why:** if the grid goes down, the club would run as an emergency hub, so normal bookings would stop. The hub system covers an emergency supplies inventory, a bulletin board of people's needs, donations and a daily roll call of who has been at the centre. The earlier idea for that system was to run it offline from an SD card, using SQLite and simple local HTML/JS pages.
- **This app** is the communications layer that links residents to the hub and to each other.

**How to use this document:** it records everything decided and researched in the first design session on 30 November 2026. Open a new session, share this doc and use the prompt in *Next steps* to carry on.

## Decisions so far

Version 1 is an Android-only app on ordinary phones, with no extra hardware. Some phones run in an always-on hub mode.

| Area | Decision | Why |
| --- | --- | --- |
| Platform | Android only for v1 | Android allows background Bluetooth. iOS blocks phone-to-phone discovery when both apps are in the background. |
| Hardware | No custom hardware in v1 | Extra hardware would hold back roll-out. ESP32 and LoRa become optional later layers. |
| Device roles | One app with two modes: personal and hub | Old phones on chargers become always-on nodes. |
| Messaging model | Mailboxes (PO-box model): each person has a home hub and can collect anywhere | People won't always be connected. |
| Delivery | Store-carry-forward: phones carry other people's messages as couriers | The mesh will have gaps. |
| Data | Append-only records with unique IDs, merged by union | Late, out-of-order and repeated delivery are all harmless, over any transport. |
| Transport v1 | Google Nearby Connections (cluster strategy), behind a transport interface | It handles offline Bluetooth, BLE and Wi-Fi, and can be swapped later. |
| Security | End-to-end encryption to the recipient's key, plus signatures. Keys registered in person at the club. | Couriers are strangers' phones, and registration stops spam. |
| Inclusion | Hub phones serve a Wi-Fi web page, and the club runs assisted mailboxes | Covers iPhone users and people without smartphones. |

**Considered and parked for later:** ESP32-C3 noticeboard nodes, a Meshtastic LoRa backbone and Bluetooth Coded PHY. **Rejected:** a web app or PWA, because Web Bluetooth can't advertise or act as a peripheral.

## Key research findings

Phone-to-phone links reach tens of metres, iPhones can't take part as peers, and anything long-range needs LoRa. Full links are under *Sources*.

| Topic | Finding | What it means here |
| --- | --- | --- |
| Bluetooth range | Class 2 devices (most phones) manage about 10 m, and 5–15 m through a building is typical. BLE 5 Coded PHY gives about 4x the range at 125–500 kbps. | Each phone hop covers tens of metres, so hops depend on how densely people are spread. |
| Coded PHY on phones | Android reports it through `isLeCodedPhySupported()`, but some phones (e.g. Pixel 4) can't scan or connect on it. Nobody publishes a full list. On iOS it isn't available to apps: it appeared in 13.4 and was removed in 14. | Treat it as an optional extra and test each model. |
| Web Bluetooth | It can only act as the central (connecting) device, can't advertise, and Apple browsers don't support it. | The app has to be native, not a web app. |
| Find My / Find Hub | One Bluetooth hop to a nearby phone, then the internet to Apple or Google. It's built into the operating system. | Not a mesh, it fails without internet, and apps can't copy it. |
| iOS background | Two backgrounded iOS apps can't practically find each other, which is the same wall the COVID tracing apps hit. An iOS app can keep scanning for a fixed device that's advertising. | A later iPhone version would sync with fixed hubs, not with other phones. |
| Existing apps | Briar: Android, Bluetooth/Wi-Fi/Tor, about 10 m, known contacts only. BitChat: a BLE mesh since July 2025, now with store-and-forward. Both depend on the OS allowing background work. | Useful reference designs. |
| Meshtastic / MeshCore | LoRa on 868 MHz, licence-free in the UK. Meshtastic: every node relays, 3 hops by default and 7 at most, typically 2–5 km per hop. MeshCore: only repeaters relay, up to 64 hops. The two can't talk to each other. | A future long-range backbone. Check which one is active locally. |
| LoRa duty cycle | EU\_868 allows 10% transmit time per hour. | Text only, kept short, and routed rather than flooded. |
| ESP32-C3 | Wi-Fi plus BLE 5 including Coded PHY. 400 KB SRAM, no PSRAM, about 10 Wi-Fi clients. Wi-Fi receive draws 84 mA (about 7 Wh/day with the access point always on) against about 0.4 Wh/day just listening on LoRa. The Heltec HT-CT62 is a C3 plus an SX1262 LoRa radio and runs Meshtastic. | A good low-power noticeboard node later, with Wi-Fi switched on only when needed. |
| Winter solar | About 29 kWh per kWp in a UK December, so roughly 1 Wh per panel watt per day. | Size any solar for December. |
| Nearby Connections | Works fully offline over Bluetooth, BLE and Wi-Fi, and has a cluster (M:N) strategy. Needs Google Play services 11.0 or later. Collects usage analytics, which users can turn off. | The v1 transport. Excludes Huawei and de-Googled phones. |

## System architecture

Every device runs the same app. A hub is simply a phone on a charger running in hub mode.

&#91;embedded content: how a message travels · v1 and later layers\]

A message leaves the sending phone, waits on hubs and travels with courier phones until the recipient collects it at any hub. Receipts travel back the same way, so other devices can delete their copies. Later layers plug in behind the same `Transport` interface, without changing the mailbox logic.

## Mailbox and message design

Each person has a mailbox tied to a key pair. Messages are signed, encrypted records that wait on hubs until collected, and delivery receipts clear the copies.

### Identity and addressing

- The app creates a key pair on first run. The mailbox ID is a hash of the public key, shown as a short code (e.g. `LDN-7K3F`).
- The user registers in person at the club, where the hub signs their key and records their name and home hub. Contacts are swapped by QR code, or through an opt-in directory at the club.
- **Home hub** = the user's nearest hub. Mail is sent there and the club keeps a copy. Mail can be collected at any hub.

### Message record

| Field | Notes |
| --- | --- |
| `id` | Random 128-bit value, used for deduplication |
| `to` | Recipient mailbox ID |
| `from` | Sender mailbox ID |
| `created` | Sender's timestamp |
| `expires` | Default `created` + 30 days |
| `kind` | `mail`, `receipt`, `notice` (hub broadcast) or `keyreg` |
| `body` | Encrypted to the recipient's public key. Notices are signed plain text. |
| `sig` | Sender's signature over all the fields above |

Short messages (about 200 bytes) can travel any route, including LoRa later. Longer messages and photos travel only phone-to-phone or over Wi-Fi.

### Sending

1. The app encrypts, signs and stores the message in the outbox.
2. The next time the phone meets a hub or another phone, it hands the message on.
3. Hubs pass it towards the recipient's home hub and the club. Courier phones also carry copies, and every device drops duplicates by `id`.

### Collecting (the sync exchange)

1. The phone finds a hub, either in the background or when the app is opened.
2. Phone: "I'm mailbox X. Here are the IDs I already hold." (a compact list or filter)
3. Hub: sends anything new for X. Phone: uploads its outbox and any courier messages for this hub.
4. The phone sends **receipts** for what it received. Receipts spread like mail, so other devices delete their copies and the sender sees "delivered".

### Storage and expiry

- SQLite on every device, with an append-only `records` table indexed by `to` and `expires`.
- Personal phones keep their own mail plus courier mail up to a cap (e.g. 50 MB). Hubs keep every mailbox in their area.
- A message is deleted when its receipt arrives or when it expires. If storage is full, the oldest courier mail goes first.

### Security and abuse

- End-to-end encryption, so hubs and couriers can't read mail. Signatures stop impersonation.
- Hubs accept mail only from keys the club has signed, and rate-limit each sender.
- **Assisted mailboxes** at the club let staff read or print messages for people without smartphones.

## Android implementation notes

The background service and transport must be native Kotlin. The UI can be Compose, or React through Capacitor.

### Background service and permissions

- Android 14+ requires every foreground service to declare its type in the manifest and request the matching permission. For Bluetooth that's `connectedDevice` with `FOREGROUND_SERVICE_CONNECTED_DEVICE`.
- Runtime permissions: `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE` and `BLUETOOTH_CONNECT` (Android 12+), `NEARBY_WIFI_DEVICES` and `POST_NOTIFICATIONS` (13+), and `ACCESS_FINE_LOCATION` on older versions.
- Ask users to exempt the app from battery optimisation. Google Play restricts which apps may request this directly, so check the policy if the app goes on Play.

### Transport (Nearby Connections)

- Use the `P2P_CLUSTER` strategy with a fixed service ID (e.g. `club.laindon.mesh`).
- Put the mode (hub or personal) and a short mailbox prefix in the endpoint name, so phones can prioritise hubs.
- Nearby asks both sides to accept a connection. Accept automatically, then run a signed handshake inside the app.
- Keep it behind a `Transport` interface (`discover`, `connect`, `send(bytes)`, `onReceive`) so raw BLE, Coded PHY or LoRa can be added later.

### Hub mode

- Runs the foreground service around the clock with the screen off, on a charger.
- **Battery safety:** use a charge limit (80% on Pixel and Samsung) or a timer plug, because a battery held at 100% can swell.
- **Wi-Fi page for non-app users:** Android's local-only hotspot gets a random name and password, so show them as a QR code on the hub screen. Alternatively, set the normal hotspot to a fixed name by hand. A small embedded HTTP server serves the noticeboard and a mailbox page.

### Device compatibility

- Xiaomi, Samsung and Huawei, among others, aggressively kill background apps. dontkillmyapp.com lists workarounds for each brand.
- Keep a tested-devices list, and recommend well-behaved brands for hub phones.

### Suggested stack

- Kotlin, plus Room (SQLite) for the record store.
- Crypto: libsodium (via Lazysodium) or Google Tink, using Ed25519 signatures and X25519 sealed boxes.
- Distribution for testing: a sideloaded APK. Hubs could later offer the APK over their Wi-Fi page.

## First test plan

Use 4–6 Android phones of mixed brands and ages, including at least one Samsung, one Xiaomi and one Pixel. Run one old phone as a hub on a charger.

| Test | How | Record |
| --- | --- | --- |
| Discovery time | Hub to phone and phone to phone, with the screen on and off | Seconds until connected |
| Range | Walk apart indoors, then outdoors, until links fail | Metres, and the walls in between |
| Sync speed | Queue 100 short messages, then sync | Seconds to complete |
| Battery, personal mode | Screen off, service running, for 4 hours | % drop per hour |
| Hub endurance | Hub on charger for 72 hours | Uptime, temperature, restarts |
| Courier delivery | A writes to C. B walks from A's hub to C's hub. | Time to delivery, and whether the receipt returns |
| Service survival | Leave each phone idle overnight | Brands that kill the service |

Set pass criteria after the first run, once there are real baseline numbers.

## Open questions

- **Transport:** keep Nearby Connections for v1, or go straight to raw BLE GATT? Raw BLE is needed later for iOS, ESP32 nodes and Coded PHY.
- **UI:** Jetpack Compose, or React through Capacitor to reuse existing skills?
- **Distribution:** sideloaded APK only, or Google Play too?
- **Message limits:** what maximum body size, and are photos allowed at all?
- **Key signing:** who registers people at the club, and how is the club's signing key backed up if the hub phone is lost?
- **Retention:** is 30 days the right default expiry? What courier storage cap suits personal phones?
- **Data protection:** a directory, mailboxes and roll-call data are personal data under UK GDPR. Does this need a DPIA before go-live?
- **Hub system link:** should needs requests, check-ins and supply notices become message `kind`s feeding the club's emergency hub system?
- **Later backbone:** which LoRa network, Meshtastic or MeshCore, is active around Laindon?

## Next steps

The next job is to set up the Android project, then put it on test phones.

- [ ] Set up the Kotlin Android project: foreground service, personal and hub modes, the `Transport` interface with a Nearby implementation, the Room record store, and a basic mailbox screen
- [ ] Implement key generation, signing, sealed-box encryption and the sync exchange with receipts
- [ ] Add the hub-mode Wi-Fi page (noticeboard and mailbox) for non-app users
- [ ] Run the first test plan on 4–6 phones and set pass criteria from the results
- [ ] Answer the open questions, starting with transport and UI
- [ ] Later: a LoRa backbone (Meshtastic node on a hub phone), ESP32-C3 noticeboards, an iPhone app that syncs with hubs

**Prompt to paste into the new session:**

```
I'm continuing the grid-down mesh messaging project for Laindon Club.
Read the hand-off doc first: https://claude.ai/artifact/81LfenxyYAV5VZGg19WEGH
Treat its decisions as settled unless I say otherwise.

Task: set up the Android v1 app in Kotlin, buildable in Android Studio:
1. Foreground service (type connectedDevice) running in personal or hub mode
2. Transport interface plus a Nearby Connections (P2P_CLUSTER) implementation
3. Room/SQLite append-only records table using the message record in the doc
4. Key pair generation, Ed25519 signing, X25519 sealed-box encryption
5. The sync exchange: have-list, send new, upload outbox, receipts
6. Basic UI: inbox, compose, and my mailbox code shown as a QR
Then explain how to install it on test phones.
```

## Sources

These are web search results from 30 November 2026. Open the key pages in full before relying on any specific figure.

- [Apple Developer Forums: Coded PHY removed in iOS 14](https://www.developer.apple.com/forums/thread/665542)
- [Apple Developer Forums: background BLE between iOS devices](https://developer.apple.com/forums/thread/690196)
- [Apple Developer Forums: background scanning for nearby devices](https://developer.apple.com/forums/thread/760431)
- [Nordic DevZone: Coded PHY support on Android phones](https://devzone.nordicsemi.com/f/nordic-q-a/70038/android-nrf-connect---proper-indication-of-coded-phy-support)
- [Chrome Developers: Web Bluetooth](https://developer.chrome.com/docs/capabilities/bluetooth)
- [Apple Platform Security: Find My](https://support.apple.com/guide/security/sec6cbc80fd0/web)
- [Google: How Find Hub protects your data](https://support.google.com/android/answer/14796936?hl=EN-GB)
- [BBB National Programs: contact tracing on iPhones](https://bbbprograms.org/media-center/bd/insights/2020/07/09/caution-and-criticism-contact-tracing-through-mobile-apps)
- [Briar: quick start](https://briarproject.org/quick-start/)
- [Kaspersky: overview of mesh messaging apps](https://www.kaspersky.com/blog/mesh-messengers/54192/)
- [Sacra: BitChat's dependence on OS permissions](https://sacra.com/chat/h/2f1a6a36-524c-42a4-afe6-a4103dc80d79/)
- [Wikipedia: Meshtastic](https://en.wikipedia.org/wiki/Meshtastic)
- [Meshtastic hop limits (mesh.rats.net)](https://mesh.rats.net/meshtastic/meshtastic-range)
- [Little Bird: MeshCore vs Meshtastic](https://littlebirdelectronics.com.au/blogs/news/meshcore-vs-meshtastic-what-s-actually-different-and-which-should-you-flash)
- [Meshtastic: Heltec HT-CT62](https://meshtastic.org/docs/hardware/devices/heltec-automation/ht62/)
- [The Things Network: EU868 duty cycle](https://www.thethingsnetwork.org/docs/lorawan/duty-cycle/index.html)
- [Espressif: ESP32-C3 BLE feature support](https://docs.espressif.com/projects/esp-idf/en/v5.3.4/esp32c3/api-guides/ble/ble-feature-support-status.html)
- [Espressif: ESP32-C3 datasheet](https://documentation.espressif.com/esp32-c3_datasheet_en.html)
- [Deneyap Kart: ESP32-C3 current consumption](https://deneyapkart.org/en/docs/guc-tuketimi-esp32-c3)
- [Semtech: SX1262](https://www.semtech.com/products/wireless-rf/lora-connect/SX1262)
- [Reonic: UK solar output in winter](https://reonic.com/en-gb/blog/do-solar-panels-work-in-winter)
- [Google: Nearby Connections overview](https://developers.google.com/nearby/connections/overview)
- [Android Developers Blog: Nearby Connections 2.0](https://android-developers.googleblog.com/2017/07/announcing-nearby-connections-20-fully.html)
- [Android Developers: foreground service types](https://developer.android.com/guide/components/fg-service-types)
- [Android Developers: local-only Wi-Fi hotspot](https://developer.android.com/develop/connectivity/wifi/localonlyhotspot)
