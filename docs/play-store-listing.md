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

Grainwave is an independent client. It is not affiliated with or endorsed by Silo Media L.L.C., and it ships no channels or media of its own. You provide the server, and you connect only to servers you run or are authorised to use. It signs in through that server, keeps your tokens encrypted on your device, runs no ads, and collects no analytics. Diagnostic reports leave your device only when you review and send one, to your own server or to the hosted Silo Diagnostics collector.

Optional Grainwave Pro, sold through Google Play Billing, unlocks additional app features: multi-view on TV (2 to 4 channels, including a followed-teams preset), frame-rate matching on TV, multiple favorites lists and custom groups, remote shortcuts on TV, guide customization, and full encrypted backup and restore. Pro unlocks app features only. It includes no channels or content. You can buy Pro as a yearly subscription with a 7-day free trial or as a lifetime one-time purchase. One purchase on a Google account unlocks Pro on phone and TV, because both builds share this listing. Google handles payment and purchase records, and no purchase data goes to the developer.

Grainwave ships no channels, playlists, or streams. You may add live sources you own or have the right to use; you are responsible for ensuring your use is lawful.

The app is open source under AGPL-3.0-or-later, with no ads. Source: https://github.com/ccoggle-ui/grainwave. For DMCA or abuse reports, contact us through GitHub Issues at https://github.com/ccoggle-ui/grainwave/issues.

Internal store-field note (not listing copy): contains ads — no. Contains in-app purchases — yes: optional Grainwave Pro (yearly subscription with a 7-day free trial, or lifetime one-time purchase) through Google Play Billing. Prices are set in Play Console and are not stated here. The listing stays player-only: Grainwave bundles no channels, and screenshots must not use channel or league logos.

Phone features: movies, shows, music, audiobooks, ebooks, downloads for offline play, Chromecast, picture-in-picture live TV, requests, calendar, watch parties (experimental).

TV features: leanback browsing, Live TV guide with group rail, sports hub, program reminders, recordings, voice search, system Watch Next row.

Grainwave Pro features: TV multi-view (2 to 4 channels, followed-teams preset), TV frame-rate matching, multiple favorites lists and custom groups, TV remote shortcuts, guide customization, and full encrypted backup and restore. Pro includes no channels or content.

Requirements: a reachable Silo server; Live TV needs the gateway plus Dispatcharr 0.34 or newer (Teamarr optional for sports event channels). Android 7.0 or newer.

## What's new (template for each release)

Bug fixes and playback improvements. See the release notes at https://github.com/ccoggle-ui/grainwave/releases.

## Data safety answers

Answers below follow the app's manifests and code. Review them again before each release if permissions or SDKs change.

- **Data collected:** Account identifiers supplied by the user's own server (username, user ID) and device identifiers (Firebase installation and registration IDs on the phone build, used only for push notifications from the user's own server). Crash and diagnostic logs only when the user reviews and sends a report. It also includes optional, user-initiated encrypted Device Setup Transfer blobs and transient IP addresses for rate limiting when the user creates a transfer code.
- **Data shared:** Push tokens and notification content go through Google (Firebase Cloud Messaging) on the phone build. Diagnostic reports the user sends go to the destination the user picks: their own server or the hosted Silo Diagnostics collector. Artwork loads from the user's server and from TMDB's image service. No data goes to advertisers or analytics providers, and nothing goes to the developer except optional, user-initiated encrypted Device Setup Transfer blobs (detailed below).
- **Security practices:** Sign-in tokens are held in encrypted on-device storage. Cleartext is domain-scoped in `network_security_config.xml`: HTTPS is enforced on `beaconops.io` and its subdomains and on `diagnostics.siloserver.org`. HTTP is permitted only for Silo servers and Live TV sources the user configures themselves, including LAN servers without TLS.
- **Direct sources:** Playlist or provider credentials for a source you add are user-provided data. The app stores them only on your device, encrypted with the Android Keystore, and sends them only to the host you configured. The developer does not collect or share them. Direct sources add no new SDKs.
- **Device Setup Transfer (`https://codes.beaconops.io`) — other user-generated / app configuration content (optional, user-initiated):** Collected only when the user creates a transfer code. The selected setup configuration is end-to-end encrypted on the device before HTTPS upload and is used strictly for App Functionality (device setup transfer). The encrypted blob is automatically deleted on expiry or redemption, and the user can revoke it on demand.
- **IP address (Cloudflare + transfer server):** Processed transiently for Security & Fraud Prevention (rate limiting / abuse prevention) in connection with Device Setup Transfer.
- **TV voice search:** `RECORD_AUDIO` is a runtime permission. Audio is handled by the device's system speech recognizer, only when the user taps voice search. The app does not record or store audio itself.
- **TV Watch Next / EPG:** `WRITE_EPG_DATA` / `READ_EPG_DATA` write Watch Next and EPG preview entries only to the on-device Android TV provider. Nothing goes to the developer.
- **Google Cast (phone only):** When the user picks a receiver, the phone streams media from the user's own server to that receiver. No media or account data goes to the developer through Cast.
- **Google Play Billing (Play build only):** Google handles payment and purchase records under Google's policies. The app checks Pro entitlement client-side from the Google account's purchases, stores a local cached Pro state, and sends no purchase data to the developer. There is no account with the developer and no entitlement server. Declare the billing purchase data accordingly in Play Console before release.
- **Account deletion (Play Console answer):** BeaconOps does not operate Grainwave user accounts and holds no user account data; there is no developer-hosted account to delete. Deleting your account or server-side data is done through your self-hosted Silo server operator.
- **Deletion:** Uninstalling or clearing app data removes on-device data. Deleting a direct source deletes its credentials from the device. Server-side data is deleted through the server operator, as in the account deletion answer above. Device Setup Transfer blobs are automatically deleted on expiry or redemption, and the user can revoke a code manually at any time.

## Required Play Console store assets (manual upload)

Fastlane uploads only the App Bundles and syncs the "What's new" text; it skips metadata, images, and screenshots (`skip_upload_metadata`, `skip_upload_images`, `skip_upload_screenshots` in `fastlane/Fastfile`). Upload these in Play Console by hand before release:

- [ ] App icon, 512x512 PNG.
- [ ] Feature graphic, 1024x500.
- [ ] Phone screenshots: at least 2.
- [ ] Tablet screenshots.
- [ ] Android TV: opt in to Android TV, upload the 1280x720 TV banner PNG, and add 16:9 TV screenshots. Screenshots must not use channel or league logos; the app is a player only and bundles no channels.

## Direct sources wording

The primary UI says "Playlist (M3U)" for direct sources. The app uses that neutral media-player language instead of brand terms for IPTV panels. Play policy enforcement targets apps that help users reach infringing streams, so plain wording plus an explicit lawful-source notice keeps the listing honest. The listing does not market circumvention. PRIVACY.md keeps the technical terms and states exactly where credentials go.

## Foreground service declarations

- **mediaPlayback (phone and TV):** `SiloPlaybackService` keeps audio and video playing while the app is in the background, including background audio, the system media session, and casting. Visible to the user through the persistent playback notification and media controls.
- **dataSync (phone only):** `SystemForegroundService` runs while the DownloadWorker streams files to local storage, with progress in the download notification. Short-lived, ends when the download finishes or is cancelled.
