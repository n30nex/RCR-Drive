# Building and testing RCR Drive

## A clean build

Use JDK 21, Android SDK 36 and Build Tools 36.0.0. The project includes Gradle 9.5.0 and the Grand River road pack. No other checkout, Python installation, live score data or private service is needed to build.

```sh
./gradlew :core:test :app:lintField :app:assembleField
./gradlew :pack:testCambridge :pack:testBudgets :pack:testRegional :pack:testResume :pack:testDensity
```

Windows: replace `./gradlew` with `.\gradlew.bat`. On a machine with limited memory, run the build before launching the emulator. The test package is at `app/build/outputs/apk/field/app-field.apk`. Install only on your own test device. The build uses the local Android development signing key. The repository has no team signing credentials.

- **core** handles grid geometry, ownership history, route comparison, visit detection and rerouting. Tests use synthetic samples.
- **pack** produces the offline road graph and replays simulated drives. Without a custom location, tests unpack the exact app graph into `pack/build/replay-map`. Replays check mandatory visits, direction changes and detour budgets. They are not live road tests.
- **app** contains the Android interface, MapLibre map and foreground navigation service. The field application ID ends in `.field`; debug ends in `.debug`. Neither replaces production. [Signing and provenance](RELEASE.md).

## Grid data

The repository intentionally excludes team snapshots. On first use, the map and routing are available even if the phone is offline. The **Team** screen can retry the public data request. A valid cache is reused after restart. History is shown only when it matches the grid timestamp; data gaps limit comparisons.

Optionally, to seed a local test build with the current public standings, use Node.js 20+ and run `node tools/snapshot.mjs` at the project root before building. If the site refreshes between requests, retry. The generated `team.json` and `history.json` are ignored by Git. Never add credentials or individual collector logs.

## Updating the road pack

**Optional.** These steps replace the six tracked assets in `app/src/main/assets/map/`. Work on a separate branch with a fresh `region-work` directory. Do not reuse an older graph when changing the source extract.

1. Obtain an [Ontario OpenStreetMap extract](https://download.geofabrik.de/north-america/canada/ontario.html). Keep the input PBF outside the repository.
2. Install `tools/requirements.txt` in a Python virtual environment. Run the commands below from the project root, replacing the example PBF path.
3. Check the output region, date and attribution. Re-run the build and all route tests. Validate the first launch and an upgrade on test devices before sharing.

```sh
python -m pip install -r tools/requirements.txt
python tools/extract.py /path/to/ontario-latest.osm.pbf grand region-work
python tools/tiles.py region-work
python tools/districts.py /path/to/ontario-latest.osm.pbf region-work
./gradlew :pack:run --args="'$PWD/region-work'"
./gradlew :pack:stageMap
```

For PowerShell, use the absolute location with the wrapper:

```powershell
$region = (Resolve-Path .\region-work).Path
.\gradlew.bat :pack:run --args="'$region'"
.\gradlew.bat :pack:stageMap
```

Use `-PregionDir=PATH` with the staging or replay tasks for a different working location. If an update changes graph format, coverage or road data without changing the date, update the on-device cache key in `Data.kt`. The pack includes a map archive, a turn-aware road graph, candidate through-points, a place index, coarse land-use estimates and region metadata. Review licence notices with each map update.

## Assets

The Android vectors are checked in. To regenerate them only, install `lucide@0.468.0` with `npm install --no-save --package-lock=false lucide@0.468.0` and run `node tools/icons.cjs`. Fonts and notices are in the app's resource and asset directories. Keep the map attribution visible in public screenshots.
