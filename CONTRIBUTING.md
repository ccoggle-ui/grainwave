# Contributing to Grainwave

Thank you for your interest in contributing to Grainwave (`ccoggle-ui/grainwave`)!

Grainwave is a fork of [`Silo-Server/silo-android`](https://github.com/Silo-Server/silo-android). For fork-specific rules, seams, and Live TV architecture, see [docs/fork/FORK.md](docs/fork/FORK.md).

## Before you start

- **Large changes:** For major features, architectural changes, or large pull requests, please open an issue first to discuss the change before writing code.
- **Bug reports:** Use the [Bug report](.github/ISSUE_TEMPLATE/bug-report.yml) template and redact any tokens, credentials, or private server URLs.
- **Security issues:** See [SECURITY.md](SECURITY.md) — report vulnerabilities privately via GitHub's Security tab.

## Development setup

Read [README.md](README.md) for prerequisites and build commands, then read
[AGENTS.md](AGENTS.md) for the current product exposure, module ownership,
Grainwave Pro flavors, and testing guidance.

Build the debug applications with JDK 21 and an Android SDK:

```sh
./gradlew :androidApp:assemblePlayDebug :androidApp:assembleFossDebug
./gradlew :androidTvApp:assemblePlayDebug :androidTvApp:assembleFossDebug
```

A running Silo server is required for realistic authentication, browsing, and
playback validation. Do not commit SDK overrides, signing material, generated
build output, logs, or media fixtures.

## Validate your change

Run focused module tests while iterating. Before opening a pull request, run the
same checks as CI:

```sh
./scripts/test-check-build-supply-chain.sh
./scripts/check-build-supply-chain.sh
./gradlew testPlayDebugUnitTest testDebugUnitTest testReleaseUnitTest
./gradlew \
  :android-shared:lintDebug :androidApp:lintPlayDebug :androidTvApp:lintPlayDebug \
  :androidApp:lintVitalPlayRelease :androidTvApp:lintVitalPlayRelease
```

## Licensing & CLA

Grainwave is licensed under `AGPL-3.0-or-later` with the platform library additional permission in [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md) (see [NOTICE.md](NOTICE.md) for upstream and third-party notices).

- By submitting a contribution, you agree that your contribution is licensed under `AGPL-3.0-or-later` including the additional permission in [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md).
- No Contributor License Agreement (CLA) is required at this time; you retain copyright in your contributions.

## Upstream Contribution Guidelines

The sections below are inherited from upstream `Silo-Server/silo-android` for shared conventions, evidence, cross-client parity, and coding agents.

## Show visible changes

Every pull request needs evidence. For changes with no visible effect, give
the steps, build or commit and a short test or command result. Put the result
in a fenced code block under Evidence or link the private evidence page.

A pull request that changes what a user sees must show the change in its
Evidence section. In this repository that means Android phone and Android TV. A
change is visible when it alters any of these:

- layout, styling, copy, navigation, focus, empty and error states;
- which items a screen shows, or in what order: search results, home sections,
  recommendations, library browsing, collections, sorting, or filtering;
- what an item shows: titles, artwork, descriptions, ratings, badges, episode
  grouping, or availability;
- playback behavior a user notices, such as default audio or subtitle tracks,
  markers, controls, or resume position.

Provide evidence that fits the change:

- **Changes to a screen:** before-and-after screenshots of the same screen with
  the same data, one pair per affected surface. Add a short recording when
  motion, timing, focus movement, or a multi-step flow matters.
- **Every affected device:** the phone app lays out screens differently on a
  phone, a tablet, and a foldable, and the TV app has its own interface. For a
  phone app change, capture an Android phone, an Android tablet, and an Android
  foldable such as a Galaxy Z Fold or Pixel Fold, both folded and open. Add
  Android TV when the change reaches the TV app, which shared code under
  `android-shared/` usually does. Emulator captures are fine. To skip a
  device, say why the change cannot reach it.
- Name the device, the build or commit, and for a foldable whether it was
  folded or open, for each capture.
- **Changes nothing shows**, such as internal refactors, CI, or performance
  work: the steps you ran, the build or commit, and trimmed test or benchmark
  results that show the change does what the description says.

Capture against a test library or public-domain media where you can, and keep
passwords, tokens, and API keys out of every capture.

## Open the pull request

Use a Conventional Commit title, fill in the pull request template, explain
which surfaces are affected, paste the actual validation results, and call out
any server coordination. Read
the [AI-assisted contribution policy](https://github.com/Silo-Server/silo-server/blob/main/docs/ai-contributions.md)
and include its disclosure block.

### Cross-client parity

For behavior users can observe, check Apple, Android, Roku and Web. Record
each gap on the pull request’s `Other clients:` line. Link existing issues or
pull requests when available. Explain which clients already work, differ by
design or fall outside scope. Use `Other clients: N/A (no client-visible change)`
when appropriate.

Agents should open a separate issue only when explicitly asked. Open a paired
pull request only when authorized and after verifying the change there.
Keep private details and links out of public reports.

## Instructions for coding agents

Coding agents must read [AGENTS.md](AGENTS.md) before changing the repository
(`CLAUDE.md` points to the same guidance). The organization-wide contribution
guide and AI-assisted contribution policy apply to agent and human authors
equally.
