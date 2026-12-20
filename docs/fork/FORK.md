# Grainwave Fork Guide

Grainwave is a fork of `Silo-Server/silo-android` (`upstream`), hosted at `ccoggle-ui/grainwave` (`origin`). It adds Live TV, an EPG guide, and sports game indexing, connecting to a separate self-hosted gateway (`grainwave-gateway`) while keeping upstream VOD, auth, and playback intact so upstream changes can merge cleanly.

## License and Brand Rules

- **License:** `AGPL-3.0-or-later`, matching `Silo-Server/silo-android`. All fork additions stay under `AGPL-3.0-or-later` with upstream attribution preserved. The ASP.NET Core Live TV gateway was split into its own repository (<https://github.com/ccoggle-ui/grainwave-gateway>) as an independent `AGPL-3.0-or-later` HTTP service (AGPL boundary between client and gateway).
- **Product identity:** The app name is **Grainwave** and the Android `applicationId` is `us.beaconops.grainwave` for both phone and TV builds. Both builds keep upstream's distinct `versionCode` split (`base * 2` for phone, `base * 2 + 1` for TV).
- **Removed brand assets:** Upstream Silo wordmarks, launcher icons, TV banner, splash media, and user-facing product strings are removed or replaced with Grainwave assets.
- **Preserved upstream identifiers:** Kotlin package roots (`org.siloserver.silo`), Gradle `namespace` values, the OIDC callback scheme (`org.siloserver.silo`), and `silo://` app links stay unchanged so server auth, deep links, and source compatibility do not break. See [identity-audit.md](identity-audit.md).

## Module Map

| Module / Directory | Owner | Purpose |
|--------------------|-------|---------|
| `:livetv-core` | Fork | Shared Live TV models, gateway API client, repositories, EPG/game index, and Koin DI (`LiveTvCoreModule`). Direct sources are M3U playlists with optional XMLTV guides. |
| `:livetv-tv` | Fork | Android TV Live TV guide, channel, and sports screens plus TV navigation hooks. |
| `:livetv-phone` | Fork | Android phone and tablet Live TV guide, channel, and sports screens plus mobile navigation hooks. |
| `grainwave-gateway` (external repo) | Fork | Separate ASP.NET Core Live TV gateway (<https://github.com/ccoggle-ui/grainwave-gateway>) bridging Dispatcharr, Teamarr, and Silo auth/preferences. |
| `scripts/qa/` | Fork | QA gate and journey scripts for the Live TV work (`gate*-livetv-*.ps1`, `livetv-tv-uitests.ps1`, `guide-jank.ps1`, `public-stream-check.ps1`). |
| `:shared`, `:android-shared`, `:androidApp`, `:androidTvApp`, `:libass-bridge`, `:baselineprofile`, `:baselineprofile-tv` | Upstream | Core client modules from `Silo-Server/silo-android`. Modified only at marked seams. |

## Seam Rules and Conflict Hot Spots

An upstream file may change only at lines marked `// GRAINWAVE-SEAM: <reason>`, with at most 15 changed lines per seam. The cap is per seam, not per file. Exceptions are listed under [Line-cap exceptions](#line-cap-exceptions).

Upstream moves quickly (133 commits in 30 days). The highest-churn navigation and shell files are:

- `TvMainShell.kt`
- `AppNavigation.kt`
- `TvAppNavigation.kt`
- `BottomNavBar.kt`
- `TvTopMenuBar.kt`
- `Routes.kt`

Keep seams in those files as small and isolated as possible, and always record new or changed seams in the table below.

## Seam Table

> Checked 2026-12-06 with `rg -l GRAINWAVE-SEAM`, excluding `docs/`, `livetv-*/`, and local scratch/tool directories. Every upstream file that carries a marker has a row below. Add a row for each new seam.

| File | Marker | Reason |
|------|--------|--------|
| `androidApp/build.gradle.kts` | `// GRAINWAVE-SEAM: fork application id; the namespace above stays upstream.` | Set phone `applicationId` to `us.beaconops.grainwave`. |
| `androidTvApp/build.gradle.kts` | `// GRAINWAVE-SEAM: fork application id; the namespace above stays upstream.` | Set TV `applicationId` to `us.beaconops.grainwave`. |
| `baselineprofile/src/main/kotlin/org/siloserver/silo/baselineprofile/BaselineProfileGenerator.kt` | `// GRAINWAVE-SEAM: the generator records the fork's application id, not upstream's.` | Target `us.beaconops.grainwave` during baseline profile collection. |
| `baselineprofile-tv/src/main/kotlin/org/siloserver/silo/baselineprofile/tv/TvBaselineProfileGenerator.kt` | `// GRAINWAVE-SEAM: the generator records the fork's application id, not upstream's.` | Target `us.beaconops.grainwave` during TV baseline profile collection. |
| `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/diagnostics/DiagnosticsModule.kt` | `// GRAINWAVE-SEAM: the diagnostics installation id follows the installed application id.` | Pass `androidContext().packageName` to `HostedDiagnosticsInstallationManager`. |
| `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/diagnostics/HostedDiagnostics.kt` | `// GRAINWAVE-SEAM: required from the caller so no built-in Silo package id can leak here.` | Require `appId` parameter instead of defaulting to upstream package id. |
| `android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/diagnostics/DiagnosticsUploaderTest.kt` | `// GRAINWAVE-SEAM: explicit app id after the fork identity change.` | Supply `appId = "test.app"` for updated `HostedDiagnosticsInstallationManager` constructor. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/components/MainAppTopBar.kt` | `// GRAINWAVE-SEAM: Replace Silo wordmark with Grainwave lockup` | Swap top-bar wordmark drawable and aspect ratio (`202:48`) to Grainwave. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/components/marquee/MarqueeStage.kt` | `// GRAINWAVE-SEAM: Grainwave wordmark width and drawable` | Swap phone marquee wordmark drawable and width to Grainwave. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/auth/AuthComponents.kt` | `// GRAINWAVE-SEAM: Replace Silo wordmark with Grainwave lockup` | Swap auth screen wordmark and localized `app_name` to Grainwave. |
| `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/ui/settings/TheatreGlassTokens.kt` | `// GRAINWAVE-SEAM: Grainwave privacy policy and source repository URLs; not upstream Silo's.` | Point `SettingsAcknowledgements.PRIVACY_POLICY_URL` and `SOURCE_CODE_URL` (used by phone `SettingsPages.kt` and TV `TvDiagnosticsSettingsPane.kt`) at Grainwave's `PRIVACY.md` and repository. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/SettingsPages.kt` | `// GRAINWAVE-SEAM: Grainwave attribution footer and repository links` and `// GRAINWAVE-SEAM: legal notices` | Show Grainwave attribution footer, upstream repository link, and Legal Notices row/dialog in upstream's moved phone Support & About pane. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/diagnostics/TvDiagnosticsSettingsPane.kt` | `// GRAINWAVE-SEAM: in-app AGPL, no-warranty, and third-party notices`, `// GRAINWAVE-SEAM: Grainwave upstream link`, `// GRAINWAVE-SEAM: Grainwave attribution footer`, `// GRAINWAVE-SEAM: legal notices`, and `// GRAINWAVE-SEAM: reveal moved to Legal Notices, now the last focusable row` | Show Legal Notices row/dialog, upstream repository link, and Grainwave attribution footer in upstream's moved TV Support & About pane. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/SettingsScreen.kt` | `// GRAINWAVE-SEAM: Grainwave privacy policy; this app's policy, not upstream Silo's.` | Point `GRAINWAVE_PRIVACY_POLICY_URL` at `SettingsAcknowledgements.PRIVACY_POLICY_URL` (now Grainwave's `PRIVACY.md`). Attribution/legal rows moved to `SettingsPages.kt` in the 2026-12-20 upstream sync. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/diagnostics/TvDiagnosticsComponents.kt` | `// GRAINWAVE-SEAM: Grainwave privacy policy; this app's policy, not upstream Silo's.` | Point `PRIVACY_POLICY_URL` (About row, diagnostics footer, and QR dialog) at this repo's `PRIVACY.md`. |
| `androidApp/src/androidUnitTest/kotlin/org/siloserver/silo/android/push/PushMessageHandlerTest.kt` | `// GRAINWAVE-SEAM: Rebranded generic notification title` | Assert `"Grainwave notification"` fallback title. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvTopMenuBar.kt` | `// GRAINWAVE-SEAM: Replace Silo wordmark with Grainwave lockup` | Swap TV top-bar wordmark drawable and aspect ratio (`202:48`) to Grainwave. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/TvSettingsScreen.kt` | `// GRAINWAVE-SEAM: live tv` and `// GRAINWAVE-SEAM: pro` | Add Live TV and Grainwave Pro rows/dialogs in the General pane. Attribution/legal rows moved to `TvDiagnosticsSettingsPane.kt` in the 2026-12-20 upstream sync. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/servers/TvChangeAccountScreen.kt` | `// GRAINWAVE-SEAM: Replace Silo wordmark with Grainwave lockup` | Swap TV account switcher wordmark and aspect ratio to Grainwave. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/components/marquee/TvMarqueeSetupSteps.kt` | `// GRAINWAVE-SEAM: Use Grainwave monogram mark` | Use Grainwave charcoal icon background and monogram mark in TV setup steps. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/components/marquee/TvMarquee.kt` | `// GRAINWAVE-SEAM: Replace Silo wordmark with Grainwave lockup` | Swap TV marquee wordmark drawable and aspect ratio to Grainwave. |
| `androidTvApp/src/androidUnitTest/kotlin/org/siloserver/silo/tv/ui/theme/TvLauncherIconAssetsTest.kt` | `// GRAINWAVE-SEAM: Replaced deleted Silo PNG tests with Grainwave vector & Fire TV crop assertions` | Updated test assertions for Grainwave vector assets (exceeds 15-line cap because 3 upstream tests read deleted Silo PNGs). |
| `shared/src/commonTest/kotlin/org/siloserver/silo/model/subtitles/SubtitleSyncStateTest.kt` | `// GRAINWAVE-SEAM: Rebranded product label` | Assert Grainwave copy in subtitle sync error test. |
| `gradle/verification-metadata.xml` | `<!-- GRAINWAVE-SEAM: Windows build host; aapt2 windows jar checksum -->` | Add the `aapt2-8.10.1-12782657-windows.jar` checksum so dependency verification passes on a Windows host; upstream ships only the Linux and macOS entries. |
| `gradle/verification-metadata.xml` | `<!-- GRAINWAVE-SEAM: checksums for the :livetv-* modules' resolved dependency versions -->` | Add the missing `androidx.core`, `androidx.lifecycle`, `androidx.savedstate`, `androidx.concurrent` and `kotlinx-coroutines-bom` checksums that the `:livetv-core`/`:livetv-phone` configurations resolve but upstream never verified - 21 artifacts in the first backfill, plus the `androidx.lifecycle:lifecycle-process:2.9.0` and `lifecycle-service:2.9.0` `.aar` entries in the follow-up round; each `sha256` was computed locally and matched against the repository's published `.sha256`/`.sha1` (exceeds the 15-line cap under the metadata exception. As of 2026-12-06 the fork changes 2,515 lines in this file, 2,508 added and 7 deleted. The earlier count of 107 was stale). |
| `settings.gradle.kts` | `// GRAINWAVE-SEAM: Live TV modules; upstream has no live TV and never includes these.` | `include(":livetv-core", ":livetv-tv", ":livetv-phone")`. |
| `androidApp/build.gradle.kts` | `// GRAINWAVE-SEAM: Live TV data layer plus the Material 3 live UI.` | Add `project(":livetv-core")` and `project(":livetv-phone")` to the phone app. |
| `androidTvApp/build.gradle.kts` | `// GRAINWAVE-SEAM: Live TV data layer plus the 10-foot live UI.` | Add `project(":livetv-core")` and `project(":livetv-tv")` to the TV app. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/SiloApplication.kt` | `// GRAINWAVE-SEAM: register the Live TV module; the rest of this list stays upstream.` and `// GRAINWAVE-SEAM: live tv` | Register `liveTvCoreModule` in `startKoin`, then resolve and start `ReminderService` after `WorkManager.initialize` so reminder sync runs from app start (`start()` is idempotent). |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/SiloTvApplication.kt` | `// GRAINWAVE-SEAM: register the Live TV modules; the rest of this list stays upstream.` and `// GRAINWAVE-SEAM: live tv` | Register `liveTvCoreModule` and `liveTvTvModule` in `startKoin`, then resolve and start `ReminderService` after `WorkManager.initialize`. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/navigation/Routes.kt` | `// GRAINWAVE-SEAM: live tv` | Add `data object LiveTv : Route("live_tv")`. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/navigation/BottomNavBar.kt` | `// GRAINWAVE-SEAM: live tv` | Add `Tab.LiveTv` (icon `Icons.Outlined/Filled.LiveTv`, label from `:livetv-phone`'s `livetv_nav_title`) and its two icon imports. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/navigation/MobileMediaTabs.kt` | `// GRAINWAVE-SEAM: live tv` | `visibleMobileTabs(liveTvEnabled: Boolean = false)` adds `Tab.LiveTv` right after Home only while Live TV is enabled; every existing call site and `MobileMediaTabsTest` keeps the default. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/navigation/AppNavigation.kt` | `// GRAINWAVE-SEAM: live tv` | `composable(Route.LiveTv.route)` renders `app.grainwave.livetv.phone.LiveTvPhoneRoot()`. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/MainScreen.kt` | `// GRAINWAVE-SEAM: live tv` | Read `rememberLiveTvEnabled()`, pass it to `visibleMobileTabs`, and add the `Tab.LiveTv` branch the exhaustive `when (currentTab)` needs. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/SettingsScreen.kt` | `// GRAINWAVE-SEAM: live tv` | Add the Live TV settings row (status value from the phone module) and open `LiveTvSettingsScreen` as a full-screen dialog. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/MainActivity.kt` | `// GRAINWAVE-SEAM: live tv` | Map `grainwave://livetv/tune/{channelId}` onto `Route.LiveTv` in the external-route chain; the Live TV root reads the channel id itself. |
| `androidApp/src/androidMain/AndroidManifest.xml` | `<!-- GRAINWAVE-SEAM: live tv -->` | `grainwave://livetv/tune/{channelId}` VIEW intent filter on `MainActivity`. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvRootDestination.kt` | `// GRAINWAVE-SEAM: live tv` | Add `TvRootDestination.LiveTv`. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvMediaDestinations.kt` | `// GRAINWAVE-SEAM: live tv` | `visibleTvRoots(liveTvEnabled: Boolean = false)` adds `LiveTv` right after Home only while enabled; `TvMediaDestinationsTest` keeps the default and its ordering. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/navigation/TvRoute.kt` | `// GRAINWAVE-SEAM: live tv` | Add `TvMainRoute.LiveTv` (`main/livetv`). The removed-route alias lists are untouched. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvMainShell.kt` | `// GRAINWAVE-SEAM: live tv` | Read `rememberLiveTvEnabled()`, pass it to `visibleTvRoots`, map `main/livetv` to/from `TvRootDestination.LiveTv`, register the `shellComposable` that renders `LiveTvTvRoot()`, and open Live TV when a tune link arrives. While a Live TV screen other than the guide is on screen (player, search, settings) or the guide's channel-order editor is open, the shell also steps aside for Back, because registration order does not decide the winner here: `LiveTvBackOwnership.screenOwnsBack` (a `:livetv-tv` snapshot state) disables the shell `BackHandler` via `latestShellHandlesBack`, and the pre-API-36 key fallback hands the Back key to the back dispatcher instead of routing it, where that screen's `LiveTvBackHandler` callback owns it. Cumulative for this file: 22 changed lines (18 added, 4 deleted) as of 2026-12-06, over the 15-line cap because of the five Live TV seams. The `LiveTvTvRoot(...)` shellComposable line also passes `TvTopMenuLayout.contentTopInset` so the guide and search start under the top bar (same seam, one line). |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvTopMenuBar.kt` | `// GRAINWAVE-SEAM: live tv` | Give the Live TV tab its focus target, focus requester and tab chrome in the top menu bar (the bar renders whatever `visibleTvRoots` returns). Cumulative for this file: 25 changed lines (21 added, 4 deleted) as of 2026-12-06, over the 15-line cap under the TV shell exception. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/TvSettingsScreen.kt` | `// GRAINWAVE-SEAM: live tv` | Add the Live TV row to the General pane and open `LiveTvSettingsScreen` as a full-screen dialog. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/MainTvActivity.kt` | `// GRAINWAVE-SEAM: live tv` | Offer `grainwave://livetv/tune/{channelId}` to `LiveTvLaunch` in `handleIntent`; the nested graph cannot be reached from the root NavHost. |
| `androidTvApp/src/androidMain/AndroidManifest.xml` | `<!-- GRAINWAVE-SEAM: live tv -->` | `grainwave://livetv/tune/{channelId}` VIEW intent filter on `MainTvActivity`. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/SiloApplication.kt` | `// GRAINWAVE-SEAM: live tv` | Resolve `GatewayLocator` once at start, right after `ReminderService`. Its `init` collectors are what start gateway discovery and nothing else in the graph resolves it, so without this line availability stays `Unknown` and the Live TV tab never appears. Guarded with `runCatching`, so a Live TV failure cannot reach upstream startup. Also resolve `SourceRefreshScheduler` and call `enqueuePeriodic()` once at start, right after the `GatewayLocator` line (same guarded seam), so the 24-hour periodic source refresh is scheduled. Cumulative for this file: 1 changed line (1 added, 0 deleted) in the working tree vs HEAD as of 2026-12-09 (`git diff --numstat HEAD`). |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/SiloTvApplication.kt` | `// GRAINWAVE-SEAM: live tv` | Resolve `GatewayLocator` once at start, right after `ReminderService`. Its `init` collectors are what start gateway discovery and nothing else in the graph resolves it, so without this line availability stays `Unknown` (Settings shows `Checking`) and the Live TV tab plus the DEBUG tune button never appear. Guarded with `runCatching`, so a Live TV failure cannot reach upstream startup. Also resolve `SourceRefreshScheduler` and call `enqueuePeriodic()` once at start, right after the `GatewayLocator` line (same guarded seam), so the 24-hour periodic source refresh is scheduled. Cumulative for this file: 1 changed line (1 added, 0 deleted) in the working tree vs HEAD as of 2026-12-09 (`git diff --numstat HEAD`). |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvMainShell.kt` | `// GRAINWAVE-SEAM: reminder banner` | Place `LiveReminderBannerHost()` as the last child of the shell's root `Box`, so the "Starting now" reminder banner draws over every Silo screen on TV (Watch tunes the channel through `LiveTvLaunch`). The host does nothing unless Live TV is enabled, and `LiveTvTvRoot` carries a second host that yields to whichever is composed first. One added line; cumulative for this file is now 22 changed lines (over the 15-line cap, same reason as the `live tv` row above). |
| `androidApp/src/androidMain/AndroidManifest.xml`, `androidTvApp/src/androidMain/AndroidManifest.xml` | `<!-- GRAINWAVE-SEAM: exclude direct-source credentials from backup -->` | Both app manifests + res/xml backup rules (`data_extraction_rules.xml`, `backup_rules.xml`); credentials and `livetv.db` excluded from cloud backup and device transfer. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/SettingsScreen.kt` | `// GRAINWAVE-SEAM: pro` | Grainwave Pro row: `showProScreen` state (1 line), `Entitlements` and `isPro` (3), the status label and `matchesPro` search terms (8), the Pro section item (14), and the `ProScreen` dialog (3). Every seam is within the 15-line cap; 29 changed lines across the five seams, measured 2026-12-14 against `main` at `e0ca1c21`. Two changed lines carry no marker: the `Icons.Filled.Star` import and `matchesPro` added to the existing `showDiagnostics \|\| ...` visibility condition. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/TvSettingsScreen.kt` | `// GRAINWAVE-SEAM: pro` | Grainwave Pro row in the General pane: `showProScreen`, `Entitlements` and `isPro` (3 lines, each marked), the Pro `SettingsGroup` item (12), and the `ProScreen` dialog (3). Every seam is within the 15-line cap; 18 added lines, measured 2026-12-14 against `main` at `e0ca1c21`. |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/navigation/TvAppNavigation.kt`, `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/di/AndroidModule.kt` | `// GRAINWAVE-SEAM: live tv cast` | Refuse a cast launch for a channel the user has hidden. TV: inject `HiddenChannelGate` (1 line) and reject the launch through `TvLiveCastPolicy.hiddenChannelError` inside the existing cast-launch seam (4 lines). Phone: pass `hiddenGate` to `AndroidLiveCastUi` (1 line). |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/cast/SiloCastPhonePolicy.kt` | `// GRAINWAVE-SEAM: live tv cast` | Import `SiloCastLiveLaunchRequest` and add nullable `liveRequest: SiloCastLiveLaunchRequest? = null` on `SiloCastPendingReplace` (2 lines) so live cast replace prompts carry the channel request and consent. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/cast/SiloCastRemoteScreen.kt` | `// GRAINWAVE-SEAM: live tv cast` | Ignore `state.pendingReplace` entries with `liveRequest != null` for both the replace dialog and the battery-prompt guard (3 lines) so live cast replace prompts never surface out of context on the VOD remote. |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/cast/SiloCastController.kt` | `// GRAINWAVE-SEAM: live tv cast` | Add `SiloCastLiveLaunchPolicy`, `launchLiveChannel` (with `expectedServerId` guard and `startFromBeginning = false` on the synthetic replace-prompt request), the `confirmReplace` live branch, `rememberOnConnect` on `ensureConnected`, and `awaitNegotiatedVersion` / `serverId`-based `prepareRemoteIdentity` (plus `isActive` and `SiloCastLiveLaunchRequest` imports). `launchLiveChannel` exceeds the 15-line cap; see Line-cap exceptions below. |
| `androidApp/src/androidUnitTest/kotlin/org/siloserver/silo/android/cast/SiloCastPhonePolicyTest.kt` | `// GRAINWAVE-SEAM: live tv cast` | Verify `SiloCastPendingReplace.liveRequest` defaults to `null` and is preserved alongside `consent` when copied for a live cast replace prompt. |
| `.github/workflows/trusted-linux-ci.yml` | `# GRAINWAVE-SEAM: branded translation catalogs` | Run `python3 ./scripts/check-translations-grainwave` instead of upstream `check-translations`. The committed catalogs carry Grainwave-branded strings (the branding exemption below), so the fork-owned check allows only the element names in `docs/fork/branded-catalog-strings.txt` to differ from the pinned release and requires everything else to match a fresh install. |
| `.github/workflows/trusted-linux-ci.yml` | `# GRAINWAVE-SEAM: release bundle time budget` | Release readiness `timeout-minutes` raised from 45 to 100. With the Live TV modules, R8 takes about 27 minutes per app at `-Pandroid.r8.maxWorkers=1`, so building both bundles takes about 70 minutes on a hosted runner (measured on run 49537761996, 2026-12-15). `release.yml` sets no timeout and is unaffected. |

## Line-cap exceptions

The 15-line cap applies per seam. Branding resource rewrites (string catalogs and removed Silo drawables) and generated metadata are exempt from it.

The owner accepted the TV shell and verification-metadata exceptions earlier. The other entries below are listed for owner confirmation. Listing them here does not record approval. Counts are `git diff --numstat HEAD`, measured 2026-12-06; the work is uncommitted, so HEAD is upstream. Per-seam counts within a file were not measured.

| File | Changed lines | What the lines are | Status |
|------|---------------|--------------------|--------|
| `gradle/verification-metadata.xml` | 2,515 (2,508 added, 7 deleted) | Checksums for the fork's dependencies (see the seam rows above) | Metadata exception, owner-accepted |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvMainShell.kt` | 22 (18 added, 4 deleted) | Live TV shell seams and the reminder banner host | TV shell exception, owner-accepted |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvTopMenuBar.kt` | 25 (21 added, 4 deleted) | Live TV tab chrome and focus | TV shell exception, owner-accepted |
| `android-shared/src/androidMain/res/values*/strings_catalog.xml` (39 locale files) | 104 to 124 per file | Grainwave product strings replacing Silo branding. No seam marker. | Branding exemption, listed for owner confirmation |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/SettingsScreen.kt` | 23 (22 added, 1 deleted) | Live TV settings row and dialog (`live tv` markers at lines 114, 382, 430). Grainwave attribution footer and repository links (line 395). | Listed for owner confirmation |
| `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/TvSettingsScreen.kt` | 23 (21 added, 2 deleted) | Live TV row and dialog (lines 1043, 1148, 1205). Grainwave fallback label (646), version label (677), source and upstream links (2326) and attribution footer (2330). | Listed for owner confirmation |
| `gradle/libs.versions.toml` | 23 added | Version pins and library entries for the `:livetv-*` modules (Compose UI tooling, Material 3, test runner, plus `tink-android` 1.8.0 (version pin and library alias) and `kxml2` 2.3.0 (library alias) for `:livetv-core`, and `media3-datasource` (library alias) for `:livetv-tv` androidTest). No `GRAINWAVE-SEAM` marker and no seam row. | Listed for owner confirmation. It needs a marker or a seam row. |
| `androidTvApp/src/androidMain/res/drawable/silo_mark.xml` | 24 deleted | Silo mark removed for Grainwave branding | Branding exemption, listed for owner confirmation |
| `androidTvApp/src/androidMain/res/drawable/silo_wordmark.xml` | 50 deleted | Silo wordmark removed for Grainwave branding | Branding exemption, listed for owner confirmation |
| `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/cast/SiloCastController.kt` | 246 (241 added, 5 deleted) vs `MERGE_HEAD` | Live TV cast launch path (`launchLiveChannel`, ~195 lines) plus `SiloCastLiveLaunchPolicy` (14), `confirmReplace` live branch (14), `awaitNegotiatedVersion`/`prepareRemoteIdentity` serverId refactor, `rememberOnConnect`, and imports | Listed for owner confirmation |

`TvMediaDestinations.kt` (2), `TvRootDestination.kt` (3) and `TvRoute.kt` (1) are within the cap and need no exception.

## Upstream Merge Procedure

1. Run a dry sync check from a clean working tree:
   ```powershell
   pwsh -NoProfile -File scripts/upstream-sync.ps1
   ```
   The script fetches `upstream`, runs `git merge --no-commit --no-ff upstream/main`, prints each conflict (`SEAM:` or `UNEXPECTED:`) plus `conflicts: <n>`, and aborts the merge.

2. To perform the merge after reviewing the dry run:
   ```powershell
   git fetch upstream
   git merge --no-ff upstream/main
   ```
   Or run `pwsh -NoProfile -File scripts/upstream-sync.ps1 -Apply` to fetch and start the merge without aborting.

3. Resolve only seam conflicts. Investigate any `UNEXPECTED` conflict before committing.

4. Run the gate build and tests on the build host:
   ```powershell
   pwsh -NoProfile -File scripts/build-remote.ps1 -Variant debug -Tests app.grainwave.livetv.di.LiveTvCoreModuleTest
   ```

5. Commit the merge and tag the sync point:
   ```powershell
   git tag grainwave-sync-YYYYMMDD
   ```

## Known upstream issues

- **Opening a Continue Watching episode (phone).** Once, opening an episode from a Continue Watching card threw a `NullPointerException` at `ItemDetailViewModel.kt:1169` (`ItemDetailViewModel.loadEpisodes`, reached from `loadSeasons` in `loadDetail`): "Attempt to invoke interface method 'java.lang.Object java.util.Map.get(java.lang.Object)' on a null object reference".
- Intermittent: seen once on 2026-12-03 on the phone emulator (API 34); three later attempts through the same card were fine, and it is not reproducible on demand.
- Upstream code, not changed by the fork. Not filed upstream (the plan forbids issues against the Silo-Server repos); revisit at the next `scripts/upstream-sync.ps1` run.
