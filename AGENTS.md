# Silo Android

Phone code lives in `androidApp/`, TV in `androidTvApp/`, shared Kotlin in
`shared/` and Android playback and UI in `android-shared/`. Keep unrelated
fixes separate. See `docs/playback/` for playback decisions.

## Current Product Exposure

- Reading and ebooks are phone only. Phone navigation includes Home,
  Libraries, For You, Calendar and Downloads when the profile has downloads.
  Video, Audio and Reading are library modes.
- TV keeps search on the left, then Home, the available media tabs, For You
  with Watchlist and Favorites, Calendar and the profile avatar on the right.
- When `requests_enabled` is set, expose Requests in search and the profile
  menu on both devices. Allow requesting, canceling one's own requests
  (one already sent only through the `ccoggle.myrequests` server plugin) and
  checking status. Administration and moderation stay on the web. Keep
  pairing. Adding STATS, other admin tools or login session management
  requires a product decision.
- Expose Watch Party under Settings → General → Features → Watch Party on both
  apps, including detail actions and phone invitations. Enabled by default across
  debug and release builds. Require server room and playback capabilities. See
  [qualification](docs/watch-party-implementation-plan.md).

## Grainwave Pro

Grainwave Pro is the optional paid tier in the Play build. The shipped Pro features are multi-view (`ProFeature.MULTI_VIEW`), live frame-rate matching on Android TV (`ProFeature.FRAME_RATE_MATCHING`), multiple favorites lists and custom groups (`ProFeature.MULTIPLE_FAVORITES`), remote shortcuts on Android TV (`ProFeature.REMOTE_SHORTCUTS`), guide customization (`ProFeature.GUIDE_CUSTOMIZATION`), and backup/restore (`ProFeature.BACKUP_RESTORE`). Every `ProFeature` entry is shipped; a new one starts as `shipped = false` and stays so until it ships. A new Pro feature must ship before it is sold as available.

- Every Pro check goes through `Entitlements` (`app.grainwave.livetv.pro` in `:livetv-core`). Feature code never calls billing directly and never checks the build flavor.
- Both apps have two `store` flavors. `play` is the Google Play build: Play Billing, entitlement checked client-side from the Google account's purchases, purchase options `pro_yearly` (yearly subscription with a 7-day free trial) and `pro_lifetime` (lifetime one-time purchase), either of which unlocks Pro. Prices come from Play Console; do not hardcode them. `foss` is the GitHub/sideload build: everything is unlocked, there is no billing dependency, and it shows the "Support development" link. That support link exists only in `foss`; the `play` build must never link or steer to payment outside Play Billing.
- Billing code lives in `:pro-billing` and is only on the `play` classpath.
- Pro is client-side only: no obfuscation, no accounts, and no entitlement server. One Play listing covers phone and TV, so one purchase on a Google account unlocks both, and Pro follows the Google account. All code, including Pro, is AGPL-3.0-or-later in the public repo; anyone may rebuild the `foss` build without the paywall.

## Build and test

For bug fixes, proceed without asking to open an issue. Link an existing
report when relevant. Apply submission rules to the pull request author.
Check [coordination requirements](CONTRIBUTING.md#before-you-start) for
shared contracts and large refactors.

- `./gradlew :androidApp:assemblePlayDebug` builds the Android phone APK (Play flavor).
- `./gradlew :androidApp:assembleFossDebug` builds the Android phone APK (GitHub/sideload flavor).
- `./gradlew :androidTvApp:assemblePlayDebug` builds the Android TV APK (Play flavor).
- `./gradlew :androidTvApp:assembleFossDebug` builds the Android TV APK (GitHub/sideload flavor).
- `./gradlew :androidApp:installPlayDebug` installs the Play phone app on a connected emulator or device.
- `./gradlew :androidTvApp:installPlayDebug` installs the Play TV app on a connected emulator or device.
- `./gradlew test` runs available Kotlin/JUnit tests.

Run heavy builds and test suites via `remote-pytest route -- ./gradlew ...` from the repo root; it picks the build host and prints why. Use a running Silo server for realistic playback, sign-in and browsing checks. Run the [PR gate](CONTRIBUTING.md#validate-your-change) before submission. See `docs/releasing.md` for release builds.

## Coding Style & Naming Conventions

Use Kotlin 2.4.21, Java 21 targets, and Compose idioms. The Silo package root is `org.siloserver.silo`. Both the phone and TV apps share a single `applicationId`, `us.beaconops.grainwave`, so they publish as one Google Play listing (Play routes each build by manifest feature filtering — the phone build requires `android.hardware.touchscreen`; the TV build requires `android.software.leanback`). The Gradle `namespace` stays distinct per module (`org.siloserver.silo.android`, `org.siloserver.silo.tv`) so generated `R`/`BuildConfig` classes don't collide. The two artifacts use distinct versionCodes (`base*2` for phone, `base*2+1` for TV), so each release bumps both by 2 with no reuse. `scripts/release-version.py` derives the base from the store version and a repository-wide build number (`base = 100_000_000 + (major*10000 + minor*100 + patch)*1000 + build`), so a version ships as many tester builds as it needs before its store release. See `docs/releasing.md`. This repo is on the full Silo namespace cut, so do not add legacy package IDs, legacy storage names, or old-brand symbols. Kotlin classes and composables use `PascalCase`; functions and properties use `camelCase`.

Reserve new tests for critical shared logic unless requested. Kotlin and
JUnit tests live under `android-shared/src/androidUnitTest`.

Keep local SDK overrides, signing material, logs, generated builds,
tool state and media fixtures out of git.

## Cross-client parity

For behavior users notice, check Apple, Android, Roku and Web. Record gaps
[in the PR](CONTRIBUTING.md#cross-client-parity).
Before changing a visible surface, check [device coverage](CONTRIBUTING.md#show-visible-changes)
so you can capture the original behavior.

## Pull requests

For an authorized PR, follow [submission](CONTRIBUTING.md#open-the-pull-request)
and the [template](.github/PULL_REQUEST_TEMPLATE.md), including AI disclosure.
Keep private data and PR media out of git.
