# Play Store listing draft

One phone build and one TV build share the listing under the app ID `us.beaconops.grainwave`. Play routes each build to its devices by manifest feature filtering: the phone build requires a touchscreen, the TV build requires leanback.

## Title (27 characters)

Grainwave - Live TV & Media

## Category

Entertainment.

## Short description (52 characters)

Live TV, movies and recordings from your own server.

## Full description

Grainwave plays your own media from a Silo server you run or are allowed to use, on your phone and your Android TV. It adds live television: an EPG guide, channel zapping, sports, reminders, and DVR recordings through a self-hosted gateway connected to Dispatcharr.

Grainwave is an independent client. It is not affiliated with or endorsed by Silo Media L.L.C., and it ships no channels or media of its own. You provide the server, and you connect only to servers you run or are authorised to use. It signs in through that server, keeps your tokens encrypted on your device, runs no ads, and collects no analytics. Diagnostic reports sent to the hosted Silo Diagnostics collector leave your device only when you review and send one; if you pick **My Silo Server** and set consent to **Always send**, reports upload automatically to your own server.

Optional Grainwave Pro, sold through Google Play Billing, unlocks additional app features: multi-view on TV (2 to 4 channels, including a followed-teams preset), frame-rate matching on TV, multiple favorites lists and custom groups, remote shortcuts on TV, guide customization, and full encrypted backup and restore. Pro unlocks app features only. It includes no channels or content. You can buy Pro as a yearly subscription with a 7-day free trial or as a lifetime one-time purchase. One purchase on a Google account unlocks Pro on phone and TV, because both builds share this listing. Google handles payment and purchase records, and no purchase data goes to the developer.

Grainwave ships no channels, playlists, or streams. You may add live sources you own or have the right to use; you are responsible for ensuring your use is lawful.

The app is open source under AGPL-3.0-or-later, with no ads. Source: https://github.com/ccoggle-ui/grainwave. For DMCA or abuse reports, contact us through GitHub Issues at https://github.com/ccoggle-ui/grainwave/issues.

Internal store-field note (not listing copy): contains ads — no. Contains in-app purchases — yes: optional Grainwave Pro (yearly subscription with a 7-day free trial, or lifetime one-time purchase) through Google Play Billing. Prices are set in Play Console and are not stated here. The listing stays player-only: Grainwave bundles no channels, and screenshots must not use channel or league logos.

Phone features: movies, shows, music, audiobooks, ebooks, downloads for offline play, Chromecast, picture-in-picture live TV, requests, calendar, watch parties (on by default under Settings → General → Features → Watch Party).

TV features: leanback browsing, Live TV guide with group rail, sports hub, program reminders, recordings, voice search, system Watch Next row.

Grainwave Pro features (all six shipped `ProFeature` entries in `livetv-core/src/main/kotlin/app/grainwave/livetv/pro/Entitlements.kt`):

- `MULTI_VIEW` — TV multi-view (2 to 4 channels, followed-teams preset)
- `GUIDE_CUSTOMIZATION` — Guide customization (palette, style, density, themes, accent, genre filters, sports-only, highlight rules)
- `FRAME_RATE_MATCHING` — TV live frame-rate matching
- `MULTIPLE_FAVORITES` — Multiple favorites lists and custom groups
- `BACKUP_RESTORE` — Full encrypted backup and restore (file on phone, code on TV; creating a backup requires Pro, restoring never does)
- `REMOTE_SHORTCUTS` — TV remote shortcuts

Pro includes no channels or content.

Requirements: a reachable Silo server; Live TV needs the gateway plus Dispatcharr 0.34 or newer (Teamarr optional for sports event channels). Android 7.0 or newer.

## What's new (template for each release)

Bug fixes and playback improvements. See the release notes at https://github.com/ccoggle-ui/grainwave/releases.

## Data safety answers

Answers below follow the app's manifests and code. Review them again before each release if permissions or SDKs change.

- **Data collected:** Account identifiers supplied to or by the user's own server (username, user ID) and device identifiers (Firebase installation and registration IDs on the phone build, used only for push notifications from the user's own server). In-app account creation (sign-up, first-admin server setup, and invitation acceptance) is not available in the Google Play build, so the Play build does not collect an email address for sign-up. (Only the GitHub `foss` build includes those flows, sending the entered email solely to the user's configured Silo server.) Crash and diagnostic logs go to the hosted collector only when the user reviews and sends a report (`HOSTED`, `allowsAutomaticUpload = false`), or upload automatically to the user's own Silo server only if the user selects **My Silo Server** (`SELF_HOSTED`, `allowsAutomaticUpload = true`) and sets consent to **Always send**. When hosted diagnostics is the active destination (default), app startup calls `GET https://diagnostics.siloserver.org/v1/capabilities` with an anonymous product `User-Agent` (no cookies, auth headers, profile headers, server URL, or installation ID). It also includes optional, user-initiated encrypted Device Setup Transfer and Pro backup-code blobs sent to `https://codes.beaconops.io` and transient IP addresses for rate limiting when the user creates a transfer or backup code.
- **Data shared:** Push tokens and notification content go through Google (Firebase Cloud Messaging) on the phone build. Diagnostic reports go to the destination the user picks: their own Silo server (manual or **Always send** automatic upload) or the hosted Silo Diagnostics collector (manual review and send only). Artwork loads from the user's server and from TMDB's image service. No data goes to advertisers or analytics providers, and nothing goes to the developer except optional, user-initiated encrypted Device Setup Transfer and Pro backup-code blobs (detailed below).
- **Encryption in transit (Play Console answer: No):** Play Console asks whether *all* user data collected by the app is encrypted in transit. Select **No**. Both apps' `res/xml/network_security_config.xml` set `<base-config cleartextTrafficPermitted="true" />` so plain HTTP works for user-configured self-hosted Silo servers and Live TV sources (including LAN servers without TLS). HTTPS is enforced only on `beaconops.io` (and subdomains) and `diagnostics.siloserver.org`. Sign-in tokens are held in encrypted on-device storage.
- **Direct sources:** Playlist or provider credentials for a source you add are user-provided data. The app stores them only on your device, encrypted with the Android Keystore, and sends them only to the host you configured. The developer does not collect or share them. Direct sources add no new SDKs.
- **Device Setup Transfer and Pro backup relay (`https://codes.beaconops.io`) — other user-generated / app configuration content (optional, user-initiated):** Collected only when the user creates a transfer code or chooses **Send to a TV with a code** for a Pro backup. The selected setup configuration or passphrase-encrypted backup is end-to-end encrypted on the device before HTTPS upload and used strictly for App Functionality. Only the proof-of-work challenge response, lookup ID, salt, TTL/redemption limit, and opaque ciphertext are uploaded; no installation ID is sent to `codes.beaconops.io`. The encrypted blob is automatically deleted on expiry or redemption, and the user can revoke it on demand.
- **IP address (Cloudflare + transfer server):** Processed transiently for Security & Fraud Prevention (rate limiting / abuse prevention) in connection with Device Setup Transfer and Pro backup codes.
- **TV voice search:** `RECORD_AUDIO` is a runtime permission. Audio is handled by the device's system speech recognizer, only when the user taps voice search. The app does not record or store audio itself.
- **TV Watch Next / EPG:** `WRITE_EPG_DATA` / `READ_EPG_DATA` write Watch Next and EPG preview entries only to the on-device Android TV provider. Nothing goes to the developer.
- **Google Cast (phone only):** When the user picks a receiver, the phone streams media from the user's own server to that receiver. No media or account data goes to the developer through Cast.
- **Google Play Billing (Play build only):** Google handles payment and purchase records under Google's policies. The app checks Pro entitlement client-side from the Google account's purchases, stores a local cached Pro state, and sends no purchase data to the developer. There is no account with the developer and no entitlement server. Declare the billing purchase data accordingly in Play Console before release.
- **Account deletion (Play Console answer):** Not applicable — in-app account creation is not available in the Google Play build. (Users sign in to existing accounts on their own self-hosted Silo server; BeaconOps does not operate Grainwave user accounts and holds no user account data. Deleting server-side data is done through the self-hosted Silo server operator.)
- **Deletion:** Uninstalling or clearing app data removes on-device data. Deleting a direct source deletes its credentials from the device. Server-side data is deleted through the server operator, as in the account deletion answer above. Device Setup Transfer and backup-code blobs are automatically deleted on expiry or redemption, and the user can revoke a code manually at any time.

## Play Console manual checklist

Fastlane uploads only the App Bundles and syncs the "What's new" text; it skips metadata, images, and screenshots (`skip_upload_metadata`, `skip_upload_images`, `skip_upload_screenshots` in `fastlane/Fastfile`). Complete these items manually in Play Console before release:

- [ ] **Privacy policy URL:** `https://github.com/ccoggle-ui/grainwave/blob/main/PRIVACY.md`.
- [ ] **Data safety:** Match the answers above (noting that account creation is not available in the Google Play build and there is no sign-up email collection, diagnostics manual-only for hosted vs. automatic for **My Silo Server** + **Always send**, anonymous startup `GET /v1/capabilities` check, `codes.beaconops.io` transfer/backup relay, and **No** for "all data encrypted in transit").
- [ ] **Account deletion:** Not applicable — in-app account creation is not available in the Google Play build.
- [ ] **Content rating:** Complete the IARC questionnaire in Play Console.
- [ ] **Target audience:** Set target age groups (no children's content of its own).
- [ ] **Ads declaration:** No (the app contains no ads).
- [ ] **App access:** Provide demo server/account and public-domain test playlist notes using [`reviewer-demo.md`](reviewer-demo.md).
- [ ] **News / government / financial declarations:** N/A (select No / not applicable for each).
- [ ] **Android TV opt-in:** Opt in to Android TV in Play Console advanced settings / form factors.
- [ ] **App icon:** 512x512 PNG.
- [ ] **Feature graphic:** 1024x500.
- [ ] **Phone screenshots:** At least 2 (no channel or league logos).
- [ ] **Tablet screenshots:** Upload tablet screenshots (no channel or league logos).
- [ ] **TV banner:** 1280x720 PNG.
- [ ] **TV screenshots:** 16:9 Android TV screenshots (no channel or league logos; the app is a player only and bundles no channels).
- [ ] **Grainwave Pro products:** Verify `pro_yearly` (yearly subscription with 7-day free trial) and `pro_lifetime` (lifetime one-time purchase) are active with Play Console pricing matching the six shipped `ProFeature` entries above.

## Direct sources wording

The primary UI says "Playlist (M3U)" for direct sources. The app uses that neutral media-player language instead of brand terms for IPTV panels. Play policy enforcement targets apps that help users reach infringing streams, so plain wording plus an explicit lawful-source notice keeps the listing honest. The listing does not market circumvention. PRIVACY.md keeps the technical terms and states exactly where credentials go.

## Foreground service declarations

- **mediaPlayback (phone and TV):** `SiloPlaybackService` keeps audio and video playing while the app is in the background, including background audio, the system media session, and casting. Visible to the user through the persistent playback notification and media controls.
- **mediaPlayback (phone only):** `SiloCastMediaSessionService` (`android:exported="false"`, started explicitly) projects TV playback onto a phone Media3 remote session so system media controls keep working and the control socket stays alive while a Silo TV is playing. Uses notification ID `1002` alongside the local player's notification.
- **dataSync (phone only):** `SystemForegroundService` (WorkManager) runs while `DownloadWorker` streams files to local storage, with progress in the download notification. Short-lived, ends when the download finishes or is cancelled.
