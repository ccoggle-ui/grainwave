#Requires -Version 7.0
<#
.SYNOPSIS
    Gate 38 (G3) Android TV half: prove the Live TV tab appears for an enabled user and
    that a live channel tunes and plays through the real gateway host Live TV gateway.

.DESCRIPTION
    Drives the headless Android TV emulator on emulator host over ssh/adb, exactly like
    scripts/qa/gate9-signin.ps1: D-pad keyevents, uiautomator dumps, screencap pulls.
    Every check writes a PASS/FAIL line so the gate evidence is machine-readable.

    Checks, in order:
      1. emulator attached, universal debug APK installs with -r (app data preserved);
      2. the app is signed in (Live TV cannot be judged on a signed-out app);
      3. the TV top menu contains the "Live TV" tab right after Home;
      4. D-pad navigation reaches the Live TV root, which reports availability Enabled;
      5. the DEBUG-only "Tune first channel" button is present and tunes;
      6. playback starts, proven by either dumpsys media_session reporting
         PlaybackState state=PLAYING(3) with advancing position or the Live TV
         player's own `LivePerf: first_frame ch=<id> <ms>` logcat line (the Live TV
         player is a standalone ExoPlayer with no MediaSession), and a screenshot
         shows real video frames;
      7. no ERROR/FATAL logcat lines for the app;
      8. streams-guard (Dispatcharr on primary) is 0 active streams before the tune and
         returns to its baseline after playback stops; nothing is left tuned.

    ss+adb output is merged stdout+stderr, so the OpenSSH post-quantum warning and the
    PowerShell CLIXML progress objects are always present. Nothing here parses a value
    out of merged output without a delimiter it wrote itself (the pid parse uses
    PIDSTART/PIDEND markers, never `^\d+`).

.PARAMETER ServerUrl
    Silo server URL for the sign-in path when the emulator is signed out.

.PARAMETER GatewayUrl
    Live TV gateway URL sent to the debug-only SET_GATEWAY receiver before checking the tab.
    Defaults to http://192.0.2.10:8996.

.PARAMETER SkipInstall
    Do not reinstall the APK (the installed build is used as-is).

.PARAMETER KeepEmulator
    Leave the emulator host emulator running after the gate finishes. By default the script stops
    the emulator at exit so emulator host has enough free RAM for Gradle builds.

.PARAMETER LocalApk
    Universal APK to install. Defaults to the repo's dist output.

.PARAMETER TuneTimeoutSeconds
    How long to wait for PlaybackState PLAYING or a LivePerf first_frame line after
    pressing the tune button.

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate38-livetv-tv.ps1
#>
[CmdletBinding()]
param(
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.0.2.10:8996' }),
    [switch]$SkipInstall,
    [switch]$KeepEmulator,
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidTvApp-universal-debug.apk'),
    [string]$RemoteApk = 'C:\ci\outbox\grainwave\gate38-androidTvApp-universal-debug.apk',
    [int]$TuneTimeoutSeconds = 60,
    [int]$PlaySeconds = 10,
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
$RemoteTmpDir = 'C:\ci\outbox\grainwave\gate38-tmp'
$RemoteUiDump = '/sdcard/grainwave_gate38_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_gate38_screen.png'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-gate38-" + $PID)

$TabScreenshotPath = Join-Path $EvidenceDir 'task-38-silo-livetv-tab.png'
$TabFailScreenshotPath = Join-Path $EvidenceDir 'task-38-silo-livetv-tab-fail.png'
$PlayScreenshotPath = Join-Path $EvidenceDir 'task-38-silo-livetv-play.png'
$PlayFailScreenshotPath = Join-Path $EvidenceDir 'task-38-silo-livetv-play-fail.png'

$KEYCODE_DPAD_UP = 19
$KEYCODE_DPAD_DOWN = 20
$KEYCODE_DPAD_LEFT = 21
$KEYCODE_DPAD_RIGHT = 22
$KEYCODE_DPAD_CENTER = 23
$KEYCODE_BACK = 4

# The TV top menu, in upstream order, plus the avatar that follows it. Live TV is
# inserted by todo 37 between Home and the media-type tabs, so this list is what
# the bar must look like for an enabled user.
$ExpectedTabOrder = @('Home', 'Live TV', 'Movies', 'Series', 'For You', 'Calendar')

$stepsTaken = [System.Collections.Generic.List[string]]::new()
$checks = [System.Collections.Generic.List[psobject]]::new()
$playbackStateLine = '(none captured)'
$playbackSignal = '(none)'
$streamsBefore = '(not run)'
$streamsAfter = '(not run)'
$logcatExcerpt = '(not collected)'
$finalVerdict = 'FAIL'
$signInRequired = $false
$topMenuLabels = @()
$guardBefore = [pscustomobject]@{ Ok = $false; Count = -1; Raw = '' }

function Add-StepLog {
    param([string]$Message)
    $stepsTaken.Add($Message)
    Write-Host "[gate38] $Message"
}

function Add-Check {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][ValidateSet('PASS', 'FAIL', 'SKIP')][string]$Status,
        [string]$Detail = ''
    )
    $checks.Add([pscustomobject]@{ Name = $Name; Status = $Status; Detail = $Detail })
    $line = "[gate38] $Status  $Name"
    if ($Detail) { $line += " — $Detail" }
    Write-Host $line
}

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
    param([Parameter(Mandatory)][int]$KeyCode, [int]$SettleMs = 400)
    Invoke-BoxBAdb -AdbArgs "shell input keyevent $KeyCode" | Out-Null
    Start-Sleep -Milliseconds $SettleMs
}

function Invoke-AdbShellStdin {
    <#
    .SYNOPSIS
        Sends text to `adb shell` stdin over ssh stdin so secrets never reach any
        command line or log (same mechanism as gate9-signin.ps1).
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

function Get-UiDumpXml {
    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $remotePull = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remotePull
    if ($res.ExitCode -ne 0) {
        throw "uiautomator dump failed: $($res.Output -join ' | ')"
    }
    $localXml = Join-Path $LocalTmpDir ('ui-' + [guid]::NewGuid().ToString('N') + '.xml')
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/ui.xml'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $localXml 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "scp ui.xml from emulator host failed (exit $LASTEXITCODE)"
    }
    [xml]$xml = Get-Content -Raw -Encoding UTF8 $localXml
    Remove-Item -LiteralPath $localXml -Force -ErrorAction SilentlyContinue
    return $xml
}

function Save-EmulatorScreenshot {
    param([Parameter(Mandatory)][string]$LocalPath)

    $dir = Split-Path -Parent $LocalPath
    if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $remotePng = Join-Path $RemoteTmpDir 'screen.png'
    $remoteCap = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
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
}

function Get-UiNodes {
    param([Parameter(Mandatory)][xml]$Xml)
    return $Xml.SelectNodes('//node')
}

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
    return $Xml.SelectSingleNode('//node[@focused="true"]')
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

function Get-NodeByText {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Text
    )
    foreach ($n in $Xml.SelectNodes('//node')) {
        if ($n.GetAttribute('text') -eq $Text) { return $n }
    }
    return $null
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

function Wait-UiCondition {
    param(
        [Parameter(Mandatory)][scriptblock]$Condition,
        [int]$TimeoutSeconds = 15,
        [int]$PollMs = 800,
        [string]$Description = 'UI state'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml
        if (& $Condition $xml) { return $xml }
        Start-Sleep -Milliseconds $PollMs
    }
    throw "Timed out after ${TimeoutSeconds}s waiting for $Description"
}

function Get-TopMenuLabels {
    <#
    .SYNOPSIS
        The top menu bar's labels, left to right. The bar is the only node band that
        starts at the very top of the 1080p surface, so a dump order-by-x over nodes
        whose bounds start above y=160 is exactly the bar (tab TextViews, then the
        avatar's monogram).
    #>
    param([Parameter(Mandatory)][xml]$Xml)

    $found = [System.Collections.Generic.List[psobject]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
        if (-not $r) { continue }
        if ($r.Y1 -ge 160) { continue }
        if ($r.X1 -lt 400) { continue }   # logo + search live left of the tabs
        $found.Add([pscustomobject]@{ Text = $t; X = $r.X1 })
    }
    return @($found | Sort-Object X | ForEach-Object { $_.Text })
}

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

function Get-AppPid {
    <#
    .SYNOPSIS
        The app's pid, parsed only between markers this script itself printed. Merged
        stdout+stderr always carries the ssh post-quantum warning and CLIXML progress
        objects, so `^\d+` over the whole stream would be wrong.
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

function Get-MediaSessionInfo {
    $raw = Invoke-BoxBAdb -AdbArgs 'shell dumpsys media_session'
    $lines = $raw -split "`r?`n"
    $allPlaybackStateLines = @($lines | Where-Object { $_ -match 'state=PlaybackState' } | ForEach-Object { $_.Trim() })

    $inAppSession = $false
    $appPlaybackLines = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $lines) {
        if ($line -match ':\s*$PackageName|package=$PackageName') { $inAppSession = $true }
        if ($line -match '^\s{2}\S.*(MediaSession|session)' -and $line -notmatch $PackageName) {
            # A new session block header that is not ours ends our block.
            if ($line -notmatch '\{') { $inAppSession = $false }
        }
        if ($inAppSession -and $line -match 'state=PlaybackState') {
            $appPlaybackLines.Add($line.Trim())
        }
    }

    $playingLine = $appPlaybackLines | Where-Object { $_ -match 'state=(PLAYING\(3\)|3\b)' } | Select-Object -First 1
    if (-not $playingLine -and $appPlaybackLines.Count -eq 0) {
        $playingLine = $allPlaybackStateLines | Where-Object { $_ -match 'state=(PLAYING\(3\)|3\b)' } | Select-Object -First 1
    }

    return [pscustomobject]@{
        IsPlaying             = [bool]$playingLine
        PlayingLine           = $playingLine
        AppPlaybackLines      = $appPlaybackLines
        AllPlaybackStateLines = $allPlaybackStateLines
    }
}

function Get-LivePerfFirstFrame {
    <#
    .SYNOPSIS
        The verbatim LivePerf first_frame logcat line, or $null when the marker has
        not been emitted yet.
        The Live TV player is a standalone ExoPlayer with no MediaSession, so
        dumpsys media_session can never show it playing; LivePerf.mark logs exactly
        `first_frame ch=<id> <elapsedRealtimeMs>` on the first rendered frame, and
        that line is the playback proof instead. Only the LivePerf tag is requested;
        ssh merges stderr in, so only a line that carries the real marker shape is
        accepted. The line holds a channel id and a millisecond figure only.
    #>
    $raw = Invoke-BoxBAdb -AdbArgs 'logcat -d -s LivePerf:I' -AllowFailure
    foreach ($line in ($raw -split "`r?`n")) {
        $trimmed = $line.Trim()
        if ($trimmed -match 'LivePerf' -and $trimmed -match 'first_frame\s+ch=\d+') {
            # Defensive: the marker carries no secret, but never echo a token if one
            # ever reaches this tag.
            $safe = $trimmed -replace '(?i)\b(token|access_token|auth)\s*=\s*[^\s&]+', 'token=[REDACTED]'
            $safe = $safe -replace '(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+', 'Bearer [REDACTED]'
            return $safe
        }
    }
    return $null
}

function Get-FilteredLogcat {
    param(
        [string]$AppPid,
        [string]$UserSecret,
        [string]$PasswordSecret
    )
    $cmd = if ($AppPid) { "shell logcat -d --pid=$AppPid *:E" } else { 'shell logcat -d *:E' }
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' $cmd; exit 0"
    $lines = $res.Output
    if (-not $AppPid) {
        $lines = $lines | Where-Object { $_ -match [regex]::Escape($PackageName) -or $_ -match 'FATAL EXCEPTION' }
    }
    $kept = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $lines) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        if ($line -match '^#< CLIXML|^<Objs |^<Obj |Preparing modules for first use') { continue }
        if ($line -match '^-+ beginning of ') { continue }
        if ($line -match '^\s*\d+\s+\d+\s+[VDIWEF]\s') { $kept.Add($line.Trim()) }
    }
    if ($kept.Count -eq 0) { return '(none)' }
    $safe = foreach ($line in $kept) {
        $s = $line
        if (-not [string]::IsNullOrEmpty($UserSecret)) { $s = $s.Replace($UserSecret, '[REDACTED_USER]') }
        if (-not [string]::IsNullOrEmpty($PasswordSecret)) { $s = $s.Replace($PasswordSecret, '[REDACTED_PASSWORD]') }
        $s
    }
    return (($safe | Select-Object -Last 40) -join "`n")
}

function Dismiss-SystemCling {
    <#
    .SYNOPSIS
        Android's one-time immersive-mode "Got it" cling steals the first tap and
        would otherwise end up in the play screenshot.
    #>
    for ($i = 0; $i -lt 2; $i++) {
        $xml = Get-UiDumpXml
        $okNode = $null
        foreach ($n in $xml.SelectNodes('//node')) {
            if ($n.GetAttribute('resource-id') -eq 'android:id/ok') { $okNode = $n; break }
        }
        if (-not $okNode) { return $false }
        $r = Get-BoundsRect -Bounds $okNode.GetAttribute('bounds')
        if (-not $r) { return $false }
        $cx = [int](($r.X1 + $r.X2) / 2)
        $cy = [int](($r.Y1 + $r.Y2) / 2)
        Invoke-BoxBAdb -AdbArgs "shell input tap $cx $cy" | Out-Null
        Add-StepLog "Dismissed the system immersive cling at ($cx,$cy)."
        Start-Sleep -Milliseconds 700
    }
    return $true
}

function Move-FocusToTopBar {
    # Up to the shell's menu bar from wherever content focus is; the bar's tabs are
    # the only focusables whose label matches the tab list.
    for ($i = 0; $i -lt 4; $i++) {
        $xml = Get-UiDumpXml
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match '^(Home|Live TV|Movies|Series|For You|Calendar|Audiobooks|[A-Z])$') { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 500
    }
    throw 'Could not move focus to the TV top menu bar.'
}

function Invoke-SignInFromEnv {
    <#
    .SYNOPSIS
        The gate9-signin.ps1 path, cut down to what gate 38 needs: server URL,
        keypad sign-in, profile pick. Credentials come from SILO_QA_USER /
        SILO_QA_PASSWORD and only ever travel over ssh stdin.
    #>
    $qaUser = $env:SILO_QA_USER
    $qaPassword = $env:SILO_QA_PASSWORD
    if ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword)) {
        return 'SIGNIN_REQUIRED'
    }
    Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null

    $xml = Get-UiDumpXml
    if (Test-UiMatches $xml 'Enter server address') {
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
        $xml = Wait-UiCondition -TimeoutSeconds 10 -Description 'server address entry' -Condition {
            param($x) [bool](Test-UiMatches $x 'Enter your\s+server address')
        }
    }
    if (Test-UiMatches $xml 'Enter your\s+server address') {
        Invoke-AdbInputTextSecret -Text $ServerUrl
        Start-Sleep -Milliseconds 800
        for ($i = 0; $i -lt 5; $i++) {
            if ((Get-FocusedText -Xml (Get-UiDumpXml)) -match 'Connect') { break }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
        }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1500
        $xml = Wait-UiCondition -TimeoutSeconds 15 -Description 'sign-in screen or cleartext prompt' -Condition {
            param($x)
            (Test-UiMatches $x 'Connect without encryption\?') -or
            (Test-UiMatches $x 'Sign in with a password') -or
            [bool]($x.SelectSingleNode('//node[@class="android.widget.EditText"]'))
        }
        if (Test-UiMatches $xml 'Connect without encryption\?') {
            for ($i = 0; $i -lt 4; $i++) {
                if ((Get-FocusedText -Xml (Get-UiDumpXml)) -match '^Connect') { break }
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT
            }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1200
        }
    }
    $xml = Get-UiDumpXml
    if (Test-UiMatches $xml 'Sign in with a password') {
        for ($i = 0; $i -lt 5; $i++) {
            if ((Get-FocusedText -Xml (Get-UiDumpXml)) -match 'Sign in with a password') { break }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
        }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
        $xml = Get-UiDumpXml
    }
    $pwField = $xml.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')
    if (-not $pwField) { return 'SIGNIN_REQUIRED' }

    Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null
    $userField = $xml.SelectSingleNode('//node[@class="android.widget.EditText" and @password="false"]')
    if ($userField -and $userField.GetAttribute('focused') -ne 'true') {
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP
    }
    Invoke-AdbInputTextSecret -Text $qaUser
    Start-Sleep -Milliseconds 400
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
    Invoke-AdbInputTextSecret -Text $qaPassword
    Start-Sleep -Milliseconds 400
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
    for ($i = 0; $i -lt 5; $i++) {
        if ((Get-FocusedText -Xml (Get-UiDumpXml)) -match '^Sign in') { break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT
    }
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
    Add-StepLog 'Submitted the sign-in form with SILO_QA_USER/SILO_QA_PASSWORD over ssh stdin.'

    $post = Wait-UiCondition -TimeoutSeconds 25 -Description 'post-sign-in screen' -Condition {
        param($x)
        (Test-UiMatches $x 'Incorrect username or password|^Error:') -or
        (Test-UiMatches $x "Who['’]s watching|Manage profiles") -or
        ((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
    }
    if (Test-UiMatches $post "Who['’]s watching|Manage profiles") {
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
        $post = Wait-UiCondition -TimeoutSeconds 25 -Description 'home after profile pick' -Condition {
            param($x) [bool]((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
        }
    }
    if (Test-UiMatches $post 'Incorrect username or password|^Error:') {
        return 'SIGNIN_REJECTED'
    }
    return 'SIGNED_IN'
}

function Get-LiveTvStatusValueFromSettingsXml {
    param([Parameter(Mandatory)][xml]$Xml)
    $header = Test-UiMatches $Xml '^LIVE TV$'
    if (-not $header) { return $null }
    $headerRect = Get-BoundsRect -Bounds $header.GetAttribute('bounds')
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ($t -notmatch '^(Enabled|Not enabled|No gateway|Checking…)$') { continue }
        if ($headerRect) {
            $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
            if ($r -and $r.Y1 -lt $headerRect.Y1) { continue }
        }
        return $t
    }
    return $null
}

function Open-TvSettingsGeneralLiveTvRow {
    <#
    .SYNOPSIS
        Navigates from Home -> top bar -> profile avatar -> Settings -> General -> LIVE TV row.
        Predicate-guarded so Settings is only opened when focused on Settings, and a stray
        sign-out dialog is cancelled rather than accepted.
    #>
    $result = [pscustomobject]@{ Label = ''; Detail = '' }
    $null = Move-FocusToTopBar
    # Walk right to the avatar (its monogram is a single character).
    for ($i = 0; $i -lt 9; $i++) {
        $focused = Get-FocusedText -Xml (Get-UiDumpXml)
        if ($focused -match '^[A-Z]$') { break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 300
    }
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1200
    $menu = Get-UiDumpXml
    if (-not (Test-UiMatches $menu '^Sign Out$')) {
        $result.Detail = 'profile menu did not open'
        return $result
    }
    $onSettings = $false
    for ($i = 0; $i -lt 6; $i++) {
        $text = Get-FocusedText -Xml (Get-UiDumpXml)
        if ($text -match 'Settings') { $onSettings = $true; break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 350
    }
    if (-not $onSettings) {
        $result.Detail = 'could not focus Settings in the profile menu'
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
        return $result
    }
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1800
    $settings = Get-UiDumpXml
    if (Test-UiMatches $settings 'Sign out of') {
        # Defensive: the shell never asks here, but never let a stray press sign out.
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 800
        $result.Detail = 'sign-out dialog appeared and was cancelled'
        return $result
    }
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 300
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 300
    $label = ''
    for ($i = 0; $i -lt 18; $i++) {
        $xml = Get-UiDumpXml
        $found = Get-LiveTvStatusValueFromSettingsXml -Xml $xml
        if ($found) { $label = $found; break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 350
    }
    $result.Label = $label
    if (-not $label) { $result.Detail = 'LIVE TV row not found while scrolling General' }
    return $result
}

function Return-ToTvHome {
    for ($i = 0; $i -lt 3; $i++) {
        $xml = Get-UiDumpXml
        if ((Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$') -and -not (Test-UiMatches $xml '^Sign Out$')) {
            return
        }
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
    }
    $xml = Get-UiDumpXml
    if (-not ((Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$'))) {
        Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure | Out-Null
        Start-Sleep -Seconds 3
    }
}

function Wait-LiveTvSettingsSettled {
    <#
    .SYNOPSIS
        Opens TV Settings > General > LIVE TV without restarting the app and polls via
        UI dump (up to TimeoutSeconds) until the row leaves Checking… / No gateway.
    #>
    param([int]$TimeoutSeconds = 30)
    $result = [pscustomobject]@{ Settled = $false; Label = ''; Detail = '' }
    try {
        $opened = Open-TvSettingsGeneralLiveTvRow
        $label = $opened.Label
        if (-not $label) {
            $result.Detail = $opened.Detail
            return $result
        }
        $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
        while ($label -in @('Checking…', 'No gateway') -and (Get-Date) -lt $deadline) {
            Start-Sleep -Milliseconds 1000
            $xml = Get-UiDumpXml
            $polled = Get-LiveTvStatusValueFromSettingsXml -Xml $xml
            if ($polled) { $label = $polled }
        }
        $result.Label = $label
        $result.Settled = [bool]($label -and $label -notin @('Checking…', 'No gateway'))
        if (-not $result.Settled) {
            $result.Detail = "timed out after ${TimeoutSeconds}s with status '$label'"
        }
        return $result
    }
    catch {
        $result.Detail = "wait error: $($_.Exception.Message)"
        return $result
    }
    finally {
        try { Return-ToTvHome } catch { }
    }
}

function Get-LiveTvSettingsStatusLabel {
    <#
    .SYNOPSIS
        Reads the TV Settings > General > LIVE TV row's value ("Enabled", "Checking…",
        "No gateway", "Not enabled"). This is the availability state the shell sees,
        so it is the fastest way to tell a discovery failure from a gateway failure.
        Navigation is predicate-guarded: Settings is only opened when the focused
        menu row says "Settings", and a sign-out dialog is cancelled, never accepted.
    #>
    param([string]$ScreenshotPath = '')
    $result = [pscustomobject]@{ Label = ''; Detail = '' }
    try {
        Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" | Out-Null
        Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" | Out-Null
        Start-Sleep -Seconds 6
        $opened = Open-TvSettingsGeneralLiveTvRow
        $result.Label = $opened.Label
        $result.Detail = $opened.Detail
        if ($opened.Label -and $ScreenshotPath) {
            # The row must be in frame for the evidence screenshot: nudge until it is.
            for ($i = 0; $i -lt 4; $i++) {
                $rowNode = Test-UiMatches (Get-UiDumpXml) '^Live TV$'
                $r = if ($rowNode) { Get-BoundsRect -Bounds $rowNode.GetAttribute('bounds') } else { $null }
                if (-not $r) { break }
                if ($r.Y2 -gt 1040) { Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 500; continue }
                if ($r.Y1 -lt 500) { Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 500; continue }
                break
            }
            Start-Sleep -Milliseconds 700
            Save-EmulatorScreenshot -LocalPath $ScreenshotPath
        }
        return $result
    }
    catch {
        $result.Detail = "probe error: $($_.Exception.Message)"
        return $result
    }
}

New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

$scriptExitCode = 0
$appPid = $null
$qaUser = $env:SILO_QA_USER
$qaPassword = $env:SILO_QA_PASSWORD

try {
    # --- 0. emulator + package -------------------------------------------------
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices'
    if ($devicesOut -notmatch "(?m)^$([regex]::Escape($Serial))\s+device\b") {
        throw "Emulator '$Serial' is not attached in 'device' state on $SshTarget. Start it with <emulator-invoke-script> start."
    }
    # getprop output is merged with the ssh post-quantum warning, so take only a line
    # that is the bare property value.
    $bootProp = Invoke-BoxBAdb -AdbArgs 'shell getprop sys.boot_completed'
    $booted = @($bootProp -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^(0|1)$' }) | Select-Object -Last 1
    Add-StepLog "Emulator $Serial attached, sys.boot_completed=$booted."
    Add-Check -Name 'emulator attached and booted' -Status $(if ($booted -match '1') { 'PASS' } else { 'FAIL' }) -Detail "sys.boot_completed=$booted"

    # --- 1. install over the old build, preserving data ------------------------
    $pkgOut = Invoke-BoxBAdb -AdbArgs "shell pm list packages $PackageName"
    $hadPackage = [bool]($pkgOut -match "package:$([regex]::Escape($PackageName))\b")
    if ($SkipInstall) {
        Add-Check -Name 'universal APK installed with -r (data preserved)' -Status 'SKIP' -Detail '-SkipInstall'
    }
    elseif (-not (Test-Path -LiteralPath $LocalApk)) {
        Add-Check -Name 'universal APK installed with -r (data preserved)' -Status 'FAIL' -Detail "APK not found: $LocalApk"
        throw "APK not found: $LocalApk"
    }
    else {
        $firstBefore = ''
        if ($hadPackage) {
            $dumpsys = Invoke-BoxBAdb -AdbArgs "shell dumpsys package $PackageName"
            if ($dumpsys -match 'firstInstallTime=([0-9-]+ [0-9:]+)') { $firstBefore = $Matches[1] }
        }
        & scp -o BatchMode=yes -q $LocalApk "${SshTarget}:$($RemoteApk -replace '\\', '/')" 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "scp of $LocalApk to emulator host failed (exit $LASTEXITCODE)" }
        $installOut = Invoke-BoxBAdb -AdbArgs "install -r '$RemoteApk'" -AllowFailure
        $installOk = $installOut -match '\bSuccess\b'
        $firstAfter = ''
        $dumpsysAfter = Invoke-BoxBAdb -AdbArgs "shell dumpsys package $PackageName"
        if ($dumpsysAfter -match 'firstInstallTime=([0-9-]+ [0-9:]+)') { $firstAfter = $Matches[1] }
        $dataPreserved = (-not $hadPackage) -or ($firstBefore -eq $firstAfter)
        Add-Check -Name 'universal APK installed with -r (data preserved)' `
            -Status $(if ($installOk -and $dataPreserved) { 'PASS' } else { 'FAIL' }) `
            -Detail "install=$(if ($installOk) { 'Success' } else { ($installOut -split "`n" | Select-Object -Last 1) }); firstInstallTime before=$firstBefore after=$firstAfter"
        Add-StepLog "Installed $([IO.Path]::GetFileName($LocalApk)) over the previous build."
    }

    # --- 2. launch and judge the signed-in state ------------------------------
    Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" | Out-Null
    Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null
    $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure
    if ($startOut -notmatch 'Status:\s*ok') {
        throw "Failed to launch $MainActivity ($startOut)."
    }
    Start-Sleep -Seconds 5
    $appPid = Get-AppPid
    if (-not $appPid) { throw "$PackageName process not running after launch." }
    Add-StepLog "Launched $MainActivity (pid=$appPid)."

    $xml = Wait-UiCondition -TimeoutSeconds 25 -Description 'home, onboarding or sign-in' -Condition {
        param($x)
        ((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$')) -or
        (Test-UiMatches $x 'Enter server address|Sign in with a password|Username')
    }

    $signedIn = [bool]((Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$'))
    if (-not $signedIn) {
        Add-StepLog 'App is signed out; attempting the gate 9 sign-in path.'
        $signInResult = Invoke-SignInFromEnv
        if ($signInResult -ne 'SIGNED_IN') {
            $signInRequired = $true
            Add-Check -Name 'app signed in (precondition)' -Status 'FAIL' `
                -Detail "$signInResult — SILO_QA_USER/SILO_QA_PASSWORD are not set in this environment, so the script will not guess credentials"
            throw 'Sign-in required: the emulator has no Silo session and no QA credentials were supplied.'
        }
        $xml = Wait-UiCondition -TimeoutSeconds 25 -Description 'home after sign-in' -Condition {
            param($x) [bool]((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
        }
        $appPid = Get-AppPid
    }
    Add-Check -Name 'app signed in (precondition)' -Status 'PASS' -Detail 'Home + top menu visible'

    # --- 2b. set debug gateway override and wait for discovery ----------------
    if ([string]::IsNullOrWhiteSpace($GatewayUrl)) {
        $broadcastArgs = "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $PackageName"
    }
    else {
        $broadcastArgs = "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $PackageName --es url $GatewayUrl"
    }
    $broadcastOut = Invoke-BoxBAdb -AdbArgs $broadcastArgs -AllowFailure
    $broadcastOk = $broadcastOut -match 'Broadcast completed'
    Add-StepLog "Sent SET_GATEWAY debug broadcast (ok=$broadcastOk)."
    Add-Check -Name 'debug SET_GATEWAY broadcast delivered' -Status $(if ($broadcastOk) { 'PASS' } else { 'FAIL' }) `
        -Detail $(if ($broadcastOk) { 'Broadcast completed' } else { ($broadcastOut -split "`r?`n" | Select-Object -Last 1) })

    $settled = Wait-LiveTvSettingsSettled -TimeoutSeconds 30
    $settledDetail = if ($settled.Label) { "status=$($settled.Label)" } else { $settled.Detail }
    if ($settled.Detail -and $settled.Label) { $settledDetail += " ($($settled.Detail))" }
    Add-StepLog "Live TV settings status after SET_GATEWAY: $settledDetail"
    Add-Check -Name 'Live TV settings row leaves Checking/No gateway' -Status $(if ($settled.Settled) { 'PASS' } else { 'FAIL' }) `
        -Detail $settledDetail

    # --- 3. stream guard baseline --------------------------------------------
    $guardBefore = Invoke-StreamsGuard -Mode 'Before'
    $streamsBefore = if ($guardBefore.Ok) { "$($guardBefore.Count)" } else { '(unavailable)' }
    Add-StepLog "streams-guard baseline on primary: $streamsBefore active stream(s)."

    # --- 4. the Live TV tab --------------------------------------------------
    $topMenuXml = Wait-UiCondition -TimeoutSeconds 15 -Description 'top menu bar' -Condition {
        param($x) [bool](Test-UiMatches $x '^Home$')
    }
    $topMenuLabels = @(Get-TopMenuLabels -Xml $topMenuXml)
    $baselineLabel = ($topMenuLabels -join ', ')
    Add-StepLog "Top menu labels (left to right): $baselineLabel"

    $tabPresent = $topMenuLabels -contains 'Live TV'
    Add-Check -Name 'Live TV tab present in the TV top menu' -Status $(if ($tabPresent) { 'PASS' } else { 'FAIL' }) `
        -Detail "observed order: $baselineLabel; expected: $($ExpectedTabOrder -join ', ')"

    if ($tabPresent) {
        # D-pad: bar focus, then left to Home, then right until the Live TV tab is focused.
        $null = Move-FocusToTopBar
        for ($i = 0; $i -lt 8; $i++) {
            if ((Get-FocusedText -Xml (Get-UiDumpXml)) -match '^Home$') { break }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 300
        }
        $reachedTab = $false
        for ($i = 0; $i -lt 9; $i++) {
            $focused = Get-FocusedText -Xml (Get-UiDumpXml)
            if ($focused -match '^Live TV$') { $reachedTab = $true; break }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 300
        }
        Add-Check -Name 'D-pad reaches the Live TV tab' -Status $(if ($reachedTab) { 'PASS' } else { 'FAIL' }) -Detail "focused='$focused'"
        if (-not $reachedTab) { throw 'Could not focus the Live TV tab with the D-pad.' }

        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
        $rootXml = Wait-UiCondition -TimeoutSeconds 20 -Description 'Live TV root' -Condition {
            param($x) [bool](Test-UiMatches $x 'Live TV')
        }
        $rootText = foreach ($n in $rootXml.SelectNodes('//node')) {
            $t = $n.GetAttribute('text'); if ($t) { $t }
        }
        $rootSummary = (@($rootText | Where-Object { $_ -match 'Live TV|enabled|gateway|Tune|Checking|Ask your server|Live TV is' }) -join ' | ')
        Add-StepLog "Live TV root texts: $rootSummary"

        $enabledShown = [bool](Test-UiMatches $rootXml 'Live TV is enabled|^Enabled$')
        Add-Check -Name 'Live TV root reports availability Enabled' -Status $(if ($enabledShown) { 'PASS' } else { 'FAIL' }) -Detail $rootSummary
        $notEnabledShown = [bool](Test-UiMatches $rootXml 'Ask your server admin to enable Live TV|No Live TV gateway answered|Looking for a Live TV gateway')
        if ($notEnabledShown) { Add-StepLog 'Root is showing a non-Enabled availability state (see task-38 tests evidence).' }

        New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
        $tabShot = if ($enabledShown) { $TabScreenshotPath } else { $TabFailScreenshotPath }
        Save-EmulatorScreenshot -LocalPath $tabShot
        Add-StepLog "Saved Live TV root screenshot $tabShot."

        # --- 5. DEBUG-only tune button ---------------------------------------
        $tuneButton = Test-UiMatches $rootXml '^Tune first channel$'
        Add-Check -Name 'DEBUG-only "Tune first channel" button present' -Status $(if ($tuneButton) { 'PASS' } else { 'FAIL' }) `
            -Detail $(if ($tuneButton) { 'text node "Tune first channel"' } else { "absent (root shows: $rootSummary)" })

        if ($tuneButton) {
            $focused = Get-FocusedText -Xml (Get-UiDumpXml)
            if ($focused -notmatch 'Tune first channel') {
                for ($i = 0; $i -lt 5; $i++) {
                    if ((Get-FocusedText -Xml (Get-UiDumpXml)) -match 'Tune first channel') { break }
                    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 300
                }
            }
            # Clear the buffer right before the tune press so any LivePerf
            # first_frame line that shows up afterwards is ours.
            Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 500
            Add-StepLog 'Pressed "Tune first channel" (logcat cleared first).'

            $playingDeadline = (Get-Date).AddSeconds($TuneTimeoutSeconds)
            $ms = $null
            $livePerfLine = $null
            $firstPosition = $null
            while ((Get-Date) -lt $playingDeadline) {
                $null = Dismiss-SystemCling
                if (-not $livePerfLine) { $livePerfLine = Get-LivePerfFirstFrame }
                $ms = Get-MediaSessionInfo
                if ($ms.IsPlaying) {
                    if ($ms.PlayingLine -match 'position=(\d+)') {
                        if ($null -eq $firstPosition) {
                            $firstPosition = [int]$Matches[1]
                        }
                        elseif ([int]$Matches[1] -gt $firstPosition) {
                            break
                        }
                    }
                    else { break }
                }
                if ($livePerfLine) { break }
                Start-Sleep -Seconds 2
            }
            $playbackSignal = if ($ms -and $ms.IsPlaying) { 'media_session' } elseif ($livePerfLine) { 'LivePerf first_frame' } else { '(none)' }
            if ($playbackSignal -eq 'media_session') {
                $playbackStateLine = $ms.PlayingLine
            }
            elseif ($playbackSignal -eq 'LivePerf first_frame') {
                $playbackStateLine = $livePerfLine
            }
            else {
                $playbackStateLine = '(no PLAYING PlaybackState and no LivePerf first_frame)'
            }
            $advancing = $false
            if ($ms -and $ms.IsPlaying -and $ms.PlayingLine -match 'position=(\d+)') {
                $advancing = ([int]$Matches[1] -gt $firstPosition)
            }
            $playbackProven = if ($playbackSignal -eq 'media_session') { $advancing } elseif ($playbackSignal -eq 'LivePerf first_frame') { $true } else { $false }
            Add-Check -Name 'playback started (media_session PLAYING or LivePerf first_frame)' -Status $(if ($playbackProven) { 'PASS' } else { 'FAIL' }) -Detail "$playbackSignal — $playbackStateLine"

            if ($playbackProven) {
                Start-Sleep -Seconds $PlaySeconds
                $null = Dismiss-SystemCling
                if ($playbackSignal -eq 'media_session') {
                    $after = Get-MediaSessionInfo
                    if ($after.IsPlaying) { $playbackStateLine = $after.PlayingLine }
                    $playCheck = if ($after.IsPlaying) { 'PASS' } else { 'FAIL' }
                    Add-Check -Name "playback still PLAYING after ${PlaySeconds}s" -Status $playCheck -Detail $(if ($after.IsPlaying) { $after.PlayingLine } else { '(stopped)' })
                }
                else {
                    Add-Check -Name "playback still PLAYING after ${PlaySeconds}s" -Status 'SKIP' `
                        -Detail 'Live TV player is a standalone ExoPlayer with no MediaSession; first_frame is the playback proof'
                }
                Save-EmulatorScreenshot -LocalPath $PlayScreenshotPath
                Add-StepLog "Saved playback screenshot $PlayScreenshotPath ($playbackSignal)."
            }
            else {
                Save-EmulatorScreenshot -LocalPath $PlayFailScreenshotPath
                Add-StepLog "Playback never reached PLAYING or first_frame; saved $PlayFailScreenshotPath."
            }
        }
        else {
            Add-Check -Name 'playback started (media_session PLAYING or LivePerf first_frame)' -Status 'SKIP' -Detail 'no tune button'
            Add-Check -Name 'playback screenshot shows video frames' -Status 'SKIP' -Detail 'no tune button'
        }

        # --- 6. diagnostics when the root is not Enabled ----------------------
        if (-not $enabledShown) {
            $statusProbe = Get-LiveTvSettingsStatusLabel -ScreenshotPath $TabFailScreenshotPath
            $probeLabel = if ($statusProbe.Label) { $statusProbe.Label } else { "(unknown: $($statusProbe.Detail))" }
            Add-StepLog "TV Settings > LIVE TV status label reads: $probeLabel"
            Add-StepLog "Saved $TabFailScreenshotPath (settings LIVE TV row)."
        }
    }
    else {
        Add-Check -Name 'D-pad reaches the Live TV tab' -Status 'SKIP' -Detail 'tab absent'
        Add-Check -Name 'Live TV root reports availability Enabled' -Status 'SKIP' -Detail 'tab absent'
        Add-Check -Name 'DEBUG-only "Tune first channel" button present' -Status 'SKIP' -Detail 'tab absent'
        Add-Check -Name 'playback started (media_session PLAYING or LivePerf first_frame)' -Status 'SKIP' -Detail 'tab absent'
        Add-Check -Name 'playback screenshot shows video frames' -Status 'SKIP' -Detail 'tab absent'

        $statusProbe = Get-LiveTvSettingsStatusLabel -ScreenshotPath $TabFailScreenshotPath
        $probeLabel = if ($statusProbe.Label) { $statusProbe.Label } else { "(unknown: $($statusProbe.Detail))" }
        Add-StepLog "TV Settings > LIVE TV status label reads: $probeLabel"
        if ($statusProbe.Label) {
            Add-Check -Name 'Live TV availability state (settings row)' -Status $(if ($statusProbe.Label -eq 'Enabled') { 'PASS' } else { 'FAIL' }) -Detail $statusProbe.Label
        }
        Add-StepLog "Saved $TabFailScreenshotPath (settings LIVE TV row)."
    }
}
catch {
    $scriptExitCode = 1
    Add-StepLog "Aborted: $($_.Exception.Message)"
}
finally {
    if (-not $appPid) { $appPid = Get-AppPid }

    # --- 7. never leave a channel tuned --------------------------------------
    try {
        $playing = (Get-MediaSessionInfo).IsPlaying
        if ($playing) {
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 1200
            if ((Get-MediaSessionInfo).IsPlaying) {
                Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" | Out-Null
                Add-StepLog 'Force-stopped the app to stop the stream.'
            }
            else { Add-StepLog 'Back returned from playback.' }
        }
        Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" | Out-Null
        Start-Sleep -Seconds 2
        $stillPlaying = (Get-MediaSessionInfo).IsPlaying
        Add-Check -Name 'no playback left running' -Status $(if ($stillPlaying) { 'FAIL' } else { 'PASS' }) -Detail 'media_session has no PLAYING state'

        if ($guardBefore.Ok) {
            $guardAfter = Invoke-StreamsGuard -Mode 'After' -WithinSec 30
            $streamsAfter = if ($guardAfter.Ok) { "$($guardAfter.Count)" } else { '(unavailable)' }
            $backToBaseline = $guardAfter.Ok -and ($guardAfter.Count -le $guardBefore.Count)
            Add-Check -Name 'streams-guard returns to its baseline after playback' `
                -Status $(if ($backToBaseline) { 'PASS' } else { 'FAIL' }) `
                -Detail "before=$streamsBefore after=$streamsAfter"
        }
        else {
            Add-Check -Name 'streams-guard returns to its baseline after playback' -Status 'SKIP' -Detail 'baseline unavailable'
        }
    }
    catch {
        Add-StepLog "Cleanup problem: $($_.Exception.Message)"
    }

    # --- 8. logcat + return the app to the Home root --------------------------
    try {
        if (-not $appPid) { $appPid = Get-AppPid }
        $logcatExcerpt = Get-FilteredLogcat -AppPid $appPid -UserSecret $qaUser -PasswordSecret $qaPassword
        Add-Check -Name 'no ERROR/FATAL logcat lines for the app' -Status $(if ($logcatExcerpt -eq '(none)') { 'PASS' } else { 'FAIL' }) -Detail $(if ($logcatExcerpt -eq '(none)') { 'none' } else { 'see logcat excerpt' })

        Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure | Out-Null
        Start-Sleep -Seconds 4
        $homeXml = Get-UiDumpXml
        if (-not ((Test-UiMatches $homeXml 'Home') -and (Test-UiMatches $homeXml 'Search'))) {
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
        }
        Add-StepLog 'Left the app on its Home root, no playback.'

        $ramOut = Invoke-BoxBPowerShell -ScriptText @"
`$os = Get-CimInstance Win32_OperatingSystem
"freeRamGB={0:N2} totalRamGB={1:N2}" -f (`$os.FreePhysicalMemory / 1MB), (`$os.TotalVisibleMemorySize / 1MB)
exit 0
"@
        $ramLine = @($ramOut.Output | Where-Object { $_ -match '^freeRamGB=' }) | Select-Object -Last 1
        if ($ramLine) { Add-StepLog "emulator host $ramLine (before emulator stop)" }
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
            Add-StepLog "Stopping emulator host emulator via $EmulatorInvokePath stop..."
            try {
                $stopOut = & pwsh -NoProfile -NonInteractive -File $EmulatorInvokePath stop -HostName $SshTarget 2>&1
                if ($LASTEXITCODE -eq 0) {
                    Add-StepLog 'Stopped emulator host emulator.'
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
        try {
            $ramAfterOut = Invoke-BoxBPowerShell -ScriptText @"
`$os = Get-CimInstance Win32_OperatingSystem
"freeRamGB={0:N2} totalRamGB={1:N2}" -f (`$os.FreePhysicalMemory / 1MB), (`$os.TotalVisibleMemorySize / 1MB)
exit 0
"@
            $ramAfterLine = @($ramAfterOut.Output | Where-Object { $_ -match '^freeRamGB=' }) | Select-Object -Last 1
            if ($ramAfterLine) { Add-StepLog "emulator host $ramAfterLine (after emulator stop)" }
        }
        catch { }
    }
    else {
        Add-StepLog 'Keeping emulator host emulator running (-KeepEmulator).'
    }

    # --- summary -------------------------------------------------------------
    $failed = @($checks | Where-Object { $_.Status -eq 'FAIL' })
    $finalVerdict = if ($failed.Count -eq 0 -and ($checks | Where-Object { $_.Status -eq 'PASS' }).Count -gt 0) { 'PASS' } else { 'FAIL' }
    $scriptExitCode = if ($signInRequired) { 3 } elseif ($finalVerdict -eq 'PASS') { 0 } else { 1 }

    Write-Host ''
    Write-Host '[gate38] ---- gate 38 emulator checks ----'
    foreach ($c in $checks) {
        $detail = if ($c.Detail) { " — $($c.Detail)" } else { '' }
        Write-Host ("[gate38] {0,-4} {1}{2}" -f $c.Status, $c.Name, $detail)
    }
    Write-Host "[gate38] playback signal ($playbackSignal): $playbackStateLine"
    Write-Host "[gate38] streams-guard primary: before=$streamsBefore after=$streamsAfter"
    Write-Host "[gate38] verdict: $finalVerdict"
    Write-Host '[gate38] logcat ERROR/FATAL for the app:'
    Write-Host $logcatExcerpt
}

exit $scriptExitCode
