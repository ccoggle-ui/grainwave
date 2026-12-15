# Live TV resilient playback across devices (revision 2, after adversarial review)

Status: draft, nothing implemented. Written 2026-12-12. Revision 2 replaces the four-layer first draft after an adversarial review (agy/gemini-4-neon-high). Review claims marked "verified" were checked against the code; the rest are listed as risks.

## Problem

On a Pixel Tablet (`c2.exynos.h264.decoder`) the video freezes about 5-20 s after a sports channel starts, and again after a short recovery, while audio keeps playing. The player raises no error, no rebuffer and no dropped-frame event. A Pixel phone plays the same kind of feed. The goal is a Live TV client that recovers or degrades gracefully on the devices it may run on, with Fire TV sticks as the priority.

## Evidence

- Feed from Dispatcharr 0.34.1: H.264 High L4.2, 1920x1080, 59.94 fps, about 11.2 Mbps, HE-AAC, keyframe every 2 s. Healthy server side.
- Tablet logcat, 2026-12-12 18:40 (captured by adb, pid 8070): decoder `c2.exynos.h264.decoder` created at 18:40:21; its video buffer pool recycled 492 buffers in 8 s, then logged nothing after 18:40:29; the audio pool kept ticking; screenshots at 38 s and 75 s identical. No player error. `live.log` in the temp folder holds only the earlier 17:07 session; the 18:40 lines came from live adb output and are not saved.
- Gateway and `cloudflared` only show the client closing the connection. A 60 s raw pull from Dispatcharr sustained.

## What the evidence does not prove (from review)

- No `DecoderCounters` were captured. The evidence shows "video output stopped, audio continued", which a decoder stall explains but so do: a video PTS jump against the audio clock (the install's default stream profile is `FFmpeg (copyts)`, `-c copy -copyts`), the non-IDR extractor flags (`FLAG_ALLOW_NON_IDR_KEYFRAMES`, `FLAG_DETECT_ACCESS_UNITS` in `ExoLivePlayerEngine`), or surface handling.
- Pixel phones also use Tensor `c2.exynos.h264.decoder`, so "Exynos hardware decoder stalls on 1080p60" is not a complete explanation; the difference may be the stream, the tablet's driver build, or the surface.
- So Step 0 below runs first and gates everything else.

## Facts (sourced earlier; unverified items flagged)

- Media3 `setEnableDecoderFallback(true)` only covers decoder initialisation failure. The stuck-player detector watches playback position, which audio keeps moving (androidx/media #1879, #3421, #2299, #2972, #963).
- Fire TV Stick 2nd gen (Fire OS 5, API 22) cannot install this app (`minSdk = 24`). Fire OS 6 (API 25: Stick 4K gen 1, Fire TV 3rd gen per review, unverified) and Fire OS 7 (API 28: Lite, 3rd gen, 4K Max) can. Stick Lite / 3rd gen (MT8695D, 1 GB): Amazon lists "1080p60 High L4", which is internally inconsistent (L4.0 tops out at 1080p30); the level the firmware reports is unverified.
- Chromecast 3rd gen and Ultra cannot run the app.
- Software H.264 1080p60 on a quad-A53 stick is not realistic; those devices need a lower-rate stream.
- Dispatcharr 0.34.1 Output Profiles exist. `/live/<user>/<pass>/<id>.ts` -> `stream_xc` -> `stream_ts`, which reads `?output_profile=<id>`. One transcode per (channel, profile). The Dispatcharr container has no `/dev/dri`; `ffmpeg` has `h264_qsv`, `h264_vaapi`, `libx264`. Box D: i7-7700K 4c/8t shared with Jellyfin, Silo and others.
- Verified in code: gateway stream tokens last 300 s (`StreamTokenCodec.LifetimeSeconds`) and require exactly 6 fields and `v1`; `LiveTvApi.stream()` sends a bodiless POST; `ExoLivePlayerEngine.classify()` sends every error that is not live-window, HTTP status or EOF to `LiveFailureKind.IO` unless a multi-view decoder listener is set, so decoder init/format-capability errors loop through the generic retry; `LivePlayerController` has a `recordingMode` on the same engine.

## Step 0: 30-minute diagnostic (no architecture change)

Debug build only, on the Pixel Tablet, same failing channel:

1. Temporary `AnalyticsListener` logging every 2 s: video `DecoderCounters` (queued, rendered, skipped, dropped), audio rendered count, video format, `currentPosition`. Saved to a file.
2. A/B A: exclude `c2.exynos.h264.decoder` in the existing `MediaCodecSelector` lambda; play 5 minutes on `c2.android.avc.decoder`; record dropped frames and device heat.
3. A/B B: remove `FLAG_ALLOW_NON_IDR_KEYFRAMES`; play 5 minutes.
4. A/B C: switch the channel's Dispatcharr stream profile (or a test channel) from `-copyts` to a `+genpts` remux; play 5 minutes.
5. Decision table: if only A fixes it -> hardware decoder fault; if B or C fixes it -> stream/extractor/timestamp fault and the decoder ladder is the wrong fix.

## Step 1: smallest production fix (client only, `livetv-core`, only if Step 0 says decoder)

- Keep the same `ExoPlayer`. Do not rebuild renderers or the player (the UI binds the player through plain getters and would hold a released instance, verified in review: `LivePlayerSession.player`, `MultiViewPlayerPool.player(index)`, `AndroidView(update=...)`). `prepare()` already calls `stop()`, which releases the codec, so the next `prepare()` re-runs the `MediaCodecSelector`; a `@Volatile` set of excluded decoder names read inside that lambda is enough.
- `LiveVideoStallWatchdog`: pure, clock-injected. Armed only when not `recordingMode`, `isPlaying`, a video track is selected, a video surface is attached, the tile is not an unfocused/muted multi-view tile, and the source is not paused/buffering/backgrounded. Progress is measured from decoder counters or a frame counter, not `currentPosition`. Reset on every buffering, pause, track change and tune. Threshold 4 s mid-stream; first-frame rule 8 s after ready.
- Ladder, one pass per tune: (1) re-issue the stream URL (token lifetime is 300 s; reusing the old URL can 401) and re-prepare; (2) exclude the stalled decoder for this process and re-prepare. Delay slightly before re-issuing to avoid a 429 `user_limit_reached` race on `stream_limit = 1` accounts.
- Exclusions are in-memory only. If persisted later: key by (decoder, mime, resolution bucket, fps bucket, `Build.FINGERPRINT`, app version), require two stalls on different channels, expire after 7 days, expose a reset in diagnostics.
- Multi-view tiles never write a global exclusion; a stalled tile retires itself instead.
- Add `LiveFailureKind.DECODER` and classify `isDecoderUnavailable` in `classify()` so explicit decoder failures reach the ladder (they currently loop as `IO`).
- Verification: unit tests for the watchdog state machine (fake clock) and the classification; a 10-minute tablet soak with counters logged; Pixel phone regression for zap, background/foreground, DVR, multi-view, audio-only.

## Step 2: lower-rate variants for devices that cannot decode (only after a real Fire TV Stick is in hand, or if software decode drops frames on the tablet)

- Dispatcharr: map `/dev/dri` into the container, validate one hardware-encoded profile `gw-p720-60`: 1280x720@60, H.264 High L4.0, `yuv420p`, VBV `-b:v 4M -maxrate 4.8M -bufsize 8M`, 1 s GOP (`-g 60 -keyint_min 60 -sc_threshold 0`), deinterlace if needed, `-probesize 1000000 -analyzeduration 1000000`, `-fflags +genpts+discardcorrupt`, `-af aresample=async=1:first_pts=0`, AAC-LC 128k stereo 48 kHz, no `-tune zerolatency`. Prefer `h264_vaapi` if `h264_qsv` fails inside the container. Do not ship CPU `libx264` 720p60 for multiple users on the shared host. `gw-p1080-30` is dropped: it has a higher pixel rate than 720p60 and worse sports motion.
- Gateway (`grainwave-gateway`): `variant` as an optional query parameter on `POST /api/v1/streams/{channelId}` (never a required body); advertise `stream_variants` in the feature list; return the resolved `variant` in the response; accept both `v1` (6 fields) and `v2` (7 fields) tokens; add a global concurrent-transcode cap separate from `MaxStreams`; a failed variant (non-200, or empty/immediate end) must fall back to `source` instead of looping in `LiveRetryPolicy`.
- Fire TV items: size the live `DefaultLoadControl` by RAM (reuse `PlaybackBufferPolicy`), turn off `setHandleAudioBecomingNoisy` on TV (as Silo VOD already does), guard API 29-only `MediaCodecInfo` calls on API 25-28, keep tiering reactive until the probe is verified on a real stick.

## Corrections adopted from review

- "2 steps per tune" with three listed steps was inconsistent; Step 1 now has two steps and Step 2 is separate.
- `-g 60` at 60 fps is 1 s, not 2 s.
- Disabling decoder reuse "across channel changes" is redundant (stop/clear already releases the codec); only mid-stream format changes matter.
- Dropped: persistent decoder blacklist, proactive tiering from `MediaCodecList`, player rebuild, three variants at once.

## Out of scope

Chromecast 3rd gen / Ultra; raising `minSdk`; HEVC output; a manual software-decoder toggle (possible follow-up); Apple, Roku and Web (Android-specific).

## Open questions

- Which Step 0 branch is true.
- What Fire OS 6/7 report for level and `areSizeAndRateSupported`.
- Whether Dispatcharr applies per-user limits or errors cleanly on an invalid `output_profile`.
- Whether to expose a "Playback quality" setting as well as automatic fallback.
