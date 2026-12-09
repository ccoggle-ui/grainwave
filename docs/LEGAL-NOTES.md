# In-App Legal Notices (Developer TODO)

The repo ships its legal text ([LICENSE](../LICENSE),
[PLATFORM-EXCEPTION.md](../PLATFORM-EXCEPTION.md),
[NOTICE.md](../NOTICE.md),
[THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md),
[TRADEMARK.md](../TRADEMARK.md)), but the app's Settings → About pages do
not yet surface all of it. This file tracks the gap. It is a developer
checklist, not user documentation.

## Gaps

1. **No AGPL text or no-warranty notice in the app.** About shows the app
   version and a source-code row, but no license text and no warranty
   disclaimer matching the license terms.
2. **No bundled third-party notices screen.** `THIRD_PARTY_NOTICES.md`
   (FFmpeg AAR, libass, libdovi, TMDB logo, Lucide icons, Inter/Outfit
   fonts, Gradle wrapper) has no in-app counterpart.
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

## Suggested work

- Add an About → Legal screen on phone and TV that shows the AGPL
  license text (or its key permissions, conditions, and the no-warranty
  statement) plus the bundled notices from `THIRD_PARTY_NOTICES.md`.
Close this file once the Legal screen ships. The privacy URLs above are
fixed; the remaining gaps are items 1 and 2.
