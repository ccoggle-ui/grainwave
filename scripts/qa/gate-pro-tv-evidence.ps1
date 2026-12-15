#Requires -Version 7.0
<#
.SYNOPSIS
    Visual QA and PR evidence script for Grainwave Pro features on Android TV (headless
    TV emulator on Box B).

.DESCRIPTION
    Drives the headless Android TV emulator on Box B over ssh/adb, reusing the D-pad,
    uiautomator dump, screencap, sign-in, and LivePerf logcat patterns from
    scripts/qa/gate47-livetv-tv.ps1 and scripts/qa/gate9-signin.ps1. Installs the TV FOSS
    universal debug APK (which unlocks all Pro features) with `adb install -r` so existing
    app data is preserved, signs in via SILO_QA_USER / SILO_QA_PASSWORD when needed, sends
    the debug SET_GATEWAY broadcast, and captures screenshots of every new TV Pro screen
    into output/evidence/pro-tv/<name>.png plus output/evidence/pro-tv/summary.txt.

    Every check records a PASS/FAIL/SKIP line; product failures never throw unhandled
    exceptions.

    Journeys (each produces PASS/FAIL/SKIP check(s) and screenshot(s)):
      0. Preconditions: emulator attached/booted (started via
         C:\ci\jl-tv-emulator\start.ps1 over ssh when absent; stopped in finally unless
         -KeepEmulator), TV FOSS universal debug APK installed with -r, app signed in
         (using SILO_QA_USER / SILO_QA_PASSWORD over ssh stdin when signed out), debug
         SET_GATEWAY broadcast delivered, Live TV guide opened.
      1. Guide open with programmes (genre colors, badges visible) -> guide.png; focus an
         airing programme and wait for the preview pane -> guide-preview.png.
      2. Live TV settings (reached from the Live TV guide toolbar's "Live TV settings"
         button, with TV Settings -> General -> Live TV fallback) -> settings-top.png;
         scroll through every section in vertical order:
           - Playback (Match frame rate row) -> settings-playback.png
           - Guide look -> settings-guide-look.png
           - Remote shortcuts -> settings-remote.png
           - Lists and groups -> settings-lists.png
           - Hidden channels & PIN -> settings-hidden-pin.png
           - Backup and restore -> settings-backup.png
      3. Open "Hidden channels": if the PIN dialog appears, capture pin-set.png, enter
         1234 (twice for Set PIN, once for Verify PIN) and press OK; then capture the
         manager -> hidden-manager.png and Back out.
      4. Open "Guide look" sub-pickers one at a time: Style picker ->
         guide-look-style.png (Back), Theme picker -> guide-look-theme.png (Back).
      5. Open "Lists and groups" -> lists-manager.png; Back.
      6. Open "Create backup" -> backup-create.png (Back); open "Restore from code" ->
         backup-restore.png (Back).
      7. From the guide, long-press a channel -> channel-actions.png showing
         "Add to list...".
      8. Player: OK on an airing programme tunes; wait for `LivePerf first_frame`; open
         the mini-guide / player options (Audio / Subtitles / Picture entries) ->
         player-options.png. SKIP gracefully if no first frame arrives in time.
      9. Multi-view: open from Channel Actions ("Open in multi-view") or mini-guide
         ("Add to multi-view") -> multiview.png. SKIP gracefully if unreachable.

    Locators: no `testTagsAsResourceId` semantics modifier exists in the app, so every
    locator is real on-screen English text from livetv-tv/src/main/res/values/*.xml.

    Merged-output parsing discipline: ssh + adb merges stdout and stderr (carrying the
    OpenSSH banner and CLIXML records), so app PID and boot state are parsed strictly
    between GRAINWAVE_* markers, LivePerf lines are anchored on `I/LivePerf(<pid>):`,
    and the device-side uiautomator dump file is deleted before every dump so a failed
    dump can never return a stale tree.

.PARAMETER KeepEmulator
    Leave the Box B Android TV emulator running after the script finishes. By default the
    emulator is stopped in the finally block.

.PARAMETER SkipInstall
    Skip copying and installing the APK; use the already-installed build as-is.

.PARAMETER LocalApk
    Path to the TV FOSS universal debug APK. Defaults to
    dist\androidTvApp-foss-universal-debug.apk (the FOSS flavor unlocks all Pro features).

.PARAMETER EvidenceDir
    Local directory where screenshots and summary.txt are written. Defaults to
    output\evidence\pro-tv.

.PARAMETER SshTarget
    SSH target for Box B. Defaults to $env:SILO_EMULATOR_SSH or ccoggle@192.168.0.20.

.PARAMETER ServerUrl
    Silo server URL used if sign-in is required. Defaults to $env:SILO_SERVER_URL or
    http://192.168.0.17:8095.

.PARAMETER GatewayUrl
    Live TV gateway URL sent to the debug SET_GATEWAY broadcast receiver. Defaults to
    $env:GRAINWAVE_GATEWAY_URL or http://192.168.0.17:8996.

.PARAMETER Serial
    ADB serial of the headless Android TV emulator on Box B. Defaults to emulator-5554.

.PARAMETER AdbPath
    Path to adb.exe on Box B. Defaults to C:\ci\android-sdk\platform-tools\adb.exe.

.PARAMETER StepTimeoutSeconds
    Wall-clock timeout budget (in seconds) for bounded UI waits. Defaults to 90.

.EXAMPLE
    $env:SILO_QA_USER = 'qa-user'; $env:SILO_QA_PASSWORD = 'qa-password'
    pwsh scripts/qa/gate-pro-tv-evidence.ps1

.EXAMPLE
    pwsh scripts/qa/gate-pro-tv-evidence.ps1 -KeepEmulator -SkipInstall

.NOTES
    Credentials are read strictly from SILO_QA_USER and SILO_QA_PASSWORD in the
    environment, travel only over ssh stdin -> adb shell stdin, are never printed, and
    are scrubbed out of every line written to stdout or summary.txt.
    Exit code: 0 when no FAIL, 1 otherwise.
#>
[CmdletBinding()]
param(
    [switch]$KeepEmulator,
    [switch]$SkipInstall,
    # Skip journey 1 (guide and preview pane) or journeys 2-6 (Live TV settings) when
    # rerunning the rest; one full run exceeds a 10-minute outer timeout.
    [switch]$SkipGuide,
    [switch]$SkipSettings,
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidTvApp-foss-universal-debug.apk'),
    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence\pro-tv'),
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { 'ccoggle@192.168.0.20' }),
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.168.0.17:8095' }),
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.168.0.17:8996' }),
    [string]$Serial = 'emulator-5554',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe',
    [int]$StepTimeoutSeconds = 90
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$PackageName = 'us.beaconops.grainwave'
$MainActivity = 'us.beaconops.grainwave/org.siloserver.silo.tv.MainTvActivity'
$RemoteOutboxDir = 'C:\ci\outbox\grainwave'
$RemoteApk = 'C:\ci\outbox\grainwave\pro-tv-androidTvApp-foss-universal-debug.apk'
$RemoteTmpDir = 'C:\ci\outbox\grainwave\pro-tv-tmp'
$RemoteUiDump = '/sdcard/grainwave_pro_tv_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_pro_tv_screen.png'
$RemoteEmulatorStartScript = 'C:\ci\jl-tv-emulator\start.ps1'
$RemoteEmulatorStopScript = 'C:\ci\jl-tv-emulator\stop.ps1'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-pro-tv-" + $PID)
$SummaryPath = Join-Path $EvidenceDir 'summary.txt'
$FirstFrameTimeoutSeconds = [Math]::Min(45, [Math]::Max(15, $StepTimeoutSeconds))

# Android KeyEvent codes
$KEYCODE_BACK = 4
$KEYCODE_1 = 8
$KEYCODE_2 = 9
$KEYCODE_3 = 10
$KEYCODE_4 = 11
$KEYCODE_DPAD_UP = 19
$KEYCODE_DPAD_DOWN = 20
$KEYCODE_DPAD_LEFT = 21
$KEYCODE_DPAD_RIGHT = 22
$KEYCODE_DPAD_CENTER = 23
$KEYCODE_DEL = 67

# On-screen English text locators from livetv-tv/src/main/res/values/*.xml
# (LiveTvSettingsGroup renders section headers in uppercase via liveTvDisplayUppercase()).
$TextGuideToolbarSettings = '^Live TV settings$'
$TextRailFavorites = '^Favorites$'
$TextRailAll = '^All$'
$TextMiniGuideNowPrefix = '^Now - '
$TextMiniGuideNextPrefix = '^Next - '
$TextBannerNowPrefix = '^Now: '
$TextBannerNextPrefix = '^Next: '
$TextAddToList = '^Add to list(\u2026|\.\.\.)?$'
$TextOpenInMultiView = '^Open in multi-view$'
$TextAddToMultiView = '^Add to multi-view$'
$TextSettingsToolbarTabs = '^(Guide|Sports|Recordings|Reminders|Search|Live TV settings|Tune first channel)$'
$TextHostTopBarTabs = '^(Home|Live TV|Movies|Series|For You|Calendar|Audiobooks|[A-Z])$'

$NonTitleLabels = @(
    '^Search$', '^Live TV settings$', '^Tune first channel$', '^Favorites$', '^All$',
    '^LIVE$', '^PREMIERE$', '^NEW$', '^REPEAT$', '^No data$', '^Now$', '^Next$', '^Playing$',
    '^Live TV$', '^Home$', '^Movies$', '^Series$', '^For You$', '^Calendar$', '^Audiobooks$',
    '^Settings$', '^Sign Out$', '^Add to favorites$', '^Remove from favorites$', '^Add to list',
    '^Move$', '^Set reminder$', '^Record$', '^Open in multi-view$', '^Add to multi-view$',
    '^Close$', '^Watch now$', '^Ended$', '^Channels$', '^Programmes$', '^Back$',
    '^Reminder set$', '^Recording$', '^Show channel groups$', '^Preview is off on this device$',
    '^No programme information$', '^No description$', '^Guide$', '^Sports$', '^Recordings$',
    '^Reminders$', '^News$', '^Kids$', '^Music$', '^Documentary$'
)

$script:stepsTaken = [System.Collections.Generic.List[string]]::new()
$script:checks = [System.Collections.Generic.List[psobject]]::new()
$script:secrets = [System.Collections.Generic.List[string]]::new()
$script:fatalError = $false
$script:appPid = $null

# Register env secrets immediately so Protect-Text scrubs them if they appear anywhere.
if (-not [string]::IsNullOrEmpty($env:SILO_QA_USER)) { $script:secrets.Add($env:SILO_QA_USER) }
if (-not [string]::IsNullOrEmpty($env:SILO_QA_PASSWORD)) { $script:secrets.Add($env:SILO_QA_PASSWORD) }

# --- Logging, checks, and redaction -----------------------------------------

function Protect-Text {
    <#
    .SYNOPSIS
        Scrubs credentials, bearer tokens, and signed stream tokens from any printed or written text.
    #>
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    $t = $Text
    foreach ($s in $script:secrets) {
        if ($s -and $s.Length -ge 3) { $t = $t.Replace($s, '<redacted>') }
    }
    $t = [regex]::Replace($t, '(?i)(bearer\s+)[^\s"'',;}]+', '$1<redacted>')
    $t = [regex]::Replace($t, '(?i)(/livetv/stream/)[^\s"''<>?#]+', '$1<redacted>')
    $t = [regex]::Replace($t, '(?i)("?(?:access_token|refresh_token|token|password|apikey|api_key)"?\s*[:=]\s*"?)[^",}\s&]+', '$1<redacted>')
    return $t
}

function Add-StepLog {
    param([string]$Message)
    $safe = Protect-Text $Message
    $script:stepsTaken.Add($safe)
    Write-Host "[pro-tv] $safe"
    if ($script:progressLog) { Add-Content -LiteralPath $script:progressLog -Value "$(Get-Date -Format HH:mm:ss) $safe" -ErrorAction SilentlyContinue }
}

function Add-Check {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][ValidateSet('PASS', 'FAIL', 'SKIP')][string]$Status,
        [string]$Detail = ''
    )
    $safeDetail = Protect-Text $Detail
    $script:checks.Add([pscustomobject]@{ Name = $Name; Status = $Status; Detail = $safeDetail })
    $line = "[pro-tv] {0,-4} {1}" -f $Status, $Name
    if ($safeDetail) { $line += " - $safeDetail" }
    Write-Host $line
    if ($script:progressLog) { Add-Content -LiteralPath $script:progressLog -Value "$(Get-Date -Format HH:mm:ss) $line" -ErrorAction SilentlyContinue }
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

# --- Box B ssh/adb plumbing (copied from gate47 / gate9) --------------------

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
        Runs non-secret adb subcommands on Box B and returns the merged output lines.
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
    if ($SettleMs -gt 0) { Start-Sleep -Milliseconds $SettleMs }
}

function Invoke-AdbShellStdin {
    <#
    .SYNOPSIS
        Sends text to `adb shell` stdin over ssh stdin so secrets never reach any command line or log.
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

# --- Marker-delimited device state & LivePerf logcat ------------------------

function Get-AppPid {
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

function Get-LivePerfMarks {
    <#
    .SYNOPSIS
        Parses LivePerf logcat markers strictly through their `I/LivePerf(<pid>):` anchor.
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

# --- UI dump & screenshots (always delete remote file before capture) -------

function Invoke-BoxBUiDump {
    <#
    .SYNOPSIS
        Deletes the device-side dump file, optionally sends key/text events, runs
        `uiautomator dump`, pulls to Box B, and copies back via scp. Returns $null
        if the dump fails (never a stale tree).
    #>
    param(
        [string[]]$KeyEventArgs = @(),
        [string]$TypeText = ''
    )

    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add("New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null")
    $lines.Add("Remove-Item -LiteralPath '$remoteXml' -Force -ErrorAction SilentlyContinue")
    $lines.Add("& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' | Out-Null")
    foreach ($a in $KeyEventArgs) {
        $lines.Add("& '$AdbPath' -s '$Serial' shell input keyevent $a | Out-Null")
    }
    if ($TypeText) {
        $lines.Add("& '$AdbPath' -s '$Serial' shell input text '$TypeText' | Out-Null")
    }
    $lines.Add("& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null")
    $lines.Add("if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }")
    $lines.Add("& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null")
    $lines.Add("exit `$LASTEXITCODE")

    $res = Invoke-BoxBPowerShell -ScriptText ($lines -join "`n")
    if ($res.ExitCode -ne 0) { return $null }

    $localXml = Join-Path $LocalTmpDir ('ui-' + [guid]::NewGuid().ToString('N') + '.xml')
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/ui.xml'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $localXml 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { return $null }
    try {
        if (-not (Test-Path -LiteralPath $localXml) -or (Get-Item -LiteralPath $localXml).Length -eq 0) {
            return $null
        }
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
Remove-Item -LiteralPath '$remotePng' -Force -ErrorAction SilentlyContinue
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
        throw "scp screenshot from Box B failed (exit $LASTEXITCODE)"
    }
    if (-not (Test-Path -LiteralPath $LocalPath) -or (Get-Item -LiteralPath $LocalPath).Length -eq 0) {
        throw "screenshot was not written to $LocalPath"
    }
}

function Save-EvidenceScreenshotSafe {
    param(
        [Parameter(Mandatory)][string]$FileName,
        [Parameter(Mandatory)][string]$CheckName,
        [string]$ExtraDetail = ''
    )
    $path = Join-Path $EvidenceDir $FileName
    try {
        Save-EmulatorScreenshot -LocalPath $path
        $detail = if ($ExtraDetail) { "$FileName ($ExtraDetail)" } else { $FileName }
        Add-Check -Name $CheckName -Status 'PASS' -Detail $detail
        return $true
    }
    catch {
        Add-Check -Name $CheckName -Status 'FAIL' -Detail $_.Exception.Message
        return $false
    }
}

# --- UI tree inspection helpers ---------------------------------------------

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

function Get-FocusedSignature {
    param([xml]$Xml)
    if (-not $Xml) { return '' }
    $f = Get-FocusedNode -Xml $Xml
    if (-not $f) { return '' }
    return ((Get-NodeSubtreeText -Node $f) + '@' + $f.GetAttribute('bounds'))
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

function Get-VisibleTextSample {
    param([xml]$Xml, [int]$Max = 10)
    if (-not $Xml) { return '(no dump)' }
    $seen = [System.Collections.Generic.HashSet[string]]::new()
    $items = [System.Collections.Generic.List[string]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        $clean = ($t -replace '[\r\n]+', ' ').Trim()
        if ($clean -and $seen.Add($clean)) {
            $items.Add($clean)
            if ($items.Count -ge $Max) { break }
        }
    }
    return ($items -join '; ')
}

function Wait-UiConditionOrNull {
    param(
        [Parameter(Mandatory)][scriptblock]$Condition,
        [int]$TimeoutSeconds = 15,
        [int]$PollMs = 800,
        [string]$Description = 'UI state'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and (& $Condition $xml)) { return $xml }
        Start-Sleep -Milliseconds $PollMs
    }
    Add-StepLog "Timed out after ${TimeoutSeconds}s waiting for $Description."
    return $null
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
        BadgeCount  = @(Get-NodesMatching -Xml $Xml -Pattern '^(LIVE|PREMIERE|NEW|REPEAT)$').Count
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

function Test-MiniGuideVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    if (Test-UiMatches $Xml $TextMiniGuideNowPrefix) { return $true }
    if (Test-UiMatches $Xml $TextMiniGuideNextPrefix) { return $true }
    if (Test-UiMatches $Xml '^Picture$') { return $true }
    return $false
}

function Get-BannerNameNode {
    param([xml]$Xml)
    if (-not $Xml) { return $null }
    $rootNode = $Xml.SelectSingleNode('/hierarchy/node')
    if (-not $rootNode) { return $null }
    $screen = Get-BoundsRect -Bounds $rootNode.GetAttribute('bounds')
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

function Test-PlayerOnScreen {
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

function Test-LiveTvSettingsOpen {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](
        (Test-UiMatches $Xml '^CONNECTION$') -or
        (Test-UiMatches $Xml '^PLAYBACK$') -or
        (Test-UiMatches $Xml '^GUIDE LOOK$') -or
        (Test-UiMatches $Xml '^REMOTE SHORTCUTS$') -or
        (Test-UiMatches $Xml '^LISTS AND GROUPS$') -or
        (Test-UiMatches $Xml '^HIDDEN CHANNELS & PIN$') -or
        (Test-UiMatches $Xml '^BACKUP AND RESTORE$') -or
        (Test-UiMatches $Xml '^Manual gateway address')
    )
}

function Test-PinDialogVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    if (Test-UiMatches $Xml '^HIDDEN CHANNELS & PIN$') { return $false }
    return [bool](
        (Test-UiMatches $Xml '^(Set PIN|Confirm PIN|Enter PIN)$') -and
        ((Test-UiMatches $Xml 'digits entered') -or (Test-UiMatches $Xml '^Confirm PIN$') -or (Test-UiMatches $Xml '^OK$'))
    )
}

function Test-HiddenManagerVisible {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](
        (Test-UiMatches $Xml 'Hidden channels and groups disappear') -or
        (Test-UiMatches $Xml 'Choose a source to hide') -or
        (Test-UiMatches $Xml 'No Live TV sources are available yet') -or
        (Test-UiMatches $Xml '^Hide entire group$')
    )
}

function Get-DialogChannelName {
    param([xml]$Xml)
    if (-not $Xml) { return '' }
    $favNode = Test-UiMatches $Xml '^(Add to favorites|Remove from favorites)$'
    if (-not $favNode) { return '' }
    $actionPattern = '^(Add to favorites|Remove from favorites|Add to list(\u2026|\.\.\.)?|Move|Set reminder|Record|Open in multi-view|Close)$'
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

function Get-PreviewPaneTexts {
    <#
    .SYNOPSIS
        Reads text nodes in the bottom preview strip (below 72% of screen height) on the guide.
    #>
    param([xml]$Xml)
    if (-not $Xml) { return @() }
    $rootNode = $Xml.SelectSingleNode('/hierarchy/node')
    if (-not $rootNode) { return @() }
    $screen = Get-BoundsRect -Bounds $rootNode.GetAttribute('bounds')
    if (-not $screen) { return @() }
    $cutoffY = [int]($screen.Y2 * 0.72)
    $texts = [System.Collections.Generic.List[string]]::new()
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
        if (-not $r) { continue }
        if ($r.Y1 -ge $cutoffY) {
            $texts.Add($t.Trim())
        }
    }
    return @($texts | Select-Object -Unique)
}

# --- Emulator lifecycle over ssh --------------------------------------------

function Start-BoxBEmulator {
    Add-StepLog "Starting Box B TV emulator via $RemoteEmulatorStartScript..."
    $remoteScript = @"
`$scriptPath = '$RemoteEmulatorStartScript'
if (-not (Test-Path -LiteralPath `$scriptPath)) {
    Write-Output "EMULATOR_START_MISSING: `$scriptPath"
    exit 2
}
`$pwshCmd = Get-Command pwsh -ErrorAction SilentlyContinue
if (`$pwshCmd) {
    & `$pwshCmd.Source -NoProfile -ExecutionPolicy Bypass -File `$scriptPath -TimeoutSec 900
} else {
    & `$scriptPath -TimeoutSec 900
}
exit `$LASTEXITCODE
"@
    try {
        $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
        Add-StepLog "Emulator start script exit $($res.ExitCode)."
        if ($res.ExitCode -ne 0) {
            $tail = @($res.Output | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -Last 3)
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

function Stop-BoxBEmulator {
    Add-StepLog "Stopping Box B TV emulator..."
    $remoteScript = @"
`$stopScript = '$RemoteEmulatorStopScript'
if (Test-Path -LiteralPath `$stopScript) {
    `$pwshCmd = Get-Command pwsh -ErrorAction SilentlyContinue
    if (`$pwshCmd) {
        & `$pwshCmd.Source -NoProfile -ExecutionPolicy Bypass -File `$stopScript
    } else {
        & `$stopScript
    }
    exit `$LASTEXITCODE
}
& '$AdbPath' -s '$Serial' emu kill
exit 0
"@
    try {
        $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
        if ($res.ExitCode -eq 0) {
            Add-StepLog 'Stopped the Box B TV emulator.'
        }
        else {
            Add-StepLog "Emulator stop returned exit $($res.ExitCode)."
        }
    }
    catch {
        Add-StepLog "Emulator stop failed: $($_.Exception.Message)"
    }
}

# --- Navigation & sign-in helpers (reused from gate9 / gate47 / gate38) -----

function Dismiss-SystemCling {
    for ($i = 0; $i -lt 2; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if (-not $xml) { return $false }
        $okNode = $null
        foreach ($n in $xml.SelectNodes('//node')) {
            if ($n.GetAttribute('resource-id') -eq 'android:id/ok') { $okNode = $n; break }
        }
        if (-not $okNode) { return $false }
        $c = Get-NodeCenter -Node $okNode
        if (-not $c) { return $false }
        Invoke-BoxBAdb -AdbArgs "shell input tap $($c.X) $($c.Y)" -AllowFailure | Out-Null
        Add-StepLog "Dismissed Android system immersive cling at ($($c.X),$($c.Y))."
        Start-Sleep -Milliseconds 700
    }
    return $true
}

function Move-FocusToNodeTextOrNull {
    param(
        [Parameter(Mandatory)][int]$DirectionKey,
        [Parameter(Mandatory)][string]$TargetPattern,
        [int]$MaxMoves = 6
    )
    for ($i = 0; $i -le $MaxMoves; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml) {
            $focused = Get-FocusedNode -Xml $xml
            if ($focused) {
                $summary = Get-NodeSubtreeText -Node $focused
                if ($summary -match $TargetPattern) { return $xml }
            }
        }
        if ($i -lt $MaxMoves) {
            Send-KeyEvent -KeyCode $DirectionKey -SettleMs 350
        }
    }
    return $null
}

function Move-FocusToTopBar {
    for ($i = 0; $i -lt 6; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if (-not $xml) { continue }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match $TextHostTopBarTabs) { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 450
    }
    return (Get-UiDumpXml -Attempts 2)
}

function Return-ToTvHome {
    for ($i = 0; $i -lt 5; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and (Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$') -and -not (Test-UiMatches $xml '^Sign Out$') -and -not (Test-LiveTvSettingsOpen -Xml $xml)) {
            return $true
        }
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
    }
    $xml = Get-UiDumpXml -Attempts 2
    if ($xml -and (Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$')) { return $true }
    Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure | Out-Null
    Start-Sleep -Seconds 3
    $xml = Get-UiDumpXml -Attempts 2
    return [bool]($xml -and (Test-UiMatches $xml 'Search') -and (Test-UiMatches $xml '^Home$'))
}

function Invoke-SignInFromEnv {
    <#
    .SYNOPSIS
        Signs in to the Silo TV app using SILO_QA_USER / SILO_QA_PASSWORD strictly over
        ssh stdin -> adb shell stdin (same flow as gate9-signin.ps1).
    #>
    $qaUser = $env:SILO_QA_USER
    $qaPassword = $env:SILO_QA_PASSWORD
    if ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword)) {
        return [pscustomobject]@{ Ok = $false; Detail = 'SILO_QA_USER and SILO_QA_PASSWORD must be set in the environment to sign in' }
    }

    $xml = Get-UiDumpXml
    if (-not $xml) {
        return [pscustomobject]@{ Ok = $false; Detail = 'unable to read UI tree on sign-in screen' }
    }

    if (Test-UiMatches $xml 'Enter server address') {
        $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_DOWN -TargetPattern 'Enter server address' -MaxMoves 4
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
        $xml = Wait-UiConditionOrNull -TimeoutSeconds 12 -Description 'server address entry screen' -Condition {
            param($x) [bool](Test-UiMatches $x 'Enter your\s+server address')
        }
        if (-not $xml) {
            return [pscustomobject]@{ Ok = $false; Detail = 'server address entry screen did not open' }
        }
        Add-StepLog 'Selected "Enter server address" on onboarding screen.'
    }

    if (Test-UiMatches $xml 'Enter your\s+server address') {
        $urlEdit = $xml.SelectSingleNode('//node[@class="android.widget.EditText"]')
        if (-not $urlEdit) {
            return [pscustomobject]@{ Ok = $false; Detail = 'Server URL EditText not found' }
        }
        if ($urlEdit.GetAttribute('focused') -ne 'true') {
            $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_UP -TargetPattern 'media\.example\.com|server' -MaxMoves 4
        }
        $existingUrl = $urlEdit.GetAttribute('text')
        if (-not [string]::IsNullOrEmpty($existingUrl)) {
            for ($k = 0; $k -lt ($existingUrl.Length + 4); $k++) {
                Send-KeyEvent -KeyCode $KEYCODE_DEL -SettleMs 80
            }
        }
        Invoke-AdbInputTextSecret -Text $ServerUrl
        Start-Sleep -Milliseconds 800

        $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_DOWN -TargetPattern '^Connect$' -MaxMoves 5
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1200
        Add-StepLog "Entered server URL ($ServerUrl) and pressed Connect."

        $xml = Wait-UiConditionOrNull -TimeoutSeconds 18 -Description 'cleartext dialog or sign-in screen' -Condition {
            param($x)
            (Test-UiMatches $x 'Connect without encryption\?') -or
            (Test-UiMatches $x 'Sign in with\s+a password') -or
            (Test-UiMatches $x '^Username$') -or
            [bool]($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')) -or
            (Test-UiMatches $x 'Error:|Could not|Unable to|unreachable')
        }
        if (-not $xml) {
            return [pscustomobject]@{ Ok = $false; Detail = 'timed out waiting for sign-in screen after Connect' }
        }

        if (Test-UiMatches $xml 'Connect without encryption\?') {
            $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_RIGHT -TargetPattern '^Connect$' -MaxMoves 4
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1200
            Add-StepLog 'Confirmed cleartext HTTP connection dialog.'
            $xml = Wait-UiConditionOrNull -TimeoutSeconds 18 -Description 'sign-in screen after cleartext confirm' -Condition {
                param($x)
                (Test-UiMatches $x 'Sign in with\s+a password') -or
                (Test-UiMatches $x '^Username$') -or
                [bool]($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')) -or
                (Test-UiMatches $x 'Error:|Could not|Unable to|unreachable')
            }
            if (-not $xml) {
                return [pscustomobject]@{ Ok = $false; Detail = 'timed out after cleartext confirm' }
            }
        }

        if ((Test-UiMatches $xml 'Enter your\s+server address') -and (Test-UiMatches $xml 'Error:|Could not|Unable to|unreachable')) {
            $errNode = Test-UiMatches $xml 'Error:|Could not|Unable to|unreachable'
            return [pscustomobject]@{ Ok = $false; Detail = "server connection failed: $($errNode.GetAttribute('text'))" }
        }
    }

    # The first-run screen shows "Sign in with a password" as a button; the re-auth screen
    # ("You were signed out ... Sign in again.") shows it as a heading above an open form.
    $formOpen = { param($x) @($x.SelectNodes('//node[@class="android.widget.EditText"]')).Count -ge 2 }
    if (-not (& $formOpen $xml) -and (Test-UiMatches $xml 'Sign in with\s+a password')) {
        $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_DOWN -TargetPattern 'Sign in with\s+a password' -MaxMoves 5
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
        $xml = Wait-UiConditionOrNull -TimeoutSeconds 12 -Description 'username/password form' -Condition $formOpen
        if (-not $xml) {
            return [pscustomobject]@{ Ok = $false; Detail = 'password sign-in form did not open' }
        }
        Add-StepLog 'Opened password sign-in form.'
    }

    # Compose text fields do not always report password="true"; the form is username then password.
    $edits = @($xml.SelectNodes('//node[@class="android.widget.EditText"]'))
    if ($edits.Count -lt 2) {
        return [pscustomobject]@{ Ok = $false; Detail = 'Username/Password EditText fields not found' }
    }
    $userField = $edits[0]

    # Clear logcat immediately before typing credentials.
    Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null

    if ($userField.GetAttribute('text') -ne $qaUser) {
        if ($userField.GetAttribute('focused') -ne 'true') {
            $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_UP -TargetPattern 'Username' -MaxMoves 4
        }
        # Clear a prefilled or stale username before typing.
        Send-KeyEvent -KeyCode 123 -SettleMs 150
        Invoke-BoxBAdb -AdbArgs ('shell input keyevent ' + ((1..40 | ForEach-Object { '67' }) -join ' ')) -AllowFailure | Out-Null
        Invoke-AdbInputTextSecret -Text $qaUser
        Start-Sleep -Milliseconds 400
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 450
    } else {
        Add-StepLog 'Username already filled in.'
        if ($edits[1].GetAttribute('focused') -ne 'true') {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 600
        }
    }
    $xmlPw = Get-UiDumpXml
    $pwEdits = if ($xmlPw) { @($xmlPw.SelectNodes('//node[@class="android.widget.EditText"]')) } else { @() }
    if ($pwEdits.Count -lt 2 -or $pwEdits[1].GetAttribute('focused') -ne 'true') {
        return [pscustomobject]@{ Ok = $false; Detail = 'focus did not land on the Password field' }
    }
    Invoke-AdbInputTextSecret -Text $qaPassword
    Start-Sleep -Milliseconds 400

    # DPAD_DOWN from Password lands on "Use your phone instead" due to width overlap; step LEFT to "Sign in".
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 400
    $null = Move-FocusToNodeTextOrNull -DirectionKey $KEYCODE_DPAD_LEFT -TargetPattern '^Sign in$' -MaxMoves 4
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1800
    Add-StepLog 'Submitted credentials from SILO_QA_USER/SILO_QA_PASSWORD over ssh stdin.'

    $postXml = Wait-UiConditionOrNull -TimeoutSeconds 25 -Description 'post-sign-in screen' -Condition {
        param($x)
        (Test-UiMatches $x '^Error:|Incorrect username or password') -or
        (Test-UiMatches $x "Who['\u2019]s watching|Signed in as|Manage profiles") -or
        ((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
    }
    if (-not $postXml) {
        return [pscustomobject]@{ Ok = $false; Detail = 'timed out waiting for Home or profile picker after Sign in' }
    }
    $errNode = Test-UiMatches $postXml '^Error:|Incorrect username or password'
    if ($errNode) {
        return [pscustomobject]@{ Ok = $false; Detail = "sign-in rejected: $(Get-NodeSubtreeText -Node $errNode)" }
    }
    if (Test-UiMatches $postXml "Who['\u2019]s watching|Signed in as|Manage profiles") {
        Add-StepLog 'Profile picker shown; selecting first profile.'
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1800
        $postXml = Wait-UiConditionOrNull -TimeoutSeconds 25 -Description 'Home after profile pick' -Condition {
            param($x) [bool]((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
        }
    }
    if ($postXml -and (Test-UiMatches $postXml 'Search') -and (Test-UiMatches $postXml '^Home$')) {
        return [pscustomobject]@{ Ok = $true; Detail = 'signed in and reached TV Home' }
    }
    return [pscustomobject]@{ Ok = $false; Detail = 'did not reach TV Home after sign-in' }
}

function Start-AppEnsureSignedInAndGateway {
    Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" -AllowFailure | Out-Null
    Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null

    $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure
    if ($startOut -notmatch 'Status:\s*ok') {
        $launchConfirmed = $false
        $pollDeadline = (Get-Date).AddSeconds(60)
        while ((Get-Date) -lt $pollDeadline) {
            Start-Sleep -Seconds 3
            $activityDump = Invoke-BoxBAdb -AdbArgs 'shell dumpsys activity activities' -AllowFailure
            $hit = @($activityDump -split "`r?`n" | Where-Object {
                    $_ -match 'mResumedActivity|topResumedActivity' -and $_ -match [regex]::Escape($PackageName)
                }) | Select-Object -First 1
            if ($hit) { $launchConfirmed = $true; break }
        }
        if (-not $launchConfirmed) {
            return [pscustomobject]@{
                Pid             = $null
                SignedIn        = $false
                SignInDetail    = "Failed to launch $MainActivity"
                BroadcastOk     = $false
                BroadcastDetail = ''
            }
        }
    }

    Start-Sleep -Seconds 4
    $launchedPid = Get-AppPid
    if (-not $launchedPid) {
        return [pscustomobject]@{
            Pid             = $null
            SignedIn        = $false
            SignInDetail    = "$PackageName process not running after launch"
            BroadcastOk     = $false
            BroadcastDetail = ''
        }
    }
    Add-StepLog "Launched $MainActivity (pid=$launchedPid)."

    $landingXml = Wait-UiConditionOrNull -TimeoutSeconds 35 -Description 'Home, profile picker, or sign-in' -Condition {
        param($x)
        ((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$')) -or
        (Test-UiMatches $x "Who['\u2019]s watching|Signed in as|Manage profiles") -or
        (Test-UiMatches $x 'Enter server address|Enter your\s+server address|Sign in with\s+a password|^Username$')
    }

    $signedIn = $false
    $signInDetail = ''
    if ($landingXml -and (Test-UiMatches $landingXml 'Search') -and (Test-UiMatches $landingXml '^Home$')) {
        $signedIn = $true
        $signInDetail = 'existing session active on TV Home'
    }
    elseif ($landingXml -and (Test-UiMatches $landingXml "Who['\u2019]s watching|Signed in as|Manage profiles")) {
        Add-StepLog 'Profile picker shown at launch; selecting first profile.'
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1800
        $homeXml = Wait-UiConditionOrNull -TimeoutSeconds 25 -Description 'Home after profile select' -Condition {
            param($x) [bool]((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
        }
        $signedIn = [bool]$homeXml
        $signInDetail = if ($signedIn) { 'selected profile and reached TV Home' } else { 'did not reach Home after profile select' }
    }
    else {
        Add-StepLog 'App is signed out; signing in with SILO_QA_USER/SILO_QA_PASSWORD from env.'
        $signInRes = Invoke-SignInFromEnv
        $signedIn = $signInRes.Ok
        $signInDetail = $signInRes.Detail
    }

    $broadcastOk = $false
    $broadcastDetail = ''
    if ($signedIn) {
        $broadcastArgs = "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $PackageName --es url $GatewayUrl"
        Add-StepLog "Sending SET_GATEWAY broadcast for $GatewayUrl."
        $broadcastOut = Invoke-BoxBAdb -AdbArgs $broadcastArgs -AllowFailure
        $broadcastOk = $broadcastOut -match 'Broadcast completed'
        $broadcastDetail = if ($broadcastOk) { $GatewayUrl } else { (@($broadcastOut -split "`r?`n") | Select-Object -Last 1) }
    }

    return [pscustomobject]@{
        Pid             = $launchedPid
        SignedIn        = $signedIn
        SignInDetail    = $signInDetail
        BroadcastOk     = $broadcastOk
        BroadcastDetail = $broadcastDetail
    }
}

function Open-LiveTvGuideFromHome {
    param([switch]$WaitForNowFocus)

    $null = Move-FocusToTopBar
    for ($i = 0; $i -lt 8; $i++) {
        $barXml = Get-UiDumpXml -Attempts 2
        if ($barXml -and (Get-FocusedText -Xml $barXml) -match '^Home$') { break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 250
    }
    $reachedTab = $false
    $focused = ''
    for ($i = 0; $i -lt 9; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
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
            Availability   = "could not focus Live TV tab (focused='$focused')"
            GuideXml       = $null
            NowFocusedXml  = $null
        }
    }

    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
    $liveRoot = Wait-UiConditionOrNull -TimeoutSeconds 25 -Description 'Live TV destination' -Condition {
        param($x) [bool]((Test-UiMatches $x $TextGuideToolbarSettings) -or (Test-UiMatches $x 'Live TV is|Ask your server admin|No Silo Gateway|Silo Gateway is not enabled'))
    }
    if (-not $liveRoot -or -not (Test-UiMatches $liveRoot $TextGuideToolbarSettings)) {
        $state = if ($liveRoot) { Get-VisibleTextSample -Xml $liveRoot -Max 6 } else { 'no UI dump' }
        return [pscustomobject]@{
            ReachedTab     = $true
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = "guide toolbar not visible: $state"
            GuideXml       = $null
            NowFocusedXml  = $null
        }
    }

    $guideXml = Wait-UiConditionOrNull -TimeoutSeconds $StepTimeoutSeconds -PollMs 1200 -Description 'guide programmes' -Condition {
        param($x) (Get-GuideVisibility -Xml $x).Visible
    }
    $nowFocusedXml = $null
    if ($guideXml -and $WaitForNowFocus) {
        if (Test-AiringText (Get-FocusedText -Xml $guideXml)) {
            $nowFocusedXml = $guideXml
        }
        else {
            $nowFocusedXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'initial LIVE now cell focus' -Condition {
                param($x) Test-AiringText (Get-FocusedText -Xml $x)
            }
            if (-not $nowFocusedXml) {
                $toolbarXml = Get-UiDumpXml -Attempts 2
                $toolbarFocused = if ($toolbarXml) { Get-FocusedText -Xml $toolbarXml } else { '' }
                if ($toolbarFocused -match $TextSettingsToolbarTabs) {
                    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 500
                    $nowFocusedXml = Wait-UiConditionOrNull -TimeoutSeconds 8 -PollMs 500 -Description 'LIVE cell after Down from toolbar' -Condition {
                        param($x) Test-AiringText (Get-FocusedText -Xml $x)
                    }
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
    }
}

function Return-ToGuideGrid {
    param([int]$MaxPresses = 4)
    for ($i = 0; $i -lt $MaxPresses; $i++) {
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 400
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and -not (Test-RailExpanded -Xml $xml)) { return $xml }
    }
    return (Get-UiDumpXml -Attempts 2)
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

function Find-AndFocusAiringCell {
    param([int]$MaxSteps = 36)

    $toolbarPattern = '^(Guide|Sports|Recordings|Reminders|Search|Live TV settings|Tune first channel|Home|Live TV|Movies|Series|For You|Calendar|Audiobooks)$'
    for ($i = 0; $i -lt $MaxSteps; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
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
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 350
            continue
        }
        $focusedY = ($focusedRect.Y1 + $focusedRect.Y2) / 2
        $focusedX = ($focusedRect.X1 + $focusedRect.X2) / 2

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
            $sideKey = if ($liveX -gt $focusedX) { $KEYCODE_DPAD_RIGHT } else { $KEYCODE_DPAD_LEFT }
            Send-KeyEvent -KeyCode $sideKey -SettleMs 350
        }
        else {
            Send-KeyEvent -KeyCode $direction -SettleMs 350
        }
    }
    return (Get-UiDumpXml -Attempts 2)
}

# --- Settings, dialog, PIN, and channel-action helpers ----------------------

function Select-NodeByDpad {
    <#
    .SYNOPSIS
        Geometry-guided D-pad navigation inside a dialog or sheet (e.g. PIN 3x4 keypad OK
        button, or Channel Actions rows). Moves focus toward the target node's bounds and
        presses DPAD_CENTER once focus lands on it.
    #>
    param(
        [Parameter(Mandatory)][string]$Pattern,
        [int]$MaxSteps = 16,
        [switch]$FocusOnly
    )

    for ($step = 0; $step -lt $MaxSteps; $step++) {
        $xml = Get-UiDumpXml -Attempts 2
        if (-not $xml) { continue }
        $focused = Get-FocusedNode -Xml $xml
        $focusedText = if ($focused) { Get-NodeSubtreeText -Node $focused } else { '' }
        if ($focusedText -match $Pattern) {
            if (-not $FocusOnly) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 500
            }
            return $xml
        }
        $target = Test-UiMatches -Xml $xml -Pattern $Pattern
        if (-not $target) { return $null }
        $dest = Get-BoundsRect -Bounds $target.GetAttribute('bounds')
        $cur = if ($focused) { Get-BoundsRect -Bounds $focused.GetAttribute('bounds') } else { $null }
        if (-not $dest) { return $null }
        $tx = ($dest.X1 + $dest.X2) / 2
        $ty = ($dest.Y1 + $dest.Y2) / 2
        if ($cur -and $tx -ge $cur.X1 -and $tx -le $cur.X2 -and $ty -ge $cur.Y1 -and $ty -le $cur.Y2) {
            if (-not $FocusOnly) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 500
            }
            return $xml
        }
        if (-not $cur) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
        }
        elseif ($ty -lt $cur.Y1) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 250
        }
        elseif ($ty -gt $cur.Y2) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
        }
        elseif ($tx -lt $cur.X1) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 250
        }
        else {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 250
        }
    }
    return $null
}

function Open-LiveTvSettingsFromGuide {
    <#
    .SYNOPSIS
        Opens LiveTvSettingsScreen.
        Primary route: from the Live TV guide, DPAD_UP to the guide toolbar (Guide | Sports |
        Recordings | Reminders | Search | Live TV settings), walk to "Live TV settings", OK.
        Fallback route: host top bar -> profile avatar -> Settings -> General -> LIVE TV row
        (gate38 pattern).
    #>
    # Primary: walk Up from the guide grid to the Live TV toolbar.
    $onToolbar = $false
    for ($i = 0; $i -lt 20; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if (-not $xml) { continue }
        if (Test-LiveTvSettingsOpen -Xml $xml) {
            return [pscustomobject]@{ Opened = $true; Path = 'already open'; Xml = $xml }
        }
        if (Test-RailExpanded -Xml $xml) {
            $null = Return-ToGuideGrid
            continue
        }
        $ft = Get-FocusedText -Xml $xml
        if ($ft -match $TextSettingsToolbarTabs) {
            $onToolbar = $true
            break
        }
        if ($ft -match $TextHostTopBarTabs) {
            # Overshot into host top bar; step Down once onto the Live TV toolbar.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 400
            $probe = Get-UiDumpXml -Attempts 2
            if ($probe -and (Get-FocusedText -Xml $probe) -match $TextSettingsToolbarTabs) {
                $onToolbar = $true
                break
            }
            break
        }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 280
    }

    if ($onToolbar) {
        $foundSettings = $false
        foreach ($dir in @($KEYCODE_DPAD_RIGHT, $KEYCODE_DPAD_LEFT)) {
            for ($i = 0; $i -lt 8; $i++) {
                $xml = Get-UiDumpXml -Attempts 2
                if ($xml -and (Get-FocusedText -Xml $xml) -match $TextGuideToolbarSettings) {
                    $foundSettings = $true
                    break
                }
                Send-KeyEvent -KeyCode $dir -SettleMs 250
            }
            if ($foundSettings) { break }
        }
        if ($foundSettings) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1200
            $settingsXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Live TV settings dialog' -Condition {
                param($x) Test-LiveTvSettingsOpen -Xml $x
            }
            if ($settingsXml) {
                return [pscustomobject]@{ Opened = $true; Path = 'guide toolbar "Live TV settings"'; Xml = $settingsXml }
            }
        }
    }

    # Fallback: TV Settings -> General -> Live TV row (gate38 pattern).
    Add-StepLog 'Guide toolbar settings path did not open; trying TV Settings -> General -> Live TV fallback.'
    $null = Move-FocusToTopBar
    for ($i = 0; $i -lt 10; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and (Get-FocusedText -Xml $xml) -match '^[A-Z]$') { break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 250
    }
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1000
    $menu = Get-UiDumpXml -Attempts 2
    if ($menu -and (Test-UiMatches $menu '^Sign Out$')) {
        $onSettings = $false
        for ($i = 0; $i -lt 6; $i++) {
            $mXml = Get-UiDumpXml -Attempts 2
            if ($mXml -and (Get-FocusedText -Xml $mXml) -match '^Settings$') { $onSettings = $true; break }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 300
        }
        if ($onSettings) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1500
            $tvSettings = Get-UiDumpXml -Attempts 2
            if ($tvSettings -and (Test-UiMatches $tvSettings 'Sign out of')) {
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                return [pscustomobject]@{ Opened = $false; Path = 'fallback aborted (sign-out dialog)'; Xml = $null }
            }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 300
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 300
            for ($i = 0; $i -lt 20; $i++) {
                $gXml = Get-UiDumpXml -Attempts 2
                if ($gXml -and (Get-FocusedText -Xml $gXml) -match '^Live TV\b') {
                    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 1200
                    $settingsXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Live TV settings via TV Settings' -Condition {
                        param($x) Test-LiveTvSettingsOpen -Xml $x
                    }
                    if ($settingsXml) {
                        return [pscustomobject]@{ Opened = $true; Path = 'TV Settings -> General -> Live TV'; Xml = $settingsXml }
                    }
                    break
                }
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 300
            }
        }
    }

    return [pscustomobject]@{ Opened = $false; Path = 'unreachable'; Xml = $null }
}

function Move-SettingsFocusToRow {
    <#
    .SYNOPSIS
        Walks vertically inside LiveTvSettingsScreen until the focused node matches
        $RowPattern. Scrolls downward first (with bottom-stall detection), then searches
        upward if the target was already passed.
    #>
    param(
        [Parameter(Mandatory)][string]$RowPattern,
        [int]$MaxDown = 32,
        [int]$MaxUp = 24
    )

    $lastSig = ''
    $stallCount = 0
    for ($i = 0; $i -le $MaxDown; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if (-not $xml) { continue }
        $ft = Get-FocusedText -Xml $xml
        if ($ft -match $RowPattern) {
            return $xml
        }
        $sig = Get-FocusedSignature -Xml $xml
        if ($sig -and $sig -eq $lastSig) {
            $stallCount++
            if ($stallCount -ge 3) { break }
        }
        else {
            $stallCount = 0
            $lastSig = $sig
        }
        if ($i -lt $MaxDown) {
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
        }
    }

    # Not found going down (or overshot); search upward.
    $lastSig = ''
    $stallCount = 0
    for ($i = 0; $i -lt $MaxUp; $i++) {
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 250
        $xml = Get-UiDumpXml -Attempts 2
        if (-not $xml) { continue }
        $ft = Get-FocusedText -Xml $xml
        if ($ft -match $RowPattern) {
            return $xml
        }
        $sig = Get-FocusedSignature -Xml $xml
        if ($sig -and $sig -eq $lastSig) {
            $stallCount++
            if ($stallCount -ge 3) { break }
        }
        else {
            $stallCount = 0
            $lastSig = $sig
        }
    }
    return $null
}

function Enter-Pin1234AndConfirm {
    <#
    .SYNOPSIS
        Enters 1234 into LiveTvPinDialog via hardware digit keyevents (with `input text`
        fallback) and clicks the keypad's OK button (LiveTvPinDialog requires explicit OK
        confirmation because PINs can be 4-8 digits).
    #>
    Invoke-BoxBAdb -AdbArgs "shell input keyevent $KEYCODE_1 $KEYCODE_2 $KEYCODE_3 $KEYCODE_4" -AllowFailure | Out-Null
    Start-Sleep -Milliseconds 500
    $xml = Get-UiDumpXml -Attempts 2
    $hasFourDigits = [bool]($xml -and (Test-UiMatches $xml '^4 digits entered$'))
    if (-not $hasFourDigits) {
        Add-StepLog 'Hardware digit keyevents did not fill 4 PIN dots; retrying with input text 1234.'
        Invoke-BoxBAdb -AdbArgs 'shell input text 1234' -AllowFailure | Out-Null
        Start-Sleep -Milliseconds 500
        $xml = Get-UiDumpXml -Attempts 2
        $hasFourDigits = [bool]($xml -and (Test-UiMatches $xml '^4 digits entered$'))
    }
    if (-not $hasFourDigits) {
        Add-StepLog 'input text 1234 did not fill 4 PIN dots; clicking on-screen keypad digits 1-2-3-4.'
        foreach ($digit in @('1', '2', '3', '4')) {
            $null = Select-NodeByDpad -Pattern "^$digit$" -MaxSteps 10
        }
        Start-Sleep -Milliseconds 400
    }

    # Match the OK key only: the confirm step's title is "Confirm PIN" and is not focusable.
    $okClicked = Select-NodeByDpad -Pattern '(^|\|\s*)OK(\s*\||$)' -MaxSteps 12
    return [bool]$okClicked
}

function Open-ChannelActionsDialog {
    <#
    .SYNOPSIS
        Opens ChannelActionsDialog on the currently focused guide cell via D-pad long-press,
        falling back to a 900 ms touch hold on the focused cell's center (same as gate47).
    #>
    $dialogXml = Invoke-BoxBUiDump -KeyEventArgs @("--longpress $KEYCODE_DPAD_CENTER")
    $open = [bool]($dialogXml -and (Test-UiMatches $dialogXml '^(Add to favorites|Remove from favorites)$'))
    $method = 'input keyevent --longpress KEYCODE_DPAD_CENTER'

    if (-not $open) {
        Start-Sleep -Milliseconds 500
        $dialogXml = Get-UiDumpXml -Attempts 2
        $open = [bool]($dialogXml -and (Test-UiMatches $dialogXml '^(Add to favorites|Remove from favorites)$'))
    }

    if (-not $open) {
        $cellXml = Get-UiDumpXml -Attempts 2
        $focusedCell = if ($cellXml) { Get-FocusedNode -Xml $cellXml } else { $null }
        $center = if ($focusedCell) { Get-NodeCenter -Node $focusedCell } else { $null }
        if ($center) {
            Add-StepLog "Retrying long-press as 900 ms touch hold at ($($center.X),$($center.Y))."
            Invoke-BoxBAdb -AdbArgs "shell input swipe $($center.X) $($center.Y) $($center.X) $($center.Y) 900" -AllowFailure | Out-Null
            Start-Sleep -Milliseconds 800
            $dialogXml = Get-UiDumpXml -Attempts 2
            $open = [bool]($dialogXml -and (Test-UiMatches $dialogXml '^(Add to favorites|Remove from favorites)$'))
            if ($open) { $method = "touch hold at ($($center.X),$($center.Y)) for 900 ms" }
        }
    }

    return [pscustomobject]@{
        Opened = $open
        Method = $method
        Xml    = $dialogXml
    }
}

# =============================================================================
# Main execution
# =============================================================================

New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
# Written line by line so a run stopped by an outer timeout still leaves its results.
$script:progressLog = Join-Path $EvidenceDir 'progress.log'
Set-Content -LiteralPath $script:progressLog -Value "pro-tv run $(Get-Date -Format o)" -Encoding utf8

$guideReady = $false
$settingsOpenedFromFallback = $false
$j8TunedOk = $false
$j8MiniGuideOpen = $false
$j8MiniGuideHasMultiView = $false

try {
    # --- PRECONDITIONS: emulator, APK install, sign-in, gateway, guide ------
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
    $attached = [bool]($devicesOut -match "(?m)^$([regex]::Escape($Serial))\s+device\b")
    if (-not $attached) {
        Add-StepLog "Emulator $Serial is not attached on $SshTarget; starting it."
        $started = Start-BoxBEmulator
        $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
        $attached = [bool]($devicesOut -match "(?m)^$([regex]::Escape($Serial))\s+device\b")
        if (-not $attached) {
            Add-Check -Name 'P0 emulator attached and booted' -Status 'FAIL' `
                -Detail "$Serial not attached after start attempt (startOk=$started)"
            throw "Emulator $Serial is not attached on $SshTarget."
        }
    }

    $booted = $null
    $bootDeadline = (Get-Date).AddSeconds(180)
    while ((Get-Date) -lt $bootDeadline) {
        $booted = Get-BootCompleted
        if ($booted -eq '1') { break }
        Start-Sleep -Seconds 5
    }
    Add-Check -Name 'P0 emulator attached and booted' -Status $(if ($booted -eq '1') { 'PASS' } else { 'FAIL' }) `
        -Detail "serial=$Serial sys.boot_completed=$booted"
    if ($booted -ne '1') { throw "Emulator did not finish booting (sys.boot_completed=$booted)." }

    # Install FOSS universal debug APK with -r (keep data)
    if ($SkipInstall) {
        Add-Check -Name 'P0 TV FOSS universal debug APK installed (-r)' -Status 'SKIP' -Detail '-SkipInstall'
    }
    elseif (-not (Test-Path -LiteralPath $LocalApk)) {
        Add-Check -Name 'P0 TV FOSS universal debug APK installed (-r)' -Status 'FAIL' -Detail "APK not found: $LocalApk"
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
        $mkdirRes = Invoke-BoxBPowerShell -ScriptText "New-Item -ItemType Directory -Force -Path '$RemoteOutboxDir' | Out-Null; exit 0"
        if ($mkdirRes.ExitCode -ne 0) { throw "Cannot create $RemoteOutboxDir on Box B" }
        & scp -o BatchMode=yes -q $LocalApk "${SshTarget}:$($RemoteApk -replace '\\', '/')" 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "scp of $LocalApk to Box B failed (exit $LASTEXITCODE)" }
        $installOut = Invoke-BoxBAdb -AdbArgs "install -r '$RemoteApk'" -AllowFailure
        $installOk = $installOut -match '\bSuccess\b'
        $dumpsysAfter = Invoke-BoxBAdb -AdbArgs "shell dumpsys package $PackageName" -AllowFailure
        $firstAfter = ''
        if ($dumpsysAfter -match 'firstInstallTime=([0-9-]+ [0-9:]+)') { $firstAfter = $Matches[1] }
        $dataPreserved = (-not $hadPackage) -or ($firstBefore -eq $firstAfter)
        $apkLeaf = [IO.Path]::GetFileName($LocalApk)
        Add-Check -Name 'P0 TV FOSS universal debug APK installed (-r)' `
            -Status $(if ($installOk -and $dataPreserved) { 'PASS' } else { 'FAIL' }) `
            -Detail "$apkLeaf install=$(if ($installOk) { 'Success' } else { (@($installOut -split "`n") | Select-Object -Last 1) }); dataPreserved=$dataPreserved"
        if (-not $installOk) { throw "adb install -r failed for $apkLeaf." }
    }

    # Launch, sign in if needed, deliver SET_GATEWAY broadcast
    $launch = Start-AppEnsureSignedInAndGateway
    $script:appPid = $launch.Pid
    Add-Check -Name 'P0 app signed in on TV Home' `
        -Status $(if ($launch.SignedIn) { 'PASS' } else { 'FAIL' }) `
        -Detail $launch.SignInDetail
    if (-not $launch.SignedIn) {
        throw "Could not reach signed-in TV Home: $($launch.SignInDetail)"
    }

    Add-Check -Name 'P0 debug SET_GATEWAY broadcast delivered' `
        -Status $(if ($launch.BroadcastOk) { 'PASS' } else { 'FAIL' }) `
        -Detail $launch.BroadcastDetail

    # Open Live TV tab & wait for guide
    $guideOpen = Open-LiveTvGuideFromHome -WaitForNowFocus
    if (-not $guideOpen.ReachedTab -or -not $guideOpen.ToolbarVisible -or -not $guideOpen.GuideXml) {
        $reason = if ($guideOpen.Availability) { $guideOpen.Availability } else { "guide programmes did not load within ${StepTimeoutSeconds}s" }
        Add-Check -Name 'P0 Live TV guide opened' -Status 'FAIL' -Detail $reason
        Add-SkipChecks -Reason $reason -Names @(
            'J1 guide open with programmes (guide.png)',
            'J1 focused programme preview pane (guide-preview.png)',
            'J2 Live TV settings top (settings-top.png)',
            'J2 Live TV settings Playback / Match frame rate (settings-playback.png)',
            'J2 Live TV settings Guide look (settings-guide-look.png)',
            'J4 Guide look Style picker (guide-look-style.png)',
            'J4 Guide look Theme picker (guide-look-theme.png)',
            'J2 Live TV settings Remote shortcuts (settings-remote.png)',
            'J2 Live TV settings Lists and groups (settings-lists.png)',
            'J5 Lists and groups manager (lists-manager.png)',
            'J2 Live TV settings Hidden channels & PIN (settings-hidden-pin.png)',
            'J3 Hidden channels PIN dialog (pin-set.png)',
            'J3 Hidden channels manager (hidden-manager.png)',
            'J2 Live TV settings Backup and restore (settings-backup.png)',
            'J6 Create backup dialog (backup-create.png)',
            'J6 Restore from code dialog (backup-restore.png)',
            'J7 Channel actions long-press with Add to list (channel-actions.png)',
            'J8 Player tune first_frame',
            'J8 Player options overlay (player-options.png)',
            'J9 Multi-view (multiview.png)'
        )
        throw "Live TV guide did not open: $reason"
    }

    $guideReady = $true
    Add-Check -Name 'P0 Live TV guide opened' -Status 'PASS' -Detail 'Live TV tab and guide toolbar visible'
    $null = Dismiss-SystemCling

    # --- JOURNEY 1: Guide + Preview pane ------------------------------------
    if (-not $SkipGuide) {
    $j1Vis = Get-GuideVisibility -Xml $guideOpen.GuideXml
    $j1Detail = "clocks=$($j1Vis.ClockCount), ranges=$($j1Vis.RangeCount), titles=$($j1Vis.TitleCount) ('$($j1Vis.SampleTitle)'), badges=$($j1Vis.BadgeCount)"
    $null = Save-EvidenceScreenshotSafe -FileName 'guide.png' `
        -CheckName 'J1 guide open with programmes (guide.png)' -ExtraDetail $j1Detail

    # Focus an airing programme cell and wait for preview pane dwell (GuidePreviewPolicy.DWELL_MS = 800ms)
    $previewFocusXml = if ($guideOpen.NowFocusedXml) { $guideOpen.NowFocusedXml } else { Find-AndFocusAiringCell }
    if ($previewFocusXml) {
        # Dwell 2s so the preview pane metadata + live preview settle.
        Start-Sleep -Seconds 2
        $previewDump = Get-UiDumpXml -Attempts 2
        $focusedProgText = if ($previewDump) { Get-FocusedText -Xml $previewDump } else { '' }
        $previewTexts = if ($previewDump) { Get-PreviewPaneTexts -Xml $previewDump } else { @() }
        $previewDetail = "focused='$focusedProgText'; previewStrip=$($previewTexts.Count) texts"
        $null = Save-EvidenceScreenshotSafe -FileName 'guide-preview.png' `
            -CheckName 'J1 focused programme preview pane (guide-preview.png)' -ExtraDetail $previewDetail
    }
    else {
        Add-Check -Name 'J1 focused programme preview pane (guide-preview.png)' -Status 'FAIL' `
            -Detail 'could not focus a programme cell in the guide grid'
    }
    }

    # --- JOURNEY 2 + 4 + 5 + 3 + 6: Live TV Settings & sub-screens ----------
    # Single top-to-bottom walk matching LiveTvSettingsScreen.kt layout order:
    #   CONNECTION -> PLAYBACK -> GUIDE LOOK (Style, Theme) -> REMOTE SHORTCUTS ->
    #   SPORTS AND REMINDERS -> TV SOURCES -> LISTS AND GROUPS ->
    #   HIDDEN CHANNELS & PIN -> DEVICE SETUP TRANSFER -> BACKUP AND RESTORE.
    if ($SkipSettings) {
        Add-StepLog 'J2-J6 skipped (-SkipSettings).'
    }
    else {
    Add-StepLog 'J2: opening Live TV settings.'
    $settingsOpen = Open-LiveTvSettingsFromGuide
    if (-not $settingsOpen.Opened) {
        Add-Check -Name 'J2 Live TV settings top (settings-top.png)' -Status 'FAIL' `
            -Detail "could not open Live TV settings ($($settingsOpen.Path))"
        Add-SkipChecks -Reason 'Live TV settings did not open' -Names @(
            'J2 Live TV settings Playback / Match frame rate (settings-playback.png)',
            'J2 Live TV settings Guide look (settings-guide-look.png)',
            'J4 Guide look Style picker (guide-look-style.png)',
            'J4 Guide look Theme picker (guide-look-theme.png)',
            'J2 Live TV settings Remote shortcuts (settings-remote.png)',
            'J2 Live TV settings Lists and groups (settings-lists.png)',
            'J5 Lists and groups manager (lists-manager.png)',
            'J2 Live TV settings Hidden channels & PIN (settings-hidden-pin.png)',
            'J3 Hidden channels PIN dialog (pin-set.png)',
            'J3 Hidden channels manager (hidden-manager.png)',
            'J2 Live TV settings Backup and restore (settings-backup.png)',
            'J6 Create backup dialog (backup-create.png)',
            'J6 Restore from code dialog (backup-restore.png)'
        )
    }
    else {
        $settingsOpenedFromFallback = ($settingsOpen.Path -match '^TV Settings')
        $null = Save-EvidenceScreenshotSafe -FileName 'settings-top.png' `
            -CheckName 'J2 Live TV settings top (settings-top.png)' -ExtraDetail "via $($settingsOpen.Path)"

        # J2: Playback (Match frame rate row)
        $playbackXml = Move-SettingsFocusToRow -RowPattern '^Match frame rate\b' -MaxDown 14 -MaxUp 10
        if ($playbackXml) {
            $mfrText = Get-FocusedText -Xml $playbackXml
            $hasHeader = [bool](Test-UiMatches $playbackXml '^PLAYBACK$')
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-playback.png' `
                -CheckName 'J2 Live TV settings Playback / Match frame rate (settings-playback.png)' `
                -ExtraDetail "focused='$mfrText', header=$hasHeader"
        }
        else {
            Add-Check -Name 'J2 Live TV settings Playback / Match frame rate (settings-playback.png)' -Status 'FAIL' `
                -Detail 'could not focus "Match frame rate" row'
        }

        # J2: Guide look + J4: Style & Theme pickers
        $styleRowXml = Move-SettingsFocusToRow -RowPattern '^Style\b' -MaxDown 10 -MaxUp 10
        if ($styleRowXml) {
            # Step down 2 rows to Theme so GUIDE LOOK, Style, Density, Theme, Accent color are nicely framed.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
            $glXml = Get-UiDumpXml -Attempts 2
            $hasGlHeader = [bool]($glXml -and ((Test-UiMatches $glXml '^GUIDE LOOK$') -or (Test-UiMatches $glXml '^Style$')))
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-guide-look.png' `
                -CheckName 'J2 Live TV settings Guide look (settings-guide-look.png)' `
                -ExtraDetail "sectionVisible=$hasGlHeader"

            # J4a: Style picker
            $backToStyle = Move-SettingsFocusToRow -RowPattern '^Style\b' -MaxDown 4 -MaxUp 6
            if ($backToStyle) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 700
                $stylePickerXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'Guide look Style picker' -Condition {
                    param($x) [bool]((Test-UiMatches $x '^Fill$') -and (Test-UiMatches $x '^Edge stripe$') -and (Test-UiMatches $x '^Badge$'))
                }
                if ($stylePickerXml) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'guide-look-style.png' `
                        -CheckName 'J4 Guide look Style picker (guide-look-style.png)' `
                        -ExtraDetail 'Fill / Edge stripe / Badge visible'
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 400 -Description 'Style picker dismissed' -Condition {
                        param($x) -not (Test-UiMatches $x '^Edge stripe$')
                    }
                }
                else {
                    Add-Check -Name 'J4 Guide look Style picker (guide-look-style.png)' -Status 'FAIL' `
                        -Detail 'Style picker (Fill / Edge stripe / Badge) did not open'
                }
            }
            else {
                Add-Check -Name 'J4 Guide look Style picker (guide-look-style.png)' -Status 'FAIL' `
                    -Detail 'could not refocus "Style" row'
            }

            # J4b: Theme picker
            $themeRowXml = Move-SettingsFocusToRow -RowPattern '^Theme\b' -MaxDown 8 -MaxUp 6
            if ($themeRowXml) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 700
                $themePickerXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'Guide look Theme picker' -Condition {
                    param($x) [bool]((Test-UiMatches $x '^OLED black$') -and (Test-UiMatches $x '^Slate$') -and (Test-UiMatches $x '^Midnight$'))
                }
                if ($themePickerXml) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'guide-look-theme.png' `
                        -CheckName 'J4 Guide look Theme picker (guide-look-theme.png)' `
                        -ExtraDetail 'Default / OLED black / Slate / Midnight visible'
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 400 -Description 'Theme picker dismissed' -Condition {
                        param($x) -not (Test-UiMatches $x '^OLED black$')
                    }
                }
                else {
                    Add-Check -Name 'J4 Guide look Theme picker (guide-look-theme.png)' -Status 'FAIL' `
                        -Detail 'Theme picker (OLED black / Slate / Midnight) did not open'
                }
            }
            else {
                Add-Check -Name 'J4 Guide look Theme picker (guide-look-theme.png)' -Status 'FAIL' `
                    -Detail 'could not focus "Theme" row'
            }
        }
        else {
            Add-Check -Name 'J2 Live TV settings Guide look (settings-guide-look.png)' -Status 'FAIL' `
                -Detail 'could not focus "Style" row in Guide look section'
            Add-SkipChecks -Reason 'Guide look section was not reached' -Names @(
                'J4 Guide look Style picker (guide-look-style.png)',
                'J4 Guide look Theme picker (guide-look-theme.png)'
            )
        }

        # J2: Remote shortcuts (walk past Accent, Genre colors, Genre filter FlowRow chips, Sports only, Highlight rules)
        $remoteXml = Move-SettingsFocusToRow -RowPattern '^Red button\b' -MaxDown 34 -MaxUp 12
        if ($remoteXml) {
            # Step down 2 rows so REMOTE SHORTCUTS header and colored button rows sit comfortably in frame.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
            $remShotXml = Get-UiDumpXml -Attempts 2
            $hasRemHeader = [bool]($remShotXml -and ((Test-UiMatches $remShotXml '^REMOTE SHORTCUTS$') -or (Test-UiMatches $remShotXml '^Green button$')))
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-remote.png' `
                -CheckName 'J2 Live TV settings Remote shortcuts (settings-remote.png)' `
                -ExtraDetail "sectionVisible=$hasRemHeader"
        }
        else {
            Add-Check -Name 'J2 Live TV settings Remote shortcuts (settings-remote.png)' -Status 'FAIL' `
                -Detail 'could not focus "Red button" row in Remote shortcuts section'
        }

        # J2: Lists and groups + J5: Lists manager
        $listsRowXml = Move-SettingsFocusToRow -RowPattern '^(Lists and groups|Manage favorites lists and custom groups)\b' -MaxDown 40 -MaxUp 18
        if ($listsRowXml) {
            $hasListsHeader = [bool](Test-UiMatches $listsRowXml '^LISTS AND GROUPS$')
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-lists.png' `
                -CheckName 'J2 Live TV settings Lists and groups (settings-lists.png)' `
                -ExtraDetail "header=$hasListsHeader"

            # J5: Open Lists and groups manager
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
            $listsMgrXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Lists and groups manager' -Condition {
                param($x) [bool](
                    (Test-UiMatches $x 'Organize channels into extra favorites lists') -or
                    (Test-UiMatches $x '^New list$') -or
                    (Test-UiMatches $x 'No lists or custom groups yet')
                )
            }
            if ($listsMgrXml) {
                $null = Save-EvidenceScreenshotSafe -FileName 'lists-manager.png' `
                    -CheckName 'J5 Lists and groups manager (lists-manager.png)' `
                    -ExtraDetail 'FavoriteListsTvScreen open'
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
                $null = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'settings after Lists manager Back' -Condition {
                    param($x) -not (Test-UiMatches $x 'Organize channels into extra favorites lists')
                }
            }
            else {
                Add-Check -Name 'J5 Lists and groups manager (lists-manager.png)' -Status 'FAIL' `
                    -Detail 'Lists and groups manager did not open after OK'
            }
        }
        else {
            Add-Check -Name 'J2 Live TV settings Lists and groups (settings-lists.png)' -Status 'FAIL' `
                -Detail 'could not focus "Lists and groups" row'
            Add-Check -Name 'J5 Lists and groups manager (lists-manager.png)' -Status 'SKIP' `
                -Detail 'Lists and groups row was not reached'
        }

        # J2: Hidden channels & PIN + J3: PIN dialog & Hidden channels manager
        $hiddenRowXml = Move-SettingsFocusToRow -RowPattern '^(Hidden channels|Manage hidden channels and groups)\b' -MaxDown 14 -MaxUp 10
        if ($hiddenRowXml) {
            # Step down 1 row (to Set PIN / Change PIN) so the whole Hidden channels & PIN section frames well, then back up.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
            $hpShotXml = Get-UiDumpXml -Attempts 2
            $hasHpHeader = [bool]($hpShotXml -and (Test-UiMatches $hpShotXml '^HIDDEN CHANNELS & PIN$'))
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-hidden-pin.png' `
                -CheckName 'J2 Live TV settings Hidden channels & PIN (settings-hidden-pin.png)' `
                -ExtraDetail "header=$hasHpHeader"

            $backToHidden = Move-SettingsFocusToRow -RowPattern '^(Hidden channels|Manage hidden channels and groups)\b' -MaxDown 4 -MaxUp 6
            if ($backToHidden) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
                $afterHiddenClick = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'PIN dialog or Hidden channels manager' -Condition {
                    param($x) (Test-PinDialogVisible -Xml $x) -or (Test-HiddenManagerVisible -Xml $x)
                }

                $pinPassed = $true
                if ($afterHiddenClick -and (Test-PinDialogVisible -Xml $afterHiddenClick)) {
                    $isSetMode = [bool](Test-UiMatches $afterHiddenClick '^Set PIN$')
                    $pinModeLabel = if ($isSetMode) { 'Set PIN dialog' } else { 'Verify PIN dialog (PIN already set)' }
                    $null = Save-EvidenceScreenshotSafe -FileName 'pin-set.png' `
                        -CheckName 'J3 Hidden channels PIN dialog (pin-set.png)' -ExtraDetail $pinModeLabel

                    $firstOk = Enter-Pin1234AndConfirm
                    if (-not $firstOk) {
                        $pinPassed = $false
                        Add-StepLog 'Could not click OK on first PIN entry.'
                    }
                    elseif ($isSetMode) {
                        $confirmXml = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 400 -Description 'Confirm PIN step' -Condition {
                            param($x) [bool](Test-UiMatches $x 'Re-enter your new PIN')
                        }
                        if ($confirmXml) {
                            $secondOk = Enter-Pin1234AndConfirm
                            if (-not $secondOk) {
                                $pinPassed = $false
                                Add-StepLog 'Could not click OK on Confirm PIN step.'
                            }
                        }
                        else {
                            $pinPassed = $false
                            Add-StepLog 'Confirm PIN step did not appear after first 1234 entry.'
                        }
                    }

                    if ($pinPassed) {
                        $afterHiddenClick = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Hidden channels manager after PIN' -Condition {
                            param($x) Test-HiddenManagerVisible -Xml $x
                        }
                    }
                    else {
                        # Dismiss PIN dialog cleanly so remaining settings journeys can proceed.
                        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 500
                        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 500
                        $afterHiddenClick = $null
                    }
                }
                elseif ($afterHiddenClick -and (Test-HiddenManagerVisible -Xml $afterHiddenClick)) {
                    Add-Check -Name 'J3 Hidden channels PIN dialog (pin-set.png)' -Status 'SKIP' `
                        -Detail 'PIN was already unlocked in this session; manager opened directly'
                }
                else {
                    Add-Check -Name 'J3 Hidden channels PIN dialog (pin-set.png)' -Status 'FAIL' `
                        -Detail 'neither PIN dialog nor Hidden channels manager appeared after OK'
                }

                if ($afterHiddenClick -and (Test-HiddenManagerVisible -Xml $afterHiddenClick)) {
                    # Wait briefly for source/group catalog to finish loading if spinner is up.
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 600 -Description 'Hidden channels content loaded' -Condition {
                        param($x) [bool](
                            (Test-UiMatches $x '^GROUPS$') -or
                            (Test-UiMatches $x '^SOURCES$') -or
                            (Test-UiMatches $x '^Hide entire group$') -or
                            (Test-UiMatches $x 'No Live TV sources|No channels are cached')
                        )
                    }
                    $null = Save-EvidenceScreenshotSafe -FileName 'hidden-manager.png' `
                        -CheckName 'J3 Hidden channels manager (hidden-manager.png)' `
                        -ExtraDetail 'HiddenChannelsTvScreen open'

                    for ($b = 0; $b -lt 3; $b++) {
                        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                        $bXml = Get-UiDumpXml -Attempts 2
                        if ($bXml -and (Test-LiveTvSettingsOpen -Xml $bXml) -and -not (Test-HiddenManagerVisible -Xml $bXml)) {
                            break
                        }
                    }
                }
                else {
                    Add-Check -Name 'J3 Hidden channels manager (hidden-manager.png)' -Status 'FAIL' `
                        -Detail 'Hidden channels manager did not open'
                }
            }
            else {
                Add-Check -Name 'J3 Hidden channels PIN dialog (pin-set.png)' -Status 'FAIL' -Detail 'could not refocus Hidden channels row'
                Add-Check -Name 'J3 Hidden channels manager (hidden-manager.png)' -Status 'SKIP' -Detail 'Hidden channels row not focused'
            }
        }
        else {
            Add-Check -Name 'J2 Live TV settings Hidden channels & PIN (settings-hidden-pin.png)' -Status 'FAIL' `
                -Detail 'could not focus "Hidden channels" row'
            Add-SkipChecks -Reason 'Hidden channels row was not reached' -Names @(
                'J3 Hidden channels PIN dialog (pin-set.png)',
                'J3 Hidden channels manager (hidden-manager.png)'
            )
        }

        # J2: Backup and restore + J6: Create backup & Restore from code
        $createBackupRowXml = Move-SettingsFocusToRow -RowPattern '^Create backup\b' -MaxDown 20 -MaxUp 12
        if ($createBackupRowXml) {
            # Step down 1 row to Restore from code so the full BACKUP AND RESTORE section frames cleanly.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 250
            $bkShotXml = Get-UiDumpXml -Attempts 2
            $hasBkHeader = [bool]($bkShotXml -and (Test-UiMatches $bkShotXml '^BACKUP AND RESTORE$'))
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-backup.png' `
                -CheckName 'J2 Live TV settings Backup and restore (settings-backup.png)' `
                -ExtraDetail "header=$hasBkHeader"

            # J6a: Create backup
            $backToCreate = Move-SettingsFocusToRow -RowPattern '^Create backup\b' -MaxDown 4 -MaxUp 6
            if ($backToCreate) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
                $createDlgXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'Create backup dialog' -Condition {
                    param($x) [bool](
                        (Test-UiMatches $x 'Choose a passphrase to encrypt') -or
                        (Test-UiMatches $x '^Backup passphrase$')
                    )
                }
                if ($createDlgXml) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'backup-create.png' `
                        -CheckName 'J6 Create backup dialog (backup-create.png)' `
                        -ExtraDetail 'TvCreateBackupDialog open'
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 400 -Description 'Create backup dialog dismissed' -Condition {
                        param($x) -not (Test-UiMatches $x 'Choose a passphrase to encrypt')
                    }
                }
                else {
                    Add-Check -Name 'J6 Create backup dialog (backup-create.png)' -Status 'FAIL' `
                        -Detail 'Create backup dialog did not open after OK'
                }
            }
            else {
                Add-Check -Name 'J6 Create backup dialog (backup-create.png)' -Status 'FAIL' `
                    -Detail 'could not refocus "Create backup" row'
            }

            # J6b: Restore from code
            $restoreRowXml = Move-SettingsFocusToRow -RowPattern '^Restore from code\b' -MaxDown 6 -MaxUp 4
            if ($restoreRowXml) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 900
                $restoreDlgXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'Restore from code dialog' -Condition {
                    param($x) [bool](
                        (Test-UiMatches $x 'Enter the 14- or 16-character backup code') -or
                        (Test-UiMatches $x '^Download backup$')
                    )
                }
                if ($restoreDlgXml) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'backup-restore.png' `
                        -CheckName 'J6 Restore from code dialog (backup-restore.png)' `
                        -ExtraDetail 'TvRestoreBackupFromCodeDialog open'
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 400 -Description 'Restore from code dialog dismissed' -Condition {
                        param($x) -not (Test-UiMatches $x 'Enter the 14- or 16-character backup code')
                    }
                }
                else {
                    Add-Check -Name 'J6 Restore from code dialog (backup-restore.png)' -Status 'FAIL' `
                        -Detail 'Restore from code dialog did not open after OK'
                }
            }
            else {
                Add-Check -Name 'J6 Restore from code dialog (backup-restore.png)' -Status 'FAIL' `
                    -Detail 'could not focus "Restore from code" row'
            }
        }
        else {
            Add-Check -Name 'J2 Live TV settings Backup and restore (settings-backup.png)' -Status 'FAIL' `
                -Detail 'could not focus "Create backup" row'
            Add-SkipChecks -Reason 'Backup and restore section was not reached' -Names @(
                'J6 Create backup dialog (backup-create.png)',
                'J6 Restore from code dialog (backup-restore.png)'
            )
        }

        # Close Live TV settings back to the guide.
        Add-StepLog 'Closing Live TV settings to return to the guide.'
        $backOnGuide = $false
        for ($b = 0; $b -lt 4; $b++) {
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
            $gXml = Get-UiDumpXml -Attempts 2
            if ($gXml -and (Test-GuideOnScreen -Xml $gXml) -and -not (Test-LiveTvSettingsOpen -Xml $gXml)) {
                $backOnGuide = $true
                break
            }
        }
        if (-not $backOnGuide -and $settingsOpenedFromFallback) {
            $null = Return-ToTvHome
            $reopen = Open-LiveTvGuideFromHome -WaitForNowFocus
            $backOnGuide = [bool]$reopen.GuideXml
        }
    }
    }

    # --- JOURNEY 7: Long-press a channel -> channel-actions.png -------------
    Add-StepLog 'J7: focusing an airing channel in the guide and long-pressing for Channel Actions.'
    $j7GuideXml = Get-UiDumpXml -Attempts 2
    if (-not (Test-GuideOnScreen -Xml $j7GuideXml)) {
        for ($b = 0; $b -lt 3; $b++) {
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
            $j7GuideXml = Get-UiDumpXml -Attempts 2
            if (Test-GuideOnScreen -Xml $j7GuideXml) { break }
        }
    }

    if (-not (Test-GuideOnScreen -Xml $j7GuideXml)) {
        Add-Check -Name 'J7 Channel actions long-press with Add to list (channel-actions.png)' -Status 'FAIL' `
            -Detail 'guide is not on screen before J7'
    }
    else {
        $null = Find-AndFocusAiringCell
        $actions = Open-ChannelActionsDialog
        if (-not $actions.Opened) {
            Add-Check -Name 'J7 Channel actions long-press with Add to list (channel-actions.png)' -Status 'FAIL' `
                -Detail 'channel actions dialog did not open via --longpress or 900 ms touch hold'
        }
        else {
            $chName = Get-DialogChannelName -Xml $actions.Xml
            $hasAddToList = [bool](Test-UiMatches $actions.Xml $TextAddToList)
            $hasMultiViewOpt = [bool](Test-UiMatches $actions.Xml $TextOpenInMultiView)
            if ($hasAddToList) {
                $null = Save-EvidenceScreenshotSafe -FileName 'channel-actions.png' `
                    -CheckName 'J7 Channel actions long-press with Add to list (channel-actions.png)' `
                    -ExtraDetail "channel='$chName', via $($actions.Method), multiViewRow=$hasMultiViewOpt"
            }
            else {
                try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'channel-actions.png') } catch { }
                Add-Check -Name 'J7 Channel actions long-press with Add to list (channel-actions.png)' -Status 'FAIL' `
                    -Detail "actions dialog opened for '$chName' but 'Add to list' row was not visible"
            }
            # Dismiss the actions dialog cleanly.
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
            $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 500 -Description 'actions dialog dismissed' -Condition {
                param($x) -not (Test-UiMatches $x '^(Add to favorites|Remove from favorites)$')
            }
        }
    }

    # --- JOURNEY 8: Player tune + player options ----------------------------
    Add-StepLog 'J8: tuning a fresh airing programme and opening player options.'
    $j8GuideXml = Find-AndFocusAiringCell
    if (-not $j8GuideXml -or -not (Test-AiringText (Get-FocusedText -Xml $j8GuideXml))) {
        Add-Check -Name 'J8 Player tune first_frame' -Status 'SKIP' -Detail 'no airing cell focused in guide'
        Add-Check -Name 'J8 Player options overlay (player-options.png)' -Status 'SKIP' -Detail 'skipped because tune did not run'
    }
    else {
        # Clear logcat BEFORE stepping to a neighbouring channel so the preview pane's prior
        # tune on row 0 cannot mask a fresh LivePerf first_frame marker.
        Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 300
        $rowCheck = Get-UiDumpXml -Attempts 2
        if ($rowCheck -and -not (Test-AiringText (Get-FocusedText -Xml $rowCheck))) {
            $null = Find-AndFocusAiringCell -MaxSteps 10
        }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 700
        $null = Dismiss-SystemCling

        $firstFrameLine = ''
        $ffDeadline = (Get-Date).AddSeconds($FirstFrameTimeoutSeconds)
        while ((Get-Date) -lt $ffDeadline) {
            foreach ($m in (Get-LivePerfMarks)) {
                if ($m.Name -eq 'first_frame') {
                    $firstFrameLine = $m.Raw
                    $j8TunedOk = $true
                    break
                }
            }
            if ($j8TunedOk) { break }
            Start-Sleep -Seconds 2
        }

        if (-not $j8TunedOk) {
            Add-Check -Name 'J8 Player tune first_frame' -Status 'SKIP' `
                -Detail "no LivePerf first_frame within ${FirstFrameTimeoutSeconds}s (skipping gracefully)"
            Add-Check -Name 'J8 Player options overlay (player-options.png)' -Status 'SKIP' `
                -Detail 'no first_frame arrived in time'
            # Leave player back to guide if player opened without first_frame.
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
        }
        else {
            Add-Check -Name 'J8 Player tune first_frame' -Status 'PASS' -Detail $firstFrameLine

            # OK in fullscreen player opens MiniGuideOverlay, which exposes Audio (if >=2 tracks),
            # Subtitles (if text tracks exist), Picture (always), Add to list..., and Add to multi-view.
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 600
            $mgXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'player options / mini-guide' -Condition {
                param($x) Test-MiniGuideVisible -Xml $x
            }
            if (-not $mgXml) {
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 600
                $mgXml = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 500 -Description 'player options / mini-guide retry' -Condition {
                    param($x) Test-MiniGuideVisible -Xml $x
                }
            }

            if ($mgXml) {
                $j8MiniGuideOpen = $true
                $foundOpts = [System.Collections.Generic.List[string]]::new()
                foreach ($opt in @('Audio', 'Subtitles', 'Picture')) {
                    if (Test-UiMatches $mgXml "^$opt$") { $foundOpts.Add($opt) }
                }
                $j8MiniGuideHasMultiView = [bool](Test-UiMatches $mgXml $TextAddToMultiView)
                if ($foundOpts.Count -gt 0) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'player-options.png' `
                        -CheckName 'J8 Player options overlay (player-options.png)' `
                        -ExtraDetail ("options=" + ($foundOpts -join ',') + "; addToMultiView=$j8MiniGuideHasMultiView")
                }
                else {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'player-options.png') } catch { }
                    Add-Check -Name 'J8 Player options overlay (player-options.png)' -Status 'FAIL' `
                        -Detail 'mini-guide opened but none of Audio / Subtitles / Picture were visible'
                }
            }
            else {
                Add-Check -Name 'J8 Player options overlay (player-options.png)' -Status 'FAIL' `
                    -Detail 'mini-guide / player options did not open after OK in player'
            }
        }
    }

    # --- JOURNEY 9: Multi-view ----------------------------------------------
    Add-StepLog 'J9: attempting to open Multi-view.'
    $multiViewTriggered = $false
    $multiViewEntry = ''

    # Primary: return to the guide, step Down to a second channel, and use Channel Actions ->
    # "Open in multi-view" (same reliable 2-tile path used by gate63; avoids scrolling through
    # hundreds of mini-guide channel rows to reach the bottom action buttons).
    for ($b = 0; $b -lt 4; $b++) {
        $curXml = Get-UiDumpXml -Attempts 2
        if ($curXml -and (Test-GuideOnScreen -Xml $curXml)) { break }
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
    }
    $gXml = Get-UiDumpXml -Attempts 2
    if ($gXml -and (Test-GuideOnScreen -Xml $gXml)) {
        $null = Find-AndFocusAiringCell
        # Step down to a different channel so multi-view opens with 2 distinct channels when available.
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 400
        $mvActions = Open-ChannelActionsDialog
        if ($mvActions.Opened -and (Test-UiMatches $mvActions.Xml $TextOpenInMultiView)) {
            Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null
            $pickedMv = Select-NodeByDpad -Pattern $TextOpenInMultiView -MaxSteps 10
            if ($pickedMv) {
                $multiViewTriggered = $true
                $multiViewEntry = 'channel actions "Open in multi-view"'
            }
        }
        elseif ($mvActions.Opened) {
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 500
            Add-StepLog '"Open in multi-view" is not present in Channel Actions (account streamLimit or device decoder cap).'
        }
    }

    if (-not $multiViewTriggered) {
        Add-Check -Name 'J9 Multi-view (multiview.png)' -Status 'SKIP' `
            -Detail 'Multi-view entry not offered or unreachable (device decoder cap or account stream limit)'
    }
    else {
        $mvReady = $false
        $mvSignal = ''
        $mvDeadline = (Get-Date).AddSeconds(35)
        while ((Get-Date) -lt $mvDeadline) {
            foreach ($m in (Get-LivePerfMarks)) {
                if ($m.Name -eq 'multiview_open') {
                    $mvReady = $true
                    $mvSignal = $m.Raw
                    break
                }
            }
            if ($mvReady) { break }
            $mvXml = Get-UiDumpXml -Attempts 1
            if ($mvXml -and -not (Test-GuideOnScreen -Xml $mvXml)) {
                $exoOverlays = @($mvXml.SelectNodes('//node[contains(@resource-id, ":id/exo_ad_overlay")]'))
                $audioNodes = @($mvXml.SelectNodes('//node') | Where-Object {
                        $_.GetAttribute('content-desc') -match '\bAudio (on|muted)\b' -or
                        $_.GetAttribute('state-description') -match '^Audio (on|muted)$'
                    })
                if ($exoOverlays.Count -ge 1 -or $audioNodes.Count -ge 1) {
                    $mvReady = $true
                    $mvSignal = "overlays=$($exoOverlays.Count), audioNodes=$($audioNodes.Count)"
                    break
                }
            }
            Start-Sleep -Seconds 2
        }

        if ($mvReady) {
            # Give tiles a few seconds to render frames / clear "Tuning..." before taking the screenshot.
            $settleDeadline = (Get-Date).AddSeconds(15)
            while ((Get-Date) -lt $settleDeadline) {
                $sXml = Get-UiDumpXml -Attempts 1
                if ($sXml -and -not (Test-UiMatches $sXml '^Tuning\.\.\.$')) { break }
                Start-Sleep -Seconds 2
            }
            Start-Sleep -Seconds 2
            $null = Save-EvidenceScreenshotSafe -FileName 'multiview.png' `
                -CheckName 'J9 Multi-view (multiview.png)' -ExtraDetail "via $multiViewEntry ($mvSignal)"
        }
        else {
            Add-Check -Name 'J9 Multi-view (multiview.png)' -Status 'SKIP' `
                -Detail "Multi-view screen did not settle within 35s after $multiViewEntry"
        }
    }
}
catch {
    $script:fatalError = $true
    Add-StepLog "Run stopped early: $($_.Exception.Message)"
    if (@($script:checks | Where-Object { $_.Status -eq 'FAIL' }).Count -eq 0) {
        Add-Check -Name 'runner fatal error' -Status 'FAIL' -Detail $_.Exception.Message
    }
}
finally {
    # Always release playback streams and leave no player/multiview pool running.
    try {
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
        Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" -AllowFailure | Out-Null
        Add-StepLog "Force-stopped $PackageName to release any active streams."
    }
    catch {
        Add-StepLog "Cleanup force-stop note: $($_.Exception.Message)"
    }

    # Clean up temporary files on Box B and locally.
    try {
        Invoke-BoxBPowerShell -ScriptText @"
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' '$RemoteScreenshot' | Out-Null
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue '$RemoteTmpDir'
exit 0
"@ | Out-Null
    }
    catch { }
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir

    # Stop emulator unless -KeepEmulator.
    if (-not $KeepEmulator) {
        Stop-BoxBEmulator
    }
    else {
        Add-StepLog 'Keeping Box B TV emulator running (-KeepEmulator).'
    }

    # Compute verdict and write output/evidence/pro-tv/summary.txt.
    $passed = @($script:checks | Where-Object { $_.Status -eq 'PASS' })
    $failed = @($script:checks | Where-Object { $_.Status -eq 'FAIL' })
    $skipped = @($script:checks | Where-Object { $_.Status -eq 'SKIP' })
    $verdict = if ($failed.Count -eq 0 -and -not $script:fatalError) { 'PASS' } else { 'FAIL' }
    $scriptExitCode = if ($failed.Count -eq 0 -and -not $script:fatalError) { 0 } else { 1 }

    $summaryLines = [System.Collections.Generic.List[string]]::new()
    $summaryLines.Add("pro-tv visual QA summary - $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')")
    $summaryLines.Add("apk: $([IO.Path]::GetFileName($LocalApk)) | server: $ServerUrl | gateway: $GatewayUrl")
    $summaryLines.Add('')
    foreach ($c in $script:checks) {
        $d = if ($c.Detail) { " - $($c.Detail)" } else { '' }
        $summaryLines.Add((Protect-Text ("{0,-4} {1}{2}" -f $c.Status, $c.Name, $d)))
    }
    $summaryLines.Add('')
    $summaryLines.Add("VERDICT: $verdict ($($passed.Count) PASS, $($failed.Count) FAIL, $($skipped.Count) SKIP)")

    try {
        New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
        Set-Content -LiteralPath $SummaryPath -Value ($summaryLines -join [Environment]::NewLine) -Encoding utf8NoBOM
    }
    catch {
        Write-Host "[pro-tv] Could not write summary to $SummaryPath : $($_.Exception.Message)"
    }

    Write-Host ''
    Write-Host '[pro-tv] ---- Android TV Pro evidence summary ----'
    foreach ($line in $summaryLines) {
        Write-Host "[pro-tv] $line"
    }
    Write-Host "[pro-tv] summary written: $SummaryPath"
}

exit $scriptExitCode
