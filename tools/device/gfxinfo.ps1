# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Measures UI jank via `dumpsys gfxinfo <pkg>` during paced DPAD input.

.DESCRIPTION
    Ported from the owner's JellyLive device harness (`tools/device/` in
    JellyfinClient) and retargeted to Grainwave (package us.beaconops.grainwave,
    the fork's only applicationId; there is no `.debug` variant). This is the T3
    scroll-jank measurement (target <= 5% janky over 60 rows).

    Resets gfxinfo counters, sends separate key events from one device-side shell
    loop with 150 ms pacing, and reads frame counts, percentiles and slow-frame counters.
    Use -SelfTest to verify parser logic on canned output without ADB.
#>
[CmdletBinding()]
param(
    [string]$Device = 'Emulator',
    [string]$Package = 'us.beaconops.grainwave',
    [int]$KeyCount = 60,
    [int]$KeyCode = 20,
    [string]$DevicesFile = (Join-Path $PSScriptRoot 'devices.json'),
    [string]$AdbPath = $(if ($env:ADB_PATH) { $env:ADB_PATH } else { 'adb' }),
    [switch]$SelfTest
)

$ErrorActionPreference = 'Continue'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

function Parse-GfxInfoOutput {
    param(
        [string]$Text,
        [string]$PackageName
    )
    $totalFrames = $null
    if ($Text -match '(?im)Total frames rendered:\s*(\d+)') {
        $totalFrames = [int]$Matches[1]
    }

    $jankyFrames = $null
    $jankyPct = $null
    if ($Text -match '(?im)Janky frames:\s*(\d+)\s*\(([\d.]+)%\)') {
        $jankyFrames = [int]$Matches[1]
        $jankyPct = [double]$Matches[2]
    }

    $metrics = @{}
    foreach ($name in @('50th percentile', '90th percentile', '95th percentile', '99th percentile', 'Number Missed Vsync', 'Number Slow UI thread', 'Number Slow bitmap uploads', 'Number Slow issue draw commands')) {
        $metrics[$name] = $null
        if ($Text -match "(?im)^\s*$([regex]::Escape($name)):\s*(\d+)(?:ms)?\s*$") {
            $metrics[$name] = [int]$Matches[1]
        }
    }

    $errorMessage = $null
    if ([string]::IsNullOrWhiteSpace($Text) -or $Text -match '(?im)^\s*No process found for:') {
        $errorMessage = "package not running: $PackageName"
    } elseif ($null -eq $totalFrames -or $null -eq $jankyPct -or $null -eq $metrics['95th percentile']) {
        $errorMessage = "gfxinfo counters missing for $PackageName"
    }
    return [pscustomobject]@{
        Running         = $null -eq $errorMessage
        TotalFrames     = $totalFrames
        JankyFrames     = $jankyFrames
        JankyPercent    = $jankyPct
        Percentile50Ms  = $metrics['50th percentile']
        Percentile90Ms  = $metrics['90th percentile']
        Percentile95Ms  = $metrics['95th percentile']
        Percentile99Ms  = $metrics['99th percentile']
        MissedVsync     = $metrics['Number Missed Vsync']
        SlowUiThread    = $metrics['Number Slow UI thread']
        SlowBitmap      = $metrics['Number Slow bitmap uploads']
        SlowDraw        = $metrics['Number Slow issue draw commands']
        Error           = $errorMessage
    }
}

function Invoke-GfxInfoSelfTest {
    $canned = @"
Applications Graphics Acceleration Info:
Uptime: 999111 Realtime: 999111

** Graphics info for pid 3120 [us.beaconops.grainwave] **

Stats since: 990000000ns
Total frames rendered: 120
Janky frames: 6 (5.00%)
Janky frames (legacy): 4 (3.33%)
50th percentile: 7ms
90th percentile: 11ms
95th percentile: 14ms
99th percentile: 22ms
Number Missed Vsync: 1
Number Slow UI thread: 2
Number Slow bitmap uploads: 3
Number Slow issue draw commands: 4
"@
    $r = Parse-GfxInfoOutput -Text $canned -PackageName 'us.beaconops.grainwave'
    if (-not $r.Running -or $r.TotalFrames -ne 120 -or $r.JankyFrames -ne 6 -or $r.JankyPercent -ne 5.0 -or $r.Percentile50Ms -ne 7 -or $r.Percentile90Ms -ne 11 -or $r.Percentile95Ms -ne 14 -or $r.Percentile99Ms -ne 22 -or $r.MissedVsync -ne 1 -or $r.SlowUiThread -ne 2 -or $r.SlowBitmap -ne 3 -or $r.SlowDraw -ne 4) {
        throw "SelfTest failed on canned gfxinfo output: $($r | ConvertTo-Json -Compress)"
    }

    $missing = Parse-GfxInfoOutput -Text 'No process found for: com.example.missing' -PackageName 'com.example.missing'
    if ($missing.Running -or $missing.Error -notmatch 'package not running') {
        throw "SelfTest failed on missing package: $($missing | ConvertTo-Json -Compress)"
    }

    Write-Output "gfxinfo.ps1 SelfTest PASSED (total=120, janky=6/5.0%, p95=14ms)"
}

if ($SelfTest) {
    try {
        Invoke-GfxInfoSelfTest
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

if ($KeyCount -lt 1 -or $KeyCode -lt 0) {
    [Console]::Error.WriteLine('KeyCount must be positive and KeyCode must be non-negative')
    exit 1
}
$inputLoop = "i=0; while [ `$i -lt $KeyCount ]; do input keyevent $KeyCode || exit 1; i=`$((i+1)); sleep 0.15; done"
$gfxText = $null

if ($target.tier -eq 'emulator' -or $target.sshHost) {
    $sshTarget = if ($target.sshHost) { $target.sshHost } elseif ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }
    $remoteAdb = if ($target.adbPath) { $target.adbPath } else { 'adb' }
    $serial = if ($target.serial) { $target.serial } else { 'emulator-5554' }

    $remoteScript = @"
`$ErrorActionPreference = 'Continue'
& '$remoteAdb' -s '$serial' shell dumpsys gfxinfo '$Package' reset | Out-Null
if (`$LASTEXITCODE -ne 0) { exit 1 }
& '$remoteAdb' -s '$serial' shell '$inputLoop' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit 1 }
Start-Sleep -Milliseconds 300
& '$remoteAdb' -s '$serial' shell dumpsys gfxinfo '$Package' 2>&1
exit `$LASTEXITCODE
"@
    $enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($remoteScript))
    $out = & ssh -o BatchMode=yes -o ConnectTimeout=20 $sshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $enc" 2>&1
    $gfxText = ($out -join "`n")
}
else {
    $localAdb = if ($target.adbPath) { $target.adbPath } else { $AdbPath }
    $serial = if ($target.adbPort) { "$($target.ip):$($target.adbPort)" } elseif ($target.serial) { $target.serial } else { $null }
    if (-not $serial) {
        [Console]::Error.WriteLine("Device '$Device' has neither adbPort nor serial configured in $DevicesFile")
        exit 1
    }
    if (-not (Test-Path -LiteralPath $localAdb)) {
        [Console]::Error.WriteLine("Local adb.exe not found at $localAdb")
        exit 1
    }
    & $localAdb -s $serial shell dumpsys gfxinfo $Package reset 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { [Console]::Error.WriteLine('gfxinfo reset failed'); exit 1 }
    & $localAdb -s $serial shell $inputLoop 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { [Console]::Error.WriteLine('Device input loop failed'); exit 1 }
    Start-Sleep -Milliseconds 300
    $out = & $localAdb -s $serial shell dumpsys gfxinfo $Package 2>&1
    $gfxText = ($out -join "`n")
}

$parsed = Parse-GfxInfoOutput -Text $gfxText -PackageName $Package
if (-not $parsed.Running) {
    [Console]::Error.WriteLine($parsed.Error)
    exit 1
}

Write-Output "device=$($target.name) package=$Package total_frames=$($parsed.TotalFrames) janky_frames=$($parsed.JankyFrames) janky_pct=$($parsed.JankyPercent)% p50_ms=$($parsed.Percentile50Ms) p90_ms=$($parsed.Percentile90Ms) p95_ms=$($parsed.Percentile95Ms) p99_ms=$($parsed.Percentile99Ms) missed_vsync=$($parsed.MissedVsync) slow_ui_thread=$($parsed.SlowUiThread) slow_bitmap=$($parsed.SlowBitmap) slow_draw=$($parsed.SlowDraw)"
exit 0
