# Releasing

Releases run from GitHub Actions on `main`. Each run picks its own version and
build number from the repository's tags.

Grainwave builds use the application id `us.beaconops.grainwave` for both the
phone and TV apps, so they publish as one Play listing (Play routes each build
by manifest feature filtering). The Gradle `namespace` values and the Kotlin
package root stay `org.siloserver.silo`. A Grainwave install does not upgrade
the stock Silo app in place; the two packages install side by side.

## Build flavors

Both apps have two `store` flavors, `play` and `foss`. They do not change the
published asset names below.

- **`play`** — Google Play. Play bundles are `bundlePlayRelease` (for example
  `./gradlew :androidApp:bundlePlayRelease`). This flavor carries Google Play
  Billing and checks Grainwave Pro entitlement client-side from the Google
  account's purchases. The phone bundle is
  `androidApp/build/outputs/bundle/playRelease/androidApp-play-release.aab`.
- **`foss`** — GitHub and sideload. GitHub APKs are `assembleFossRelease`
  (for example `./gradlew :androidApp:assembleFossRelease`). Everything is
  unlocked, there is no billing library, and the build shows the "Support
  development" link instead. The phone APK is
  `androidApp/build/outputs/apk/foss/release/androidApp-foss-universal-release.apk`.

Run heavy release builds via `remote-pytest route -- ./gradlew ...` from the
repo root; it picks the build host. See `AGENTS.md`.

## Tester build

Actions → **Release** → Run workflow, leaving `bump` on `build`.

The run tags the commit `v1.0.0-beta.23`, uploads both `play` bundles to the
selected Google Play track (`alpha` by default) as `1.0.0 (23)`, and publishes
one `foss` APK per app on a GitHub prerelease (`grainwave-1.0.0-23.apk`,
`grainwave-tv-1.0.0-23.apk`). Its
notes list the pull requests merged since the previous build, grouped by label.

Play's "What's new" (500 characters at most) uses the optional `whats_new`
workflow input if provided. Otherwise `.github/workflows/release.yml` runs
`python3 scripts/release-version.py store-notes 500` on GitHub's generated
release notes, keeping Features and Fixes entries (plus `feat`, `fix`, and
`perf` Conventional Commits) as a plain bulleted list, or falling back to
`Bug fixes and improvements.`. It does not invoke `scripts/summarize-release-notes.sh`
or any Claude summarizer. Either way, the run's summary page shows the text.

It requires **Android Builds** to have passed on the commit, so run it once
`main` is green. It also runs every unit test on that commit before uploading.

The very first run has no tester build to continue from: enter `1.0.0` as
`version`.

If a run fails, use **Re-run failed jobs**: it keeps the same tag and build
number. Delete the tag instead only if that run never uploaded to Play. If Play
received the build, or you can't tell, keep the tag: a new run must not reuse a
build number Play has seen.
The next run refuses to start while the newest tag has no release, so its notes
don't skip changes no tester got.

## First Production release: 14-day Closed Testing gate

A personal Play Console account cannot promote to Production until it passes
Closed Testing. For the initial v1.0 release:

1. Run Release with the `alpha` track (Closed Testing; the workflow default).
   Do not promote to Production before this gate completes.
2. Opt in at least 12 testers on the `alpha` track and run the build for 14
   continuous days.
3. Once Production access unlocks, promote the build from `alpha` (or `beta`)
   to Production in Play Console, or use the Store release Promote workflow
   below, which makes the same copy as a draft. Promote supports promoting
   from `alpha` (Closed Testing, the default), `beta`, or `internal` directly
   to a Production draft.

## Release secrets

Configure these GitHub Actions secrets on the releasing repository, in the
`play-release` environment used by the release and promote workflows. The
optional ones are marked below:

- `SILO_RELEASE_KEYSTORE_B64`
- `SILO_RELEASE_KEYSTORE_PASSWORD`
- `SILO_RELEASE_KEY_ALIAS`
- `SILO_RELEASE_KEY_PASSWORD` — optional; defaults to
  `SILO_RELEASE_KEYSTORE_PASSWORD` per `scripts/decode-release-secrets.sh`.
- `SILO_GOOGLE_SERVICES_JSON_B64` — optional; phone push notifications are
  disabled if unset. When set, it must be a base64-encoded
  `google-services.json` configured for package `us.beaconops.grainwave`.
- `PLAY_SERVICE_ACCOUNT_JSON`

Keep an offline, encrypted backup of the release keystore.

## Store release

1. Actions → **Promote** → enter the newest tester build, such as
   `v1.0.0-beta.23`, and leave `from_track` on `alpha` (Closed Testing, the
   default; `beta` and `internal` are also supported). Play's selected track
   only holds the newest one. Nothing is rebuilt: Play gets a production
   draft of that exact `play` build, and GitHub gets a draft release
   `v1.0.0` with its `foss` APKs.
2. In Play Console → Production, review the draft release and send it for
   review.
3. On GitHub → Releases, edit the `v1.0.0` draft notes.
4. When Play approves, publish the GitHub release so GitHub Releases serves
   that version's APKs.

While the draft exists, version 1.0.0 counts as released: Release refuses
`bump: build`, and `bump: minor` starts 1.1.0. If Play rejects the build, delete
the GitHub draft and fix the problem. Then run Release with `version: 1.0.0`,
because once 1.1.0 has started, `bump: build` continues that one. Promote the
new build.

## After a store release

The next Release run needs `bump: minor` (the next version has new features)
or `bump: patch` (fixes only). `bump: build` refuses a version that's already
released.

## Numbers

- `1.0.0` is the version people see. It stays the same for every tester build
  until that version is released on Play.
- `23` is the build number: one counter for the whole repository that never
  resets. Settings → About shows `1.0.0 (23)`.
- Phone and TV ship together as one Play release. Play's versionCode comes from
  both numbers (`scripts/release-version.py`), so a higher version always
  wins, and within a version the later build wins.
- Tags: `vX.Y.Z-beta.B` for tester builds (GitHub prereleases) and `vX.Y.Z` for
  store releases. Older tags with build metadata, such as `v1.0.0+21`, were
  tester builds from before this scheme.

## Per-tag prerelease APKs and links

Each `release.yml` run publishes two universal `foss` APKs (built with
`-PsiloReleaseChannel=sideload`) directly on that build's `vX.Y.Z-beta.B`
GitHub prerelease:

- Phones and tablets: `grainwave-${VERSION}-${BUILD}.apk`
  (copied from `androidApp/build/outputs/apk/foss/release/androidApp-foss-universal-release.apk`)
- Android TV: `grainwave-tv-${VERSION}-${BUILD}.apk`
  (copied from `androidTvApp/build/outputs/apk/foss/release/androidTvApp-foss-universal-release.apk`)

The `play` App Bundles are built in a separate Gradle invocation with
`-PsiloReleaseChannel=release` and uploaded via Fastlane to the selected Play
track (`alpha` by default).

When `promote.yml` promotes a tester build to a store release draft (`vX.Y.Z`),
it downloads `*.apk` from the `vX.Y.Z-beta.B` prerelease and attaches those same
per-tag APK filenames to the `vX.Y.Z` GitHub draft release.

There is no `beta-latest` tag update job and no `published.yml` workflow in
`.github/workflows/`. Link users to the GitHub Releases page (or a specific
`vX.Y.Z-beta.B` / `vX.Y.Z` release asset) rather than `beta-latest` or
renamed `*-latest-*` URLs.
