# Device timing: Chromecast with Google TV 4K (todo 68)

Five of the eight TV checks pass: warm and cold guide usable time, PSS, and sports ready, plus warm first paint. Three miss or do not count:

- Cold guide first paint misses by 16 ms (516 ms against 500 ms).
- Scroll jank misses (17.18% to 34.7% janky across three paced runs, against 5%). The first 26-frame result is superseded.
- App tune time misses its raw-stream target as measured, but the two numbers are not a like-for-like pair, so the miss is not yet a verdict on the app.

On one Pixel 11 Pro XL, the phone passes its guide, sports, PSS and picture-in-picture checks. Phone T3 and T5, and multi-view on the real device, are not in yet.

All numbers come from the device-timing measurement logs and CSVs taken on 2026-12-06.

## Results

| Metric | Target | Result | n | Verdict |
| --- | --- | --- | --- | --- |
| T1 guide first paint, cold | <= 500 ms | median 516 ms, p90 929.4, min 504, max 1205 | 5 | MISS (16 ms over) |
| T1 guide first paint, warm | <= 500 ms | median 121 ms, p90 124, min 117, max 124 | 5 | PASS |
| T2 guide usable, warm | <= 800 ms | median 149 ms, p90 153, min 144, max 153 | 5 | PASS |
| T2 guide usable, cold | <= 1.5 s | median 983 ms, p90 1383.6, min 673, max 1642 | 5 | PASS |
| T3 scroll jank (paced DPAD_DOWN, rewritten harness, release build after one focus-lookup change) | <= 5% janky | 34.7%, 17.18%, 18.22% janky (144/415, 84/489, 88/483 frames); p95 250, 300, 300 ms | 3 runs, 1,387 frames | MISS |
| T4 PSS, single-stream playback | <= 200 MB | 118.02 to 125.92 MB (125288, 120853, 128947 kB) | 3 | PASS |
| T5 app tune to first frame, public URL | <= raw + 1.0 s warm | median 4000.5 ms, p90 5565.5, min 2700, max 5831 | 10 | MISS as measured (not like-for-like, see caveats) |
| T5 raw Dispatcharr first byte, channel 1 | reference | warm median 25 ms (9 runs); all 10 runs median 25.5 ms, one cold 5109 ms | 10 | reference |
| T5 app tune, LAN URL | <= raw + 1.0 s warm | not run | 0 | NOT MEASURED |
| T6 sports ready | <= 1.0 s | median 317 ms, p90 345, min 290, max 359 | 5 | PASS |
| Multi-view maxTiles achieved | 2 to 4 tiles | no data: the harness had no driver for the open action | 0 | NOT MEASURED |
| Phone T1 guide first paint, cold | <= 500 ms | median 77 ms, p90 176.6, min 70, max 241 | 5 | PASS |
| Phone T1 guide first paint, warm | <= 500 ms | median 60 ms, p90 73.6, min 55, max 80 | 5 | PASS |
| Phone T2 guide usable, warm | <= 800 ms | median 62 ms, p90 81.6, min 57, max 92 | 5 | PASS |
| Phone T2 guide usable, cold | <= 1.5 s | median 105 ms, p90 207.6, min 96, max 276 | 5 | PASS |
| Phone T3 scroll jank | <= 5% janky | not measured: the harness sends D-pad keys, which don't scroll a touch UI | 0 | NOT MEASURED |
| Phone T4 PSS, single-stream playback | <= 200 MB | 145.16, 139.04, 143.37 MB (148646, 142380, 146813 kB), from `task-68-phone-t4-pip.txt` | 3 | PASS |
| Phone T5 app tune to first frame | <= raw + 1.0 s warm | not measured | 0 | NOT MEASURED |
| Phone T6 sports ready | <= 1.0 s | median 149 ms, p90 191.8, min 133, max 193 | 5 | PASS |
| Phone picture-in-picture (HOME during playback) | live player in a pinned window | pinned window, bounds 566x318, from `task-68-phone-t4-pip.txt` and `task-68-phone-pip.png` | 1 | PASS |

## Notes on the numbers

- **T1 cold** runs were 1205, 516, 511, 516 and 504 ms. The one 1205 ms run pulls the p90 up. The median is 16 ms over target.
- **T2 cold** runs were 1642, 983, 681, 673 and 996 ms.
- **T3** (re-measured later on 2026-12-06 with the rewritten harness, release build after one small focus-lookup change) gave three runs (`task-68-tv-gfxinfo-v2-1.log`, `-v2-2.log` and `-v2-3.log`):

  | Run | Total frames | Janky | p50 | p90 | p95 | Slow UI thread | Slow draw | Slow bitmap |
  | --- | --- | --- | --- | --- | --- | --- | --- | --- |
  | 1 | 415 | 34.7% (144) | 34 ms | 109 ms | 250 ms | 136 | 118 | 0 |
  | 2 | 489 | 17.18% (84) | 27 ms | 250 ms | 300 ms | 83 | 79 | 0 |
  | 3 | 483 | 18.22% (88) | 32 ms | 250 ms | 300 ms | 87 | 87 | 0 |

  Verdict: MISS against 5%. The 26-frame result from the earlier harness under-sampled and is superseded. Every run is far over target, and the slow-bitmap count is zero, so image upload is not the leading suspect.
- **T4** is a PSS reading, not a peak. The operator describes the playback state, but `task-68-tv-meminfo.log` does not record it.
- **T5 app** tune times were 3986, 3775, 4015, 4295, 3929, 5536, 4274, 5831, 2700 and 3835 ms. All 10 runs had three markers and zero rebuffers.
- **T5 raw** first-byte times were 5109, 25, 29, 24, 33, 25, 26, 27, 24 and 25 ms, read from `task-68-raw-ttfb.txt`. That file does not name the channel. The run notes say it was channel number 1, the same channel as app id 14440 ("AK ABC 13"). The guide screenshot shows channel 1 as "AK | Anchorage | ABC 13 KYUR", which agrees.
- **T6** runs were 290 to 359 ms.
- **Phone** (Pixel 11 Pro XL) cold first paint runs were 241, 70, 77, 80 and 70 ms, from `owner-phone-guide-cold-perf.csv`. The 241 ms run is the high point. Cold usable runs ranged from 96 to 276 ms, with a median of 105 ms (`owner-phone-guide-cold-perf-summary.txt`). Sports runs were 190, 136, 149, 193 and 133 ms, from `owner-phone-sports-perf.csv`.
- **Phone PSS.** The three samples were 145.16, 139.04 and 143.37 MB (148646, 142380, 146813 kB), taken 5 s apart during live playback of channel 14440, in `task-68-phone-t4-pip.txt`.
- **Phone deep-link tune.** On the same run, the `LivePerf` logcat lines recorded `guide_first_paint` and `guide_usable`, then `first_frame` for channel 14440 about 2.9 s after `guide_usable` (23:36:30.290 to 23:36:33.162), then one `rebuffer` for that channel 0.7 s later at 23:36:33.843. This is a single observation from a deep link, not a phone T5 measurement of the app tune to first frame.
- **Phone PiP.** `task-68-phone-pip.png` shows the app in a picture-in-picture window over the home screen after HOME was pressed during playback. `dumpsys activity activities` recorded `LivePlayerPhoneActivity` with `mWindowingMode=pinned` and `mBounds=Rect(358, 1588 - 924, 1906)`, a 566x318 window, in `task-68-phone-t4-pip.txt`.

## Known limits

The owner decided to ship this release with the known limits below documented.

- **Scroll jank (T3) misses on the low-end Chromecast.** The device has 2 GB RAM and an armeabi-v7a CPU. The release ships with this miss, and there is no performance pass for this release. The suspects are listed in follow-up 1. They are not profiled.
- **T1 cold first paint** misses by a marginal 16 ms (median 516 ms against 500 ms).
- **T5 is not like-for-like.** The app figure includes gateway relay and stream open. The raw figure does not. The LAN T5 run was not done.
- **The secondary backend** is configured, but a secondary-assigned tune was not verified. The owner waived todo 66.
- **Phone T3 scroll jank and phone T5 were not measured.** Multi-view on the real device was not measured. The phone PSS reading is three samples, and the phone deep-link tune is a single observation.
- **Gateway discovery.** The app finds the gateway at `{siloBase}/livetv`. Release users must sign in with the public Silo address, or set the gateway URL manually.

## Follow-ups

Each item below is a proposed fix or measurement todo. None is added to the plan yet.

1. **T3 scroll jank on the Chromecast.** Re-measured at 17.18% to 34.7% janky over three paced runs (see T3 above). The owner decided not to run a performance pass for this release. The suspects, not profiled, are whole-grid recomposition on each focus move (focus state is read at the grid root), and per-move rebuild of the focused row's cell and key lists. A device trace is needed before changing code.
2. **T1 cold first paint.** Measured median 516 ms against 500 ms in `task-68-tv-guide-cold.log` and `family-room-tv-guide-cold-perf.csv`. Look at what runs before the first guide frame on a cold launch.
3. **T5 warm like-for-like.** Run the app tune without force-stop, on both the LAN and public URLs, against the same channel as the raw run. Map app channel ids to Dispatcharr `tvg-chno` in `channel-start.ps1`. Today the pairing comes from the run notes, not the script. Current gap: app median 4000.5 ms against raw warm median 25 ms.
4. **Multi-view on the real device.** Script the open-multi-view action in `perf-markers.ps1`. The current `multiview` run printed "no scripted driver" and waited for the marker (`task-68-tv-multiview.log`), so no maxTiles value exists yet.
5. **Phone T3 and T5.** T3 needs swipe-based gfxinfo, because the harness sends D-pad keys, which don't scroll a touch UI. T5 needs a phone tune run, since the deep-link observation in `task-68-phone-t4-pip.txt` is a single pass and not a T5 measurement.

## Method and caveats

- **Build and state.** The release build (`1.2.0-grainwave.0`, package `us.beaconops.grainwave`) was installed on the Chromecast. The device was signed in against the public Silo HTTPS URL (`https://silo.example.invalid`), so the gateway was discovered through the public route. The guide screenshot shows "Preview is off on this device".
- **Phone build and state.** The Pixel 11 Pro XL ran the signed release build `1.2.0-grainwave.0` (arm64-v8a, package `us.beaconops.grainwave`), signed in against the public Silo HTTPS URL. The sign-in is recorded in `task-68-signin-phone.log` and `task-68-signin-phone.png`.
- **Device.** Chromecast with Google TV 4K ("sabrina"), Android 14, armeabi-v7a, 2 GB RAM. These details come from the owner's note for this run. The phone is a Google Pixel 11 Pro XL with a 1080x2404 display.
- **Harness.** The scripts are in `tools/device/` and are described in `tools/device/README.md`. Guide and sports runs used `perf-markers.ps1` with the `guide-cold`, `guide-warm` and `sports` scenarios. T3 used the rewritten `gfxinfo.ps1`, which resets gfxinfo and sends each DPAD_DOWN as a separate input command, paced at 150 ms plus command time, with a 300 ms settle. T4 used `meminfo.ps1`. T5 used `channel-start.ps1 -ServerLabel public -Runs 10`, and the raw baseline used `raw-tune.ps1`.
- **T5 interval.** `channel-start.ps1` force-stops the app before each run, so each run starts a cold process. The measured interval is `first_frame - tune_start` (`channel-start.ps1` lines 24 and 158-159). The cold start happens before `tune_start`, so process start is not in the 4000 ms figure. The app figure still includes gateway relay and stream open, which the raw figure does not, so the two are not a like-for-like pair.
- **Wi-Fi.** The TV guide and sports logs record an RSSI of -42 dBm (`dumpsys wifi`, sampled at the start of the run). The channel-start runs record -127 dBm, which looks like no reading. Treat that run's RSSI as unknown. The phone logs have no RSSI value: their Wi-Fi field holds a feature list, so the phone's signal strength is unknown.
- **Sample sizes.** n is the valid-run count from each log. T3 is three paced runs, about 1,400 frames in total. T4 is three samples. T4 is too few to call a stable figure.
- **Single device per form factor.** The TV numbers come from one Chromecast. The phone numbers come from one Pixel 11 Pro XL, with n=5 per guide and sports metric.
