# Name clearance: "Grainwave" / `app.grainwave`

Date: 2026-12-02
Scope: the display name **Grainwave** and the Android application id **`app.grainwave`**, checked
against the stores and the register.

> **Update 2026-12-02:** the owner confirmed **`us.beaconops.grainwave`** as the application id
> after this check. The `app.grainwave` rows below are the record of the task-2 search and its
> finding that the proposed id was free; they are superseded for the id. The name findings and the
> reservations still apply. See `docs/fork/identity-audit.md` (task 3).

Result under that task's rule: **CLEAR**. No live app named exactly Grainwave exists in a media/TV
category, and the only registered GRAINWAVE trademark is in beverages (IC 032), outside the four
software/media classes the rule tests. The proposed application id was unclaimed on Google Play.

This is a name-availability check, not legal clearance and not legal advice. It records what each
source returned on the date above. The reservations in *Limits and reservations* stay with the name
and need the owner's decision; the rule does not block on them.

## History: the previous name, Silage, was blocked

Task 2 first ran for **Silage** / `app.silage` on 2026-12-02 and returned **BLOCKED**. GitHub hosts
`evman/silage`, a public, actively maintained, shipped application named exactly Silage in the
media/TV category: "An unofficial Silo client for Linux - a fullscreen home-theater app for Silo
media servers." It had 16 releases, the latest v0.8.0 on 2026-12-01, with Windows and Linux
installers and package repositories. The Silage package id was free and no registered mark named
Silage sat in the software classes, but the plan's rule blocks on a live exact-name media/TV app.

Per the clearance criteria, the owner chose **Grainwave** instead. That block is the reason this document no longer clears the prior name and must not be read as clearing it.

## Sources

| # | Source | Query | Observed result | URL | Reachable |
|---|--------|-------|-----------------|-----|-----------|
| 1 | Google Play package | `app.grainwave` | HTTP **404**, page body "Not Found". Control: `org.siloserver.silo` returned **200**, so the 404 is a real miss, not a blocked request. | https://play.google.com/store/apps/details?id=app.grainwave | yes |
| 2 | Google Play search | `grainwave`, apps, `hl=en&gl=US` | HTTP 200. Page 1 returned 28 app ids; **no app titled "Grainwave"**. Results are fuzzy "wave" apps (Wavey, Brainwave, StageWave, Waveframe, …); the nearest grain-themed hit is **Grainstorm** (`me.rocks.grainstorm`, sound-design app), not an exact name. | https://play.google.com/store/search?q=grainwave&c=apps&hl=en&gl=US | yes |
| 3 | Google Play developer page | `id=Grainwave` | HTTP **404**, no developer account under that name. | https://play.google.com/store/apps/developer?id=Grainwave | yes |
| 4 | F-Droid | `grainwave`, lang=en | Page text: "It looks like F-Droid does not have any apps matching your search string "grainwave"". No matches. | https://search.f-droid.org/?q=grainwave&lang=en | yes |
| 5 | GitHub repository search | `grainwave` via `api.github.com/search/repositories` | **7 repositories total**, none a media/TV app. Exact-name hits: `AnCarsenat/grainwave` (VST3/CLAP audio plugin, Rust, pushed 2026-11-18) and `raagulmanoharan/GrainWave` (JavaScript, no description). Plural/compound hits: `TurpinL/Grainwaves` (hardware granular synth), `kennelvy/GrainWaves`, `kicka5h/grainwave-cereal-company`, `AyanRoy02/chips-classification-grainwaves`, `greenschole-blip/grainwave-assets`. No repo named Grainwave is a TV/media client or ships a store app. | https://api.github.com/search/repositories?q=grainwave | yes |
| 6 | GitHub user/org and scoped search | `users/grainwave`; `grainwave org:Silo-Server`; `grainwave in:name tv`; `grainwave in:name media` | User `grainwave` exists (id 8355741) with **0 public repos**; `orgs/grainwave` is 404. No repository in the `Silo-Server` org matches; no repo named `grainwave` has "tv" or "media" in its name. | https://api.github.com/users/grainwave | yes |
| 7 | Apple App Store (iOS/tvOS index) | `term=grainwave`, `entity=software`, `country=us` via `itunes.apple.com/search` | 20 fuzzy results, **no app titled "Grainwave"** (Roon, EZMP3, CloudWave, GrainProc, Grain marketing apps, radio apps). No exact or near-exact name. | https://itunes.apple.com/search?term=grainwave&entity=software&limit=25&country=us | yes |
| 8 | Apple Mac App Store index | `term=grainwave`, `entity=macSoftware`, `country=us` | 1 fuzzy result ("n-Serve"). No Grainwave app. | https://itunes.apple.com/search?term=grainwave&entity=macSoftware&limit=25&country=us | yes |
| 9 | USPTO trademark search (official Trademark Search UI, tmsearch.uspto.gov) | Wordmark `grainwave`, all statuses | **Result 1 of 1.** Wordmark **GRAINWAVE**, serial **88340551**, registration **6868554**, filed 2019-03-14, registered 2022-10-11, status **LIVE / REGISTERED**, principal register, standard-character claim. Class **032 only**: "Non-alcoholic malt beverages not containing THC, cannabis, or cannabis extract." Owner **CERIA, Inc.** (Delaware). No IC 009/038/041/042 record and no pending application under this wordmark. | https://tmsearch.uspto.gov/search/search-results ; https://tsdr.uspto.gov/#caseNumber=88340551&caseSearchType=US_APPLICATION&caseType=DEFAULT | yes |
| 10 | USPTO spaced variant | Wordmark `grain wave` | 8,390 results, but the UI tokenizes into `grain OR wave`, so the count is not an exact-phrase test. The relevance-ranked top of the result set is **#1 THE NEXT GRAIN WAVE** (serial 78097613, IC 030, live) and **#2 GRAINWAVE** (serial 88340551, IC 032, live), then dead GRAIN marks (IC 042, IC 009, IC 041). No exact two-word "GRAIN WAVE" mark appears ahead of them. Wildcard probe `grainwav*` returned **"No results found"** — the UI does not support `*`, so it proves nothing. | https://tmsearch.uspto.gov/search/search-results | yes, with the limitation in *Limits* |
| 11 | Web search (corroboration) | `"Grainwave" app`, `site:play.google.com "grainwave"` | No store listing named Grainwave. Hits are Ceria's Grainwave beer, a Russian grain trader (`grainwave.ru`), an ag-tech "Grainwave" dashboard, the GRAINWAVE music artist, and the 1999 `GrainWave 3` Mac software synthesizer. | — | yes |
| 12 | Direct site probe | `grainwave.app`, `grainwave.com` | Both **live**. `grainwave.app` is titled "Home Page - GrainWave" (© 2023, privacy page, no product detail); `grainwave.com` is an ag-tech site titled "Grain Wave". The `.app` domain, not a Play listing, is what occupies the `app.grainwave` reverse-domain idea. | https://grainwave.app ; https://grainwave.com | yes |
| 13 | Existing software named GrainWave | Macintosh Repository page | **GrainWave 3.0.1** — "a real-time, software synthesizer for Power Macintosh (PPC) computers", author Michael Berry, year 1999, distributed as abandonware (also cited as "Grainwave (Berry 2002)" in the NIME reader). Exact software name, but discontinued PowerPC shareware, not a live media/TV app and not in a store. | https://macintoshrepository.org/20675-grainwave-3-0-1 | yes |

## Findings

### The one exact registered mark is in class 032, not the software classes

USPTO holds exactly one record whose wordmark is GRAINWAVE: Ceria, Inc.'s registration 6868554
(serial 88340551), live since 2022-10-11, covering non-alcoholic malt beverages in **IC 032** only.
There is no GRAINWAVE registration or pending application in IC 009, 038, 041 or 042, and no
second-class coverage on the record. Task 2 blocks on a registered mark in those four classes or in
a media/TV app category; this mark is in neither.

The registration is real and current, though: the record shows a §8 (6-year) declaration still to be
filed and an earliest renewal date of 2027-10-11. The word is therefore a registered brand in
beverages, not a free string.

### No live app named Grainwave in any searched store

- Google Play: no listing titled Grainwave on the search page, no `app.grainwave` package, no
  developer account called Grainwave. `app.grainwave` is free, proven by the 404 against a 200
  control.
- F-Droid: explicit "no apps matching" message.
- Apple App Store: Apple's search API returns 20 fuzzy matches for iOS/tvOS and 1 for macOS; none is
  named Grainwave.
- GitHub: 7 repositories, none a media/TV app. The only exact-name code projects are small audio
  tools (below), not store apps.

### Close matches, and why each one is not an exact media/TV app

| Name | What it is | Where | Status | Exact? | Blocks under task 2? |
|------|------------|-------|--------|--------|----------------------|
| GRAINWAVE | US registration 6868554, IC 032, non-alcoholic malt beverages | USPTO; Ceria, Inc. | Live/registered | yes | No — class 032, not 009/038/041/042, not an app |
| GrainWave 3.0.1 | PowerPC software granular synthesizer (1999) | Macintosh Repository | Discontinued abandonware | yes | No — not live, not a store app, not media/TV |
| `AnCarsenat/grainwave` | VST3/CLAP granular audio plugin, Rust | GitHub | Active, 1 star, no store listing | yes | No — audio plugin repo, not a media/TV app |
| `TurpinL/Grainwaves` | Daisy Patch SM hardware granular synth | GitHub | Active-ish (2023), 27 stars | no (plural) | No |
| THE NEXT GRAIN WAVE | Bakery goods mark, IC 030 | USPTO, LASCO LLC | Live/registered | no | No — different wording and class |
| Grainstorm | Sound-design Android app | Google Play (`me.rocks.grainstorm`) | Live | no | No — different name, not exact |
| GRAINWAVE (artist) | Music artist with an album "Interval" | Gaana/Spotify listings | Live | yes (stage name) | No — unregistered artist name, not an app; class 041-adjacent |
| Grainwave (ag-tech) | Supply-chain dashboard / startup division | temputech.com, TrueField | Live business | yes | No — not an app or a registered mark |
| `grainwave.app` | Live site titled "Home Page - GrainWave" | Web | Live | yes (domain) | No — no app-store listing; the package id is free |

### Package id: available, but proposed rather than final

`https://play.google.com/store/apps/details?id=app.grainwave` returns a plain "Not Found" page
(HTTP 404). The control request for the official Silo package returned HTTP 200 in the same session,
so the request path is not blocked. The id is unused as of this date.

The id is **proposed, not final**, because the matching `grainwave.app` domain is live under another
party's "Home Page - GrainWave" site (row 12). A reverse-domain application id normally mirrors a
domain the publisher controls, so the owner should confirm the id or claim a different one before
todo 3 writes it into the Gradle files. The Play namespace availability itself is not in doubt.

### Upstream Silo brand compatibility

`TRADEMARK.md` reserves "Silo" alone, "Silo[word]" (SiloTV, SiloPlay), "[word]Silo" (OpenSilo,
MySilo), misspellings and look-alikes (Sylo, Si1o), plus the product/component names (SiloRemote,
SiloMac). It tells forks to "give your client, plugin, or fork its own name, then mention Silo in the
tagline or description".

- **Grainwave contains no "silo" substring, no reserved pattern, no misspelling and no look-alike.**
  It is an independent word, which is the path the policy prescribes for forks.
- It collides with no Silo product or component name, and no repository in the `Silo-Server` GitHub
  org contains "grainwave".
- It is not wordplay on Silo, so the "wordplay" exemption is irrelevant; no permission is needed for
  the name itself.
- The plan's identity stays compliant if it keeps the referential tagline ("Grainwave — a Silo
  client with Live TV. Based on Silo (AGPL-3.0). Not affiliated with Silo Media L.L.C."), ships its
  own icon, and never uses the Silo logo or wordmark as its identity. The planned wheat-stalk +
  play-triangle icon does not reproduce the Silo mark; the policy allows the Silo colours and motif
  in the interface but not in the logo, so the icon must not embed the three-bar mark.
- Do not form "Grainwave Silo", "SiloGrainwave" or any join of the two names.

## Limits and reservations

These do not block under task 2, but they are not resolved by it:

- **A live US trademark exists in beverages.** GRAINWAVE is registered to Ceria, Inc. in IC 032. The
  classes differ and no app is involved, but the owner is not the only user of the word in commerce.
- **The name is in use in audio software.** `AnCarsenat/grainwave` is an active VST3/CLAP plugin and
  `GrainWave 3.0.1` is a 1999 Macintosh synthesizer; a music artist also performs as GRAINWAVE. None
  is a media/TV app or a registered software mark, but the name is not unique in software or music.
- **Both domains are taken.** `grainwave.app` and `grainwave.com` are live sites, which affects
  branding and the reverse-domain id (above). No Play listing is involved.
- **Spaced variant not conclusively isolated.** USPTO's search bar treats `grain wave` as
  `grain OR wave` (8,390 records), and `*` wildcards are not supported. The strongest available
  reading: an exact two-word GRAIN WAVE would rank above "THE NEXT GRAIN WAVE" (which it did not —
  that compound was #1), and the one-token query `grainwave` returns exactly one record. A
  low-relevance spaced registration is unlikely but not formally excluded.
- **USPTO data is the US register only.** No EUIPO, UKIPO, WIPO, state or common-law search was run;
  the plan did not ask for them.
- **Store searches are index-based.** Google Play search is fuzzy and region-limited (`gl=US`); a
  listing ranked below page 1 under a different title could be missed. The authoritative part for
  the id itself is the 404 check. Apple's search API covers the US storefront only. F-Droid search
  covers the main repository.
- **GitHub search covers repository names and descriptions only**, not every file or private
  project.
- **Pending/opposition activity** cannot be inferred from a search result; TSDR and the assignment
  record would have to be read for a formal opinion.
- Nothing here is legal advice or a formal clearance opinion.

## Verdict

Verdict: CLEAR

Reason: no live app named exactly Grainwave exists on Google Play, F-Droid, the Apple App Store or
GitHub in a media/TV category, and the only registered GRAINWAVE mark (USPTO 6868554, Ceria, Inc.)
is in IC 032 for non-alcoholic beverages — outside IC 009/038/041/042 and not a media/TV app. The
Play package `app.grainwave` returns 404 against a 200 control. Silo's trademark policy is satisfied
because Grainwave is an independent name with no "Silo" element, reserved pattern or look-alike.

This verdict applies the task-2 rule only. It is not legal clearance. The live beverage mark, the
existing audio software, the artist, the taken domains and the search limits above remain for the
owner's decision.
