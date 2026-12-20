# Grainwave

Grainwave - a Silo client with Live TV, based on Silo

Grainwave is an Android phone and Android TV app. It runs everything the Silo client does and adds live television, sports, and recordings. A small self-hosted gateway connects it to your Dispatcharr server and your Silo account.

> Grainwave is not affiliated with or endorsed by Silo or Silo Media L.L.C. It is an independent client, and it ships no TV channels or media. You connect it to servers you run or are allowed to use.

## What it does

Live TV appears as a tab once the app finds a gateway your account can use. The gateway is turned on per user by the server admin.

- **Guide.** The TV guide is a full EPG grid with a preview pane and a now-line. The phone guide shows a channel list with now and next, plus a compact grid.
- **Mini-guide and channel zapping.** A mini-guide overlays the TV player, and channel up and down works on both devices. The phone player has a channel sheet.
- **Group rail.** On TV, a collapsible rail filters channels by Favorites, All, or a Dispatcharr group. Channel order is editable.
- **Search.** Search finds channels by name and programmes in the next 48 hours.
- **Sports.** A sports hub, game detail screens, and a multi-day calendar work on both TV and phone.
- **Reminders and team follows.** You can set programme reminders and follow teams. TV shows a "starting now" banner.
- **DVR recordings.** You can schedule a recording from the guide or from a programme, then watch the scheduled, in-progress and completed recordings. Playback can seek. Each user sees only their own recordings.
- **Multi-view on TV (Pro in the Play build).** You can watch 2 to 4 channels at once. The number depends on the device's hardware decoders and your stream limit.
- **Picture-in-picture on phone.** The live player can shrink into a picture-in-picture window.
- **Synced favorites and order.** Favorites, channel order, follows and reminders sync through the gateway, so they match across phone and TV.
- **Per-user access.** Each Silo user gets their own Dispatcharr user, stream limit and API key, managed from the gateway's admin page.

Everything else in the app comes from upstream Silo: movies, shows, music, audiobooks, downloads and the rest of the library.

## Requirements

- A Silo server that Grainwave can reach. Grainwave signs in through it.
- Dispatcharr 0.34 or newer. Recordings were checked against 0.34.1.
- Optional: Teamarr, for sports event channels.
- The gateway runs in Docker as a separate companion service. See [grainwave-gateway](https://github.com/ccoggle-ui/grainwave-gateway) for setup.
- Android 7.0 or newer on a phone or Android TV.

## Install

Builds are published on [GitHub Releases](https://github.com/ccoggle-ui/grainwave/releases). Grainwave uses the app ID `us.beaconops.grainwave`, so it installs next to the Silo app and does not replace it.

### Phone with Obtainium

If you use [Obtainium](https://github.com/ImranR98/Obtainium), open this link on the phone:

```text
obtainium://add/https://github.com/ccoggle-ui/grainwave
```

Obtainium may ask which APK to use. Choose the phone build.

### Android TV or Google TV with Downloader

1. Install Downloader by AFTVnews from the Play Store on the TV.
2. Open the latest release on GitHub Releases in a browser on another device. Copy the link to the TV APK from the release's assets.
3. Open Downloader, enter that link, and start the download.
4. When the download finishes, choose Install.
5. If Android asks, allow Downloader to install apps, then install again.

## Build from source

You need JDK 21 and the Android SDK. Each command runs from the repo root:

```sh
./gradlew :androidApp:assemblePlayDebug      # phone APK (Play flavor)
./gradlew :androidApp:assembleFossDebug      # phone APK (GitHub/sideload flavor)
./gradlew :androidTvApp:assemblePlayDebug    # TV APK (Play flavor)
./gradlew :androidTvApp:assembleFossDebug    # TV APK (GitHub/sideload flavor)
./gradlew :androidApp:installPlayDebug       # install Play phone build on a connected device
./gradlew :androidTvApp:installPlayDebug     # install Play TV build on a connected device
./gradlew test                               # unit tests
```

Run heavy Gradle builds through `remote-pytest route -- ./gradlew ...` from the repo root; it picks the build host. See [AGENTS.md](AGENTS.md).

## Privacy

Grainwave connects only to Silo servers you choose. It has no ads and no developer-operated analytics or crash reporting. The free tier keeps everything else in the app; the optional paid tier, Grainwave Pro, unlocks six shipped features: multi-view on TV, frame-rate matching on TV, multiple favorites lists and custom groups, remote shortcuts on TV, guide customization, and full encrypted backup and restore. Pro is sold in the Play build through Google Play Billing as a yearly subscription with a 7-day free trial (`pro_yearly`) or a lifetime one-time purchase (`pro_lifetime`); either one unlocks Pro on phone and TV for the same Google account, because phone and TV share one Play listing. Prices are set in Play Console.

The separate GitHub (`foss`) build includes all features unlocked, has no billing library, and shows a GitHub-build-only "Support development" link (which does not appear in the Play build). All code is AGPL-3.0-or-later in this public repository. In the Play build, Google Play Billing handles payment and purchase records under Google's policies; the app stores a local cached Pro state and sends no purchase data to the developer. The full policy is in [PRIVACY.md](PRIVACY.md), published at <https://github.com/ccoggle-ui/grainwave/blob/main/PRIVACY.md>.

## Docs

- [docs/](docs/) maps the rest of the documentation.
- Planning a store release? Start with [docs/play-store-listing.md](docs/play-store-listing.md).

## Gateway

The gateway is a separate companion service in its own repository at [grainwave-gateway](https://github.com/ccoggle-ui/grainwave-gateway). Setup, configuration and the admin page are documented there.

## Source and license

Grainwave is licensed under `AGPL-3.0-or-later`. See [LICENSE](LICENSE), [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md), [NOTICE.md](NOTICE.md) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

The source for the apps is in this repository, at <https://github.com/ccoggle-ui/grainwave>. The gateway source is in <https://github.com/ccoggle-ui/grainwave-gateway>, and the gateway serves its own source offer at `/livetv/source` (redirecting to `GRAINWAVE_SOURCE_URL`) to meet AGPL section 13.

Grainwave's fork rules and the list of changes to upstream files are in [docs/fork/FORK.md](docs/fork/FORK.md).

Grainwave's name and marks are not covered by the code license. See [TRADEMARK.md](TRADEMARK.md).

## Credits

- **Silo** and its contributors, from `Silo-Server/silo-android`. The app is based on Silo.
- **ultra-tv** (MIT), by the Ultra TV contributors. Its guide cache design and sport matching logic inspired parts of the Live TV code.
- **headentclient** (MIT), by Juraj Chudý. Its EPG group rail design inspired the TV group rail.
- **Dispatcharr**, which supplies channels, the guide and recordings.
- **Teamarr**, which optionally supplies sports event channels.
- **ESPN**, whose public scoreboard data feeds the sports schedule.
- AerioTV and OwnTV were studied for ideas only. No code from either project is included.
- Live TV code ported from the author's own JellyLive and W-Live TV work, relicensed for this project.
