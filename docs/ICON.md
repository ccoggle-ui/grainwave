# Grainwave Brand Assets & Iconography

SPDX-License-Identifier: `AGPL-3.0-or-later`

Grainwave is an independent fork of [Silo](https://github.com/Silo-Server/silo-android) (`AGPL-3.0-or-later`) with Live TV support. In accordance with [`TRADEMARK.md`](../TRADEMARK.md) ("Brand assets are not under the AGPL" and "Forks must rebrand"), all Silo brand identity assets have been removed or replaced with original Grainwave artwork and branding.

---

## Visual Identity

- **Monogram:** A curved amber wheat-stalk with five kernels framing a rounded play triangle — an original silhouette distinct from Silo's vertical four-piece stacked mark.
- **Palette:**
  - Amber primary mark: `#E0A526`
  - Charcoal background: `#1C1F24` (`@color/grainwave_icon_background`)
  - Wordmark ink on dark surfaces: `#F4F5F7` (`Outfit` SemiBold vector outlines; SIL Open Font License, font file shipped in `res/font/outfit_semibold.ttf`)
  - Monochrome themed-icon tint mask: `#FFFFFF` on transparent
- **Adaptive safe zone:** All foreground and monochrome vector paths sit inside a `32.2dp` radius around `(54, 54)` in a `108dp × 108dp` viewport (Android adaptive icon safe zone radius is `33dp`, diameter `66dp`), ensuring no clipping under circle, squircle, or rounded-square launcher masks.

---

## Grainwave Asset Inventory (`AGPL-3.0-or-later`)

### Phone App (`androidApp/src/androidMain/res/`)

| Resource | Type | Spec |
| --- | --- | --- |
| `mipmap-anydpi-v26/ic_launcher.xml` | Adaptive icon | References `@drawable/ic_launcher_background` + `@drawable/ic_launcher_foreground` |
| `mipmap-anydpi-v33/ic_launcher.xml` | Adaptive + themed icon | Adds `<monochrome android:drawable="@drawable/ic_launcher_monochrome" />` |
| `drawable/ic_launcher_background.xml` | Vector | `108dp × 108dp`, solid `#1C1F24` |
| `drawable/ic_launcher_foreground.xml` | Vector | `108dp × 108dp`, `#E0A526` wheat-stalk + play-triangle monogram |
| `drawable/ic_launcher_monochrome.xml` | Vector | `108dp × 108dp`, `#FFFFFF` monogram for Material You themed icons |
| `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` | Raster (opaque RGB) | `48, 72, 96, 144, 192` px legacy launcher fallbacks |
| `drawable/grainwave_wordmark.xml` | Vector | `168dp × 40dp` (`202 × 48` viewport), amber monogram + white `"Grainwave"` wordmark |
| `values/colors.xml` | Color token | `grainwave_icon_background` (`#FF1C1F24`) |

### Android TV App (`androidTvApp/src/androidMain/res/`)

| Resource | Type | Spec |
| --- | --- | --- |
| `mipmap-anydpi-v26/ic_launcher.xml` | Adaptive icon | References `@drawable/ic_launcher_background` + `@drawable/ic_launcher_foreground` |
| `mipmap-anydpi-v33/ic_launcher.xml` | Adaptive + themed icon | Adds `<monochrome android:drawable="@drawable/ic_launcher_monochrome" />` |
| `drawable/ic_launcher_background.xml` | Vector | `108dp × 108dp`, solid `#1C1F24` |
| `drawable/ic_launcher_foreground.xml` | Vector | `108dp × 108dp`, `#E0A526` monogram |
| `drawable/ic_launcher_monochrome.xml` | Vector | `108dp × 108dp`, `#FFFFFF` monogram |
| `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` | Raster (opaque RGB) | `80, 120, 160, 240, 320` px legacy TV launcher fallbacks |
| `drawable/tv_banner.xml` | Vector | `320dp × 180dp`, `#1C1F24` charcoal field with centered monogram + `"Grainwave"` wordmark inside Fire TV `70..250` square safe area (`79.16..240.83`) |
| `drawable/grainwave_mark.xml` | Vector | `48dp × 48dp` (`60 × 60` viewport), amber monogram for setup step preview |
| `drawable/grainwave_wordmark.xml` | Vector | `168dp × 40dp` (`202 × 48` viewport), amber monogram + white `"Grainwave"` wordmark |
| `values/colors.xml` | Color token | `grainwave_icon_background` (`#FF1C1F24`) |

### Shared & Root (`android-shared/src/androidMain/res/` & `assets/`)

| Resource | Type | Spec |
| --- | --- | --- |
| `assets/icon.png` | Raster (RGBA) | `256×256` px rounded-squircle `#1C1F24` icon with `#E0A526` Grainwave monogram |
| `raw/startup_splash.mp4` | Video (H.264 High, `yuv420p`) | `1280×720 @ 30 fps`, 2.0 s Grainwave monogram reveal on `#000000` |
| `raw/startup_splash_hd.mp4` | Video (H.264 High, `yuv420p`) | `1920×1080 @ 60 fps`, 2.0 s Grainwave monogram reveal on `#000000` |
| `values*/strings_catalog.xml` | String catalog (39 locales) | `app_name` and 51 non-referential product strings updated to `Grainwave`; referential Silo server strings preserved |
| `values/strings_grainwave.xml` | Strings | About attribution footer and repository link labels |

---

## Retained Referential Asset (Trademark Exception)

One upstream Silo asset is retained **unmodified** in accordance with `TRADEMARK.md` ("Uses that are always fine — Showing the Silo logo or icon in a project that works with Silo"):

- `android-shared/src/androidMain/res/drawable-nodpi/silo_project_icon.png` — Copyright © 2026 Silo Media L.L.C. (all rights reserved; **not** under AGPL-3.0, covered by `android-shared/src/androidMain/res/NOTICE`).
  - **Usage:** Used solely by `MarqueeServerMark(..., siloIconFallback = true)` in `AccountsScreen`, `ChangeAccountScreen`, `TvChangeAccountScreen`, and `MarqueeServerChip` to represent a connected **Silo Server** when that server does not advertise a custom `mark_url`. It is never used as Grainwave's app icon, logo, or product identity.

---

## Brand Asset Audit (Deleted Upstream Files)

The following upstream Silo identity files (not licensed under AGPL-3.0 per `res/NOTICE`) were removed:

- `androidApp/src/androidMain/res/drawable/silo_wordmark.png` (replaced by `grainwave_wordmark.xml`)
- `androidApp/src/androidMain/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.png` (replaced by vector `drawable/ic_launcher_foreground.xml`)
- `androidTvApp/src/androidMain/res/drawable/silo_wordmark.xml` (replaced by `grainwave_wordmark.xml`)
- `androidTvApp/src/androidMain/res/drawable/silo_mark.xml` (replaced by `grainwave_mark.xml`)
- `androidTvApp/src/androidMain/res/drawable/tv_banner.png` (replaced by vector `drawable/tv_banner.xml`)
- `androidTvApp/src/androidMain/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.png` (replaced by vector `drawable/ic_launcher_foreground.xml`)
- `android-shared/src/androidMain/res/raw/startup_splash_lottie.json` (unused Silo startup animation)
- `android-shared/src/androidMain/res/raw/startup_splash.mp4` and `startup_splash_hd.mp4` (overwritten with original Grainwave H.264 splash animations)
- Upstream `androidApp/src/androidMain/res/mipmap-*/ic_launcher.png` and `androidTvApp/src/androidMain/res/mipmap-*/ic_launcher.png` (overwritten with Grainwave raster icons)
- Upstream `assets/icon.png` (overwritten with Grainwave 256×256 RGBA icon)

---

## Attribution & UI Seams

Both phone (`SettingsScreen.kt`) and TV (`TvSettingsScreen.kt`) About sections display:

> Grainwave — a Silo client with Live TV. Based on Silo (AGPL-3.0). Not affiliated with Silo Media L.L.C.

alongside links to:
- Source repository: `https://github.com/ccoggle-ui/grainwave`
- Upstream Silo Android repository: `https://github.com/Silo-Server/silo-android`

Kotlin UI files carrying `// GRAINWAVE-SEAM` markers for brand replacement (each ≤ 15 changed lines):
- `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/components/MainAppTopBar.kt`
- `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/components/marquee/MarqueeStage.kt`
- `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/auth/AuthComponents.kt`
- `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/settings/SettingsScreen.kt`
- `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/shell/TvTopMenuBar.kt`
- `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/components/marquee/TvMarquee.kt`
- `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/components/marquee/TvMarqueeSetupSteps.kt`
- `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/servers/TvChangeAccountScreen.kt`
- `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/settings/TvSettingsScreen.kt`
- `androidApp/src/androidUnitTest/kotlin/org/siloserver/silo/android/push/PushMessageHandlerTest.kt`
- `shared/src/commonTest/kotlin/org/siloserver/silo/model/subtitles/SubtitleSyncStateTest.kt`
- `androidTvApp/src/androidUnitTest/kotlin/org/siloserver/silo/tv/ui/theme/TvLauncherIconAssetsTest.kt` (seam-cap exception: 3 upstream tests totaling 78 lines directly read deleted Silo PNGs `ic_launcher_foreground.png` and `tv_banner.png`, so replacing them with non-weakened vector/crop assertions exceeds 15 lines; legacy mipmap tests and pixel helpers remain unmodified)
