# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Runs `dumpsys meminfo <package>` and parses TOTAL PSS (KB).

.DESCRIPTION
    Ported from the owner's JellyLive device harness (`tools/device/` in
    JellyfinClient) and retargeted to Grainwave: the package is
    us.beaconops.grainwave, which is the only applicationId the fork produces
    (there is no `.debug` variant, unlike JellyLive).

    Supports physical devices (local adb, USB serial or wireless ip:port) and the
    emulator (adb over SSH), resolved via tools/device/devices.json. Exits
    non-zero with "package not running" when the target package has no active
    process. Use -SelfTest to verify parsing and absent-package handling on canned
    text without ADB. T4 uses this during single-stream playback.
#>
[CmdletBinding()]
param(
    [string]$Device = 'Emulator',
    [string]$Package = 'us.beaconops.grainwave',
    [string]$DevicesFile = (Join-Path $PSScriptRoot 'devices.json'),
    [string]$AdbPath = $(if ($env:ADB_PATH) { $env:ADB_PATH } else { 'adb' }),
    [switch]$SelfTest
)

$ErrorActionPreference = 'Continue'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

function Parse-MemInfoOutput {
    param(
        [string]$Text,
        [string]$PackageName
    )
    if ([string]::IsNullOrWhiteSpace($Text) -or $Text -match '(?im)^\s*No process found for:') {
        return [pscustomobject]@{
            Running    = $false
            TotalPssKb = $null
            TotalPssMb = $null
            Error      = "package not running: $PackageName"
        }
    }

    if ($Text -match '(?im)TOTAL\s+PSS:\s*(\d+)') {
        $kb = [int]$Matches[1]
        return [pscustomobject]@{
            Running    = $true
            TotalPssKb = $kb
            TotalPssMb = [math]::Round($kb / 1024.0, 2)
            Error      = $null
        }
    }

    if ($Text -match '(?im)^\s*TOTAL\s+(\d+)\b') {
        $kb = [int]$Matches[1]
        return [pscustomobject]@{
            Running    = $true
            TotalPssKb = $kb
            TotalPssMb = [math]::Round($kb / 1024.0, 2)
            Error      = $null
        }
    }

    return [pscustomobject]@{
        Running    = $false
        TotalPssKb = $null
        TotalPssMb = $null
        Error      = "package not running: $PackageName"
    }
}

function Invoke-MemInfoSelfTest {
    $cannedSummary = @"
Applications Memory Usage (in Kilobytes):
Uptime: 123456 Realtime: 123456

** MEMINFO in pid 4512 [us.beaconops.grainwave] **
                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap
                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free
                ------   ------   ------   ------   ------   ------   ------   ------
  Native Heap    45120    45000       12        0    47000    65536    51200    14336
        TOTAL   184320   140100    22100        0   245000   120000    98000    22000

 App Summary
                       Pss(KB)                        Rss(KB)
                        ------                         ------
           Java Heap:    32000                          40000
         Native Heap:    45120                          47000
           TOTAL PSS:   184320            TOTAL RSS:   245000
"@
    $r1 = Parse-MemInfoOutput -Text $cannedSummary -PackageName 'us.beaconops.grainwave'
    if (-not $r1.Running -or $r1.TotalPssKb -ne 184320 -or $r1.TotalPssMb -ne 180) {
        throw "SelfTest failed on canned summary: $($r1 | ConvertTo-Json -Compress)"
    }

    $cannedTableOnly = @"
** MEMINFO in pid 999 [us.beaconops.grainwave] **
        TOTAL   102400    80000    10000        0   150000
"@
    $r2 = Parse-MemInfoOutput -Text $cannedTableOnly -PackageName 'us.beaconops.grainwave'
    if (-not $r2.Running -or $r2.TotalPssKb -ne 102400 -or $r2.TotalPssMb -ne 100) {
        throw "SelfTest failed on canned table-only output: $($r2 | ConvertTo-Json -Compress)"
    }

    $cannedMissing = "No process found for: com.example.notinstalled"
    $r3 = Parse-MemInfoOutput -Text $cannedMissing -PackageName 'com.example.notinstalled'
    if ($r3.Running -or $r3.Error -notmatch 'package not running') {
        throw "SelfTest failed on missing package output: $($r3 | ConvertTo-Json -Compress)"
    }

    Write-Output "meminfo.ps1 SelfTest PASSED (summary=184320KB, table=102400KB, absent='package not running')"
}

if ($SelfTest) {
    try {
        Invoke-MemInfoSelfTest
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

$dumpsysText = $null
if ($target.tier -eq 'emulator' -or $target.sshHost) {
    $sshTarget = if ($target.sshHost) { $target.sshHost } elseif ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }
    $remoteAdb = if ($target.adbPath) { $target.adbPath } else { 'adb' }
    $serial = if ($target.serial) { $target.serial } else { 'emulator-5554' }

    $remoteScript = @"
`$ErrorActionPreference = 'Continue'
& '$remoteAdb' -s '$serial' shell dumpsys meminfo '$Package' 2>&1
exit `$LASTEXITCODE
"@
    $enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($remoteScript))
    $out = & ssh -o BatchMode=yes -o ConnectTimeout=10 $sshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $enc" 2>&1
    if ($LASTEXITCODE -ne 0 -and [string]::IsNullOrWhiteSpace(($out -join ''))) {
        [Console]::Error.WriteLine("Failed to run adb dumpsys meminfo on $sshTarget")
        exit 1
    }
    $dumpsysText = ($out -join "`n")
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
    $out = & $localAdb -s $serial shell dumpsys meminfo $Package 2>&1
    $dumpsysText = ($out -join "`n")
}

$parsed = Parse-MemInfoOutput -Text $dumpsysText -PackageName $Package
if (-not $parsed.Running) {
    [Console]::Error.WriteLine($parsed.Error)
    exit 1
}

Write-Output "device=$($target.name) package=$Package total_pss_kb=$($parsed.TotalPssKb) total_pss_mb=$($parsed.TotalPssMb)"
exit 0
