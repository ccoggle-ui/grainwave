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

Grainwave is an independent client. It is not affiliated with or endorsed by Silo Media L.L.C., and it ships no channels or media of its own. You provide the server, and you connect only to servers you run or are authorised to use. It signs in through that server, keeps your tokens encrypted on your device, runs no ads, has no in-app purchases, and sends no data to the developer. Diagnostic reports leave your device only when you review and send one, to your own server or to the hosted Silo Diagnostics collector.

Grainwave ships no channels, playlists, or streams. You may add live sources you own or have the right to use; you are responsible for ensuring your use is lawful.

The app is free and open source under AGPL-3.0-or-later, with no in-app purchases and no ads. Source: https://github.com/ccoggle-ui/grainwave. For DMCA or abuse reports, contact us through GitHub Issues at https://github.com/ccoggle-ui/grainwave/issues.

Phone features: movies, shows, music, audiobooks, ebooks, downloads for offline play, Chromecast, picture-in-picture live TV, requests, calendar, watch parties (experimental).

TV features: leanback browsing, Live TV guide with group rail and 2 to 4 channel multi-view, sports hub, program reminders, recordings, voice search, system Watch Next row.

Requirements: a reachable Silo server; Live TV needs the gateway plus Dispatcharr 0.34 or newer (Teamarr optional for sports event channels). Android 7.0 or newer.

## What's new (template for each release)

Bug fixes and playback improvements. See the release notes at https://github.com/ccoggle-ui/grainwave/releases.

## Data safety answers

Answers below follow the app's manifests and code. Review them again before each release if permissions or SDKs change.

- **Data collected:** Account identifiers supplied by the user's own server (username, user ID) and device identifiers (Firebase installation and registration IDs on the phone build, used only for push notifications from the user's own server). Crash and diagnostic logs only when the user reviews and sends a report.
- **Data shared:** Push tokens and notification content go through Google (Firebase Cloud Messaging) on the phone build. Diagnostic reports the user sends go to the destination the user picks: their own server or the hosted Silo Diagnostics collector. Artwork loads from the user's server and from TMDB's image service. No data goes to the developer, advertisers, or analytics providers.
- **Security practices:** Sign-in tokens are held in encrypted on-device storage. Cleartext HTTP is allowed so the app can reach LAN servers without TLS.
- **Direct sources:** Playlist or provider credentials for a source you add are user-provided data. The app stores them only on your device, encrypted with the Android Keystore, and sends them only to the host you configured. The developer does not collect or share them. Direct sources add no new SDKs.
- **Deletion:** Uninstalling or clearing app data removes on-device data. Deleting a direct source deletes its credentials from the device. Server-side data is deleted through the server operator.

## Direct sources wording

The primary UI says "Playlist (M3U)" for direct sources. The app uses that neutral media-player language instead of brand terms for IPTV panels. Play policy enforcement targets apps that help users reach infringing streams, so plain wording plus an explicit lawful-source notice keeps the listing honest. The listing does not market circumvention. PRIVACY.md keeps the technical terms and states exactly where credentials go.

## Foreground service declarations

- **mediaPlayback (phone and TV):** `SiloPlaybackService` keeps audio and video playing while the app is in the background, including background audio, the system media session, and casting. Visible to the user through the persistent playback notification and media controls.
- **dataSync (phone only):** `SystemForegroundService` runs while the DownloadWorker streams files to local storage, with progress in the download notification. Short-lived, ends when the download finishes or is cancelled.
