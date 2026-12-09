#Requires -Version 7.0
<#
.SYNOPSIS
    Plan todo 65 (Cloudflare path route) - prove a Live TV stream sustains for 60 s
    through the PUBLIC host `https://silo.example.invalid`, not just the LAN gateway.

.DESCRIPTION
    The gateway is exposed at `{silo host}/livetv` by a cloudflared ingress rule; this
    script drives that public path end to end with the QA user's own Silo token, exactly
    the way the app does it:

      1. read SILO_QA_USER / SILO_QA_PASSWORD from the environment (never printed, never
         persisted; the script exits 2 when they are missing);
      2. log in with the real request the app sends - `POST {silo}/api/v2/auth/login`,
         JSON body `{username, password}`, exactly HTTP 200, `access_token` in the
         reply (shared/.../network/api/AuthApi.kt:40, model/auth/AuthModels.kt:7);
      3. `GET {public}/livetv/api/v1/info` (no auth; asserts 200 and that
         `streamBaseUrl` is https), `GET /livetv/api/v1/me` with `Bearer <token>`
         (asserts `enabled:true`), `GET /livetv/api/v1/channels` and picks the
         lowest-numbered channel (GatewayDtos.kt ChannelDto.number);
      4. `POST /livetv/api/v1/streams/{channelId}` - the app's issuance call
         (`LiveTvApi.stream`) - and asserts the returned URL is
         `https://<public host>/livetv/stream/...`;
      5. opens that URL with System.Net.Http.HttpClient (ResponseHeadersRead, no overall
         timeout, NO Authorization header: `ExoLivePlayerEngine.prepare` builds a bare
         MediaItem and the gateway's relay endpoint is AllowAnonymous) and reads the body
         for 60 s, sampling cumulative bytes every 10 s;
      6. releases the slot by disposing the response, in a `finally`. The gateway has no
         stop/release endpoint (`GatewayEndpoints.cs` maps only `POST /api/v1/streams/{id}`
         and `GET /stream/{token}.ts`, and `LiveTvApi.kt` has no stream DELETE), so
         ending the read is the release - the same way `LivePlayerController` frees a
         channel;
      7. asserts >= 15,000,000 bytes (60 s x 2 Mbps), data in every 10 s window, and
         content-type `video/mp2t`;
      8. prints `[pubstream] PASS|FAIL <name> - <detail>` lines carrying only counts,
         status codes, content type and the redacted URL host/path prefix - never the
         stream token path segment, the Silo token or the credentials - and exits 0 only
         when every check passed;
      9. appends the same table to `output/evidence/task-65-silo-livetv.txt`;
     10. afterwards runs `streams-guard.ps1 -Mode Check -TargetHost primary` with
         retry-with-backoff (Dispatcharr rate-limits its token endpoint) and asserts the
         active provider stream count is back to its baseline of 0.

    Cloudflare caps a proxied response at 100 s, so the 60 s read has headroom by design;
    a stream that dies at ~100 s would be a tunnel/buffering problem, not this check's.

.PARAMETER PublicBase
    Public Silo host. The Live TV gateway is at `{PublicBase}/livetv`.

.PARAMETER Seconds
    How long to read the stream body. Default 60.

.PARAMETER SampleSeconds
    Sampling window for the "sustained" check. Default 10.

.PARAMETER MinBytes
    Minimum total body bytes for a PASS. Default 15000000 (60 s x 2 Mbps).

.PARAMETER EvidencePath
    Evidence file the PASS/FAIL table is appended to.

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/public-stream-check.ps1

.NOTES
    Requires SILO_QA_USER and SILO_QA_PASSWORD in the environment. Nothing here writes a
    secret to disk, and every line is scrubbed before it is printed or appended.
#>
[CmdletBinding()]
param(
    [string]$PublicBase = $(if ($env:SILO_PUBLIC_URL) { $env:SILO_PUBLIC_URL } else { 'https://silo.example.invalid' }),
    [int]$Seconds = 60,
    [int]$SampleSeconds = 10,
    [long]$MinBytes = 15000000,
    [int]$LoginTimeoutSeconds = 15,
    [int]$InfoTimeoutSeconds = 15,
    [int]$ApiTimeoutSeconds = 15,
    [int]$ChannelsTimeoutSeconds = 20,
    [int]$StreamOpenTimeoutSeconds = 20,
    [string]$EvidencePath = (Join-Path $PSScriptRoot '..\..\output\evidence\task-65-silo-livetv.txt'),
    [string]$StreamsGuardPath = (Join-Path $PSScriptRoot '..\..\tools\device\streams-guard.ps1'),
    [int]$StreamsGuardAttempts = 3
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'

$publicBaseTrimmed = $PublicBase.Trim().TrimEnd('/')
if ([string]::IsNullOrWhiteSpace($publicBaseTrimmed)) {
    [Console]::Error.WriteLine('[pubstream] FAIL: -PublicBase is empty.')
    exit 2
}
$gatewayBase = "$publicBaseTrimmed/livetv"

# --- redaction ---------------------------------------------------------------
# Every string this script prints or appends goes through Protect-Text. The secrets are
# the QA username/password and the Silo access token (added the moment it is parsed); the
# pattern redactions catch anything else that could carry a credential: an Authorization
# header, the signed stream token path segment, or a JSON token field.
$script:secrets = [System.Collections.Generic.List[string]]::new()
function Protect-Text {
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    $t = $Text
    foreach ($s in $script:secrets) {
        if ($s -and $s.Length -ge 4) { $t = $t.Replace($s, '<redacted>') }
    }
    $t = [regex]::Replace($t, '(?i)(bearer\s+)[^\s"'',;}]+', '$1<redacted>')
    $t = [regex]::Replace($t, '(?i)(/livetv/stream/)[^\s"''<>?#]+', '$1<redacted>')
    $t = [regex]::Replace($t, '(?i)("?(?:access_token|refresh_token|password)"?\s*[:=]\s*"?)[^",}\s]+', '$1<redacted>')
    return $t
}

# --- check bookkeeping -------------------------------------------------------
$script:checks = [System.Collections.Generic.List[object]]::new()
function Add-Check {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][ValidateSet('PASS', 'FAIL')][string]$Status,
        [string]$Detail = ''
    )
    $script:checks.Add([pscustomobject]@{
            Name   = $Name
            Status = $Status
            Detail = (Protect-Text $Detail)
        })
}

function Add-NotRun {
    param(
        [Parameter(Mandatory)][string]$Name,
        [Parameter(Mandatory)][string]$Reason
    )
    Add-Check -Name $Name -Status 'FAIL' -Detail "not run - $Reason"
}

# --- http helpers ------------------------------------------------------------
function New-QaHttpClient {
    param([int]$ConnectTimeoutSeconds = 15)
    $handler = [System.Net.Http.SocketsHttpHandler]::new()
    $handler.ConnectTimeout = [TimeSpan]::FromSeconds($ConnectTimeoutSeconds)
    $handler.AllowAutoRedirect = $true
    $handler.AutomaticDecompression = [System.Net.DecompressionMethods]::None
    $client = [System.Net.Http.HttpClient]::new($handler)
    # Per-call deadlines are enforced with CancellationTokenSources; an overall client
    # timeout would also cut the 60 s body read.
    $client.Timeout = [System.Threading.Timeout]::InfiniteTimeSpan
    [void]$client.DefaultRequestHeaders.TryAddWithoutValidation('User-Agent', 'Grainwave-Task65-QA/1.0')
    return $client
}

function Send-QaRequest {
    param(
        [Parameter(Mandatory)][System.Net.Http.HttpClient]$Client,
        [Parameter(Mandatory)][System.Net.Http.HttpRequestMessage]$Request,
        [Parameter(Mandatory)][int]$TimeoutSeconds,
        [System.Net.Http.HttpCompletionOption]$Completion = [System.Net.Http.HttpCompletionOption]::ResponseContentRead
    )
    $cts = [System.Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds($TimeoutSeconds))
    try {
        return $Client.SendAsync($Request, $Completion, $cts.Token).GetAwaiter().GetResult()
    }
    finally {
        $cts.Dispose()
    }
}

function Get-QaTransportDetail {
    param([Parameter(Mandatory)][System.Exception]$Exception)
    # A deadline miss surfaces as a cancellation whose innermost cause is a SocketException
    # ("The I/O operation has been aborted..."), so the chain is inspected for a cancel
    # before the leaf message is reported: otherwise a timeout reads like a socket fault.
    $chain = [System.Collections.Generic.List[System.Exception]]::new()
    $e = $Exception
    while ($e -and $chain.Count -lt 5) {
        $chain.Add($e)
        $e = $e.InnerException
    }
    $cancelled = $chain | Where-Object { $_ -is [System.OperationCanceledException] } | Select-Object -First 1
    if ($cancelled) {
        return Protect-Text ("timeout: no response inside the request deadline ({0})" -f $cancelled.GetType().Name)
    }
    $leaf = $chain[$chain.Count - 1]
    return Protect-Text ("transport {0}: {1}" -f $leaf.GetType().Name, $leaf.Message)
}

function New-JsonContent {
    param([Parameter(Mandatory)][hashtable]$Body)
    $json = $Body | ConvertTo-Json -Compress
    return [System.Net.Http.StringContent]::new($json, [System.Text.Encoding]::UTF8, 'application/json')
}

# --- 1. credentials ----------------------------------------------------------
$qaUser = $env:SILO_QA_USER
$qaPassword = $env:SILO_QA_PASSWORD
if ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword)) {
    [Console]::Error.WriteLine('[pubstream] FAIL: SILO_QA_USER and SILO_QA_PASSWORD environment variables must both be set (credentials are never taken from arguments or files).')
    exit 2
}
$script:secrets.Add($qaUser)
$script:secrets.Add($qaPassword)
Add-Check -Name 'credentials from the environment' -Status 'PASS' -Detail 'SILO_QA_USER and SILO_QA_PASSWORD are set (values not printed)'

$accessToken = $null
$channelId = $null
$channelLabel = 'unknown'
$streamUrl = $null
$streamTotalBytes = [long]0
$streamElapsedSeconds = 0.0
$streamContentType = '(none)'
$streamWindows = [System.Collections.Generic.List[object]]::new()
$streamDisposed = $false

# --- 2. Silo login -----------------------------------------------------------
# The app's real login call: POST {server}/api/v2/auth/login, body {username,password},
# exact 200, response {access_token, refresh_token, expires_in, user}.
$http = New-QaHttpClient -ConnectTimeoutSeconds ([Math]::Min(15, $LoginTimeoutSeconds))
try {
    $loginRequest = [System.Net.Http.HttpRequestMessage]::new(
        [System.Net.Http.HttpMethod]::Post,
        "$publicBaseTrimmed/api/v2/auth/login")
    $loginRequest.Content = New-JsonContent -Body @{ username = $qaUser; password = $qaPassword }
    $loginResponse = $null
    try {
        $loginResponse = Send-QaRequest -Client $http -Request $loginRequest -TimeoutSeconds $LoginTimeoutSeconds
        $loginStatus = [int]$loginResponse.StatusCode
        $loginBody = $loginResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        if ($loginStatus -ne 200) {
            $reason = ''
            try { $reason = [string](($loginBody | ConvertFrom-Json).detail) } catch { $reason = '' }
            Add-Check -Name 'silo login (POST /api/v2/auth/login)' -Status 'FAIL' `
                -Detail ("HTTP {0}{1}" -f $loginStatus, $(if ($reason) { ": $reason" } else { '' }))
        }
        else {
            $parsed = $null
            try { $parsed = $loginBody | ConvertFrom-Json } catch { $parsed = $null }
            $token = if ($parsed) { [string]$parsed.access_token } else { '' }
            if ([string]::IsNullOrWhiteSpace($token)) {
                Add-Check -Name 'silo login (POST /api/v2/auth/login)' -Status 'FAIL' `
                    -Detail 'HTTP 200 but no access_token in the body'
            }
            else {
                $accessToken = $token
                $script:secrets.Add($accessToken)
                $userId = if ($parsed.user) { [string]$parsed.user.id } else { '?' }
                $role = if ($parsed.user) { [string]$parsed.user.role } else { '?' }
                Add-Check -Name 'silo login (POST /api/v2/auth/login)' -Status 'PASS' `
                    -Detail ("HTTP 200, access_token received (<redacted>), user id {0} role {1}" -f $userId, $role)
            }
        }
    }
    catch {
        Add-Check -Name 'silo login (POST /api/v2/auth/login)' -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
    }
    finally {
        if ($loginResponse) { $loginResponse.Dispose() }
        $loginRequest.Dispose()
    }
}
finally {
    $http.Dispose()
}

# --- 3. gateway info (public, so it runs even when the login failed) ---------
$infoName = 'gateway info (GET /livetv/api/v1/info)'
$streamBaseName = 'info.streamBaseUrl is https'
$meName = 'gateway me (GET /livetv/api/v1/me)'
$meEnabledName = 'me.enabled is true'
$channelsName = 'gateway channels (GET /livetv/api/v1/channels)'
$channelPickName = 'lowest-numbered channel selected'

$http = New-QaHttpClient -ConnectTimeoutSeconds 15
try {
    # /info is public: no Authorization header, exactly as LiveTvApi.info sends it.
    $infoRequest = [System.Net.Http.HttpRequestMessage]::new(
        [System.Net.Http.HttpMethod]::Get, "$gatewayBase/api/v1/info")
    $infoResponse = $null
    try {
        $infoResponse = Send-QaRequest -Client $http -Request $infoRequest -TimeoutSeconds $InfoTimeoutSeconds
        $infoStatus = [int]$infoResponse.StatusCode
        $infoBody = $infoResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        if ($infoStatus -ne 200) {
            Add-Check -Name $infoName -Status 'FAIL' -Detail "HTTP $infoStatus"
            Add-Check -Name $streamBaseName -Status 'FAIL' -Detail 'no info document'
        }
        else {
            Add-Check -Name $infoName -Status 'PASS' -Detail 'HTTP 200'
            $info = $null
            try { $info = $infoBody | ConvertFrom-Json } catch { $info = $null }
            $streamBase = if ($info) { [string]$info.streamBaseUrl } else { '' }
            if ($streamBase -match '^https://') {
                Add-Check -Name $streamBaseName -Status 'PASS' -Detail ("streamBaseUrl {0} (version {1})" -f $streamBase, $(if ($info) { [string]$info.version } else { '?' }))
            }
            else {
                Add-Check -Name $streamBaseName -Status 'FAIL' -Detail ("streamBaseUrl is '{0}', expected an https:// origin" -f $streamBase)
            }
        }
    }
    catch {
        Add-Check -Name $infoName -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
        Add-Check -Name $streamBaseName -Status 'FAIL' -Detail 'no info document'
    }
    finally {
        if ($infoResponse) { $infoResponse.Dispose() }
        $infoRequest.Dispose()
    }
}
finally {
    $http.Dispose()
}

# --- 4. caller document and channel catalog ----------------------------------
if (-not $accessToken) {
    Add-NotRun -Name $meName -Reason 'login failed'
    Add-NotRun -Name $meEnabledName -Reason 'login failed'
    Add-NotRun -Name $channelsName -Reason 'login failed'
    Add-NotRun -Name $channelPickName -Reason 'login failed'
}
else {
    $http = New-QaHttpClient -ConnectTimeoutSeconds 15
    try {

        # /me with the caller's Silo token.
        $meRequest = [System.Net.Http.HttpRequestMessage]::new(
            [System.Net.Http.HttpMethod]::Get, "$gatewayBase/api/v1/me")
        $meRequest.Headers.Authorization =
            [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $accessToken)
        $meResponse = $null
        try {
            $meResponse = Send-QaRequest -Client $http -Request $meRequest -TimeoutSeconds $ApiTimeoutSeconds
            $meStatus = [int]$meResponse.StatusCode
            $meBody = $meResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if ($meStatus -ne 200) {
                $code = ''
                try { $code = [string](($meBody | ConvertFrom-Json).code) } catch { $code = '' }
                Add-Check -Name $meName -Status 'FAIL' -Detail ("HTTP {0}{1}" -f $meStatus, $(if ($code) { " ($code)" } else { '' }))
                Add-Check -Name $meEnabledName -Status 'FAIL' -Detail 'no caller document'
            }
            else {
                $me = $null
                try { $me = $meBody | ConvertFrom-Json } catch { $me = $null }
                Add-Check -Name $meName -Status 'PASS' -Detail 'HTTP 200'
                if ($me -and $me.enabled -eq $true) {
                    Add-Check -Name $meEnabledName -Status 'PASS' -Detail ("enabled=true backendId={0} streamLimit={1}" -f ([string]$me.backendId), ([string]$me.streamLimit))
                }
                else {
                    Add-Check -Name $meEnabledName -Status 'FAIL' -Detail ("enabled={0} backendId={1}" -f $(if ($me) { [string]$me.enabled } else { '?' }), $(if ($me) { [string]$me.backendId } else { '?' }))
                }
            }
        }
        catch {
            Add-Check -Name $meName -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
            Add-Check -Name $meEnabledName -Status 'FAIL' -Detail 'no caller document'
        }
        finally {
            if ($meResponse) { $meResponse.Dispose() }
            $meRequest.Dispose()
        }

        # Channel catalog: {etag, groups[], channels[{id, number, name, ...}], stale}.
        $channelsRequest = [System.Net.Http.HttpRequestMessage]::new(
            [System.Net.Http.HttpMethod]::Get, "$gatewayBase/api/v1/channels")
        $channelsRequest.Headers.Authorization =
            [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $accessToken)
        $channelsResponse = $null
        try {
            $channelsResponse = Send-QaRequest -Client $http -Request $channelsRequest -TimeoutSeconds $ChannelsTimeoutSeconds
            $channelsStatus = [int]$channelsResponse.StatusCode
            $channelsBody = $channelsResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if ($channelsStatus -ne 200) {
                $code = ''
                try { $code = [string](($channelsBody | ConvertFrom-Json).code) } catch { $code = '' }
                Add-Check -Name $channelsName -Status 'FAIL' -Detail ("HTTP {0}{1}" -f $channelsStatus, $(if ($code) { " ($code)" } else { '' }))
                Add-NotRun -Name $channelPickName -Reason 'no channel catalog'
            }
            else {
                $catalog = $null
                try { $catalog = $channelsBody | ConvertFrom-Json } catch { $catalog = $null }
                $channels = if ($catalog -and $catalog.channels) { @($catalog.channels) } else { @() }
                Add-Check -Name $channelsName -Status 'PASS' -Detail ("HTTP 200, {0} channel(s), {1} group(s)" -f $channels.Count, $(if ($catalog -and $catalog.groups) { @($catalog.groups).Count } else { 0 }))
                if ($channels.Count -eq 0) {
                    Add-NotRun -Name $channelPickName -Reason 'the catalog is empty'
                }
                else {
                    # Lowest numbered channel; a null number sorts last, ties break on id.
                    $ordered = $channels | Sort-Object -Property `
                    @{ Expression = { if ($null -ne $_.number) { [double]$_.number } else { [double]::MaxValue } } },
                    @{ Expression = { [int]$_.id } }
                    $pick = @($ordered)[0]
                    $channelId = [int]$pick.id
                    $channelLabel = if ($null -ne $pick.number) { "number $($pick.number)" } else { 'number none' }
                    Add-Check -Name $channelPickName -Status 'PASS' `
                        -Detail ("channel id {0}, {1}, name '{2}'" -f $channelId, $channelLabel, [string]$pick.name)
                }
            }
        }
        catch {
            Add-Check -Name $channelsName -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
            Add-NotRun -Name $channelPickName -Reason 'no channel catalog'
        }
        finally {
            if ($channelsResponse) { $channelsResponse.Dispose() }
            $channelsRequest.Dispose()
        }
    }
    finally {
        $http.Dispose()
    }
}

# --- 5. stream issuance ------------------------------------------------------
$issueName = 'stream issuance (POST /livetv/api/v1/streams/{channelId})'
$urlShapeName = 'stream URL is https://<public host>/livetv/stream/'
$openName = 'stream opened (GET /livetv/stream/...)'
$contentTypeName = 'stream content-type is video/mp2t'
$sustainedName = "stream delivered data in every ${SampleSeconds} s window"
$bytesName = ("stream total >= {0:N0} bytes" -f $MinBytes)
$durationName = "stream stayed open for {0} s" -f $Seconds
$releaseName = 'stream slot released (response disposed)'

if (-not $accessToken -or $null -eq $channelId) {
    foreach ($n in @($issueName, $urlShapeName, $openName, $contentTypeName, $sustainedName, $bytesName, $durationName, $releaseName)) {
        Add-NotRun -Name $n -Reason 'no channel to tune'
    }
}
else {
    $http = New-QaHttpClient -ConnectTimeoutSeconds 15
    try {
        $issueRequest = [System.Net.Http.HttpRequestMessage]::new(
            [System.Net.Http.HttpMethod]::Post, "$gatewayBase/api/v1/streams/$channelId")
        $issueRequest.Headers.Authorization =
            [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $accessToken)
        # No body: the app's issuance call is a bare authenticated POST.
        $issueResponse = $null
        try {
            $issueResponse = Send-QaRequest -Client $http -Request $issueRequest -TimeoutSeconds $ApiTimeoutSeconds
            $issueStatus = [int]$issueResponse.StatusCode
            $issueBody = $issueResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if ($issueStatus -ne 200) {
                $code = ''
                $reason = ''
                try { $code = [string](($issueBody | ConvertFrom-Json).code) } catch { $code = '' }
                try { $reason = [string](($issueBody | ConvertFrom-Json).reason) } catch { $reason = '' }
                $extra = if ($code) { " ($code)" } elseif ($reason) { " ($reason)" } else { '' }
                Add-Check -Name $issueName -Status 'FAIL' -Detail ("HTTP {0}{1}" -f $issueStatus, $extra)
                Add-NotRun -Name $urlShapeName -Reason 'no signed URL'
            }
            else {
                $issued = $null
                try { $issued = $issueBody | ConvertFrom-Json } catch { $issued = $null }
                $streamUrl = if ($issued) { [string]$issued.url } else { '' }
                if ([string]::IsNullOrWhiteSpace($streamUrl)) {
                    Add-Check -Name $issueName -Status 'FAIL' -Detail 'HTTP 200 but no url in the body'
                    Add-NotRun -Name $urlShapeName -Reason 'no signed URL'
                }
                else {
                    Add-Check -Name $issueName -Status 'PASS' -Detail ("HTTP 200, url {0}, expiresAt {1}" -f (Protect-Text $streamUrl), $(if ($issued) { [string]$issued.expiresAt } else { '?' }))
                    $expectedPrefix = "$publicBaseTrimmed/livetv/stream/"
                    if ($streamUrl.StartsWith($expectedPrefix, [System.StringComparison]::Ordinal)) {
                        Add-Check -Name $urlShapeName -Status 'PASS' -Detail (Protect-Text $streamUrl)
                    }
                    else {
                        Add-Check -Name $urlShapeName -Status 'FAIL' -Detail ("url is '{0}', expected the {1} prefix" -f (Protect-Text $streamUrl), $expectedPrefix)
                    }
                }
            }
        }
        catch {
            Add-Check -Name $issueName -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
            Add-NotRun -Name $urlShapeName -Reason 'no signed URL'
        }
        finally {
            if ($issueResponse) { $issueResponse.Dispose() }
            $issueRequest.Dispose()
        }
    }
    finally {
        $http.Dispose()
    }

    if (-not $streamUrl) {
        foreach ($n in @($openName, $contentTypeName, $sustainedName, $bytesName, $durationName, $releaseName)) {
            Add-NotRun -Name $n -Reason 'no signed URL'
        }
    }
    else {
        # --- 6. read the relay for `Seconds` ---------------------------------
        # No Authorization header: the relay is AllowAnonymous and the app hands ExoPlayer
        # the bare signed URL (ExoLivePlayerEngine.prepare -> MediaItem.setUri).
        $streamClient = New-QaHttpClient -ConnectTimeoutSeconds $StreamOpenTimeoutSeconds
        $streamResponse = $null
        $streamBody = $null
        try {
            Write-Host ("[pubstream] reading {0} s from {1}" -f $Seconds, (Protect-Text $streamUrl))
            $streamRequest = [System.Net.Http.HttpRequestMessage]::new(
                [System.Net.Http.HttpMethod]::Get, $streamUrl)
            try {
                try {
                    $streamResponse = Send-QaRequest -Client $streamClient -Request $streamRequest `
                        -TimeoutSeconds $StreamOpenTimeoutSeconds -Completion ([System.Net.Http.HttpCompletionOption]::ResponseHeadersRead)
                }
                catch {
                    Add-Check -Name $openName -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
                }

                if ($streamResponse) {
                    $openStatus = [int]$streamResponse.StatusCode
                    if ($openStatus -eq 200) {
                        Add-Check -Name $openName -Status 'PASS' -Detail 'HTTP 200'
                        $streamContentType = if ($streamResponse.Content.Headers.ContentType) { [string]$streamResponse.Content.Headers.ContentType.MediaType } else { '(none)' }
                        if ($streamContentType -eq 'video/mp2t') {
                            Add-Check -Name $contentTypeName -Status 'PASS' -Detail 'video/mp2t'
                        }
                        else {
                            Add-Check -Name $contentTypeName -Status 'FAIL' -Detail ("content-type is '{0}', expected 'video/mp2t'" -f $streamContentType)
                        }

                        $retryAfter = ''
                        if ($streamResponse.Headers.RetryAfter) { $retryAfter = $streamResponse.Headers.RetryAfter.ToString() }
                        $streamBody = $streamResponse.Content.ReadAsStreamAsync().GetAwaiter().GetResult()
                        $buffer = [byte[]]::new(65536)
                        $clock = [System.Diagnostics.Stopwatch]::StartNew()
                        $nextBoundary = [double]$SampleSeconds
                        $lastBoundary = 0.0
                        $lastTotal = [long]0
                        $sawEof = $false
                        $readError = $null
                        try {
                            while ($clock.Elapsed.TotalSeconds -lt $Seconds) {
                                $remaining = $Seconds - $clock.Elapsed.TotalSeconds
                                $readCts = [System.Threading.CancellationTokenSource]::new(
                                    [TimeSpan]::FromSeconds([Math]::Max(1.0, $remaining + 5.0)))
                                try {
                                    $read = $streamBody.ReadAsync($buffer, 0, $buffer.Length, $readCts.Token).GetAwaiter().GetResult()
                                }
                                catch {
                                    $readError = Get-QaTransportDetail -Exception $_.Exception
                                    $read = 0
                                    $sawEof = $false
                                    break
                                }
                                finally {
                                    $readCts.Dispose()
                                }
                                if ($read -le 0) { $sawEof = $true; break }
                                $streamTotalBytes += $read
                                $now = $clock.Elapsed.TotalSeconds
                                while ($now -ge $nextBoundary) {
                                    $windowBytes = $streamTotalBytes - $lastTotal
                                    $windowSeconds = $nextBoundary - $lastBoundary
                                    $streamWindows.Add([pscustomobject]@{
                                            FromSec  = $lastBoundary
                                            ToSec    = $nextBoundary
                                            Bytes    = $windowBytes
                                            Mbps     = [Math]::Round(($windowBytes * 8.0 / 1e6) / $windowSeconds, 2)
                                            IsPartial = $false
                                        })
                                    $lastTotal = $streamTotalBytes
                                    $lastBoundary = $nextBoundary
                                    $nextBoundary += $SampleSeconds
                                }
                            }
                        }
                        finally {
                            $clock.Stop()
                            $streamElapsedSeconds = [Math]::Round($clock.Elapsed.TotalSeconds, 2)
                            if ($streamElapsedSeconds - $lastBoundary -gt 0.5) {
                                $tailBytes = $streamTotalBytes - $lastTotal
                                $tailSeconds = $streamElapsedSeconds - $lastBoundary
                                $streamWindows.Add([pscustomobject]@{
                                        FromSec  = $lastBoundary
                                        ToSec    = $streamElapsedSeconds
                                        Bytes    = $tailBytes
                                        Mbps     = [Math]::Round(($tailBytes * 8.0 / 1e6) / $tailSeconds, 2)
                                        IsPartial = $true
                                    })
                            }
                        }

                        # Sustained: every complete window carried data.
                        $fullWindows = @($streamWindows | Where-Object { -not $_.IsPartial })
                        $emptyWindows = @($fullWindows | Where-Object { $_.Bytes -le 0 })
                        $windowShape = ($fullWindows | ForEach-Object { "{0}-{1}s={2:N0}B/{3}Mbps" -f [int]$_.FromSec, [int]$_.ToSec, $_.Bytes, $_.Mbps }) -join ', '
                        if ($fullWindows.Count -eq 0) {
                            Add-Check -Name $sustainedName -Status 'FAIL' -Detail 'no complete sampling window was read'
                        }
                        elseif ($emptyWindows.Count -gt 0) {
                            Add-Check -Name $sustainedName -Status 'FAIL' `
                                -Detail ("{0} of {1} window(s) carried no data ({2})" -f $emptyWindows.Count, $fullWindows.Count, $windowShape)
                        }
                        else {
                            $minMbps = ($fullWindows | Measure-Object -Property Mbps -Minimum).Minimum
                            Add-Check -Name $sustainedName -Status 'PASS' `
                                -Detail ("{0} window(s), min {1} Mbps, {2}{3}" -f $fullWindows.Count, $minMbps,
                                    $windowShape, $(if ($retryAfter) { ", Retry-After $retryAfter" } else { '' }))
                        }

                        if ($streamTotalBytes -ge $MinBytes) {
                            Add-Check -Name $bytesName -Status 'PASS' `
                                -Detail ("{0:N0} bytes in {1} s ({2} Mbps average)" -f $streamTotalBytes, $streamElapsedSeconds,
                                    $(if ($streamElapsedSeconds -gt 0) { [Math]::Round(($streamTotalBytes * 8.0 / 1e6) / $streamElapsedSeconds, 2) } else { 0 }))
                        }
                        else {
                            Add-Check -Name $bytesName -Status 'FAIL' `
                                -Detail ("{0:N0} bytes in {1} s, short of {2:N0}{3}" -f $streamTotalBytes, $streamElapsedSeconds, $MinBytes,
                                    $(if ($sawEof) { ' (the relay ended the body early)' } elseif ($readError) { " ($readError)" } else { '' }))
                        }

                        $durationFloor = [Math]::Max(1, $Seconds - 2)
                        if ($streamElapsedSeconds -ge $durationFloor) {
                            Add-Check -Name $durationName -Status 'PASS' -Detail ("read ran {0} s with no early end of body" -f $streamElapsedSeconds)
                        }
                        else {
                            Add-Check -Name $durationName -Status 'FAIL' `
                                -Detail ("read ended after {0} s{1}" -f $streamElapsedSeconds,
                                    $(if ($sawEof) { ' (the relay ended the body)' } elseif ($readError) { " ($readError)" } else { '' }))
                        }
                    }
                    else {
                        # A 429/503 from the relay carries a {reason} body; read it bounded.
                        $relayBody = ''
                        try {
                            $relayBody = $streamResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
                        }
                        catch { $relayBody = '' }
                        $reason = ''
                        try { $reason = [string](($relayBody | ConvertFrom-Json).reason) } catch { $reason = '' }
                        Add-Check -Name $openName -Status 'FAIL' `
                            -Detail ("HTTP {0}{1}" -f $openStatus, $(if ($reason) { " ($reason)" } else { '' }))
                        Add-NotRun -Name $contentTypeName -Reason 'the relay refused the request'
                        Add-NotRun -Name $sustainedName -Reason 'the relay refused the request'
                        Add-NotRun -Name $bytesName -Reason 'the relay refused the request'
                        Add-NotRun -Name $durationName -Reason 'the relay refused the request'
                    }
                }
                else {
                    foreach ($n in @($contentTypeName, $sustainedName, $bytesName, $durationName)) {
                        Add-NotRun -Name $n -Reason 'the stream never opened'
                    }
                }
            }
            finally {
                # Releasing the read is what frees the Dispatcharr slot (the gateway has no
                # stop endpoint), so this runs on every path - success, refusal, exception -
                # and the release check is recorded here so the table always carries it.
                try {
                    if ($streamBody) { $streamBody.Dispose() }
                }
                catch { }
                try {
                    if ($streamResponse) { $streamResponse.Dispose() }
                }
                catch { }
                $streamDisposed = $true
                $releaseDetail = if ($streamResponse) {
                    'response and body stream disposed; the gateway exposes no stop/release endpoint (LiveTvApi.kt), so ending the relay read releases the slot'
                }
                else {
                    'no response was ever opened, so nothing was left to release'
                }
                Add-Check -Name $releaseName -Status 'PASS' -Detail $releaseDetail
                try { $streamRequest.Dispose() } catch { }
            }
        }
        catch {
            # Safety net for a failure the per-step handlers did not see (for example the
            # content stream refusing to materialise); the slot is still released by the
            # finally above.
            Add-Check -Name 'stream read (GET /livetv/stream/...)' -Status 'FAIL' -Detail (Get-QaTransportDetail -Exception $_.Exception)
        }
        finally {
            $streamClient.Dispose()
        }
    }
}

# --- 7. streams-guard: the slot is back to its baseline ----------------------
# Same retry-with-backoff as gate38-livetv-tv.ps1: Dispatcharr rate-limits its token
# endpoint (HTTP 429), so a single failure is not evidence of a leaked stream.
$guardName = 'streams-guard primary active streams back to baseline 0'
$guardCount = -1
$guardOk = $false
$guardLog = ''
if (-not (Test-Path -LiteralPath $StreamsGuardPath)) {
    Add-Check -Name $guardName -Status 'FAIL' -Detail "streams-guard.ps1 not found at $StreamsGuardPath"
}
else {
    for ($attempt = 1; $attempt -le $StreamsGuardAttempts; $attempt++) {
        $out = & pwsh -NoProfile -NonInteractive -File $StreamsGuardPath -Mode Check -TargetHost primary -WithinSec 20 2>&1
        $rc = $LASTEXITCODE
        $text = ($out | Out-String).Trim()
        if ($rc -eq 0) {
            $last = @($text -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^\d+$' }) | Select-Object -Last 1
            if ($last) {
                $guardCount = [int]$last
                $guardOk = $true
                break
            }
        }
        $guardLog = @($text -split "`r?`n" | Where-Object { $_.Trim() }) | Select-Object -Last 1
        if ($attempt -lt $StreamsGuardAttempts) { Start-Sleep -Seconds (15 * $attempt) }
    }
    if (-not $guardOk) {
        Add-Check -Name $guardName -Status 'FAIL' -Detail ("streams-guard did not answer after {0} attempt(s): {1}" -f $StreamsGuardAttempts, $guardLog)
    }
    elseif ($guardCount -eq 0) {
        Add-Check -Name $guardName -Status 'PASS' -Detail 'active provider streams = 0 (baseline)'
    }
    elseif ($guardCount -gt 0) {
        Add-Check -Name $guardName -Status 'FAIL' -Detail ("active provider streams = {0}, expected 0 - a stream may still be open" -f $guardCount)
    }
    else {
        Add-Check -Name $guardName -Status 'FAIL' -Detail 'unexpected negative count from streams-guard'
    }
}

# --- 8. summary --------------------------------------------------------------
$failed = @($script:checks | Where-Object { $_.Status -eq 'FAIL' })
$passed = @($script:checks | Where-Object { $_.Status -eq 'PASS' })
$verdict = if ($failed.Count -eq 0 -and $passed.Count -gt 0) { 'PASS' } else { 'FAIL' }

$table = [System.Collections.Generic.List[string]]::new()
foreach ($c in $script:checks) {
    $detail = if ($c.Detail) { $c.Detail } else { '-' }
    $table.Add(("[pubstream] {0} {1} - {2}" -f $c.Status, $c.Name, $detail))
}
$table.Add("[pubstream] verdict: $verdict ($($passed.Count) pass, $($failed.Count) fail)")

Write-Host ''
foreach ($line in $table) { Write-Host $line }

# Evidence: one dated header plus the same table. Counts, status codes, content type and
# the redacted URL only - no token, no credential, no stream token path segment.
try {
    $evidenceDir = Split-Path -Parent $EvidencePath
    if ($evidenceDir) { New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null }
    $header = @(
        '',
        ("TODO 65 - Cloudflare path route /livetv - public stream sustain - {0}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')),
        ("Public base: {0} (gateway {1}); channel id {2}, {3}; read {4} s, sampled every {5} s." -f $publicBaseTrimmed, $gatewayBase, $(if ($null -ne $channelId) { $channelId } else { 'n/a' }), $channelLabel, $Seconds, $SampleSeconds),
        ("Stream URL (redacted): {0}; content-type {1}; {2:N0} bytes over {3} s." -f $(if ($streamUrl) { Protect-Text $streamUrl } else { '(none issued)' }), $streamContentType, $streamTotalBytes, $streamElapsedSeconds),
        ("streams-guard primary (Mode Check): {0}." -f $(if ($guardOk) { [string]$guardCount } else { 'unavailable after retries' })),
        'SILO_QA_USER/SILO_QA_PASSWORD and the Silo access token are not recorded here.'
    )
    $linesToAdd = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $header) { $linesToAdd.Add($line) }
    foreach ($line in $table) { $linesToAdd.Add($line) }
    Add-Content -LiteralPath $EvidencePath -Value ($linesToAdd -join [Environment]::NewLine) -Encoding utf8NoBOM
}
catch {
    Write-Host ("[pubstream] FAIL evidence file - could not append to {0}: {1}" -f $EvidencePath, (Protect-Text $_.Exception.Message))
    $verdict = 'FAIL'
}

$accessToken = $null

if ($verdict -eq 'PASS') { exit 0 } else { exit 1 }
