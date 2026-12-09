# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Drives Grainwave Live TV perf scenarios, collects `LivePerf` markers from logcat, and writes CSV + median/p90.

.DESCRIPTION
    Ported from the owner's JellyLive device harness (`tools/device/` in JellyfinClient)
    and retargeted to Grainwave.

      package   us.beaconops.grainwave      (the fork's only applicationId - no `.debug` variant)
      activity  org.siloserver.silo.tv.MainTvActivity
      log tag   LivePerf                    (livetv-core/src/main/kotlin/app/grainwave/livetv/player/LivePerf.kt)

    A mark is ONE logcat line on the `LivePerf` tag:

        <name>[ ch=<channelId>][ <key>=<value> ...] <elapsedRealtimeMs>

    e.g. `I LivePerf: tune_start ch=101 5012345` or
    `I LivePerf: multiview_open tiles=4 maxTiles=4 ids=101,102,103,104 6000000`.
    The trailing integer is SystemClock.elapsedRealtime in ms, so two marks in the
    same run give an exact device-side delta with no clock-skew exposure.

    MARKER MAPPING (JellyLive marker this harness used to parse -> Grainwave marker)

      old marker            new marker        status
      --------------------  ----------------  ---------------------------------------------
      channel_ok            tune_start        closest equivalent. Both anchor a zap that was
                                              accepted; tune_start fires before the signed URL
                                              is requested, so it is the earliest anchor.
      channel_first_frame   first_frame       exact equivalent.
      playbackinfo_done     (none)            UNMAPPED. Grainwave has no PlaybackInfo step or
                                              marker: the gateway URL fetch happens inside the
                                              tune and is not marked. playbackinfo /
                                              post-playbackinfo numbers are NOT reproduced.
      guide_open            guide_open        guide entry.
      guide_first_paint     guide_first_paint first channel row layout.
      guide_usable          guide_usable      guide ready for interaction.
      sports_open           sports_open       sports hub entry.
      sports_cards_drawn    sports_ready      first game card placed.
      (no counterpart)      rebuffer, multiview_tile_tune slot=N,
                            multiview_tile_first_frame slot=N,
                            multiview_tile_decoder_error slot=N,
                            multiview_open tiles=N maxTiles=M

    Guide scenarios report first paint (T1) and usable (T2) from guide_open.
    LaunchTotalTimeMs is app launch time, not a guide timing.

    Re-check the marker inventory before trusting the mapping:

        rg -n 'LivePerf\.' livetv-core livetv-tv --glob '*.kt'

    Scenarios: guide-cold, guide-warm, sports, channel-start, multiview.
    The `multiview` scenario has no scripted driver (opening multi-view needs D-pad
    navigation the harness cannot express reliably): it waits for `multiview_open`
    while the operator opens multi-view on the device, then records tiles/maxTiles.
    Use -SelfTest for Pester-free verification of logcat parsing and median/p90 math.
#>
[CmdletBinding()]
param(
    [string]$Device = 'Emulator',

    [ValidateSet('guide-cold', 'guide-warm', 'sports', 'channel-start', 'multiview')]
    [string]$Scenario = 'channel-start',

    [ValidateRange(1, 10000)]
    [int]$Runs = 5,

    [string]$Package = 'us.beaconops.grainwave',

    [string]$Activity = 'org.siloserver.silo.tv.MainTvActivity',

    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence'),

    [string]$DevicesFile = (Join-Path $PSScriptRoot 'devices.json'),

    [int]$TimeoutSec = 30,

    [string]$AdbPath = $(if ($env:ADB_PATH) { $env:ADB_PATH } else { 'adb' }),

    [switch]$SelfTest
)

$ErrorActionPreference = 'Continue'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

function Parse-PerfLogcat {
    param([string]$LogcatText)

    $markers = New-Object System.Collections.Generic.List[object]
    if ([string]::IsNullOrWhiteSpace($LogcatText)) {
        return @()
    }

    foreach ($line in ($LogcatText -split "`r?`n")) {
        # logcat -v epoch prefix, e.g. `1796012345.678  1234  5678 I ...`
        $epochMs = $null
        if ($line -match '^\s*(\d+)\.(\d{3})\s+\d+\s+\d+\s+[A-Z]\s+') {
            $epochMs = ([long]$Matches[1]) * 1000L + ([long]$Matches[2])
        }

        # Threadtime `I LivePerf: ...`, brief `I/LivePerf( 1234): ...`, raw `LivePerf: ...`
        if ($line -notmatch 'LivePerf(?:\s*\(\s*\d+\s*\))?\s*:\s*(?<rest>.*)$') {
            continue
        }
        $rest = $Matches['rest']
        if ($rest -notmatch '^(?<name>[A-Za-z0-9_.-]+)(?<detail>(?:\s+[^\s=]+=\S+)*)\s+(?<ms>\d+)\s*$') {
            continue
        }

        $detail = $Matches['detail'].Trim()
        $markerName = $Matches['name']
        $markMs = [long]$Matches['ms']
        $channelId = $null
        if ($detail -match '(?:^|\s)ch=(-?\d+)') { $channelId = [int]$Matches[1] }
        $tiles = $null
        if ($detail -match '(?:^|\s)tiles=(\d+)') { $tiles = [int]$Matches[1] }
        $maxTiles = $null
        if ($detail -match '(?:^|\s)maxTiles=(\d+)') { $maxTiles = [int]$Matches[1] }

        $markers.Add([pscustomobject]@{
            Marker            = $markerName
            Detail            = $detail
            ChannelId         = $channelId
            Tiles             = $tiles
            MaxTiles          = $maxTiles
            ElapsedRealtimeMs = $markMs
            EpochMs           = $epochMs
        })
    }
    return ,$markers.ToArray()
}

function Get-LaunchTotalTimeMs {
    param([string]$Text)

    if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
    if ($Text -match '(?m)^\s*TotalTime:\s*(\d+)\s*$') { return [long]$Matches[1] }
    if ($Text -match '(?m)^\s*WaitTime:\s*(\d+)\s*$') { return [long]$Matches[1] }
    return $null
}

function Compute-ScenarioRun {
    param(
        [string]$ScenarioName,
        [object[]]$Markers,
        [int]$RunNumber,
        [Nullable[long]]$LaunchTotalTimeMs
    )
    $byName = @{}
    foreach ($m in $Markers) {
        if (-not $byName.ContainsKey($m.Marker)) {
            $byName[$m.Marker] = $m
        }
    }

    $row = [pscustomobject]@{
        Run                 = $RunNumber
        Scenario            = $ScenarioName
        PrimaryMetric       = ''
        PrimaryMs           = $null
        LaunchTotalTimeMs   = $LaunchTotalTimeMs
        FirstFrameMs        = $null
        GuideFirstPaintMs   = $null
        GuideUsableMs       = $null
        SportsReadyMs       = $null
        SportsReadyElapsed  = $null
        Tiles               = $null
        MaxTiles            = $null
        MarkerCount         = $Markers.Count
    }

    switch ($ScenarioName) {
        { $_ -in @('guide-cold', 'guide-warm') } {
            $row.PrimaryMetric = 'guide_first_paint_ms'
            if ($byName.ContainsKey('guide_open')) {
                $open = [long]$byName['guide_open'].ElapsedRealtimeMs
                if ($byName.ContainsKey('guide_first_paint')) {
                    $row.GuideFirstPaintMs = [double]([long]$byName['guide_first_paint'].ElapsedRealtimeMs - $open)
                    $row.PrimaryMs = $row.GuideFirstPaintMs
                }
                if ($byName.ContainsKey('guide_usable')) {
                    $row.GuideUsableMs = [double]([long]$byName['guide_usable'].ElapsedRealtimeMs - $open)
                }
            }
        }
        'sports' {
            $row.PrimaryMetric = 'sports_ready_ms'
            if ($byName.ContainsKey('sports_ready')) {
                $row.SportsReadyElapsed = [long]$byName['sports_ready'].ElapsedRealtimeMs
                if ($byName.ContainsKey('sports_open')) {
                    $row.SportsReadyMs = [double]($row.SportsReadyElapsed - [long]$byName['sports_open'].ElapsedRealtimeMs)
                    $row.PrimaryMs = $row.SportsReadyMs
                }
            }
        }
        'channel-start' {
            $row.PrimaryMetric = 'first_frame_ms'
            if ($byName.ContainsKey('tune_start') -and $byName.ContainsKey('first_frame')) {
                $tune = [long]$byName['tune_start'].ElapsedRealtimeMs
                $ff = [long]$byName['first_frame'].ElapsedRealtimeMs
                $row.FirstFrameMs = [double]($ff - $tune)
                $row.PrimaryMs = $row.FirstFrameMs
            }
        }
        'multiview' {
            $row.PrimaryMetric = 'max_tiles'
            if ($byName.ContainsKey('multiview_open')) {
                $open = $byName['multiview_open']
                $row.Tiles = $open.Tiles
                $row.MaxTiles = $open.MaxTiles
                if ($null -ne $open.MaxTiles) { $row.PrimaryMs = [double]$open.MaxTiles }
            }
        }
    }
    return $row
}

function Get-LinearPercentile {
    param(
        [double[]]$Values,
        [double]$Percentile
    )
    $valid = @($Values | Where-Object { $null -ne $_ } | Sort-Object)
    if ($valid.Count -eq 0) {
        return $null
    }
    if ($valid.Count -eq 1) {
        return [math]::Round($valid[0], 2)
    }
    $pos = ($Percentile / 100.0) * ($valid.Count - 1)
    $lo = [int][math]::Floor($pos)
    $hi = [int][math]::Ceiling($pos)
    if ($lo -eq $hi) {
        return [math]::Round($valid[$lo], 2)
    }
    $frac = $pos - $lo
    $interp = $valid[$lo] + ($valid[$hi] - $valid[$lo]) * $frac
    return [math]::Round($interp, 2)
}

function Get-PerfSummary {
    param([object[]]$Values)
    $valid = @($Values | Where-Object { $null -ne $_ } | Sort-Object)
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

function Format-PerfSummary {
    param([string]$Metric, [object]$Stats)
    if ($Stats.Count -eq 0) { return "metric=$Metric valid=0 NO DATA" }
    return "metric=$Metric valid=$($Stats.Count) median_ms=$($Stats.Median) p90_ms=$($Stats.P90) min_ms=$($Stats.Min) max_ms=$($Stats.Max)"
}

function Invoke-PerfSelfTest {
    # Threadtime format, the shape `adb logcat -d -s LivePerf:I` prints.
    $logA = @"
08-12 14:00:01.000  1000  1000 I LivePerf: tune_start ch=101 5000000
08-12 14:00:03.400  1000  1000 I LivePerf: first_frame ch=101 5003400
"@
    $runA = Compute-ScenarioRun -ScenarioName 'channel-start' -Markers (Parse-PerfLogcat -LogcatText $logA) -RunNumber 1
    if ($runA.FirstFrameMs -ne 3400 -or $runA.PrimaryMs -ne 3400) {
        throw "SelfTest failed on channel-start delta: $($runA | ConvertTo-Json -Compress)"
    }

    # Brief format with a pid in parentheses and a different channel.
    $logB = @"
I/LivePerf( 1001): tune_start ch=102 2000000
I/LivePerf( 1001): first_frame ch=102 2001250
"@
    $runB = Compute-ScenarioRun -ScenarioName 'channel-start' -Markers (Parse-PerfLogcat -LogcatText $logB) -RunNumber 2
    if ($runB.FirstFrameMs -ne 1250) {
        throw "SelfTest failed on brief-format delta: $($runB | ConvertTo-Json -Compress)"
    }

    # Raw tag-without-level format still parses.
    $logC = @"
LivePerf: tune_start ch=103 1000
LivePerf: first_frame ch=103 1420
"@
    $runC = Compute-ScenarioRun -ScenarioName 'channel-start' -Markers (Parse-PerfLogcat -LogcatText $logC) -RunNumber 3
    if ($runC.FirstFrameMs -ne 420) {
        throw "SelfTest failed on raw-format delta: $($runC | ConvertTo-Json -Compress)"
    }

    $guideMarkers = Parse-PerfLogcat -LogcatText "LivePerf: guide_open 1000`nLivePerf: guide_first_paint 1250`nLivePerf: guide_usable 1600"
    foreach ($scenario in @('guide-cold', 'guide-warm')) {
        $guideRun = Compute-ScenarioRun -ScenarioName $scenario -Markers $guideMarkers -RunNumber 1
        if ($guideRun.PrimaryMs -ne 250 -or $guideRun.GuideUsableMs -ne 600) {
            throw "SelfTest failed on guide mapping: $($guideRun | ConvertTo-Json -Compress)"
        }
    }
    $sportsMarkers = Parse-PerfLogcat -LogcatText "LivePerf: sports_open 6999000`nLivePerf: sports_ready 7000000"
    $sportsRun = Compute-ScenarioRun -ScenarioName 'sports' -Markers $sportsMarkers -RunNumber 1
    if ($sportsRun.SportsReadyElapsed -ne 7000000 -or $sportsRun.PrimaryMs -ne 1000) {
        throw "SelfTest failed on sports mapping: $($sportsRun | ConvertTo-Json -Compress)"
    }

    # multiview_open carries tiles/maxTiles in the mark name's detail fields.
    $mvMarkers = Parse-PerfLogcat -LogcatText @"
1796012340.100  1234  5678 I LivePerf: multiview_open tiles=4 maxTiles=4 ids=101,102,103,104 6000000
1796012340.900  1234  5678 I LivePerf: multiview_tile_first_frame slot=0 ch=101 6000900
"@
    $mvRun = Compute-ScenarioRun -ScenarioName 'multiview' -Markers $mvMarkers -RunNumber 1
    if ($mvRun.Tiles -ne 4 -or $mvRun.MaxTiles -ne 4 -or $mvRun.MarkerCount -ne 2 -or $null -eq $mvMarkers[0].EpochMs) {
        throw "SelfTest failed on multiview mapping: $($mvRun | ConvertTo-Json -Compress)"
    }

    # A mark with no channel id keeps ChannelId null.
    $noChannel = Parse-PerfLogcat -LogcatText '08-12 14:05:00.000  1000  1000 I LivePerf: rebuffer 12345'
    if ($noChannel.Count -ne 1 -or $null -ne $noChannel[0].ChannelId -or $noChannel[0].ElapsedRealtimeMs -ne 12345) {
        throw "SelfTest failed on channel-less mark: $($noChannel | ConvertTo-Json -Compress)"
    }

    # `am start -W` total time.
    $launch = Get-LaunchTotalTimeMs -Text "Starting: Intent { cmp=us.beaconops.grainwave/org.siloserver.silo.tv.MainTvActivity }`nStatus: ok`nActivity: us.beaconops.grainwave/org.siloserver.silo.tv.MainTvActivity`nTotalTime: 812`nWaitTime: 815"
    if ($launch -ne 812) {
        throw "SelfTest failed on am start -W TotalTime parse: $launch"
    }

    # Missing marker must stay null rather than throw.
    $missing = Compute-ScenarioRun -ScenarioName 'channel-start' -Markers (Parse-PerfLogcat -LogcatText '08-12 14:00:01.000  1000  1000 I LivePerf: tune_start ch=101 1000') -RunNumber 1
    if ($null -ne $missing.PrimaryMs) {
        throw "SelfTest failed: missing first_frame should yield null"
    }
    $missingGuide = Compute-ScenarioRun -ScenarioName 'guide-cold' -Markers @() -RunNumber 1 -LaunchTotalTimeMs 1200
    $emptyStats = Get-PerfSummary -Values @($missingGuide.PrimaryMs, $null)
    if ($emptyStats.Count -ne 0 -or (Format-PerfSummary -Metric 'guide_first_paint_ms' -Stats $emptyStats) -notmatch 'valid=0 NO DATA') {
        throw 'SelfTest failed: launch-only runs must report NO DATA'
    }

    # usable-equivalent series: 1000, 1500, 2000, 2500, 3500 -> median 2000, p90 3100
    $stats = Get-PerfSummary -Values @(1000, 1500, 2000, 2500, 3500)
    if ($stats.Count -ne 5 -or $stats.Median -ne 2000 -or $stats.P90 -ne 3100) {
        throw "SelfTest failed on stats: $($stats | ConvertTo-Json -Compress)"
    }

    Write-Output "perf-markers.ps1 SelfTest PASSED (guide 250/600ms, sports 1000ms, channel 3400/1250/420ms, multiview tiles=4 maxTiles=4, launch=812ms, median=2000ms p90=3100ms)"
}

if ($SelfTest) {
    try {
        Invoke-PerfSelfTest
        exit 0
    }
    catch {
        [Console]::Error.WriteLine($_.Exception.Message)
        exit 1
    }
}

if (-not (Test-Path -LiteralPath $DevicesFile)) {
    [Console]::Error.WriteLine("devices.json not found at $DevicesFile")
    exit 1
}

$devices = @((Get-Content -LiteralPath $DevicesFile -Raw -Encoding UTF8) | ConvertFrom-Json)
$target = $devices | Where-Object { $_.name -eq $Device } | Select-Object -First 1
if ($null -eq $target) {
    [Console]::Error.WriteLine("Device '$Device' not found in $DevicesFile")
    exit 1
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

if ($target.tier -eq 'real-phone' -and -not $PSBoundParameters.ContainsKey('Activity')) {
    $Activity = 'org.siloserver.silo.android.MainActivity'
}

function Invoke-CheckedAdb {
    param([string[]]$Arguments)
    $response = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs $Arguments
    if ($response.ExitCode -ne 0) { throw "adb $($Arguments -join ' ') failed: $($response.Output)" }
    return $response.Output
}

function Send-PerfKey {
    param([int]$KeyCode)
    Invoke-CheckedAdb @('shell', 'input', 'keyevent', "$KeyCode") | Out-Null
}

function Get-PerfUi {
    # Delete the old file first: uiautomator can fail to reach idle without a useful exit code.
    for ($attempt = 0; $attempt -lt 3; $attempt++) {
        Invoke-CheckedAdb @('shell', 'rm', '-f', '/sdcard/perf-markers-ui.xml') | Out-Null
        $dump = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'uiautomator', 'dump', '/sdcard/perf-markers-ui.xml')
        if ($dump.ExitCode -eq 0 -and $dump.Output -match 'dumped to') {
            $content = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'cat', '/sdcard/perf-markers-ui.xml')
            if ($content.ExitCode -eq 0) {
                try { return [xml]$content.Output } catch { }
            }
        }
        Start-Sleep -Milliseconds 500
    }
    return $null
}

function Find-PerfNode {
    param([xml]$Tree, [string]$Label)
    foreach ($node in $Tree.SelectNodes('//node')) {
        if ($node.GetAttribute('text') -eq $Label -or $node.GetAttribute('content-desc') -eq $Label) { return $node }
    }
    return $null
}

function Get-PerfCenter {
    param([System.Xml.XmlElement]$Node)
    if ($Node.GetAttribute('bounds') -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        return [pscustomobject]@{ X = [int](([int]$Matches[1] + [int]$Matches[3]) / 2); Y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2) }
    }
    throw 'UI node has invalid bounds'
}

function Wait-PerfNode {
    param([string]$Label)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $tree = Get-PerfUi
        if ($tree) {
            $node = Find-PerfNode -Tree $tree -Label $Label
            if ($node) { return $node }
        }
        Start-Sleep -Milliseconds 300
    }
    throw "Timed out waiting for '$Label' in UI"
}

function Select-PerfTab {
    param([string]$Label, [switch]$ClearLog)
    if ($target.tier -eq 'real-phone') {
        $node = Wait-PerfNode -Label $Label
        $center = Get-PerfCenter -Node $node
        if ($ClearLog) { Invoke-CheckedAdb @('logcat', '-c') | Out-Null }
        Invoke-CheckedAdb @('shell', 'input', 'tap', "$($center.X)", "$($center.Y)") | Out-Null
        return
    }
    # Walk toward the visible target, as gate53 does, verifying focus before OK.
    for ($step = 0; $step -lt 24; $step++) {
        $tree = Get-PerfUi
        if (-not $tree) { continue }
        $node = Find-PerfNode -Tree $tree -Label $Label
        if (-not $node) { Start-Sleep -Milliseconds 300; continue }
        $center = Get-PerfCenter -Node $node
        $focusedNodes = @($tree.SelectNodes('//node[@focused="true"]'))
        $focused = if ($focusedNodes.Count) { $focusedNodes[-1] } else { $null }
        if ($focused -and $focused.GetAttribute('bounds') -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            $x1 = [int]$Matches[1]; $y1 = [int]$Matches[2]; $x2 = [int]$Matches[3]; $y2 = [int]$Matches[4]
            if ($center.X -ge $x1 -and $center.X -le $x2 -and $center.Y -ge $y1 -and $center.Y -le $y2) {
                if ($ClearLog) { Invoke-CheckedAdb @('logcat', '-c') | Out-Null }
                Send-PerfKey 23
                return
            }
            $keyCode = if ($center.Y -lt $y1) { 19 } elseif ($center.Y -gt $y2) { 20 } elseif ($center.X -gt $x2) { 22 } else { 21 }
        } else { $keyCode = 19 }
        Send-PerfKey $keyCode
    }
    throw "Could not focus '$Label' with D-pad"
}

function Start-PerfHome {
    Send-PerfKey 224
    Send-PerfKey 3
    Invoke-CheckedAdb @('shell', 'am', 'force-stop', $Package) | Out-Null
    $launchText = Invoke-CheckedAdb @('shell', 'am', 'start', '-W', '-n', "$Package/$Activity")
    if ($launchText -notmatch 'Status:\s*ok') { throw "Launch failed: $launchText" }
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $resumed = $false
    while ((Get-Date) -lt $deadline) {
        $activityState = Invoke-CheckedAdb @('shell', 'dumpsys', 'activity', 'activities')
        if ($activityState -match "(?m)(mResumedActivity|topResumedActivity).*?$([regex]::Escape($Package))/.*?$([regex]::Escape(($Activity -split '\.')[-1]))") { $resumed = $true; break }
        Start-Sleep -Milliseconds 300
    }
    if (-not $resumed) { throw "Timed out waiting for resumed activity $Activity" }
    Wait-PerfNode -Label 'Home' | Out-Null
    return (Get-LaunchTotalTimeMs -Text $launchText)
}

function Return-PerfHome {
    if ($target.tier -eq 'real-phone') {
        Send-PerfKey 4
        Wait-PerfNode -Label 'Home' | Out-Null
    } else {
        Select-PerfTab -Label 'Home'
    }
    Wait-PerfNode -Label 'Live TV' | Out-Null
}

if (-not (Test-Path -LiteralPath $EvidenceDir)) {
    New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
}

# Record Wi-Fi RSSI next to every measurement run; results are compared per network.
$wifiOut = (Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('shell', 'dumpsys wifi | grep -i RSSI')).Output
$rssiLine = (($wifiOut -split "`r?`n") | Where-Object { $_ -match 'RSSI' } | Select-Object -First 1)
$wifiRssi = if ([string]::IsNullOrWhiteSpace($rssiLine)) { 'n/a' } else { ($rssiLine.Trim() -replace ',', ';') }

$expectedEndMarker = switch ($Scenario) {
    'guide-cold'    { 'guide_usable' }
    'guide-warm'    { 'guide_usable' }
    'sports'        { 'sports_ready' }
    'channel-start' { 'first_frame' }
    'multiview'     { 'multiview_open' }
}

if ($Scenario -eq 'multiview') {
    Write-Output 'multiview has no scripted driver: open multi-view on the device now; waiting for the multiview_open mark.'
}

$runRows = New-Object System.Collections.Generic.List[object]

for ($run = 1; $run -le $Runs; $run++) {
    $launchTotal = $null
    $navigationOk = $true
    try {
        switch ($Scenario) {
            { $_ -in @('guide-cold', 'guide-warm', 'sports') } {
                $launchTotal = Start-PerfHome
                if ($Scenario -eq 'guide-warm') {
                    Select-PerfTab -Label 'Live TV'
                    Wait-PerfNode -Label 'Guide' | Out-Null
                    Return-PerfHome
                }
                if ($Scenario -eq 'sports') {
                    Select-PerfTab -Label 'Live TV'
                    Wait-PerfNode -Label 'Sports' | Out-Null
                    Select-PerfTab -Label 'Sports' -ClearLog
                } else {
                    Select-PerfTab -Label 'Live TV' -ClearLog
                }
            }
            'channel-start' {
                Invoke-CheckedAdb @('logcat', '-c') | Out-Null
                Send-PerfKey 23
            }
            'multiview' { Invoke-CheckedAdb @('logcat', '-c') | Out-Null }
        }
    } catch {
        $navigationOk = $false
        [Console]::Error.WriteLine("Run ${run}: $($_.Exception.Message)")
    }

    $capturedMarkers = @()
    if (-not $navigationOk) {
        # Keep this run invalid, rather than reusing markers from a previous open.
    } elseif ($null -eq $expectedEndMarker) {
        Start-Sleep -Milliseconds 500
        $logRes = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('logcat', '-d', '-s', 'LivePerf:I')
        $capturedMarkers = Parse-PerfLogcat -LogcatText $logRes.Output
    }
    else {
        $deadline = (Get-Date).AddSeconds($TimeoutSec)
        while ((Get-Date) -lt $deadline) {
            $logRes = Invoke-TargetAdb -Dev $target -LocalAdb $AdbPath -DevAdbArgs @('logcat', '-d', '-s', 'LivePerf:I')
            $capturedMarkers = Parse-PerfLogcat -LogcatText $logRes.Output
            if ($capturedMarkers | Where-Object { $_.Marker -eq $expectedEndMarker }) {
                break
            }
            Start-Sleep -Milliseconds 500
        }
    }

    $row = Compute-ScenarioRun -ScenarioName $Scenario -Markers $capturedMarkers -RunNumber $run -LaunchTotalTimeMs $launchTotal
    $row | Add-Member -NotePropertyName 'Device' -NotePropertyValue $target.name
    $row | Add-Member -NotePropertyName 'Tier' -NotePropertyValue $(if ($target.tier) { $target.tier } else { 'unknown' })
    $row | Add-Member -NotePropertyName 'WifiRssi' -NotePropertyValue $wifiRssi
    $runRows.Add($row)
}

$safeDevice = ($target.name.ToLowerInvariant() -replace '[^a-z0-9]+', '-').Trim('-')
$csvPath = Join-Path $EvidenceDir "$safeDevice-$Scenario-perf.csv"
$summaryPath = Join-Path $EvidenceDir "$safeDevice-$Scenario-perf-summary.txt"

$runRows | Select-Object Run, Device, Tier, Scenario, PrimaryMetric, PrimaryMs, LaunchTotalTimeMs, GuideFirstPaintMs, GuideUsableMs, FirstFrameMs, SportsReadyMs, SportsReadyElapsed, Tiles, MaxTiles, MarkerCount, WifiRssi |
    Export-Csv -LiteralPath $csvPath -NoTypeInformation -Encoding UTF8

$stats = Get-PerfSummary -Values @($runRows | ForEach-Object { $_.PrimaryMs })
$summaryLines = @(
    "device=$($target.name) tier=$($target.tier) scenario=$Scenario runs=$Runs valid=$($stats.Count) package=$Package"
    (Format-PerfSummary -Metric $runRows[0].PrimaryMetric -Stats $stats)
    "wifi_rssi=$wifiRssi"
    "log_tag=LivePerf"
    "csv=$csvPath"
)

if ($Scenario -in @('guide-cold', 'guide-warm')) {
    $usableStats = Get-PerfSummary -Values @($runRows | ForEach-Object { $_.GuideUsableMs })
    $summaryLines += Format-PerfSummary -Metric 'guide_usable_ms' -Stats $usableStats
}
if ($target.tier -eq 'emulator') {
    $summaryLines += "NOTE: emulator results are for functional QA only and never count toward T1-T6."
}
[System.IO.File]::WriteAllText($summaryPath, ($summaryLines -join "`r`n") + "`r`n", [System.Text.UTF8Encoding]::new($false))

$summaryLines | ForEach-Object { Write-Output $_ }
if ($stats.Count -eq 0) { exit 1 }
exit 0
