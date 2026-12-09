# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Guards upstream IPTV provider connections via Dispatcharr's read-only stats API.

.DESCRIPTION
    Checks active provider connection count on Dispatcharr v0.34.1 via GET /proxy/stats/,
    counting `live.count + vod.total_connections + catchup.total_connections` (every active
    live channel proxy holds one upstream provider stream, plus VOD and catch-up connections).

    Credentials are read ON the remote host only (never printed or returned locally), configured
    via DISPATCHARR_SSH_TARGET, DISPATCHARR_BASE_URL, and DISPATCHARR_SECRET_PATH (or their
    _SECONDARY counterparts when -TargetHost secondary is used).

.PARAMETER Mode
    Before | After | Check (default Check).
    Before records the baseline count and prints it as an integer.
    After waits up to -WithinSec seconds for current <= baseline + MaxDelta.

.PARAMETER TargetHost
    Target Dispatcharr host: primary | secondary (alias: -Host).

.PARAMETER MaxDelta
    Maximum allowed increase above baseline in After mode. Default 0.

.PARAMETER WithinSec
    Seconds to poll in After mode before failing. Default 10.

.PARAMETER Require
    If specified, exits non-zero unless the active connection count equals this value (e.g. -Require 0).

.PARAMETER Simulate
    Overrides the queried count with a simulated integer (for failure-path testing).

.PARAMETER Baseline
    Explicit baseline integer for After mode (overrides StateFile).

.PARAMETER StateFile
    Path to store the Before baseline JSON. Defaults to %TEMP%\wlive-streams-guard-<host>.json.
#>
[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [ValidateSet('Before', 'After', 'Check')]
    [string]$Mode = 'Check',

    [Alias('Host')]
    [ValidateSet('primary', 'secondary')]
    [string]$TargetHost = 'primary',

    [int]$MaxDelta = 0,

    [int]$WithinSec = 10,

    [int]$Require,

    [int]$Simulate,

    [int]$Baseline,

    [string]$StateFile
)

$ErrorActionPreference = 'Stop'
if (Test-Path Variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

if ([string]::IsNullOrWhiteSpace($StateFile)) {
    $StateFile = Join-Path ([System.IO.Path]::GetTempPath()) "wlive-streams-guard-$TargetHost.json"
}

$hostConfig = switch ($TargetHost) {
    'primary' {
        @{
            SshTarget  = if ($env:DISPATCHARR_SSH_TARGET) { $env:DISPATCHARR_SSH_TARGET } else { '<ssh-user>@192.0.2.10' }
            BaseUrl    = if ($env:DISPATCHARR_BASE_URL) { $env:DISPATCHARR_BASE_URL } else { 'http://127.0.0.1:9191' }
            SecretPath = if ($env:DISPATCHARR_SECRET_PATH) { $env:DISPATCHARR_SECRET_PATH } else { '/etc/dispatcharr/admin-creds' }
        }
    }
    'secondary' {
        @{
            SshTarget  = if ($env:DISPATCHARR_SECONDARY_SSH_TARGET) { $env:DISPATCHARR_SECONDARY_SSH_TARGET } else { '<ssh-user>@192.0.2.11' }
            BaseUrl    = if ($env:DISPATCHARR_SECONDARY_BASE_URL) { $env:DISPATCHARR_SECONDARY_BASE_URL } else { 'http://192.0.2.11:9191' }
            SecretPath = if ($env:DISPATCHARR_SECONDARY_SECRET_PATH) { $env:DISPATCHARR_SECONDARY_SECRET_PATH } else { '/etc/dispatcharr/admin-creds' }
        }
    }
}

$hasSimulate = $PSBoundParameters.ContainsKey('Simulate')
$hasRequire = $PSBoundParameters.ContainsKey('Require')
$hasBaseline = $PSBoundParameters.ContainsKey('Baseline')

function Get-ActiveProviderCount {
    if ($hasSimulate) {
        return [int]$Simulate
    }

    $py = @"
import json, subprocess, urllib.request

raw = subprocess.check_output(['sudo', 'cat', '$($hostConfig.SecretPath)']).decode('utf-8').strip()
if ':' in raw and not raw.startswith('{'):
    user, pw = raw.split(':', 1)
else:
    user, pw = 'admin', raw

login_req = urllib.request.Request(
    '$($hostConfig.BaseUrl)/api/accounts/token/',
    data=json.dumps({'username': user, 'password': pw}).encode('utf-8'),
    headers={'Content-Type': 'application/json'},
    method='POST'
)
with urllib.request.urlopen(login_req, timeout=10) as resp:
    token = json.loads(resp.read().decode('utf-8'))['access']

stats_req = urllib.request.Request(
    '$($hostConfig.BaseUrl)/proxy/stats/',
    headers={'Authorization': 'Bearer ' + token},
    method='GET'
)
with urllib.request.urlopen(stats_req, timeout=10) as resp:
    data = json.loads(resp.read().decode('utf-8'))

live_count = int((data.get('live') or {}).get('count') or 0)
vod_count = int((data.get('vod') or {}).get('total_connections') or 0)
catchup_count = int((data.get('catchup') or {}).get('total_connections') or 0)
print(live_count + vod_count + catchup_count)
"@
    $pyUnix = ($py -replace "`r`n", "`n")
    $out = $pyUnix | & ssh -o BatchMode=yes -o ConnectTimeout=10 $hostConfig.SshTarget python3 - 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to query Dispatcharr stats on $TargetHost ($($hostConfig.SshTarget)): $($out -join ' ')"
    }
    $lastLine = @($out | ForEach-Object { $_.ToString().Trim() } | Where-Object { $_ -ne '' }) | Select-Object -Last 1
    $parsed = 0
    if (-not [int]::TryParse($lastLine, [ref]$parsed)) {
        throw "Unexpected non-integer count from Dispatcharr stats on ${TargetHost}: '$lastLine'"
    }
    return $parsed
}

try {
    if ($Mode -eq 'Before') {
        $count = Get-ActiveProviderCount
        if ($hasRequire -and $count -ne $Require) {
            [Console]::Error.WriteLine("streams-guard FAIL ($TargetHost): active=$count required=$Require")
            exit 1
        }
        $state = @{
            host         = $TargetHost
            baseline     = $count
            timestampUtc = [DateTime]::UtcNow.ToString('o')
        } | ConvertTo-Json -Compress
        [System.IO.File]::WriteAllText($StateFile, $state + "`n", [System.Text.UTF8Encoding]::new($false))
        Write-Output $count
        exit 0
    }

    if ($Mode -eq 'After') {
        $baseVal = $null
        if ($hasBaseline) {
            $baseVal = $Baseline
        }
        elseif (Test-Path -LiteralPath $StateFile) {
            $loaded = (Get-Content -LiteralPath $StateFile -Raw -Encoding UTF8) | ConvertFrom-Json
            $baseVal = [int]$loaded.baseline
        }
        else {
            throw "Baseline state file not found at $StateFile (run Before first or pass -Baseline)"
        }

        $deadline = (Get-Date).AddSeconds($WithinSec)
        $count = Get-ActiveProviderCount
        while (($count - $baseVal) -gt $MaxDelta -and (Get-Date) -lt $deadline) {
            Start-Sleep -Seconds 1
            $count = Get-ActiveProviderCount
        }

        if ($hasRequire -and $count -ne $Require) {
            [Console]::Error.WriteLine("streams-guard FAIL ($TargetHost): active=$count required=$Require (baseline=$baseVal)")
            exit 1
        }
        if (($count - $baseVal) -gt $MaxDelta) {
            [Console]::Error.WriteLine("streams-guard FAIL ($TargetHost): active=$count baseline=$baseVal delta=$($count - $baseVal) exceeded MaxDelta=$MaxDelta within ${WithinSec}s")
            exit 1
        }
        Write-Output $count
        exit 0
    }

    # Check mode
    $count = Get-ActiveProviderCount
    if ($hasRequire -and $count -ne $Require) {
        [Console]::Error.WriteLine("streams-guard FAIL ($TargetHost): active=$count required=$Require")
        exit 1
    }
    Write-Output $count
    exit 0
}
catch {
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 1
}
