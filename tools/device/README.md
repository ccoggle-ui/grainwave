# Device and Timing Harness (`tools/device/`)

> **Status: physical-device measurements are PENDING.** Configure your devices in
> `tools/device/devices.json` (copied from [`devices.example.json`](devices.example.json),
> gitignored). For example: a TV on LAN (`192.0.2.42`) with wireless-debugging port `5555`
> (which can change), and a phone (`<usb-serial>`) over USB. A headless emulator (`emulator-5554`,
> API 34 x86) can be included for **functional QA only** - results from the emulator **never**
> count toward T1-T6.

These scripts are the Grainwave device and timing harness. What changed from the legacy harness:

| JellyLive | Grainwave |
| --- | --- |
| a separate `.live` / `.live.debug` package | `us.beaconops.grainwave` (one applicationId, no `.debug`) |
| its own TV activity | `org.siloserver.silo.tv.MainTvActivity` |
| a private perf log tag | `LivePerf` log tag (`livetv-core/.../player/LivePerf.kt`) |
| its own `play?channel=<uuid>` deep link | `grainwave://livetv/tune/<channelId>` deep link |

## Files

- [`devices.json`](devices.example.json): device inventory (`name`, `ip`, `adbPort`, `serial`, `model`, `tier`, `sdk`, `abi`, `note`, optional `adbPath`), gitignored — copy from `devices.example.json`. Emulator entries also carry `sshHost`; entries with `serial` and no `ip` are USB-attached and selected with `adb -s <serial>`.
- [`connect.ps1`](connect.ps1): Pairs (`-Pair -PairPort -PairCode`) and connects to physical devices via `adb` with a bounded 10-second `Start-Job`/`Wait-Job` timeout (`adb connect` blocks ~21 s and exits `0` on unreachable hosts), confirms `ro.product.model`, and records `ro.build.version.sdk` + `ro.product.cpu.abi` back into `devices.json`. Wireless-debugging ports are dynamic, so `-AdbPort <port>` overrides `devices.json` and is written back; `-Rediscover` reads `adb mdns services`. The emulator entry runs `adb` over SSH; the phone entry is selected by USB serial.
- [`signin.ps1`](signin.ps1): Signs into Grainwave on a connected real phone or TV using `SILO_QA_USER` and `SILO_QA_PASSWORD` from the environment; saves a Home screenshot under `output/evidence/`. It uses `adb` and preserves app data unless `-Clear` is passed. `-ServerUrl` sets the address typed into the app (default `http://192.0.2.10:8095`); use your public HTTPS URL (e.g. `https://silo.example.invalid`) for a device that must have the Live TV tab, because the gateway is only discovered as `{siloBase}/livetv` behind the public HTTPS URL.
- [`perf-markers.ps1`](perf-markers.ps1): Clears logcat (`adb logcat -c`), drives `guide-cold`, `guide-warm`, `sports`, `channel-start` or `multiview` across `N` runs, collects `LivePerf <name>[ ch=<id>] <elapsedRealtimeMs>` lines, records `dumpsys wifi` RSSI next to the results, and writes CSV + median/p90 summaries to `output/evidence/`. `-SelfTest` verifies logcat parsing and the statistics without a device or Pester.
- [`channel-start.ps1`](channel-start.ps1): T5. Per channel and run: guard `Before`, `raw-tune.ps1 -NoGuard`, guard back to baseline, force-stop + `grainwave://livetv/tune/<id>`, wait for `first_frame`, BACK, guard `After`. Reports `raw_ttfb_ms` vs `tune_to_first_frame_ms` (from `first_frame - tune_start` on `elapsedRealtime`, so app start is excluded). `-SelfTest` verifies parsing, CSV roundtrip and stats.
- [`meminfo.ps1`](meminfo.ps1): `dumpsys meminfo us.beaconops.grainwave`, parses `TOTAL PSS` (KB), exits non-zero with `"package not running"` when absent. T4 uses it during single-stream playback. `-SelfTest`.
- [`gfxinfo.ps1`](gfxinfo.ps1): Resets `dumpsys gfxinfo us.beaconops.grainwave reset`, sends **one** batched `adb shell input keyevent` carrying 60 x `20` (DPAD_DOWN), then parses janky-frame percentage and the 95th percentile frame time. T3. `-SelfTest`.
- [`raw-tune.ps1`](raw-tune.ps1) / [`raw-tune.sh`](raw-tune.sh): Copies the shell script to the Dispatcharr host, measures raw Dispatcharr first-byte TTFB for one channel over `/output/m3u` and `curl --max-time`, deletes the remote copy, and enforces at most one stream at a time through `streams-guard.ps1`. Never prints stream URLs or credentials.
- [`streams-guard.ps1`](streams-guard.ps1): Read-only Dispatcharr active-connection count via `GET /proxy/stats/` (`live.count + vod.total_connections + catchup.total_connections`). Modes `Before`, `After -MaxDelta 0 -WithinSec 10`, `-Require 0`, `-Host primary|secondary`, `-Simulate <n>`; credentials are read on the remote host only.

Not ported from the legacy harness: `screens.ps1` and `visual-checklist.md` (no script here calls them), the mediainfo cold-start probe and the forced-HLS deep-link flag (Grainwave's tune link takes no such parameters), and the `/WLiveTv/Channels` channel-number resolution - `channel-start.ps1 -Channels` takes the channel ids the deep link itself accepts.

## Marker mapping

| JellyLive marker | Grainwave `LivePerf` marker | Notes |
| --- | --- | --- |
| `channel_ok` | `tune_start` | Closest: a zap was accepted and the tune began (before the signed URL request). |
| `channel_first_frame` | `first_frame` | Exact equivalent. |
| `playbackinfo_done` | none | Grainwave has no PlaybackInfo step or marker; those columns are dropped, not approximated. |
| `guide_open`, `guide_first_paint`, `guide_usable` | same | T1 is first paint minus open; T2 is usable minus open. `LaunchTotalTimeMs` is app launch, not guide timing. |
| `sports_open` | `sports_open` | Sports hub entry. |
| `sports_cards_drawn` | `sports_ready` | T6 is first game card placement minus `sports_open`. |
| - | `rebuffer`, `multiview_tile_tune slot=N`, `multiview_tile_first_frame slot=N`, `multiview_tile_decoder_error slot=N`, `multiview_open tiles=N maxTiles=M` | New markers with no JellyLive counterpart. |

Re-derive the mapping before trusting it:

```
rg -n 'LivePerf\.' livetv-core livetv-tv --glob '*.kt'
```

## Usage

Guide and sports runs require a signed-in app with Live TV enabled. The harness wakes
the device, launches to Home, then uses focused D-pad tabs on TV or visible tab bounds
on the phone. Warm runs open the guide once and return Home before measuring the
second open without restarting the process. Sports selects the guide's Sports tab;
its marker needs a game card to be drawn. Logcat is cleared immediately before the
measured selection. Missing marker pairs report `NO DATA`, with a non-zero exit when
the primary metric has no valid runs. UI dumps can fail while the screen animates;
the harness retries them, then reports the run as invalid rather than guessing.

```powershell
# pair once, then connect (wireless debugging port is dynamic)
pwsh tools/device/connect.ps1 -Device 'Living Room TV' -Pair -PairPort <port> -PairCode <code>
pwsh tools/device/connect.ps1 -Device 'Living Room TV' -AdbPort <port>

# Sign in with SILO_QA_USER and SILO_QA_PASSWORD already set in the environment
pwsh tools/device/signin.ps1 -Kind tv
pwsh tools/device/signin.ps1 -Kind phone

# Public Silo URL (needed for the Live TV tab) from a clean install state
pwsh tools/device/signin.ps1 -Kind tv -ServerUrl https://silo.example.invalid -Clear

# T3 scroll jank / T4 PSS during single-stream playback
pwsh tools/device/gfxinfo.ps1 -Device 'Living Room TV'
pwsh tools/device/meminfo.ps1 -Device 'Living Room TV'

# T5: app tune vs raw Dispatcharr TTFB, same channel
pwsh tools/device/channel-start.ps1 -Device 'Living Room TV' -Channels 101 -ChannelNames 'BBC One' -Runs 10 -ServerLabel lan
pwsh tools/device/channel-start.ps1 -Device 'Living Room TV' -Channels 101 -Runs 10 -ServerLabel public

# T6 sports ready, and multi-view maxTiles actually achieved (operator opens multi-view)
pwsh tools/device/perf-markers.ps1 -Device 'Living Room TV' -Scenario sports -Runs 5
pwsh tools/device/perf-markers.ps1 -Device 'Living Room TV' -Scenario multiview -Runs 1 -TimeoutSec 120
```

Offline checks (no device needed):

```powershell
pwsh tools/device/perf-markers.ps1 -SelfTest
pwsh tools/device/channel-start.ps1 -SelfTest
pwsh tools/device/meminfo.ps1 -SelfTest
pwsh tools/device/gfxinfo.ps1 -SelfTest
```

## Counting active provider connections (`streams-guard.ps1`)

Dispatcharr v0.34.1 exposes `GET /proxy/stats/` (`apps/proxy/stats_views.py:combined_stats`):

- `live.count`: active live channel proxy instances (`live:channel:*:metadata` keys in Redis); each holds one upstream provider stream regardless of downstream viewer count.
- `vod.total_connections`: active upstream VOD connections.
- `catchup.total_connections`: active upstream catch-up/timeshift connections.

`streams-guard.ps1` sums all three, so live, VOD and timeshift provider connections are accounted for in one read-only GET.
