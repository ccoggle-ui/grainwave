# Android identity audit: `us.beaconops.grainwave`

Date: 2026-12-02
Scope: `androidApp`, `androidTvApp`, `baselineprofile*`, `shared`, `android-shared`, `fastlane`, `scripts`
Decision: the owner confirmed the application id **`us.beaconops.grainwave`** on 2026-12-02,
replacing the earlier proposed `app.grainwave`.

Scope: values derived from the Android application id, plus the baseline-profile package names that
must match it. Kotlin packages, Gradle namespaces and the Kotlin package root stay
`org.siloserver.silo`; this is a fork identity change, not a source rename.

Result: the phone and TV builds are configured to install as `us.beaconops.grainwave`. Both keep
distinct versionCodes (`base*2` and `base*2+1`) so they still publish as one Play listing. The FileProvider
and `androidx.startup` authorities already used `${applicationId}`, so they resolve to the new id
without a manifest edit. No literal `org.siloserver.silo.provider` or other hard-coded authority
remains in the repository. A device build is still required to prove the merged manifest (gate 9).

## Changed values

| File | Line | Old | New | Reason |
|------|------|-----|-----|--------|
| `androidApp/build.gradle.kts` | 207 | `applicationId = "org.siloserver.silo"` | `applicationId = "us.beaconops.grainwave"` | Phone install identity. Marked `// GRAINWAVE-SEAM` on the line above. |
| `androidTvApp/build.gradle.kts` | 186 | `applicationId = "org.siloserver.silo"` | `applicationId = "us.beaconops.grainwave"` | TV install identity; must equal the phone id to share one Play listing. Marked `// GRAINWAVE-SEAM`. |
| `baselineprofile/src/main/kotlin/org/siloserver/silo/baselineprofile/BaselineProfileGenerator.kt` | 46 | `PACKAGE_NAME = "org.siloserver.silo"` | `PACKAGE_NAME = "us.beaconops.grainwave"` | `BaselineProfileRule.collect(packageName)` launches the app under test; the old package no longer exists. Marked `// GRAINWAVE-SEAM`. |
| `baselineprofile-tv/src/main/kotlin/org/siloserver/silo/baselineprofile/tv/TvBaselineProfileGenerator.kt` | 43 | `PACKAGE_NAME = "org.siloserver.silo"` | `PACKAGE_NAME = "us.beaconops.grainwave"` | Same for the TV generator. Marked `// GRAINWAVE-SEAM`. |
| `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/diagnostics/DiagnosticsModule.kt` | 92-93 | `HostedDiagnosticsInstallationManager(get(), get(), get())` (constructor default `org.siloserver.silo`) | `HostedDiagnosticsInstallationManager(get(), get(), get(), appId = androidContext().packageName)` | Hosted diagnostics was registering the fork's installations under the stock Silo package. Now it follows the installed id. Marked `// GRAINWAVE-SEAM`. |
| `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/diagnostics/HostedDiagnostics.kt` | 162-163 | `private val appId: String = "org.siloserver.silo"` | `private val appId: String` (required, marked `// GRAINWAVE-SEAM`) | Removes the duplicated id so no caller can silently fall back to the old package. |
| `android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/diagnostics/DiagnosticsUploaderTest.kt` | 1023-1024 | constructor call with three arguments | `appId = "test.app"` (marked `// GRAINWAVE-SEAM`) | Compile fix for the required parameter; the test does not assert the app id. |

The `namespace` lines, source-set package declarations, `R`/`BuildConfig` imports, Koin modules and
the versionCode formula are unchanged, as task 3 requires.

## Derived values that needed no edit

| Value | Location | Resolves to | Why no edit |
|-------|----------|-------------|-------------|
| FileProvider authority | `androidApp/src/androidMain/AndroidManifest.xml:173` | `us.beaconops.grainwave.fileprovider` | Already `android:authorities="${applicationId}.fileprovider"`. |
| WorkManager startup authority | `androidApp/src/androidMain/AndroidManifest.xml:162`; `androidTvApp/src/androidMain/AndroidManifest.xml:138` | `us.beaconops.grainwave.androidx-startup` | Already `android:authorities="${applicationId}.androidx-startup"`. |
| Download share URI | `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/downloads/DownloadExternalOpen.kt:45` | `us.beaconops.grainwave.fileprovider` | Built as `"${context.packageName}.fileprovider"`. |
| App version for device metadata | `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/network/AndroidDeviceMetadataProvider.kt:84` | Version of `us.beaconops.grainwave` | Resolved through `context.packageName` / `PackageManager`. |
| Per-app language config | `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/i18n/AppLocales.kt:237-259` | `us.beaconops.grainwave` | Resolved with `context.packageName`. |
| App-private data, prefs, databases, downloads | Android runtime | `Android/data/us.beaconops.grainwave`, app-private storage | Derived by the platform from the application id. A fork install starts fresh; it does not upgrade the stock app in place. |
| Firebase / media-session / other library providers | merged manifest | `${applicationId}`-based | Supplied by the dependencies; the device build is the proof. |

## Authority collision check

- The two authorities this repository declares are `${applicationId}.fileprovider` (phone only) and
  `${applicationId}.androidx-startup` (both apps). After the change they are unique to
  `us.beaconops.grainwave`; the stock Silo app keeps `org.siloserver.silo.fileprovider` and
  `org.siloserver.silo.androidx-startup`, so the two packages coexist.
- `rg -n 'org\.siloserver\.silo\.provider|\.fileprovider"'` finds no literal old-id authority. The
  only FileProvider string outside the manifest is the `context.packageName` construction above.
- No `<queries><package android:name="org.siloserver.silo" />` entry exists in either manifest, so
  package visibility is unaffected.
- The final check is the merged manifest on a device: gate 9 installs both APKs over the stock app.
  A missed hard-coded authority would surface as `INSTALL_FAILED_CONFLICTING_PROVIDER` at install
  time, and `pm list packages | grep -E "grainwave|siloserver"` must list both packages.

## Remaining `org.siloserver.silo` hits in manifests and Gradle

Every remaining hit is deliberate. None is an application id or an id-derived authority.

| Location | Hits | Category | Why it stays |
|----------|------|----------|--------------|
| `androidApp/build.gradle.kts:203` | `namespace` | Gradle namespace | Kotlin/`R` namespace; task 3 forbids renaming it. |
| `androidTvApp/build.gradle.kts:176` | `namespace` | Gradle namespace | Same. |
| `shared/build.gradle.kts:43`, `android-shared/build.gradle.kts:136`, `libass-bridge/build.gradle.kts:6`, `baselineprofile/build.gradle.kts:22`, `baselineprofile-tv/build.gradle.kts:29` | `namespace` | Gradle namespace | Shared/library namespaces; unchanged. |
| `androidApp/.../AndroidManifest.xml:52` | `...android.cast.SiloCastOptionsProvider` | Class name | Cast framework reads the provider class by its Kotlin name. |
| `androidApp/.../AndroidManifest.xml:107` | `<data android:scheme="org.siloserver.silo" />` | OIDC redirect scheme | Protocol value shared with the Silo server's native sign-in; see *Not changed* below. |
| `androidApp/.../AndroidManifest.xml:116`, `androidTvApp/.../AndroidManifest.xml:96` | `...common.player.debug.PlaybackDebugReceiver` | Class name | Debug receiver FQCN; the class lives in the unchanged `android-shared` package. |
| `androidApp/.../AndroidManifest.xml:120-123`, `androidTvApp/.../AndroidManifest.xml:100-103` | `org.siloserver.silo.debug.*` | Debug intent actions | The adb test hook sends these action names; they follow the receiver's package, not the install id. |
| `androidApp/.../AndroidManifest.xml:130`, `androidTvApp/.../AndroidManifest.xml:122` | `...common.player.SiloPlaybackService` | Class name | Media3 service is looked up by its Kotlin name. |

Same-category literals also live in Kotlin and are unchanged for the same reasons:
`NativeSignInProtocol.CALLBACK_SCHEME` (`androidApp/.../auth/NativeSignIn.kt:39`),
`PlaybackDebugReceiver.ACTION_*` (`android-shared/.../player/debug/PlaybackDebugReceiver.kt:227-230`),
`SiloPlaybackService.ACTION_PIP_*` (`android-shared/.../player/SiloPlaybackService.kt:50-53`),
`PipActionCapability` extras, `WatchNextProfileExpiryReceiver.ACTION_PROFILE_EXPIRY`, and the
`MainActivity` external-route extras in `androidApp/.../MainActivity.kt:131,141`.

## Not changed (and later updated): ID-derived consumers outside the app artifact

These read the application id but do not ship inside the APK. Task 3 originally left them unchanged; `fastlane/` and `scripts/test-fastlane-lanes.rb` have since been updated to `us.beaconops.grainwave`:

| Location | Old value | Impact / follow-up |
|----------|-----------|--------------------|
| `fastlane/Appfile:9`, `fastlane/Fastfile:14`, `scripts/test-fastlane-lanes.rb:93` | `us.beaconops.grainwave` | Already updated to match the fork `applicationId`. `Appfile` and `Fastfile` carry `# GRAINWAVE-SEAM` markers. |
| `scripts/android-playback-test.sh:45-48`, `scripts/build-push-shield.sh:29` | `APP_ID="org.siloserver.silo"` | adb install/broadcast helpers target the old package and will not find the fork build. Update when these dev scripts are next used. |
| `README.md:5,34,261`, `AGENTS.md:30`, `docs/auth-api-v2.md:190`, `docs/plans/*`, `docs/playback/*` | `org.siloserver.silo` | Upstream documentation and historical notes. The branding pass (task 4) and the fork README own the user-facing rewrite. |
| `proguard-rules.pro:29-35,96` | `org.siloserver.silo.**` | R8 keep rules for Kotlin classes, not the install id. Correct as written because namespaces stay. |
| `androidApp/src/androidMain/res/xml/file_paths.xml` | `Download/Silo/`, `Movies/Silo/`, `Music/Silo/` | Public storage directory names, a branding/storage decision, not id-derived. Do not change here: existing downloads and the storage layout depend on them. |

## Identity-contract limitation: the OIDC redirect scheme

`NativeSignInProtocol.CALLBACK_SCHEME` and the phone manifest's scheme filter stay
`org.siloserver.silo`. The Silo server's native sign-in flow returns the browser to a fixed app
redirect; the app does not send that scheme per request. Changing it without a matching server
change would break "sign in with a provider" against every existing Silo server, and the plan
forbids changing Silo server code.

Consequences to carry into gate 9 and the release notes:

- With stock Silo and Grainwave installed side by side, both packages can claim
  `org.siloserver.silo:/auth/callback`. Android may show a chooser, or hand the redirect to the
  wrong client. Password and device-code sign-in are unaffected; provider sign-in is the risk.
- The audit does not claim a clean provider sign-in until gate 9 runs it on a device with both apps
  installed, or the owner accepts the limitation for the first release.
- The same reasoning keeps the `silo://` app links (device pairing, watch party, item/play links)
  unchanged: the server and the other Silo clients generate those links.

## Open items

- **Device/build gate 9 still needed.** No Gradle ran for this change, by policy. Gate 9 must build
  both APKs, install them next to stock Silo (both listed by `pm list packages`), confirm the
  launcher shows Grainwave, and exercise provider sign-in once.
- **Play availability of the new id** was checked on 2026-12-02:
  `https://play.google.com/store/apps/details?id=us.beaconops.grainwave` returned HTTP 404 while the
  stock control returned HTTP 200 in the same session. This confirms the package name is unclaimed,
  not that the name is legally clear; the name-clearance caveats still apply.
- **`docs/fork/name-clearance.md`** still documents the earlier `app.grainwave` check. A dated note
  now marks that id as superseded; the substantive clearance findings are unchanged.
- **New Livetv module namespaces** are planned as `app.grainwave.livetv` (task 7). That is a Kotlin
  namespace, not the application id, and task 3 does not rename namespaces. The owner may prefer
  `us.beaconops.grainwave.livetv` when task 7 creates them, because `grainwave.app` belongs to
  another party; changing that is a task-7 decision.

## Verification

Commands and their output:

- `rg -n "applicationId" androidApp/build.gradle.kts androidTvApp/build.gradle.kts` shows
  `us.beaconops.grainwave` in both.
- `rg -n "org\.siloserver\.silo"` over manifests, Gradle and `baselineprofile*/` lists only the
  categories above; no application id and no literal `.provider` authority remains.
- `rg -n '"org\.siloserver\.silo"' -g '*.kt'` outside tests finds only
  `NativeSignInProtocol.CALLBACK_SCHEME`; the hosted-diagnostics default is gone.
- `rg -n "org\.siloserver\.silo\.provider|fileprovider"` finds only the `${applicationId}`
  placeholder and the `context.packageName` construction.
