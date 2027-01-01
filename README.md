# RCR Drive

Plan a drive for [Royal City Recon](https://wcr.canadaverse.org/), an Ontario team in [WDGWars](https://wdgwars.pl/). Pick up to 20 squares, compare two routes and follow spoken turns in the Android app. Every selected square is required, and a round trip takes you back to where you started.

**Android 9+** · **Grand River road map** · **Field test** · [Build the app](#build-the-app) · [First drive](FIELD-TEST.md) · [Report a problem](https://github.com/n30nex/RCR-Drive/issues/new/choose)

<p align="center">
<img src="docs/screens/plan.png" alt="Choose eight public demo squares around Cambridge" width="31%">
<img src="docs/screens/route.png" alt="Compare route length and distinct road coverage" width="31%">
<img src="docs/screens/guide.png" alt="Turn guidance during a simulated drive" width="31%">
</p>

*Cambridge 8 is a demonstration using a public starting point, not a recorded drive.*

## Plan a drive

1. Tap squares on the map, or use **Cambridge 8** for a sample. Under **Squares**, **Take** finds rival territory and **Hold** finds RCR territory. Recent changes come first within each distance band.
2. Choose **Round trip** or **One way**. For a real trip, tap the blue location button while parked and check that it says **My location**.
3. Tap **Compare routes**. Choose **Quick** to prioritize time or **More streets** to allow up to 10, 20 or 40 extra minutes. **Details** breaks down the route by square. **Rehearse** simulates it without needing a GPS fix.
4. Start your collector separately. Check **Gear → Test voice** before starting navigation.

The planner compares distinct road distance *inside* the selected squares. Repeated stretches count less. Public team ownership, recent losses and changes help prioritize detours. Those numbers are **not** points, levels or confirmed captures. A square with no listed team might still be occupied.

## Build the app

This repository contains source, tests and the offline map, not a signed team download. No WDGWars key, private server or external directions account is needed.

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
- **Privacy:** routes are calculated on the phone. RCR Drive does not send your location, routes or selected squares to the team site. It does not record wireless data, connect to collector hardware or submit a score. Use Biscuit Manager, Wardrive Go or your own device controls separately.

## Credits

Road data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), [Geofabrik Ontario](https://download.geofabrik.de/north-america/canada/ontario.html). The [derived map databases](app/src/main/assets/map/) are provided under [ODbL 1.0](app/src/main/assets/licenses/odbl-10.txt). MapLibre Native renders the map; GraphHopper handles road routing. [Third-party notices](app/src/main/assets/licenses/NOTICE.txt).

Royal City Recon artwork belongs to the team. This is an independent project, not an official WDGWars or collector app. No blanket licence is granted for the team's source or artwork by making the repository public.
