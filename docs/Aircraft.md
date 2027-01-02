# Aircraft: local 1090 MHz ADS-B

## Integration

These files use the existing `org.canadaverse.rcr` package, API 28+, AndroidX Activity Compose,
Lifecycle Compose, coroutines, Java 17 and JUnit 4. **No Gradle or manifest changes are required.**
Keep the existing `android.permission.INTERNET` for the TCP socket. Do not relax the global
cleartext policy, add a USB receiver, query installed packages or request storage/location
permissions for this adapter. RCR does not open a USB device itself.

- Place `AircraftPanel()` inside the existing scrollable Gear column, e.g. between two `Rule()` calls.
- Observe `AircraftReceiver.count: StateFlow<Int>` (or read `.value`) for the number of distinct
  accepted ICAO addresses this run. It is not a count of currently visible aircraft or game captures.
- Invoke `AircraftReceiver.stop()` on every drive exit, including cancellation, and on backgrounding
  outside a drive. The driver is a separate activity. If using Activity.onStop, allow just the
  pending driver handoff: `if (Session.state.page != Page.DRIVE && !AircraftReceiver.awaitingDriver) AircraftReceiver.stop()`.
  Always stop unconditionally on explicit exit. Pending permission has no active stream.
- Stop is idempotent and asynchronous. The panel stays in Stopping until the reader exits. Count
  and a bounded snapshot remain available in memory until the next valid stream delivers samples
  or the process dies. A failed launch or denied permission preserves the last results. Disposing
  Gear cancels a pending request but does not terminate an already-running drive receiver.

## Optional WDG handoff

The receiver does not opt anyone in. The Gear panel displays **Local only** or **WDG positions
enabled** during reception, not an upload count or receipt. There is no second switch. Starting
the driver, viewing Gear, changing opt-in or saving a local file never submits earlier results.

- The app owns `RadioTrip.windowStart(): Long?`: UTC **seconds**, null outside a new, explicitly
  opted-in real GPS drive with a valid fix and WDG. `AircraftReceiver` supplies this lookup and
  `RadioTrip.aircraft(window: Long, report: AircraftReport)` to the pure Java `AircraftLive` adapter.
  These synchronous calls run on the receiver worker; keep them fast, nonblocking and thread-safe.
  RadioTrip must still reject an expired window on intake and owns policy, payloads and receipts.
- Each validated airborne half is tagged at decode time, including a first geometric half with
  no exportable altitude. Both must arrive on or after the start, under the same uninterrupted
  observed eligibility, and pass the normal CPR checks. A null or changed window invalidates
  previous tags. A reversed UTC clock or more than ten seconds apart also suppresses handoff.
  The gate is rechecked immediately before the callback. Panel eligibility refreshes at most
  twice a second; individual samples never query drive or UI state.
- Only a fresh position report (MSG 3) passes through: ICAO address, UTC receipt **milliseconds**,
  the paired airborne fix and optional pressure altitude from this transmission. No phone
  coordinates, callsign/velocity joins, extrapolation, raw samples or history reads. Reporting
  errors do not retry, queue observations or interrupt local decoding. The local count and
  SBS-1 export still include offline reports, including valid fixes spanning a drive boundary.

## Driver

Install the trusted [RTL-SDR driver](https://play.google.com/store/apps/details?id=marto.rtl_tcp_andro)
separately. The USB-C hub must support OTG host data and supply enough power. Connect a supported
RTL-SDR and 1090 MHz antenna. Start ADS-B while parked; select the RTL device and approve USB access
in the driver if asked. RCR never launches the driver on boot, attach, page entry, or drive start.

The explicit ACTION_VIEW target is
`marto.rtl_tcp_andro/com.sdrtouch.rtlsdr.DeviceOpenActivity`. The
[driver contract](https://github.com/signalwareltd/rtl_tcp_andro-/blob/master/README.md)
and [argument parser](https://github.com/signalwareltd/rtl_tcp_andro-/blob/master/sdrdrivertools/src/main/java/com/sdrtouch/core/SdrTcpArguments.java)
define the request:
`iqsrc://-a 127.0.0.1 -p <random-high-port> -s 2000000 -f 1090000000`.
Gain and bias power use driver defaults. Only RESULT_OK for the active request starts one
proxy-free numeric IPv4 loopback connection. No host/port is read from the result. The client
requires a complete 12-byte RTL0 header and reads unsigned interleaved I/Q only. It writes no
TCP payload, sends no radio messages, and has no network fallback. Loopback is local but rtl_tcp
does not authenticate its peer. Only use a trusted driver on a trusted phone.

Connection timeout is two seconds; inactivity timeout is four seconds per read. Stop schedules
socket closure off the main thread, interrupting blocking reads. Disconnect, timeout, invalid
header or cancelled permission requires a fresh tap. RCR cannot dismiss another app's permission
dialog or forcibly stop its service. The driver owns USB release. OEM power management or process
termination can interrupt reception; this adapter adds no foreground service or wake lock.

## Decoder and retention

- Two samples per bit, four preamble pulses, hard pulse-position decisions, 112-bit DF17 only.
  Reject bad Mode S CRC-24 (polynomial 0x1FFF409), reserved capabilities, zero/all-one addresses,
  unsupported data and unusable fields. No error correction. CRC detects corruption, not spoofing.
- TC 1-4: restricted alphanumeric identification, excluding declared surface vehicles/obstacles.
  TC 9-18: Q=1 pressure altitude in feet. TC 9-18 or 20-22: airborne global CPR. No Gillham
  or geometric height is reported as pressure altitude. TC 19 subtypes 1/2: ground speed in
  knots, track if moving, and signed vertical rate in ft/min when available.
- CPR requires opposite parities from the same address and altitude family, at most 10 seconds
  apart by monotonic time, valid matching zones and plausible separation (500 m plus 1 km/s).
  No phone location, surface positions, single-message local fixes or extrapolation. A report
  without a usable field is not counted. A first unpaired geometric report can seed CPR only.
- A drive-wide 24-bit address bitset is separate from 512 recent CPR entries and the newest
  4,096 decoded reports. The reader keeps a fixed 32 KiB I/Q block and incomplete waveform
  carryover, not a capture archive. The adapter makes no uploads and logs no observations.
- After stop, Save SBS-1 creates a user-selected local CSV (22 fields, MSG 1/3/4, no header,
  CRLF, UTC receipt time for both time columns, unknown fields empty). The picker requests local
  documents; only Android External Storage and Downloads content authorities are accepted. No
  cloud provider fallback. The file includes aircraft identifiers and any decoded positions;
  it remains on the device until deleted. An unsupported provider can leave an empty file.

This narrow decoder can miss weak, overlapping, mistimed or unsupported transmissions. The
driver's actual tuner settings and RF performance cannot be verified from its header alone.
Not for navigation or safety decisions. Protocol cross-checks: FlightAware's
[DF17 fields](https://github.com/flightaware/dump1090/blob/master/mode_s.c),
[parity](https://github.com/flightaware/dump1090/blob/master/crc.c),
[airborne CPR](https://github.com/flightaware/dump1090/blob/master/cpr.c) and
[SBS output](https://github.com/flightaware/dump1090/blob/master/net_io.c).

## Synthetic checks

`gradlew.bat :core:test --tests org.canadaverse.rcr.AircraftTest` runs the JUnit wrapper.
Alternatively compile the five Aircraft core Java sources plus `AircraftVectors.java` with
`javac --release 17` and run `org.canadaverse.rcr.AircraftVectors` from the resulting classes.
These checks generate their own codewords and sample streams, including every single-bit
corruption and every byte split, truncated/wrong headers, noise, phase variation, back-to-back
frames, CPR pairing, clock changes, opt-in changes, stale halves, callback failures,
blocked read cancellation, EOF, deduplication, rollover
and SBS fields. No Android prompts, sockets, recorded transmissions or hardware are involved.
They do not validate actual USB permissions, tuner sensitivity, throughput or device lifecycle.
