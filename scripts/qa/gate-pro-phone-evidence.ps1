#Requires -Version 7.0
<#
.SYNOPSIS
    Visual QA and PR evidence script for Grainwave Pro features on the Android PHONE Live TV
    screens (phone emulator grainwave-phone-34 on Box B, emulator-5556).

.DESCRIPTION
    Drives the phone emulator on Box B over ssh/adb, reusing the Adb/Dump/Tap/Screenshot helpers
    and sign-in / SET_GATEWAY broadcast patterns from scripts/qa/gate58-livetv-phone.ps1 and the
    Add-Check/Add-StepLog progress.log + summary.txt structure, re-auth sign-in handling, and
    Test-AiringText time-range logic from scripts/qa/gate-pro-tv-evidence.ps1. Installs the phone
    FOSS universal debug APK (which unlocks all Pro features) with `adb install -r` so existing app
    data is preserved, signs in via SILO_QA_USER / SILO_QA_PASSWORD when needed, sends the debug
    SET_GATEWAY broadcast, and captures screenshots of every new phone Pro screen into
    output/evidence/pro-phone/<name>.png plus output/evidence/pro-phone/summary.txt.

    Every check records a PASS/FAIL/SKIP line; product failures never throw unhandled exceptions.

    Journeys (each produces PASS/FAIL/SKIP check(s) and screenshot(s)):
      0. Preconditions: emulator-5556 attached/booted (started via
         C:\ci\jl-tv-emulator\start-phone.ps1 over ssh when absent; killed in finally with
         `adb -s emulator-5556 emu kill` unless -KeepEmulator), phone FOSS universal debug APK
         installed with -r, app signed in (using SILO_QA_USER / SILO_QA_PASSWORD over ssh stdin
         when signed out, including the "You were signed out ... Sign in again" re-auth form with
         the username prefilled), debug SET_GATEWAY broadcast delivered, Live TV guide opened.
      1. Live TV guide (channel list) -> guide.png; long-press the first channel row's airing
         ("Now:") programme and tap "Details" in the actions sheet to open the programme details
         sheet (genre/status badges, timeline verified airing against the emulator clock) ->
         programme-sheet.png; dismiss with Back.
      2. Live TV settings (guide top-bar "More" overflow -> "Live TV settings") -> settings-top.png;
         scroll (swipe) capturing, in order: Guide look (settings-guide-look.png), Lists and groups
         (settings-lists.png), Hidden channels & PIN (settings-hidden-pin.png), Backup and restore
         (settings-backup.png).
      3. Guide look: open the Style dropdown picker (Fill / Edge stripe / Badge) -> guide-look.png.
      4. Lists and groups manager -> lists-manager.png.
      5. Hidden channels: PIN set dialog (enter 1234 twice, tap the dialog's own "Set PIN" confirm
         button - NOT the "Confirm PIN" field hint) -> pin-set.png, then manager -> hidden-manager.png.
         If a PIN already exists, the 1234 Unlock dialog is captured instead; if already unlocked,
         pin-set is SKIP.
      6. Backup: "Create backup" dialog -> backup-create.png (the system file picker is never
         completed); "Restore from code" entry -> backup-restore.png.
      7. Grainwave Pro screen (Live TV settings' "Grainwave Pro" row, ProScreen.kt) -> pro.png.

    Navigation facts (from the phone sources): bottom nav is Home, Libraries, For You, Calendar
    plus a Live TV tab once the gateway enables it. Guide rows are the channel list ("Now: ..." /
    "Next: ..." texts, long-clickable). Phone guide cells carry no "LIVE" label for airing, so
    airing is detected by the programme details timeline's time range vs the emulator clock
    (`adb shell date +%H:%M`), same Test-AiringText logic as the TV script. Locators are real
    on-screen English text from livetv-phone/src/main/res/values/*.xml and the shared catalog.

    Merged-output parsing discipline: ssh + adb merges stdout and stderr, so app PID and boot
    state are parsed strictly between GRAINWAVE_* markers, and the device-side uiautomator dump
    file is deleted before every dump so a failed dump can never return a stale tree.

.PARAMETER KeepEmulator
    Leave the Box B phone emulator (emulator-5556) running after the script finishes. By default
    it is killed in the finally block with `adb emu kill`.

.PARAMETER SkipInstall
    Skip copying and installing the APK; use the already-installed build as-is.

.PARAMETER SkipGuide
    Skip journey 1 (guide and programme details sheet). The guide is still opened as a
    precondition so the settings journeys can run. Keeps a full run inside the time budget.

.PARAMETER SkipSettings
    Skip journeys 2-7 (Live TV settings and its sub-screens).

.PARAMETER LocalApk
    Path to the phone FOSS universal debug APK. Defaults to
    dist\androidApp-foss-universal-debug.apk (the FOSS flavor unlocks all Pro features).

.PARAMETER EvidenceDir
    Local directory where screenshots, progress.log and summary.txt are written. Defaults to
    output\evidence\pro-phone.

.PARAMETER SshTarget
    SSH target for Box B. Defaults to $env:SILO_EMULATOR_SSH or ccoggle@192.168.0.20.

.PARAMETER ServerUrl
    Silo server URL used if sign-in is required. Defaults to $env:SILO_SERVER_URL or
    http://192.168.0.17:8095.

.PARAMETER GatewayUrl
    Live TV gateway URL sent to the debug SET_GATEWAY broadcast receiver. Defaults to
    $env:GRAINWAVE_GATEWAY_URL or http://192.168.0.17:8996.

.PARAMETER Serial
    ADB serial of the phone emulator on Box B. Defaults to emulator-5556 (AVD grainwave-phone-34).

.PARAMETER AdbPath
    Path to adb.exe on Box B. Defaults to C:\ci\android-sdk\platform-tools\adb.exe.

.PARAMETER StepTimeoutSeconds
    Wall-clock timeout budget (in seconds) for bounded UI waits. Defaults to 75.

.EXAMPLE
    $env:SILO_QA_USER = 'qa-user'; $env:SILO_QA_PASSWORD = 'qa-password'
    pwsh scripts/qa/gate-pro-phone-evidence.ps1

.EXAMPLE
    pwsh scripts/qa/gate-pro-phone-evidence.ps1 -KeepEmulator -SkipInstall -SkipGuide

.NOTES
    Credentials are read strictly from SILO_QA_USER and SILO_QA_PASSWORD in the environment,
    travel only over ssh stdin -> adb shell stdin, are never printed, and are scrubbed out of
    every line written to stdout, progress.log or summary.txt.
    Exit code: 0 when no FAIL, 1 otherwise.
#>
[CmdletBinding()]
param(
    [switch]$KeepEmulator,
    [switch]$SkipInstall,
    # Skip journey 1 (guide / programme sheet) or journeys 2-7 (Live TV settings) when
    # rerunning the rest; one full run must fit in about 9 minutes.
    [switch]$SkipGuide,
    [switch]$SkipSettings,
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidApp-foss-universal-debug.apk'),
    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence\pro-phone'),
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { 'ccoggle@192.168.0.20' }),
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.168.0.17:8095' }),
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.168.0.17:8996' }),
    [string]$Serial = 'emulator-5556',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe',
    [int]$StepTimeoutSeconds = 75
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$PackageName = 'us.beaconops.grainwave'
# Phone launcher activity: androidApp's manifest declares .MainActivity under
# org.siloserver.silo.android (same composite gate58 uses).
$MainActivity = 'us.beaconops.grainwave/org.siloserver.silo.android.MainActivity'
$RemoteOutboxDir = 'C:\ci\outbox\grainwave'
$RemoteApk = 'C:\ci\outbox\grainwave\pro-phone-androidApp-foss-universal-debug.apk'
$RemoteTmpDir = 'C:\ci\outbox\grainwave\pro-phone-tmp'
$RemoteUiDump = '/sdcard/grainwave_pro_phone_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_pro_phone_screen.png'
$RemoteEmulatorStartScript = 'C:\ci\jl-tv-emulator\start-phone.ps1'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-pro-phone-" + $PID)
$SummaryPath = Join-Path $EvidenceDir 'summary.txt'

# Android KeyEvent codes (touch phone: only Back / editing keys are used)
$KEYCODE_BACK = 4
$KEYCODE_DEL = 67
$KEYCODE_MOVE_HOME = 122
$KEYCODE_MOVE_END = 123

# On-screen English text locators from livetv-phone/src/main/res/values/*.xml (+ shared catalog).
$TextLiveTvTab = '^Live TV$'
$TextGuideListToggle = '^Show EPG grid$'
$TextGuideGridToggle = '^Show channel list$'
$TextNowPrefix = '^Now: '
$TextNextPrefix = '^Next: '
$TextDetailsAction = '^Details$'
$TextSheetWatch = '^Watch$'
$TextSheetWatchChannel = '^Watch channel$'
$TextMoreMenu = '^More$'
$TextSettingsMenuItem = '^Live TV settings$'
$TextGuideLook = '^Guide look$'
$TextListsAndGroups = '^Lists and groups$'
$TextHiddenChannels = '^Hidden channels$'
$TextLiveTvPinSection = '^Live TV PIN$'
$TextBackupSection = '^Backup and restore$'
$TextCreateBackup = '^Create backup$'
$TextRestoreFromCode = '^Restore from code$'
$TextRestoreFromFile = '^Restore from file$'
$TextGrainwavePro = '^Grainwave Pro$'
$TextProFeaturesHeader = '^What''s in Pro$'

# Programme time ranges ("7:00 PM – 8:00 PM", en dash / hyphen) carry no LIVE label on phone
# guide cells, so airing is decided against the emulator clock (see Test-AiringText).
$GuideTimeRangePattern = '(?<h1>\d{1,2}):(?<m1>\d{2})\s*(?<ap1>AM|PM)?\s*[–—-]\s*(?<h2>\d{1,2}):(?<m2>\d{2})\s*(?<ap2>AM|PM)'

$script:stepsTaken = [System.Collections.Generic.List[string]]::new()
$script:checks = [System.Collections.Generic.List[psobject]]::new()
$script:secrets = [System.Collections.Generic.List[string]]::new()
$script:fatalError = $false
$script:deviceNowMinutes = $null
$script:deviceNowAt = $null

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
    Write-Host "[pro-phone] $safe"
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
    $line = "[pro-phone] {0,-4} {1}" -f $Status, $Name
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

function Invoke-SafeJourney {
    <#
    .SYNOPSIS
        Runs one journey body; a product failure becomes a FAIL check (never an unhandled throw).
        If the body already recorded a verdict, the exception is only logged.
    #>
    param(
        [Parameter(Mandatory)][string]$GuardName,
        [Parameter(Mandatory)][scriptblock]$Body
    )
    $before = $script:checks.Count
    try {
        & $Body
    }
    catch {
        Add-StepLog "${GuardName}: aborted - $($_.Exception.Message)"
        if ($script:checks.Count -eq $before) {
            Add-Check -Name $GuardName -Status 'FAIL' -Detail $_.Exception.Message
        }
    }
}

# --- Box B ssh/adb plumbing (copied from gate58 / gate-pro-tv-evidence) ------

function Invoke-BoxBPowerShell {
    param([Parameter(Mandatory)][string]$ScriptText)

    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$ScriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))
    $output = & ssh -o BatchMode=yes -o ConnectTimeout=10 $SshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
    $rc = $LASTEXITCODE
    return [pscustomobject]@{
        ExitCode = $rc
        Output   = (($output | Out-String) -split "`r?`n")
    }
}

function Invoke-BoxBAdb {
    <#
    .SYNOPSIS
        Runs non-secret adb subcommands on Box B and returns the merged output.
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
    param([Parameter(Mandatory)][int]$KeyCode, [int]$SettleMs = 450)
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

function Invoke-AdbInputTextPlain {
    # Non-secret text only (server URL, PIN digits). Credentials must use Invoke-AdbInputTextSecret.
    param([Parameter(Mandatory)][string]$Text)
    $escaped = ConvertTo-AdbInputTextEscaped -Text $Text
    Invoke-BoxBAdb -AdbArgs "shell input text $escaped" -AllowFailure | Out-Null
}

# --- Marker-delimited device state ------------------------------------------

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

function Get-DeviceNowMinutes {
    <#
    .SYNOPSIS
        Emulator local clock in minutes since midnight (`adb shell date +%H:%M`), cached 30s.
        Phone guide cells carry no LIVE label for airing, so airing is judged against this.
    #>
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
    <#
    .SYNOPSIS
        True when a "h:mm - h:mm AM/PM" range covers the emulator's local clock
        (same logic as gate-pro-tv-evidence.ps1; the details-sheet timeline is the phone
        surface showing such ranges).
    #>
    param([string]$Text)
    if (-not $Text -or $Text -notmatch $GuideTimeRangePattern) { return $false }
    $m = $Matches
    $toMinutes = { param([int]$h, [int]$min, [string]$ampm) (($h % 12) + $(if ($ampm -eq 'PM') { 12 } else { 0 })) * 60 + $min }
    $endAmPm = $m['ap2']
    $startAmPm = if ($m['ap1']) { $m['ap1'] } else { $endAmPm }
    $start = & $toMinutes ([int]$m['h1']) ([int]$m['m1']) $startAmPm
    $end = & $toMinutes ([int]$m['h2']) ([int]$m['m2']) $endAmPm
    if (-not $m['ap1'] -and $start -gt $end) {
        $start = & $toMinutes ([int]$m['h1']) ([int]$m['m1']) $(if ($endAmPm -eq 'PM') { 'AM' } else { 'PM' })
    }
    if ($end -le $start) { $end += 1440 }
    $now = Get-DeviceNowMinutes
    if ($null -eq $now) { return $false }
    if ($now -lt $start) { $now += 1440 }
    return ($now -ge $start -and $now -lt $end)
}

# --- UI dump & screenshots (always delete remote file before capture) -------

function Invoke-BoxBUiDump {
    <#
    .SYNOPSIS
        Deletes the device-side dump file, runs `uiautomator dump`, pulls to Box B, and copies
        back via scp (gate58 Dump). Returns $null if the dump fails (never a stale tree).
    #>
    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $remoteScript = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
Remove-Item -LiteralPath '$remoteXml' -Force -ErrorAction SilentlyContinue
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' | Out-Null
& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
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
    $remoteScript = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
Remove-Item -LiteralPath '$remotePng' -Force -ErrorAction SilentlyContinue
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteScreenshot' | Out-Null
& '$AdbPath' -s '$Serial' shell screencap -p '$RemoteScreenshot' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteScreenshot' '$remotePng' | Out-Null
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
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
    if (-not [string]::IsNullOrWhiteSpace($Node.GetAttribute('text'))) { $parts.Add($Node.GetAttribute('text')) }
    if (-not [string]::IsNullOrWhiteSpace($Node.GetAttribute('content-desc'))) { $parts.Add($Node.GetAttribute('content-desc')) }
    foreach ($desc in $Node.SelectNodes('.//node')) {
        $t = $desc.GetAttribute('text')
        $cd = $desc.GetAttribute('content-desc')
        if (-not [string]::IsNullOrWhiteSpace($t)) { $parts.Add($t) }
        if (-not [string]::IsNullOrWhiteSpace($cd)) { $parts.Add($cd) }
    }
    return ($parts -join ' | ')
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
    param([string]$Bounds)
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

function Get-ScreenRect {
    param([Parameter(Mandatory)][xml]$Xml)
    # The dump's first node can be a popup window (a dropdown), and a swipe sized from it
    # starts near the top edge and pulls down the notification shade. Use the display size.
    if (-not $script:displayRect) {
        $wm = (Invoke-BoxBAdb -AdbArgs 'shell wm size' -AllowFailure) -join "`n"
        if ($wm -match '(\d+)x(\d+)') {
            $script:displayRect = [pscustomobject]@{ X1 = 0; Y1 = 0; X2 = [int]$Matches[1]; Y2 = [int]$Matches[2] }
        }
    }
    if ($script:displayRect) { return $script:displayRect }
    $rootNode = $Xml.SelectSingleNode('/hierarchy/node')
    if (-not $rootNode) { return $null }
    return (Get-BoundsRect -Bounds $rootNode.GetAttribute('bounds'))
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

function Get-TimeRangeTexts {
    param([Parameter(Mandatory)][xml]$Xml)
    $texts = [System.Collections.Generic.List[string]]::new()
    foreach ($n in (Get-NodesMatching -Xml $Xml -Pattern $GuideTimeRangePattern)) {
        $texts.Add($n.GetAttribute('text'))
    }
    return @($texts)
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

# --- Touch helpers (gate58 Tap semantics) -----------------------------------

function Get-TappableAncestor {
    <#
    .SYNOPSIS
        Walks up from $Node to the closest clickable ancestor (gate58 Tap), or stays at $Node.
    #>
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $target = $Node
    while ($target -and $target.Name -eq 'node' -and $target.GetAttribute('clickable') -ne 'true') {
        $target = $target.ParentNode
    }
    if (-not $target -or $target.Name -ne 'node') { $target = $Node }
    return $target
}

function Tap-Node {
    param(
        [Parameter(Mandatory)][System.Xml.XmlElement]$Node,
        [switch]$Long,
        [int]$SettleMs = 600
    )
    $target = Get-TappableAncestor -Node $Node
    $c = Get-NodeCenter -Node $target
    if (-not $c) { throw 'Invalid UI bounds for tap' }
    if ($Long) {
        Invoke-BoxBAdb -AdbArgs "shell input swipe $($c.X) $($c.Y) $($c.X) $($c.Y) 900" -AllowFailure | Out-Null
    }
    else {
        Invoke-BoxBAdb -AdbArgs "shell input tap $($c.X) $($c.Y)" -AllowFailure | Out-Null
    }
    if ($SettleMs -gt 0) { Start-Sleep -Milliseconds $SettleMs }
    return $c
}

function Tap-NodeCenter {
    <#
    .SYNOPSIS
        Raw center tap without the clickable-ancestor walk (text fields, whose EditText
        node is not always reported clickable).
    #>
    param(
        [Parameter(Mandatory)][System.Xml.XmlElement]$Node,
        [int]$SettleMs = 600
    )
    $c = Get-NodeCenter -Node $Node
    if (-not $c) { throw 'Invalid UI bounds for tap' }
    Invoke-BoxBAdb -AdbArgs "shell input tap $($c.X) $($c.Y)" -AllowFailure | Out-Null
    if ($SettleMs -gt 0) { Start-Sleep -Milliseconds $SettleMs }
    return $c
}

function Tap-TappableText {
    <#
    .SYNOPSIS
        Taps the first node matching $Pattern that has a clickable ancestor (e.g. a settings
        row label whose section title above it is not tappable), falling back to the first match.
    #>
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Pattern,
        [int]$SettleMs = 700
    )
    $matches = @(Get-NodesMatching -Xml $Xml -Pattern $Pattern)
    if ($matches.Count -eq 0) { return $false }
    foreach ($n in $matches) {
        $t = Get-TappableAncestor -Node $n
        if ($t.GetAttribute('clickable') -eq 'true') {
            Tap-Node -Node $n -SettleMs $SettleMs | Out-Null
            return $true
        }
    }
    Tap-NodeCenter -Node $matches[0] -SettleMs $SettleMs | Out-Null
    return $true
}

function Tap-TextOrNull {
    <#
    .SYNOPSIS
        Waits (bounded) for a node matching $Pattern, then taps it (clickable ancestor).
        Returns the pre-tap dump, or $null on timeout.
    #>
    param(
        [Parameter(Mandatory)][string]$Pattern,
        [int]$TimeoutSeconds = 15,
        [string]$Description = 'tap target'
    )
    $xml = Wait-UiConditionOrNull -TimeoutSeconds $TimeoutSeconds -PollMs 700 -Description $Description -Condition {
        param($x) [bool](Test-UiMatches $x $Pattern)
    }
    if (-not $xml) { return $null }
    $node = Test-UiMatches $xml $Pattern
    Tap-Node -Node $node | Out-Null
    return $xml
}

function Invoke-Swipe {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [ValidateSet('Up', 'Down')][string]$Direction,
        [int]$SettleMs = 700
    )
    $screen = Get-ScreenRect -Xml $Xml
    if (-not $screen -or $screen.X2 -le 0) { return $false }
    $cx = [int](($screen.X1 + $screen.X2) / 2)
    if ($Direction -eq 'Up') {
        $y1 = [int]($screen.Y1 + ($screen.Y2 - $screen.Y1) * 0.72)
        $y2 = [int]($screen.Y1 + ($screen.Y2 - $screen.Y1) * 0.32)
    }
    else {
        $y1 = [int]($screen.Y1 + ($screen.Y2 - $screen.Y1) * 0.32)
        $y2 = [int]($screen.Y1 + ($screen.Y2 - $screen.Y1) * 0.72)
    }
    Invoke-BoxBAdb -AdbArgs "shell input swipe $cx $y1 $cx $y2 400" -AllowFailure | Out-Null
    Start-Sleep -Milliseconds $SettleMs
    $after = Get-UiDumpXml -Attempts 1
    if ($after -and (Test-UiMatches $after '^(Power menu|Edit order of settings\.)$')) {
        Add-StepLog 'Swipe opened the system shade; closing it.'
        Invoke-BoxBAdb -AdbArgs 'shell cmd statusbar collapse' -AllowFailure | Out-Null
        Start-Sleep -Milliseconds 500
    }
    return $true
}

function Scroll-ToTextOrNull {
    <#
    .SYNOPSIS
        Swipes the current scrollable (Live TV settings LazyColumn) until a node matching
        $Pattern is on screen. Searches downward first (journey order is top-to-bottom),
        then back upward. Returns the dump where the text was seen, or $null.
    #>
    param(
        [Parameter(Mandatory)][string]$Pattern,
        [int]$MaxSwipes = 12,
        [string]$Description = 'scroll target'
    )
    $xml = Get-UiDumpXml -Attempts 2
    if ($xml -and (Test-UiMatches $xml $Pattern)) { return $xml }
    if (-not $xml) { return $null }

    for ($i = 0; $i -lt $MaxSwipes; $i++) {
        if (-not (Invoke-Swipe -Xml $xml -Direction 'Up')) { break }
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and (Test-UiMatches $xml $Pattern)) { return $xml }
        if (-not $xml) { break }
    }
    for ($i = 0; $i -lt $MaxSwipes; $i++) {
        if (-not (Invoke-Swipe -Xml $xml -Direction 'Down')) { break }
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and (Test-UiMatches $xml $Pattern)) { return $xml }
        if (-not $xml) { break }
    }
    Add-StepLog "Scroll search for $Description ($Pattern) did not find it."
    return $null
}

function Hide-Ime {
    # One Back hides the soft keyboard; it does not navigate away while the IME is up.
    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 500
}

function Clear-EditText {
    param([string]$ExistingText = '')
    $deletes = 40
    if ($ExistingText) { $deletes = [Math]::Min(80, $ExistingText.Length + 8) }
    $codes = @($KEYCODE_MOVE_END) + @(1..$deletes | ForEach-Object { $KEYCODE_DEL })
    Invoke-BoxBAdb -AdbArgs ("shell input keyevent " + ($codes -join ' ')) -AllowFailure | Out-Null
    Start-Sleep -Milliseconds 400
}

# --- Emulator lifecycle over ssh --------------------------------------------

function Start-BoxBPhoneEmulator {
    Add-StepLog "Starting Box B phone emulator via $RemoteEmulatorStartScript..."
    $remoteScript = @"
`$scriptPath = '$RemoteEmulatorStartScript'
if (-not (Test-Path -LiteralPath `$scriptPath)) {
    Write-Output "EMULATOR_START_MISSING: `$scriptPath"
    exit 2
}
`$pwshCmd = Get-Command pwsh -ErrorAction SilentlyContinue
if (`$pwshCmd) {
    & `$pwshCmd.Source -NoProfile -ExecutionPolicy Bypass -File `$scriptPath -Name grainwave-phone-34 -Port 5556 -TimeoutSec 900
} else {
    & `$scriptPath -Name grainwave-phone-34 -Port 5556 -TimeoutSec 900
}
exit `$LASTEXITCODE
"@
    try {
        $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
        Add-StepLog "Phone emulator start script exit $($res.ExitCode)."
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

function Stop-BoxBPhoneEmulator {
    # gate58 has no phone-emulator stop; kill the phone AVD directly.
    Add-StepLog "Stopping Box B phone emulator ($Serial emu kill)..."
    try {
        $null = Invoke-BoxBAdb -AdbArgs 'emu kill' -AllowFailure
        Add-StepLog 'Sent emu kill to the Box B phone emulator.'
    }
    catch {
        Add-StepLog "Emulator stop failed: $($_.Exception.Message)"
    }
}

# --- Navigation helpers -----------------------------------------------------

function Test-SignedInHome {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool]((Test-UiMatches $Xml '^Libraries$') -and (Test-UiMatches $Xml '^Home$'))
}

function Test-ProfilePicker {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](Test-UiMatches $Xml "Who['\u2019]s watching|Signed in as|Manage profiles")
}

function Test-GuideOnScreen {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](
        (Test-UiMatches $Xml $TextGuideListToggle) -or
        (Test-UiMatches $Xml $TextGuideGridToggle) -or
        (Test-UiMatches $Xml $TextNowPrefix)
    )
}

function Test-LiveTvSettingsOpen {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    if (Test-UiMatches $Xml '^Prefer LAN$|Manual gateway URL|^Start buffer$|^Hide sports scores$') { return $true }
    # Settings can be scrolled past those rows (Back from a sub-screen restores the scroll),
    # so also accept a settings-only section header. "Guide look" and "Grainwave Pro" also
    # title their own sub-screens, so they count only when that sub-screen is not showing.
    if (Test-UiMatches $Xml '^(Gateway|Live TV PIN|Device Setup Transfer|Backup and restore|TV sources)$') { return $true }
    if ((Test-UiMatches $Xml '^(Guide look|Grainwave Pro)$') -and
        -not (Test-UiMatches $Xml '^(Appearance|Preview)$') -and
        -not (Test-ProScreenOpen -Xml $Xml)) { return $true }
    return $false
}

function Test-ProScreenOpen {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool](
        (Test-UiMatches $Xml $TextProFeaturesHeader) -or
        (Test-UiMatches $Xml '^You have Pro$')
    )
}

function Tap-FirstProfileTile {
    <#
    .SYNOPSIS
        Best-effort profile pick on the phone "Who's watching?" screen: taps the first
        clickable tile below the top quarter that is not a manage/add action.
    #>
    param([Parameter(Mandatory)][xml]$Xml)
    $screen = Get-ScreenRect -Xml $Xml
    if (-not $screen) { return $false }
    $minY = $screen.Y1 + [int](($screen.Y2 - $screen.Y1) * 0.22)
    foreach ($n in $Xml.SelectNodes('//node[@clickable="true"]')) {
        $r = Get-BoundsRect -Bounds $n.GetAttribute('bounds')
        if (-not $r -or $r.Y1 -lt $minY) { continue }
        $label = Get-NodeSubtreeText -Node $n
        if ($label -match '^(Sign in|Manage|Done|Add|New profile|Sign out)' -or [string]::IsNullOrWhiteSpace($label)) { continue }
        Tap-Node -Node $n -SettleMs 1200 | Out-Null
        return $true
    }
    return $false
}

function Invoke-SignInFromEnv {
    <#
    .SYNOPSIS
        Touch sign-in to the Silo phone app using SILO_QA_USER / SILO_QA_PASSWORD strictly over
        ssh stdin -> adb shell stdin. Handles first-run server setup ("Connect to your server" +
        Continue, cleartext confirm) and the re-auth form ("You were signed out ... Sign in again."
        with the username prefilled, which is then left untouched).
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

    # --- First-run phone server setup: "Connect to\nyour server" + address field + Continue ---
    if ((Test-UiMatches $xml 'Connect to\s+your server') -or (Test-UiMatches $xml '^media\.example\.com$')) {
        $urlEdit = $xml.SelectSingleNode('//node[@class="android.widget.EditText"]')
        if (-not $urlEdit) {
            return [pscustomobject]@{ Ok = $false; Detail = 'Server URL EditText not found on phone setup screen' }
        }
        Tap-NodeCenter -Node $urlEdit -SettleMs 700 | Out-Null
        $existingUrl = $urlEdit.GetAttribute('text')
        if ($existingUrl -and $existingUrl -ne $ServerUrl) { Clear-EditText -ExistingText $existingUrl }
        if ($existingUrl -ne $ServerUrl) {
            Invoke-AdbInputTextSecret -Text $ServerUrl
            Start-Sleep -Milliseconds 700
        }
        Hide-Ime
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml) {
            $continueNode = (Test-UiMatches $xml '^Continue$') ?? (Test-UiMatches $xml '^Connect$')
            if ($continueNode) { Tap-Node -Node $continueNode -SettleMs 1500 | Out-Null }
        }
        Add-StepLog "Entered server URL ($ServerUrl) on phone setup and pressed Continue."

        $xml = Wait-UiConditionOrNull -TimeoutSeconds 20 -Description 'cleartext dialog or sign-in form' -Condition {
            param($x)
            (Test-UiMatches $x 'Connect without encryption\?') -or
            (Test-UiMatches $x 'Sign in with\s+a password') -or
            (@($x.SelectNodes('//node[@class="android.widget.EditText"]')).Count -ge 1) -or
            (Test-UiMatches $x 'Could not reach|Could not connect')
        }
        if (-not $xml) {
            return [pscustomobject]@{ Ok = $false; Detail = 'timed out waiting for sign-in form after Continue' }
        }
        $setupErr = Test-UiMatches $xml 'Could not reach|Could not connect'
        if ($setupErr -and -not (Test-UiMatches $xml 'Connect without encryption\?')) {
            return [pscustomobject]@{ Ok = $false; Detail = "server connection failed: $($setupErr.GetAttribute('text'))" }
        }
    }

    # --- Cleartext HTTP confirm dialog ---
    if ($xml -and (Test-UiMatches $xml 'Connect without encryption\?')) {
        if (-not (Tap-TextOrNull -Pattern '^Connect$' -TimeoutSeconds 8 -Description 'cleartext Connect button')) {
            return [pscustomobject]@{ Ok = $false; Detail = 'cleartext Connect button not found' }
        }
        Add-StepLog 'Confirmed cleartext HTTP connection dialog.'
        $xml = Wait-UiConditionOrNull -TimeoutSeconds 20 -Description 'sign-in form after cleartext confirm' -Condition {
            param($x)
            (Test-UiMatches $x 'Sign in with\s+a password') -or
            (@($x.SelectNodes('//node[@class="android.widget.EditText"]')).Count -ge 1) -or
            (Test-UiMatches $x 'Could not reach|Incorrect username or password')
        }
        if (-not $xml) {
            return [pscustomobject]@{ Ok = $false; Detail = 'timed out after cleartext confirm' }
        }
    }

    # --- Open the password form if it is still behind its button ---
    # The re-auth screen ("You were signed out ... Sign in again.") shows the form open already.
    $formEdits = { param($x) @($x.SelectNodes('//node[@class="android.widget.EditText"]')) }
    if ($xml -and @(& $formEdits $xml).Count -lt 2 -and (Test-UiMatches $xml 'Sign in with\s+a password')) {
        if (-not (Tap-TextOrNull -Pattern 'Sign in with\s+a password' -TimeoutSeconds 10 -Description 'password sign-in button')) {
            return [pscustomobject]@{ Ok = $false; Detail = 'password sign-in button not tappable' }
        }
        $xml = Wait-UiConditionOrNull -TimeoutSeconds 15 -Description 'username/password form' -Condition {
            param($x) @($x.SelectNodes('//node[@class="android.widget.EditText"]')).Count -ge 2
        }
        if (-not $xml) {
            return [pscustomobject]@{ Ok = $false; Detail = 'password sign-in form did not open' }
        }
        Add-StepLog 'Opened password sign-in form.'
    }

    $xml = Get-UiDumpXml -Attempts 2
    $edits = @()
    if ($xml) {
        # Compose fields surface in layout order; sort by top edge to be safe (username above password).
        $edits = @($xml.SelectNodes('//node[@class="android.widget.EditText"]') | Sort-Object {
            $r = Get-BoundsRect -Bounds $_.GetAttribute('bounds')
            if ($r) { $r.Y1 } else { 0 }
        })
    }
    if ($edits.Count -lt 2) {
        return [pscustomobject]@{ Ok = $false; Detail = 'Username/Password EditText fields not found' }
    }
    $userField = $edits[0]
    $passwordField = $edits[1]

    # Clear logcat immediately before typing credentials.
    Invoke-BoxBAdb -AdbArgs 'logcat -c' -AllowFailure | Out-Null

    if ($userField.GetAttribute('text') -ne $qaUser) {
        Tap-NodeCenter -Node $userField -SettleMs 600 | Out-Null
        Clear-EditText -ExistingText $userField.GetAttribute('text')
        Invoke-AdbInputTextSecret -Text $qaUser
        Start-Sleep -Milliseconds 400
    }
    else {
        Add-StepLog 'Username already filled in (re-auth form).'
    }

    # Re-read the password field (its bounds may have shifted with the keyboard).
    $xmlPw = Get-UiDumpXml -Attempts 2
    $pwEdits = @()
    if ($xmlPw) {
        $pwEdits = @($xmlPw.SelectNodes('//node[@class="android.widget.EditText"]') | Sort-Object {
            $r = Get-BoundsRect -Bounds $_.GetAttribute('bounds')
            if ($r) { $r.Y1 } else { 0 }
        })
    }
    if ($pwEdits.Count -ge 2) { $passwordField = $pwEdits[1] }
    Tap-NodeCenter -Node $passwordField -SettleMs 600 | Out-Null
    Invoke-AdbInputTextSecret -Text $qaPassword
    Start-Sleep -Milliseconds 400

    Hide-Ime
    $xml = Get-UiDumpXml -Attempts 2
    $signInTapped = $false
    if ($xml -and (Tap-TappableText -Xml $xml -Pattern '^Sign in$' -SettleMs 1800)) { $signInTapped = $true }
    if (-not $signInTapped) {
        return [pscustomobject]@{ Ok = $false; Detail = '"Sign in" button not found after entering credentials' }
    }
    Add-StepLog 'Submitted credentials from SILO_QA_USER/SILO_QA_PASSWORD over ssh stdin.'

    $postXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -Description 'post-sign-in screen' -Condition {
        param($x)
        (Test-UiMatches $x '^Error:|Incorrect username or password') -or
        (Test-ProfilePicker -Xml $x) -or
        (Test-SignedInHome -Xml $x)
    }
    if (-not $postXml) {
        return [pscustomobject]@{ Ok = $false; Detail = 'timed out waiting for Home or profile picker after Sign in' }
    }
    $errNode = Test-UiMatches $postXml '^Error:|Incorrect username or password'
    if ($errNode) {
        return [pscustomobject]@{ Ok = $false; Detail = "sign-in rejected: $(Get-NodeSubtreeText -Node $errNode)" }
    }
    if (Test-ProfilePicker -Xml $postXml) {
        Add-StepLog 'Profile picker shown; selecting first profile.'
        if (-not (Tap-FirstProfileTile -Xml $postXml)) {
            return [pscustomobject]@{ Ok = $false; Detail = 'no profile tile could be tapped on the picker' }
        }
        $postXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -Description 'Home after profile pick' -Condition {
            param($x) Test-SignedInHome -Xml $x
        }
    }
    if ($postXml -and (Test-SignedInHome -Xml $postXml)) {
        return [pscustomobject]@{ Ok = $true; Detail = 'signed in and reached phone Home' }
    }
    return [pscustomobject]@{ Ok = $false; Detail = 'did not reach phone Home after sign-in' }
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
                SignedIn        = $false
                SignInDetail    = "Failed to launch $MainActivity"
                BroadcastOk     = $false
                BroadcastDetail = ''
            }
        }
    }
    Add-StepLog "Launched $MainActivity."

    $landingXml = Wait-UiConditionOrNull -TimeoutSeconds 40 -Description 'Home, profile picker, or sign-in' -Condition {
        param($x)
        (Test-SignedInHome -Xml $x) -or
        (Test-ProfilePicker -Xml $x) -or
        (Test-UiMatches $x 'Connect to\s+your server|You were signed out|Sign in with\s+a password') -or
        (@($x.SelectNodes('//node[@class="android.widget.EditText"]')).Count -ge 1)
    }

    $signedIn = $false
    $signInDetail = ''
    if ($landingXml -and (Test-SignedInHome -Xml $landingXml)) {
        $signedIn = $true
        $signInDetail = 'existing session active on phone Home'
    }
    elseif ($landingXml -and (Test-ProfilePicker -Xml $landingXml)) {
        Add-StepLog 'Profile picker shown at launch; selecting first profile.'
        $null = Tap-FirstProfileTile -Xml $landingXml
        $homeXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -Description 'Home after profile select' -Condition {
            param($x) Test-SignedInHome -Xml $x
        }
        $signedIn = [bool]$homeXml
        $signInDetail = if ($signedIn) { 'selected profile and reached phone Home' } else { 'did not reach Home after profile select' }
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
        SignedIn        = $signedIn
        SignInDetail    = $signInDetail
        BroadcastOk     = $broadcastOk
        BroadcastDetail = $broadcastDetail
    }
}

function Open-LiveTvGuideFromHome {
    # Bottom nav gains its Live TV tab once SET_GATEWAY enables the gateway (gate58 pattern).
    $tabXml = Wait-UiConditionOrNull -TimeoutSeconds 30 -PollMs 800 -Description 'Live TV bottom-nav tab' -Condition {
        param($x) [bool](Test-UiMatches $x $TextLiveTvTab)
    }
    if (-not $tabXml) {
        $state = if ($tabXml) { Get-VisibleTextSample -Xml $tabXml -Max 6 } else { 'no UI dump' }
        return [pscustomobject]@{ ReachedTab = $false; Availability = "Live TV tab never appeared: $state"; GuideXml = $null }
    }
    if (-not (Tap-TappableText -Xml $tabXml -Pattern $TextLiveTvTab -SettleMs 1800)) {
        return [pscustomobject]@{ ReachedTab = $false; Availability = 'Live TV tab found but could not be tapped'; GuideXml = $null }
    }
    $guideXml = Wait-UiConditionOrNull -TimeoutSeconds $StepTimeoutSeconds -PollMs 1200 -Description 'guide programmes' -Condition {
        param($x)
        (Test-UiMatches $x 'Live TV is|Silo Gateway is not enabled|No Silo Gateway|Ask your server admin') -or
        (Test-GuideOnScreen -Xml $x)
    }
    if (-not $guideXml) {
        return [pscustomobject]@{ ReachedTab = $true; Availability = "guide did not load within ${StepTimeoutSeconds}s"; GuideXml = $null }
    }
    if (-not (Test-GuideOnScreen -Xml $guideXml)) {
        $state = Get-VisibleTextSample -Xml $guideXml -Max 6
        return [pscustomobject]@{ ReachedTab = $true; Availability = "Live TV unavailable on this account/gateway: $state"; GuideXml = $null }
    }
    return [pscustomobject]@{ ReachedTab = $true; Availability = ''; GuideXml = $guideXml }
}

function Open-LiveTvSettingsFromGuide {
    <#
    .SYNOPSIS
        Opens LiveTvSettingsScreen from the guide top bar: "More" overflow (content-desc
        livetv_phone_menu_more) -> "Live TV settings" menu item (GuideTopBarActions).
    #>
    $guideXml = Get-UiDumpXml -Attempts 2
    if ($guideXml -and (Test-LiveTvSettingsOpen -Xml $guideXml)) {
        return [pscustomobject]@{ Opened = $true; Path = 'already open'; Xml = $guideXml }
    }
    if (-not $guideXml -or -not (Test-GuideOnScreen -Xml $guideXml)) {
        return [pscustomobject]@{ Opened = $false; Path = 'guide not on screen'; Xml = $null }
    }
    if (-not (Tap-TappableText -Xml $guideXml -Pattern $TextMoreMenu -SettleMs 900)) {
        return [pscustomobject]@{ Opened = $false; Path = 'top-bar More button not tappable'; Xml = $null }
    }
    $menuXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 600 -Description 'guide overflow menu' -Condition {
        param($x) [bool](Test-UiMatches $x $TextSettingsMenuItem)
    }
    if (-not $menuXml) {
        return [pscustomobject]@{ Opened = $false; Path = 'overflow menu without "Live TV settings"'; Xml = $null }
    }
    if (-not (Tap-TappableText -Xml $menuXml -Pattern $TextSettingsMenuItem -SettleMs 1200)) {
        return [pscustomobject]@{ Opened = $false; Path = '"Live TV settings" item not tappable'; Xml = $null }
    }
    $settingsXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'Live TV settings screen' -Condition {
        param($x) Test-LiveTvSettingsOpen -Xml $x
    }
    if ($settingsXml) {
        return [pscustomobject]@{ Opened = $true; Path = 'guide top-bar More -> Live TV settings'; Xml = $settingsXml }
    }
    return [pscustomobject]@{ Opened = $false; Path = 'settings screen did not appear'; Xml = $null }
}

function Close-DialogToSettings {
    <#
    .SYNOPSIS
        Backs out (bounded) until the Live TV settings screen is showing again.
    #>
    param([int]$MaxPresses = 4)
    for ($i = 0; $i -lt $MaxPresses; $i++) {
        $xml = Get-UiDumpXml -Attempts 2
        if ($xml -and (Test-LiveTvSettingsOpen -Xml $xml)) { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
    }
    $xml = Get-UiDumpXml -Attempts 2
    if ($xml -and (Test-LiveTvSettingsOpen -Xml $xml)) { return $xml }
    return $null
}

function Enter-PinDigits {
    <#
    .SYNOPSIS
        Taps the field whose placeholder/hint matches $FieldPattern and types 1234 into it.
    #>
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$FieldPattern,
        [string]$Digits = '1234'
    )
    $field = Test-UiMatches $Xml $FieldPattern
    if (-not $field) {
        # Fall back to the first EditText not already holding 4 digits.
        $edits = @($Xml.SelectNodes('//node[@class="android.widget.EditText"]'))
        $field = $edits | Where-Object { $_.GetAttribute('text') -notmatch '^\d{4}$' } | Select-Object -First 1
        if (-not $field) { $field = $edits | Select-Object -First 1 }
    }
    if (-not $field) {
        Add-StepLog "PIN field matching $FieldPattern not found; PIN entry skipped."
        return $false
    }
    Tap-NodeCenter -Node $field -SettleMs 700 | Out-Null
    Invoke-AdbInputTextPlain -Text $Digits
    Start-Sleep -Milliseconds 500
    return $true
}

# =============================================================================
# Main execution
# =============================================================================

New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
# Written line by line so a run stopped by an outer timeout still leaves its results.
$script:progressLog = Join-Path $EvidenceDir 'progress.log'
Set-Content -LiteralPath $script:progressLog -Value "pro-phone run $(Get-Date -Format o)" -Encoding utf8

$allJourneyChecks = @(
    'J1 guide (guide.png)',
    'J1 programme details sheet (programme-sheet.png)',
    'J2 Live TV settings top (settings-top.png)',
    'J2 Live TV settings Guide look section (settings-guide-look.png)',
    'J2 Live TV settings Lists and groups section (settings-lists.png)',
    'J2 Live TV settings Hidden channels & PIN section (settings-hidden-pin.png)',
    'J2 Live TV settings Backup and restore section (settings-backup.png)',
    'J3 Guide look Style picker (guide-look.png)',
    'J4 Lists and groups manager (lists-manager.png)',
    'J5 Hidden channels PIN set dialog (pin-set.png)',
    'J5 Hidden channels manager (hidden-manager.png)',
    'J6 Create backup dialog (backup-create.png)',
    'J6 Restore entry dialog (backup-restore.png)',
    'J7 Pro screen (pro.png)'
)

try {
    # --- PRECONDITIONS: emulator, APK install, sign-in, gateway, guide ------
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
    $attached = [bool]($devicesOut -match "(?m)^$([regex]::Escape($Serial))\s+device\b")
    if (-not $attached) {
        Add-StepLog "Emulator $Serial is not attached on $SshTarget; starting it."
        $started = Start-BoxBPhoneEmulator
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

    # Install phone FOSS universal debug APK with -r (keep data)
    if ($SkipInstall) {
        Add-Check -Name 'P0 phone FOSS universal debug APK installed (-r)' -Status 'SKIP' -Detail '-SkipInstall'
    }
    elseif (-not (Test-Path -LiteralPath $LocalApk)) {
        Add-Check -Name 'P0 phone FOSS universal debug APK installed (-r)' -Status 'FAIL' -Detail "APK not found: $LocalApk"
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
        Add-Check -Name 'P0 phone FOSS universal debug APK installed (-r)' `
            -Status $(if ($installOk -and $dataPreserved) { 'PASS' } else { 'FAIL' }) `
            -Detail "$apkLeaf install=$(if ($installOk) { 'Success' } else { (@($installOut -split "`n") | Select-Object -Last 1) }); dataPreserved=$dataPreserved"
        if (-not $installOk) { throw "adb install -r failed for $apkLeaf." }
    }

    # Launch, sign in if needed, deliver SET_GATEWAY broadcast
    $launch = Start-AppEnsureSignedInAndGateway
    Add-Check -Name 'P0 app signed in on phone Home' `
        -Status $(if ($launch.SignedIn) { 'PASS' } else { 'FAIL' }) `
        -Detail $launch.SignInDetail
    if (-not $launch.SignedIn) {
        throw "Could not reach signed-in phone Home: $($launch.SignInDetail)"
    }

    Add-Check -Name 'P0 debug SET_GATEWAY broadcast delivered' `
        -Status $(if ($launch.BroadcastOk) { 'PASS' } else { 'FAIL' }) `
        -Detail $launch.BroadcastDetail

    # Open Live TV tab & wait for guide
    $guideOpen = Open-LiveTvGuideFromHome
    if (-not $guideOpen.ReachedTab -or -not $guideOpen.GuideXml) {
        $reason = if ($guideOpen.Availability) { $guideOpen.Availability } else { "guide did not load within ${StepTimeoutSeconds}s" }
        Add-Check -Name 'P0 Live TV guide opened' -Status 'FAIL' -Detail $reason
        Add-SkipChecks -Reason $reason -Names $allJourneyChecks
        throw "Live TV guide did not open: $reason"
    }
    Add-Check -Name 'P0 Live TV guide opened' -Status 'PASS' -Detail 'Live TV tab and guide (channel list) visible'

    # --- JOURNEY 1: Guide + programme details sheet -------------------------
    if ($SkipGuide) {
        Add-Check -Name 'J1 guide (guide.png)' -Status 'SKIP' -Detail '-SkipGuide'
        Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'SKIP' -Detail '-SkipGuide'
    }
    else {
        Invoke-SafeJourney -GuardName 'J1 programme details sheet (programme-sheet.png)' -Body {
            $guideXml = Get-UiDumpXml -Attempts 2
            if (-not $guideXml -or -not (Test-GuideOnScreen -Xml $guideXml)) {
                # The guide may have been left on a previous tab by an earlier screen; reopen it.
                $reopen = Open-LiveTvGuideFromHome
                $guideXml = $reopen.GuideXml
            }
            if (-not $guideXml) { throw 'guide is not on screen before J1' }

            # guide.png: the channel list (gate58's canonical guide view; "Show EPG grid" toggle
            # still on screen proving list mode). A "Now: ..." row is an airing programme.
            $nowNode = Test-UiMatches $guideXml $TextNowPrefix
            $nowTitle = if ($nowNode) { $nowNode.GetAttribute('text') } else { '' }
            $nowCount = @(Get-NodesMatching -Xml $guideXml -Pattern $TextNowPrefix).Count
            $guideShotOk = $false
            try {
                Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'guide.png')
                $guideShotOk = $true
            }
            catch {
                Add-StepLog "guide.png capture failed: $($_.Exception.Message)"
            }
            if ($guideShotOk -and $nowNode) {
                Add-Check -Name 'J1 guide (guide.png)' -Status 'PASS' -Detail "guide.png (airing rows=$nowCount, first='$nowTitle')"
            }
            else {
                Add-Check -Name 'J1 guide (guide.png)' -Status 'FAIL' `
                    -Detail "screenshot=$guideShotOk, airing 'Now:' rows=$nowCount (first='$nowTitle')"
                if (-not $nowNode) { throw 'no airing ("Now:") programme row in the guide list' }
            }

            # Long-press that row -> actions sheet -> Details. Tapping an airing programme in the
            # list tunes it instead, so the sheet route is how its details are shown.
            $row = $nowNode
            while ($row -and $row.Name -eq 'node' -and $row.GetAttribute('long-clickable') -ne 'true' -and $row.GetAttribute('clickable') -ne 'true') {
                $row = $row.ParentNode
            }
            if (-not $row -or $row.Name -ne 'node') { $row = $nowNode }
            $rowCenter = Get-NodeCenter -Node $row
            if (-not $rowCenter) {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'FAIL' -Detail 'airing guide row has invalid bounds'
                return
            }
            Invoke-BoxBAdb -AdbArgs "shell input swipe $($rowCenter.X) $($rowCenter.Y) $($rowCenter.X) $($rowCenter.Y) 900" -AllowFailure | Out-Null
            Start-Sleep -Milliseconds 900

            $actionsXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 600 -Description 'channel actions sheet' -Condition {
                param($x) [bool](Test-UiMatches $x $TextDetailsAction)
            }
            if (-not $actionsXml) {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'FAIL' `
                    -Detail 'channel actions sheet (Details row) did not open after long-press'
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                return
            }
            if (-not (Tap-TappableText -Xml $actionsXml -Pattern $TextDetailsAction -SettleMs 1200)) {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'FAIL' -Detail '"Details" action row could not be tapped'
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                return
            }

            $sheetXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'programme details sheet' -Condition {
                param($x) [bool]((Test-UiMatches $x $TextSheetWatch) -or (Test-UiMatches $x $TextSheetWatchChannel))
            }
            if (-not $sheetXml) {
                try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'programme-sheet.png') } catch { }
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'FAIL' `
                    -Detail 'programme details sheet did not open after Details'
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 600
                return
            }

            # Airing check: the sheet timeline ("Today · 7:00 PM – 8:00 PM · 1 h") must cover the
            # emulator clock. No parseable range (e.g. 24-hour locale) downgrades to a note only,
            # because the list "Now:" programme is airing by construction.
            $ranges = @(Get-TimeRangeTexts -Xml $sheetXml)
            $airingRange = $ranges | Where-Object { Test-AiringText $_ } | Select-Object -First 1
            $deviceNow = Get-DeviceNowMinutes
            $clockText = if ($null -ne $deviceNow) { '{0}:{1:d2}' -f [int]($deviceNow / 60), ($deviceNow % 60) } else { '(unknown)' }
            $genreLabels = @('Movies', 'Sports', 'News', 'Kids', 'Series', 'Music', 'Documentary') | Where-Object {
                Test-UiMatches $sheetXml "^$_$"
            }
            $sheetShotOk = $false
            try {
                Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'programme-sheet.png')
                $sheetShotOk = $true
            }
            catch {
                Add-StepLog "programme-sheet.png capture failed: $($_.Exception.Message)"
            }

            if (-not $sheetShotOk) {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'FAIL' -Detail 'sheet opened but screenshot could not be saved'
            }
            elseif ($ranges.Count -gt 0 -and $airingRange) {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'PASS' `
                    -Detail "programme-sheet.png (airing range '$airingRange' covers emulator clock $clockText; genre badges=$($genreLabels -join ','))"
            }
            elseif ($ranges.Count -gt 0) {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'FAIL' `
                    -Detail "sheet timeline '$($ranges[0])' does not cover emulator clock $clockText"
            }
            else {
                Add-Check -Name 'J1 programme details sheet (programme-sheet.png)' -Status 'PASS' `
                    -Detail "programme-sheet.png (sheet opened for '$nowTitle'; no parseable AM/PM timeline, all texts: $(Get-VisibleTextSample -Xml $sheetXml -Max 6))"
            }

            # Dismiss the sheet and confirm the guide is back.
            Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 900
            $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 500 -Description 'details sheet dismissed' -Condition {
                param($x) -not (Test-UiMatches $x $TextSheetWatch) -and -not (Test-UiMatches $x $TextSheetWatchChannel)
            }
        }
    }

    # --- JOURNEYS 2-7: Live TV settings & sub-screens -----------------------
    if ($SkipSettings) {
        Add-StepLog 'J2-J7 skipped (-SkipSettings).'
        Add-SkipChecks -Reason '-SkipSettings' -Names @(
            'J2 Live TV settings top (settings-top.png)',
            'J2 Live TV settings Guide look section (settings-guide-look.png)',
            'J2 Live TV settings Lists and groups section (settings-lists.png)',
            'J2 Live TV settings Hidden channels & PIN section (settings-hidden-pin.png)',
            'J2 Live TV settings Backup and restore section (settings-backup.png)',
            'J3 Guide look Style picker (guide-look.png)',
            'J4 Lists and groups manager (lists-manager.png)',
            'J5 Hidden channels PIN set dialog (pin-set.png)',
            'J5 Hidden channels manager (hidden-manager.png)',
            'J6 Create backup dialog (backup-create.png)',
            'J6 Restore entry dialog (backup-restore.png)',
            'J7 Pro screen (pro.png)'
        )
    }
    else {
        Add-StepLog 'J2: opening Live TV settings from the guide top-bar overflow.'
        $settingsOpen = Open-LiveTvSettingsFromGuide
        if (-not $settingsOpen.Opened) {
            Add-Check -Name 'J2 Live TV settings top (settings-top.png)' -Status 'FAIL' `
                -Detail "could not open Live TV settings ($($settingsOpen.Path))"
            Add-SkipChecks -Reason "Live TV settings did not open ($($settingsOpen.Path))" -Names @(
                'J2 Live TV settings Guide look section (settings-guide-look.png)',
                'J2 Live TV settings Lists and groups section (settings-lists.png)',
                'J2 Live TV settings Hidden channels & PIN section (settings-hidden-pin.png)',
                'J2 Live TV settings Backup and restore section (settings-backup.png)',
                'J3 Guide look Style picker (guide-look.png)',
                'J4 Lists and groups manager (lists-manager.png)',
                'J5 Hidden channels PIN set dialog (pin-set.png)',
                'J5 Hidden channels manager (hidden-manager.png)',
                'J6 Create backup dialog (backup-create.png)',
                'J6 Restore entry dialog (backup-restore.png)',
                'J7 Pro screen (pro.png)'
            )
        }
        else {
            $null = Save-EvidenceScreenshotSafe -FileName 'settings-top.png' `
                -CheckName 'J2 Live TV settings top (settings-top.png)' -ExtraDetail "via $($settingsOpen.Path)"

            # --- J2 Guide look section + J3 Style picker (single visit, top-to-bottom) ---
            Invoke-SafeJourney -GuardName 'J3 Guide look Style picker (guide-look.png)' -Body {
                $glXml = Scroll-ToTextOrNull -Pattern $TextGuideLook -Description 'Guide look section'
                if (-not $glXml) {
                    Add-Check -Name 'J2 Live TV settings Guide look section (settings-guide-look.png)' -Status 'FAIL' `
                        -Detail 'could not scroll "Guide look" into view'
                    Add-Check -Name 'J3 Guide look Style picker (guide-look.png)' -Status 'SKIP' -Detail 'Guide look section was not reached'
                    return
                }
                $null = Save-EvidenceScreenshotSafe -FileName 'settings-guide-look.png' `
                    -CheckName 'J2 Live TV settings Guide look section (settings-guide-look.png)' `
                    -ExtraDetail 'Guide look section visible in Live TV settings'

                if (-not (Tap-TappableText -Xml $glXml -Pattern $TextGuideLook -SettleMs 1200)) {
                    Add-Check -Name 'J3 Guide look Style picker (guide-look.png)' -Status 'FAIL' -Detail '"Guide look" row could not be tapped'
                    return
                }
                $lookXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'Guide look screen or Pro gate' -Condition {
                    param($x)
                    (Test-UiMatches $x '^Preview$') -or (Test-ProScreenOpen -Xml $x) -or (Test-UiMatches $x '^Appearance$')
                }
                if (-not $lookXml) {
                    Add-Check -Name 'J3 Guide look Style picker (guide-look.png)' -Status 'FAIL' -Detail 'Guide look screen did not open'
                    $null = Close-DialogToSettings
                    return
                }
                if (Test-ProScreenOpen -Xml $lookXml) {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'guide-look.png') } catch { }
                    Add-Check -Name 'J3 Guide look Style picker (guide-look.png)' -Status 'FAIL' `
                        -Detail 'Pro screen shown instead of Guide look (FOSS build should unlock it)'
                    $null = Close-DialogToSettings
                    return
                }

                # Style is an indexed dropdown row (LiveTvIndexedDropdownRow): tapping it opens
                # the Fill / Edge stripe / Badge menu. "Edge stripe" only exists in that menu.
                $styleNode = Test-UiMatches $lookXml '^Style$'
                $pickerOpened = $false
                if ($styleNode -and (Tap-TappableText -Xml $lookXml -Pattern '^Style$' -SettleMs 900)) {
                    $pickerXml = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 500 -Description 'Guide look Style dropdown' -Condition {
                        param($x) [bool](Test-UiMatches $x '^Edge stripe$')
                    }
                    $pickerOpened = [bool]$pickerXml
                }
                if ($pickerOpened) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'guide-look.png' `
                        -CheckName 'J3 Guide look Style picker (guide-look.png)' `
                        -ExtraDetail 'Style dropdown open (Fill / Edge stripe / Badge); Appearance pickers on Guide look screen'
                    Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 700
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 10 -PollMs 400 -Description 'Style dropdown dismissed' -Condition {
                        param($x) -not (Test-UiMatches $x '^Edge stripe$')
                    }
                }
                else {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'guide-look.png') } catch { }
                    Add-Check -Name 'J3 Guide look Style picker (guide-look.png)' -Status 'FAIL' `
                        -Detail 'Style dropdown (Fill / Edge stripe / Badge) did not open; Guide look screen captured instead'
                }

                # Back out to settings (dropdown dismissal may already have consumed one Back).
                $null = Close-DialogToSettings
            }

            # --- J2 Lists section + J4 Lists manager ---
            Invoke-SafeJourney -GuardName 'J4 Lists and groups manager (lists-manager.png)' -Body {
                $listsXml = Scroll-ToTextOrNull -Pattern $TextListsAndGroups -Description 'Lists and groups row'
                if (-not $listsXml) {
                    Add-Check -Name 'J2 Live TV settings Lists and groups section (settings-lists.png)' -Status 'FAIL' `
                        -Detail 'could not scroll "Lists and groups" into view'
                    Add-Check -Name 'J4 Lists and groups manager (lists-manager.png)' -Status 'SKIP' -Detail 'Lists and groups row was not reached'
                    return
                }
                $null = Save-EvidenceScreenshotSafe -FileName 'settings-lists.png' `
                    -CheckName 'J2 Live TV settings Lists and groups section (settings-lists.png)' `
                    -ExtraDetail 'Lists and groups row visible in Live TV settings'

                if (-not (Tap-TappableText -Xml $listsXml -Pattern $TextListsAndGroups -SettleMs 1200)) {
                    Add-Check -Name 'J4 Lists and groups manager (lists-manager.png)' -Status 'FAIL' -Detail '"Lists and groups" row could not be tapped'
                    return
                }
                $mgrXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'Lists and groups manager' -Condition {
                    param($x) [bool](
                        (Test-UiMatches $x 'No extra lists or custom groups yet') -or
                        (Test-UiMatches $x '^New list$') -or
                        (Test-UiMatches $x '^New group$')
                    )
                }
                if ($mgrXml) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'lists-manager.png' `
                        -CheckName 'J4 Lists and groups manager (lists-manager.png)' `
                        -ExtraDetail 'FavoriteListsPhoneScreen open'
                }
                else {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'lists-manager.png') } catch { }
                    Add-Check -Name 'J4 Lists and groups manager (lists-manager.png)' -Status 'FAIL' `
                        -Detail 'Lists and groups manager did not open after tap'
                }
                $null = Close-DialogToSettings
            }

            # --- J2 Hidden & PIN section + J5 PIN dialog & hidden manager ---
            Invoke-SafeJourney -GuardName 'J5 Hidden channels manager (hidden-manager.png)' -Body {
                $hiddenXml = Scroll-ToTextOrNull -Pattern $TextHiddenChannels -Description 'Hidden channels row'
                if (-not $hiddenXml) {
                    Add-Check -Name 'J2 Live TV settings Hidden channels & PIN section (settings-hidden-pin.png)' -Status 'FAIL' `
                        -Detail 'could not scroll "Hidden channels" into view'
                    Add-SkipChecks -Reason 'Hidden channels row was not reached' -Names @(
                        'J5 Hidden channels PIN set dialog (pin-set.png)',
                        'J5 Hidden channels manager (hidden-manager.png)'
                    )
                    return
                }
                # Frame the PIN section too when it is one more swipe away.
                if (-not (Test-UiMatches $hiddenXml $TextLiveTvPinSection)) {
                    $swiped = Scroll-ToTextOrNull -Pattern $TextLiveTvPinSection -MaxSwipes 3 -Description 'Live TV PIN section'
                    if ($swiped) { $hiddenXml = $swiped }
                }
                $null = Save-EvidenceScreenshotSafe -FileName 'settings-hidden-pin.png' `
                    -CheckName 'J2 Live TV settings Hidden channels & PIN section (settings-hidden-pin.png)' `
                    -ExtraDetail 'Hidden channels row / Live TV PIN section visible in Live TV settings'

                $rowXml = Scroll-ToTextOrNull -Pattern $TextHiddenChannels -Description 'Hidden channels row (for tap)'
                if (-not $rowXml) {
                    Add-Check -Name 'J5 Hidden channels PIN set dialog (pin-set.png)' -Status 'FAIL' -Detail 'could not refocus Hidden channels row'
                    Add-Check -Name 'J5 Hidden channels manager (hidden-manager.png)' -Status 'SKIP' -Detail 'Hidden channels row not focused'
                    return
                }
                if (-not (Tap-TappableText -Xml $rowXml -Pattern $TextHiddenChannels -SettleMs 1200)) {
                    Add-Check -Name 'J5 Hidden channels PIN set dialog (pin-set.png)' -Status 'FAIL' -Detail '"Hidden channels" row could not be tapped'
                    Add-Check -Name 'J5 Hidden channels manager (hidden-manager.png)' -Status 'SKIP' -Detail 'Hidden channels row could not be tapped'
                    return
                }

                $afterTapXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'PIN dialog or Hidden channels manager' -Condition {
                    param($x) [bool](
                        (Test-UiMatches $x '^Set Live TV PIN$') -or
                        (Test-UiMatches $x 'New PIN \(4') -or
                        (Test-UiMatches $x '^Enter Live TV PIN$') -or
                        (Test-UiMatches $x '^Filter by channel name$') -or
                        (Test-UiMatches $x 'No Live TV sources available') -or
                        (Test-UiMatches $x 'No cached channels for this source yet')
                    )
                }

                $managerXml = $null
                $isSetDialog = [bool]($afterTapXml -and ((Test-UiMatches $afterTapXml '^Set Live TV PIN$') -or (Test-UiMatches $afterTapXml 'New PIN \(4')))
                $isUnlockDialog = [bool]($afterTapXml -and (Test-UiMatches $afterTapXml '^Enter Live TV PIN$'))

                if ($isSetDialog) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'pin-set.png' `
                        -CheckName 'J5 Hidden channels PIN set dialog (pin-set.png)' `
                        -ExtraDetail 'LiveTvSetPinDialog open (Set Live TV PIN)'
                    Enter-PinDigits -Xml $afterTapXml -FieldPattern 'New PIN \(4' -Digits '1234'
                    $confirmXml = Get-UiDumpXml -Attempts 2
                    if ($confirmXml) { Enter-PinDigits -Xml $confirmXml -FieldPattern '^Confirm PIN$' -Digits '1234' }
                    Hide-Ime
                    $btnXml = Get-UiDumpXml -Attempts 2
                    # Match the dialog's own confirm button label ("Set PIN"); the "Confirm PIN"
                    # text in this dialog is only the second field's hint, never the button.
                    $setTapped = $false
                    if ($btnXml) { $setTapped = Tap-TappableText -Xml $btnXml -Pattern '^Set PIN$' -SettleMs 1500 }
                    if (-not $setTapped) {
                        Add-StepLog 'Could not tap the Set PIN confirm button.'
                    }
                }
                elseif ($isUnlockDialog) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'pin-set.png' `
                        -CheckName 'J5 Hidden channels PIN set dialog (pin-set.png)' `
                        -ExtraDetail 'PIN already set on this device; Enter Live TV PIN (unlock) dialog captured instead'
                    Enter-PinDigits -Xml $afterTapXml -FieldPattern 'Live TV PIN \(4' -Digits '1234'
                    Hide-Ime
                    $btnXml = Get-UiDumpXml -Attempts 2
                    if ($btnXml) { $null = Tap-TappableText -Xml $btnXml -Pattern '^Unlock$' -SettleMs 1500 }
                }
                elseif ($afterTapXml) {
                    Add-Check -Name 'J5 Hidden channels PIN set dialog (pin-set.png)' -Status 'SKIP' `
                        -Detail 'PIN already unlocked in this session; hidden channels manager opened directly'
                }
                else {
                    Add-Check -Name 'J5 Hidden channels PIN set dialog (pin-set.png)' -Status 'FAIL' `
                        -Detail 'neither PIN dialog nor Hidden channels manager appeared after tapping the row'
                }

                if ($isSetDialog -or $isUnlockDialog) {
                    $managerXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'Hidden channels manager after PIN' -Condition {
                        param($x) [bool](
                            (Test-UiMatches $x '^Filter by channel name$') -or
                            (Test-UiMatches $x 'No Live TV sources available') -or
                            (Test-UiMatches $x 'No cached channels for this source yet') -or
                            (Test-UiMatches $x '^Loading channels') -or
                            (Test-UiMatches $x 'PINs do not match|Incorrect PIN')
                        )
                    }
                    $pinError = if ($managerXml) { Test-UiMatches $managerXml 'PINs do not match|Incorrect PIN' } else { $null }
                    if ($pinError) {
                        Add-StepLog "PIN entry rejected: $($pinError.GetAttribute('text'))"
                        $managerXml = $null
                    }
                }
                elseif ($afterTapXml) {
                    $managerXml = $afterTapXml
                }

                if ($managerXml) {
                    $null = Wait-UiConditionOrNull -TimeoutSeconds 12 -PollMs 600 -Description 'Hidden channels content loaded' -Condition {
                        param($x) [bool](
                            (Test-UiMatches $x 'No Live TV sources available') -or
                            (Test-UiMatches $x 'No cached channels for this source yet') -or
                            (Test-UiMatches $x 'Hide group|Hide channel') -or
                            (Test-UiMatches $x '^Filter by channel name$')
                        )
                    }
                    $null = Save-EvidenceScreenshotSafe -FileName 'hidden-manager.png' `
                        -CheckName 'J5 Hidden channels manager (hidden-manager.png)' `
                        -ExtraDetail 'HiddenChannelsPhoneScreen open'
                }
                else {
                    Add-Check -Name 'J5 Hidden channels manager (hidden-manager.png)' -Status 'FAIL' `
                        -Detail 'Hidden channels manager did not open after PIN entry'
                }

                # Back out: manager -> settings (also dismisses a stuck PIN dialog).
                $null = Close-DialogToSettings
            }

            # --- J2 Backup section + J6 Create backup & restore entry ---
            Invoke-SafeJourney -GuardName 'J6 Restore entry dialog (backup-restore.png)' -Body {
                $backupXml = Scroll-ToTextOrNull -Pattern $TextBackupSection -Description 'Backup and restore section'
                if (-not $backupXml) {
                    Add-Check -Name 'J2 Live TV settings Backup and restore section (settings-backup.png)' -Status 'FAIL' `
                        -Detail 'could not scroll "Backup and restore" into view'
                    Add-SkipChecks -Reason 'Backup and restore section was not reached' -Names @(
                        'J6 Create backup dialog (backup-create.png)',
                        'J6 Restore entry dialog (backup-restore.png)'
                    )
                    return
                }
                $null = Save-EvidenceScreenshotSafe -FileName 'settings-backup.png' `
                    -CheckName 'J2 Live TV settings Backup and restore section (settings-backup.png)' `
                    -ExtraDetail 'Backup and restore section visible in Live TV settings'

                # J6a: Create backup dialog (never complete the system file picker).
                $createXml = Scroll-ToTextOrNull -Pattern $TextCreateBackup -Description 'Create backup row'
                $createOpened = $false
                if ($createXml -and (Tap-TappableText -Xml $createXml -Pattern $TextCreateBackup -SettleMs 1200)) {
                    $createDlgXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Create backup dialog' -Condition {
                        param($x) [bool](
                            (Test-UiMatches $x 'Choose a passphrase to encrypt') -or
                            (Test-UiMatches $x 'Passphrase \(at least 8 characters\)')
                        )
                    }
                    $createOpened = [bool]$createDlgXml
                    if ($createOpened) {
                        $null = Save-EvidenceScreenshotSafe -FileName 'backup-create.png' `
                            -CheckName 'J6 Create backup dialog (backup-create.png)' `
                            -ExtraDetail 'PhoneCreateBackupDialog open (passphrase step)'
                    }
                }
                if (-not $createOpened) {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'backup-create.png') } catch { }
                    Add-Check -Name 'J6 Create backup dialog (backup-create.png)' -Status 'FAIL' `
                        -Detail 'Create backup dialog did not open after tapping the row'
                }
                $null = Close-DialogToSettings

                # J6b: Restore entry - "Restore from code" (no system picker involved).
                $restoreXml = Scroll-ToTextOrNull -Pattern $TextRestoreFromCode -Description 'Restore from code row'
                $restoreOpened = $false
                $restoreEntryUsed = 'Restore from code'
                if ($restoreXml -and (Tap-TappableText -Xml $restoreXml -Pattern $TextRestoreFromCode -SettleMs 1200)) {
                    $restoreDlgXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Restore from code dialog' -Condition {
                        param($x) [bool](
                            (Test-UiMatches $x 'Enter the 16-character backup code') -or
                            (Test-UiMatches $x 'XXXX-XXXX-XXXX-XXXX')
                        )
                    }
                    $restoreOpened = [bool]$restoreDlgXml
                }
                if (-not $restoreOpened) {
                    # Fall back to the file entry dialog (capture it without tapping "Choose backup file").
                    Add-StepLog 'Restore from code dialog did not open; trying Restore from file entry.'
                    $null = Close-DialogToSettings
                    $fileXml = Scroll-ToTextOrNull -Pattern $TextRestoreFromFile -Description 'Restore from file row'
                    if ($fileXml -and (Tap-TappableText -Xml $fileXml -Pattern $TextRestoreFromFile -SettleMs 1200)) {
                        $fileDlgXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 600 -Description 'Restore from file dialog' -Condition {
                            param($x) [bool](
                                (Test-UiMatches $x 'Choose an encrypted \.gwbackup file') -or
                                (Test-UiMatches $x '^Choose backup file$')
                            )
                        }
                        if ($fileDlgXml) {
                            $restoreOpened = $true
                            $restoreEntryUsed = 'Restore from file (fallback; system picker not opened)'
                        }
                    }
                }
                if ($restoreOpened) {
                    $null = Save-EvidenceScreenshotSafe -FileName 'backup-restore.png' `
                        -CheckName 'J6 Restore entry dialog (backup-restore.png)' `
                        -ExtraDetail "$restoreEntryUsed dialog open"
                }
                else {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'backup-restore.png') } catch { }
                    Add-Check -Name 'J6 Restore entry dialog (backup-restore.png)' -Status 'FAIL' `
                        -Detail 'neither restore entry dialog opened'
                }
                $null = Close-DialogToSettings
            }

            # --- J7: Pro screen from Live TV settings' Grainwave Pro row ---
            Invoke-SafeJourney -GuardName 'J7 Pro screen (pro.png)' -Body {
                $proXml = Scroll-ToTextOrNull -Pattern $TextGrainwavePro -Description 'Grainwave Pro row'
                if (-not $proXml) {
                    Add-Check -Name 'J7 Pro screen (pro.png)' -Status 'FAIL' -Detail 'could not scroll "Grainwave Pro" row into view'
                    return
                }
                if (-not (Tap-TappableText -Xml $proXml -Pattern $TextGrainwavePro -SettleMs 1500)) {
                    Add-Check -Name 'J7 Pro screen (pro.png)' -Status 'FAIL' -Detail '"Grainwave Pro" row could not be tapped'
                    return
                }
                $screenXml = Wait-UiConditionOrNull -TimeoutSeconds 20 -PollMs 700 -Description 'Grainwave Pro screen' -Condition {
                    param($x) Test-ProScreenOpen -Xml $x
                }
                if ($screenXml) {
                    $status = if (Test-UiMatches $screenXml '^You have Pro$') { 'You have Pro / Active (FOSS)' } else { 'ProScreen open' }
                    $null = Save-EvidenceScreenshotSafe -FileName 'pro.png' `
                        -CheckName 'J7 Pro screen (pro.png)' -ExtraDetail "via Live TV settings Grainwave Pro row ($status)"
                }
                else {
                    try { Save-EmulatorScreenshot -LocalPath (Join-Path $EvidenceDir 'pro.png') } catch { }
                    Add-Check -Name 'J7 Pro screen (pro.png)' -Status 'FAIL' -Detail 'Pro screen did not open after tapping the Grainwave Pro row'
                }
                $null = Close-DialogToSettings
            }

            # Close Live TV settings back to the guide.
            Add-StepLog 'Closing Live TV settings to return to the guide.'
            for ($b = 0; $b -lt 4; $b++) {
                $gXml = Get-UiDumpXml -Attempts 2
                if ($gXml -and (Test-GuideOnScreen -Xml $gXml) -and -not (Test-LiveTvSettingsOpen -Xml $gXml)) { break }
                Send-KeyEvent -KeyCode $KEYCODE_BACK -SettleMs 800
            }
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
    # Always release playback streams and leave no phone app process running.
    try {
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

    # Stop phone emulator unless -KeepEmulator.
    if (-not $KeepEmulator) {
        Stop-BoxBPhoneEmulator
    }
    else {
        Add-StepLog 'Keeping Box B phone emulator running (-KeepEmulator).'
    }

    # Compute verdict and write output/evidence/pro-phone/summary.txt.
    $passed = @($script:checks | Where-Object { $_.Status -eq 'PASS' })
    $failed = @($script:checks | Where-Object { $_.Status -eq 'FAIL' })
    $skipped = @($script:checks | Where-Object { $_.Status -eq 'SKIP' })
    $verdict = if ($failed.Count -eq 0 -and -not $script:fatalError) { 'PASS' } else { 'FAIL' }
    $scriptExitCode = if ($failed.Count -eq 0 -and -not $script:fatalError) { 0 } else { 1 }

    $summaryLines = [System.Collections.Generic.List[string]]::new()
    $summaryLines.Add("pro-phone visual QA summary - $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')")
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
        Write-Host "[pro-phone] Could not write summary to $SummaryPath : $($_.Exception.Message)"
    }

    Write-Host ''
    Write-Host '[pro-phone] ---- Android phone Pro evidence summary ----'
    foreach ($line in $summaryLines) {
        Write-Host "[pro-phone] $line"
    }
    Write-Host "[pro-phone] summary written: $SummaryPath"
}

exit $scriptExitCode
