# Grainwave Privacy Policy

Effective date: 2026-12-09

Grainwave is an Android phone and Android TV client for self-hosted Silo servers, with Live TV through a self-hosted gateway. This policy explains what the app does with your information. It lives with the source at https://github.com/ccoggle-ui/grainwave/blob/main/PRIVACY.md.

## The short version

Grainwave talks only to servers you choose. It keeps your sign-in on your device, sends nothing to the developer, runs no ads, and sells no data. Diagnostic reports leave your device only when you review and send one.

## What Grainwave handles and why

- **Server addresses and library content.** You enter the address of a Silo server you run or are allowed to use. The app fetches your movies, shows, music, books, and Live TV guide from that server and its gateway. Your watch history, favorites, requests, and Live TV reminders, follows, and DVR schedules stay on those servers under your server account.
- **Sign-in tokens.** Usernames, passwords, and access and refresh tokens live in encrypted on-device storage (EncryptedSharedPreferences). They go only to the server you sign in to.
- **Push notifications (phone only).** The phone app uses Firebase Cloud Messaging, so Google sees a Firebase installation ID and the push token the app registers with your server. The app registers that token only with the server you sign in to, and it retires the registration when you sign out or remove the server. The TV app has no push registration.
- **Voice search (TV only).** The TV app holds the RECORD_AUDIO permission so it can call the device's speech recognition service on Google TV, where the system voice activity cannot return a result. The app never records audio itself; the phone app uses the system speech recognizer the same way and needs no microphone permission.
- **Chromecast (phone only).** The phone app can cast to Chromecast receivers through Google Cast. Casting connects your phone to the receiver you pick and streams from your server.
- **Device-to-device control.** The apps can pair with each other and with Roku players on your local network (the SiloCast device remote) to hand off playback. This stays on your network.
- **Downloads.** Files you download are stored on your device so you can play them offline and open them in other apps.
- **Diagnostics you choose to send.** Settings includes a diagnostics page. Reports stay on your device until you review and send one; nothing sends automatically. You pick the destination: the hosted Silo Diagnostics collector or your own Silo server. A report holds the app version and build, Android version, device model, crash details, and the logs you reviewed. It carries a pseudonymous installation credential that is not linked to your server account. It omits your username, email, profile, server address, and playback session IDs. Hosted reports may be kept for up to 30 days. Reports waiting on your device expire after 7 days. Deleting a sent hosted report removes its local evidence and permanently deletes the hosted copy.
- **Artwork.** Some artwork URLs point at TMDB's image service (image.tmdb.org), so loading that artwork contacts TMDB. Your server supplies the rest.
- **Unencrypted connections.** The app allows cleartext HTTP so it can reach servers on your local network that have no TLS certificate. Anything you stream or send over plain HTTP on that network can be seen by others on it. Use HTTPS where you can.

## Direct sources you add yourself

Grainwave ships no channels, playlists, or streams. You can add a live source yourself, as a Playlist (M3U) source with an optional XMLTV guide. You add only sources you own or have the right to use.

- The app stores the credentials for a direct source only on this device. It encrypts them with the Android Keystore.
- The app sends those credentials only to the host you configured for that source. It never sends them to the developer.
- Device backup excludes direct-source credentials.
- The app deletes the credentials together with the source when you delete the source.
- The cleartext HTTP risk above still applies to direct sources. Anyone on the network can read traffic you send over plain HTTP, including a playlist address.
- When you send a source from your phone, the phone sends it only to your own TV. The TV accepts it only after you confirm on the TV.

## What Grainwave does not do

- No ads.
- No in-app purchases. Grainwave is free.
- No sale or sharing of personal data.
- No developer-operated analytics or crash-reporting SDK. The only Google services in the build are Firebase Cloud Messaging (phone only, for notifications you enable by signing in) and Google Cast (phone only, when you cast).
- The TV app includes no Firebase code.

## Children

Grainwave has no children's content of its own and no parental controls beyond what your server and the Google Play family settings provide. Child profiles are excluded from the in-app diagnostics flow.

## Retention and deletion

- Your library data lives on your server. Deleting it, including deleting your account, is done through your server operator, not through this app.
- Uninstalling the app or clearing its data removes everything the app stored on the device: sign-in tokens, push registration, downloads, and unsent diagnostic reports.
- Sent hosted diagnostic reports can be deleted from the diagnostics page, which also deletes the hosted copy.

## Changes

Material changes to this policy will be committed to this file with a new effective date before the app version that implements them ships.

## Contact

Questions about this policy or about Grainwave belong in GitHub Issues at https://github.com/ccoggle-ui/grainwave/issues. For data held by a server, contact that server's operator: only they can access or delete it.
