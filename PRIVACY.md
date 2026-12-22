# Grainwave Privacy Policy

Effective date: 2026-12-20

Grainwave is an Android phone and Android TV client for self-hosted Silo servers, with Live TV through a self-hosted gateway. This policy explains what the app does with your information. It lives with the source at https://github.com/ccoggle-ui/grainwave/blob/main/PRIVACY.md.

## The short version

Grainwave talks only to servers you choose. It keeps your sign-in on your device, runs no ads, and sells no data. Account creation is not available in the Google Play build; in the GitHub (`foss`) build, if you sign up for an account on a Silo server, your email address goes only to that server. Hosted diagnostics reports leave your device only when you review and send one; if you choose **My Silo Server** with **Always send**, reports upload automatically to your own server. When hosted diagnostics is the selected destination (the default), the app checks collector capabilities at startup without sending account or server data. Optional Device Setup Transfer and Pro backup-code payloads go encrypted over HTTPS to `https://codes.beaconops.io` only when you start them. In the Play build, Google handles optional Grainwave Pro payments and purchase records; no purchase data goes to the developer.

## What Grainwave handles and why

- **Server addresses and library content.** You enter the address of a Silo server you run or are allowed to use. The app fetches your movies, shows, music, books, and Live TV guide from that server and its gateway. Your watch history, favorites, requests, and Live TV reminders, follows, and DVR schedules stay on those servers under your server account. Live TV team follows are stored on the gateway for your account, while channel group reorder and rename overrides stay on this device only and are never uploaded or included in transfers or backups.
- **Sign-in tokens.** Usernames, passwords, and access and refresh tokens live in encrypted on-device storage (EncryptedSharedPreferences). They go only to the server you sign in to.
- **Email address (sign-up, GitHub `foss` build only).** Account creation is not available in the Google Play build. In the GitHub (`foss`) build, if you create a new account through sign-up with an invite code (`SignupScreen`/`SignupViewModel` on phone, `TvSignupScreen`/`TvSignupViewModel` on TV, shared `AuthRepository.signup`), first-admin server setup, or accepting an emailed invitation, the email address you enter is sent—together with your username, password, and invite code where applicable—only to the Silo server you configure. It is never sent to the developer.
- **Push notifications (phone only).** The phone app uses Firebase Cloud Messaging, so Google sees a Firebase installation ID and the push token the app registers with your server. The app registers that token only with the server you sign in to, and it retires the registration when you sign out or remove the server. The TV app has no push registration.
- **Voice search (TV only).** The TV app holds the RECORD_AUDIO permission so it can call the device's speech recognition service on Google TV, where the system voice activity cannot return a result. Audio goes to the device's system speech-recognition service only when you tap voice search. Grainwave never records or stores audio itself. The phone app uses the system speech recognizer the same way and needs no microphone permission.
- **Android TV Watch Next and guide preview (TV only).** The TV app writes Watch Next and EPG preview entries only to the on-device Android TV provider, so they appear in the system rows and guide on that device. Nothing is sent to the developer.
- **Chromecast (phone only).** The phone app can cast to Chromecast receivers through Google Cast. Casting connects your phone to the receiver you pick and streams from your server.
- **Device-to-device control.** The apps can pair with each other and with Roku players on your local network (the SiloCast device remote) to hand off playback. This stays on your network.
- **Grainwave Pro purchases (Play build only).** The `play` build uses Google Play Billing for the optional Grainwave Pro subscription and lifetime purchase. Google handles payment and purchase records under Google's policies. The app checks entitlement client-side from your Google account's purchases and stores a local cached Pro state on this device. There is no account with the developer and no entitlement server, and no purchase data is sent to the developer. The GitHub (`foss`) build has no billing library and unlocks all features.
- **Downloads.** Files you download are stored on your device so you can play them offline and open them in other apps.
- **Diagnostics.** Settings includes a diagnostics page. You pick the destination: the hosted Silo Diagnostics collector (`https://diagnostics.siloserver.org`, the default) or **My Silo Server**.
  - **Hosted collector (default):** Reports stay on your device until you review and send one (`allowsAutomaticUpload = false`); hosted reports are never uploaded automatically. At app startup, while the hosted collector is the active destination, the app calls `GET https://diagnostics.siloserver.org/v1/capabilities` to check collector availability, upload limits, and the current notice version. That lookup sends only an anonymous product `User-Agent` and carries no cookies, auth headers, profile headers, server URL, or installation ID. When you send a hosted report, the app registers a pseudonymous installation credential (ID and token, app ID `us.beaconops.grainwave`, not linked to your server account) stored in encrypted on-device storage. Hosted reports may be kept for up to 30 days. Deleting a sent hosted report removes its local evidence and permanently deletes the hosted copy.
  - **My Silo Server (self-hosted):** Reports go only to the Silo server you configured. You can review and send each report manually, or set consent to **Always send**—in that mode, reports upload automatically in the background (via WorkManager) to your own Silo server (`allowsAutomaticUpload = true`). Automatic upload is never available for the hosted collector.
  - **What reports contain:** App version and build, Android version, device model, crash details, and the logs you reviewed (or captured when **Always send** is enabled for your own server). Reports omit your username, email, profile, server address, and playback session IDs. Reports waiting on your device expire after 7 days (the default retention for self-hosted and unsent reports).
- **Artwork.** Some artwork URLs point at TMDB's image service (image.tmdb.org), so loading that artwork contacts TMDB. Sports team artwork loads directly from ESPN's image host (a.espncdn.com), so loading that artwork contacts a.espncdn.com, which sees your device's IP address and the image requested. Your server supplies the rest.
- **Unencrypted connections.** `network_security_config.xml` sets `<base-config cleartextTrafficPermitted="true" />` so plain HTTP is permitted for Silo servers and Live TV sources you configure yourself, including servers on your local network that have no TLS certificate. HTTPS is enforced only for BeaconOps first-party domains (`beaconops.io` and its subdomains) and for hosted diagnostics (`diagnostics.siloserver.org`). Because plain HTTP is allowed for user-configured servers and sources, not all app traffic is guaranteed to be encrypted in transit; anything you stream or send over plain HTTP to those servers or sources can be seen by others on that network. Use HTTPS where you can.

## Direct sources you add yourself

Grainwave ships no channels, playlists, or streams. You can add a live source yourself, as a Playlist (M3U) source with an optional XMLTV guide. You add only sources you own or have the right to use.

- The app stores the credentials for a direct source only on this device. It encrypts them with the Android Keystore.
- The app sends those credentials only to the host you configured for that source. It never sends them to the developer.
- Device backup excludes direct-source credentials.
- The app deletes the credentials together with the source when you delete the source.
- The cleartext HTTP allowance above applies to direct sources you add yourself: anyone on the network can read traffic you send over plain HTTP to those sources, including a playlist address. It does not apply to the HTTPS-enforced first-party and hosted diagnostics domains named above.
- When you send a source from your phone, the phone sends it only to your own TV. The TV accepts it only after you confirm on the TV.

## Device Setup Transfer (optional)

Device Setup Transfer is off unless you start it yourself on the device that holds your setup.

- When you explicitly choose **Transfer setup with code**, Grainwave encrypts your selected setup configuration on your device using a randomly generated split code (`PBKDF2-HMAC-SHA256` + `AES-256-GCM`). The selected configuration is your Silo server address, Live TV preferences, and the list of channels and groups you have hidden. Direct M3U playlist/EPG settings are included only if you opt in to include them.
- Grainwave never includes Silo account tokens, passwords, local-file sources, TLS pins, the Live TV PIN, Keystore-vault credentials, or auth headers (`Authorization`/`Cookie`) in a transfer code. Opting in to M3U transfer includes encrypted playlist/EPG URLs that may embed query tokens.
- Only the short lookup ID, cryptographic salt, and opaque ciphertext are uploaded over HTTPS to `https://codes.beaconops.io`, operated by BeaconOps behind Cloudflare. BeaconOps cannot decrypt the payload and does not log lookup IDs or payloads.
- Encrypted blobs are stored temporarily, from 15 minutes to 24 hours (default 1 hour). They are automatically hard-deleted as soon as they expire or reach their redemption limit: 1 use by default, up to 5 uses (capped at 2 uses when M3U sources are included). You can also delete a code early at any time with **Revoke code**.
- Cloudflare and the transfer server process your IP address briefly for rate limiting and abuse prevention.

## Backup and restore (optional, Pro)

Grainwave makes a backup only when you choose **Create backup**. Restoring a backup never needs Pro.

- A backup holds your Silo server address, Live TV preferences, favorites, channel order, hidden channels and groups, favorites lists and custom groups, and your guide look. Direct M3U playlist/EPG settings are included only if you leave **Include playlist sources** on; their addresses may contain logins.
- A backup keeps the same exclusions as Device Setup Transfer: no Silo account tokens, passwords, local-file sources, TLS pins, the Live TV PIN, Keystore-vault credentials, or auth headers.
- Grainwave encrypts the backup on your device with a passphrase you choose (`PBKDF2-HMAC-SHA256` + `AES-256-GCM`). The passphrase never leaves your device and cannot be recovered; without it the backup cannot be opened.
- On phone you save the backup as a file wherever you pick with the system file picker. Grainwave does not upload it.
- If you choose **Send to a TV with a code**, the already-encrypted backup goes through the same `https://codes.beaconops.io` relay as Device Setup Transfer, wrapped in a second code. The relay receives only the proof-of-work challenge response, lookup ID, salt, TTL/redemption limit, and opaque ciphertext (plus your transient IP address for rate limiting)—no installation ID is sent to `codes.beaconops.io`. The relay's limits, expiry, and **Revoke code** apply as described above.

## What Grainwave does not do

- No ads.
- No sale or sharing of personal data. Grainwave Pro is sold only through Google Play Billing in the Play build; the developer receives no purchase data.
- No developer-operated analytics or crash-reporting SDK. The Google services in the build are Firebase Cloud Messaging (phone only, for notifications you enable by signing in), Google Cast (phone only, when you cast), and, in the Play build only, Google Play Billing.
- The TV app includes no Firebase code.

## Children

Grainwave has no children's content of its own. In Live TV you can hide channels and channel groups so they do not appear or play, and set a Live TV PIN that protects the hidden-channel list and source settings. The hidden list stays on your device unless you send it with Device Setup Transfer or put it in a backup. Only a salted hash of the PIN is stored, on your device, and the PIN is never transferred or sent anywhere. The PIN is a convenience, not a security boundary: clearing the app's data removes it. For stronger controls, use your server's profile restrictions and the Google Play family settings. Child profiles are excluded from the in-app diagnostics flow.

## Retention and deletion

- Your library data lives on your server. BeaconOps does not operate Grainwave user accounts and holds no user account data; there is no developer-hosted account to delete. Deleting your account or server-side data is done through your self-hosted Silo server operator, not through this app.
- Uninstalling the app or clearing its data removes everything the app stored on the device: sign-in tokens, push registration, downloads, cached Pro state, and unsent diagnostic reports. A Play purchase itself stays on your Google account under Google's records.
- Sent hosted diagnostic reports can be deleted from the diagnostics page, which also deletes the hosted copy.
- Device Setup Transfer and backup-code blobs at `https://codes.beaconops.io` are automatically hard-deleted when they expire or reach their redemption limit, and you can delete one early at any time with **Revoke code**.

## Changes

Material changes to this policy will be committed to this file with a new effective date before the app version that implements them ships.

## Contact

Questions about this policy or about Grainwave belong in GitHub Issues at https://github.com/ccoggle-ui/grainwave/issues. For data held by a server, contact that server's operator: only they can access or delete it.
