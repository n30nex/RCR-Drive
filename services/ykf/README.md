# RCR team areas v1

The Android app sends a summary of a completed drive to a separate service from WDGWars. There is no Wi-Fi or Bluetooth address column, no radio messages and no table of trips. Do not serve the state directory, any secret, or the socket through a static location.

## Protocol

Only `https://wcr.canadaverse.org/api/rcr/v1/areas` is supported. Requests use `Authorization: Bearer <team key>`. Do not put a key in a URL or paste it into a report. No redirects, cookies, query parameters or account names. A successful response is JSON with `Cache-Control: private, no-store`. A key grants access to the team's common data, not individual drives. The HTTPS edge still handles a request from the driver's IP. These are aggregated submissions, not a guarantee of network anonymity.

- GET: 200, `{"ok":true,"v":1,"write":true,"areas":[[area,percent],...]}`. The Android app requires write access. Other Canadaverse services can use separate read-only keys. Values are normalized observations, not game points.
- POST: JSON `{"v":1,"nonce":"<32 lower-case hex>","areas":[[area,fixed_wifi,bluetooth,windows],...]}`. 1 to 4096 distinct rows, at most 192 KiB per request, 300 new receipts per key per UTC day. Only send areas with 24+ unique candidates combined and at least 3 observed five-second windows. Sort by area, not time. Addresses, identifiers, raw CSV, SSIDs, locations of individual observations and extra fields are rejected. No WDGWars credentials are needed or accepted.
- Success echoes `ok`, number of `areas` and a `duplicate` boolean. Keep a fresh random nonce per drive, unchanged for all retries. Reusing it with a different summary returns 409. Missing or invalid key: 401. Read-only write attempt: 403. Malformed data: 400, 413 or 415. Limit: 429. Database busy: 503.

An area is a 0.005-degree square (a sixteenth of a WDG grid square) within the road pack. ID = floor(lat * 200) * 100000 - floor(lon * 200). Each submission adds to coarse counts and the sum of normalized fixed Wi-Fi rates. Only areas with at least two contributions and some Wi-Fi return to the app. That can include repeated trips by one member. Bluetooth is never counted as territory. No leaderboard or trip endpoint exists. The server cannot reconstruct a list of individual observations. Treat access as private nonetheless: an unusual set of cells could imply an area someone visits.

## Operations

Run `python -B -m unittest discover -s services/ykf` locally. The only runtime dependencies beyond Python 3.11+ are pinned in `requirements.txt` for the production WSGI server. The service and socket here are deployment templates for the existing dedicated RCR proxy only. Confirm its Unix group, read-only configuration mount and file locations in the private operations runbook before enabling them. No TCP listener, host network, WDG login or scheduled job is used. Only the socket needs to be enabled; it starts the worker on demand. The worker has no HTTP access log.

`areas.py init` creates an empty database at `RCR_AREA_DB`. Run the following commands as the database owner or via the private operations procedure with an explicit database path. Never use the default development path in production.

- `areas.py issue /private/new-key` writes a new, randomly generated key to a **new** owner-only file. Only a 12-character administrative key ID is printed. The database stores a SHA-256 digest of the random key, not its value. Use a password manager to hand off the secret to approved members.
- Add `--read-only` for a downstream map or routing service.
- `areas.py revoke <key-id>` removes exactly one key by that prefix. For rotation, issue a new key first, replace it in the intended clients, and revoke the old key. Signing out on one handset only removes that handset's copy.

An empty map after first sign-in is expected. Do not artificially seed the production database. Do not put keys, real drive files, local caches, production screenshots with personal details, or databases in source control.
