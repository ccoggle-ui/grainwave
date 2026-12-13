# Notices

Grainwave is licensed under `AGPL-3.0-or-later`. The full license text is in [LICENSE](LICENSE). This file lists the upstream code, reused designs, and third-party terms that apply to this fork.

## Silo (upstream)

Grainwave is based on Silo Android, from `Silo-Server/silo-android`. Copyright (C) 2026 Silo Media L.L.C. and contributors. The license is `AGPL-3.0-or-later`, with the platform library exception below. Upstream keeps that exception in [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md), and this fork keeps it unchanged.

```text
Platform Library Exception

Copyright (C) 2026 Silo Media L.L.C. and contributors

This Program is licensed under the GNU Affero General Public License,
version 3 or (at your option) any later version (see [LICENSE](LICENSE)),
with the following additional permission.

## Additional permission under AGPL v3 section 7

As an additional permission under section 7 of the GNU Affero General
Public License v3 (incorporated by section 7 of any later version the
recipient elects), the copyright holders grant permission to link or
combine this Program, or any covered work, with Platform Libraries, and
to convey the resulting work, even where a Platform Library's license
terms are incompatible with this License.

A "Platform Library" is a library, framework, runtime, or SDK that:

1. is published by the vendor of an operating system, device platform,
   or application store;
2. is offered by that vendor to developers generally for building
   applications for that platform; and
3. is used by the covered work only to run on, integrate with, or be
   distributed through that platform.

Examples include the Microsoft Windows App SDK, Apple's SDKs and
frameworks, Google Play services, and the SDKs of smart TV platforms.

The Corresponding Source of the resulting work need not include the
source code of the Platform Libraries. Every other obligation of this
License still applies to the covered work: its complete Corresponding
Source remains available under this License, and recipients keep every
right the License grants for it.

As provided by section 7 of AGPL v3, anyone who conveys the Program may
remove this additional permission from their copy.

## Who grants this permission

Silo Media L.L.C. grants it for the code it holds copyright in.
Contributors grant it for their contributions by agreeing to the
licensing terms in [CONTRIBUTING.md](CONTRIBUTING.md). A contribution
another author made before this file was added is covered once that
author agrees to it.
```

## Grainwave fork additions: Platform Library Exception

Cody Coggle, the Grainwave fork owner, grants the Platform Library Exception in [PLATFORM-EXCEPTION.md](PLATFORM-EXCEPTION.md) for the code he holds copyright in. That grant includes linking Google's Play Billing Library in the `play` flavor. Silo Media L.L.C.'s grant above covers the upstream code it holds copyright in.

## ultra-tv (MIT)

- Source: <https://github.com/vantaflow/ultra-tv>, commit `837b94e7`.
- Used for: the idea behind `GuideWindowCache` (adapted from `ui/guide/GuideProgrammeCache.kt`), in `livetv-core/src/main/kotlin/app/grainwave/livetv/guide/GuideWindowCache.kt`. (The `Grainwave.Sports` port of ultra-tv's sport matching, detection, and placeholder logic moved with the gateway to <https://github.com/ccoggle-ui/grainwave-gateway>.)
- Copyright line: taken from the ultra-tv `LICENSE` file at commit `837b94e7` (<https://github.com/vantaflow/ultra-tv/blob/837b94e7/LICENSE>). This repository does not contain that copyright line.

```text
MIT License

Copyright (c) 2026 Ultra TV contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## headentclient (MIT)

- Source: <https://github.com/MikrotikExe/headentclient>, commit `2d3a1ccd`, file `androidApp/src/main/kotlin/sk/tvhclient/android/EpgGridScreen.kt`.
- Used for: the group rail design in `livetv-tv/src/main/kotlin/app/grainwave/livetv/tv/rail/LiveGroupRail.kt`. That file also carries the author's JellyLive `GroupRail` port.
- Copyright line: taken from the headentclient `LICENSE` file at commit `2d3a1ccd` (<https://github.com/MikrotikExe/headentclient/blob/2d3a1ccd/LICENSE>). This repository does not contain that copyright line.

```text
MIT License

Copyright (c) 2026 Juraj Chudý

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## JellyLive and W-Live TV (owner code)

Several Live TV files are ported from the author's own JellyLive app and W-Live TV Jellyfin plugin. The author, Cody Coggle, relicensed that code under `AGPL-3.0-or-later` for this project. Those files carry a header such as `Ported from JellyLive (owner-authored, relicensed by the author)` or `Ported from W-Live TV (owner-authored)`.

## Reference only: AerioTV and OwnTV

The author studied AerioTV and OwnTV for product ideas. No code from either project is in this repository.

## Other dependencies

- Android and Kotlin libraries (Media3, Koin, Ktor, Jetpack Compose, and others) keep their own licenses. Upstream's [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) covers the bundled media, font, icon and native components, and this fork keeps that file.
- The Live TV gateway and its NuGet dependencies live in their own repository at <https://github.com/ccoggle-ui/grainwave-gateway>.
- Dispatcharr, Teamarr and Silo are separate servers. This repository does not include or redistribute their code.
