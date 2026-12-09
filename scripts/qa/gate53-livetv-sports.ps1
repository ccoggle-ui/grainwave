#Requires -Version 7.0
<#
.SYNOPSIS
    Gate 53 (G5) Android TV half: the sports emulator journey - Live TV Sports hub, a tune
    from a game card, the channel picker and game detail (hide-scores), the multi-day
    calendar, and the app-wide "Starting now" reminder banner.

.DESCRIPTION
    Drives the headless Android TV emulator on emulator host over ssh/adb exactly like
    scripts/qa/gate47-livetv-tv.ps1 (whose helpers are copied here, because gate47 runs its
    journeys at load time and cannot be dot-sourced): real D-pad keyevents, `uiautomator
    dump` for every UI claim (locators are VISIBLE TEXT, because no `testTagsAsResourceId`
    exists in the app), screencap pulls for the screenshots, and the app's own `LivePerf`
    logcat markers for the tune and sports-load proof. Every check is a PASS/FAIL/SKIP
    line; the script never throws for a product failure.

    Journey (one or more checks each):
      S1  Home -> Live TV -> the Sports tab (tab row Guide | Sports | Recordings). PASS when
          a sports row title ("Live now" / "Your teams" / "Later today" / a league) and at
          least one game card (status pill, channel-count footer or a focused card with team
          names) are in the dump -> task-53-silo-livetv-hub.png. logcat is cleared before the
          Sports tab press; the `LivePerf sports_ready` marker (written once per hub visit
          when the first card is placed) goes to task-53-silo-livetv-sports-ready.txt as an
          informational figure (marker ms minus the device uptime read in the same ssh round
          trip as the key press).
      S2  Focus a live game card (the first card of the "Live now" row; if nothing is live
          the first available card, and the check detail says which) and press OK: a
          `LivePerf tune_start` / `first_frame` within 45 s, a fullscreen player,
          streams-guard within baseline + 1, then Back must return to the hub.
      S3  Long-press (`input keyevent --longpress KEYCODE_DPAD_CENTER`) a card: the channel
          picker shows "Game details"; open it; the detail screen
          -> task-53-silo-livetv-detail.png; if a score is hidden the per-game "Reveal
          scores" button is the visible hide-scores control: no score digits before, digits
          after. SKIP with the reason when no score is on show (pre-game) or scores are not
          hidden for this profile.
      S4  Back to the hub, the hub's "Calendar" button -> the day strip and a game row
          -> task-53-silo-livetv-calendar.png.
      S5  A reminder ~3 min ahead is created through the gateway API
          (POST {gateway}/livetv/api/v1/me/reminders, Silo Bearer token), the app is
          relaunched so its ReminderService syncs it, and the banner text "Starting now: ..."
          is polled for (bounded) -> task-53-silo-livetv-banner.png, Dismiss is pressed, and
          the reminder is deleted through the API in a finally block.
      End force-stop, streams-guard back to its baseline, no ERROR/FATAL logcat for the app
          other than the known ExoPlayer source errors during tuning (503 /
          UnrecognizedInputFormat), which are filtered out and counted.

    Sports data: the Sports hub shows what the gateway's sports schedule returns. On a day
    with no games the hub is empty and S1 FAILs with that reason. The plan's fallback is the
    todo 27 fixture served by a gateway started with the test-only flag
    GRAINWAVE_SPORTS_FIXTURE_DIR; this script does not implement or start a fixture server,
    it only runs against whatever gateway -GatewayUrl points at.

    Exit codes: 0 only when no check FAILed; 1 any FAIL or an aborted run; 3 the emulator is
    not signed in (the orchestrator warms the app and retries; the first run after a build
    usually times out at sign-in).

    Credentials: SILO_QA_USER / SILO_QA_PASSWORD from the environment only (needed for S5's
    reminder API calls). They are never printed; every output line goes through Protect-Text.

.PARAMETER GatewayUrl
    LAN Live TV gateway the debug SET_GATEWAY receiver is pointed at.

.PARAMETER UsePublic
    Send SET_GATEWAY without a URL (public discovery) and call the API at $PublicBase/livetv.

.PARAMETER KeepEmulator
    Leave the emulator host emulator running after the gate finishes.

.PARAMETER SkipInstall
    Use the installed build as-is (no APK copy, no `adb install -r`).

.PARAMETER ReminderWaitSeconds
    Wall-clock budget for the S5 banner wait. Default 300, capped at 300 (the reminder starts
    3 minutes ahead and fires about 1 minute after creation, so S5 alone ends in under 6 minutes).

.PARAMETER Steps
    Journey steps to run, a subset of S1..S5 (default: all). `-Steps S5` runs the reminder banner
    alone; from a pwsh -File call write `-Steps S1,S2` or `-Steps 'S1,S2'` (both are accepted).
    S2-S4 depend on the hub S1 opens, so selecting any of S1-S4 also opens the Live TV tab and
    the hub (S1's checks are recorded too). S3 and S4 run on the hub left by the step before.

.PARAMETER CleanupOnly
    Only delete the QA user's leftover reminders whose refId starts with `gate53-qa-` (a run killed
    by a tool timeout can leave one) through the gateway API, then exit. The same cleanup runs at
    the start of every normal run. Needs SILO_QA_USER / SILO_QA_PASSWORD.

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate53-livetv-sports.ps1 -KeepEmulator -SkipInstall
#>
[CmdletBinding()]
param(
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.0.2.10:8996' }),
    [switch]$UsePublic,
    [switch]$KeepEmulator,
    [switch]$SkipInstall,
    [string[]]$Steps = @('S1', 'S2', 'S3', 'S4', 'S5'),
    [switch]$CleanupOnly,
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidTvApp-universal-debug.apk'),
    [int]$StepTimeoutSeconds = 90,
    [int]$FirstFrameTimeoutSeconds = 45,
    [int]$ReminderWaitSeconds = 300,
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [string]$PublicBase = $(if ($env:SILO_PUBLIC_URL) { $env:SILO_PUBLIC_URL } else { 'https://silo.example.invalid' }),
    [string]$RemoteApk = 'C:\ci\outbox\grainwave\gate53-androidTvApp-universal-debug.apk',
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
$RemoteTmpDir = 'C:\ci\outbox\grainwave\gate53-tmp'
$RemoteUiDump = '/sdcard/grainwave_gate53_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_gate53_screen.png'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-gate53-" + $PID)

$HubScreenshotPath = Join-Path $EvidenceDir 'task-53-silo-livetv-hub.png'
$SportsReadyTextPath = Join-Path $EvidenceDir 'task-53-silo-livetv-sports-ready.txt'
$DetailScreenshotPath = Join-Path $EvidenceDir 'task-53-silo-livetv-detail.png'
$DetailRevealedScreenshotPath = Join-Path $EvidenceDir 'task-53-silo-livetv-detail-revealed.png'
$CalendarScreenshotPath = Join-Path $EvidenceDir 'task-53-silo-livetv-calendar.png'
$BannerScreenshotPath = Join-Path $EvidenceDir 'task-53-silo-livetv-banner.png'

$KEYCODE_DPAD_UP = 19
$KEYCODE_DPAD_DOWN = 20
$KEYCODE_DPAD_LEFT = 21
$KEYCODE_DPAD_RIGHT = 22
$KEYCODE_DPAD_CENTER = 23
$KEYCODE_BACK = 4
$KEYCODE_HOME = 3

# Strings the sports surfaces really render (livetv-tv/src/main/res/values/strings_sports_hub.xml,
# strings_game_detail.xml, strings_reminder_banner.xml; the calendar's day chips, "All" chip,
# "No games on this day" and "<n> ch" are literals in SportsCalendarTvScreen.kt). Row titles
# "Live now" / "Your teams" come from the core hub rows (SportsHubViewModelTest).
$TextTabGuide = '^Guide$'
$TextTabSports = '^Sports$'
$TextGuideToolbarSettings = '^Live TV settings$'
$TextHubTitles = '^(Live now|Your teams|Later today)$'
$TextHubLeagues = "^(NFL|NBA|MLB|NHL|MLS|WNBA|College Football|Men's College Basketball|Women's College Basketball|Premier League|La Liga|Bundesliga|Serie A|Champions League)$"
$TextHubLoading = '^Loading sports'
$TextHubEmpty = '^No games on the schedule'
$TextHubError = '^Sports couldn.t load'
# A card's status pill: LIVE / "LIVE - Q3 5:42" / "Live" (scores hidden) / Final / Postponed / ...
$TextCardStatus = '^(LIVE|Live)( - .+)?$|^(Final|Postponed|Canceled|Delayed|TBD)$'
# A card's footer: "<network> - <n> channels" or "<n> channels".
$TextCardFooter = '(^|\s-\s)\d+ channels?$'
$TextPickerDetails = '^Game details$'
$TextDetailWatchOn = '^Watch on$'
$TextDetailError = "^Couldn.t load this game"
$TextDetailReveal = '^Reveal scores$'
$TextCalendarDayChip = '^[A-Za-z]{3} \d{1,2} \(\d+\)$'
$TextCalendarGameRow = '^\d+ ch$'
$TextCalendarEmpty = '^No games on this day$'
$TextBannerStarting = '^Starting now'
$TextBannerDismiss = '^Dismiss$'
$TextCalendarButton = '^Calendar$'

# Lines that are the known, accepted ExoPlayer source errors while tuning a game or channel
# (HTTP 503 from the provider, or an unrecognized container). Never matches a FATAL EXCEPTION.
$KnownExoErrorPattern = 'UnrecognizedInputFormat|InvalidResponseCodeException|Response code: ?503|^[VDIWEF]/ExoPlayerImplInternal'

$script:checks = [System.Collections.Generic.List[psobject]]::new()
$script:secrets = [System.Collections.Generic.List[string]]::new()
$script:appPids = [System.Collections.Generic.List[string]]::new()
$script:errLines = [System.Collections.Generic.List[string]]::new()
$script:signInRequired = $false
$script:finalVerdict = 'FAIL'
$script:landedOnGuideAfterPlayer = $false
$streamsBefore = '(not run)'
$streamsDuring = '(not run)'
$streamsAfter = '(not run)'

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
    Write-Host "[gate53] $(Protect-Text $Message)"
}

function Add-Check {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][ValidateSet('PASS', 'FAIL', 'SKIP')][string]$Status,
        [string]$Detail = ''
    )
    $script:checks.Add([pscustomobject]@{ Name = $Name; Status = $Status; Detail = $Detail })
    $line = "[gate53] $Status  $Name"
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

# --- emulator host plumbing (copied from gate47) --------------------------------------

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
        Runs non-secret adb subcommands on emulator host and returns the merged output. Never pass
        credentials here.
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

function Send-AdbInputStamped {
    <#
    .SYNOPSIS
        Reads the device uptime and sends one `input` command (keyevent or tap) in the SAME
        ssh round trip, so the uptime is the closest stamp to the press that this script can
        take. The uptime is parsed only between markers this script prints (merged
        stdout+stderr always carries the ssh banner and CLIXML objects). Returns the uptime in
        milliseconds, or $null when it could not be read.
    #>
    param([Parameter(Mandatory)][string]$InputArgs)

    $remote = @"
& '$AdbPath' -s '$Serial' shell 'echo GRAINWAVE_UP_START; cat /proc/uptime; echo GRAINWAVE_UP_END'
& '$AdbPath' -s '$Serial' shell input $InputArgs
exit 0
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remote
    $joined = $res.Output -join "`n"
    if ($joined -match '(?s)GRAINWAVE_UP_START\s*(?<sec>\d+)\.(?<frac>\d+)') {
        $seconds = [double]::Parse("$($Matches['sec']).$($Matches['frac'])", [Globalization.CultureInfo]::InvariantCulture)
        return [long][Math]::Round($seconds * 1000)
    }
    return $null
}

# --- UI dump / screenshot (copied from gate47) --------------------------------

function Invoke-BoxBUiDump {
    <#
    .SYNOPSIS
        Optional key injection immediately followed by a uiautomator dump and a pull, all in
        ONE ssh round trip. The device-side dump file is deleted first, so a dump that fails
        ("could not get idle state") leaves nothing to pull and this returns $null instead of
        a stale tree.
    #>
    param(
        [string[]]$KeyEventArgs = @()
    )

    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add("New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null")
    $lines.Add("& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' | Out-Null")
    foreach ($a in $KeyEventArgs) {
        $lines.Add("& '$AdbPath' -s '$Serial' shell input keyevent $a | Out-Null")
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

function Save-ScreenshotCheck {
    param([Parameter(Mandatory)][string]$Name, [Parameter(Mandatory)][string]$LocalPath)
    try {
        Save-EmulatorScreenshot -LocalPath $LocalPath
        Add-Check -Name $Name -Status 'PASS' -Detail $LocalPath
    }
    catch {
        Add-Check -Name $Name -Status 'FAIL' -Detail $_.Exception.Message
    }
}

# --- UI tree helpers (copied from gate47) -------------------------------------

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

# --- LivePerf logcat markers (copied from gate47) -----------------------------

function Get-LivePerfMarks {
    <#
    .SYNOPSIS
        The app's own markers, parsed through the shape logcat's brief format gives them:
        `I/LivePerf(<pid>): <name> [ch=<id>] <elapsedRealtime>`. That tag and level prefix
        is the anchor - never a bare `^\d+` over merged stdout+stderr.
    #>
    $raw = Invoke-BoxBAdb -AdbArgs 'shell logcat -d -v brief -s LivePerf:I' -AllowFailure
    $marks = [System.Collections.Generic.List[psobject]]::new()
    foreach ($line in ($raw -split "`r?`n")) {
        $trimmed = $line.Trim()
        if ($trimmed -match '^I/LivePerf\(\s*\d+\):\s*(?<name>[a-z_]+)(?:\s+ch=(?<ch>\d+))?(?:\s+(?<ms>\d+))?\s*$') {
            $marks.Add([pscustomobject]@{
                    Name      = $Matches['name']
                    ChannelId = if ($Matches['ch']) { $Matches['ch'] } else { '' }
                    Ms        = if ($Matches['ms']) { [long]$Matches['ms'] } else { $null }
                    Raw       = (Protect-Text $trimmed)
                })
        }
    }
    return $marks
}

function Get-AppPid {
    <#
    .SYNOPSIS
        The app's pid, parsed only between markers this script itself printed.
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

# --- logcat error accumulation -------------------------------------------------

function Register-AppPid {
    param([string]$AppPid)
    if ($AppPid -and -not $script:appPids.Contains($AppPid)) { $script:appPids.Add($AppPid) }
}

function Save-LogcatErrors {
    <#
    .SYNOPSIS
        Appends the ERROR-and-worse lines of every app pid seen so far to the run's
        accumulator. Call it before every `logcat -c` and once at the end, so clearing logcat
        for a marker never hides an earlier error. Brief lines start `E/Tag(pid):`, which is
        the only anchor used.
    #>
    foreach ($p in @($script:appPids)) {
        $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' shell logcat -d -v brief --pid=$p '*:E'; exit 0"
        foreach ($line in $res.Output) {
            if ([string]::IsNullOrWhiteSpace($line)) { continue }
            if ($line -notmatch '^[VDIWEF]/') { continue }
            # Emulator GPU driver noise and the accessibility framework's notice are not app errors.
            if ($line -match '^E/EGL_emulation\b') { continue }
            if ($line -match '^E/View\s+\(\s*\d+\):\s*Virtual view pointing to its host\. Ignoring') { continue }
            $script:errLines.Add((Protect-Text $line.Trim()))
        }
    }
}

function Clear-Logcat {
    Save-LogcatErrors
    Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null
}

# --- streams guard (copied from gate47) ---------------------------------------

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

# --- remote HTTP: Silo token + gateway reminders ------------------------------

function New-QaHttpClient {
    param([int]$ConnectTimeoutSeconds = 15)
    $handler = [System.Net.Http.SocketsHttpHandler]::new()
    $handler.ConnectTimeout = [TimeSpan]::FromSeconds($ConnectTimeoutSeconds)
    $handler.AllowAutoRedirect = $true
    $client = [System.Net.Http.HttpClient]::new($handler)
    $client.Timeout = [System.Threading.Timeout]::InfiniteTimeSpan
    [void]$client.DefaultRequestHeaders.TryAddWithoutValidation('User-Agent', 'Grainwave-Task53-QA/1.0')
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
        The login flow gate47 uses: POST {silo}/api/v2/auth/login with {username,password},
        exactly 200, access_token in the reply. Credentials come from the environment only
        and are never printed or stored; the token joins the redaction list the moment it is
        read.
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
            Add-StepLog "Silo login for the reminder calls returned HTTP $([int]$response.StatusCode)."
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

function Invoke-GatewayJson {
    <#
    .SYNOPSIS
        One authenticated gateway call (GET, POST with a JSON body, DELETE). Returns
        Status (-1 on a transport failure), Body and the parsed Json. The token is only ever
        placed in the Authorization header.
    #>
    param(
        [Parameter(Mandatory)][ValidateSet('Get', 'Post', 'Delete')][string]$Method,
        [Parameter(Mandatory)][string]$Uri,
        [Parameter(Mandatory)][string]$Token,
        $Body = $null,
        [int]$TimeoutSeconds = 20
    )
    $client = New-QaHttpClient -ConnectTimeoutSeconds 15
    $request = $null
    $response = $null
    try {
        $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method.ToUpperInvariant()), $Uri)
        $request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $Token)
        if ($null -ne $Body) {
            $request.Content = [System.Net.Http.StringContent]::new(($Body | ConvertTo-Json -Compress), [System.Text.Encoding]::UTF8, 'application/json')
        }
        $response = Send-QaRequest -Client $client -Request $request -TimeoutSeconds $TimeoutSeconds
        $text = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        $parsed = $null
        try { $parsed = $text | ConvertFrom-Json } catch { $parsed = $null }
        return [pscustomobject]@{
            Status = [int]$response.StatusCode
            Body   = $text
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

function Remove-Gate53Reminders {
    <#
    .SYNOPSIS
        Deletes every reminder of the QA user whose refId starts with `gate53-qa-` (leftovers of a
        run that was killed before its finally block). Never throws; returns { Found; Deleted; Failed }.
    #>
    $result = [pscustomobject]@{ Found = 0; Deleted = 0; Failed = 0 }
    if ([string]::IsNullOrEmpty($env:SILO_QA_USER) -or [string]::IsNullOrEmpty($env:SILO_QA_PASSWORD)) {
        Add-StepLog 'Reminder cleanup skipped: SILO_QA_USER / SILO_QA_PASSWORD are not set.'
        return $result
    }
    try {
        $token = Get-SiloAccessToken -BaseUrl $ServerUrl
        if (-not $token) {
            Add-StepLog 'Reminder cleanup skipped: no Silo token.'
            return $result
        }
        $list = Invoke-GatewayJson -Method Get -Uri "$reminderGatewayBase/api/v1/me/reminders" -Token $token
        if ($list.Status -ne 200 -or -not $list.Json) {
            Add-StepLog "Reminder cleanup skipped: GET /me/reminders -> HTTP $($list.Status)."
            return $result
        }
        $leftover = @($list.Json.reminders | Where-Object { $_.refId -and ([string]$_.refId).StartsWith('gate53-qa-') })
        $result.Found = $leftover.Count
        foreach ($r in $leftover) {
            $kind = if ($r.kind) { [string]$r.kind } else { 'game' }
            $uri = "$reminderGatewayBase/api/v1/me/reminders?kind=$([uri]::EscapeDataString($kind))&refId=$([uri]::EscapeDataString([string]$r.refId))"
            $del = Invoke-GatewayJson -Method Delete -Uri $uri -Token $token
            if ($del.Status -eq 200) { $result.Deleted++ } else { $result.Failed++ }
            Add-StepLog "Reminder cleanup: DELETE $($r.refId) -> HTTP $($del.Status)."
        }
        Add-StepLog "Reminder cleanup: $($result.Found) leftover gate53-qa- reminder(s), $($result.Deleted) deleted, $($result.Failed) failed."
    }
    catch {
        Add-StepLog "Reminder cleanup failed: $($_.Exception.GetType().Name)."
    }
    return $result
}

# --- navigation (copied from gate47) -------------------------------------------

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

function Start-AppWithGateway {
    <#
    .SYNOPSIS
        Force-stops and relaunches the app, waits for Home/sign-in, and delivers the
        debug SET_GATEWAY broadcast when signed in. The new pid joins the logcat-error pids.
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
    Register-AppPid -AppPid $launchedPid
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

function Open-LiveTvGuideFromHome {
    <#
    .SYNOPSIS
        The gate47 D-pad path: from Home to the Live TV tab, OK, wait for the guide toolbar
        ("Live TV settings"), which is also where the tab row (Guide | Sports | Recordings)
        sits above. Programmes are not awaited here: the Sports journey does not need them.
    #>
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
        return [pscustomobject]@{ ReachedTab = $false; FocusedTab = $focused; ToolbarVisible = $false; Availability = ''; Xml = $null }
    }

    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
    $liveRoot = Wait-UiConditionOrNull -TimeoutSeconds 25 -Description 'Live TV destination' -Condition {
        param($x) [bool]((Test-UiMatches $x $TextGuideToolbarSettings) -or (Test-UiMatches $x 'Live TV is|Ask your server admin|No Live TV gateway'))
    }
    if (-not $liveRoot) {
        return [pscustomobject]@{ ReachedTab = $true; FocusedTab = $focused; ToolbarVisible = $false; Availability = 'no Live TV toolbar and no availability text after OK on the tab'; Xml = $null }
    }
    if (-not (Test-UiMatches $liveRoot $TextGuideToolbarSettings)) {
        $state = (@(Get-NodesMatching -Xml $liveRoot -Pattern 'Live TV|gateway|enabled') | ForEach-Object { $_.GetAttribute('text') }) -join ' | '
        return [pscustomobject]@{ ReachedTab = $true; FocusedTab = $focused; ToolbarVisible = $false; Availability = "availability screen instead of the guide: $state"; Xml = $null }
    }
    return [pscustomobject]@{ ReachedTab = $true; FocusedTab = $focused; ToolbarVisible = $true; Availability = ''; Xml = $liveRoot }
}

# --- start the emulator when it is not attached (copied from gate47) ----------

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

# --- sports-specific UI helpers ------------------------------------------------

function Select-UiNode {
    <#
    .SYNOPSIS
        Walks D-pad focus to the node whose text matches [Pattern] and presses OK on it.
        "Focused" means the focused node's bounds contain the target text's centre (a tv
        Button/Surface wraps its Text, so the two bounds differ). When the walk gets stuck
        (a cell that swallows Up, a missing focus path) or runs out of steps, the node is
        tapped instead - the emulator takes touch input, gate47 relies on that too.
        -PickLowest picks the lowest match on screen, which tells the hub's "Calendar"
        button apart from the shell's "Calendar" top-bar tab. -StampUptime reads the device
        uptime in the same ssh round trip as the activating press.
        Returns { Path = 'dpad'|'tap'; StampMs } or $null when the text is not on screen.
    #>
    param(
        [Parameter(Mandatory)][string]$Pattern,
        [int]$MaxSteps = 24,
        [switch]$PickLowest,
        [switch]$StampUptime
    )

    $lastSig = ''
    $stuck = 0
    $target = $null
    for ($i = 0; $i -lt $MaxSteps; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { continue }
        $matches53 = @(Get-NodesMatching -Xml $xml -Pattern $Pattern)
        if ($matches53.Count -eq 0) { return $null }
        $ordered = @($matches53 | Sort-Object { (Get-BoundsRect -Bounds $_.GetAttribute('bounds')).Y1 })
        $targetNode = if ($PickLowest) { $ordered[$ordered.Count - 1] } else { $ordered[0] }
        $target = Get-NodeCenter -Node $targetNode
        if (-not $target) { return $null }

        $focusedNode = Get-FocusedNode -Xml $xml
        $fr = if ($focusedNode) { Get-BoundsRect -Bounds $focusedNode.GetAttribute('bounds') } else { $null }
        if ($fr -and $target.X -ge $fr.X1 -and $target.X -le $fr.X2 -and $target.Y -ge $fr.Y1 -and $target.Y -le $fr.Y2) {
            $stamp = if ($StampUptime) { Send-AdbInputStamped -InputArgs "keyevent $KEYCODE_DPAD_CENTER" } else { $null }
            if (-not $StampUptime) { Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 500 }
            return [pscustomobject]@{ Path = 'dpad'; StampMs = $stamp }
        }

        $sig = if ($fr) { "$($fr.X1),$($fr.Y1),$($fr.X2),$($fr.Y2)" } else { 'none' }
        if ($sig -eq $lastSig) { $stuck++ } else { $stuck = 0 }
        $lastSig = $sig
        if ($stuck -ge 3) { break }

        if (-not $fr) { $key = $KEYCODE_DPAD_DOWN }
        elseif ($target.Y -lt $fr.Y1) { $key = $KEYCODE_DPAD_UP }
        elseif ($target.Y -gt $fr.Y2) { $key = $KEYCODE_DPAD_DOWN }
        elseif ($target.X -gt $fr.X2) { $key = $KEYCODE_DPAD_RIGHT }
        elseif ($target.X -lt $fr.X1) { $key = $KEYCODE_DPAD_LEFT }
        else { $key = $KEYCODE_DPAD_DOWN }
        Send-KeyEvent -KeyCode $key -SettleMs 300
    }

    if (-not $target) { return $null }
    Add-StepLog "D-pad walk to '$Pattern' did not land; tapping at ($($target.X),$($target.Y))."
    $tapStamp = if ($StampUptime) { Send-AdbInputStamped -InputArgs "tap $($target.X) $($target.Y)" } else { $null }
    if (-not $StampUptime) { Invoke-BoxBAdb -AdbArgs "shell input tap $($target.X) $($target.Y)" -AllowFailure | Out-Null }
    Start-Sleep -Milliseconds 500
    return [pscustomobject]@{ Path = 'tap'; StampMs = $tapStamp }
}

function Test-GuideOnScreen {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](Test-UiMatches $Xml $TextGuideToolbarSettings)
}

function Test-SportsHubVisible {
    <#
    .SYNOPSIS
        The Live TV tab row is up (Guide and Sports tabs) without the guide's toolbar: the
        sports hub (or Recordings, which this script never opens).
    #>
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool]((Test-UiMatches $Xml $TextTabGuide) -and (Test-UiMatches $Xml $TextTabSports) -and -not (Test-UiMatches $Xml $TextGuideToolbarSettings))
}

function Test-CardText {
    <#
    .SYNOPSIS
        True when a node's subtree text looks like a game card: a status pill segment or a
        channel-count footer segment.
    #>
    param([string]$Text)
    if ([string]::IsNullOrWhiteSpace($Text)) { return $false }
    foreach ($seg in ($Text -split ' \| ')) {
        if ($seg -cmatch $TextCardStatus -or $seg -match $TextCardFooter) { return $true }
    }
    return $false
}

function Get-HubSnapshot {
    param([Parameter(Mandatory)][xml]$Xml)

    $titles = [System.Collections.Generic.List[string]]::new()
    foreach ($n in (Get-NodesMatching -Xml $Xml -Pattern $TextHubTitles)) {
        $t = $n.GetAttribute('text')
        if ($t -and -not $titles.Contains($t)) { $titles.Add($t) }
    }
    $leagues = [System.Collections.Generic.List[string]]::new()
    foreach ($n in (Get-NodesMatching -Xml $Xml -Pattern $TextHubLeagues)) {
        $t = $n.GetAttribute('text')
        if ($t -and -not $leagues.Contains($t)) { $leagues.Add($t) }
    }
    $statusCount = 0
    $footerCount = 0
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        if ($t -cmatch $TextCardStatus) { $statusCount++ }
        if ($t -match $TextCardFooter) { $footerCount++ }
    }
    $focusedText = Get-FocusedText -Xml $Xml
    $focusedIsCard = Test-CardText -Text $focusedText
    $empty = [bool](Test-UiMatches $Xml $TextHubEmpty)
    $loadError = [bool](Test-UiMatches $Xml $TextHubError)
    $loading = [bool](Test-UiMatches $Xml $TextHubLoading)
    $hasRow = ($titles.Count -gt 0) -or ($leagues.Count -gt 0)
    $hasCard = ($statusCount -gt 0) -or ($footerCount -gt 0) -or $focusedIsCard
    return [pscustomobject]@{
        Titles        = $titles
        Leagues       = $leagues
        StatusCount   = $statusCount
        FooterCount   = $footerCount
        FocusedIsCard = $focusedIsCard
        FocusedText   = $focusedText
        Empty         = $empty
        LoadError     = $loadError
        Loading       = $loading
        HasRow        = $hasRow
        HasCard       = $hasCard
        # Loaded = the hub stopped loading: rows, the empty message or the error message is up.
        Settled       = ($hasRow -or $empty -or $loadError)
    }
}

function Limit-Text {
    param([string]$Text, [int]$Max = 160)
    if ([string]::IsNullOrEmpty($Text)) { return '' }
    $clean = [regex]::Replace((Protect-Text $Text), '[^\x20-\x7E]', '?')
    if ($clean.Length -le $Max) { return $clean }
    return $clean.Substring(0, $Max) + '...'
}

function Open-SportsHub {
    <#
    .SYNOPSIS
        From the Live TV guide (or the hub itself) to the Sports hub through the tab row, then
        waits until the hub has rows, the empty message or the error message.
        Returns { Opened; Settled; Xml; Path; StampMs; Reason }.
    #>
    param([switch]$StampUptime)

    $xml = Get-UiDumpXml
    $path = 'already on the hub'
    $stamp = $null
    if (-not (Test-SportsHubVisible -Xml $xml)) {
        if (-not $xml -or -not (Test-UiMatches $xml $TextTabSports)) {
            return [pscustomobject]@{ Opened = $false; Settled = $false; Xml = $xml; Path = ''; StampMs = $null; Reason = "no 'Sports' tab in the dump (tab row Guide | Sports missing)" }
        }
        $sel = Select-UiNode -Pattern $TextTabSports -StampUptime:$StampUptime
        if (-not $sel) {
            return [pscustomobject]@{ Opened = $false; Settled = $false; Xml = $xml; Path = ''; StampMs = $null; Reason = "the 'Sports' tab disappeared while focusing it" }
        }
        $path = $sel.Path
        $stamp = $sel.StampMs
    }
    $hubXml = Wait-UiConditionOrNull -TimeoutSeconds $StepTimeoutSeconds -PollMs 1000 -Description 'sports hub rows' -Condition {
        param($x) (Test-SportsHubVisible -Xml $x) -and (Get-HubSnapshot -Xml $x).Settled
    }
    if (-not $hubXml) {
        $last = Get-UiDumpXml
        $loadingNow = if ($last) { (Get-HubSnapshot -Xml $last).Loading } else { $false }
        return [pscustomobject]@{ Opened = (Test-SportsHubVisible -Xml $last); Settled = $false; Xml = $last; Path = $path; StampMs = $stamp; Reason = "hub never settled within ${StepTimeoutSeconds}s (still loading: $loadingNow)" }
    }
    return [pscustomobject]@{ Opened = $true; Settled = $true; Xml = $hubXml; Path = $path; StampMs = $stamp; Reason = '' }
}

function Focus-HubCard {
    <#
    .SYNOPSIS
        Gets focus on a game card of the hub (Down from the tab row or the Calendar button).
        The hub puts focus on its first card by itself once games load, so this is normally
        zero presses. Returns the dump with a focused card, or $null.
    #>
    for ($i = 0; $i -lt 8; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { continue }
        if (-not (Test-SportsHubVisible -Xml $xml)) { return $null }
        if (Test-CardText -Text (Get-FocusedText -Xml $xml)) { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 400
    }
    return $null
}

function Get-DetailScoreDigits {
    <#
    .SYNOPSIS
        The score digits in the game detail's header: digit-only texts above the "Watch on"
        title. (The channel rows below carry channel numbers, which are digits too.)
    #>
    param([Parameter(Mandatory)][xml]$Xml)
    $watch = Test-UiMatches $Xml $TextDetailWatchOn
    $limitY = [int]::MaxValue
    if ($watch) {
        $wr = Get-BoundsRect -Bounds $watch.GetAttribute('bounds')
        if ($wr) { $limitY = $wr.Y1 }
    }
    $digits = [System.Collections.Generic.List[string]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ($t -notmatch '^\d{1,3}$') { continue }
        $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
        if ($r -and $r.Y2 -le $limitY) { $digits.Add($t) }
    }
    return $digits
}

function Get-FilteredErrorLines {
    <#
    .SYNOPSIS
        Splits the accumulated ERROR lines into the known ExoPlayer source errors (503 /
        UnrecognizedInputFormat) and everything else. A FATAL EXCEPTION is never "known".
    #>
    $known = [System.Collections.Generic.List[string]]::new()
    $other = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $script:errLines) {
        if ($line -notmatch 'FATAL EXCEPTION' -and $line -match $KnownExoErrorPattern) { $known.Add($line) } else { $other.Add($line) }
    }
    return [pscustomobject]@{ Known = $known; Other = $other }
}

# -----------------------------------------------------------------------------
New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

$scriptExitCode = 0
$guardBefore = [pscustomobject]@{ Ok = $false; Count = -1; Raw = '' }
$reminderRef = $null
$reminderToken = $null
$reminderGatewayBase = if ($UsePublic) { "$($PublicBase.TrimEnd('/'))/livetv" } else { "$($GatewayUrl.TrimEnd('/'))/livetv" }

# -Steps: accept 'S1,S5' (what pwsh -File passes for a comma list) as well as S1, S5.
$stepList = @($Steps | ForEach-Object { "$_" -split '[,\s]+' } | Where-Object { $_ } | ForEach-Object { $_.ToUpperInvariant() } | Select-Object -Unique)
$badSteps = @($stepList | Where-Object { $_ -notmatch '^S[1-5]$' })
if ($badSteps.Count -gt 0 -or $stepList.Count -eq 0) {
    Write-Host "[gate53] -Steps accepts S1..S5 only (got: $($Steps -join ' '))."
    exit 2
}
$runS1 = $stepList -contains 'S1'
$runS2 = $stepList -contains 'S2'
$runS3 = $stepList -contains 'S3'
$runS4 = $stepList -contains 'S4'
$runS5 = $stepList -contains 'S5'
# S2-S4 need the hub S1 opens, so any of S1-S4 opens the Live TV tab and the hub.
$needHub = $runS1 -or $runS2 -or $runS3 -or $runS4

# A run killed by a tool timeout can leave its S5 reminder behind; delete it before anything else.
$staleCleanup = Remove-Gate53Reminders
if ($CleanupOnly) {
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir
    $cleanupExit = if ($staleCleanup.Failed -gt 0) { 1 } else { 0 }
    exit $cleanupExit
}
Add-StepLog "Steps: $($stepList -join ', ')."
if ($staleCleanup.Found -gt 0) {
    Add-Check -Name 'stale gate53-qa- reminders from an earlier run deleted' -Status $(if ($staleCleanup.Failed -eq 0) { 'PASS' } else { 'FAIL' }) `
        -Detail "found $($staleCleanup.Found), deleted $($staleCleanup.Deleted), failed $($staleCleanup.Failed)"
}

$s2Names = @(
    'S2 a game card is focused',
    'S2 OK tunes (LivePerf tune_start / first_frame)',
    'S2 fullscreen player on screen',
    'S2 streams-guard within baseline + 1 stream while the player is on screen',
    'S2 Back from the player returns to the hub'
)
$s3Names = @(
    'S3 long-press opens the channel picker (Game details)',
    'S3 Game details opens the detail screen',
    'S3 detail screenshot saved',
    'S3 hide-scores: no digits while hidden, digits after Reveal',
    'S3 Back from the detail returns to the hub'
)
$s4Names = @(
    'S4 Calendar button opens the calendar',
    'S4 calendar shows the day strip',
    'S4 calendar lists at least one game row',
    'S4 calendar screenshot saved'
)
$s5Names = @(
    'S5 reminder created through the gateway API',
    'S5 banner "Starting now" appears',
    'S5 banner screenshot saved',
    'S5 Dismiss closes the banner',
    'S5 reminder deleted through the gateway API'
)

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
    if (-not $launch.SignedIn) {
        $script:signInRequired = $true
        Add-Check -Name 'app signed in (precondition)' -Status 'FAIL' `
            -Detail 'the emulator has no Silo session (or the first launch after a build timed out at sign-in; warm the app and retry); the QA user is signed in by the orchestrator'
        throw 'Sign-in required: the emulator is not signed in as the QA user.'
    }
    Add-Check -Name 'app signed in (precondition)' -Status 'PASS' -Detail 'Home + top menu visible'

    # --- 3. gateway override -------------------------------------------------
    Add-Check -Name 'debug SET_GATEWAY broadcast delivered' -Status $(if ($launch.BroadcastOk) { 'PASS' } else { 'FAIL' }) -Detail $launch.BroadcastDetail

    # --- 4. streams-guard baseline -------------------------------------------
    $guardBefore = Invoke-StreamsGuard -Mode 'Before'
    $streamsBefore = if ($guardBefore.Ok) { "$($guardBefore.Count)" } else { '(unavailable)' }
    Add-StepLog "streams-guard baseline on primary: $streamsBefore active stream(s)."

    # --- 5. Live TV tab (S1-S4 only; -Steps S5 skips straight to the reminder) ---
    if ($needHub) {
    $open = Open-LiveTvGuideFromHome
    Add-Check -Name 'D-pad reaches the Live TV tab' -Status $(if ($open.ReachedTab) { 'PASS' } else { 'FAIL' }) -Detail "focused='$($open.FocusedTab)'"
    if (-not $open.ReachedTab) { throw 'Could not focus the Live TV tab with the D-pad.' }
    if (-not $open.ToolbarVisible) {
        Add-Check -Name 'Live TV destination opened' -Status 'FAIL' -Detail $open.Availability
        throw 'The Live TV destination did not open.'
    }
    Add-Check -Name 'Live TV destination opened' -Status 'PASS' -Detail 'guide toolbar (Live TV settings) visible'

    # --- S1: the Sports tab and the hub --------------------------------------
    # logcat is cleared right before the Sports tab press so the LivePerf sports_ready marker
    # in it belongs to this visit; earlier errors are saved first.
    Clear-Logcat
    $hub = Open-SportsHub -StampUptime
    $hubReady = $false
    if (-not $hub.Opened) {
        Add-Check -Name 'S1 Sports tab opens the sports hub' -Status 'FAIL' -Detail $hub.Reason
    }
    else {
        Add-Check -Name 'S1 Sports tab opens the sports hub' -Status $(if ($hub.Settled) { 'PASS' } else { 'FAIL' }) `
            -Detail $(if ($hub.Settled) { "tab press via $($hub.Path)" } else { $hub.Reason })
    }

    if ($hub.Settled -and $hub.Xml) {
        $snap = Get-HubSnapshot -Xml $hub.Xml
        if ($snap.LoadError) {
            Add-Check -Name 'S1 hub shows a sports row title and a game card' -Status 'FAIL' -Detail "the hub shows its load-error text (gateway sports schedule failed)"
        }
        elseif ($snap.Empty) {
            Add-Check -Name 'S1 hub shows a sports row title and a game card' -Status 'FAIL' `
                -Detail 'the hub says "No games on the schedule right now": no game data. Run on a game day, or point -GatewayUrl at a gateway started with GRAINWAVE_SPORTS_FIXTURE_DIR (todo 27 fixture)'
        }
        elseif ($snap.HasRow -and $snap.HasCard) {
            $rowsText = (@($snap.Titles) + @($snap.Leagues)) -join ', '
            $hubReady = $true
            Add-Check -Name 'S1 hub shows a sports row title and a game card' -Status 'PASS' `
                -Detail "rows: $rowsText; status pills=$($snap.StatusCount), channel footers=$($snap.FooterCount); focused card: '$(Limit-Text $snap.FocusedText)'"
        }
        else {
            Add-Check -Name 'S1 hub shows a sports row title and a game card' -Status 'FAIL' `
                -Detail "rows=$($snap.HasRow) (titles: $(@($snap.Titles) -join ', ')), card evidence=$($snap.HasCard); the hub texts did not match the expected labels"
        }
    }
    elseif ($hub.Opened) {
        Add-Check -Name 'S1 hub shows a sports row title and a game card' -Status 'FAIL' -Detail $hub.Reason
    }
    else {
        Add-Check -Name 'S1 hub shows a sports row title and a game card' -Status 'SKIP' -Detail 'the hub never opened'
    }
    Save-ScreenshotCheck -Name 'S1 hub screenshot saved' -LocalPath $HubScreenshotPath

    # sports_ready marker (informational)
    $readyLines = [System.Collections.Generic.List[string]]::new()
    $readyLines.Add("task-53-silo-livetv-sports-ready.txt - LivePerf sports_ready (informational) - $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')")
    $readyLines.Add("gateway: $(if ($UsePublic) { "$PublicBase/livetv (public discovery)" } else { $GatewayUrl })")
    $readyMark = $null
    $readyDeadline = (Get-Date).AddSeconds(15)
    while ((Get-Date) -lt $readyDeadline) {
        $readyMark = @(Get-LivePerfMarks | Where-Object { $_.Name -eq 'sports_ready' }) | Select-Object -First 1
        if ($readyMark) { break }
        Start-Sleep -Seconds 2
    }
    if ($readyMark) {
        $readyLines.Add("marker: $($readyMark.Raw)")
        $deltaText = '(device uptime stamp unavailable, so no delta)'
        if ($null -ne $readyMark.Ms -and $null -ne $hub.StampMs) {
            $delta = $readyMark.Ms - $hub.StampMs
            $deltaText = "$delta ms from the Sports tab press (device uptime stamped in the same ssh round trip as the key press; includes adb input latency; emulator figure, the device figure comes in todo 68)"
        }
        $readyLines.Add("sports_ready elapsedRealtime: $($readyMark.Ms) ms")
        $readyLines.Add("press -> first card placed: $deltaText")
        Add-Check -Name 'S1 LivePerf sports_ready marker (informational)' -Status 'PASS' -Detail $deltaText
    }
    else {
        $readyLines.Add('marker: not seen in logcat within 15 s of the hub settling (the marker is written once per hub visit when the first game card is placed; no cards = no marker)')
        Add-Check -Name 'S1 LivePerf sports_ready marker (informational)' -Status 'SKIP' -Detail 'no sports_ready line in logcat after the Sports tab press'
    }
    try {
        Set-Content -LiteralPath $SportsReadyTextPath -Value ($readyLines -join [Environment]::NewLine) -Encoding utf8NoBOM
    }
    catch {
        Add-StepLog "Could not write $SportsReadyTextPath : $($_.Exception.Message)"
    }

    # --- S2: focus a game, tune it, Back -------------------------------------
    $hubForS3 = $false
    if (-not $runS2) {
        # S2 not selected: S3/S4 continue on the hub S1 left on screen.
        if ($hubReady) { $hubForS3 = $true }
        elseif ($runS3 -or $runS4) {
            Add-SkipChecks -Reason 'the sports hub showed no game card (see S1)' -Names @(if ($runS3) { $s3Names }; if ($runS4) { $s4Names })
        }
    }
    elseif (-not $hubReady) {
        Add-SkipChecks -Reason 'the sports hub showed no game card (see S1)' -Names $s2Names
        Add-SkipChecks -Reason 'the sports hub showed no game card (see S1)' -Names $s3Names
        Add-SkipChecks -Reason 'the sports hub showed no game card (see S1)' -Names $s4Names
    }
    else {
        $cardXml = Focus-HubCard
        if (-not $cardXml) {
            Add-Check -Name 'S2 a game card is focused' -Status 'FAIL' -Detail 'no game card took D-pad focus (Down from the tab row/Calendar button)'
            Add-SkipChecks -Reason 'no game card could be focused' -Names ($s2Names | Select-Object -Skip 1)
        }
        else {
            $cardText = Get-FocusedText -Xml $cardXml
            $liveNowRow = [bool](Test-UiMatches $cardXml '^Live now$')
            $isLive = [bool]($cardText -cmatch '(?:^|\| )(?:LIVE|Live)(?: - [^|]*)?(?: \||$)')
            Add-Check -Name 'S2 a game card is focused' -Status 'PASS' `
                -Detail "$(if ($isLive) { 'LIVE game card' } else { 'NO live game on the hub: the first available card' }) (Live now row present: $liveNowRow): '$(Limit-Text $cardText)'"

            Clear-Logcat
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 600
            $null = Dismiss-SystemCling
            $tuneStartLine = ''
            $firstFrameLine = ''
            $tuneDeadline = (Get-Date).AddSeconds($FirstFrameTimeoutSeconds)
            $tuneSeenAt = $null
            while ((Get-Date) -lt $tuneDeadline) {
                foreach ($m in (Get-LivePerfMarks)) {
                    if ($m.Name -eq 'tune_start' -and -not $tuneStartLine) { $tuneStartLine = $m.Raw; if (-not $tuneSeenAt) { $tuneSeenAt = Get-Date } }
                    if ($m.Name -eq 'first_frame' -and -not $firstFrameLine) { $firstFrameLine = $m.Raw }
                }
                if ($firstFrameLine) { break }
                # tune_start without a first frame for 12 s: the known 503 / unrecognized-format source error path.
                if ($tuneSeenAt -and ((Get-Date) - $tuneSeenAt).TotalSeconds -ge 12) { break }
                Start-Sleep -Seconds 2
            }
            $tuned = [bool]($tuneStartLine -or $firstFrameLine)
            $tuneDetail = if ($firstFrameLine) { "first_frame: $firstFrameLine" }
            elseif ($tuneStartLine) { "tune_start only, no first_frame within 12 s of it (provider source error?): $tuneStartLine" }
            else { "no LivePerf tune_start or first_frame within ${FirstFrameTimeoutSeconds}s of OK on '$(Limit-Text $cardText 80)'" }
            Add-Check -Name 'S2 OK tunes (LivePerf tune_start / first_frame)' -Status $(if ($tuned) { 'PASS' } else { 'FAIL' }) -Detail $tuneDetail

            $playerXml = Get-UiDumpXml
            $playerUp = [bool]($playerXml -and -not (Test-SportsHubVisible -Xml $playerXml) -and -not (Test-GuideOnScreen -Xml $playerXml) -and -not (Test-UiMatches $playerXml $TextDetailWatchOn))
            Add-Check -Name 'S2 fullscreen player on screen' -Status $(if ($playerUp) { 'PASS' } else { 'FAIL' }) `
                -Detail $(if ($playerUp) { 'tab row, guide toolbar and hub gone' } else { 'the hub/guide/detail texts are still in the dump after OK' })

            # streams-guard: the old stream can linger after a switch, so read at +3/+8/+15/+25 s of
            # the tune and PASS on the first reading at or below baseline + 1.
            if ($tuned) {
                $guardBaseline = 0
                $parsedBaseline = 0
                if ([int]::TryParse("$streamsBefore", [ref]$parsedBaseline)) { $guardBaseline = $parsedBaseline }
                $guardCeiling = $guardBaseline + 1
                $tuneAt = if ($tuneSeenAt) { $tuneSeenAt } else { Get-Date }
                $reads = [System.Collections.Generic.List[string]]::new()
                $settled = $false
                $lastRead = -1
                foreach ($offset in @(3, 8, 15, 25)) {
                    $waitMs = [int](($tuneAt.AddSeconds($offset) - (Get-Date)).TotalMilliseconds)
                    if ($waitMs -gt 0) { Start-Sleep -Milliseconds $waitMs }
                    $g = Invoke-StreamsGuard -Mode 'Check' -WithinSec 25 -Attempts 2
                    if (-not $g.Ok) { $reads.Add("+${offset}s=unavailable"); continue }
                    $reads.Add("+${offset}s=$($g.Count)")
                    $lastRead = $g.Count
                    if ($g.Count -le $guardCeiling) { $settled = $true; $streamsDuring = "$($g.Count)"; break }
                }
                if ($lastRead -ge 0 -and -not $settled) { $streamsDuring = "$lastRead" }
                $guardDetail = "baseline $guardBaseline, ceiling $guardCeiling, reads $($reads -join ', ')"
                if ($settled) { Add-Check -Name 'S2 streams-guard within baseline + 1 stream while the player is on screen' -Status 'PASS' -Detail $guardDetail }
                elseif ($lastRead -ge 0) { Add-Check -Name 'S2 streams-guard within baseline + 1 stream while the player is on screen' -Status 'FAIL' -Detail $guardDetail }
                else { Add-Check -Name 'S2 streams-guard within baseline + 1 stream while the player is on screen' -Status 'SKIP' -Detail "streams-guard unavailable on every read; $guardDetail" }
            }
            else {
                Add-Check -Name 'S2 streams-guard within baseline + 1 stream while the player is on screen' -Status 'SKIP' -Detail 'no tune happened'
            }

            # Back out of the player: LiveTvTvRoot returns to the screen the player was opened from
            # (the hub here); a landing on the Guide is a FAIL and the check says what it saw.
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 900
            $afterBack = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 800 -Description 'hub or guide after leaving the player' -Condition {
                param($x) (Test-SportsHubVisible -Xml $x) -or (Test-GuideOnScreen -Xml $x)
            }
            if ($afterBack -and (Test-SportsHubVisible -Xml $afterBack)) {
                Add-Check -Name 'S2 Back from the player returns to the hub' -Status 'PASS' -Detail 'hub tab row visible, no guide toolbar'
            }
            elseif ($afterBack) {
                $script:landedOnGuideAfterPlayer = $true
                Add-Check -Name 'S2 Back from the player returns to the hub' -Status 'FAIL' `
                    -Detail 'landed on the Live TV Guide (toolbar visible), not the hub: LiveTvTvRoot passes onBack = showGuide() to the player even when it was opened from Sports. The script reopens Sports through the tab to continue.'
            }
            else {
                Add-Check -Name 'S2 Back from the player returns to the hub' -Status 'FAIL' -Detail 'neither the hub nor the guide was on screen 20 s after Back'
            }
        }

        # S3/S4 need the hub again: reopen it through the tab when Back landed on the guide.
        $reopen = Open-SportsHub
        $hubForS3 = [bool]($reopen.Opened -and $reopen.Settled)
        if (-not $hubForS3) {
            Add-StepLog "Could not get back to the sports hub for S3/S4: $($reopen.Reason)"
            Add-SkipChecks -Reason "the sports hub could not be reopened after S2: $($reopen.Reason)" -Names $s3Names
            Add-SkipChecks -Reason "the sports hub could not be reopened after S2: $($reopen.Reason)" -Names $s4Names
        }
    }

    # --- S3: long-press -> picker -> Game details -> detail -> hide-scores ---
    $hubForS4 = $false
    if (-not $runS3) { $hubForS4 = $hubForS3 }
    if ($runS3 -and $hubForS3) {
        $cardXml = Focus-HubCard
        if (-not $cardXml) {
            Add-Check -Name 'S3 long-press opens the channel picker (Game details)' -Status 'FAIL' -Detail 'no game card could be focused on the reopened hub'
            Add-SkipChecks -Reason 'no game card could be focused' -Names ($s3Names | Select-Object -Skip 1)
            Add-SkipChecks -Reason 'no game card could be focused' -Names $s4Names
        }
        else {
            $cardText = Get-FocusedText -Xml $cardXml
            $pickerXml = Invoke-BoxBUiDump -KeyEventArgs @("--longpress $KEYCODE_DPAD_CENTER")
            $pickerOpen = [bool]($pickerXml -and (Test-UiMatches $pickerXml $TextPickerDetails))
            if (-not $pickerOpen) {
                Add-StepLog 'Picker not in the dump after the long press; waiting for it once more.'
                $pickerXml = Wait-UiConditionOrNull -TimeoutSeconds 8 -PollMs 700 -Description 'channel picker' -Condition {
                    param($x) [bool](Test-UiMatches $x $TextPickerDetails)
                }
                $pickerOpen = [bool]$pickerXml
            }
            Add-Check -Name 'S3 long-press opens the channel picker (Game details)' -Status $(if ($pickerOpen) { 'PASS' } else { 'FAIL' }) `
                -Detail $(if ($pickerOpen) { "picker open on '$(Limit-Text $cardText 80)'" } else { 'no "Game details" row after input keyevent --longpress KEYCODE_DPAD_CENTER' })

            if (-not $pickerOpen) {
                Add-SkipChecks -Reason 'the channel picker never opened' -Names ($s3Names | Select-Object -Skip 1)
                # Back out of anything stray and carry on with the calendar.
                $hubForS4 = $true
            }
            else {
                $sel = Select-UiNode -Pattern $TextPickerDetails
                $detailXml = $null
                if ($sel) {
                    $detailXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -PollMs 1000 -Description 'game detail' -Condition {
                        param($x) [bool]((Test-UiMatches $x $TextDetailWatchOn) -or (Test-UiMatches $x $TextDetailError))
                    }
                }
                $detailOk = [bool]($detailXml -and (Test-UiMatches $detailXml $TextDetailWatchOn))
                $detailDetail = if ($detailOk) { "detail screen up ('Watch on' list), via $($sel.Path)" }
                elseif ($detailXml) { 'the detail screen showed its load-error text' }
                elseif (-not $sel) { "'Game details' vanished before it could be pressed" }
                else { 'no "Watch on" / error text within 30 s of OK on Game details' }
                Add-Check -Name 'S3 Game details opens the detail screen' -Status $(if ($detailOk) { 'PASS' } else { 'FAIL' }) -Detail $detailDetail

                if (-not $detailOk) {
                    Add-SkipChecks -Reason 'the detail screen did not open' -Names ($s3Names | Select-Object -Skip 2)
                    # The picker may still be up; Back twice is harmless on the hub (Back from the hub goes to the guide, so only once when the picker is gone).
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
                }
                else {
                    Save-ScreenshotCheck -Name 'S3 detail screenshot saved' -LocalPath $DetailScreenshotPath

                    # hide-scores: the visible control is the per-game "Reveal scores" button, drawn only while a
                    # score that would otherwise show is hidden. (The global toggle lives in Live TV settings >
                    # "Hide sports scores", a button reached from the guide toolbar; this journey does not flip it.)
                    $revealNode = Test-UiMatches $detailXml $TextDetailReveal
                    $digitsBefore = @(Get-DetailScoreDigits -Xml $detailXml)
                    $hideName = 'S3 hide-scores: no digits while hidden, digits after Reveal'
                    if ($revealNode) {
                        if ($digitsBefore.Count -gt 0) {
                            Add-Check -Name $hideName -Status 'FAIL' -Detail "'Reveal scores' is offered (scores hidden) but score digits are on screen: $($digitsBefore -join ',')"
                        }
                        else {
                            $selReveal = Select-UiNode -Pattern $TextDetailReveal
                            $afterXml = $null
                            if ($selReveal) {
                                $afterXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 800 -Description 'score digits after Reveal' -Condition {
                                    param($x) @(Get-DetailScoreDigits -Xml $x).Count -gt 0
                                }
                            }
                            $digitsAfter = if ($afterXml) { @(Get-DetailScoreDigits -Xml $afterXml) } else { @() }
                            if ($digitsAfter.Count -gt 0) {
                                Add-Check -Name $hideName -Status 'PASS' -Detail "digits 0 while hidden -> $($digitsAfter -join ',') after Reveal (via $($selReveal.Path))"
                                try { Save-EmulatorScreenshot -LocalPath $DetailRevealedScreenshotPath } catch { Add-StepLog "Revealed screenshot not saved: $($_.Exception.Message)" }
                            }
                            else {
                                Add-Check -Name $hideName -Status 'FAIL' -Detail "no score digits within 15 s of pressing 'Reveal scores'$(if (-not $selReveal) { " ('Reveal scores' could not be focused)" })"
                            }
                        }
                    }
                    elseif ($digitsBefore.Count -gt 0) {
                        Add-Check -Name $hideName -Status 'SKIP' `
                            -Detail "scores are visible ($($digitsBefore -join ',')) and no 'Reveal scores' control exists: hide-scores is OFF for this profile. Turn on Live TV settings > Hide sports scores to exercise the mask"
                    }
                    else {
                        $pre = [bool](Test-UiMatches $detailXml '^Remind me$|^Remove reminder$')
                        Add-Check -Name $hideName -Status 'SKIP' `
                            -Detail "no score is shown on this game$(if ($pre) { ' (pre-game: the Remind me action is offered)' } else { ' (no score digits and no Reveal control)' })"
                    }

                    # Back from the detail -> hub (LiveTvTvRoot: leave(Sports)).
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
                    $backHub = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 800 -Description 'hub after the detail screen' -Condition {
                        param($x) (Test-SportsHubVisible -Xml $x) -and (Get-HubSnapshot -Xml $x).Settled
                    }
                    Add-Check -Name 'S3 Back from the detail returns to the hub' -Status $(if ($backHub) { 'PASS' } else { 'FAIL' }) `
                        -Detail $(if ($backHub) { 'hub rows visible again' } else { 'the hub was not on screen 20 s after Back' })
                    $hubForS4 = [bool]$backHub
                    if (-not $backHub) {
                        Add-SkipChecks -Reason 'the hub did not come back after the detail screen' -Names $s4Names
                    }
                }
                if ($pickerOpen -and -not $detailOk) { $hubForS4 = $false; Add-SkipChecks -Reason 'the detail screen did not open, so the hub state is unknown' -Names $s4Names }
            }
        }
    }

    # --- S4: calendar ----------------------------------------------------------
    if ($runS4 -and $hubForS4) {
        # The hub's Calendar button sits above the first row; the shell's top bar also has a
        # "Calendar" tab, so the LOWEST match is the hub button.
        $selCal = Select-UiNode -Pattern $TextCalendarButton -PickLowest -MaxSteps 12
        $calXml = $null
        if ($selCal) {
            $calXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -PollMs 1000 -Description 'sports calendar day strip' -Condition {
                param($x) @(Get-NodesMatching -Xml $x -Pattern $TextCalendarDayChip).Count -gt 0
            }
        }
        $calendarOpen = [bool]$calXml
        Add-Check -Name 'S4 Calendar button opens the calendar' -Status $(if ($calendarOpen) { 'PASS' } else { 'FAIL' }) `
            -Detail $(if ($calendarOpen) { "via $($selCal.Path)" } elseif (-not $selCal) { "no 'Calendar' text on the hub" } else { 'no day chip ("Sat 5 (12)" shape) within 30 s of pressing Calendar (calendar loading failed or the shell Calendar tab was pressed instead)' })

        if ($calendarOpen) {
            $chips = @(Get-NodesMatching -Xml $calXml -Pattern $TextCalendarDayChip | ForEach-Object { $_.GetAttribute('text') })
            Add-Check -Name 'S4 calendar shows the day strip' -Status 'PASS' -Detail "$($chips.Count) day chip(s): $($chips -join ', ')"
            $rows = @(Get-NodesMatching -Xml $calXml -Pattern $TextCalendarGameRow)
            if ($rows.Count -gt 0) {
                Add-Check -Name 'S4 calendar lists at least one game row' -Status 'PASS' -Detail "$($rows.Count) game row(s) on the first day"
            }
            elseif (Test-UiMatches $calXml $TextCalendarEmpty) {
                Add-Check -Name 'S4 calendar lists at least one game row' -Status 'PASS' -Detail "the selected day shows 'No games on this day' (no game rows)"
            }
            else {
                # Keep the dump so the next run shows which nodes the calendar actually drew.
                $s4DumpPath = Join-Path $EvidenceDir 'task-53-s4-dump.xml'
                $dumpDetail = ''
                try {
                    Set-Content -LiteralPath $s4DumpPath -Encoding UTF8 -Value (Protect-Text $calXml.OuterXml)
                    $dumpDetail = "; uiautomator dump written to $s4DumpPath"
                }
                catch {
                    $dumpDetail = "; the dump could not be written: $($_.Exception.Message)"
                }
                Add-Check -Name 'S4 calendar lists at least one game row' -Status 'FAIL' -Detail "no game row ('<n> ch') and no empty-day text in the dump$dumpDetail"
            }
            Save-ScreenshotCheck -Name 'S4 calendar screenshot saved' -LocalPath $CalendarScreenshotPath
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
        }
        else {
            Add-SkipChecks -Reason 'the calendar did not open' -Names ($s4Names | Select-Object -Skip 1)
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
        }
    }

    }  # end if ($needHub)

    # --- S5: reminder banner ----------------------------------------------------
    if ($runS5) {
    $reminderCreated = $false
    $reminderCleanupNeeded = $false
    try {
        $tokensAvailable = (-not [string]::IsNullOrEmpty($env:SILO_QA_USER)) -and (-not [string]::IsNullOrEmpty($env:SILO_QA_PASSWORD))
        if (-not $tokensAvailable) {
            Add-SkipChecks -Reason 'SILO_QA_USER / SILO_QA_PASSWORD are not set, so no Silo token could be obtained for the reminder API' -Names $s5Names
        }
        else {
            $reminderToken = Get-SiloAccessToken -BaseUrl $ServerUrl
            if (-not $reminderToken) {
                Add-Check -Name $s5Names[0] -Status 'FAIL' -Detail "the Silo login at $ServerUrl did not return an access_token"
                Add-SkipChecks -Reason 'no reminder could be created' -Names ($s5Names | Select-Object -Skip 1)
            }
            else {
                # A real channel id: the banner resolves the channel name from the catalog.
                $channelId = '1'
                $catalog = Invoke-GatewayJson -Method Get -Uri "$reminderGatewayBase/api/v1/channels" -Token $reminderToken
                if ($catalog.Status -eq 200 -and $catalog.Json -and @($catalog.Json.channels).Count -gt 0) {
                    $channelId = [string]@($catalog.Json.channels)[0].id
                }
                $stamp = (Get-Date).ToString('HHmmss')
                $reminderRef = "gate53-qa-$stamp"
                $reminderTitle = "Gate53 QA $stamp"
                $startUtc = [DateTime]::UtcNow.AddMinutes(3).ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", [Globalization.CultureInfo]::InvariantCulture)
                $create = Invoke-GatewayJson -Method Post -Uri "$reminderGatewayBase/api/v1/me/reminders" -Token $reminderToken `
                    -Body @{ kind = 'game'; refId = $reminderRef; channelId = $channelId; startUtc = $startUtc; title = $reminderTitle }
                # Whatever the gateway accepted must be deleted again, even when the reply did not parse.
                $reminderCleanupNeeded = ($create.Status -eq 200)
                $listed = $false
                if ($create.Status -eq 200 -and $create.Json) {
                    $listed = @($create.Json.reminders | Where-Object { $_.refId -eq $reminderRef }).Count -gt 0
                }
                $reminderCreated = ($create.Status -eq 200) -and $listed
                Add-Check -Name $s5Names[0] -Status $(if ($reminderCreated) { 'PASS' } else { 'FAIL' }) `
                    -Detail "POST $reminderGatewayBase/api/v1/me/reminders -> HTTP $($create.Status); refId=$reminderRef channel=$channelId start=$startUtc (listed in the reply: $listed)"

                if (-not $reminderCreated) {
                    # With HTTP 200 the cleanup below still runs and records the delete check.
                    $skipRest = @($s5Names | Select-Object -Skip 1)
                    if ($reminderCleanupNeeded) { $skipRest = @($skipRest | Where-Object { $_ -ne $s5Names[4] }) }
                    Add-SkipChecks -Reason 'no reminder exists' -Names $skipRest
                }
                else {
                    # ReminderService.start() syncs once at process start and then every 15 minutes, so a reminder
                    # created behind the app's back is only seen after a fresh process start. Relaunch the app.
                    Add-StepLog 'Relaunching the app so its ReminderService syncs the new reminder.'
                    $relaunch = Start-AppWithGateway
                    if (-not $relaunch.SignedIn) {
                        $script:signInRequired = $true
                        Add-Check -Name $s5Names[1] -Status 'FAIL' -Detail 'the relaunch landed on sign-in instead of Home'
                        Add-SkipChecks -Reason 'the app is not signed in' -Names @($s5Names[2], $s5Names[3])
                    }
                    else {
                        $bannerXml = $null
                        # The reminder starts 3 min ahead (banner ~1 min after creation): never poll past 5 min.
                        $ReminderWaitSeconds = [Math]::Min($ReminderWaitSeconds, 300)
                        $deadline = (Get-Date).AddSeconds($ReminderWaitSeconds)
                        $retryAt = (Get-Date).AddSeconds([int]($ReminderWaitSeconds / 2))
                        $retried = $false
                        $dumps = 0
                        while ((Get-Date) -lt $deadline) {
                            $x = Get-UiDumpXml
                            $dumps++
                            if ($x -and (Test-UiMatches $x $TextBannerStarting)) { $bannerXml = $x; break }
                            if (-not $retried -and (Get-Date) -gt $retryAt) {
                                $retried = $true
                                Add-StepLog 'No banner halfway through the wait; relaunching once more so the app re-syncs the reminder.'
                                $null = Start-AppWithGateway
                            }
                            # Poll about every 4 s (not 10): the banner is only up for 20 s and a dump takes seconds.
                            Start-Sleep -Seconds 4
                        }
                        $bannerOk = [bool]$bannerXml
                        $bannerText = if ($bannerOk) { (Test-UiMatches $bannerXml $TextBannerStarting).GetAttribute('text') } else { '' }
                        Add-Check -Name $s5Names[1] -Status $(if ($bannerOk) { 'PASS' } else { 'FAIL' }) `
                            -Detail $(if ($bannerOk) { "'$(Limit-Text $bannerText 100)' (after $dumps dumps)" } else { "no 'Starting now' text within ${ReminderWaitSeconds}s ($dumps dumps). Reminder start was +3 min with the default 2 min lead, so it should fire about 1 min after creation; check that ReminderService.start() ran after SET_GATEWAY, the reminder-lead setting, and that Live TV is enabled for the account" })

                        if ($bannerOk) {
                            Save-ScreenshotCheck -Name $s5Names[2] -LocalPath $BannerScreenshotPath
                            # Watch holds focus when the banner appears; Right reaches Dismiss.
                            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 350
                            $dismissXml = Get-UiDumpXml
                            $dismissFocused = [bool]($dismissXml -and ((Get-FocusedText -Xml $dismissXml) -match $TextBannerDismiss))
                            $pressed = $false
                            if ($dismissFocused) {
                                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 500
                                $pressed = $true
                            }
                            elseif ($dismissXml) {
                                $dn = Test-UiMatches $dismissXml $TextBannerDismiss
                                $dc = if ($dn) { Get-NodeCenter -Node $dn } else { $null }
                                if ($dc) {
                                    Invoke-BoxBAdb -AdbArgs "shell input tap $($dc.X) $($dc.Y)" -AllowFailure | Out-Null
                                    $pressed = $true
                                    Start-Sleep -Milliseconds 500
                                }
                            }
                            $gone = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 600 -Description 'banner dismissed' -Condition {
                                param($x) -not (Test-UiMatches $x $TextBannerStarting)
                            }
                            Add-Check -Name $s5Names[3] -Status $(if ($gone -and $pressed) { 'PASS' } elseif ($gone) { 'FAIL' } else { 'FAIL' }) `
                                -Detail $(if ($gone -and $pressed) { "Dismiss pressed (focused: $dismissFocused), banner text gone" } elseif ($gone) { 'the banner disappeared but Dismiss could not be found/pressed (it may have auto-dismissed after 20 s)' } else { 'the banner text is still on screen after Dismiss' })
                        }
                        else {
                            Add-SkipChecks -Reason 'the banner never appeared' -Names @($s5Names[2], $s5Names[3])
                        }
                    }
                }
            }
        }
    }
    finally {
        if ($reminderCleanupNeeded -and $reminderToken -and $reminderRef) {
            $del = Invoke-GatewayJson -Method Delete -Uri "$reminderGatewayBase/api/v1/me/reminders?kind=game&refId=$([uri]::EscapeDataString($reminderRef))" -Token $reminderToken
            $stillThere = $true
            if ($del.Status -eq 200 -and $del.Json) {
                $stillThere = @($del.Json.reminders | Where-Object { $_.refId -eq $reminderRef }).Count -gt 0
            }
            Add-Check -Name $s5Names[4] -Status $(if ($del.Status -eq 200 -and -not $stillThere) { 'PASS' } else { 'FAIL' }) `
                -Detail "DELETE /me/reminders?kind=game&refId=$reminderRef -> HTTP $($del.Status); still listed: $stillThere"
        }
    }
    }  # end if ($runS5)
}
catch {
    $scriptExitCode = 1
    Add-StepLog "Aborted: $($_.Exception.Message)"
    # The verdict is computed from the check lines, so an abort must leave a FAIL line behind.
    if (-not $script:signInRequired) {
        Add-Check -Name 'journey ran to completion' -Status 'FAIL' -Detail "aborted: $($_.Exception.Message)"
    }
}
finally {
    # --- never leave a channel tuned ----------------------------------------
    try {
        Save-LogcatErrors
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
            Add-Check -Name 'streams-guard returns to its baseline after the journey' `
                -Status $(if ($backToBaseline) { 'PASS' } else { 'FAIL' }) `
                -Detail "before=$streamsBefore during=$streamsDuring after=$streamsAfter"
        }
        else {
            Add-Check -Name 'streams-guard returns to its baseline after the journey' -Status 'SKIP' -Detail 'baseline unavailable'
        }
    }
    catch {
        Add-StepLog "Cleanup problem: $($_.Exception.Message)"
    }

    # --- logcat + back to the Home root ------------------------------------
    $logcatExcerpt = '(none)'
    try {
        $split = Get-FilteredErrorLines
        $logcatExcerpt = if ($split.Other.Count -eq 0) { '(none)' } else { (@($split.Other | Select-Object -Last 40) -join "`n") }
        Add-Check -Name 'no unexpected ERROR/FATAL logcat lines for the app' `
            -Status $(if ($split.Other.Count -eq 0) { 'PASS' } else { 'FAIL' }) `
            -Detail "$($split.Other.Count) unexpected line(s); $($split.Known.Count) known ExoPlayer 503/UnrecognizedInputFormat source-error line(s) filtered out (pids: $($script:appPids.Count))"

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
    Write-Host '[gate53] ---- gate 53 Live TV sports emulator journey ----'
    foreach ($c in $script:checks) {
        $detail = if ($c.Detail) { " - $($c.Detail)" } else { '' }
        Write-Host (Protect-Text ("[gate53] {0,-4} {1}{2}" -f $c.Status, $c.Name, $detail))
    }
    Write-Host ("[gate53] streams-guard primary: before={0} during={1} after={2}" -f $streamsBefore, $streamsDuring, $streamsAfter)
    if ($script:landedOnGuideAfterPlayer) {
        Write-Host '[gate53] note: Back from the player landed on the Live TV Guide, not the Sports hub (S2 FAIL).'
    }
    Write-Host ("[gate53] evidence: {0}, {1}, {2}, {3}, {4}, {5}" -f `
            (Split-Path -Leaf $HubScreenshotPath), (Split-Path -Leaf $SportsReadyTextPath), `
            (Split-Path -Leaf $DetailScreenshotPath), (Split-Path -Leaf $CalendarScreenshotPath), `
            (Split-Path -Leaf $BannerScreenshotPath), (Split-Path -Leaf $DetailRevealedScreenshotPath))
    Write-Host ("[gate53] verdict: {0} ({1} pass, {2} fail, {3} skip)" -f $script:finalVerdict, $passed.Count, $failed.Count, $skipped.Count)
    Write-Host ("[gate53] logcat ERROR/FATAL for the app, known ExoPlayer 503/UnrecognizedInputFormat lines filtered: {0} (tokens redacted):" -f $(if ($split) { $split.Known.Count } else { 0 }))
    Write-Host (Protect-Text $logcatExcerpt)
}

exit $scriptExitCode
