# Contributing to Grainwave

Thank you for your interest in contributing to Grainwave (`ccoggle-ui/grainwave`)!

## Before You Start

- **Large changes:** For major features, architectural changes, or large pull requests, please open an issue first to discuss the change before writing code.
- **Bug reports:** Use the [Bug report](.github/ISSUE_TEMPLATE/bug-report.yml) template and redact any tokens, credentials, or private server URLs.
- **Security issues:** See [SECURITY.md](SECURITY.md) — report vulnerabilities privately via GitHub's Security tab.

## Development & Validation

Read [AGENTS.md](AGENTS.md) for module structure and conventions. Before opening a pull request, verify your changes locally with JDK 21 and an Android SDK:

```sh
./gradlew :androidApp:assembleDebug :androidTvApp:assembleDebug
./gradlew testDebugUnitTest
./gradlew :android-shared:lintDebug :androidApp:lintDebug :androidTvApp:lintDebug
```

## Licensing & CLA

Grainwave is licensed under `AGPL-3.0-or-later` with the platform library additional permission in [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md) (see [NOTICE.md](NOTICE.md) for upstream and third-party notices).

- By submitting a contribution, you agree that your contribution is licensed under `AGPL-3.0-or-later` including the additional permission in [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md).
- No Contributor License Agreement (CLA) is required at this time; you retain copyright in your contributions.
