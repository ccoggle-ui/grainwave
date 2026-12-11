# In-App Legal Notices (Developer Status)

The repo ships its legal text ([LICENSE](../LICENSE),
[PLATFORM-EXCEPTION.md](../PLATFORM-EXCEPTION.md),
[NOTICE.md](../NOTICE.md),
[THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md),
[TRADEMARK.md](../TRADEMARK.md)). All four in-app legal notice gaps are now
implemented across phone and Android TV.

## Status

1. **AGPL summary and no-warranty notice in the app — done.** Both phone
   (`androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/LegalNoticesScreen.kt`,
   strings in `androidApp/src/androidMain/res/values/strings_legal.xml`,
   wired from `SettingsScreen.kt` under About) and Android TV
   (`androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/TvLegalNoticesDialog.kt`,
   strings in `androidTvApp/src/androidMain/res/values/strings_legal.xml`,
   wired from `TvSettingsScreen.kt` under Server → About) now open a
   **Legal & Open-Source Notices** screen showing the AGPL-3.0-or-later
   summary, Silo Platform Library Exception, AGPLv3 §§15–16 no-warranty and
   limitation-of-liability notice, trademark notice, privacy policy link, and
   public repository URL (`https://github.com/ccoggle-ui/grainwave`).
2. **Bundled third-party notices screen — done.** The same phone
   (`LegalNoticesScreen.kt`) and Android TV (`TvLegalNoticesDialog.kt`,
   with D-pad focusable notice cards for full remote scrolling) screens list
   third-party attributions covering upstream Silo Android, Media3/ExoPlayer
   and the LGPL-only FFmpeg decoder AAR, `libass`/`ass-media`, `libdovi`,
   `ultra-tv` and `headentclient`, Ktor, Kotlinx, OkHttp, Koin, Coil,
   Tink-Android, Bouncy Castle, ZXing, AndroidX/Compose/Room/DataStore/WorkManager,
   Haze/Jsoup/kxml2, Lucide icons, Inter and Outfit fonts, the TMDB logo
   trademark notice, phone platform libraries under the AGPLv3 §7 exception,
   and the Gradle wrapper.
3. **Privacy row — done.** The phone and TV privacy rows (and the phone
   Diagnostics and TV diagnostics privacy surfaces that share the same
   constants) now open this repo's [`PRIVACY.md`](../PRIVACY.md),
   published at
   `https://github.com/ccoggle-ui/grainwave/blob/main/PRIVACY.md`,
   instead of Silo's policy. Grainwave's policy covers the diagnostics
   destination and retention, so the shared constants were repointed
   rather than kept as a separate Silo-service link.
4. **Diagnostics privacy dialog — done.** The TV privacy dialog and the
   hosted-diagnostics footer now show the same Grainwave policy URL
   (item 3).

## Completed

All items above (1–4) are implemented in-app on phone and Android TV. Keep
`androidApp/src/androidMain/res/values/strings_legal.xml` and
`androidTvApp/src/androidMain/res/values/strings_legal.xml` in sync whenever
bundled dependencies or `THIRD_PARTY_NOTICES.md` / `NOTICE.md` change.
