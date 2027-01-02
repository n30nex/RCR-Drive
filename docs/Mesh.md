# Mesh receivers

## Host integration

- Package: `org.canadaverse.rcr`. Place `MeshPanel()` in Gear. It uses the existing
  controls, lifecycle-aware Compose collection and Android GATT. No new dependency.
- Observe `MeshReceiver.count: StateFlow<Int>` for the combined total. A node means
  a unique identity **within its protocol**, not a person, a directly reachable
  neighbor, a game capture or an upload. Two protocols have separate namespaces.
- The existing `MeshSession(Radio)` is counts-only. Android uses
  `MeshSession(Radio, MeshSession.Observer)`. Its only reporting integration is
  the host's `RadioTrip` singleton (see below). No new permissions or switches.
- Call `MeshReceiver.stop()` on drive exit and when leaving the app outside a
  drive. Call on main for synchronous teardown; calls from other threads post
  to main. Removing the panel alone does not stop a drive. Stop is idempotent,
  closes both links and keeps totals in memory. The next explicit Start resets
  them. No automatic reconnect, process restoration or background worker.
- Declare these at the manifest root (merge with any existing declarations):

```xml
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
```

No scan, advertise, Bluetooth administration, network or location permission is
needed by this adapter. On Android 12+ the Gear action requests Connect, never
on composition. The system must already have bonded the radio. There is no
pairing, scanning, OS settings change or attempt to enable Bluetooth.

For a host that keeps the link alive in a background drive, review
[Android's BLE background guidance](https://developer.android.com/develop/connectivity/bluetooth/ble/background).
The panel does not start a foreground service. If the drive service maintains
BLE, declare `android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE` in addition
to the existing foreground permissions, allow `location|connectedDevice` on
the service, and use the appropriate active type mask at runtime. Include
`FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` only for a connected-device operation
with its prerequisites met (including Connect permission on Android 12+).
Keep the location-only path for drives without Bluetooth. See
[foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types)
and [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions).

## Boundaries

Use only your own, already paired, dedicated receivers. Select the correct
protocol for each radio, then Start listening. Device names are local to the
picker; unnamed devices and ambiguous duplicate names cannot be selected.
The picker considers up to 64 non-classic bonds. One connection per protocol;
one device cannot fill both roles. A failed link does not stop the other.

BLE itself is bidirectional. The app negotiates MTU, discovers services, enables
notifications and sends one local initialization command per link. It has no
mesh send, ping, ACK, advert, message sync, time set, channel write, pairing,
contact sync or MQTT path. It cannot suppress a radio's own autonomous relays,
replies, adverts or network bridges. Use hardware independently verified as
receive-only when RF silence is required. The receiver has no exporter, network
client, storage or logs. It never passes raw frames to the host.

- **MeshCore companion**: Nordic UART RX/TX. The sole command is `APP_START`
  with seven reserved bytes and the app identifier RCR. A compatible
  `SELF_INFO` marks the connection boundary and excludes the local public key.
  Only subsequent live `ADVERT` (0x80, 33 bytes) and `NEW_ADVERT` (0x8a,
  148 bytes, roles 1-4) notifications qualify. The latter uses the standard
  64-byte path layout. A known node counts only on a new push; contact list
  responses and raw radio traces never count. The firmware, not the phone,
  validates adverts. There is no reception time on the short push, so freshness
  here means a live firmware discovery after the handshake, not proof of the
  original transmission time. No names, paths or messages are decoded.
  Nordic UART is not unique to MeshCore: never select a generic UART
  bridge. Nonstandard firmware, suppressed pushes or small MTUs may miss nodes.
- **Meshtastic**: subscribe to FromNum and issue only
  `ToRadio.want_config_id = 69420` (firmware's config-only nonce, no packet).
  Read FromRadio one value at a time. Require MyNodeInfo, primary index 0 with
  an empty name and the single-byte default public preset marker, a matching
  completion ID and a drained queue. Do not infer public access from index 0.
  A custom key is never decoded or stored. Older versions can still return
  NodeDB entries, which are skipped, not imported. A missing or changed
  handshake/channel, oversized startup queue or reboot ends the link.
- Only a **new** decoded broadcast MeshPacket on that primary, on a LoRa
  transport (1-4), with port NODEINFO_APP (4) and a matching canonical User
  ID is counted. Positions never increment this count. Ignore self, unicast,
  replies, chat, encrypted envelopes, telemetry, delayed packets, MQTT and
  cached FromRadio.node_info.
  Require radio `rx_time` strictly after the first drained second and no more
  than 60 seconds old. Future timestamps, missing transport, clock drift,
  nonstandard IDs and custom or explicitly named channels can undercount.
  Recheck by stopping and starting after changing any radio configuration.
- **Shared mailbox**: Meshtastic offers no BLE subscription limited to public
  nodes. Configuration and queued packets, possibly including private payloads,
  can pass through the Bluetooth stack. Reading the FIFO can remove messages
  from another client's inbox. This adapter skips unrelated bodies without
  decoding or saving them. Do not connect it to a messaging radio if even
  transient delivery to the phone or consuming that queue is unacceptable.

There's no persistence. Counting uses a random per-link salt, session fingerprints,
protocol state and totals. At 4,096 unique nodes the link closes rather
than evicting IDs and counting repeats. GATT setup is limited to 40 seconds,
256 startup reads and an MTU of at least 151; individual reads time out after
12 seconds. The narrow protobuf reader accepts up to 512 bytes, singular
fields 1-31, no groups. It skips high options 103-108 only inside LoRaConfig.
Unsupported formats are not guessed.

## Opt-in trip reports

The observer runs synchronously on the BLE link's main handler. The host must
keep both methods nonblocking:

```kotlin
// Member signatures on the host's RadioTrip singleton.
fun windowStart(): Long?
fun mesh(window: Long, network: String, id: String, role: String,
         lat: Double, lon: Double, heard: Long): Unit
```

`windowStart()` must return null except during a newly consented real drive
with eligible GPS and linked WDG. Supply a fresh, non-reused UTC-second start
for each eligibility period. The receiver checks it on each frame and again
immediately before delivery. Null, a changed window, stop or disconnect clears
the matching state. The host must recheck the window when accepting a candidate
and before any later use. Only the host owns policy, payloads, transport and
receipts. A callback is **not** proof of submission.

Only public announcements from the paired receiver qualify. All relevant
times (including the radio's receipt time, `heard`) must be strictly after
the window, at most 60 seconds old and not in the future. No cached records,
phone GPS, local radio position, name, full public key or message enters a
report. Latitude and longitude are signed degrees within [-90,90] and
[-180,180]; the null pair (0,0) is rejected. Repeated or older source times
for the same session fingerprint do not generate another callback in a window.

- **meshcore**: Only a 148-byte new-advert push after SELF_INFO. A short push
  or a contact response is never sufficient. Require a full key, a recognized
  type and clear contact flags. ID is the first eight key bytes, 16 lower-case
  hex characters. Types 1-4 map to COMPANION, REPEATER, ROOM_SERVER and SENSOR.
  Read the little-endian advert timestamp at offset 132, signed microdegrees at
  136 and 140, and receiving firmware's lastmod at 144 for `heard`. Reject
  missing, inverted or stale times. Firmware validates the original advert;
  the companion frame does not contain its signature.
- **meshtastic**: In addition to the count gates, require a preset from the
  config handshake, automatic frequency slot, no frequency override/offset,
  no custom channel number/ID or AEAD, and no muted primary. A later config
  change disables reports until reconnect. No setting is changed. A live
  broadcast NODEINFO_APP with a matching ID and explicit known role must
  precede a broadcast POSITION_APP (3) from the same sender. Both require the
  sender's Data.bitfield bit 0 set. This respects the MQTT opt-out as an extra
  restriction, not as WDG consent. No implicit CLIENT, CLIENT_HIDDEN, unknown
  or explicitly unmessageable roles. Use the eight lower-case hex digits of
  the sender number (without `!`) and the exact protobuf role name.
- Require both signed coordinates in 1e-7 degrees, sender precision 32,
  the actual fix `Position.timestamp` and a consistent publication time if
  present. Receipt time is `MeshPacket.rx_time`. The publication time alone
  cannot distinguish a restored position from a current fix. Missing or
  coarse precision, unsupported subsecond adjustments, invalid fixes and
  clock skew can all reduce coverage. Never try to recover hidden precision.
- At most 256 role matches per link/window, usable for at most 60 seconds.
  The oldest match is evicted first. A position arriving before a role is
  discarded, not buffered. Only salted fingerprints, role/time metadata and
  a bounded last-report time per counted identity are kept, never positions.

## Verification

Synthetic fixtures: `MeshSessionTest` invokes `MeshChecks` via JUnit 4. The
same Java checks can run without Gradle: compile `MeshWire.java`, `MeshReports.java`,
`MeshSession.java` and `MeshChecks.java` with `javac --release 17 -d <temp>`,
then run `java -cp <temp> org.canadaverse.rcr.MeshChecks`. They use no files,
devices, credentials or live inputs.

Hardware checks **not performed**. For a separately authorized, receive-only
bench check with dedicated hardware, WDG disabled and no generated RF:

1. Check API 28-30 and 31+ permission paths. Opening Gear alone must do
   nothing. Denial, Bluetooth off and an incompatible profile must not produce
   counts. Verify no scan, pairing or unsolicited connection.
2. With a quiet, already paired receiver, start each profile separately and
   together. Existing contacts, queued packets and the local radio must not
   increment the counter. No startup advert should be attributable to RCR.
3. Wait only for naturally occurring public announcements. Compare **counts
   only** with an independent passive reference. Repeated announcements from
   one sender should add one. Do not solicit packets or capture payloads.
4. Check disconnect, revoked access, leaving Gear during a drive, stopping
   mid-handshake and drive exit. Totals must freeze after stop; returning to
   Gear must not reconnect automatically. Explicit Start begins at zero.

## Protocol references

- MeshCore [companion protocol](https://github.com/meshcore-dev/MeshCore/blob/main/docs/companion_protocol.md),
  [push and frame definitions](https://github.com/meshcore-dev/MeshCore/blob/main/examples/companion_radio/MyMesh.cpp),
  [discovery](https://github.com/meshcore-dev/MeshCore/blob/main/src/helpers/BaseChatMesh.cpp)
  and [coordinate units](https://github.com/meshcore-dev/MeshCore/blob/main/src/helpers/AdvertDataHelpers.h).
- Heimdall [network and node ID contract](https://github.com/Yggdrasil-AI-labs/meshcore-to-wdgwars#readme)
  and [MeshCore role mapping](https://github.com/Yggdrasil-AI-labs/meshcore-to-wdgwars/blob/main/heimdall.py).
- Meshtastic [BLE client API](https://meshtastic.org/docs/development/device/client-api/),
  [nonce definitions](https://github.com/meshtastic/firmware/blob/master/src/mesh/PhoneAPI.h),
  [configuration and queue state machine](https://github.com/meshtastic/firmware/blob/master/src/mesh/PhoneAPI.cpp),
  [channel defaults](https://github.com/meshtastic/firmware/blob/master/src/mesh/Channels.cpp),
  [packet fields](https://github.com/meshtastic/protobufs/blob/master/meshtastic/mesh.proto),
  [roles and preset fields](https://github.com/meshtastic/protobufs/blob/master/meshtastic/config.proto),
  [position generation](https://github.com/meshtastic/firmware/blob/master/src/modules/PositionModule.cpp),
  [precision](https://github.com/meshtastic/firmware/blob/master/src/mesh/PositionPrecision.cpp),
  [port numbers](https://github.com/meshtastic/protobufs/blob/master/meshtastic/portnums.proto).
- [Android GATT callbacks](https://developer.android.com/reference/android/bluetooth/BluetoothGattCallback)
  and [protobuf wire encoding](https://protobuf.dev/programming-guides/encoding/).
