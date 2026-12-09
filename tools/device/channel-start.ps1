# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Measures Grainwave Live TV channel-start latency (LivePerf tune_start -> first_frame) against a
    raw Dispatcharr TTFB baseline, with stream-hygiene guards.

.DESCRIPTION
    Ported from the owner's JellyLive device harness (`tools/device/` in JellyfinClient) and
    retargeted to Grainwave. This is the T5 measurement ("tune vs raw-tune against the same
    channel, LAN and public URL").

      package   us.beaconops.grainwave      (the fork's only applicationId - no `.debug` variant)
      activity  org.siloserver.silo.tv.MainTvActivity
      deep link grainwave://livetv/tune/{channelId}   (the app's own tune link, todo 37)
      log tag   LivePerf                    (livetv-core/.../player/LivePerf.kt)

    For each channel and run:
      1. Runs streams-guard.ps1 Before (refuses to start and exits non-zero if -Baseline/-Simulate fails).
      2. Optionally runs tools/device/raw-tune.ps1 -NoGuard against Dispatcharr (-NoRawTune skips).
      3. Waits until streams-guard.ps1 After -MaxDelta 0 -WithinSec 10 is back to baseline.
      4. Force-stops and launches `grainwave://livetv/tune/<id>` through MainTvActivity
         (D-pad navigation fallback if the deep link does not resolve on the installed build).
      5. Collects the live markers `tune_start` and `first_frame` from `adb logcat -v epoch`
         and computes TuneToFirstFrameMs = first_frame - tune_start on SystemClock.elapsedRealtime.
      6. Waits 2 s after `first_frame`, sends BACK (keyevent 4), and verifies
         `streams-guard.ps1 After -MaxDelta 0 -WithinSec 10` again (no leaked stream).

    MARKER MAPPING (JellyLive marker -> Grainwave marker)

      old marker            new marker    status
      --------------------  ------------  ---------------------------------------------
      channel_ok            tune_start    closest equivalent: the zap was accepted and the
                                          tune began (fired before the signed URL is requested).
      channel_first_frame   first_frame   exact equivalent.
      playbackinfo_done     (none)        UNMAPPED: Grainwave has no PlaybackInfo step or marker,
                                          so the old PlaybackInfoMs / PostPlaybackInfoMs columns
                                          are gone rather than approximated.
      (no counterpart)      rebuffer, multiview_tile_tune / _first_frame / _decoder_error,
                            multiview_open tiles=N maxTiles=M

    Also NOT ported, because they are Jellyfin-specific and have no Grainwave equivalent:
      - number -> item-id channel resolution (`/WLiveTv/Channels` + viewer token + remote python).
        Here -Channels takes the channel ids the deep link itself accepts.
      - the Jellyfin mediainfo-cache cold-start probe (-ColdChannel/-ColdMediainfoFile/
        -ForceCold) and the forced-HLS deep-link flag (-ForceHls): Grainwave's tune link takes
        no such parameters.
      - JellyLive's `Debug deep link` / `changeStreams` / `Playback decision` log lines.

    Never leaves a stream open. Never deletes Dispatcharr cache files.
    Use -SelfTest for offline verification of logcat/CSV parsing and median/p90 math.
#>
[CmdletBinding()]
param(
    [string]$Device = 'Living Room TV',

    [string[]]$Channels = @(),

    [string[]]$ChannelNames = @(),

    [int]$Runs = 5,

    [string]$Package,

    [string]$Activity = 'org.siloserver.silo.tv.MainTvActivity',

    [string]$ServerLabel = 'lan',

    [switch]$NoRawTune,

    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence'),

    [string]$DevicesFile = (Join-Path $PSScriptRoot 'devices.json'),

    [string]$AdbPath = $(if ($env:ADB_PATH) { $env:ADB_PATH } else { 'adb' }),

    [int]$TimeoutSec = 60,

    [int]$PostFrameHoldSec = 2,

    [int]$GuardIntervalSec = 20,

    [int]$Simulate,

    [int]$Baseline,

    [string]$OutputTag,

    [switch]$SelfTest
)

$ErrorActionPreference = 'Stop'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

$Channels = @($Channels | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })

function Parse-ChannelStartLogcat {
    param([string]$LogcatText)

    $markers = New-Object System.Collections.Generic.List[object]
    if ([string]::IsNullOrWhiteSpace($LogcatText)) {
        return @()
    }

    foreach ($line in ($LogcatText -split "`r?`n")) {
        # logcat -v epoch prefix: e.g. `1796012345.678  1234  5678 I ...`
        $epochMs = $null
        if ($line -match '^\s*(\d+)\.(\d{3})\s+\d+\s+\d+\s+[A-Z]\s+') {
            $epochMs = ([long]$Matches[1]) * 1000L + ([long]$Matches[2])
        }

        if ($line -notmatch 'LivePerf(?:\s*\(\s*\d+\s*\))?\s*:\s*(?<rest>.*)$') {
            continue
        }
        $rest = $Matches['rest']
        if ($rest -notmatch '^(?<name>[A-Za-z0-9_.-]+)(?<detail>(?:\s+[^\s=]+=\S+)*)\s+(?<ms>\d+)\s*$') {
            continue
        }

        $markerName = $Matches['name']
        $markMs = [long]$Matches['ms']
        $detail = $Matches['detail'].Trim()
        $channelId = $null
        if ($detail -match '(?:^|\s)ch=(-?\d+)') { $channelId = [int]$Matches[1] }

        $markers.Add([pscustomobject]@{
            Marker            = $markerName
            Detail            = $detail
            ChannelId         = $channelId
            ElapsedRealtimeMs = $markMs
            EpochMs           = $epochMs
        })
    }
    return ,$markers.ToArray()
}

function Compute-ChannelStartRow {
    param(
        [int]$RunNumber,
        [string]$Channel,
        [string]$ChannelName,
        [Nullable[double]]$RawTtfbMs,
        [string]$RawTtfbSource,
        [object[]]$Markers,
        [string]$BuildVariant = 'release',
        [string]$DeviceName = '',
        [string]$ServerName = 'lan'
    )

    $byName = @{}
    foreach ($m in $Markers) {
        if (-not $byName.ContainsKey($m.Marker)) {
            $byName[$m.Marker] = $m
        }
    }

    $tune = if ($byName.ContainsKey('tune_start')) { [long]$byName['tune_start'].ElapsedRealtimeMs } else { $null }
    $ff = if ($byName.ContainsKey('first_frame')) { [long]$byName['first_frame'].ElapsedRealtimeMs } else { $null }
    $delta = if ($null -ne $tune -and $null -ne $ff) { [double]($ff - $tune) } else { $null }
    $ffEpoch = if ($byName.ContainsKey('first_frame') -and $null -ne $byName['first_frame'].EpochMs) { [long]$byName['first_frame'].EpochMs } else { $null }
    $tuneEpoch = if ($byName.ContainsKey('tune_start') -and $null -ne $byName['tune_start'].EpochMs) { [long]$byName['tune_start'].EpochMs } else { $null }

    return [pscustomobject]@{
        Run               = $RunNumber
        Channel           = $Channel
        ChannelName       = $ChannelName
        RawTtfbMs         = $RawTtfbMs
        TuneToFirstFrameMs = $delta
        TuneStartElapsed  = $tune
        FirstFrameElapsed = $ff
        TuneStartEpochMs  = $tuneEpoch
        FirstFrameEpochMs = $ffEpoch
        Rebuffers         = @($Markers | Where-Object { $_.Marker -eq 'rebuffer' }).Count
        MarkerCount       = $Markers.Count
        RawTtfbSource     = $RawTtfbSource
        BuildVariant      = $BuildVariant
        Device            = $DeviceName
        Server            = $ServerName
    }
}

function Get-LinearPercentile {
    param(
        [double[]]$Values,
        [double]$Percentile
    )
    $valid = @($Values | Where-Object { $null -ne $_ } | Sort-Object)
    if ($valid.Count -eq 0) { return $null }
    if ($valid.Count -eq 1) { return [math]::Round($valid[0], 2) }
    $pos = ($Percentile / 100.0) * ($valid.Count - 1)
    $lo = [int][math]::Floor($pos)
    $hi = [int][math]::Ceiling($pos)
    if ($lo -eq $hi) { return [math]::Round($valid[$lo], 2) }
    $frac = $pos - $lo
    return [math]::Round($valid[$lo] + ($valid[$hi] - $valid[$lo]) * $frac, 2)
}

function Get-PerfSummary {
    param([object[]]$Values)
    $valid = @($Values | Where-Object { $null -ne $_ } | ForEach-Object { [double]$_ } | Sort-Object)
    if ($valid.Count -eq 0) {
        return [pscustomobject]@{ Count = 0; Median = $null; P90 = $null; Min = $null; Max = $null }
    }
    return [pscustomobject]@{
        Count  = $valid.Count
        Median = Get-LinearPercentile -Values $valid -Percentile 50
        P90    = Get-LinearPercentile -Values $valid -Percentile 90
        Min    = [math]::Round($valid[0], 2)
        Max    = [math]::Round($valid[$valid.Count - 1], 2)
    }
}

function Invoke-ChannelStartSelfTest {
    $cannedLog1 = @"
1796012340.100  1000  1000 I LivePerf: tune_start ch=101 5002400
1796012343.100  1000  1000 I LivePerf: first_frame ch=101 5003100
"@
    $parsed1 = Parse-ChannelStartLogcat -LogcatText $cannedLog1
    $row1 = Compute-ChannelStartRow -RunNumber 1 -Channel '101' -ChannelName 'ABC 13' -RawTtfbMs 1800.5 -RawTtfbSource 'BoxD Dispatcharr' -Markers $parsed1
    if ($row1.TuneToFirstFrameMs -ne 700 -or $row1.MarkerCount -ne 2 -or $row1.Rebuffers -ne 0) {
        throw "SelfTest failed row1: $($row1 | ConvertTo-Json -Compress)"
    }
    if ($null -eq $row1.TuneStartEpochMs -or $null -eq $row1.FirstFrameEpochMs) {
        throw "SelfTest failed row1 epoch parse: $($row1 | ConvertTo-Json -Compress)"
    }

    $cannedLog2 = @"
I/LivePerf( 1001): tune_start ch=102 6000000
I/LivePerf( 1001): first_frame ch=102 6002000
I/LivePerf( 1001): rebuffer ch=102 6008000
"@
    $parsed2 = Parse-ChannelStartLogcat -LogcatText $cannedLog2
    $row2 = Compute-ChannelStartRow -RunNumber 2 -Channel '102' -ChannelName 'ABC 8' -RawTtfbMs 2000.0 -RawTtfbSource 'BoxD Dispatcharr' -Markers $parsed2
    if ($row2.TuneToFirstFrameMs -ne 2000 -or $row2.Rebuffers -ne 1) {
        throw "SelfTest failed row2: $($row2 | ConvertTo-Json -Compress)"
    }

    $csvText = (@($row1, $row2) | ConvertTo-Csv -NoTypeInformation) -join "`n"
    $csvRows = @($csvText | ConvertFrom-Csv)
    if ($csvRows.Count -ne 2 -or [double]$csvRows[0].TuneToFirstFrameMs -ne 700 -or $csvRows[1].Rebuffers -ne '1') {
        throw "SelfTest failed CSV roundtrip"
    }

    $missing = Compute-ChannelStartRow -RunNumber 3 -Channel '103' -RawTtfbMs $null -RawTtfbSource 'none' -Markers (Parse-ChannelStartLogcat -LogcatText '1796012400.000  1000  1000 I LivePerf: tune_start ch=103 7000000')
    if ($null -ne $missing.TuneToFirstFrameMs) {
        throw "SelfTest failed: missing first_frame must yield null delta"
    }

    $stats = Get-PerfSummary -Values @(1000, 1500, 2000, 2500, 3500)
    if ($stats.Median -ne 2000 -or $stats.P90 -ne 3100) {
        throw "SelfTest failed stats: $($stats | ConvertTo-Json -Compress)"
    }

    Write-Output "channel-start.ps1 SelfTest PASSED (row1=700ms row2=2000ms rebuffers=1, missing=null, median=2000ms p90=3100ms)"
}

if ($SelfTest) {
    try {
        Invoke-ChannelStartSelfTest
        exit 0
    }
    catch {
        [Console]::Error.WriteLine($_.Exception.Message)
        exit 1
    }
}

if ($Channels.Count -eq 0) {
    [Console]::Error.WriteLine("Pass at least one -Channels value (the Live TV channel ids the grainwave://livetv/tune/<id> link takes).")
    exit 1
}

$guardScript = Join-Path $PSScriptRoot 'streams-guard.ps1'
$rawTuneScript = Join-Path $PSScriptRoot 'raw-tune.ps1'
if (-not (Test-Path -LiteralPath $guardScript)) { throw "streams-guard.ps1 not found at $guardScript" }
if (-not (Test-Path -LiteralPath $rawTuneScript)) { throw "raw-tune.ps1 not found at $rawTuneScript" }
if (-not (Test-Path -LiteralPath $DevicesFile)) { throw "devices.json not found at $DevicesFile" }

$script:lastGuardAt = $null
function Invoke-StreamGuard {
    param(
        [string]$Mode,
        [int]$MaxDelta = 0,
        [int]$WithinSec = 10,
        [Nullable[int]]$BaselineVal = $null,
        [Nullable[int]]$SimulateVal = $null,
        [switch]$SkipThrottle
    )
    if (-not $SkipThrottle -and $null -ne $script:lastGuardAt) {
        $elapsed = ((Get-Date) - $script:lastGuardAt).TotalSeconds
        if ($elapsed -lt $GuardIntervalSec) {
            Start-Sleep -Seconds ([math]::Ceiling($GuardIntervalSec - $elapsed))
        }
    }
    $argList = @('-NoProfile', '-NonInteractive', '-File', $guardScript, $Mode, '-TargetHost', 'boxd')
    if ($Mode -eq 'After') {
        # Always pass -WithinSec 0 so streams-guard.ps1 never polls /api/accounts/token/ every 1s (HTTP 429).
        $argList += @('-MaxDelta', "$MaxDelta", '-WithinSec', '0')
        if ($null -ne $BaselineVal) {
            $argList += @('-Baseline', "$BaselineVal")
        }
    }
    if ($null -ne $SimulateVal) {
        $argList += @('-Simulate', "$SimulateVal")
    }

    $maxAttempts = if ($null -ne $SimulateVal) { 1 } elseif ($Mode -eq 'After' -and $WithinSec -gt 1) { 3 } else { 2 }
    $rc = 1
    $outStr = ''
    for ($attempt = 1; $attempt -le $maxAttempts; $attempt++) {
        $out = & pwsh @argList 2>&1
        $rc = $LASTEXITCODE
        $outStr = (($out | ForEach-Object { $_.ToString() }) -join "`n").Trim()
        $script:lastGuardAt = Get-Date
        if ($rc -eq 0 -or $null -ne $SimulateVal) {
            break
        }
        if ($attempt -lt $maxAttempts) {
            if ($outStr -match 'HTTP Error 429') {
                Start-Sleep -Seconds 65
            }
            elseif ($Mode -eq 'After' -and $WithinSec -gt 1) {
                Start-Sleep -Seconds $GuardIntervalSec
            }
            else {
                break
            }
        }
    }
    return [pscustomobject]@{ ExitCode = $rc; Output = $outStr }
}

# Pre-flight stream hygiene check (and FAILURE QA for -Simulate).
$hasSimulate = $PSBoundParameters.ContainsKey('Simulate')
$hasBaseline = $PSBoundParameters.ContainsKey('Baseline')

if ($hasSimulate) {
    $simBase = if ($hasBaseline) { $Baseline } else { 0 }
    $simRes = Invoke-StreamGuard -Mode 'After' -MaxDelta 0 -WithinSec 1 -BaselineVal $simBase -SimulateVal $Simulate -SkipThrottle
    if ($simRes.ExitCode -ne 0) {
        [Console]::Error.WriteLine("Refusing to start channel-start: $($simRes.Output)")
        exit 1
    }
    if ($Simulate -gt $simBase) {
        [Console]::Error.WriteLine("Refusing to start channel-start: simulated active=$Simulate exceeds baseline=$simBase")
        exit 1
    }
}

$devices = @((Get-Content -LiteralPath $DevicesFile -Raw -Encoding UTF8) | ConvertFrom-Json)
$target = $devices | Where-Object { $_.name -eq $Device } | Select-Object -First 1
if ($null -eq $target) {
    throw "Device '$Device' not found in $DevicesFile"
}

function Invoke-TargetAdb {
    param(
        [object]$Dev,
        [string]$LocalAdb,
        [string[]]$DevAdbArgs
    )
    if ($Dev.tier -eq 'emulator' -or $Dev.sshHost) {
        $sshTarget = if ($Dev.sshHost) { $Dev.sshHost } elseif ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }
        $remoteAdb = if ($Dev.adbPath) { $Dev.adbPath } else { 'adb' }
        $serial = if ($Dev.serial) { $Dev.serial } else { 'emulator-5554' }
        $quotedArgs = ($DevAdbArgs | ForEach-Object { "'" + ($_ -replace "'", "''") + "'" }) -join ' '
        $remoteScript = @"
`$ErrorActionPreference = 'Continue'
& '$remoteAdb' -s '$serial' $quotedArgs 2>&1
exit `$LASTEXITCODE
"@
        $enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($remoteScript))
        $out = & ssh -o BatchMode=yes -o ConnectTimeout=15 $sshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $enc" 2>&1
        return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = ($out -join "`n") }
    }
    $adbExe = if ($Dev.adbPath) { $Dev.adbPath } else { $LocalAdb }
    $serial = if ($Dev.adbPort) { "$($Dev.ip):$($Dev.adbPort)" } elseif ($Dev.serial) { [string]$Dev.serial } else { $null }
    if (-not $serial) {
        throw "Device '$($Dev.name)' has neither adbPort nor serial configured in $DevicesFile"
    }
    if (-not (Test-Path -LiteralPath $adbExe)) {
        throw "Local adb.exe not found at $adbExe"
    }
    $out = & $adbExe -s $serial @DevAdbArgs 2>&1
    return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = ($out -join "`n") }
}

# Verify device connectivity and choose the package to drive.
$stateRes = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('get-state')
if ($stateRes.ExitCode -ne 0 -or $stateRes.Output.Trim() -ne 'device') {
    throw "Target device '$Device' is not reachable via adb: $($stateRes.Output)"
}

$installedPkgs = (Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'pm list packages | grep grainwave')).Output
if ([string]::IsNullOrWhiteSpace($Package)) {
    if ($installedPkgs -match 'package:us\.beaconops\.grainwave\b') {
        $Package = 'us.beaconops.grainwave'
    }
    else {
        throw "No Grainwave package (us.beaconops.grainwave) installed on $Device"
    }
}
if ($installedPkgs -notmatch [regex]::Escape("package:$Package")) {
    Write-Warning "pm list packages did not list $Package; continuing because -Package was given explicitly."
}

$buildVariant = if ($Package -match '\.debug$') { 'debug' } else { 'release' }
$deepLinkCheck = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', "pm resolve-activity -a android.intent.action.VIEW -d 'grainwave://livetv/tune/0' $Package")
$hasDeepLink = ($deepLinkCheck.Output -match 'MainTvActivity')

function Invoke-DpadSelectChannel {
    param(
        [object]$Dev,
        [string]$LocalAdb,
        [string]$Pkg
    )
    Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'am', 'start', '-W', '-n', "$Pkg/$Activity") | Out-Null
    Start-Sleep -Seconds 3
    # Focus-guarded nav rail -> Live TV: every step is spaced >2 s and the focused node is read back.
    for ($step = 0; $step -lt 8; $step++) {
        $dump = Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'uiautomator dump /sdcard/ui_dump.xml >/dev/null && cat /sdcard/ui_dump.xml')
        if ($dump.Output -match 'text="Live TV"') {
            if ($dump.Output -match 'focused="true"[^>]*>.*?text="Live TV"' -or $dump.Output -match 'text="Live TV"[^>]*focused="true"') {
                Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'input', 'keyevent', '23') | Out-Null
                Start-Sleep -Seconds 3
                break
            }
        }
        Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'input', 'keyevent', '21') | Out-Null
        Start-Sleep -Milliseconds 2200
        Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'input', 'keyevent', '20') | Out-Null
        Start-Sleep -Milliseconds 2200
    }
    # Move into the grid and select a channel cell (bounded best-effort fallback).
    Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'input', 'keyevent', '22') | Out-Null
    Start-Sleep -Milliseconds 2200
    Invoke-TargetAdb -Dev $Dev -LocalAdb $LocalAdb -DevAdbArgs @('shell', 'input', 'keyevent', '23') | Out-Null
}

# Establish the session baseline on Dispatcharr.
$beforeInit = Invoke-StreamGuard -Mode 'Before' -SkipThrottle
if ($beforeInit.ExitCode -ne 0) {
    throw "Refusing to start: initial streams-guard Before failed: $($beforeInit.Output)"
}
$sessionBaseline = [int]$beforeInit.Output
if ($hasBaseline -and $sessionBaseline -gt $Baseline) {
    throw "Refusing to start: active streams ($sessionBaseline) exceeds explicit baseline ($Baseline)"
}

# Record Wi-Fi RSSI (skip historical CMD_ENABLE_RSSI_POLL lines; take the live mWifiInfo/RSSI value).
$wifiOut = (Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'dumpsys wifi | grep -E "mWifiInfo|RSSI:"')).Output
$rssiLine = (($wifiOut -split "`r?`n") | Where-Object { $_ -match 'RSSI:\s*-?\d+' } | Select-Object -Last 1)
if ([string]::IsNullOrWhiteSpace($rssiLine)) {
    $wifiRssi = 'n/a'
}
elseif ($rssiLine -match 'RSSI:\s*(-?\d+)') {
    $wifiRssi = "$($Matches[1]) dBm"
}
else {
    $wifiRssi = ($rssiLine.Trim() -replace ',', ';')
}

if (-not (Test-Path -LiteralPath $EvidenceDir)) {
    New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
}

$rawTtfbSource = if ($NoRawTune) { 'BoxD Dispatcharr (skipped via -NoRawTune)' } else { 'BoxD Dispatcharr' }
$safeDevice = ($target.name.ToLowerInvariant() -replace '[^a-z0-9]+', '-').Trim('-')
$tagSuffix = if ([string]::IsNullOrWhiteSpace($OutputTag)) { $ServerLabel } else { $OutputTag }
$csvPath = Join-Path $EvidenceDir "$safeDevice-channel-start-$tagSuffix.csv"
$summaryPath = Join-Path $EvidenceDir "$safeDevice-channel-start-$tagSuffix-summary.txt"

$rows = New-Object System.Collections.Generic.List[object]

for ($chIndex = 0; $chIndex -lt $Channels.Count; $chIndex++) {
    $ch = $Channels[$chIndex]
    $chName = if ($chIndex -lt $ChannelNames.Count) { $ChannelNames[$chIndex] } else { '' }

    for ($run = 1; $run -le $Runs; $run++) {
        # 1. streams-guard: nothing may be open above the session baseline.
        $gBefore = Invoke-StreamGuard -Mode 'After' -MaxDelta 0 -WithinSec 1 -BaselineVal $sessionBaseline
        if ($gBefore.ExitCode -ne 0) {
            throw "Refusing open for ch=$ch run=${run}: $($gBefore.Output)"
        }

        # 2. Raw tune (unless -NoRawTune), then back to baseline.
        $rawTtfbMs = $null
        if (-not $NoRawTune) {
            $rawSecStr = ''
            $rawFailed = $false
            try {
                $rawSecStr = (& $rawTuneScript -Channel $ch -NoGuard 2>&1 | Out-String).Trim()
                if ($LASTEXITCODE -ne 0) {
                    $rawFailed = $true
                }
            }
            catch {
                $rawFailed = $true
                $rawSecStr = $_.Exception.Message
            }

            if ($rawFailed) {
                Write-Warning "raw-tune.ps1 failed for channel $ch run ${run}: $rawSecStr"
                # Dispatcharr's connecting timeout is 20s + 3s stop; wait before checking the guard to avoid 429s.
                Start-Sleep -Seconds 22
                $gRecover = Invoke-StreamGuard -Mode 'After' -MaxDelta 0 -WithinSec 10 -BaselineVal $sessionBaseline -SkipThrottle
                if ($gRecover.ExitCode -ne 0) {
                    throw "Guard did not return to baseline after failed raw-tune (ch=$ch run=${run}): $($gRecover.Output)"
                }
                if ($rawSecStr -notmatch 'http=000 rc=28') {
                    throw "raw-tune.ps1 failed for channel $ch run ${run}: $rawSecStr"
                }
            }
            else {
                $rawSec = 0.0
                if (-not [double]::TryParse($rawSecStr, [System.Globalization.NumberStyles]::Float, [System.Globalization.CultureInfo]::InvariantCulture, [ref]$rawSec)) {
                    throw "Unexpected raw-tune output for channel $ch run ${run}: '$rawSecStr'"
                }
                $rawTtfbMs = [math]::Round($rawSec * 1000.0, 2)

                $gBetween = Invoke-StreamGuard -Mode 'After' -MaxDelta 0 -WithinSec 10 -BaselineVal $sessionBaseline
                if ($gBetween.ExitCode -ne 0) {
                    throw "Guard did not return to baseline after raw-tune (ch=$ch run=${run}): $($gBetween.Output)"
                }
            }
        }

        # 3. Launch the tune and collect the live markers.
        Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('logcat', '-c') | Out-Null

        $streamOpened = $false
        $captured = @()
        try {
            if ($hasDeepLink) {
                # Force-stop first so every deep-link open is a fresh launch rather than a warm resume.
                Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'am', 'force-stop', $Package) | Out-Null
                Start-Sleep -Seconds 1
                $uri = "grainwave://livetv/tune/$ch"
                $startRes = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', "'$uri'", '-n', "$Package/$Activity")
                if ($startRes.ExitCode -ne 0) {
                    throw "am start deep link failed: $($startRes.Output)"
                }
            }
            else {
                Invoke-DpadSelectChannel -Dev $target -LocalAdb $AdbPath -Pkg $Package
            }
            $streamOpened = $true

            $deadline = (Get-Date).AddSeconds($TimeoutSec)
            $gotFirstFrame = $false
            while ((Get-Date) -lt $deadline) {
                $logRes = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('logcat', '-d', '-v', 'epoch')
                $captured = Parse-ChannelStartLogcat -LogcatText $logRes.Output
                if ($captured | Where-Object { $_.Marker -eq 'first_frame' }) {
                    $gotFirstFrame = $true
                    break
                }
                Start-Sleep -Milliseconds 500
            }

            if (-not $gotFirstFrame) {
                Write-Warning "No first_frame marker for ch=$ch run=${run} within ${TimeoutSec}s"
            }
            else {
                Start-Sleep -Seconds $PostFrameHoldSec
            }
        }
        finally {
            if ($streamOpened) {
                Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'input', 'keyevent', '4') | Out-Null
                # Wait >3s so Dispatcharr's 3-second idle stop grace window completes before the guard polls.
                Start-Sleep -Seconds 5
            }
        }

        # 4. No leaked stream.
        $gAfter = Invoke-StreamGuard -Mode 'After' -MaxDelta 0 -WithinSec 10 -BaselineVal $sessionBaseline
        if ($gAfter.ExitCode -ne 0) {
            throw "Stream leak detected after ch=$ch run=${run}: $($gAfter.Output)"
        }

        $row = Compute-ChannelStartRow `
            -RunNumber $run `
            -Channel $ch `
            -ChannelName $chName `
            -RawTtfbMs $rawTtfbMs `
            -RawTtfbSource $rawTtfbSource `
            -Markers $captured `
            -BuildVariant $buildVariant `
            -DeviceName $target.name `
            -ServerName $ServerLabel
        $row | Add-Member -NotePropertyName 'WifiRssi' -NotePropertyValue $wifiRssi
        $rows.Add($row)
        $rows | Export-Csv -LiteralPath $csvPath -NoTypeInformation -Encoding UTF8
        Write-Output ("ch={0} run={1} server={2} raw_ms={3} tune_to_first_frame_ms={4} rebuffers={5} markers={6}" -f $ch, $run, $ServerLabel, $row.RawTtfbMs, $row.TuneToFirstFrameMs, $row.Rebuffers, $row.MarkerCount)
    }
}

$rows | Export-Csv -LiteralPath $csvPath -NoTypeInformation -Encoding UTF8

$rawStats = Get-PerfSummary -Values @($rows | ForEach-Object { $_.RawTtfbMs })
$deltaStats = Get-PerfSummary -Values @($rows | ForEach-Object { $_.TuneToFirstFrameMs })
$tuneStats = Get-PerfSummary -Values @($rows | ForEach-Object { $_.TuneStartElapsed })
$ffStats = Get-PerfSummary -Values @($rows | ForEach-Object { $_.FirstFrameElapsed })

$summaryLines = @(
    "device=$($target.name) tier=$($target.tier) package=$Package build=$buildVariant server=$ServerLabel runs_per_ch=$Runs total_opens=$($rows.Count) deep_link=$hasDeepLink"
    "raw_ttfb_ms: count=$($rawStats.Count) median=$($rawStats.Median) p90=$($rawStats.P90) min=$($rawStats.Min) max=$($rawStats.Max) source=$rawTtfbSource"
    "tune_to_first_frame_ms: count=$($deltaStats.Count) median=$($deltaStats.Median) p90=$($deltaStats.P90) min=$($deltaStats.Min) max=$($deltaStats.Max)"
    "tune_start_elapsed_ms: count=$($tuneStats.Count) median=$($tuneStats.Median) p90=$($tuneStats.P90)"
    "first_frame_elapsed_ms: count=$($ffStats.Count) median=$($ffStats.Median) p90=$($ffStats.P90)"
    "wifi_rssi=$wifiRssi"
    "log_tag=LivePerf"
    "csv=$csvPath"
)
if ($target.tier -eq 'emulator') {
    $summaryLines += "NOTE: emulator results are for functional QA only and never count toward T1-T6."
}
[System.IO.File]::WriteAllText($summaryPath, ($summaryLines -join "`r`n") + "`r`n", [System.Text.UTF8Encoding]::new($false))
$summaryLines | ForEach-Object { Write-Output $_ }
exit 0
