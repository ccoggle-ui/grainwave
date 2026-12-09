# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Copies tools/device/raw-tune.sh to the Dispatcharr host, measures raw Dispatcharr TTFB for one channel, and deletes the remote script.

.DESCRIPTION
    Enforces at most one stream at a time using tools/device/streams-guard.ps1 (Before and
    After -MaxDelta 0 -WithinSec 10) unless -NoGuard is supplied (e.g. when called by
    channel-start.ps1 which manages the guard lifecycle itself).
    Never prints stream URLs or credentials.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory, Position = 0)]
    [string]$Channel,

    [string]$SshTarget = $(if ($env:DISPATCHARR_SSH_TARGET) { $env:DISPATCHARR_SSH_TARGET } else { '<ssh-user>@192.0.2.10' }),

    [int]$GuardIntervalSec = 20,

    [switch]$NoGuard
)

$ErrorActionPreference = 'Stop'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

$localSh = Join-Path $PSScriptRoot 'raw-tune.sh'
$guardScript = Join-Path $PSScriptRoot 'streams-guard.ps1'

if (-not (Test-Path -LiteralPath $localSh)) {
    throw "raw-tune.sh not found at $localSh"
}
if (-not $NoGuard -and -not (Test-Path -LiteralPath $guardScript)) {
    throw "streams-guard.ps1 not found at $guardScript"
}

# Ensure LF line endings before copying to the remote host.
$raw = [System.IO.File]::ReadAllText($localSh, [System.Text.UTF8Encoding]::new($false))
$lf = $raw -replace "`r`n", "`n"
if ($lf -ne $raw) {
    [System.IO.File]::WriteAllText($localSh, $lf, [System.Text.UTF8Encoding]::new($false))
}

$beforeGuardAt = $null
if (-not $NoGuard) {
    $beforeOut = & $guardScript Before -TargetHost primary 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "streams-guard Before failed: $($beforeOut -join ' ')"
    }
    $beforeGuardAt = Get-Date
}

$remoteTmp = "/tmp/wlive-raw-tune-" + ([guid]::NewGuid().ToString('N').Substring(0, 10)) + ".sh"
$ttfbOut = $null
$tuneErr = $null

try {
    & scp -o BatchMode=yes -o ConnectTimeout=10 -q $localSh "${SshTarget}:$remoteTmp"
    if ($LASTEXITCODE -ne 0) {
        throw "scp to $SshTarget failed (exit $LASTEXITCODE)"
    }
    $quotedChannel = "'" + ($Channel -replace "'", "''") + "'"
    $out = & ssh -o BatchMode=yes -o ConnectTimeout=15 $SshTarget "chmod +x '$remoteTmp' && bash '$remoteTmp' $quotedChannel" 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "Remote raw-tune.sh failed on $SshTarget (exit $LASTEXITCODE): $($out -join ' ')"
    }
    $ttfbOut = @($out | ForEach-Object { $_.ToString().Trim() } | Where-Object { $_ -ne '' }) | Select-Object -Last 1
}
catch {
    $tuneErr = $_
}
finally {
    & ssh -o BatchMode=yes -o ConnectTimeout=10 $SshTarget "rm -f '$remoteTmp'" 2>&1 | Out-Null
}

if (-not $NoGuard) {
    # Respect Dispatcharr token login rate limit (~3 logins in 40s -> space guard calls >= 20s apart).
    $waitSec = $GuardIntervalSec
    if ($null -ne $tuneErr -and $tuneErr.Exception.Message -match 'http=000 rc=28') {
        $waitSec = [math]::Max($waitSec, 22)
    }
    $elapsed = ((Get-Date) - $beforeGuardAt).TotalSeconds
    if ($elapsed -lt $waitSec) {
        Start-Sleep -Seconds ([math]::Ceiling($waitSec - $elapsed))
    }
    $afterOut = & $guardScript After -TargetHost primary -MaxDelta 0 -WithinSec 10 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "streams-guard After failed: $($afterOut -join ' ')"
    }
}

if ($null -ne $tuneErr) {
    throw $tuneErr
}

Write-Output $ttfbOut
exit 0
