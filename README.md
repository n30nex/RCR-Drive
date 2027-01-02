# RCR Drive

Plan a drive for [Royal City Recon](https://wcr.canadaverse.org/), an Ontario team in [WDGWars](https://wdgwars.pl/). Pick up to 20 squares, compare two routes and follow spoken turns in the Android app. Every selected square is required, and a round trip takes you back to where you started.

**[Download RCR Drive 1.0.0 for Android](https://github.com/n30nex/RCR-Drive/releases/download/v1.0.0/RCR-Drive-1.0.0.apk)** · [Checksums and build](https://github.com/n30nex/RCR-Drive/releases/tag/v1.0.0)

Android 9+ · 64-bit ARM or x86-64 · Grand River road pack · [Build the app](#build-the-app) · [First drive](FIELD-TEST.md) · [Report a problem](https://github.com/n30nex/RCR-Drive/issues/new/choose)

<p align="center">
<img src="docs/screens/plan.png" alt="Choose eight public demo squares around Cambridge" width="31%">
<img src="docs/screens/route.png" alt="Compare route length and distinct road coverage" width="31%">
<img src="docs/screens/guide.png" alt="Turn guidance during a simulated drive" width="31%">
</p>

*Cambridge 8 is a demonstration using a public starting point, not a recorded drive.*

## Plan a drive

1. Tap squares on the map, or use **Choose squares → Nearby → Cambridge 8** for a sample. **Take** finds rival territory, **Hold** finds RCR territory. Recent changes come first within each distance band.
2. Choose **Round trip** or **One way**. For a real trip, tap the blue location button while parked and check that it says **My location**.
3. Tap **Compare routes**. Choose **Quick** to prioritize time or **More streets** to allow up to 10, 20 or 40 extra minutes. **Details** breaks down the route by square. **Rehearse** simulates it without needing a GPS fix.
4. In **Gear**, choose **This phone**, an external collector or navigation only. Test the voice before driving. Start external hardware in its own manager.

**Hot zones** are neighbourhood estimates based on mapped housing, retail and nearby parking. Measured areas use your previous drives and, if linked, team totals. A dense zone is a reason to compare routes, not a stop or permission to enter a site. More streets favours new road coverage and fixed Wi-Fi observations. Bluetooth totals are separate.

The planner compares distinct road distance *inside* the selected squares. Repeated stretches count less. Public team ownership, recent losses and changes help prioritize detours. Those numbers are **not** points, levels or confirmed captures. A square with no listed team might still be occupied.

## Record and upload

- **Drives → Record** starts a GPS drive without a route. Android supplies fresh Wi-Fi observations; the app does not force scans. What Android makes available varies by phone. This is not a phone BLE survey.
- **Drives → Import CSV** accepts up to 32 WiGLE files from one trip (40 MB combined). Select the AP, CL and BT parts together. The originals stay on your device. Review imports before sending; check your collector's pending queue and WDG history first.
- **WDGWars** takes your own key. **Canadaverse** takes the private team key. Link both to automatically send new phone drives to both. WDG receives a name-stripped Wi-Fi/Bluetooth CSV with addresses, times and locations. Canadaverse receives only qualifying, unordered area counts. Each destination has its own receipt. Neither key goes to the other destination.
- **Radio reports** is a second, off-by-default WDG switch. With an eligible receiver, only first public positions received during new GPS drives qualify. See [paired mesh radios](docs/Mesh.md) and [RTL-SDR via USB OTG](docs/Aircraft.md). Do not connect a Meshtastic radio if another app needs its queued messages.
- The production app installs beside earlier previews. Export anything you need before removing a preview. Settings and keys do not migrate.

## Build the app

Building and planning need no key or external directions account. [Release verification](docs/RELEASE.md) explains how to check the APK and signer.

Install JDK 21 and Android SDK Platform 36 with Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, or configure the SDK through Android Studio. Clone the repo and use the included Gradle wrapper:

```sh
git clone https://github.com/n30nex/RCR-Drive.git
cd RCR-Drive
./gradlew :app:assembleField
```

On Windows, use `.\gradlew.bat :app:assembleField`. The first build needs internet access for Gradle and dependencies. The output is `app/build/outputs/apk/field/app-field.apk`. The field variant uses your local Android test signing key. It cannot update a build signed by somebody else. It supports 64-bit ARM phones and x86-64 emulators.

[Build notes, tests and map regeneration](docs/DEVELOPMENT.md) · [Contributing](CONTRIBUTING.md)

## What works offline?

- **Roads and navigation:** the bundled map covers Cambridge, Kitchener-Waterloo, Guelph and surrounding communities, not all of Ontario. The map is a snapshot, not a live traffic or closure service. Offline spoken turns need an installed English voice.
- **Team grid:** the app reads [current territory](https://wcr.canadaverse.org/live/territory.json) and [recent history](https://wcr.canadaverse.org/live/history.json) from the public team site. Connect once to populate the grid. The last good snapshot stays on the phone. The road map still works without it.
- **Privacy:** planning and navigation run on the phone. No selected squares, routes, radio identifiers, Wi-Fi addresses, raw recordings or player keys go to the team service. Sharing areas reveals which coarse areas were observed; leave Canadaverse unlinked for local-only learning. Disconnecting does not retract data already sent. [What leaves the phone](docs/DATA.md).

## Credits

Road data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), [Geofabrik Ontario](https://download.geofabrik.de/north-america/canada/ontario.html). The [derived map databases](app/src/main/assets/map/) are provided under [ODbL 1.0](app/src/main/assets/licenses/odbl-10.txt). MapLibre Native renders the map; GraphHopper handles road routing. [Third-party notices](app/src/main/assets/licenses/NOTICE.txt).

Royal City Recon artwork belongs to the team. This is an independent project, not an official WDGWars or collector app. No blanket licence is granted for the team's source or artwork by making the repository public.
