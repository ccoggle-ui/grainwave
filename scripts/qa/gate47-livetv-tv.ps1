#Requires -Version 7.0
<#
.SYNOPSIS
    Gate 47 (G4) Android TV half: the W4 scripted journeys on the Live TV guide, the
    fullscreen player, the mini-guide, search and the channel actions menu.

.DESCRIPTION
    Drives the headless Android TV emulator on emulator host over ssh/adb exactly like
    scripts/qa/gate38-livetv-tv.ps1: real D-pad keyevents (`adb shell input keyevent`),
    `uiautomator dump` for every UI claim, screencap pulls for the screenshots, and the
    app's own `LivePerf` logcat markers for the tune proof. Every check is a PASS/FAIL/
    SKIP line, so the gate evidence is machine-readable and the script never throws for
    a product failure - it reports the FAIL with the dump/logcat reason.

    Journeys (each one produces at least one check):
      0. preconditions: emulator booted (started through
         <emulator-invoke-script> when it is not attached),
         universal debug APK installed with -r (app data preserved), app signed in,
         debug SET_GATEWAY broadcast delivered, Live TV tab reached with the D-pad;
      1. the guide opens with programmes: a programme title in the grid plus the header
         ruler's clock labels -> task-47-silo-livetv-guide.png;
      2. 20 rows down, 10 cells right: focus moved, no FATAL for the package;
      3. the group rail opens from column 0, a different group's rows load ->
         task-47-silo-livetv-rail.png;
      4. OK on the cell airing now tunes: `LivePerf first_frame ch=<id>` within 45 s
         and the fullscreen player is on screen;
      5. three `KEYCODE_CHANNEL_UP` presses one second apart: the banner shows after
         each -> task-47-silo-livetv-zap.png, and the three new `tune_start ch=` lines
         go to task-47-silo-livetv-zap.txt; streams-guard stays within baseline + 1 stream;
      6. `input text 7001`: the digits overlay appears, then a `tune_start` (the app
         tunes the first channel numbered at or above the typed number; the catalog
         cannot be read without a token, so the check is "a new tune_start appears");
      7. `KEYCODE_LAST_CHANNEL` (229): a `tune_start` for the previous channel id;
      8. OK in the player opens the mini-guide -> task-47-silo-livetv-osd.png, Back
         closes it;
      9. the guide's search (KEYCODE_SEARCH) with "espn" returns result cards ->
         task-47-silo-livetv-search.png;
     10. long-press a channel -> actions dialog -> Add to favorites, then the gateway's
         `GET {gateway}/api/v1/me/favorites` is read with the QA user's own Silo token
         and must contain that channel id -> task-47-silo-livetv-fav.txt (ids only).
         SKIP when SILO_QA_USER / SILO_QA_PASSWORD are not set.

    The macrobenchmark scroll figure (-bench.txt) and the Gradle test runs (-tests.txt,
    -build.log) are produced by the orchestrator, not here: this script writes no
    benchmark code and never invokes Gradle.

    Locators: the W4 components set Compose test tags (guideCellTestTag,
    MiniGuideTestTags, LiveSearchTestTags, LiveChannelBannerTags, liveGroupRailItemTag),
    but no `testTagsAsResourceId` semantics modifier exists anywhere in the app, so
    uiautomator never sees a tag as a resource id. Every locator here is therefore the
    real on-screen text from livetv-tv/src/main/res/values/*.xml.

    ss+adb output is merged stdout+stderr, so the OpenSSH post-quantum warning and the
    PowerShell CLIXML progress objects are always present. Nothing here parses a value
    out of merged output by shape alone: the app pid uses GRAINWAVE_PID markers, the boot
    flag uses GRAINWAVE_BOOT markers, LivePerf lines are matched through their
    `I/LivePerf(<pid>):` prefix, and a UI dump file is deleted on the device before each
    dump so a failed dump can never be mistaken for a stale one.

.PARAMETER GatewayUrl
    LAN Live TV gateway the debug SET_GATEWAY receiver is pointed at. The broadcast only
    makes the run deterministic and LAN-fast; public discovery through
    https://silo.example.invalid/livetv works too (pass -UsePublic).

.PARAMETER UsePublic
    Do not override the gateway URL: the SET_GATEWAY broadcast is sent without `--es url`,
    which clears the override so the app discovers the public host. The favorites check
    then reads `https://silo.example.invalid/livetv/api/v1/me/favorites`.

.PARAMETER KeepEmulator
    Leave the emulator host emulator running after the gate finishes. By default it is stopped in
    the script's finally block so emulator host has RAM for Gradle builds.

.PARAMETER SkipInstall
    Use the installed build as-is (no APK copy, no `adb install -r`).

.PARAMETER LocalApk
    Universal debug APK to install. Defaults to the repo's dist output.

.PARAMETER StepTimeoutSeconds
    Wall-clock budget for each bounded wait inside a journey (rail expansion, group
    switch, focus hunt, banner polls). Nothing here sleeps for a fixed time.

.PARAMETER FirstFrameTimeoutSeconds
    How long to wait for `LivePerf first_frame` after OK on the airing cell. Default 45.

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate47-livetv-tv.ps1

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate47-livetv-tv.ps1 -UsePublic -KeepEmulator

.NOTES
    Requires SILO_QA_USER and SILO_QA_PASSWORD for the favorites verification only; they
    are read from the environment, travel over ssh stdin, are never printed, and are
    scrubbed out of every line this script writes. No token is ever written to disk.
#>
[CmdletBinding()]
param(
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.0.2.10:8996' }),
    [switch]$UsePublic,
    [switch]$KeepEmulator,
    [switch]$SkipInstall,
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidTvApp-universal-debug.apk'),
    [int]$StepTimeoutSeconds = 90,
    [int]$FirstFrameTimeoutSeconds = 45,
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [string]$PublicBase = $(if ($env:SILO_PUBLIC_URL) { $env:SILO_PUBLIC_URL } else { 'https://silo.example.invalid' }),
    [string]$RemoteApk = 'C:\ci\outbox\grainwave\gate47-androidTvApp-universal-debug.apk',
    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence'),
    [string]$StreamsGuardPath = (Join-Path $PSScriptRoot '..\..\tools\device\streams-guard.ps1'),
    [string]$EmulatorInvokePath = $(if ($env:EMULATOR_INVOKE_PATH) { $env:EMULATOR_INVOKE_PATH } else { '<emulator-invoke-script>' }),
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }),
    [string]$Serial = 'emulator-5554',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$PackageName = 'us.beaconops.grainwave'
$MainActivity = 'us.beaconops.grainwave/org.siloserver.silo.tv.MainTvActivity'
$RemoteTmpDir = 'C:\ci\outbox\grainwave\gate47-tmp'
$RemoteUiDump = '/sdcard/grainwave_gate47_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_gate47_screen.png'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-gate47-" + $PID)

$GuideScreenshotPath = Join-Path $EvidenceDir 'task-47-silo-livetv-guide.png'
$RailScreenshotPath = Join-Path $EvidenceDir 'task-47-silo-livetv-rail.png'
$J3FailScreenshotPath = Join-Path $EvidenceDir 'task-47-j3-fail.png'
$J3FailTextPath = Join-Path $EvidenceDir 'task-47-j3-fail.txt'
$ZapScreenshotPath = Join-Path $EvidenceDir 'task-47-silo-livetv-zap.png'
$ZapTextPath = Join-Path $EvidenceDir 'task-47-silo-livetv-zap.txt'
$OsdScreenshotPath = Join-Path $EvidenceDir 'task-47-silo-livetv-osd.png'
$SearchScreenshotPath = Join-Path $EvidenceDir 'task-47-silo-livetv-search.png'
$FavTextPath = Join-Path $EvidenceDir 'task-47-silo-livetv-fav.txt'
$J9BackTextPath = Join-Path $EvidenceDir 'task-47-j9-back.txt'

$KEYCODE_DPAD_UP = 19
$KEYCODE_DPAD_DOWN = 20
$KEYCODE_DPAD_LEFT = 21
$KEYCODE_DPAD_RIGHT = 22
$KEYCODE_DPAD_CENTER = 23
$KEYCODE_BACK = 4
$KEYCODE_SEARCH = 84
$KEYCODE_CHANNEL_UP = 166
$KEYCODE_LAST_CHANNEL = 229

# Strings the W4 surfaces really render (livetv-tv/src/main/res/values/*.xml). Compose test
# tags are not exposed to uiautomator (no testTagsAsResourceId anywhere in the app), so every
# locator below is visible text.
$TextGuideToolbarSettings = '^Live TV settings$'
$TextGuideToolbarSearch = '^Search$'
$TextRailFavorites = '^Favorites$'
$TextRailAll = '^All$'
# A group rail row sits in the left column; the guide starts well to the right of this fraction of the screen width.
$RailColumnMaxFraction = 0.35
$TextBannerNowPrefix = '^Now: '
$TextBannerNextPrefix = '^Next: '
$TextMiniGuideNowPrefix = '^Now - '
$TextMiniGuideNextPrefix = '^Next - '
$TextSearchHint = 'Search channels and programmes'
$TextSearchIdle = 'Type a channel or programme name\.'
$TextSearchEmpty = 'No channels or programmes match that search\.'
$TextSearchSearching = 'Searching\.\.\.'
$TextSearchError = 'Search is unavailable right now\. Try again\.'
$TextSearchChannelsHeading = '^Channels$'
$TextSearchProgrammesHeading = '^Programmes$'
$TextFavAdd = '^Add to favorites$'
$TextFavRemove = '^Remove from favorites$'

# Labels that are never a programme title, so the guide check can tell a cell's title from
# the choreography around it (toolbar, rail, tabs, banner and mini-guide labels).
$NonTitleLabels = @(
    '^Search$', '^Live TV settings$', '^Tune first channel$', '^Favorites$', '^All$',
    '^LIVE$', '^No data$', '^Now$', '^Next$', '^Playing$', '^Live TV$', '^Home$',
    '^Movies$', '^Series$', '^For You$', '^Calendar$', '^Audiobooks$', '^Settings$',
    '^Sign Out$', '^Add to favorites$', '^Remove from favorites$', '^Move$',
    '^Set reminder$', '^Record$', '^Open in multi-view$', '^Close$', '^Watch now$',
    '^Ended$', '^Channels$', '^Programmes$', '^Back$', '^Reminder set$',
    '^Show channel groups$', '^Preview is off on this device$', '^No programme information$'
)

$script:stepsTaken = [System.Collections.Generic.List[string]]::new()
$script:checks = [System.Collections.Generic.List[psobject]]::new()
$script:secrets = [System.Collections.Generic.List[string]]::new()

$script:signInRequired = $false
$script:logcatExcerpt = '(not collected)'
$zapTextLines = [System.Collections.Generic.List[string]]::new()
$favDetail = '(not run)'
$streamsBefore = '(not run)'
$streamsDuring = '(not run)'
$streamsAfter = '(not run)'
$script:finalVerdict = 'FAIL'

function Protect-Text {
    <#
    .SYNOPSIS
        Scrubs credentials, bearer headers and signed stream tokens out of any string this
        script prints or writes.
    #>
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    $t = $Text
    foreach ($s in $script:secrets) {
        if ($s -and $s.Length -ge 4) { $t = $t.Replace($s, '<redacted>') }
    }
    $t = [regex]::Replace($t, '(?i)(bearer\s+)[^\s"'',;}]+', '$1<redacted>')
    $t = [regex]::Replace($t, '(?i)(/livetv/stream/)[^\s"''<>?#]+', '$1<redacted>')
    $t = [regex]::Replace($t, '(?i)("?(?:access_token|refresh_token|token|password|apikey|api_key)"?\s*[:=]\s*"?)[^",}\s&]+', '$1<redacted>')
    return $t
}

function Add-StepLog {
    param([string]$Message)
    $script:stepsTaken.Add($Message)
    Write-Host "[gate47] $(Protect-Text $Message)"
}

function Add-Check {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][ValidateSet('PASS', 'FAIL', 'SKIP')][string]$Status,
        [string]$Detail = ''
    )
    $script:checks.Add([pscustomobject]@{ Name = $Name; Status = $Status; Detail = $Detail })
    $line = "[gate47] $Status  $Name"
    if ($Detail) { $line += " - $Detail" }
    Write-Host (Protect-Text $line)
}

function Add-SkipChecks {
    param(
        [Parameter(Mandatory)][string]$Reason,
        [Parameter(Mandatory)][string[]]$Names
    )
    foreach ($n in $Names) {
        Add-Check -Name $n -Status 'SKIP' -Detail $Reason
    }
}

# --- emulator host plumbing ----------------------------------------------------------

function Invoke-BoxBPowerShell {
    param([Parameter(Mandatory)][string]$ScriptText)

    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$ScriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))
    $output = & ssh -o BatchMode=yes $SshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
    $rc = $LASTEXITCODE
    return [pscustomobject]@{
        ExitCode = $rc
        Output   = (($output | Out-String) -split "`r?`n")
    }
}

function Invoke-BoxBAdb {
    <#
    .SYNOPSIS
        Runs non-secret adb subcommands on emulator host and returns the merged output lines.
        Never pass credentials here.
    #>
    param(
        [Parameter(Mandatory)][string]$AdbArgs,
        [switch]$AllowFailure
    )

    $remoteScript = @"
& '$AdbPath' -s '$Serial' $AdbArgs
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    if ($res.ExitCode -ne 0 -and -not $AllowFailure) {
        throw "adb ($AdbArgs) failed (exit $($res.ExitCode)): $($res.Output -join ' | ')"
    }
    return ($res.Output -join "`n")
}

function Send-KeyEvent {
    param([Parameter(Mandatory)][int]$KeyCode, [int]$SettleMs = 350)
    Invoke-BoxBAdb -AdbArgs "shell input keyevent $KeyCode" -AllowFailure | Out-Null
    Start-Sleep -Milliseconds $SettleMs
}

function Invoke-AdbShellStdin {
    <#
    .SYNOPSIS
        Sends text to `adb shell` stdin over ssh stdin so secrets never reach any command
        line or log (same mechanism as gate9-signin.ps1 / gate38).
    #>
    param([Parameter(Mandatory)][string]$StdinText)

    $remoteScript = @"
`$psi = New-Object System.Diagnostics.ProcessStartInfo
`$psi.FileName = '$AdbPath'
`$psi.Arguments = '-s $Serial shell'
`$psi.UseShellExecute = `$false
`$psi.RedirectStandardInput = `$true
`$psi.RedirectStandardOutput = `$true
`$psi.RedirectStandardError = `$true
`$p = [System.Diagnostics.Process]::Start(`$psi)
`$line = [Console]::In.ReadToEnd()
`$p.StandardInput.Write(`$line)
`$p.StandardInput.Close()
`$p.StandardOutput.ReadToEnd() | Out-Null
`$p.StandardError.ReadToEnd() | Out-Null
`$p.WaitForExit()
exit `$p.ExitCode
"@
    $wrapped = "`$ProgressPreference='SilentlyContinue';`n$remoteScript"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = 'ssh'
    $psi.Arguments = "-o BatchMode=yes $SshTarget `"powershell -NoProfile -NonInteractive -EncodedCommand $encoded`""
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $proc = [System.Diagnostics.Process]::Start($psi)
    try {
        $proc.StandardInput.Write($StdinText)
        if (-not $StdinText.EndsWith("`n")) { $proc.StandardInput.Write("`n") }
        $proc.StandardInput.Close()
        [void]$proc.StandardOutput.ReadToEnd()
        [void]$proc.StandardError.ReadToEnd()
        $proc.WaitForExit()
        if ($proc.ExitCode -ne 0) {
            throw "adb shell stdin injection failed (exit $($proc.ExitCode))."
        }
    }
    finally {
        $proc.Dispose()
    }
}

function ConvertTo-AdbInputTextEscaped {
    param([Parameter(Mandatory)][string]$Text)
    if ($Text -match '[\r\n\0]') {
        throw 'Input text must not contain CR, LF, or NUL characters.'
    }
    $withSpaces = $Text.Replace(' ', '%s')
    return "'" + $withSpaces.Replace("'", "'\''") + "'"
}

function Invoke-AdbInputTextSecret {
    param([Parameter(Mandatory)][string]$Text)
    $escaped = ConvertTo-AdbInputTextEscaped -Text $Text
    Invoke-AdbShellStdin -StdinText "input text $escaped`nexit`n"
}

# --- UI dump / screenshot ----------------------------------------------------

function Invoke-BoxBUiDump {
    <#
    .SYNOPSIS
        Optional key/text injection immediately followed by a uiautomator dump and a pull,
        all in ONE ssh round trip. The tight coupling matters: the channel banner lives 4 s
        and a typed channel number commits after 1.5 s, so a separate key call plus a
        separate dump call would usually miss the state being proved.

        The device-side dump file is deleted first, so a dump that fails ("could not get
        idle state") leaves nothing to pull and this returns $null instead of a stale tree.
    #>
    param(
        [string[]]$KeyEventArgs = @(),
        [string]$TypeText = ''
    )

    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add("New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null")
    $lines.Add("& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' | Out-Null")
    foreach ($a in $KeyEventArgs) {
        $lines.Add("& '$AdbPath' -s '$Serial' shell input keyevent $a | Out-Null")
    }
    if ($TypeText) {
        $lines.Add("& '$AdbPath' -s '$Serial' shell input text '$TypeText' | Out-Null")
    }
    $lines.Add("& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null")
    $lines.Add("& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null")
    $lines.Add("exit `$LASTEXITCODE")

    $res = Invoke-BoxBPowerShell -ScriptText ($lines -join "`n")
    if ($res.ExitCode -ne 0) { return $null }

    $localXml = Join-Path $LocalTmpDir ('ui-' + [guid]::NewGuid().ToString('N') + '.xml')
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/ui.xml'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $localXml 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { return $null }
    try {
        [xml]$xml = Get-Content -Raw -Encoding UTF8 $localXml
        return $xml
    }
    catch {
        return $null
    }
    finally {
        Remove-Item -LiteralPath $localXml -Force -ErrorAction SilentlyContinue
    }
}

function Get-UiDumpXml {
    <#
    .SYNOPSIS
        A plain UI dump, retried a few times because uiautomator refuses to dump while the
        screen is animating. Never passes keys, so a retry is always harmless.
    #>
    param([int]$Attempts = 3)

    for ($i = 1; $i -le $Attempts; $i++) {
        $xml = Invoke-BoxBUiDump
        if ($xml) { return $xml }
        Start-Sleep -Milliseconds 500
    }
    return $null
}

function Get-UiDumpAfterKeys {
    param(
        [Parameter(Mandatory)][int[]]$KeyCodes,
        [int]$SettleMs = 250
    )

    $keyArgs = @()
    for ($i = 0; $i -lt $KeyCodes.Count; $i++) {
        if ($i -gt 0 -and $SettleMs -gt 0) { Start-Sleep -Milliseconds $SettleMs }
        $keyArgs += [string]$KeyCodes[$i]
    }
    return (Invoke-BoxBUiDump -KeyEventArgs $keyArgs)
}

function Save-EmulatorScreenshot {
    param([Parameter(Mandatory)][string]$LocalPath)

    $dir = Split-Path -Parent $LocalPath
    if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $remotePng = Join-Path $RemoteTmpDir 'screen.png'
    $remoteCap = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteScreenshot' | Out-Null
& '$AdbPath' -s '$Serial' shell screencap -p '$RemoteScreenshot' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteScreenshot' '$remotePng' | Out-Null
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteCap
    if ($res.ExitCode -ne 0) {
        throw "screencap failed: $($res.Output -join ' | ')"
    }
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/screen.png'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $LocalPath 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "scp screenshot from emulator host failed (exit $LASTEXITCODE)"
    }
    if (-not (Test-Path -LiteralPath $LocalPath)) {
        throw "screenshot was not written to $LocalPath"
    }
}

# --- UI tree helpers ---------------------------------------------------------

function Get-NodeSubtreeText {
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $parts = [System.Collections.Generic.List[string]]::new()
    if (-not [string]::IsNullOrWhiteSpace($Node.GetAttribute('text'))) {
        $parts.Add($Node.GetAttribute('text'))
    }
    if (-not [string]::IsNullOrWhiteSpace($Node.GetAttribute('content-desc'))) {
        $parts.Add($Node.GetAttribute('content-desc'))
    }
    foreach ($desc in $Node.SelectNodes('.//node')) {
        $t = $desc.GetAttribute('text')
        $cd = $desc.GetAttribute('content-desc')
        if (-not [string]::IsNullOrWhiteSpace($t)) { $parts.Add($t) }
        if (-not [string]::IsNullOrWhiteSpace($cd)) { $parts.Add($cd) }
    }
    return ($parts -join ' | ')
}

function Get-FocusedNode {
    param([Parameter(Mandatory)][xml]$Xml)
    $all = @($Xml.SelectNodes('//node[@focused="true"]'))
    if ($all.Count -eq 0) { return $null }
    return $all[$all.Count - 1]
}

function Get-FocusedText {
    param([Parameter(Mandatory)][xml]$Xml)
    $f = Get-FocusedNode -Xml $Xml
    if (-not $f) { return '' }
    return (Get-NodeSubtreeText -Node $f)
}

function Get-LiveRailLogTail {
    <#
    .SYNOPSIS
        The last 60 `LiveRail` debug trace lines (the rail and guide focus hand-off, see LiveRailTrace.kt),
        in logcat brief format. The caller clears logcat right before the J3 Left press, so the tail holds
        only that journey's lines. Anchored on the tag, like the LivePerf parse.
    #>
    $raw = Invoke-BoxBAdb -AdbArgs 'shell logcat -d -v brief -s LiveRail:D' -AllowFailure
    $lines = @($raw -split "`r?`n" | Where-Object { $_ -match '^[VDIWEF]/LiveRail\(\s*\d+\):' })
    if ($lines.Count -eq 0) { return '(no LiveRail lines)' }
    $tail = @($lines | Select-Object -Last 60 | ForEach-Object {
            [regex]::Replace((Protect-Text $_.Trim()), '[^\x20-\x7E]', '?')
        })
    return ($tail -join "`n")
}

function Save-J3FailureDiagnostics {
    <#
    .SYNOPSIS
        Records what the screen showed when the J3 rail did not expand: the focused node (text and
        bounds), up to 12 distinct visible texts, a screenshot, and the LiveRail focus trace.
        Read-only: no keys, no waits.
    #>
    param([xml]$Xml)

    $focused = if ($Xml) { Get-FocusedNode -Xml $Xml } else { $null }
    $focusedText = if ($focused) { Get-NodeSubtreeText -Node $focused } else { '(no focused node)' }
    $focusedBounds = if ($focused) { $focused.GetAttribute('bounds') } else { '' }
    $visible = [System.Collections.Generic.List[string]]::new()
    if ($Xml) {
        foreach ($n in $Xml.SelectNodes('//node')) {
            $t = $n.GetAttribute('text')
            if ([string]::IsNullOrWhiteSpace($t) -or $visible.Contains($t)) { continue }
            $visible.Add($t)
            if ($visible.Count -ge 12) { break }
        }
    }
    $visibleList = ($visible | ForEach-Object { "'$_'" }) -join ', '
    $line = "J3 rail did not expand (recorded after the failed wait): focused='$focusedText' bounds=$focusedBounds | visible texts (max 12): $visibleList"
    New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
    Set-Content -LiteralPath $J3FailTextPath -Value $line -Encoding ascii
    try {
        $trace = Get-LiveRailLogTail
        Add-Content -LiteralPath $J3FailTextPath -Value 'LiveRail trace (last 60 lines; logcat cleared before the J3 Left press):' -Encoding ascii
        Add-Content -LiteralPath $J3FailTextPath -Value $trace -Encoding ascii
    }
    catch {
        Add-StepLog "J3 LiveRail trace not saved: $($_.Exception.Message)"
    }
    Add-StepLog "J3 failure diagnostics: $J3FailTextPath"
    try {
        Save-EmulatorScreenshot -LocalPath $J3FailScreenshotPath
    }
    catch {
        Add-StepLog "J3 failure screenshot not saved: $($_.Exception.Message)"
    }
}

function Test-UiMatches {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Pattern
    )
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        $cd = $n.GetAttribute('content-desc')
        if ($t -match $Pattern -or $cd -match $Pattern) { return $n }
    }
    return $null
}

function Get-NodesMatching {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Pattern
    )
    $found = [System.Collections.Generic.List[psobject]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        $cd = $n.GetAttribute('content-desc')
        if ($t -match $Pattern -or $cd -match $Pattern) { $found.Add($n) }
    }
    return $found
}

function Get-BoundsRect {
    param([Parameter(Mandatory)][string]$Bounds)
    if ($Bounds -match '^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$') {
        return [pscustomobject]@{
            X1 = [int]$Matches[1]; Y1 = [int]$Matches[2]
            X2 = [int]$Matches[3]; Y2 = [int]$Matches[4]
        }
    }
    return $null
}

function Get-NodeCenter {
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $r = Get-BoundsRect -Bounds $Node.GetAttribute('bounds')
    if (-not $r) { return $null }
    return [pscustomobject]@{
        X    = [int](($r.X1 + $r.X2) / 2)
        Y    = [int](($r.Y1 + $r.Y2) / 2)
        Rect = $r
    }
}

function Get-UiTextDigest {
    <#
    .SYNOPSIS
        A stable fingerprint of every text value on screen. Used to prove a group switch
        changed the rows without asserting on channel names this script does not know.
    #>
    param([Parameter(Mandatory)][xml]$Xml)
    $texts = [System.Collections.Generic.List[string]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if (-not [string]::IsNullOrWhiteSpace($t)) { $texts.Add($t) }
    }
    $sorted = @($texts | Sort-Object)
    return ($sorted -join ' | ')
}

function Get-ClockOnlyTexts {
    param([Parameter(Mandatory)][xml]$Xml)
    return @(Get-NodesMatching -Xml $Xml -Pattern '^\d{1,2}:\d{2}(:\d{2})?(\s*[APap]\.?[Mm]\.?)?$')
}

function Get-TimeRangeTexts {
    param([Parameter(Mandatory)][xml]$Xml)
    return @(Get-NodesMatching -Xml $Xml -Pattern '^\d{1,2}:\d{2}(\s*[APap]\.?[Mm]\.?)?\s*[\u2013\u2014-]\s*\d{1,2}:\d{2}')
}

function Get-GuideVisibility {
    <#
    .SYNOPSIS
        What proves the guide is really showing programmes: the header ruler's clock labels
        (GuideHeader draws one 30-minute tick label per tick), the grid's cell time ranges
        (GuideGridCell draws a DateUtils.FORMAT_SHOW_TIME start-end label), and at least one
        cell title - a text that is neither a clock, a range, nor one of the known labels.
    #>
    param([Parameter(Mandatory)][xml]$Xml)

    $clockNodes = Get-ClockOnlyTexts -Xml $Xml
    $rangeNodes = Get-TimeRangeTexts -Xml $Xml

    $titles = [System.Collections.Generic.List[string]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        if ($t.Length -lt 3) { continue }
        if ($t -match '^\d{1,2}:\d{2}') { continue }
        if ($t -match '^\d+$') { continue }
        if ($t -match '^[A-Z][a-z]{2} \d{1,2}, \d{4}$') { continue }
        $isLabel = $false
        foreach ($label in $NonTitleLabels) {
            if ($t -match $label) { $isLabel = $true; break }
        }
        if ($isLabel) { continue }
        $titles.Add($t)
    }

    return [pscustomobject]@{
        ClockCount  = $clockNodes.Count
        RangeCount  = $rangeNodes.Count
        TitleCount  = $titles.Count
        SampleTitle = if ($titles.Count -gt 0) { $titles[0] } else { '(none)' }
        LiveCount   = @(Get-NodesMatching -Xml $Xml -Pattern '^LIVE$').Count
        Visible     = ($clockNodes.Count -ge 2) -and ($rangeNodes.Count -ge 3) -and ($titles.Count -ge 1)
    }
}

function Test-GuideOnScreen {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](Test-UiMatches $Xml $TextGuideToolbarSettings)
}

function Test-RailExpanded {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool]((Test-UiMatches $Xml $TextRailFavorites) -and (Test-UiMatches $Xml $TextRailAll))
}

function Test-RailAnyGroupRow {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](
        (Test-UiMatches $Xml $TextRailFavorites) -or
        (Test-UiMatches $Xml $TextRailAll) -or
        (Test-UiMatches $Xml '^Default Group$'))
}

function Test-RailRowFocused {
    <#
    .SYNOPSIS
        True when the focused node is a group rail row: its text is a group label followed by a
        count badge ("All | 2339"), it is not an airing programme cell, and it sits in the rail
        column (left of the guide, measured against the screen width).
    #>
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    $focused = Get-FocusedNode -Xml $Xml
    if (-not $focused) { return $false }
    $text = Get-NodeSubtreeText -Node $focused
    if (Test-AiringText $text) { return $false }
    if ($text -notmatch '\| \d+$') { return $false }
    $rect = Get-BoundsRect -Bounds $focused.GetAttribute('bounds')
    $screen = Get-BoundsRect -Bounds ($Xml.SelectSingleNode('/hierarchy/node').GetAttribute('bounds'))
    if (-not $rect -or -not $screen) { return $false }
    return ($rect.X2 -le ($screen.X2 * $RailColumnMaxFraction))
}

function Test-RailOpenWithFocus {
    <#
    .SYNOPSIS
        The J3 rail-open proof: any group row (Favorites, All or Default Group) is on screen AND
        the focused node is one of the rail rows.
    #>
    param([xml]$Xml)
    return [bool]((Test-RailAnyGroupRow -Xml $Xml) -and (Test-RailRowFocused -Xml $Xml))
}

function Test-PlayerOnScreen {
    <#
    .SYNOPSIS
        The fullscreen player has no text of its own except its overlays, so it is proved
        negatively (the guide toolbar and the guide's clock/range labels are gone) and
        positively by what only the player can show: a SurfaceView (what PlayerView inflates),
        the channel banner, or the mini-guide.
    #>
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    if (Test-GuideOnScreen -Xml $Xml) { return $false }
    foreach ($n in $Xml.SelectNodes('//node')) {
        if ($n.GetAttribute('class') -match 'SurfaceView|PlayerView') { return $true }
    }
    if (Test-BannerVisible -Xml $Xml) { return $true }
    if (Test-MiniGuideVisible -Xml $Xml) { return $true }
    return (-not (Get-GuideVisibility -Xml $Xml).Visible)
}

function Get-DialogChannelName {
    <#
    .SYNOPSIS
        The channel name printed at the top of ChannelActionsDialog. The dialog is an overlay,
        so the guide behind it is in the same dump and its programme titles come first in tree
        order; the name is therefore read by walking UP from the favorites row to the container
        that holds several action rows, then taking that container's first non-action text.
    #>
    param([xml]$Xml)
    if (-not $Xml) { return '' }
    $favNode = Test-UiMatches $Xml '^(Add to favorites|Remove from favorites)$'
    if (-not $favNode) { return '' }
    $actionPattern = '^(Add to favorites|Remove from favorites|Move|Set reminder|Record|Open in multi-view|Close)$'
    $node = $favNode
    for ($i = 0; $i -lt 5; $i++) {
        if ($node -isnot [System.Xml.XmlElement]) { break }
        if ($node.ParentNode -isnot [System.Xml.XmlElement]) { break }
        $node = $node.ParentNode
        $labels = @($node.SelectNodes('.//node') | Where-Object { $_.GetAttribute('text') -match $actionPattern })
        if ($labels.Count -lt 2) { continue }
        foreach ($child in $node.SelectNodes('.//node')) {
            $t = $child.GetAttribute('text')
            if ([string]::IsNullOrWhiteSpace($t)) { continue }
            if ($t -match $actionPattern) { continue }
            if ($t -match '^\d+(\.\d+)?$') { continue }
            return $t
        }
    }
    return ''
}

function Get-BannerNameNode {
    <#
    .SYNOPSIS
        The channel banner's own text (number and name) in the lower-left quadrant. The
        "Now:"/"Next:" rows are drawn only when the guide has programmes for the channel, so a
        channel with no EPG shows the name alone. The fullscreen player has no other text there.
    #>
    param([xml]$Xml)
    if (-not $Xml) { return $null }
    $screen = Get-BoundsRect -Bounds ($Xml.SelectSingleNode('/hierarchy/node').GetAttribute('bounds'))
    if (-not $screen) { return $null }
    foreach ($n in $Xml.SelectNodes('//node')) {
        if ([string]::IsNullOrWhiteSpace($n.GetAttribute('text'))) { continue }
        $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
        if (-not $r) { continue }
        $cx = ($r.X1 + $r.X2) / 2
        $cy = ($r.Y1 + $r.Y2) / 2
        if ($cx -lt ($screen.X2 * 0.5) -and $cy -gt ($screen.Y2 * 0.6)) { return $n }
    }
    return $null
}

function Test-BannerVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    if (Test-UiMatches $Xml $TextBannerNowPrefix) { return $true }
    if (Test-UiMatches $Xml $TextBannerNextPrefix) { return $true }
    return [bool](Get-BannerNameNode -Xml $Xml)
}

function Get-BannerText {
    param([xml]$Xml)
    if (-not $Xml) { return '' }
    $n = Test-UiMatches $Xml $TextBannerNowPrefix
    if (-not $n) { $n = Test-UiMatches $Xml $TextBannerNextPrefix }
    if (-not $n) { $n = Get-BannerNameNode -Xml $Xml }
    if (-not $n) { return '' }
    return $n.GetAttribute('text')
}

function Test-MiniGuideVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    if (Test-UiMatches $Xml $TextMiniGuideNowPrefix) { return $true }
    if (Test-UiMatches $Xml $TextMiniGuideNextPrefix) { return $true }
    return $false
}

function Test-SearchScreenVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool]((Test-UiMatches $Xml $TextSearchHint) -or (Test-UiMatches $Xml $TextSearchIdle))
}

function Test-SearchResultsVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    $busy = Test-UiMatches $Xml $TextSearchIdle
    if (-not $busy) { $busy = Test-UiMatches $Xml $TextSearchSearching }
    if (-not $busy) { $busy = Test-UiMatches $Xml $TextSearchEmpty }
    if (-not $busy) { $busy = Test-UiMatches $Xml $TextSearchError }
    if ($busy) { return $false }
    return [bool]((Test-UiMatches $Xml $TextSearchChannelsHeading) -or
        (Test-UiMatches $Xml $TextSearchProgrammesHeading) -or
        (Test-UiMatches $Xml '^Watch now$') -or
        (Test-UiMatches $Xml '^Set reminder$') -or
        (Test-UiMatches $Xml '^Ended$'))
}

function Wait-UiConditionOrNull {
    <#
    .SYNOPSIS
        Bounded poll for a UI state. Returns $null on timeout so the caller records a FAIL
        line instead of aborting the whole gate.
    #>
    param(
        [Parameter(Mandatory)][scriptblock]$Condition,
        [int]$TimeoutSeconds = 15,
        [int]$PollMs = 800,
        [string]$Description = 'UI state'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml
        if ($xml -and (& $Condition $xml)) { return $xml }
        Start-Sleep -Milliseconds $PollMs
    }
    Add-StepLog "Timed out after ${TimeoutSeconds}s waiting for $Description"
    return $null
}

# --- LivePerf logcat markers -------------------------------------------------

function Get-LivePerfMarks {
    <#
    .SYNOPSIS
        The app's own performance markers, parsed through the shape logcat's brief format
        gives them: `I/LivePerf(<pid>): <name> ch=<id> <elapsedRealtime>`. That tag and
        level prefix is the anchor - never a bare `^\d+` over merged stdout+stderr, which
        the ssh post-quantum banner and CLIXML progress objects would poison.
    #>
    $raw = Invoke-BoxBAdb -AdbArgs 'shell logcat -d -v brief -s LivePerf:I' -AllowFailure
    $marks = [System.Collections.Generic.List[psobject]]::new()
    foreach ($line in ($raw -split "`r?`n")) {
        $trimmed = $line.Trim()
        if ($trimmed -match '^I/LivePerf\(\s*\d+\):\s*(?<name>[a-z_]+)(?:\s+ch=(?<ch>\d+))?') {
            $marks.Add([pscustomobject]@{
                    Name      = $Matches['name']
                    ChannelId = if ($Matches['ch']) { $Matches['ch'] } else { '' }
                    Raw       = (Protect-Text $trimmed)
                })
        }
    }
    return $marks
}

function Get-TuneStartIds {
    $ids = [System.Collections.Generic.List[string]]::new()
    foreach ($m in (Get-LivePerfMarks)) {
        if ($m.Name -eq 'tune_start' -and $m.ChannelId) { $ids.Add($m.ChannelId) }
    }
    return $ids
}

function Wait-NewTuneStart {
    <#
    .SYNOPSIS
        Bounded poll for a tune_start line beyond [AfterCount]. Returns the newest new id,
        which is the channel the viewer ended on, or $null on timeout.
    #>
    param(
        [Parameter(Mandatory)][int]$AfterCount,
        [int]$TimeoutSeconds = 25,
        [int]$PollMs = 1500
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $ids = Get-TuneStartIds
        if ($ids.Count -gt $AfterCount) {
            return $ids[$ids.Count - 1]
        }
        Start-Sleep -Milliseconds $PollMs
    }
    return $null
}

function Get-FatalStackExcerpt {
    <#
    .SYNOPSIS
        Every `FATAL EXCEPTION` in `logcat -d -v threadtime` (the app's pid when known), each with
        the 40 lines that follow it, so the whole stack and any `Caused by` chain are kept. Scrubbed.
        Returns an empty string when the log has no FATAL EXCEPTION.
    #>
    param([string]$AppPid)

    $cmd = if ($AppPid) { "shell logcat -d -v threadtime --pid=$AppPid '*:E'" } else { "shell logcat -d -v threadtime '*:E'" }
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' $cmd; exit 0"
    $blocks = [System.Collections.Generic.List[string]]::new()
    $remaining = 0
    foreach ($line in $res.Output) {
        if ($line -match 'FATAL EXCEPTION') { $remaining = 41 }
        if ($remaining -gt 0) {
            $blocks.Add((Protect-Text $line.TrimEnd()))
            $remaining--
        }
    }
    return ($blocks -join "`n")
}

function Get-FilteredLogcat {
    <#
    .SYNOPSIS
        ERROR and worse for the app, in logcat brief format, scrubbed. Brief lines start
        `E/Tag(pid):`, which is the only anchor used here. When the log has a FATAL EXCEPTION,
        its full stack (40 lines after each one) is printed first.
    #>
    param([string]$AppPid)

    $cmd = if ($AppPid) { "shell logcat -d -v brief --pid=$AppPid '*:E'" } else { "shell logcat -d -v brief '*:E'" }
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' $cmd; exit 0"
    $kept = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $res.Output) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        if ($line -notmatch '^[VDIWEF]/') { continue }
        # Emulator GPU driver noise (EGL_emulation) is not an app error.
        if ($line -match '^E/EGL_emulation\b') { continue }
        # Accessibility framework notice (uiautomator/virtual views), not an app error.
        if ($line -match '^E/View\s+\(\s*\d+\):\s*Virtual view pointing to its host\. Ignoring') { continue }
        if (-not $AppPid) {
            if ($line -notmatch [regex]::Escape($PackageName) -and $line -notmatch 'FATAL EXCEPTION') { continue }
        }
        $kept.Add((Protect-Text $line.Trim()))
    }
    $tail = if ($kept.Count -eq 0) { '(none)' } else { ((@($kept | Select-Object -Last 40)) -join "`n") }
    $stack = Get-FatalStackExcerpt -AppPid $AppPid
    if ($stack) {
        return "FATAL EXCEPTION, full stack (the FATAL line and the 40 lines after it):`n$stack`n--- last ERROR lines (brief) ---`n$tail"
    }
    return $tail
}

function Get-FatalLogcatForPackage {
    param([string]$AppPid)
    $cmd = if ($AppPid) { "shell logcat -d -v brief --pid=$AppPid '*:E'" } else { "shell logcat -d -v brief '*:E'" }
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' $cmd; exit 0"
    $hits = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $res.Output) {
        if ($line -notmatch '^[EF]/') { continue }
        if ($line -match 'FATAL EXCEPTION' -or $line -match [regex]::Escape($PackageName)) {
            $hits.Add((Protect-Text $line.Trim()))
        }
    }
    if ($hits.Count -eq 0) { return '(none)' }
    $stack = Get-FatalStackExcerpt -AppPid $AppPid
    $summary = (@($hits | Select-Object -Last 12)) -join "`n"
    if ($stack) { return "$summary`n$stack" }
    return $summary
}

function Get-AppPid {
    <#
    .SYNOPSIS
        The app's pid, parsed only between markers this script itself printed. Merged
        stdout+stderr always carries the ssh post-quantum warning and CLIXML progress
        objects, so a shape-only match over the whole stream would be wrong.
    #>
    $remoteScript = @"
& '$AdbPath' -s '$Serial' shell 'echo GRAINWAVE_PID_START; pidof $PackageName; echo GRAINWAVE_PID_END'
exit 0
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    $joined = $res.Output -join "`n"
    if ($joined -match '(?s)GRAINWAVE_PID_START\s*(?<pid>\d+)') {
        return $Matches['pid']
    }
    return $null
}

function Get-BootCompleted {
    $remoteScript = @"
& '$AdbPath' -s '$Serial' shell 'echo GRAINWAVE_BOOT_START; getprop sys.boot_completed; echo GRAINWAVE_BOOT_END'
exit 0
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    $joined = $res.Output -join "`n"
    if ($joined -match '(?s)GRAINWAVE_BOOT_START\s*(?<state>[01])') {
        return $Matches['state']
    }
    return $null
}

# --- streams guard -----------------------------------------------------------

function Invoke-StreamsGuard {
    param(
        [Parameter(Mandatory)][ValidateSet('Before', 'After', 'Check')][string]$Mode,
        [int]$WithinSec = 20,
        [int]$Attempts = 3
    )
    for ($i = 1; $i -le $Attempts; $i++) {
        $out = & pwsh -NoProfile -NonInteractive -File $StreamsGuardPath -Mode $Mode -TargetHost primary -WithinSec $WithinSec 2>&1
        $rc = $LASTEXITCODE
        $text = ($out | Out-String).Trim()
        if ($rc -eq 0) {
            $last = @($text -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^\d+$' }) | Select-Object -Last 1
            if ($last) { return [pscustomobject]@{ Count = [int]$last; Ok = $true; Raw = $text } }
        }
        # Dispatcharr rate-limits its token endpoint (HTTP 429); back off and retry.
        Add-StepLog "streams-guard $Mode attempt $i failed (exit $rc): $($text -split "`r?`n" | Select-Object -Last 1)"
        Start-Sleep -Seconds (15 * $i)
    }
    return [pscustomobject]@{ Count = -1; Ok = $false; Raw = '(unavailable)' }
}

# --- remote HTTP: Silo token + gateway favorites -----------------------------

function New-QaHttpClient {
    param([int]$ConnectTimeoutSeconds = 15)
    $handler = [System.Net.Http.SocketsHttpHandler]::new()
    $handler.ConnectTimeout = [TimeSpan]::FromSeconds($ConnectTimeoutSeconds)
    $handler.AllowAutoRedirect = $true
    $client = [System.Net.Http.HttpClient]::new($handler)
    $client.Timeout = [System.Threading.Timeout]::InfiniteTimeSpan
    [void]$client.DefaultRequestHeaders.TryAddWithoutValidation('User-Agent', 'Grainwave-Task47-QA/1.0')
    return $client
}

function Send-QaRequest {
    param(
        [Parameter(Mandatory)][System.Net.Http.HttpClient]$Client,
        [Parameter(Mandatory)][System.Net.Http.HttpRequestMessage]$Request,
        [Parameter(Mandatory)][int]$TimeoutSeconds
    )
    $cts = [System.Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds($TimeoutSeconds))
    try {
        return $Client.SendAsync($Request, $cts.Token).GetAwaiter().GetResult()
    }
    finally {
        $cts.Dispose()
    }
}

function Get-SiloAccessToken {
    <#
    .SYNOPSIS
        The login flow from scripts/qa/public-stream-check.ps1, cut down to the token:
        POST {silo}/api/v2/auth/login with {username,password}, exactly 200, access_token in
        the reply. Credentials come from the environment only and are never printed or
        stored; the token joins the redaction list the moment it is read.
    #>
    param([Parameter(Mandatory)][string]$BaseUrl)

    $qaUser = $env:SILO_QA_USER
    $qaPassword = $env:SILO_QA_PASSWORD
    if ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword)) {
        return $null
    }
    $script:secrets.Add($qaUser)
    $script:secrets.Add($qaPassword)

    $client = New-QaHttpClient -ConnectTimeoutSeconds 15
    $request = $null
    $response = $null
    try {
        $request = [System.Net.Http.HttpRequestMessage]::new(
            [System.Net.Http.HttpMethod]::Post,
            "$($BaseUrl.TrimEnd('/'))/api/v2/auth/login")
        $json = @{ username = $qaUser; password = $qaPassword } | ConvertTo-Json -Compress
        $request.Content = [System.Net.Http.StringContent]::new($json, [System.Text.Encoding]::UTF8, 'application/json')
        $response = Send-QaRequest -Client $client -Request $request -TimeoutSeconds 20
        $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        if ([int]$response.StatusCode -ne 200) {
            Add-StepLog "Silo login for the favorites check returned HTTP $([int]$response.StatusCode)."
            return $null
        }
        $parsed = $null
        try { $parsed = $body | ConvertFrom-Json } catch { $parsed = $null }
        $token = if ($parsed) { [string]$parsed.access_token } else { '' }
        if ([string]::IsNullOrWhiteSpace($token)) {
            Add-StepLog 'Silo login returned 200 without an access_token.'
            return $null
        }
        $script:secrets.Add($token)
        return $token
    }
    catch {
        Add-StepLog "Silo login failed: $($_.Exception.GetType().Name)."
        return $null
    }
    finally {
        if ($response) { $response.Dispose() }
        if ($request) { $request.Dispose() }
        $client.Dispose()
    }
}

function Get-GatewayJson {
    param(
        [Parameter(Mandatory)][string]$Uri,
        [Parameter(Mandatory)][string]$Token,
        [int]$TimeoutSeconds = 20
    )
    $client = New-QaHttpClient -ConnectTimeoutSeconds 15
    $request = $null
    $response = $null
    try {
        $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Get, $Uri)
        $request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $Token)
        $response = Send-QaRequest -Client $client -Request $request -TimeoutSeconds $TimeoutSeconds
        $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        $parsed = $null
        try { $parsed = $body | ConvertFrom-Json } catch { $parsed = $null }
        return [pscustomobject]@{
            Status = [int]$response.StatusCode
            Body   = $body
            Json   = $parsed
        }
    }
    catch {
        return [pscustomobject]@{ Status = -1; Body = ''; Json = $null }
    }
    finally {
        if ($response) { $response.Dispose() }
        if ($request) { $request.Dispose() }
        $client.Dispose()
    }
}

# --- navigation --------------------------------------------------------------

function Dismiss-SystemCling {
    <#
    .SYNOPSIS
        Android's one-time immersive-mode "Got it" cling steals the first press and would
        otherwise end up in a screenshot.
    #>
    for ($i = 0; $i -lt 2; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { return $false }
        $okNode = $null
        foreach ($n in $xml.SelectNodes('//node')) {
            if ($n.GetAttribute('resource-id') -eq 'android:id/ok') { $okNode = $n; break }
        }
        if (-not $okNode) { return $false }
        $c = Get-NodeCenter -Node $okNode
        if (-not $c) { return $false }
        Invoke-BoxBAdb -AdbArgs "shell input tap $($c.X) $($c.Y)" -AllowFailure | Out-Null
        Add-StepLog "Dismissed the system immersive cling at ($($c.X),$($c.Y))."
        Start-Sleep -Milliseconds 700
    }
    return $true
}

function Move-FocusToTopBar {
    # Up to the shell's menu bar from wherever content focus is; the bar's tabs are the
    # only focusables whose label matches the tab list.
    for ($i = 0; $i -lt 6; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { continue }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match '^(Home|Live TV|Movies|Series|For You|Calendar|Audiobooks|[A-Z])$') { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 500
    }
    return (Get-UiDumpXml)
}

function Return-ToTvHome {
    for ($i = 0; $i -lt 4; $i++) {
        $xml = Get-UiDumpXml
        if ($xml -and (Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$') -and -not (Test-UiMatches $xml '^Sign Out$')) {
            return
        }
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
    }
    $xml = Get-UiDumpXml
    if ($xml -and -not ((Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$'))) {
        Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure | Out-Null
        Start-Sleep -Seconds 3
    }
}

function Get-RowLeftEdge {
    <#
    .SYNOPSIS
        The left edge (X1) of the leftmost focusable node in the focused node's row. A node is in
        the row when its vertical centre lies inside the focused node's band. Nodes with a
        content-desc, and the rail handle (text ">"), are not grid cells and are skipped; the
        rail handle spans the full screen height, so without this it would always be leftmost.
    #>
    param([Parameter(Mandatory)][xml]$Xml, [Parameter(Mandatory)][pscustomobject]$Band)

    $minX = [double]$Band.X1
    foreach ($n in $Xml.SelectNodes('//node')) {
        if ($n.GetAttribute('focusable') -ne 'true' -and $n.GetAttribute('clickable') -ne 'true') { continue }
        if (-not [string]::IsNullOrEmpty($n.GetAttribute('content-desc'))) { continue }
        if ((Get-NodeSubtreeText -Node $n) -eq '>') { continue }
        $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
        if (-not $r) { continue }
        $cy = ($r.Y1 + $r.Y2) / 2
        if ($cy -lt $Band.Y1 -or $cy -gt $Band.Y2) { continue }
        if ($r.X1 -lt $minX) { $minX = $r.X1 }
    }
    return $minX
}

function Start-AppWithGateway {
    <#
    .SYNOPSIS
        Force-stops and relaunches the app, waits for Home/sign-in, and delivers the
        debug SET_GATEWAY broadcast when signed in.
    #>
    param([switch]$ClearLogcat)

    Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" -AllowFailure | Out-Null
    if ($ClearLogcat) {
        Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null
    }
    $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure
    if ($startOut -notmatch 'Status:\s*ok') {
        throw "Failed to launch $MainActivity ($startOut)."
    }
    Start-Sleep -Seconds 5
    $launchedPid = Get-AppPid
    if (-not $launchedPid) { throw "$PackageName process not running after launch." }
    Add-StepLog "Launched $MainActivity (pid=$launchedPid)."

    $homeXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -Description 'home or sign-in' -Condition {
        param($x)
        ((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$')) -or
        (Test-UiMatches $x 'Enter server address|Sign in with a password|Username|Connect')
    }
    $signedIn = [bool]($homeXml -and (Test-UiMatches $homeXml 'Search') -and (Test-UiMatches $homeXml '^Home$'))

    $broadcastOk = $false
    $broadcastDetail = ''
    if ($signedIn) {
        if ($UsePublic) {
            $broadcastArgs = "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $PackageName"
            Add-StepLog 'Sending SET_GATEWAY without --es url to clear the override (public discovery).'
        }
        else {
            $broadcastArgs = "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $PackageName --es url $GatewayUrl"
            Add-StepLog "Sending SET_GATEWAY with $GatewayUrl."
        }
        $broadcastOut = Invoke-BoxBAdb -AdbArgs $broadcastArgs -AllowFailure
        $broadcastOk = $broadcastOut -match 'Broadcast completed'
        $broadcastDetail = if ($broadcastOk) {
            if ($UsePublic) { 'override cleared (broadcast sent without --es url)' } else { $GatewayUrl }
        }
        else {
            (@($broadcastOut -split "`r?`n") | Select-Object -Last 1)
        }
    }

    return [pscustomobject]@{
        Pid             = $launchedPid
        SignedIn        = $signedIn
        BroadcastOk     = $broadcastOk
        BroadcastDetail = $broadcastDetail
    }
}

# Airing cells carry no visible text marker (LIVE shows only on programmes flagged live), so a
# cell is airing when its "h:mm – h:mm AM/PM" range covers the emulator's local clock.
$GuideTimeRangePattern = '(\d{1,2}):(\d{2})\s*(AM|PM)?\s*[–-]\s*(\d{1,2}):(\d{2})\s*(AM|PM)'

function Get-DeviceNowMinutes {
    if ($script:deviceNowAt -and ((Get-Date) - $script:deviceNowAt).TotalSeconds -lt 30) {
        return $script:deviceNowMinutes
    }
    $out = (Invoke-BoxBAdb -AdbArgs 'shell date +%H:%M' -AllowFailure) -join "`n"
    if ($out -match '(\d{1,2}):(\d{2})') {
        $script:deviceNowMinutes = [int]$Matches[1] * 60 + [int]$Matches[2]
        $script:deviceNowAt = Get-Date
    }
    return $script:deviceNowMinutes
}

function Test-AiringText {
    param([string]$Text)
    if (-not $Text -or $Text -notmatch $GuideTimeRangePattern) { return $false }
    $toMinutes = { param([int]$h, [int]$m, [string]$ampm) (($h % 12) + $(if ($ampm -eq 'PM') { 12 } else { 0 })) * 60 + $m }
    $endAmPm = $Matches[6]
    $startAmPm = if ($Matches[3]) { $Matches[3] } else { $endAmPm }
    $start = & $toMinutes ([int]$Matches[1]) ([int]$Matches[2]) $startAmPm
    $end = & $toMinutes ([int]$Matches[4]) ([int]$Matches[5]) $endAmPm
    if (-not $Matches[3] -and $start -gt $end) {
        $start = & $toMinutes ([int]$Matches[1]) ([int]$Matches[2]) $(if ($endAmPm -eq 'PM') { 'AM' } else { 'PM' })
    }
    if ($end -le $start) { $end += 1440 }
    $now = Get-DeviceNowMinutes
    if ($null -eq $now) { return $false }
    if ($now -lt $start) { $now += 1440 }
    return ($now -ge $start -and $now -lt $end)
}

function Open-LiveTvGuideFromHome {
    <#
    .SYNOPSIS
        Navigates with the D-pad from Home to the Live TV tab, opens it, waits for the
        guide toolbar and programmes, and optionally waits for initial focus on an airing cell.
    #>
    param([switch]$WaitForNowFocus)

    $null = Move-FocusToTopBar
    for ($i = 0; $i -lt 8; $i++) {
        $barXml = Get-UiDumpXml
        if ($barXml -and (Get-FocusedText -Xml $barXml) -match '^Home$') { break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 250
    }
    $reachedTab = $false
    $focused = ''
    for ($i = 0; $i -lt 9; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { continue }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match '^Live TV$') { $reachedTab = $true; break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 250
    }
    if (-not $reachedTab) {
        return [pscustomobject]@{
            ReachedTab     = $false
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = ''
            GuideXml       = $null
            NowFocusedXml  = $null
        }
    }

    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
    $liveRoot = Wait-UiConditionOrNull -TimeoutSeconds 25 -Description 'Live TV destination' -Condition {
        param($x) [bool]((Test-UiMatches $x '^Live TV settings$') -or (Test-UiMatches $x 'Live TV is|Ask your server admin|No Live TV gateway'))
    }
    if (-not $liveRoot) {
        return [pscustomobject]@{
            ReachedTab     = $true
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = 'no Live TV toolbar and no availability text after OK on the tab'
            GuideXml       = $null
            NowFocusedXml  = $null
        }
    }
    if (-not (Test-UiMatches $liveRoot '^Live TV settings$')) {
        $state = (@(Get-NodesMatching -Xml $liveRoot -Pattern 'Live TV|gateway|enabled') | ForEach-Object { $_.GetAttribute('text') }) -join ' | '
        return [pscustomobject]@{
            ReachedTab     = $true
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = "availability screen instead of the guide: $state"
            GuideXml       = $null
            NowFocusedXml  = $null
        }
    }

    $guideXml = Wait-UiConditionOrNull -TimeoutSeconds $StepTimeoutSeconds -PollMs 1200 -Description 'guide programmes' -Condition {
        param($x) (Get-GuideVisibility -Xml $x).Visible
    }
    $nowFocusedXml = $null
    $nowFocusPath = 'none'
    if ($guideXml -and $WaitForNowFocus) {
        if (Test-AiringText (Get-FocusedText -Xml $guideXml)) {
            $nowFocusedXml = $guideXml
            $nowFocusPath = 'auto focus'
        }
        else {
            $nowFocusedXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 500 -Description 'freshly focused airing now cell' -Condition {
                param($x) Test-AiringText (Get-FocusedText -Xml $x)
            }
            if ($nowFocusedXml) {
                $nowFocusPath = 'auto focus'
            }
            else {
                # The app's auto focus can stop on the toolbar. Down from the toolbar goes to the entry now cell.
                $toolbarXml = Get-UiDumpXml
                $toolbarFocused = if ($toolbarXml) { Get-FocusedText -Xml $toolbarXml } else { '' }
                if ($toolbarFocused -cmatch '^(Search|Live TV settings)$') {
                    Add-StepLog "Auto focus stopped on toolbar '$toolbarFocused'; pressing DPAD_DOWN once to reach the now cell."
                    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 500
                    $nowFocusedXml = Wait-UiConditionOrNull -TimeoutSeconds 8 -PollMs 500 -Description 'airing now cell after DPAD_DOWN' -Condition {
                        param($x) Test-AiringText (Get-FocusedText -Xml $x)
                    }
                    if ($nowFocusedXml) { $nowFocusPath = 'after Down' }
                }
                else {
                    Add-StepLog "Auto focus ended on '$toolbarFocused', not the toolbar; no DPAD_DOWN fallback."
                }
            }
        }
    }

    return [pscustomobject]@{
        ReachedTab     = $true
        FocusedTab     = $focused
        ToolbarVisible = $true
        Availability   = ''
        GuideXml       = $guideXml
        NowFocusedXml  = $nowFocusedXml
        NowFocusPath   = $nowFocusPath
    }
}

function Open-FreshLiveTvGuide {
    <#
    .SYNOPSIS
        Reopens the Live TV guide cleanly from a fresh process launch so the grid starts
        with the airing now cell focused.
    #>
    param(
        [switch]$ClearLogcat,
        [switch]$WaitForNowFocus
    )

    $launch = Start-AppWithGateway -ClearLogcat:$ClearLogcat
    if (-not $launch.SignedIn) {
        return [pscustomobject]@{
            Pid           = $launch.Pid
            SignedIn      = $false
            GuideXml      = $null
            NowFocusedXml = $null
            FailureReason = 'Sign-in screen appeared instead of Home when reopening the guide'
        }
    }

    $opened = Open-LiveTvGuideFromHome -WaitForNowFocus:$WaitForNowFocus
    $reason = ''
    if (-not $opened.ReachedTab) {
        $reason = "Could not focus the Live TV tab with the D-pad (focused='$($opened.FocusedTab)')"
    }
    elseif (-not $opened.ToolbarVisible) {
        $reason = $opened.Availability
    }
    elseif (-not $opened.GuideXml) {
        $reason = "guide programmes did not load within ${StepTimeoutSeconds}s"
    }

    return [pscustomobject]@{
        Pid           = $launch.Pid
        SignedIn      = $true
        GuideXml      = $opened.GuideXml
        NowFocusedXml = $opened.NowFocusedXml
        NowFocusPath  = $opened.NowFocusPath
        FailureReason = $reason
    }
}

function Focus-RailRow {
    <#
    .SYNOPSIS
        Walks the expanded rail's rows with Up/Down until the focused row's text starts with
        [Pattern]. The rail restores focus to the selected group, so this is a short walk.
    #>
    param([Parameter(Mandatory)][string]$Pattern, [int]$MaxPresses = 14)

    for ($i = 0; $i -lt $MaxPresses; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { return $null }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match $Pattern) { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
    }
    for ($i = 0; $i -lt ($MaxPresses * 2); $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { return $null }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match $Pattern) { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 250
    }
    return $null
}

function Return-ToGuideGrid {
    <#
    .SYNOPSIS
        Moves focus off the rail and back into the guide grid (a rail row's `right` points at
        the grid's focus requester). Bounded: the rail collapses once it loses focus.
    #>
    param([int]$MaxPresses = 4)
    for ($i = 0; $i -lt $MaxPresses; $i++) {
        Invoke-BoxBAdb -AdbArgs "shell input keyevent $KEYCODE_DPAD_RIGHT" -AllowFailure | Out-Null
        Start-Sleep -Milliseconds 400
        $xml = Get-UiDumpXml
        if ($xml -and -not (Test-RailExpanded -Xml $xml)) { return $xml }
    }
    return (Get-UiDumpXml)
}

function Find-AndFocusAiringCell {
    <#
    .SYNOPSIS
        Puts real focus on the programme cell airing now: a grid cell whose "h:mm – h:mm AM/PM"
        range covers the emulator clock (LIVE shows only on programmes flagged live, so it is
        not an airing marker). Works from any starting focus. The open rail is closed first
        (Right returns to the grid), the toolbar steps down into the grid, and inside the grid
        focus moves Left or Right along its row towards the airing cell, or Up or Down towards
        the row that holds it.
    #>
    param([int]$MaxSteps = 40)

    $toolbarPattern = '^(Search|Live TV settings|Tune first channel|Home|Live TV|Movies|Series|For You|Calendar|Audiobooks)$'
    for ($i = 0; $i -lt $MaxSteps; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { return $null }
        if (Test-RailExpanded -Xml $xml) {
            $null = Return-ToGuideGrid
            continue
        }
        $focused = Get-FocusedNode -Xml $xml
        $focusedText = if ($focused) { Get-NodeSubtreeText -Node $focused } else { '' }
        if (Test-AiringText $focusedText) { return $xml }
        if ($focusedText -match $toolbarPattern) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 350
            continue
        }
        $focusedRect = if ($focused) { Get-BoundsRect -Bounds $focused.GetAttribute('bounds') } else { $null }
        if (-not $focusedRect) {
            # Nothing in the grid holds focus (a dialog or a container): nudge right into the grid.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 350
            continue
        }
        $focusedY = ($focusedRect.Y1 + $focusedRect.Y2) / 2
        $focusedX = ($focusedRect.X1 + $focusedRect.X2) / 2

        # An airing time range whose centre lies inside the focused cell's band is on the same row.
        # Otherwise the nearest airing range decides the vertical direction. With no airing range on
        # screen the airing row is most likely above (the guide scrolls down), so go up.
        $sameRow = $null
        $direction = $KEYCODE_DPAD_UP
        $nearestDy = [double]::MaxValue
        foreach ($n in @(Get-NodesMatching -Xml $xml -Pattern $GuideTimeRangePattern)) {
            if (-not (Test-AiringText $n.GetAttribute('text'))) { continue }
            $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
            if (-not $r) { continue }
            $liveY = ($r.Y1 + $r.Y2) / 2
            if ($liveY -ge $focusedRect.Y1 -and $liveY -le $focusedRect.Y2) {
                $sameRow = $r
                break
            }
            $dy = [Math]::Abs($liveY - $focusedY)
            if ($dy -lt $nearestDy) {
                $nearestDy = $dy
                if ($liveY -lt $focusedY) { $direction = $KEYCODE_DPAD_UP } else { $direction = $KEYCODE_DPAD_DOWN }
            }
        }
        if ($sameRow) {
            $liveX = ($sameRow.X1 + $sameRow.X2) / 2
            if ($liveX -gt $focusedX) { $sideKey = $KEYCODE_DPAD_RIGHT } else { $sideKey = $KEYCODE_DPAD_LEFT }
            Send-KeyEvent -KeyCode $sideKey -SettleMs 350
        }
        else {
            Send-KeyEvent -KeyCode $direction -SettleMs 350
        }
    }
    return (Get-UiDumpXml)
}

function Get-ResumedActivitySummary {
    $raw = Invoke-BoxBAdb -AdbArgs 'shell dumpsys activity activities' -AllowFailure
    $parts = [System.Collections.Generic.List[string]]::new()
    foreach ($line in ($raw -split "`r?`n")) {
        if ($line -match '(?<kind>topResumedActivity|mResumedActivity)') {
            $kind = $Matches['kind']
            if ($line -match '([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)') {
                $parts.Add("$kind=$($Matches[1])")
            }
            else {
                $parts.Add($line.Trim())
            }
        }
    }
    if ($parts.Count -eq 0) { return '(none)' }
    return (Protect-Text (($parts | Select-Object -Unique) -join ', '))
}

function Get-J9BackLogcatTail {
    param([int]$MaxLines = 15)
    $raw = Invoke-BoxBAdb -AdbArgs 'shell logcat -d -v brief' -AllowFailure
    $matched = [System.Collections.Generic.List[string]]::new()
    foreach ($line in ($raw -split "`r?`n")) {
        $trimmed = $line.Trim()
        if ($trimmed -notmatch '^[VDIWEF]/') { continue }
        if ($trimmed -match 'GrainwaveLive|LivePerf|OnBackInvoked|BackHandler|ExoPlayerImpl') {
            $matched.Add((Protect-Text $trimmed))
        }
    }
    if ($matched.Count -eq 0) { return @('(none)') }
    return @($matched | Select-Object -Last $MaxLines)
}

function Format-J9BackDiagLine {
    param(
        [Parameter(Mandatory)][int]$PressNumber,
        [Parameter(Mandatory)][bool]$GuideOnScreen,
        [xml]$Xml,
        [Parameter(Mandatory)][string]$ActivitySummary
    )
    $focusDesc = '(no dump)'
    $textsDesc = '(no dump)'
    if ($Xml) {
        $focused = Get-FocusedNode -Xml $Xml
        if ($focused) {
            $ft = ((Get-NodeSubtreeText -Node $focused) -replace '[\r\n]+', ' ').Trim()
            $fb = $focused.GetAttribute('bounds')
            $focusDesc = "'$(Protect-Text $ft)'@$fb"
        }
        else {
            $focusDesc = '(none)'
        }
        $texts = [System.Collections.Generic.List[string]]::new()
        $seen = [System.Collections.Generic.HashSet[string]]::new()
        foreach ($n in $Xml.SelectNodes('//node')) {
            $t = $n.GetAttribute('text')
            if ([string]::IsNullOrWhiteSpace($t)) { continue }
            $clean = (Protect-Text (($t -replace '[\r\n]+', ' ').Trim()))
            if ($clean -and $seen.Add($clean)) {
                $texts.Add($clean)
                if ($texts.Count -ge 12) { break }
            }
        }
        $textsDesc = if ($texts.Count -gt 0) { '[' + ($texts -join '; ') + ']' } else { '[]' }
    }
    return ("back=$PressNumber guide=$GuideOnScreen activity=$ActivitySummary focused=$focusDesc texts=$textsDesc")
}

# --- start the emulator when it is not attached -------------------------------

function Start-BoxBEmulator {
    if (-not (Test-Path -LiteralPath $EmulatorInvokePath)) {
        Add-StepLog "Emulator invoke script not found at $EmulatorInvokePath; cannot start the AVD."
        return $false
    }
    Add-StepLog "Starting the emulator host emulator via $EmulatorInvokePath start -ExtraArgs '-TimeoutSec','900'..."
    try {
        $out = & pwsh -NoProfile -NonInteractive -File $EmulatorInvokePath start -HostName $SshTarget -ExtraArgs '-TimeoutSec', '900' 2>&1
        $rc = $LASTEXITCODE
        Add-StepLog "Emulator start exit $rc."
        if ($rc -ne 0) {
            $tail = @($out | Out-String).Trim() -split "`r?`n" | Select-Object -Last 3
            Add-StepLog ("Emulator start output: " + ($tail -join ' / '))
            return $false
        }
        return $true
    }
    catch {
        Add-StepLog "Emulator start failed: $($_.Exception.Message)"
        return $false
    }
}

# -----------------------------------------------------------------------------
New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

$scriptExitCode = 0
$appPid = $null
$guideReady = $false
$guardBefore = [pscustomobject]@{ Ok = $false; Count = -1; Raw = '' }

try {
    # --- 0. emulator ---------------------------------------------------------
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
    $attached = [bool]($devicesOut -match "(?m)^$([regex]::Escape($Serial))\s+device\b")
    if (-not $attached) {
        Add-StepLog "Emulator $Serial is not attached on $SshTarget; starting it."
        $started = Start-BoxBEmulator
        $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
        $attached = [bool]($devicesOut -match "(?m)^$([regex]::Escape($Serial))\s+device\b")
        if (-not $attached) {
            Add-Check -Name 'emulator attached and booted' -Status 'FAIL' `
                -Detail "$Serial is not attached after a start attempt (start ok=$started); start it with $EmulatorInvokePath start"
            throw "Emulator $Serial is not attached in 'device' state on $SshTarget."
        }
    }
    $booted = $null
    $bootDeadline = (Get-Date).AddSeconds(180)
    while ((Get-Date) -lt $bootDeadline) {
        $booted = Get-BootCompleted
        if ($booted -eq '1') { break }
        Start-Sleep -Seconds 5
    }
    Add-StepLog "Emulator $Serial attached, sys.boot_completed=$booted."
    Add-Check -Name 'emulator attached and booted' -Status $(if ($booted -eq '1') { 'PASS' } else { 'FAIL' }) `
        -Detail "sys.boot_completed=$booted"
    if ($booted -ne '1') { throw "Emulator did not finish booting (sys.boot_completed=$booted)." }

    # --- 1. install over the old build, preserving data ----------------------
    if ($SkipInstall) {
        Add-Check -Name 'universal debug APK installed with -r (data preserved)' -Status 'SKIP' -Detail '-SkipInstall'
    }
    elseif (-not (Test-Path -LiteralPath $LocalApk)) {
        Add-Check -Name 'universal debug APK installed with -r (data preserved)' -Status 'FAIL' -Detail "APK not found: $LocalApk"
        throw "APK not found: $LocalApk"
    }
    else {
        $pkgOut = Invoke-BoxBAdb -AdbArgs "shell pm list packages $PackageName" -AllowFailure
        $hadPackage = [bool]($pkgOut -match "package:$([regex]::Escape($PackageName))\b")
        $firstBefore = ''
        if ($hadPackage) {
            $dumpsys = Invoke-BoxBAdb -AdbArgs "shell dumpsys package $PackageName" -AllowFailure
            if ($dumpsys -match 'firstInstallTime=([0-9-]+ [0-9:]+)') { $firstBefore = $Matches[1] }
        }
        & scp -o BatchMode=yes -q $LocalApk "${SshTarget}:$($RemoteApk -replace '\\', '/')" 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "scp of $LocalApk to emulator host failed (exit $LASTEXITCODE)" }
        $installOut = Invoke-BoxBAdb -AdbArgs "install -r '$RemoteApk'" -AllowFailure
        $installOk = $installOut -match '\bSuccess\b'
        $dumpsysAfter = Invoke-BoxBAdb -AdbArgs "shell dumpsys package $PackageName" -AllowFailure
        $firstAfter = ''
        if ($dumpsysAfter -match 'firstInstallTime=([0-9-]+ [0-9:]+)') { $firstAfter = $Matches[1] }
        $dataPreserved = (-not $hadPackage) -or ($firstBefore -eq $firstAfter)
        Add-Check -Name 'universal debug APK installed with -r (data preserved)' `
            -Status $(if ($installOk -and $dataPreserved) { 'PASS' } else { 'FAIL' }) `
            -Detail "install=$(if ($installOk) { 'Success' } else { (@($installOut -split "`n") | Select-Object -Last 1) }); firstInstallTime before=$firstBefore after=$firstAfter"
        Add-StepLog "Installed $([IO.Path]::GetFileName($LocalApk)) over the previous build."
    }

    # --- 2. launch, signed-in precondition -----------------------------------
    $launch = Start-AppWithGateway -ClearLogcat
    $appPid = $launch.Pid
    if (-not $launch.SignedIn) {
        $script:signInRequired = $true
        Add-Check -Name 'app signed in (precondition)' -Status 'FAIL' `
            -Detail 'the emulator has no Silo session; the QA user is signed in by the orchestrator (this script never guesses credentials)'
        throw 'Sign-in required: the emulator is not signed in as the QA user.'
    }
    Add-Check -Name 'app signed in (precondition)' -Status 'PASS' -Detail 'Home + top menu visible'

    # --- 3. gateway override (deterministic, LAN-fast) -----------------------
    Add-Check -Name 'debug SET_GATEWAY broadcast delivered' -Status $(if ($launch.BroadcastOk) { 'PASS' } else { 'FAIL' }) -Detail $launch.BroadcastDetail

    # --- 4. streams-guard baseline -------------------------------------------
    $guardBefore = Invoke-StreamsGuard -Mode 'Before'
    $streamsBefore = if ($guardBefore.Ok) { "$($guardBefore.Count)" } else { '(unavailable)' }
    Add-StepLog "streams-guard baseline on primary: $streamsBefore active stream(s)."

    # --- 5. open the Live TV tab with the D-pad ------------------------------
    $j1Open = Open-LiveTvGuideFromHome
    Add-Check -Name 'D-pad reaches the Live TV tab' -Status $(if ($j1Open.ReachedTab) { 'PASS' } else { 'FAIL' }) -Detail "focused='$($j1Open.FocusedTab)'"
    if (-not $j1Open.ReachedTab) { throw 'Could not focus the Live TV tab with the D-pad.' }

    if (-not $j1Open.ToolbarVisible) {
        Add-Check -Name 'Live TV destination opened' -Status 'FAIL' -Detail $j1Open.Availability
        if ($j1Open.Availability -match '^availability screen') {
            throw 'Live TV is not enabled for the signed-in user, so the W4 journeys cannot run.'
        }
        throw 'The Live TV destination did not open.'
    }
    Add-Check -Name 'Live TV destination opened' -Status 'PASS' -Detail 'guide toolbar (Search / Live TV settings) visible'

    # --- JOURNEY 1: the guide shows programmes -------------------------------
    $guideXml = $j1Open.GuideXml
    if ($guideXml) {
        $vis = Get-GuideVisibility -Xml $guideXml
        Add-Check -Name 'J1 guide shows programme titles and the header ruler' -Status 'PASS' `
            -Detail "ruler labels=$($vis.ClockCount), cell time ranges=$($vis.RangeCount), titles=$($vis.TitleCount) ('$($vis.SampleTitle)'), LIVE cells=$($vis.LiveCount)"
        $guideReady = $true
    }
    else {
        $lastXml = Get-UiDumpXml
        $vis = if ($lastXml) { Get-GuideVisibility -Xml $lastXml } else { $null }
        $detail = if ($vis) {
            "ruler labels=$($vis.ClockCount), cell time ranges=$($vis.RangeCount), titles=$($vis.TitleCount) after ${StepTimeoutSeconds}s"
        }
        else { 'no UI dump could be read' }
        Add-Check -Name 'J1 guide shows programme titles and the header ruler' -Status 'FAIL' -Detail $detail
    }
    try {
        Save-EmulatorScreenshot -LocalPath $GuideScreenshotPath
        Add-Check -Name 'J1 guide screenshot saved' -Status 'PASS' -Detail $GuideScreenshotPath
        Add-StepLog "Saved the guide screenshot $GuideScreenshotPath."
    }
    catch {
        Add-Check -Name 'J1 guide screenshot saved' -Status 'FAIL' -Detail $_.Exception.Message
    }

    if (-not $guideReady) {
        Add-SkipChecks -Reason 'the guide never showed programmes, so the grid journeys cannot run' -Names @(
            'J2 focus moves 20 rows down and 10 cells right',
            'J2 no FATAL logcat line for the package',
            'J3 group rail opens from the first column',
            'J3 selecting another group changes the rows',
            'J3 rail screenshot saved',
            'J4 OK on the airing cell tunes (LivePerf first_frame)',
            'J4 fullscreen player on screen',
            'J5 banner shows after each of the three CHANNEL_UP presses',
            'J5 three new tune_start lines recorded',
            'J5 zap screenshot saved',
            'J5 streams-guard stays within baseline + 1 streams while the player is on screen',
            'J6 number entry overlay shows the typed digits',
            'J6 number entry commits a tune_start',
            'J7 KEYCODE_LAST_CHANNEL flips back to the previous channel',
            'J8 OK in the player opens the mini-guide',
            'J8 Back closes the mini-guide',
            'J8 OSD screenshot saved',
            'J9 search opens from KEYCODE_SEARCH',
            'J9 typing espn shows result cards',
            'J9 search screenshot saved',
            'J10 long-press opens the channel actions dialog',
            'J10 favorite is on screen',
            'J10 gateway /me/favorites contains the channel id',
            'J10 favorites evidence file written'
        )
        throw 'The guide did not render programmes; stopping the journeys here so the gate reports the real failure.'
    }

    # --- JOURNEY 2: 20 rows down, 10 cells right -----------------------------
    $beforeXml = Get-UiDumpXml
    $beforeFocus = if ($beforeXml) { Get-FocusedNode -Xml $beforeXml } else { $null }
    $beforeSignature = if ($beforeFocus) { (Get-NodeSubtreeText -Node $beforeFocus) + '@' + $beforeFocus.GetAttribute('bounds') } else { '' }
    for ($i = 0; $i -lt 20; $i++) {
        Invoke-BoxBAdb -AdbArgs "shell input keyevent $KEYCODE_DPAD_DOWN" -AllowFailure | Out-Null
        Start-Sleep -Milliseconds 120
    }
    for ($i = 0; $i -lt 10; $i++) {
        Invoke-BoxBAdb -AdbArgs "shell input keyevent $KEYCODE_DPAD_RIGHT" -AllowFailure | Out-Null
        Start-Sleep -Milliseconds 120
    }
    Start-Sleep -Milliseconds 700
    $afterXml = Get-UiDumpXml
    $afterFocus = if ($afterXml) { Get-FocusedNode -Xml $afterXml } else { $null }
    $afterSignature = if ($afterFocus) { (Get-NodeSubtreeText -Node $afterFocus) + '@' + $afterFocus.GetAttribute('bounds') } else { '' }
    $focusMoved = ($beforeSignature -ne '') -and ($afterSignature -ne '') -and ($beforeSignature -ne $afterSignature)
    Add-Check -Name 'J2 focus moves 20 rows down and 10 cells right' -Status $(if ($focusMoved) { 'PASS' } else { 'FAIL' }) `
        -Detail "before='$beforeSignature' after='$afterSignature'"

    $fatal = Get-FatalLogcatForPackage -AppPid (Get-AppPid)
    Add-Check -Name 'J2 no FATAL logcat line for the package' -Status $(if ($fatal -eq '(none)') { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($fatal -eq '(none)') { 'none' } else { $fatal })

    # --- JOURNEY 3: the group rail ------------------------------------------
    Add-StepLog 'J3: reopening the Live TV guide fresh so the now cell starts focused.'
    $j3Open = Open-FreshLiveTvGuide -WaitForNowFocus
    if ($j3Open.Pid) { $appPid = $j3Open.Pid }
    $j3StartXml = $j3Open.NowFocusedXml
    $j3Focused = if ($j3StartXml) { Get-FocusedNode -Xml $j3StartXml } else { $null }
    $j3FocusedText = if ($j3Focused) { Get-NodeSubtreeText -Node $j3Focused } else {
        $j3FallbackXml = if ($j3Open.GuideXml) { $j3Open.GuideXml } else { Get-UiDumpXml }
        if ($j3FallbackXml) { Get-FocusedText -Xml $j3FallbackXml } else { '' }
    }
    $j3OnAiringCell = [bool](Test-AiringText $j3FocusedText)
    Add-StepLog "J3 now-cell focus path: $($j3Open.NowFocusPath)"

    $railXml = $null
    $railFailDetail = 'the rail never expanded (no Favorites/All rows in the dump)'
    if (-not $j3OnAiringCell) {
        $railFailDetail = if ($j3Open.FailureReason) {
            "$($j3Open.FailureReason) (focused='$j3FocusedText')"
        }
        else {
            "fresh guide did not focus an airing now cell (focused='$j3FocusedText')"
        }
    }
    else {
        # Clear logcat so the LiveRail trace in a failure record covers only this journey's presses.
        Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null
        $xml = $j3StartXml
        $rect = Get-BoundsRect -Bounds $j3Focused.GetAttribute('bounds')
        if ($rect) {
            $leftEdge = Get-RowLeftEdge -Xml $xml -Band $rect
            if ($rect.X1 -gt ($leftEdge + 8)) {
                for ($i = 0; $i -lt 12; $i++) {
                    $prevLeft = $rect.X1
                    Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 300
                    $xml = Get-UiDumpXml
                    if (-not $xml) { break }
                    if (Test-RailOpenWithFocus -Xml $xml) { $railXml = $xml; break }
                    $curFocused = Get-FocusedNode -Xml $xml
                    $curRect = if ($curFocused) { Get-BoundsRect -Bounds $curFocused.GetAttribute('bounds') } else { $null }
                    if (-not $curRect) { break }
                    if ($curRect.X1 -ge $prevLeft) {
                        $rect = $curRect
                        break
                    }
                    $rect = $curRect
                    $leftEdge = Get-RowLeftEdge -Xml $xml -Band $rect
                    if ($rect.X1 -le ($leftEdge + 8)) { break }
                }
            }
            if (-not $railXml) {
                $rowStartText = if ($xml) { Get-FocusedText -Xml $xml } else { '' }
                Add-StepLog "J3 row-start focus before the rail press: '$rowStartText'"
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 500
                $railXml = Wait-UiConditionOrNull -TimeoutSeconds 5 -PollMs 400 -Description 'expanded group rail' -Condition {
                    param($x) Test-RailOpenWithFocus -Xml $x
                }
                if (-not $railXml) { $railXml = Get-UiDumpXml }
            }
        }
    }

    $railOpen = Test-RailOpenWithFocus -Xml $railXml
    if (-not $railOpen) { Save-J3FailureDiagnostics -Xml $railXml }
    $railLabels = ''
    if ($railOpen) {
        $railLabels = (@(Get-NodesMatching -Xml $railXml -Pattern '^(Favorites|All|Default Group)$') | ForEach-Object { $_.GetAttribute('text') }) -join ', '
    }
    Add-Check -Name 'J3 group rail opens from the first column' -Status $(if ($railOpen) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($railOpen) { "rail rows visible: $railLabels" } else { $railFailDetail })

    # Baseline from the dump taken WHILE the rail is expanded: the rail's own rows ("Favorites",
    # "All") appear in both dumps, so only the channel rows and programmes can move the digest.
    $rowsBeforeSwitch = if ($railXml) { Get-UiTextDigest -Xml $railXml } else { '' }
    $switched = $false
    if ($railOpen) {
        $railFocusText = Get-FocusedText -Xml $railXml
        # Move to a neighbouring rail row, then OK. Down first; Up when Down does not move
        # (the last row). The target must be a rail row and differ from the starting row, so
        # the rail's own first row ('All' or 'Favorites') never has to be the one not pressed.
        $targetXml = $null
        foreach ($moveKey in @($KEYCODE_DPAD_DOWN, $KEYCODE_DPAD_UP)) {
            Send-KeyEvent -KeyCode $moveKey -SettleMs 350
            $probeXml = Get-UiDumpXml
            if ($probeXml -and (Test-RailRowFocused -Xml $probeXml) -and ((Get-FocusedText -Xml $probeXml) -ne $railFocusText)) {
                $targetXml = $probeXml
                break
            }
        }
        $targetLabel = if ($targetXml) { Get-FocusedText -Xml $targetXml } else { '(no other rail row reachable)' }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
        $switchDeadline = (Get-Date).AddSeconds($StepTimeoutSeconds)
        while ((Get-Date) -lt $switchDeadline) {
            $nowXml = Get-UiDumpXml
            if ($nowXml) {
                $rowsNow = Get-UiTextDigest -Xml $nowXml
                if ($rowsNow -ne $rowsBeforeSwitch) { $switched = $true; break }
            }
            Start-Sleep -Milliseconds 800
        }
        Add-Check -Name 'J3 selecting another group changes the rows' -Status $(if ($switched) { 'PASS' } else { 'FAIL' }) `
            -Detail "from group '$railFocusText' to '$targetLabel' (rows changed: $switched)"

        try {
            Save-EmulatorScreenshot -LocalPath $RailScreenshotPath
            Add-Check -Name 'J3 rail screenshot saved' -Status 'PASS' -Detail $RailScreenshotPath
        }
        catch {
            Add-Check -Name 'J3 rail screenshot saved' -Status 'FAIL' -Detail $_.Exception.Message
        }

        # Restore the "All" group while the rail is open, then close the rail before J4 reopens fresh.
        if ($switched) {
            $railCurXml = Get-UiDumpXml
            if (Test-RailExpanded -Xml $railCurXml) {
                $allRow = Focus-RailRow -Pattern '^All\b'
                if ($allRow) {
                    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
                    Add-StepLog 'Restored the "All" group after J3.'
                }
            }
        }
        $afterCloseXml = Return-ToGuideGrid
        if (Test-RailExpanded -Xml $afterCloseXml) {
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 400
        }
    }
    else {
        Add-Check -Name 'J3 selecting another group changes the rows' -Status 'SKIP' -Detail 'the rail never expanded'
        Add-Check -Name 'J3 rail screenshot saved' -Status 'SKIP' -Detail 'the rail never expanded'
    }

    # --- JOURNEY 4: tune the airing cell ------------------------------------
    # logcat is cleared BEFORE the fresh guide opens on the airing cell: the guide's preview pane
    # shares the one controller (and the one stream slot), so the preview's tune and the
    # fullscreen tune are the same tune, and either first_frame proves playback started.
    Add-StepLog 'J4: reopening the Live TV guide fresh so the airing now cell starts focused.'
    $j4Open = Open-FreshLiveTvGuide -ClearLogcat -WaitForNowFocus
    if ($j4Open.Pid) { $appPid = $j4Open.Pid }
    $airingXml = $j4Open.NowFocusedXml
    $airingFocused = if ($airingXml) { Get-FocusedText -Xml $airingXml } else {
        $j4FallbackXml = if ($j4Open.GuideXml) { $j4Open.GuideXml } else { Get-UiDumpXml }
        if ($j4FallbackXml) { Get-FocusedText -Xml $j4FallbackXml } else { '' }
    }
    $onAiringCell = [bool](Test-AiringText $airingFocused)
    Add-StepLog "Airing cell focus: $airingFocused (path: $($j4Open.NowFocusPath))"

    $tuneStarted = $false
    $firstFrameLine = '(none)'
    $playerXml = $null
    if ($onAiringCell) {
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 600
        $null = Dismiss-SystemCling
        $ffDeadline = (Get-Date).AddSeconds($FirstFrameTimeoutSeconds)
        while ((Get-Date) -lt $ffDeadline) {
            foreach ($m in (Get-LivePerfMarks)) {
                if ($m.Name -eq 'first_frame') { $firstFrameLine = $m.Raw; $tuneStarted = $true; break }
            }
            if ($tuneStarted) { break }
            Start-Sleep -Seconds 2
        }
        $playerXml = Get-UiDumpXml
    }
    $j4FailDetail = if ($j4Open.FailureReason) {
        "$($j4Open.FailureReason) (focused cell: '$airingFocused')"
    }
    else {
        "no LivePerf first_frame after ${FirstFrameTimeoutSeconds}s (focused cell: '$airingFocused')"
    }
    Add-Check -Name 'J4 OK on the airing cell tunes (LivePerf first_frame)' -Status $(if ($tuneStarted) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($tuneStarted) { $firstFrameLine } else { $j4FailDetail })

    $playerVisible = Test-PlayerOnScreen -Xml $playerXml
    $guideStillThere = if ($playerXml) { [bool](Test-GuideOnScreen -Xml $playerXml) } else { 'no dump' }
    Add-Check -Name 'J4 fullscreen player on screen' -Status $(if ($playerVisible) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($playerVisible) { 'guide toolbar gone; player surface/banner in the tree' } else { "guide toolbar still present: $guideStillThere" })

    if (-not ($playerVisible -and $tuneStarted)) {
        Add-SkipChecks -Reason 'the tune journey did not reach a playing fullscreen player' -Names @(
            'J5 banner shows after each of the three CHANNEL_UP presses',
            'J5 three new tune_start lines recorded',
            'J5 zap screenshot saved',
            'J5 streams-guard stays within baseline + 1 streams while the player is on screen',
            'J6 number entry overlay shows the typed digits',
            'J6 number entry commits a tune_start',
            'J7 KEYCODE_LAST_CHANNEL flips back to the previous channel',
            'J8 OK in the player opens the mini-guide',
            'J8 Back closes the mini-guide',
            'J8 OSD screenshot saved',
            'J9 search opens from KEYCODE_SEARCH',
            'J9 typing espn shows result cards',
            'J9 search screenshot saved',
            'J10 long-press opens the channel actions dialog',
            'J10 favorite is on screen',
            'J10 gateway /me/favorites contains the channel id',
            'J10 favorites evidence file written'
        )
        throw 'Playback never started, so the player journeys cannot run.'
    }

    # --- JOURNEY 5: zap up three times --------------------------------------
    $zapBaseIds = Get-TuneStartIds
    $zapBaseCount = $zapBaseIds.Count
    $banners = [System.Collections.Generic.List[string]]::new()
    for ($i = 1; $i -le 3; $i++) {
        $zapXml = Get-UiDumpAfterKeys -KeyCodes @($KEYCODE_CHANNEL_UP) -SettleMs 0
        if (Test-BannerVisible -Xml $zapXml) {
            $bannerText = Get-BannerText -Xml $zapXml
            $banners.Add("$i=$bannerText")
        }
        else {
            $banners.Add("$i=(absent)")
        }
        if ($i -lt 3) { Start-Sleep -Milliseconds 1000 }
    }
    $lastZapAt = Get-Date
    $allBanners = @($banners | Where-Object { $_ -notmatch '\(absent\)' }).Count -eq 3
    Add-Check -Name 'J5 banner shows after each of the three CHANNEL_UP presses' -Status $(if ($allBanners) { 'PASS' } else { 'FAIL' }) `
        -Detail ($banners -join '; ')

    try {
        Save-EmulatorScreenshot -LocalPath $ZapScreenshotPath
        Add-Check -Name 'J5 zap screenshot saved' -Status 'PASS' -Detail $ZapScreenshotPath
    }
    catch {
        Add-Check -Name 'J5 zap screenshot saved' -Status 'FAIL' -Detail $_.Exception.Message
    }

    $zapIds = $null
    $zapDeadline = (Get-Date).AddSeconds($StepTimeoutSeconds)
    while ((Get-Date) -lt $zapDeadline) {
        $ids = Get-TuneStartIds
        if ($ids.Count -ge $zapBaseCount + 3) { $zapIds = $ids; break }
        Start-Sleep -Seconds 2
    }
    $recordedAt = Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'
    $gatewayLabel = if ($UsePublic) { "$PublicBase/livetv (public discovery)" } else { $GatewayUrl }
    if ($zapIds) {
        $newZapIds = @($zapIds[$zapBaseCount..($zapIds.Count - 1)])
        Add-Check -Name 'J5 three new tune_start lines recorded' -Status 'PASS' `
            -Detail ("tune_start ch=" + ($newZapIds -join ', ch='))
        $zapTextLines.Add("task-47-silo-livetv-zap.txt - zap / number entry / last channel proof")
        $zapTextLines.Add("run $recordedAt; gateway $gatewayLabel")
        $zapTextLines.Add('Zap up x3 (KEYCODE_CHANNEL_UP, 1 s apart) - LivePerf tune_start lines:')
        foreach ($id in $newZapIds) { $zapTextLines.Add("tune_start ch=$id") }
        $zapTextLines.Add("banner after each press: " + ($banners -join '; '))
    }
    else {
        $ids = Get-TuneStartIds
        $newZapIds = if ($ids.Count -gt $zapBaseCount) { @($ids[$zapBaseCount..($ids.Count - 1)]) } else { @() }
        Add-Check -Name 'J5 three new tune_start lines recorded' -Status 'FAIL' `
            -Detail ("expected 3, saw $($newZapIds.Count) after ${StepTimeoutSeconds}s (tune_start ch=" + ($newZapIds -join ', ch=') + ')')
        $zapTextLines.Add("task-47-silo-livetv-zap.txt - zap / number entry / last channel proof")
        $zapTextLines.Add("run $recordedAt; gateway $gatewayLabel")
        $zapTextLines.Add("Zap up x3: expected three tune_start lines, saw $($newZapIds.Count):")
        foreach ($id in $newZapIds) { $zapTextLines.Add("tune_start ch=$id") }
        $zapTextLines.Add("banner after each press: " + ($banners -join '; '))
    }

    # Preview + fullscreen share one controller by design, so while a player is on screen the
    # provider should show this app's one stream, on top of any stream left from before the run
    # (the baseline). After a zap, ExoPlayer closes the old HTTP read asynchronously and the gateway
    # keeps the old upstream for an idle linger period, so the counter can read one above the
    # baseline for a while (observed: 3 and 2 right after the zap, then settled). Reads run at +3,
    # +6, +10, +15, +20 and +30 s after the last zap. PASS on the first reading at or below
    # baseline + 1. FAIL only if no reading passes and every reading after +10 s is at or above
    # baseline + 2. The baseline is the count read before playback; when it could not be read it
    # counts as 0. The transient maximum over all reads goes in the detail.
    # Linger reference: Dispatcharr STREAM_TIMEOUT = 20 s (no-data disconnect, proxy_config.py) and
    # the 3 s idle-stop grace (channel-start.ps1); the +30 s window covers both.
    $guardBaseline = 0
    $guardBaselineNote = 'baseline unavailable, counted as 0'
    $parsedBaseline = 0
    if ([int]::TryParse("$streamsBefore", [ref]$parsedBaseline)) {
        $guardBaseline = $parsedBaseline
        $guardBaselineNote = "baseline $parsedBaseline"
    }
    $guardPassCeiling = $guardBaseline + 1
    $guardOffsets = @(3, 6, 10, 15, 20, 30)
    $guardWindowEnd = $guardOffsets[-1]
    $guardReads = [System.Collections.Generic.List[string]]::new()
    $guardTransientMax = -1
    $guardLastOk = -1
    $guardLateOk = [System.Collections.Generic.List[int]]::new()
    $guardSettled = -1
    $guardSettledAt = 0
    foreach ($offsetSec in $guardOffsets) {
        $waitMs = [int](($lastZapAt.AddSeconds($offsetSec) - (Get-Date)).TotalMilliseconds)
        if ($waitMs -gt 0) { Start-Sleep -Milliseconds $waitMs }
        $guard = Invoke-StreamsGuard -Mode 'Check' -WithinSec 25
        if (-not $guard.Ok) {
            $guardReads.Add("+${offsetSec}s=unavailable")
            continue
        }
        $guardReads.Add("+${offsetSec}s=$($guard.Count)")
        $guardLastOk = $guard.Count
        if ($guard.Count -gt $guardTransientMax) { $guardTransientMax = $guard.Count }
        if ($offsetSec -gt 10) { $guardLateOk.Add($guard.Count) }
        if ($guard.Count -le $guardPassCeiling) {
            $guardSettled = $guard.Count
            $guardSettledAt = $offsetSec
            break
        }
    }
    $guardReadText = $guardReads -join ', '
    $guardTail = "$guardBaselineNote; transient max $guardTransientMax; reads $guardReadText; linger window +3s..+${guardWindowEnd}s (Dispatcharr STREAM_TIMEOUT 20s, idle-stop grace 3s)"
    if ($guardSettled -ge 0) {
        $streamsDuring = "$guardSettled"
        $guardStatus = 'PASS'
        $guardDetail = "reading $guardSettled on the +${guardSettledAt}s read is within baseline+1 (ceiling $guardPassCeiling); $guardTail"
    }
    elseif ($guardLateOk.Count -gt 0) {
        $streamsDuring = "$guardLastOk"
        $guardStatus = 'FAIL'
        $guardDetail = "every reading after +10s is at or above baseline+2 (ceiling $guardPassCeiling exceeded); $guardTail"
    }
    elseif ($guardLastOk -ge 0) {
        # Readings exist but none came after +10s, so the FAIL rule cannot be judged.
        $streamsDuring = "$guardLastOk"
        $guardStatus = 'SKIP'
        $guardDetail = "no reading after +10s, so the FAIL rule cannot be judged; $guardTail"
    }
    else {
        $streamsDuring = '(unavailable)'
        $guardStatus = 'SKIP'
        $guardDetail = "streams-guard unavailable on every read; reads $guardReadText; $guardBaselineNote"
    }
    Add-Check -Name 'J5 streams-guard stays within baseline + 1 streams while the player is on screen' `
        -Status $guardStatus -Detail $guardDetail

    # --- JOURNEY 6: number entry -------------------------------------------
    $beforeNumbers = Get-TuneStartIds
    $digitsXml = $null
    $digitsSeen = ''
    for ($attempt = 1; $attempt -le 2; $attempt++) {
        # Text and dump in one ssh round trip: the buffer commits 1500 ms after the last
        # digit, so a separate dump call would usually read the tree after the overlay left.
        $digitsXml = Invoke-BoxBUiDump -TypeText '7001'
        if ($digitsXml) {
            # A prefix of the typed number is accepted ("70", "700", "7001"): the overlay
            # redraws per digit. A banner in the same tree also carries the channel number,
            # so a partial match only counts when no banner is up.
            $bannerUp = Test-BannerVisible -Xml $digitsXml
            $candidate = ''
            foreach ($n in (Get-NodesMatching -Xml $digitsXml -Pattern '^7(0(0(1)?)?)?$')) {
                $t = $n.GetAttribute('text')
                if ($t.Length -ge 2 -and ($t -eq '7001' -or -not $bannerUp)) { $candidate = $t; break }
            }
            if ($candidate) { $digitsSeen = $candidate; break }
        }
        Start-Sleep -Seconds 3
    }
    Add-Check -Name 'J6 number entry overlay shows the typed digits' -Status $(if ($digitsSeen) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($digitsSeen) { "digits overlay showed '$digitsSeen' after input text 7001" } else { 'no digits node in the dump; a uiautomator round trip can outlast the 1500 ms commit window, so the overlay was not caught' })

    $numberId = Wait-NewTuneStart -AfterCount $beforeNumbers.Count -TimeoutSeconds 25
    Add-Check -Name 'J6 number entry commits a tune_start' -Status $(if ($numberId) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($numberId) { "tune_start ch=$numberId (the first channel numbered at or above the typed number)" } else { 'no new tune_start within 25 s of the digits' })
    if ($numberId) { $zapTextLines.Add("number entry 7001: tune_start ch=$numberId") }

    # --- JOURNEY 7: last channel -------------------------------------------
    $beforeLastIds = Get-TuneStartIds
    $currentId = if ($beforeLastIds.Count -gt 0) { $beforeLastIds[$beforeLastIds.Count - 1] } else { '' }
    Send-KeyEvent -KeyCode $KEYCODE_LAST_CHANNEL -SettleMs 400
    $previousId = Wait-NewTuneStart -AfterCount $beforeLastIds.Count -TimeoutSeconds 25
    $flipOk = [bool]($previousId -and $previousId -ne $currentId)
    $flipDetail = if ($flipOk) {
        "tune_start ch=$previousId (was on ch=$currentId)"
    }
    elseif ($previousId) {
        "was on ch=$currentId, new tune_start ch=$previousId"
    }
    else {
        "was on ch=$currentId, no new tune_start within 25 s"
    }
    Add-Check -Name 'J7 KEYCODE_LAST_CHANNEL flips back to the previous channel' -Status $(if ($flipOk) { 'PASS' } else { 'FAIL' }) -Detail $flipDetail
    if ($previousId) { $zapTextLines.Add("last channel: tune_start ch=$previousId (from ch=$currentId)") }
    try {
        Set-Content -LiteralPath $ZapTextPath -Value ($zapTextLines -join [Environment]::NewLine) -Encoding utf8NoBOM
    }
    catch {
        Add-StepLog "Could not write $ZapTextPath : $($_.Exception.Message)"
    }

    # --- JOURNEY 8: the mini-guide OSD --------------------------------------
    $osdXml = Get-UiDumpAfterKeys -KeyCodes @($KEYCODE_DPAD_CENTER) -SettleMs 400
    $miniGuideShown = Test-MiniGuideVisible -Xml $osdXml
    Add-Check -Name 'J8 OK in the player opens the mini-guide' -Status $(if ($miniGuideShown) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($miniGuideShown) { 'mini-guide rows ("Now - " / "Next - ") in the dump' } else { 'no mini-guide row text in the dump after OK' })

    if ($miniGuideShown) {
        try {
            Save-EmulatorScreenshot -LocalPath $OsdScreenshotPath
            Add-Check -Name 'J8 OSD screenshot saved' -Status 'PASS' -Detail $OsdScreenshotPath
        }
        catch {
            Add-Check -Name 'J8 OSD screenshot saved' -Status 'FAIL' -Detail $_.Exception.Message
        }
    }
    else {
        Add-Check -Name 'J8 OSD screenshot saved' -Status 'SKIP' -Detail 'the mini-guide never appeared'
    }

    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
    $closedXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 700 -Description 'mini-guide closed' -Condition {
        param($x) -not (Test-MiniGuideVisible -Xml $x)
    }
    Add-Check -Name 'J8 Back closes the mini-guide' -Status $(if ($closedXml) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($closedXml) { 'no mini-guide row text after Back' } else { 'the mini-guide rows were still in the dump after Back' })

    # --- JOURNEY 9: search --------------------------------------------------
    # Back returns to the guide (LivePlayerKeyOutcome.ReturnToGuide with no digits pending).
    # A second Back is only sent when the guide is still not up: once the guide is showing,
    # one more Back would leave the Live TV tab.
    $backToGuide = $null
    $j9BackLines = [System.Collections.Generic.List[string]]::new()
    for ($backAttempt = 1; $backAttempt -le 3; $backAttempt++) {
        $settle = if ($backAttempt -eq 1) { 700 } else { 800 }
        $desc = if ($backAttempt -eq 1) { 'guide after leaving the player' } else { 'guide after another Back' }
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs $settle
        $backToGuide = Wait-UiConditionOrNull -TimeoutSeconds 12 -Description $desc -Condition {
            param($x) [bool](Test-GuideOnScreen -Xml $x)
        }
        try {
            $j9ShotPath = Join-Path $EvidenceDir "task-47-j9-back-$backAttempt.png"
            Save-EmulatorScreenshot -LocalPath $j9ShotPath
        }
        catch {
            Add-StepLog "Could not save J9 Back #$backAttempt screenshot: $($_.Exception.Message)"
        }
        try {
            $diagXml = if ($backToGuide) { $backToGuide } else { Get-UiDumpXml }
            $actSummary = Get-ResumedActivitySummary
            $j9BackLines.Add((Format-J9BackDiagLine -PressNumber $backAttempt -GuideOnScreen ([bool]$backToGuide) -Xml $diagXml -ActivitySummary $actSummary))
            Set-Content -LiteralPath $J9BackTextPath -Value ($j9BackLines -join "`n") -Encoding utf8NoBOM
        }
        catch {
            Add-StepLog "Could not record J9 Back #$backAttempt diagnostics: $($_.Exception.Message)"
        }
        if ($backToGuide) { break }
    }
    try {
        foreach ($logLine in (Get-J9BackLogcatTail -MaxLines 15)) {
            $j9BackLines.Add($logLine)
        }
        Set-Content -LiteralPath $J9BackTextPath -Value ($j9BackLines -join "`n") -Encoding utf8NoBOM
    }
    catch {
        Add-StepLog "Could not write J9 Back logcat diagnostics to $J9BackTextPath : $($_.Exception.Message)"
    }
    if ($backToGuide) {
        Send-KeyEvent -KeyCode $KEYCODE_SEARCH -SettleMs 600
        $searchXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 700 -Description 'search screen' -Condition {
            param($x) [bool](Test-SearchScreenVisible -Xml $x)
        }
        $searchOpened = [bool]$searchXml
        if (-not $searchOpened) {
            # Fallback: the guide's own Search button, reached with the D-pad.
            # A cell consumes D-pad Up, so there is no D-pad route from the grid to the
            # toolbar: retry the search key once instead of pretending one exists.
            Add-StepLog 'KEYCODE_SEARCH did not open search; retrying it once.'
            Send-KeyEvent -KeyCode $KEYCODE_SEARCH -SettleMs 800
            $searchXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 700 -Description 'search screen' -Condition {
                param($x) [bool](Test-SearchScreenVisible -Xml $x)
            }
            $searchOpened = [bool]$searchXml
        }
        Add-Check -Name 'J9 search opens from KEYCODE_SEARCH' -Status $(if ($searchOpened) { 'PASS' } else { 'FAIL' }) `
            -Detail $(if ($searchOpened) { 'search field / idle prompt visible' } else { 'KEYCODE_SEARCH did not open the search screen twice' })

        if ($searchOpened) {
            # The field requests focus on entry, so typing lands there; the debounce is 300 ms.
            $null = Invoke-BoxBUiDump -TypeText 'espn'
            $resultsXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -PollMs 1200 -Description 'search results' -Condition {
                param($x) [bool](Test-SearchResultsVisible -Xml $x)
            }
            $resultDetail = 'no result card text'
            if ($resultsXml) {
                $sample = ''
                foreach ($n in $resultsXml.SelectNodes('//node')) {
                    $t = $n.GetAttribute('text')
                    if ([string]::IsNullOrWhiteSpace($t)) { continue }
                    if ($t -match '^(Channels|Programmes|Watch now|Set reminder|Ended|espn|Back)$') { continue }
                    $sample = $t
                    break
                }
                $resultDetail = "result card text sample: '$sample'"
            }
            Add-Check -Name 'J9 typing espn shows result cards' -Status $(if ($resultsXml) { 'PASS' } else { 'FAIL' }) -Detail $resultDetail
            try {
                Save-EmulatorScreenshot -LocalPath $SearchScreenshotPath
                Add-Check -Name 'J9 search screenshot saved' -Status 'PASS' -Detail $SearchScreenshotPath
                Add-StepLog "Saved the search screenshot $SearchScreenshotPath."
            }
            catch {
                Add-Check -Name 'J9 search screenshot saved' -Status 'FAIL' -Detail $_.Exception.Message
            }
            # Back to the guide through the screen's own Back button (the field holds focus).
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 350
            $backButtonXml = Get-UiDumpXml
            if ($backButtonXml -and (Get-FocusedText -Xml $backButtonXml) -match '^Back$') {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
            }
            $onGuide = Wait-UiConditionOrNull -TimeoutSeconds 15 -Description 'guide after leaving search' -Condition {
                param($x) [bool](Test-GuideOnScreen -Xml $x)
            }
            if (-not $onGuide) {
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
                $onGuide = Wait-UiConditionOrNull -TimeoutSeconds 15 -Description 'guide after Back from search' -Condition {
                    param($x) [bool](Test-GuideOnScreen -Xml $x)
                }
            }
            if (-not $onGuide) { Add-StepLog 'Could not get back to the guide from the search screen.' }
        }
        else {
            Add-Check -Name 'J9 typing espn shows result cards' -Status 'SKIP' -Detail 'the search screen never opened'
            Add-Check -Name 'J9 search screenshot saved' -Status 'SKIP' -Detail 'the search screen never opened'
        }
    }
    else {
        Add-Check -Name 'J9 search opens from KEYCODE_SEARCH' -Status 'SKIP' -Detail 'Back did not return to the guide'
        Add-Check -Name 'J9 typing espn shows result cards' -Status 'SKIP' -Detail 'Back did not return to the guide'
        Add-Check -Name 'J9 search screenshot saved' -Status 'SKIP' -Detail 'Back did not return to the guide'
        Add-StepLog 'The guide did not come back after the player; the search journey was skipped.'
    }

    # --- JOURNEY 10: long-press -> favorites --------------------------------
    # J10 only runs when the guide is on screen. If J9 left the app in the player or search,
    # try Back up to 3 times with a dump check before skipping J10.
    $guideCheckXml = Get-UiDumpXml
    $j10OnGuide = Test-GuideOnScreen -Xml $guideCheckXml
    for ($attempt = 1; $attempt -le 3 -and -not $j10OnGuide; $attempt++) {
        Add-StepLog "J10 precondition: guide not on screen; pressing Back ($attempt/3)."
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
        $guideCheckXml = Get-UiDumpXml
        $j10OnGuide = Test-GuideOnScreen -Xml $guideCheckXml
    }

    if (-not $j10OnGuide) {
        $j10Focused = if ($guideCheckXml) { Get-FocusedText -Xml $guideCheckXml } else { '(no dump)' }
        $j10Player = Test-PlayerOnScreen -Xml $guideCheckXml
        $j10Reason = if ($j10Player) {
            "the guide is not on screen after 3 Back presses (still in player; focused='$j10Focused')"
        }
        else {
            "the guide is not on screen after 3 Back presses (focused='$j10Focused')"
        }
        Add-SkipChecks -Reason $j10Reason -Names @(
            'J10 long-press opens the channel actions dialog',
            'J10 favorite is on screen',
            'J10 gateway /me/favorites contains the channel id',
            'J10 favorites evidence file written'
        )
        Add-StepLog "Skipping J10: $j10Reason"
    }
    else {
        # J9 leaves focus wherever the guide restored it after search, not necessarily on a grid cell.
        # The OK press only reaches GuideGridCell when that cell holds focus, so focus the airing cell first.
        $null = Find-AndFocusAiringCell
        $dialogXml = Invoke-BoxBUiDump -KeyEventArgs @("--longpress $KEYCODE_DPAD_CENTER")
        $dialogOpen = [bool]($dialogXml -and ((Test-UiMatches $dialogXml '^Add to favorites$') -or (Test-UiMatches $dialogXml '^Remove from favorites$')))
        $longPressMethod = 'input keyevent --longpress KEYCODE_DPAD_CENTER'
        if (-not $dialogOpen) {
            # Compose's combinedClickable fires onLongClick from a pointer hold; repeated key
            # downs are just a click, so a same-point touch hold is the real long press.
            $cellXml = Get-UiDumpXml
            $focusedCell = if ($cellXml) { Get-FocusedNode -Xml $cellXml } else { $null }
            $center = if ($focusedCell) { Get-NodeCenter -Node $focusedCell } else { $null }
            if ($center) {
                Add-StepLog "Retrying the long press as a touch hold at ($($center.X),$($center.Y))."
                Invoke-BoxBAdb -AdbArgs "shell input swipe $($center.X) $($center.Y) $($center.X) $($center.Y) 900" -AllowFailure | Out-Null
                Start-Sleep -Milliseconds 800
                $dialogXml = Get-UiDumpXml
                $dialogOpen = [bool]($dialogXml -and ((Test-UiMatches $dialogXml '^Add to favorites$') -or (Test-UiMatches $dialogXml '^Remove from favorites$')))
                if ($dialogOpen) { $longPressMethod = "touch hold at ($($center.X),$($center.Y)) for 900 ms" }
            }
        }
        Add-Check -Name 'J10 long-press opens the channel actions dialog' -Status $(if ($dialogOpen) { 'PASS' } else { 'FAIL' }) `
            -Detail $(if ($dialogOpen) { "actions dialog opened via $longPressMethod" } else { 'no "Add/Remove from favorites" row after input keyevent --longpress KEYCODE_DPAD_CENTER and after a 900 ms touch hold' })

        if ($dialogOpen) {
            $channelName = Get-DialogChannelName -Xml $dialogXml
            Add-StepLog "Actions dialog for channel '$channelName'."

            $tokensAvailable = (-not [string]::IsNullOrEmpty($env:SILO_QA_USER)) -and (-not [string]::IsNullOrEmpty($env:SILO_QA_PASSWORD))
            $gatewayBase = if ($UsePublic) { "$($PublicBase.TrimEnd('/'))/livetv" } else { "$($GatewayUrl.TrimEnd('/'))/livetv" }
            $token = if ($tokensAvailable) { Get-SiloAccessToken -BaseUrl $ServerUrl } else { $null }
            $favBefore = @()
            if ($token) {
                $favBeforeResp = Get-GatewayJson -Uri "$gatewayBase/api/v1/me/favorites" -Token $token
                if ($favBeforeResp.Status -eq 200 -and $favBeforeResp.Json) {
                    $favBefore = @($favBeforeResp.Json.channelIds | ForEach-Object { [string]$_ })
                    Add-StepLog "favorites before: $($favBefore.Count) id(s)"
                }
                else {
                    Add-StepLog "GET /me/favorites before the press returned HTTP $($favBeforeResp.Status)."
                }
            }

            $addRow = Test-UiMatches $dialogXml '^Add to favorites$'
            $removeRow = Test-UiMatches $dialogXml '^Remove from favorites$'
            $favoriteOnScreen = $false
            if ($addRow) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 800
                $favDeadline = (Get-Date).AddSeconds(15)
                while ((Get-Date) -lt $favDeadline) {
                    $afterFavXml = Get-UiDumpXml
                    if ($afterFavXml -and (Test-UiMatches $afterFavXml '^Remove from favorites$')) {
                        $favoriteOnScreen = $true
                        break
                    }
                    Start-Sleep -Milliseconds 800
                }
                Add-Check -Name 'J10 favorite is on screen' -Status $(if ($favoriteOnScreen) { 'PASS' } else { 'FAIL' }) `
                    -Detail $(if ($favoriteOnScreen) { "the row flipped to 'Remove from favorites' for '$channelName'" } else { "the row never flipped to 'Remove from favorites' (channel '$channelName')" })
            }
            elseif ($removeRow) {
                $favoriteOnScreen = $true
                Add-Check -Name 'J10 favorite is on screen' -Status 'PASS' -Detail "already a favorite: the row reads 'Remove from favorites' for '$channelName'"
            }
            else {
                Add-Check -Name 'J10 favorite is on screen' -Status 'FAIL' -Detail 'the dialog has no favorites row'
            }

            if (-not $tokensAvailable) {
                $favDetail = 'SKIP: SILO_QA_USER / SILO_QA_PASSWORD are not set in this environment'
                Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'SKIP' `
                    -Detail 'SILO_QA_USER and SILO_QA_PASSWORD are not set, so no Silo token could be obtained (the orchestrator runs this script through a secret card that sets them)'
                Add-Check -Name 'J10 favorites evidence file written' -Status 'SKIP' -Detail 'no gateway answer to record'
                try {
                    $favLines = @(
                        '',
                        ("task-47-silo-livetv-fav.txt - channel actions favorites check - {0}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')),
                        ("channel on screen: '{0}'" -f $channelName),
                        'gateway favorites: SKIP - SILO_QA_USER / SILO_QA_PASSWORD are not set (no id list available)',
                        'No token and no credential is recorded here.'
                    )
                    Set-Content -LiteralPath $FavTextPath -Value ($favLines -join [Environment]::NewLine) -Encoding utf8NoBOM
                }
                catch {
                    Add-StepLog "Could not write $FavTextPath : $($_.Exception.Message)"
                }
            }
            elseif (-not $token) {
                $favDetail = 'FAIL: the Silo login failed, so /me/favorites could not be read'
                Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'FAIL' `
                    -Detail "the Silo login at $ServerUrl did not return an access_token"
                Add-Check -Name 'J10 favorites evidence file written' -Status 'SKIP' -Detail 'no gateway answer to record'
            }
            else {
                # Path and shape from livetv-core/.../api/LiveTvApi.kt (getFavorites) and
                # GatewayDtos.kt (FavoritesResponse {etag, channelIds}), served by
                # the grainwave-gateway repo (Endpoints/UserSyncEndpoints.cs) at /api/v1/me/favorites.
                $favResp = Get-GatewayJson -Uri "$gatewayBase/api/v1/me/favorites" -Token $token
                if ($favResp.Status -ne 200 -or -not $favResp.Json) {
                    $favDetail = "FAIL: GET $gatewayBase/api/v1/me/favorites returned HTTP $($favResp.Status)"
                    Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'FAIL' -Detail $favDetail
                    Add-Check -Name 'J10 favorites evidence file written' -Status 'FAIL' -Detail 'the gateway did not answer'
                }
                else {
                    $favAfter = @($favResp.Json.channelIds | ForEach-Object { [string]$_ })
                    $added = @($favAfter | Where-Object { $favBefore -notcontains $_ })

                    # The ids mean nothing without names: resolve them from the same catalog the
                    # app reads, then compare with the channel the dialog named.
                    $catalogResp = Get-GatewayJson -Uri "$gatewayBase/api/v1/channels" -Token $token
                    $catalog = @()
                    if ($catalogResp.Status -eq 200 -and $catalogResp.Json) { $catalog = @($catalogResp.Json.channels) }
                    $nameById = @{}
                    foreach ($ch in $catalog) { $nameById[[string]$ch.id] = [string]$ch.name }

                    $matchId = ''
                    foreach ($id in @($added + $favAfter)) {
                        if ([string]::IsNullOrWhiteSpace($id)) { continue }
                        $name = if ($nameById.ContainsKey($id)) { $nameById[$id] } else { '' }
                        if ($channelName -and $name -and ($name.Trim() -eq $channelName.Trim())) { $matchId = $id; break }
                    }

                    if ($matchId) {
                        $favDetail = "channel id $matchId ('$channelName') is in /me/favorites"
                        Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'PASS' -Detail $favDetail
                    }
                    elseif ($added.Count -ge 1 -and $channelName) {
                        $favDetail = "FAIL: added id(s) $($added -join ', ') do not resolve to '$channelName'"
                        Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'FAIL' -Detail $favDetail
                    }
                    elseif ($added.Count -ge 1) {
                        $favDetail = "added id(s) $($added -join ', ') (the dialog channel name was not readable)"
                        Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'PASS' -Detail $favDetail
                    }
                    else {
                        $favDetail = 'FAIL: /me/favorites did not change and no id matched the dialog channel'
                        Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'FAIL' -Detail $favDetail
                    }

                    $favLines = @(
                        '',
                        ("task-47-silo-livetv-fav.txt - channel actions favorites check - {0}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')),
                        ("gateway base: {0}" -f $gatewayBase),
                        ("channel on screen: '{0}'" -f $channelName),
                        ("favorites before: [{0}]" -f ($favBefore -join ', ')),
                        ("favorites after:  [{0}]" -f ($favAfter -join ', ')),
                        ("added ids: [{0}]" -f ($added -join ', ')),
                        ("matched id: {0}" -f $(if ($matchId) { $matchId } else { '(none)' })),
                        'SILO_QA_USER/SILO_QA_PASSWORD and the Silo access token are not recorded here.'
                    )
                    try {
                        Set-Content -LiteralPath $FavTextPath -Value ($favLines -join [Environment]::NewLine) -Encoding utf8NoBOM
                        Add-Check -Name 'J10 favorites evidence file written' -Status 'PASS' -Detail "$FavTextPath (ids only)"
                    }
                    catch {
                        Add-Check -Name 'J10 favorites evidence file written' -Status 'FAIL' -Detail $_.Exception.Message
                    }
                }
            }

            # Close the dialog with Back: the favorites row has focus, so a stray OK would toggle
            # the favorite straight back off.
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
            $dismissed = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 600 -Description 'actions dialog dismissed' -Condition {
                param($x) -not ((Test-UiMatches $x '^Add to favorites$') -or (Test-UiMatches $x '^Remove from favorites$'))
            }
            if (-not $dismissed) { Add-StepLog 'The channel actions dialog was still open after Back.' }
        }
        else {
            Add-Check -Name 'J10 favorite is on screen' -Status 'SKIP' -Detail 'the actions dialog never opened'
            Add-Check -Name 'J10 gateway /me/favorites contains the channel id' -Status 'SKIP' -Detail 'the actions dialog never opened'
            Add-Check -Name 'J10 favorites evidence file written' -Status 'SKIP' -Detail 'the actions dialog never opened'
        }
    }
}
catch {
    $scriptExitCode = 1
    Add-StepLog "Aborted: $($_.Exception.Message)"
}
finally {
    if (-not $appPid) { $appPid = Get-AppPid }

    # --- never leave a channel tuned ----------------------------------------
    try {
        # Out of the player (Back returns to the guide), then stop the process: that closes
        # the controller, which is what releases the provider slot.
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 900
        Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" -AllowFailure | Out-Null
        Start-Sleep -Seconds 2
        $stillRunning = Get-AppPid
        Add-Check -Name 'no playback left running' -Status $(if ($stillRunning) { 'FAIL' } else { 'PASS' }) `
            -Detail $(if ($stillRunning) { "pid $stillRunning still running after force-stop" } else { 'app force-stopped, so the controller released the stream' })

        if ($guardBefore.Ok) {
            $guardAfter = Invoke-StreamsGuard -Mode 'After' -WithinSec 30
            $streamsAfter = if ($guardAfter.Ok) { "$($guardAfter.Count)" } else { '(unavailable)' }
            $backToBaseline = $guardAfter.Ok -and ($guardAfter.Count -le $guardBefore.Count)
            Add-Check -Name 'streams-guard returns to its baseline after playback' `
                -Status $(if ($backToBaseline) { 'PASS' } else { 'FAIL' }) `
                -Detail "before=$streamsBefore during=$streamsDuring after=$streamsAfter"
        }
        else {
            Add-Check -Name 'streams-guard returns to its baseline after playback' -Status 'SKIP' -Detail 'baseline unavailable'
        }
    }
    catch {
        Add-StepLog "Cleanup problem: $($_.Exception.Message)"
    }

    # --- logcat + back to the Home root ------------------------------------
    try {
        $script:logcatExcerpt = Get-FilteredLogcat -AppPid $appPid
        Add-Check -Name 'no ERROR/FATAL logcat lines for the app' `
            -Status $(if ($script:logcatExcerpt -eq '(none)') { 'PASS' } else { 'FAIL' }) `
            -Detail $(if ($script:logcatExcerpt -eq '(none)') { 'none' } else { 'see logcat excerpt' })

        Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure | Out-Null
        Start-Sleep -Seconds 4
        Return-ToTvHome
        Add-StepLog 'Left the app on its Home root, no playback.'
    }
    catch {
        Add-StepLog "Post-run step failed: $($_.Exception.Message)"
    }

    Invoke-BoxBPowerShell -ScriptText @"
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' '$RemoteScreenshot' | Out-Null
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue '$RemoteTmpDir'
exit 0
"@ | Out-Null
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir

    if (-not $KeepEmulator) {
        if (Test-Path -LiteralPath $EmulatorInvokePath) {
            Add-StepLog "Stopping the emulator host emulator via $EmulatorInvokePath stop..."
            try {
                $stopOut = & pwsh -NoProfile -NonInteractive -File $EmulatorInvokePath stop -HostName $SshTarget 2>&1
                if ($LASTEXITCODE -eq 0) {
                    Add-StepLog 'Stopped the emulator host emulator.'
                }
                else {
                    Add-StepLog "Emulator stop returned exit ${LASTEXITCODE}: $(($stopOut | Out-String).Trim())"
                }
            }
            catch {
                Add-StepLog "Emulator stop failed: $($_.Exception.Message)"
            }
        }
        else {
            Add-StepLog "Emulator invoke script not found at $EmulatorInvokePath; skipping stop."
        }
    }
    else {
        Add-StepLog 'Keeping the emulator host emulator running (-KeepEmulator).'
    }

    # --- summary -----------------------------------------------------------
    $failed = @($script:checks | Where-Object { $_.Status -eq 'FAIL' })
    $passed = @($script:checks | Where-Object { $_.Status -eq 'PASS' })
    $skipped = @($script:checks | Where-Object { $_.Status -eq 'SKIP' })
    $script:finalVerdict = if ($failed.Count -eq 0 -and $passed.Count -gt 0) { 'PASS' } else { 'FAIL' }
    $scriptExitCode = if ($script:signInRequired) { 3 } elseif ($script:finalVerdict -eq 'PASS') { 0 } else { 1 }

    Write-Host ''
    Write-Host '[gate47] ---- gate 47 Live TV emulator journeys ----'
    foreach ($c in $script:checks) {
        $detail = if ($c.Detail) { " - $($c.Detail)" } else { '' }
        Write-Host (Protect-Text ("[gate47] {0,-4} {1}{2}" -f $c.Status, $c.Name, $detail))
    }
    Write-Host ("[gate47] streams-guard primary: before={0} during={1} after={2}" -f $streamsBefore, $streamsDuring, $streamsAfter)
    Write-Host ("[gate47] favorites: {0}" -f (Protect-Text $favDetail))
    Write-Host ("[gate47] evidence: {0}, {1}, {2}, {3}, {4}, {5}, {6}" -f `
            (Split-Path -Leaf $GuideScreenshotPath), (Split-Path -Leaf $RailScreenshotPath), `
            (Split-Path -Leaf $ZapScreenshotPath), (Split-Path -Leaf $ZapTextPath), `
            (Split-Path -Leaf $OsdScreenshotPath), (Split-Path -Leaf $SearchScreenshotPath), (Split-Path -Leaf $FavTextPath))
    Write-Host '[gate47] -SkipBenchNote: this script writes no benchmark or Gradle artifact. task-47-silo-livetv-bench.txt (scroll jank, informational) and task-47-silo-livetv-tests.txt / task-47-silo-livetv-build.log (JVM unit tests + connectedDebugAndroidTest) are produced by the orchestrator, which owns the emulator host builds.'
    Write-Host ("[gate47] verdict: {0} ({1} pass, {2} fail, {3} skip)" -f $script:finalVerdict, $passed.Count, $failed.Count, $skipped.Count)
    Write-Host '[gate47] logcat ERROR/FATAL for the app (tokens redacted):'
    Write-Host (Protect-Text $script:logcatExcerpt)
}

exit $scriptExitCode
