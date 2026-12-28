# Silo Android — Feature List

A detailed inventory of what the Android **phone** and **TV** clients do today. Legend:

- ✅ implemented
- 🟡 partial / basic ("bones-level") — works but slated for improvement
- 🚧 planned (design/plan exists, not built)
- 🧪 experimental — built, behind Settings → Experimental
- ➖ not present on this platform (by design or not yet built)

File pointers are repository-relative.

> **Important exposure note:** Requests is live on both Android surfaces, gated by the server's `requests_enabled` flag (`/api/v2/requests/status`), and reached from the profile menu and search on phone and TV — matching the Apple clients. Request administration (approve, decline, retry, limits, auto-approve) stays in web admin. The admin screens (users/sessions/logs/scans) remain inaccessible. Watch Party is enabled by default across debug and release builds under Settings → General → Features → Watch Party, gated by server room and playback capabilities.

---

## Playback

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Media3/ExoPlayer engine via shared `MediaSessionService` | ✅ | ✅ | One session per process; UI drives it via `MediaController`. `android-shared/.../player/SiloPlaybackService.kt` |
| Direct Play | ✅ | ✅ | Progressive HTTP; server-selected from advertised capabilities |
| Remux (HLS or progressive container/audio re-mux) | ✅ | ✅ | Server-selected protocol-v3 plan |
| Transcode (HLS full re-encode) | ✅ | ✅ | Server-selected plan or classified v3 replan |
| Runtime recovery (undecodable track/stall/error → replan) | ✅ | ✅ | `PlaybackPreflightListener` + `PlaybackSessionManager.replanActiveVideoSession` |
| Mid-stream audio/subtitle-track switch | ✅ | ✅ | Protocol-v3 replan; may change delivery |
| Hardware decoder enumeration (H.264/HEVC/AV1/VP9/DV) | ✅ | ✅ | `MediaCodecCapabilitiesProbe` |
| Dolby Vision profiles 5 / 7 / 8 | 🟡 | 🟡 | Advertised only from codec + display probes; P7 additionally requires concurrent DV and HEVC decoder instances. 4K DV output still requires fixture validation on a DV display. |
| Panel HDR probe (HDR10, HDR10+, HLG, DV) + per-profile HDR toggle | ✅ | ✅ | `DisplayHdrProbe` |
| Audio passthrough (E-AC3 JOC/Atmos, TrueHD, DTS-HD) | ✅ | ✅ | TV prioritizes passthrough; `AudioCapabilityManager` |
| FFmpeg audio extension (lossless fallback) | ✅ | ✅ | Media3 1.11.0-aligned, build-flag gated; `FfmpegAudioSupport` |
| Staged playback buffer | ✅ | ✅ | `PlaybackBufferPolicy` currently defaults to Smooth Playback |
| Refresh-rate matching | ✅ | ➖ | Phone display mode; TV defers to HDMI sink |
| HDMI EDID-driven display mode | ➖ | ✅ | `HdrDisplayController` |
| Subtitle selection + styling (font/bg/position) | ✅ | ✅ | Media3 `SubtitleManager`; server plans render, convert, or burn-in fidelity |
| Subtitle sync offset (±10s) / audio sync (±5s) | ✅ | ✅ | Per-profile |
| Server subtitle sync to audio (stored and sidecar subtitles) | ✅ | ✅ | Server-gated; per-track status, progress card, reset; retimed tracks reload in place; phone offline copies refresh. `SubtitleSyncController` |
| Subtitle provider search + download | ✅ | ✅ | |
| AI subtitle transcription / translation (quota-tracked) | ✅ | ✅ | TV: `TvAiTranslateDialog` |
| AI description translation (on-view, server-gated) | ✅ | ✅ | `DescriptionTranslationController`; gated by `/api/v1/metadata/ai/status`; metadata-language setting in Settings |
| Intro auto-skip (+ manual skip banner) | ✅ | ✅ | |
| Shuffle (library, series, season, collection) | ✅ | ✅ | Server-picked random movies and episodes, gated by `/api/v2/shuffles/capabilities`. Picks play from the start; the up-next screen offers Pick Another and Stop shuffling. TV has no mixed-library screen, so mixed libraries shuffle on phone only. [docs](docs/shuffle-api-v2.md) |
| Chapters | ✅ | ✅ | Server-extracted; TV scrubber markers |
| Seek-bar thumbnails (server trickplay) | ✅ | ✅ | When the file's library generates previews (`trickplay_available`): phone above the drag bubble, TV above the focused scrubber and under the hold-seek chip. Sheets load on demand into a bounded cache; offline playback and files without previews keep the time-only preview. Shared `TrickplayPreviews` |
| Sleep timer | ✅ | ✅ | Configurable default |
| Sleep timer: End of episode / End of movie | ✅ | ✅ | Stops when the playing movie or episode finishes (after all parts) without auto-advancing; hidden in Watch Party and while casting |
| Clearer voices / Night sound | ✅ | ✅ | Two switches per device, in the player's Audio menu and in playback settings; off by default. While either is on the app decodes the sound itself, so a receiver gets plain sound instead of Dolby or DTS. Films, Live TV, recordings and multi-view; never audiobooks. If decoding fails on a live channel, that channel goes back to its normal sound until the next tune. `:audio-fx`, `FilmAudioFxController`, `LiveAudioFx` |
| Playback speed | ✅ | ✅ | |
| Video gravity (fit / fill / stretch) | ✅ | ✅ | |
| Lock-screen / notification / headset / Assistant controls | ✅ | ✅ | Via `MediaSession` |
| D-pad transport, info HUD, chapter scrubber | ➖ | ✅ | `TvPlayerHud`, `TvPlayerScrubber` |
| Landscape-on-play (auto-rotate aware) | 🚧 | ➖ | Implemented then reverted; pending re-apply |
| Picture-in-Picture | ✅ | ✅ | `SiloPictureInPictureCoordinator`; enters on home-press during playback |

## Watch Party

On by default across debug and release builds under Settings → General → Features → Watch Party (graduated from Experimental). Requires the server's room and playback capabilities.

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Hub: host, join by code, Return to Party, Rejoin | ✅ | ✅ | Profile menu; detail page party action |
| Lobby: staged title, Host Picks or voting, lobby Ready, suggestions | ✅ | ✅ | Only the room's phase opens the player |
| Invitations | ✅ | ✅ | Phone: share/copy link, `silo://watch-party`; TV: code and QR |
| Episode choice and shared resume | ✅ | ✅ | Continue Together, personal Continue Watching, Hide for me and Undo |
| Next episode | ✅ | ✅ | Ten second countdown with paused preparation, Play now, Cancel, Change title and Wait for host |
| Guest playback controls and activity | ✅ | ✅ | Everyone permits seeking and manual skips. A previous play and pause grant stays limited. |
| Synced playback (server clock, rate convergence, catch-up) | ✅ | ✅ | Shared `RoomPlaybackBinding` |
| Party panel on Back: Leave, Return everyone to lobby, End | ✅ | ✅ | Host-only actions per role |
| Reconnect, socket rotation, same-profile replacement | ✅ | ✅ | Room socket owned by `RoomSession` |

## Offline & Downloads

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Download video, audiobooks, and books (WorkManager) | ✅ | ➖ | TV is streaming-only |
| Public original-format files | ✅ | ➖ | Original filenames/extensions are preserved so other apps can discover/open them |
| Scoped `MediaStore` storage (API 30+) + Room metadata | ✅ | ➖ | `DownloadStorage`, `DownloadMetadataStore` |
| Offline-first playback (local `file://`, no session) | ✅ | ➖ | `OfflineMediaResolver` |
| Open downloads in other apps | ✅ | ➖ | Video/audio/books expose MIME-aware external-open intents |
| Monitor a series: download new episodes automatically | ✅ | ➖ | Upstream feature: storage limit, optional delete after watching (off by default) |
| Downloads manager UI (per-item / per-section delete, storage usage) | ✅ | ➖ | `DownloadsScreen` |
| Boot directly to Downloads when launched offline | ✅ | ➖ | |

## Library, browse & discovery

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Media modes from server libraries | ✅ | ✅ | Phone reaches Video/Audio/Reading through Libraries; TV exposes Movies/TV/Music/Audiobooks as top tabs and excludes Reading |
| Home: Continue Watching, Recently Added/Released, recommendations | ✅ | ✅ | Server-defined sections |
| Library browse: genre/rating filters, sort, infinite grid | ✅ | ✅ | |
| Collections (global + library-scoped) | ✅ | ✅ | |
| Item detail: movies, series → seasons → episodes, multi-version, cast/crew | ✅ | ✅ | |
| Person detail from cast/crew | ✅ | ✅ | Long IDs supported; filmography rows filter per platform |
| Search (scoped by media type, debounced, paginated) | ✅ | ✅ | |
| Release calendar | ✅ | ✅ | Top-level mobile tab and TV top-menu tab |
| Live home refresh (events websocket) | ✅ | ✅ | `HomeRealtimeCoordinator`: user_state/catalog channels, 2s debounce; TV also refreshes on resume |
| System "Watch Next" row integration | ➖ | ✅ | `WatchNextRepository` (tvprovider) |
| Requests | ✅ | ✅ | Server-gated by `requests_enabled`, re-checked when the app returns to the foreground and when the server refuses a requests call as off (open Requests screens close once it answers off, never on a failed check); phone: profile menu + search; TV: profile menu + search; "Notify me when available" on titles someone else requested (when the server reports `follow_supported`); cancelling your own request after it was sent, with a confirmation, when the server runs the My Requests plugin (`ccoggle.myrequests` 0.2.0 or newer); request administration stays in web admin |

## Live TV

Grainwave ships no channels, playlists, or streams. Live TV comes from a self-hosted gateway or from local M3U/XMLTV sources the user adds. Modules: `livetv-core`, `livetv-phone`, `livetv-tv`.

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| EPG guide with default genre colors | ✅ | ✅ | Free default palette (`DEFAULT_GUIDE_GENRE_COLORS`); customization is Pro |
| LIVE / NEW / PREMIERE / REPEAT badges, progress bars | ✅ | ✅ | |
| Reminder and recording markers in the guide | ✅ | ✅ | |
| Programme details sheet | ✅ | ➖ | Phone guide |
| Gateway recordings and reminders | ✅ | ✅ | TV has a reminders list |
| Record from the live player | ✅ | ✅ | Gateway channels only. Records to the programme's end, or for 30, 60 or 120 minutes without guide data; Stop and keep saves what is recorded so far when the gateway supports it |
| Extra time around a recording | ✅ | ✅ | Start early / End late defaults in Live TV settings and per recording, when the gateway advertises `dvr.padding`. The guide keeps the programme's own times |
| Play a recording still in progress | ✅ | ✅ | Starts at the beginning of the recording |
| Sports hub (scores, follows, alerts) | ✅ | ✅ | |
| Device Setup Transfer | ✅ | ✅ | Encrypted transfer code between devices; see `PRIVACY.md` |
| Cast a live channel | ✅ | ✅ | Phone sender, TV receiver |
| Pause live TV | ✅ | ✅ | Up to the length the gateway advertises (`live.pause`); jump 10 s, Go to live. Not on local sources, in multi-view, or while casting. On TV, OK pauses and opens a bar with Play/Pause selected, 10 s jumps, Go to live, Record, Audio and Subtitles; Left opens the mini guide, and the pause outlasts the screensaver but not Home or sleep. The bar also shows resolution, frame rate, bitrate (measured, whole stream) and formats. When a channel drops to a lighter version, Full quality in the TV pause bar or Picture menu brings it back |
| Live TV sleep timer | ✅ | ✅ | 15, 30, 45, 60 or 90 minutes, or End of programme (follows the guide and how far behind live you are). Warns one minute before, with Keep watching. Also stops picture-in-picture, multi-view and a paused channel. Not for recordings or while the phone is casting |
| Audio track, subtitle/caption, and picture shape (aspect/zoom) choice in live playback | ✅ | ✅ | `LiveAspectMode` for picture shape |
| Per-source EPG time offset | ✅ | ✅ | `epgOffsetMinutes` per source |
| Local M3U/XMLTV sources with channel numbers and manual order | ✅ | ✅ | User-added sources only; the app ships none |
| Hide channels and channel groups, protected by an app-wide Live TV PIN | ✅ | ✅ | PIN guards the management screens |
| Hidden from restricted profiles (child profiles or any parental limit) | ✅ | ✅ | Covers the gateway and local sources, links, reminders, and casting. This is an app rule: the gateway knows accounts, not profiles, so another client signed in to the same account is not blocked |

## Grainwave Pro

Grainwave Pro is the optional paid tier in the Play (`play`) build, sold through Google Play Billing as `pro_yearly` (yearly subscription with a 7-day free trial) or `pro_lifetime` (lifetime one-time purchase); either unlocks Pro. Prices come from Play Console. One Play listing covers phone and TV, so one purchase on a Google account unlocks Pro on both. The GitHub (`foss`) build has no billing and unlocks everything. Pro checks go through `Entitlements` in `livetv-core` (`app.grainwave.livetv.pro`); billing code lives in `:pro-billing` and is only on the `play` classpath.

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Multi-view (2–4 tiles, 1-large-3-small layout for four tiles, followed-teams preset). On TV, hold OK on a channel in the player's channel list to reach "Add to multi-view" | ➖ | ✅ | `ProFeature.MULTI_VIEW` |
| Live frame-rate matching | ➖ | ✅ | `ProFeature.FRAME_RATE_MATCHING` |
| Multiple favorites lists and custom groups | ✅ | ✅ | `ProFeature.MULTIPLE_FAVORITES` |
| Remote shortcuts | ➖ | ✅ | `ProFeature.REMOTE_SHORTCUTS` |
| Guide customization (palette, style, density, themes, accent, genre filters, sports-only, highlight rules) | ✅ | ✅ | `ProFeature.GUIDE_CUSTOMIZATION` |
| Full encrypted backup and restore (file on phone, code on TV) | ✅ | ✅ | `ProFeature.BACKUP_RESTORE`; creating a backup needs Pro |

When Pro ends, data made with Pro features is kept read-only and is never deleted. Restoring a backup never needs Pro.

## Reading (ebooks)

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| EPUB reader | 🟡 | ➖ | Reflowable reader, still improving pagination |
| PDF reader | ✅ | ➖ | `PdfRenderer` |
| CBZ (comic) reader | ✅ | ➖ | |
| CBR reader | ➖ | ➖ | Original can be downloaded/opened externally; no in-app RAR renderer |
| TXT / Markdown reader | ✅ | ➖ | |
| FB2 / FBZ (FictionBook) reader | ✅ | ➖ | |
| MOBI / AZW / AZW3 | 🟡 | ➖ | In-app when the server converts to EPUB; otherwise original opens externally |
| Themes (light/dark/sepia), text size, margins | ✅ | ➖ | |
| Table of contents / sections | ✅ | ➖ | EPUB |
| Bookmarks (local + server sync) | ✅ | ➖ | |
| Reading progress tracking + server sync | ✅ | ➖ | |
| In-text search | 🚧 | ➖ | Planned |
| Highlights & notes | 🚧 | ➖ | Server model exists; UI planned (+ server generalization) |
| Font family / brightness controls | 🚧 | ➖ | Planned |

## Audio (audiobooks)

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Audiobook detail surface | ✅ | ✅ | TV has a dedicated tvOS-style audiobook hero/detail flow |
| Audiobook player (cover, metadata, chapters) | ✅ | ✅ | Shares the Media3 engine and shared audiobook ViewModel |
| Resume + periodic progress save | ✅ | ✅ | Progress flows through the shared user-state path |
| Playback speed | ✅ | ✅ | TV includes speed panel and default speed support |
| Sleep timer (minutes, end-of-chapter) | ✅ | ✅ | |
| Bookmarks | 🟡 | 🟡 | Local-only (no server endpoint yet) |
| Direct-play of cover-art audiobooks (no needless transcode) | ✅ | ✅ | Advertises still-image codecs |
| Chapter navigation (prev/next), current-chapter UI | ✅ | ✅ | |
| Skip-silence / volume boost, Android Auto, widget | 🚧 | ➖ | Planned |

## Profiles, personalization & engagement

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Household profiles (multiple per account) | ✅ | ✅ | `ProfileRepository` |
| Profile menu: Switch Profile, or Add Profile while the account has one profile | ✅ | ✅ | The row follows the open account's profile count and its profile limit (`max_profiles`): no row when it has one profile and the limit is one. Change Account is always there; on TV the profile row and Change Account sit together between Settings and Sign Out, as on the phone. Shared `profileMenuRow` |
| PIN-protected & child profiles, content-rating limits | ✅ | ✅ | |
| Profile Selection at launch (Automatic, Every Time, After 1 Hour, After 12 Hours) | ✅ | ✅ | Phone: Settings → Preferences; TV: Settings → General. Device-local; shared rules in `android-shared/.../profiles/`. When it asks and several accounts are saved on the device, Change Account shows in place of Who's Watching, with no profile open. TV also hides Watch Next |
| Per-profile language / subtitle / playback prefs | ✅ | ✅ | |
| Library access restrictions per profile | ✅ | ✅ | |
| Favorites & watchlist | ✅ | ✅ | TV: from Settings |
| Ratings | ✅ | ✅ | |
| Watch history | ✅ | ✅ | |
| Content requests (browse/search TMDB, status tracking) | ✅ | ✅ | Four-step status track, My Requests, notify me when someone else's request becomes available; see Requests above |
| Release calendar | ✅ | ✅ | |
| Notifications inbox (paginated, realtime updates, mark-read) | ✅ | ✅ | REST + WebSocket |

## Servers, accounts & admin

| Feature | Phone | TV | Notes |
|---|:---:|:---:|---|
| Multiple Silo servers + switching (encrypted per-server tokens) | ✅ | ✅ | `ServerRegistry` |
| First-time server setup (admin creation) | ✅ | ➖ | TV signs in to already-set-up servers |
| Username/password login | ✅ | ✅ | |
| QR / device pairing sign-in | 🟡 | ✅ | TV displays code; phone approves device logins |
| Single-flight token refresh (REST + media streams) | ✅ | ✅ | Auth plugin + `MediaAuthInterceptor` |
| Settings (account, appearance, playback, subtitles, notifications) | ✅ | ✅ | Effective-settings cascade synced to server |
| Admin screens | 🚧 | 🚧 | Not currently accessible in either Android app |
| Manage video metadata | ✅ | ➖ | On phones, foldables and tablets, open More on a detail page or hold a movie, series, season or episode. Administrators on their primary profile and accounts with effective `metadata_curation` permission can edit, refresh and translate when configured. Fix Match applies to movies and series. |
| Choose Artwork | ✅ | ➖ | Administrators on their primary profile can select or upload artwork. Episode stills require server support. |

Reset to Provider uses the v2 metadata refresh job with `mode=reset` and the current library when known. The server offers no separate artwork reset. The editor uses `countries` for the countries list and preserves the server’s tags lock. The v2 metadata patch has no separate `tags` member.

---

## Platform summary

**Phone** is the full-featured client for playback, downloads/offline, the ebook reader, the audiobook player, the release calendar, profiles, search, and library browsing.

**TV** is a 10-foot, D-pad client focused on browsing and playback, including audiobooks, calendar, the subtitle suite, person detail, and system Watch Next integration. It intentionally omits ebooks/reading and downloads management.

**Not currently exposed on either Android surface:** the admin stats dashboard, full admin management (users/sessions/logs/scans), and request moderation (approve, decline, retry), which stays in web admin. Watch Party is on by default in debug and release builds under Settings → General → Features → Watch Party.

Both apps share the same networking, auth, repositories, most ViewModels, and the entire Media3 playback/capability stack.
