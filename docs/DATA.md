# What leaves the phone

All links start **off**. Linking one destination does not enable the other. No API key is shipped with the app. Verify the Android signer before entering a key.

| Action | Destination | Data |
| --- | --- | --- |
| Load or refresh the grid | Public RCR site | GET for the same Ontario territory and history files for everyone. No personal key, planned route or selected squares. |
| Plan, rehearse or follow turns | Phone | Bundled roads and local route calculation. Voice prompts use Android's installed speech engine. Choose an offline voice for local speech. |
| Record with This phone | Phone | Fresh Android Wi-Fi observations near accurate GPS fixes. Names are removed. Android may supply few or no results. Location runs only during a drive or a requested fix. |
| Import | Phone | Selected WiGLE files are analyzed together. Temporary copies are removed after parsing. External originals are untouched. No upload until approved. |
| Link WDGWars | WDGWars | The player's personal API key is checked against the account endpoint. New phone drives can then send a cleaned WiGLE CSV with device addresses, signal readings, timing and GPS positions. It is **not anonymous**. |
| Link Canadaverse | Team area service | The team key checks access and downloads coarse area scores. New phone drives send eligible area totals and a random receipt. No network identifiers, raw files, WDG keys or observation times. |
| Radio reports | WDGWars only | Separate opt-in: first qualifying public ID, position and time per aircraft or mesh node, including reported altitude or node role where available. No personal messages, aircraft callsign, node name, old logs or phone position in lieu of a missing position. |
| Export | Your chosen destination | A GPS-tagged cleaned CSV, or a separate receiver export. Keep these files private. A cloud document provider may upload exported files. |

## How areas work

The game grid and the team's learning grid are different. An area is one sixteenth of a territory square (about 400 by 556 m in the road pack). The phone counts fixed-address Wi-Fi candidates and Bluetooth discoveries separately, and counts distinct five-second observation windows. It excludes names ending in `_nomap` or `_optout` and removes matching addresses across all parts of that import. It cannot infer a preference that was never observed.

Local learning uses the latest 100 drives and requires 12 candidates and two windows. Team contributions require 24 combined candidates and three windows. Only counts and area numbers are sent, sorted by area rather than time. An area list can still reveal which neighbourhoods were visited. The HTTPS edge sees the request's IP address. The [area service](../services/ykf/README.md) stores cumulative counts and receipt digests, not individual drives. Team and local rates guide route suggestions, never guaranteed points.

## Control and recovery

- **Drives** shows separate receipts. Imports always require a choice and confirmation. Check manager history and queued exports first, even when selecting one incomplete part. RCR cannot see another app's receipts.
- An uncertain game submission is **Unconfirmed**. Do not send it again without checking WDGWars. The team endpoint can safely handle a retry with the original random receipt.
- Keys are protected by Android Keystore. Normalized drive files, the index and area cache live inside app-private storage with backup disabled. Delete saved drives from their detail view to remove local records, learning and unsent CSV uploads. Exported or previously submitted data is separate.
- Disconnecting an account stops automatic delivery and returns its queued CSVs to review. Disconnecting Canadaverse clears the cached team scores. Turning off radio reports or disconnecting WDG drops pending radio data, not already accepted reports.
- Radio submissions use a separate encrypted queue. They are valid for up to 24 hours; expiry is checked before sending and during scheduled cleanup. The app clears the payload on completion, expiry or uncertain delivery and retains aggregate receipt counts for up to 30 days of active use. Interrupted receiver sessions are not reconstructed from old data.
- Clear the app's storage or uninstall to remove local state. This cannot retract files already exported or submitted. Do not include keys, logs, locations or device identifiers in public issues.
