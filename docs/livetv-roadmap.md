# Live TV roadmap and outstanding items

Status of the direct-source Live TV work (local M3U/XMLTV sources, Room schema v4,
credential vault, phone-to-TV pairing) and what is left. Last updated 2026-12-10.

The work is on local `main` and has not been pushed. No pull request has been opened.

## Verified

- Remote build passes: unit tests for `livetv-core`, `livetv-phone` and `livetv-tv`, 14 emulator
  instrumented tests (including the schema v3 to v4 migration), and both APKs.
- Upgrading an install with v3 data to v4 works on the Android TV, the Pixel Tablet and the Pixel phone.
- 20,000-channel source with 300,000 programmes on an Android TV (Chromecast):
  import 773 s, refresh 650 s, delete about 210 s. No crash or ANR; peak memory about 423 MB.
- Phone, tablet and TV screens for the add-source wizard, Send to TV, EPG grid, settings status,
  local search and channel order were captured and reviewed.

## Outstanding

### Needs verification on hardware

- The gateway-to-local routing fallback (`3cb81891`) has passed unit tests only. Install the current
  build on the tablet with Active source set to "Silo gateway" and no gateway available, and confirm
  the guide and search use the local source.
- TV edit-source dialog: the on-screen keyboard still partly covers the Guide URL and Custom headers
  fields on the Chromecast. D-pad Down stays stuck in text fields (Tab works). Confirm with a real
  remote whether this is only adb key injection.
- The pairing "Open gateway settings" button was clipped by about 3 px. A layout fix is committed
  but not re-verified.

### Needs a gateway

These screens need a Silo gateway and have not been captured or checked:

- TV: Recordings, Sports, number entry, reminder banner, multi-view.
- Phone: Sports, Reminders, Recordings.

### Owner tasks

- AP-isolated network test, on-device vault deletion check, and an own-stream test.
- Play Console data-safety form and store listing for Live TV.
- Demo server and reviewer account.
- Refresh the stale saved `SILO_QA_PASSWORD`.

### Product and wording

- The host Settings row for Live TV and the add-source chooser card still read "Not enabled"
  when local sources work. These strings live in the host app; decide on wording.

### Performance

- Refresh of a 20k-channel source takes 650 s, about 390 s of it in the programme swap. Delete takes
  about 210 s against a 180 s target.
- Explicit SQLite PRAGMA changes were rejected because they trade power-loss safety for speed.
  Look for other ways to cut swap time.

### Known limits

- Playlists over 25,000 raw channels cannot reach the later channels (parser cap). Revisit only if
  real users hit it.
- Programme search is gateway-only. Local search covers channels.
- Xtream sources are not supported.

### Polish

- Tablet: the EPG "Now" line draws over the end of "No data"; the groups step shows "1 groups" and
  a dotted Select-all icon; Save and Clear pills are full width in the Gateway card; channel logos
  render as solid squares in search results.
- The host top bar leaks over the Android TV player screens (pre-existing).

### Test coverage gaps

- No foldable device (needed for pull request evidence, folded and open).
- The Basement TV was never tested.

## Sports and group overrides (`feat/livetv-sports-groups`)

- TV and phone have a redesigned Sports tab covering games, team browser, team pages, calendar, and game pages with linked channels.
- Team follows are stored on the gateway for the account through `/me/follows`.
- Channel group reorder and rename overrides live on the device only (`livetv_group_overrides`) and are excluded from transfer and backup.
- Sports scores are hidden by default (`hideSportsScores = true`) until the viewer reveals them.
- Team artwork loads directly from `a.espncdn.com` on the device.
- Checked against the live gateway on a Google TV device and a phone. A physical tablet has not been checked (emulator only).

## Before opening a pull request

Follow `AGENTS.md`:

- Open parity issues for Apple, Roku and Web, and list them on the `Other clients:` line.
- Attach evidence from a phone, tablet, foldable (folded and open) and TV.
- Bump both versionCodes by 2 as described in [`releasing.md`](releasing.md).
