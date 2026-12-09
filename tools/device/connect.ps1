# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Connects/pairs Grainwave test devices in devices.json and updates sdk/abi/model metadata.

.DESCRIPTION
    Device inventory for Grainwave QA and timing: configured TV (wireless debugging),
    phone (USB or wireless, selected by `serial`), and headless emulator.

    Reads tools/device/devices.json, connects to each configured device (USB serial
    entry, wireless ip:port entry, or the emulator over SSH), verifies
    ro.product.model, and records ro.build.version.sdk and ro.product.cpu.abi back
    into devices.json.

    Physical adb connect calls are wrapped in Start-Job / Wait-Job -Timeout 10 because
    adb connect blocks ~21s and exits 0 on unreachable hosts. Success is judged by parsing
    "connected to" or "already connected to" from adb output.

    Wireless-debugging ports change on every reboot, so `adbPort` is allowed to be
    null: pass -AdbPort <port> on the command line (recorded back into devices.json)
    or use -Rediscover. Entries with `serial` and no `ip` are attached over USB and
    selected with `adb -s <serial>`, so they need no port at all.

.PARAMETER DevicesFile
    Path to devices.json. Defaults to $PSScriptRoot\devices.json.

.PARAMETER Device
    Optional device name filter (case-insensitive).

.PARAMETER Rediscover
    Re-reads wireless-debugging ports via `adb mdns services` and updates matching IPs.

.PARAMETER AdbPort
    Wireless-debugging port to use for the targeted device, overriding devices.json.
    The value is written back so later runs reuse it.

.PARAMETER Pair
    Runs `adb pair <ip>:<PairPort> <PairCode>` for the target device before connecting.

.PARAMETER PairPort
    Wireless debugging pairing port (used with -Pair).

.PARAMETER PairCode
    Wireless debugging 6-digit pairing code (used with -Pair).

.PARAMETER ConnectTimeoutSec
    Timeout in seconds for each physical adb connect job. Default 10.

.PARAMETER AdbPath
    Local adb.exe path. Defaults to $env:ADB_PATH or 'adb' on PATH.

.PARAMETER RequireAll
    If set, exits 1 when any targeted device is offline.
#>
[CmdletBinding()]
param(
    [string]$DevicesFile = (Join-Path $PSScriptRoot 'devices.json'),
    [string]$Device,
    [switch]$Rediscover,
    [int]$AdbPort = 0,
    [switch]$Pair,
    [int]$PairPort,
    [string]$PairCode,
    [int]$ConnectTimeoutSec = 10,
    [string]$AdbPath = $(if ($env:ADB_PATH) { $env:ADB_PATH } else { 'adb' }),
    [switch]$RequireAll
)

$ErrorActionPreference = 'Continue'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

if (-not (Test-Path -LiteralPath $DevicesFile)) {
    [Console]::Error.WriteLine("devices.json not found at $DevicesFile")
    exit 1
}

function Invoke-AdbLocalBounded {
    param(
        [string]$Exe,
        [string[]]$AdbArgs,
        [int]$TimeoutSec = 10
    )
    $job = Start-Job -ScriptBlock {
        param($p, $a)
        $out = & $p @a 2>&1 | Out-String
        [pscustomobject]@{
            ExitCode = $LASTEXITCODE
            Output   = $out.Trim()
        }
    } -ArgumentList $Exe, $AdbArgs

    $completed = Wait-Job -Job $job -Timeout $TimeoutSec
    if ($null -eq $completed) {
        Stop-Job -Job $job -ErrorAction SilentlyContinue
        Remove-Job -Job $job -Force -ErrorAction SilentlyContinue
        return [pscustomobject]@{
            TimedOut = $true
            ExitCode = 124
            Output   = "timed out after ${TimeoutSec}s"
        }
    }

    $res = Receive-Job -Job $job
    Remove-Job -Job $job -Force -ErrorAction SilentlyContinue
    return [pscustomobject]@{
        TimedOut = $false
        ExitCode = $res.ExitCode
        Output   = $res.Output
    }
}

function Invoke-RemoteEmulatorAdb {
    param(
        [string]$SshHost,
        [string]$RemoteAdbPath,
        [string]$Serial
    )
    $script = @"
`$ErrorActionPreference = 'Continue'
if (-not (Test-Path -LiteralPath '$RemoteAdbPath')) {
    Write-Output 'STATUS=offline'
    Write-Output 'REASON=adb.exe missing on remote host'
    exit 0
}
`$state = (& '$RemoteAdbPath' -s '$Serial' get-state 2>&1 | Out-String).Trim()
if (`$LASTEXITCODE -ne 0 -or `$state -ne 'device') {
    Write-Output 'STATUS=offline'
    Write-Output ("REASON=" + (`$state -replace "`r?`n", ' '))
    exit 0
}
`$model = (& '$RemoteAdbPath' -s '$Serial' shell getprop ro.product.model 2>&1 | Out-String).Trim()
`$sdk   = (& '$RemoteAdbPath' -s '$Serial' shell getprop ro.build.version.sdk 2>&1 | Out-String).Trim()
`$abi   = (& '$RemoteAdbPath' -s '$Serial' shell getprop ro.product.cpu.abi 2>&1 | Out-String).Trim()
Write-Output 'STATUS=device'
Write-Output "MODEL=`$model"
Write-Output "SDK=`$sdk"
Write-Output "ABI=`$abi"
"@
    $enc = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($script))
    $out = & ssh -o BatchMode=yes -o ConnectTimeout=10 $SshHost "powershell -NoProfile -NonInteractive -EncodedCommand $enc" 2>&1
    if ($LASTEXITCODE -ne 0) {
        return [pscustomobject]@{ Status = 'offline'; Reason = "ssh failed ($LASTEXITCODE)" }
    }
    $map = @{}
    foreach ($line in $out) {
        if ($line -match '^([A-Z]+)=(.*)$') {
            $map[$Matches[1]] = $Matches[2].Trim()
        }
    }
    return [pscustomobject]@{
        Status = if ($map['STATUS']) { $map['STATUS'] } else { 'offline' }
        Reason = $map['REASON']
        Model  = $map['MODEL']
        Sdk    = $map['SDK']
        Abi    = $map['ABI']
    }
}

$rawJson = [System.IO.File]::ReadAllText($DevicesFile, [System.Text.UTF8Encoding]::new($false))
$devices = @($rawJson | ConvertFrom-Json)

if ($Rediscover) {
    if (-not (Test-Path -LiteralPath $AdbPath)) {
        [Console]::Error.WriteLine("Local adb.exe not found at $AdbPath for -Rediscover")
    }
    else {
        $mdnsOut = (& $AdbPath mdns services 2>&1 | Out-String)
        $discovered = @{}
        foreach ($line in ($mdnsOut -split "`r?`n")) {
            # Typical line: adb-XXXX-YYYY\t_adb-tls-connect._tcp.\t192.0.2.42:5555
            if ($line -match '(\d{1,3}(?:\.\d{1,3}){3}):(\d+)' -and $line -match '_adb-tls-connect\._tcp') {
                $discovered[$Matches[1]] = [int]$Matches[2]
            }
        }
        foreach ($d in $devices) {
            if ($d.tier -ne 'emulator' -and $d.ip -and $discovered.ContainsKey($d.ip)) {
                $newPort = $discovered[$d.ip]
                if ($d.adbPort -ne $newPort) {
                    $d.adbPort = $newPort
                    Write-Output "Rediscovered $($d.name) ($($d.ip)) port -> $newPort"
                }
            }
        }
    }
}

$dirty = $false
$offlineCount = 0

foreach ($d in $devices) {
    if ($Device -and $d.name -ne $Device) {
        continue
    }

    if ($d.tier -eq 'emulator' -or $d.sshHost) {
        $sshTarget = if ($d.sshHost) { $d.sshHost } elseif ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }
        $remoteAdb = if ($d.adbPath) { $d.adbPath } else { 'adb' }
        $serial = if ($d.serial) { $d.serial } else { 'emulator-5554' }

        $res = Invoke-RemoteEmulatorAdb -SshHost $sshTarget -RemoteAdbPath $remoteAdb -Serial $serial
        if ($res.Status -eq 'device') {
            $sdkVal = $null
            if ([int]::TryParse($res.Sdk, [ref]$sdkVal)) {
                if ($d.sdk -ne $sdkVal) { $d.sdk = $sdkVal; $dirty = $true }
            }
            if ($res.Abi -and $d.abi -ne $res.Abi) { $d.abi = $res.Abi; $dirty = $true }
            if ($res.Model -and $d.model -ne $res.Model) { $d.model = $res.Model; $dirty = $true }
            Write-Output "$($d.name) [$serial via $sshTarget]: device (model=$($d.model), sdk=$($d.sdk), abi=$($d.abi), tier=$($d.tier))"
        }
        else {
            $offlineCount++
            Write-Output "$($d.name) [$serial via $sshTarget]: offline ($($res.Reason))"
        }
        continue
    }

    $localAdb = if ($d.adbPath) { $d.adbPath } else { $AdbPath }
    if (-not (Test-Path -LiteralPath $localAdb)) {
        $offlineCount++
        Write-Output "$($d.name) ($($d.ip)): offline (local adb.exe missing at $localAdb)"
        continue
    }

    # -AdbPort overrides the (dynamic) wireless-debugging port in devices.json.
    if ($AdbPort -gt 0 -and $d.ip) {
        if ([int]$d.adbPort -ne $AdbPort) {
            $d.adbPort = $AdbPort
            $dirty = $true
        }
    }

    $usbSerial = if (-not $d.ip -and $d.serial) { [string]$d.serial } else { $null }
    if ($usbSerial) {
        $stateRes = Invoke-AdbLocalBounded -Exe $localAdb -AdbArgs @('-s', $usbSerial, 'get-state') -TimeoutSec $ConnectTimeoutSec
        if ($stateRes.TimedOut -or $stateRes.Output.Trim() -ne 'device') {
            $offlineCount++
            Write-Output "$($d.name) [$usbSerial over USB]: offline ($($stateRes.Output))"
            continue
        }
        $targetEndpoint = $usbSerial
        Write-Output "$($d.name) [$usbSerial over USB]: device"
    }
    else {
        if ($Pair) {
            if (-not $Device) {
                [Console]::Error.WriteLine("-Pair requires -Device <name> so pairing port/code target one device.")
                exit 1
            }
            if (-not $PairPort -or [string]::IsNullOrWhiteSpace($PairCode)) {
                [Console]::Error.WriteLine("-Pair requires -PairPort and -PairCode.")
                exit 1
            }
            $pairRes = Invoke-AdbLocalBounded -Exe $localAdb -AdbArgs @('pair', "$($d.ip):$PairPort", $PairCode) -TimeoutSec $ConnectTimeoutSec
            if ($pairRes.TimedOut -or $pairRes.Output -notmatch 'Successfully paired') {
                $offlineCount++
                Write-Output "$($d.name) ($($d.ip):$PairPort): offline (pair failed: $($pairRes.Output))"
                continue
            }
            Write-Output "$($d.name): paired via $($d.ip):$PairPort"
        }

        $targetPort = if ($null -ne $d.adbPort -and [int]$d.adbPort -gt 0) { [int]$d.adbPort } else { 5555 }
        $targetEndpoint = "$($d.ip):$targetPort"

        $connRes = Invoke-AdbLocalBounded -Exe $localAdb -AdbArgs @('connect', $targetEndpoint) -TimeoutSec $ConnectTimeoutSec
        if ($connRes.TimedOut -or ($connRes.Output -notmatch '(?i)(?:connected to|already connected to)')) {
            $offlineCount++
            $reason = if ($null -eq $d.adbPort) { "unpaired/offline: $($connRes.Output)" } else { $connRes.Output }
            Write-Output "$($d.name) ($targetEndpoint): offline ($reason)"
            continue
        }
    }

    $modelRes = Invoke-AdbLocalBounded -Exe $localAdb -AdbArgs @('-s', $targetEndpoint, 'shell', 'getprop', 'ro.product.model') -TimeoutSec $ConnectTimeoutSec
    if ($modelRes.TimedOut -or $modelRes.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($modelRes.Output)) {
        $offlineCount++
        Write-Output "$($d.name) ($targetEndpoint): offline (getprop ro.product.model failed: $($modelRes.Output))"
        continue
    }

    $sdkRes = Invoke-AdbLocalBounded -Exe $localAdb -AdbArgs @('-s', $targetEndpoint, 'shell', 'getprop', 'ro.build.version.sdk') -TimeoutSec $ConnectTimeoutSec
    $abiRes = Invoke-AdbLocalBounded -Exe $localAdb -AdbArgs @('-s', $targetEndpoint, 'shell', 'getprop', 'ro.product.cpu.abi') -TimeoutSec $ConnectTimeoutSec

    $modelVal = $modelRes.Output.Trim()
    $abiVal = $abiRes.Output.Trim()
    $sdkNum = $null
    if ([int]::TryParse($sdkRes.Output.Trim(), [ref]$sdkNum)) {
        if ($d.sdk -ne $sdkNum) { $d.sdk = $sdkNum; $dirty = $true }
    }
    if ($abiVal -and $d.abi -ne $abiVal) { $d.abi = $abiVal; $dirty = $true }
    if ($modelVal -and [string]::IsNullOrWhiteSpace($d.model)) { $d.model = $modelVal; $dirty = $true }
    if ($null -eq $d.adbPort -and -not $usbSerial) { $d.adbPort = $targetPort; $dirty = $true }

    Write-Output "$($d.name) ($targetEndpoint): device (model=$modelVal, sdk=$($d.sdk), abi=$($d.abi), tier=$($d.tier))"
}

if ($dirty -or $Rediscover) {
    $jsonOut = ConvertTo-Json -InputObject @($devices) -Depth 5
    [System.IO.File]::WriteAllText($DevicesFile, $jsonOut + "`r`n", [System.Text.UTF8Encoding]::new($false))
}

if ($RequireAll -and $offlineCount -gt 0) {
    exit 1
}
exit 0
