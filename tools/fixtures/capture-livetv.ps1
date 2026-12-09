# Grainwave live TV fixture capture
#
# Read-only capture of the live TV sources the sports gateway needs.
#
# Captures, per run, into <OutDir> (default ../grainwave-gateway/tests/Grainwave.Sports.Tests/Fixtures/live/<yyyyMMdd>):
#   dispatcharr-channels.json        selected channels, projected to the gateway's fields
#   dispatcharr-grid.json            six-hour /api/epg/grid/ slice, limited to the selected channels
#   teamarr-managed-channels.json    Teamarr GET /api/v1/channels/managed
#   teamarr-epg.xmltv                Teamarr GET /api/v1/epg/xmltv
#   espn-<league>-<yyyyMMdd>.json    trimmed ESPN scoreboards for the leagues and UTC dates in the window
#   teamarr-unavailable.txt          only when Teamarr could not be read; the rest is still captured
#   capture-manifest.json            request audit trail (including failed attempts), counts, file sizes,
#                                    SHA-256, and cross-source match coverage
#
# Read-only guarantees, enforced in code rather than by convention:
#   * Every request is an HttpClient GET; the helper takes no method parameter and has no body.
#   * Requests are limited to the Dispatcharr, Teamarr and ESPN hosts passed to the script.
#   * Redirects and Dispatcharr pagination links are never followed across hosts or downgraded from
#     HTTPS. Redirects are handled manually (never automatic); every redirect hop and pagination next
#     link must resolve to the origin authority (host/port), pass the scheme, host allowlist, userinfo
#     and settings checks, and never downgrade HTTPS to HTTP before a request is made. Credential
#     headers therefore cannot cross to another host.
#   * Teamarr is limited to the two allowlisted paths. Any other path, and any path containing
#     "/settings" on any host, throws before a request is made.
#   * Nothing is written to the source hosts. The Dispatcharr API key is read before any fixture or
#     response is written (local path, environment, or remote host via ssh + sudo -n), held in memory only,
#     and never printed or written.
#   * Payloads are scrubbed in memory before they reach disk: sensitive JSON members are dropped and
#     secret-bearing text (URL userinfo with a scheme, scheme-relative or bare, credential query
#     parameters, XML attributes and elements, quoted or bare credential assignments, Authorization
#     values, credential JSON members up to 4 escaping rounds in embedded JSON plus a matching-backslash
#     fallback, the API key itself) is replaced with [scrubbed]. A final scan of every written file
#     (gzip decompressed) runs its own checks - not the scrub expressions - over the raw text and up to
#     3 unescaped backslash layers (plus HTML-decoded text), walks parsed .json payloads for sensitive
#     member names and credential-shaped values, must not contain the API key value, and every
#     .json/.xmltv file must still parse, or the capture is deleted and the run fails.
#   * Files over 1 MB are gzipped and the plain file removed. A gzip failure removes both files.
#   * A rerun into a directory this script wrote (identified by capture-manifest.json) removes only the
#     files that manifest lists. Any other non-empty directory is refused, not cleared.
#
# Usage:
#   pwsh -NoProfile -File tools/fixtures/capture-livetv.ps1
#   pwsh -NoProfile -File tools/fixtures/capture-livetv.ps1 -SkipTeamarr -SkipEspn
#   pwsh -NoProfile -File tools/fixtures/capture-livetv.ps1 -OutDir C:\temp\capture
#
# Leagues: the four leagues named in the plan are always requested. When Teamarr is readable, every
# ESPN league id its managed channels reference is added, so Teamarr event channels outside those four
# leagues still have an ESPN event to match against.
#
# The Dispatcharr API key, in order of precedence:
#   -DispatcharrApiKeyFile <path>, then $env:GRAINWAVE_DISPATCHARR_API_KEY, then
#   ssh <SshHost> "sudo -n cat <SshApiKeyPath>".
# The key must be a superuser key: the grid needs it for profile 1.

[CmdletBinding()]
param(
    [string]$OutDir = '',

    [string]$Date = '',

    [string]$DispatcharrUrl = $(if ($env:DISPATCHARR_URL) { $env:DISPATCHARR_URL } else { 'http://192.0.2.10:9191' }),

    [int]$ChannelProfileId = 1,

    [string]$TeamarrUrl = $(if ($env:TEAMARR_URL) { $env:TEAMARR_URL } else { 'http://192.0.2.10:9195' }),

    [string]$EspnBaseUrl = 'https://site.api.espn.com',

    [string[]]$EspnLeagues = @('nfl', 'nba', 'college-football', 'mens-college-basketball'),

    # ISO 8601 UTC; default is one hour before the run, for six hours.
    [string]$StartUtc = '',

    [ValidateRange(1, 168)]
    [int]$WindowHours = 6,

    # Channel names containing any of these (case-insensitive) are captured, plus channels 7000-7999.
    [string]$ChannelNamePattern = 'ESPN|FS1|FOX|NBC|CBS|ABC|TNT|NFL|NBA',

    [string]$DispatcharrApiKeyFile = '',

    [string]$SshHost = $(if ($env:DISPATCHARR_SSH_TARGET) { $env:DISPATCHARR_SSH_TARGET } else { '<ssh-user>@192.0.2.10' }),

    [string]$SshApiKeyPath = $(if ($env:DISPATCHARR_API_KEY_PATH) { $env:DISPATCHARR_API_KEY_PATH } else { '/etc/dispatcharr/apikey' }),

    [int]$GzipThresholdBytes = 1048576,

    [switch]$SkipDispatcharr,

    [switch]$SkipTeamarr,

    [switch]$SkipEspn
)

$ErrorActionPreference = 'Stop'

# ESPN league id -> scoreboard path and groups, mirroring Grainwave.Sports/Leagues.cs in grainwave-gateway.
# The ids are ESPN's own league ids, which is what Teamarr writes in its managed-channel "league"
# member. Extra ids are reachable when Teamarr references them.
$script:EspnLeagueTable = [ordered]@{
    'nfl'                     = @{ Path = 'football/nfl'; Groups = @() }
    'college-football'        = @{ Path = 'football/college-football'; Groups = @('80', '81') }
    'nba'                     = @{ Path = 'basketball/nba'; Groups = @() }
    'wnba'                    = @{ Path = 'basketball/wnba'; Groups = @() }
    'mens-college-basketball' = @{ Path = 'basketball/mens-college-basketball'; Groups = @('50') }
    'womens-college-basketball' = @{ Path = 'basketball/womens-college-basketball'; Groups = @('50') }
    'nhl'                     = @{ Path = 'hockey/nhl'; Groups = @() }
    'mens-college-hockey'     = @{ Path = 'hockey/mens-college-hockey'; Groups = @() }
    'womens-college-hockey'   = @{ Path = 'hockey/womens-college-hockey'; Groups = @() }
    'mlb'                     = @{ Path = 'baseball/mlb'; Groups = @() }
    'usa.1'                   = @{ Path = 'soccer/usa.1'; Groups = @() }
    'eng.1'                   = @{ Path = 'soccer/eng.1'; Groups = @() }
    'esp.1'                   = @{ Path = 'soccer/esp.1'; Groups = @() }
    'ger.1'                   = @{ Path = 'soccer/ger.1'; Groups = @() }
    'ita.1'                   = @{ Path = 'soccer/ita.1'; Groups = @() }
    'fra.1'                   = @{ Path = 'soccer/fra.1'; Groups = @() }
    'uefa.champions'          = @{ Path = 'soccer/uefa.champions'; Groups = @() }
    'mex.1'                   = @{ Path = 'soccer/mex.1'; Groups = @() }
}

# Gateway league ids -> ESPN league ids, for callers that pass our names instead of ESPN's.
$script:EspnLeagueAliases = @{
    'mls'             = 'usa.1'
    'premier-league'  = 'eng.1'
    'la-liga'         = 'esp.1'
    'bundesliga'      = 'ger.1'
    'serie-a'         = 'ita.1'
    'ligue-1'         = 'fra.1'
    'champions-league' = 'uefa.champions'
}

# Teamarr exposes exactly two read-only paths this capture needs. The settings
# endpoint returns the Dispatcharr admin key, so it is never requested.
$teamarrAllowedPaths = @('/api/v1/channels/managed', '/api/v1/epg/xmltv')

# JSON member names that do not survive the capture. Matched case-insensitively.
$sensitiveNamePattern = '(?i)^(api[_-]?key|apikey|x[_-]?api[_-]?key|password|passwd|pwd|secret|client[_-]?secret|xc[_-]?password|xcpassword|token|access[_-]?token|refresh[_-]?token|id[_-]?token|admin[_-]?api[_-]?key|authorization|jwt)$'

# Credential names, shared by the text scrub and the independent audit. Keep the two expressions
# separate from each other: the audit must be able to fail when a scrub rule is wrong.
$script:CredentialKeyPattern = '(?:api[_-]?key|apikey|x[_-]?api[_-]?key|admin[_-]?api[_-]?key|password|passwd|pwd|xc[_-]?password|xcpassword|secret|client[_-]?secret|token|access[_-]?token|refresh[_-]?token|id[_-]?token|jwt)'
$script:CredentialMemberPattern = '(?:api[_-]?key|apikey|x[_-]?api[_-]?key|admin[_-]?api[_-]?key|password|passwd|pwd|xc[_-]?password|xcpassword|secret|client[_-]?secret|token|access[_-]?token|refresh[_-]?token|id[_-]?token|authorization|jwt)'

# The acceptance check from the plan (todo 27). Documented for PowerShell as the single-quoted
# pattern 'xc_password|api_key|"password"'; in double quotes the plan's \" stays a literal backslash
# and the third alternative can never match. Every written file is scanned for it.
$forbiddenContentPattern = '(?i)xc_password|api_key|"password"'

$script:Generator = 'capture-livetv.ps1'
$script:MaxRedirects = 5
$script:Requests = New-Object System.Collections.Generic.List[object]
$script:SecretValues = New-Object System.Collections.Generic.List[string]
$script:ScrubbedCount = 0
$script:WrittenFiles = New-Object System.Collections.Generic.List[object]
$script:AllowedHosts = New-Object System.Collections.Generic.HashSet[string]
$script:OutDirPrepared = $false

function Fail([string]$Message) {
    [Console]::Error.WriteLine("capture-livetv.ps1: $Message")
    # Never leave a half-written capture behind: it may contain unscrubbed data.
    Remove-WrittenFiles
    Write-FailureManifest $Message
    exit 1
}

function Remove-WrittenFiles {
    foreach ($entry in $script:WrittenFiles) {
        $path = $entry.Path
        if (Test-Path -LiteralPath $path) {
            Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
        }
    }
    $script:WrittenFiles.Clear()
}

function Get-UtcStamp {
    return [datetime]::UtcNow.ToString('o')
}

# Writes a metadata-only record of a failed run. No payload is written and no secret is included.
function Test-JsonRecordClean {
    param([string]$Text)

    if ([string]::IsNullOrWhiteSpace($Text)) { return $false }
    if ((Find-TextViolations -Text $Text).Count -gt 0) { return $false }
    try {
        $parsed = $Text | ConvertFrom-Json
        if ((Find-JsonViolations -Node $parsed).Count -gt 0) { return $false }
    }
    catch {
        return $false
    }
    return $true
}

function Write-FailureManifest([string]$Message) {
    if (-not $script:OutDirPrepared -or [string]::IsNullOrWhiteSpace($OutDir)) {
        return
    }
    $manifestPath = Join-Path $OutDir 'capture-manifest.json'
    try {
        $failureManifest = [ordered]@{
            generator    = $script:Generator
            outcome      = 'failed'
            capturedUtc  = Get-UtcStamp
            error        = $Message
            requests     = $script:Requests.ToArray()
            files        = @()
            notes        = @('A failed run removes every captured payload. Only this metadata remains.')
        }
        Remove-SensitiveMembers -Node $failureManifest
        Protect-NodeStrings -Node $failureManifest
        $text = $failureManifest | ConvertTo-Json -Depth 10
        if (-not (Test-JsonRecordClean -Text $text)) {
            # Fail closed: never write a record the audit cannot clear or parse as JSON. The request
            # trail is the most likely place to carry a redirect or error with a credential, so drop it.
            $failureManifest.requests = @()
            $failureManifest.notes = @('A failed run removes every captured payload. The request trail was omitted because it could not be proven clean.')
            Protect-NodeStrings -Node $failureManifest
            $text = $failureManifest | ConvertTo-Json -Depth 10
            if (-not (Test-JsonRecordClean -Text $text)) {
                $failureManifest.error = 'capture failed (error text omitted because it could not be proven clean)'
                $failureManifest.notes = @('A failed run removes every captured payload. Details were omitted because they could not be proven clean.')
                $text = $failureManifest | ConvertTo-Json -Depth 10
                if (-not (Test-JsonRecordClean -Text $text)) {
                    [Console]::Error.WriteLine("capture-livetv.ps1: refusing to write a failure manifest that fails the scrub or JSON audit.")
                    return
                }
            }
        }
        [System.IO.File]::WriteAllText($manifestPath, $text, (New-Object System.Text.UTF8Encoding($false)))
        $writtenText = [System.IO.File]::ReadAllText($manifestPath)
        if (-not (Test-JsonRecordClean -Text $writtenText)) {
            Remove-Item -LiteralPath $manifestPath -Force -ErrorAction SilentlyContinue
            [Console]::Error.WriteLine("capture-livetv.ps1: removed failure manifest because post-write verification failed.")
        }
    }
    catch {
        Remove-Item -LiteralPath $manifestPath -Force -ErrorAction SilentlyContinue
        # Best effort only; the original failure is what the caller reports.
        [Console]::Error.WriteLine("capture-livetv.ps1: could not write the failure manifest: $($_.Exception.ToString())")
        [Console]::Error.WriteLine("capture-livetv.ps1: at: $($_.ScriptStackTrace)")
    }
}

# ---------------------------------------------------------------- secret handling

function Write-ScrubbedJsonElement {
    param(
        [System.Text.Json.JsonElement]$Element,
        [System.Text.Json.Utf8JsonWriter]$Writer,
        [bool]$KeepScrubMarker,
        [ref]$Changed
    )

    switch ($Element.ValueKind) {
        ([System.Text.Json.JsonValueKind]::Object) {
            $Writer.WriteStartObject()
            $hadSensitive = $false
            $seenNames = New-Object System.Collections.Generic.HashSet[string]
            foreach ($prop in $Element.EnumerateObject()) {
                if ($prop.Name -match $sensitiveNamePattern) {
                    $hadSensitive = $true
                    $Changed.Value = $true
                    continue
                }
                if ($seenNames.Add($prop.Name)) {
                    $Writer.WritePropertyName($prop.Name)
                    Write-ScrubbedJsonElement -Element $prop.Value -Writer $Writer -KeepScrubMarker $KeepScrubMarker -Changed $Changed
                }
                else {
                    $Changed.Value = $true
                }
            }
            if ($hadSensitive -and $KeepScrubMarker) {
                $markerName = '_scrubbed'
                $suffix = 2
                while ($seenNames.Contains($markerName)) {
                    $markerName = "_scrubbed_$suffix"
                    $suffix++
                }
                $Writer.WriteString($markerName, '[scrubbed]')
            }
            $Writer.WriteEndObject()
        }
        ([System.Text.Json.JsonValueKind]::Array) {
            $Writer.WriteStartArray()
            foreach ($item in $Element.EnumerateArray()) {
                Write-ScrubbedJsonElement -Element $item -Writer $Writer -KeepScrubMarker $KeepScrubMarker -Changed $Changed
            }
            $Writer.WriteEndArray()
        }
        ([System.Text.Json.JsonValueKind]::String) {
            $raw = $Element.GetString()
            $clean = Protect-TextIfNeeded $raw
            if (-not [string]::Equals($clean, $raw, [StringComparison]::Ordinal)) {
                $Changed.Value = $true
            }
            $Writer.WriteStringValue($clean)
        }
        default {
            $Element.WriteTo($Writer)
        }
    }
}

function Protect-JsonText {
    param(
        [string]$Text,
        [bool]$KeepScrubMarker = $true,
        [bool]$Indented = $false
    )

    if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
    $trimmed = $Text.Trim()
    if (-not (($trimmed.StartsWith('{') -and $trimmed.EndsWith('}')) -or ($trimmed.StartsWith('[') -and $trimmed.EndsWith(']')))) {
        return $null
    }

    $doc = $null
    try {
        $docOptions = [System.Text.Json.JsonDocumentOptions]::new()
        $docOptions.MaxDepth = 64
        $doc = [System.Text.Json.JsonDocument]::Parse($Text, $docOptions)
        $stream = [System.IO.MemoryStream]::new()
        try {
            $writerOptions = [System.Text.Json.JsonWriterOptions]::new()
            $writerOptions.Indented = $Indented
            $writerOptions.Encoder = [System.Text.Encodings.Web.JavaScriptEncoder]::UnsafeRelaxedJsonEscaping
            $writer = [System.Text.Json.Utf8JsonWriter]::new($stream, $writerOptions)
            $changed = $false
            try {
                Write-ScrubbedJsonElement -Element $doc.RootElement -Writer $writer -KeepScrubMarker $KeepScrubMarker -Changed ([ref]$changed)
                $writer.Flush()
            }
            finally {
                $writer.Dispose()
            }
            if (-not $changed) {
                return $Text
            }
            return [System.Text.Encoding]::UTF8.GetString($stream.ToArray())
        }
        finally {
            $stream.Dispose()
        }
    }
    catch {
        return $null
    }
    finally {
        if ($doc) { $doc.Dispose() }
    }
}

function Find-MatchingJsonBrace {
    param(
        [string]$Text,
        [int]$StartIndex,
        [int]$BackslashQuoteDepth
    )

    $depth = 0
    $inString = $false
    $len = $Text.Length
    $i = $StartIndex
    while ($i -lt $len) {
        $ch = $Text[$i]
        if ($BackslashQuoteDepth -eq 0) {
            if ($inString) {
                if ($ch -eq '\') {
                    $i += 2
                    continue
                }
                if ($ch -eq '"') {
                    $inString = $false
                }
            }
            else {
                if ($ch -eq '"') {
                    $inString = $true
                }
                elseif ($ch -eq '{') {
                    $depth++
                }
                elseif ($ch -eq '}') {
                    $depth--
                    if ($depth -eq 0) { return $i }
                }
            }
            $i++
        }
        else {
            if ($ch -eq '\') {
                $runStart = $i
                while ($i -lt $len -and $Text[$i] -eq '\') { $i++ }
                $runLen = $i - $runStart
                if ($i -lt $len -and $Text[$i] -eq '"') {
                    if ($runLen -eq $BackslashQuoteDepth) {
                        $inString = -not $inString
                        $i++
                        continue
                    }
                    # Escaped quote inside string at this escape depth; stay in current state.
                    $i++
                    continue
                }
                continue
            }
            if (-not $inString) {
                if ($ch -eq '{') { $depth++ }
                elseif ($ch -eq '}') {
                    $depth--
                    if ($depth -eq 0) { return $i }
                }
            }
            $i++
        }
    }
    return -1
}

function Protect-EmbeddedJson {
    param([string]$Text)

    if ([string]::IsNullOrEmpty($Text) -or -not $Text.Contains('{') -or -not $Text.Contains('"')) {
        return $Text
    }

    $sb = [System.Text.StringBuilder]::new($Text.Length)
    $len = $Text.Length
    $i = 0
    while ($i -lt $len) {
        if ($Text[$i] -ne '{') {
            $null = $sb.Append($Text[$i])
            $i++
            continue
        }

        $j = $i + 1
        while ($j -lt $len -and [char]::IsWhiteSpace($Text[$j])) { $j++ }
        $bsCount = 0
        while ($j -lt $len -and $Text[$j] -eq '\') {
            $bsCount++
            $j++
        }
        if ($j -ge $len -or $Text[$j] -ne '"') {
            $null = $sb.Append($Text[$i])
            $i++
            continue
        }

        $end = Find-MatchingJsonBrace -Text $Text -StartIndex $i -BackslashQuoteDepth $bsCount
        if ($end -lt 0) {
            $null = $sb.Append($Text[$i])
            $i++
            continue
        }

        $candidate = $Text.Substring($i, $end - $i + 1)
        if ($bsCount -eq 0) {
            $scrubbed = Protect-JsonText -Text $candidate -KeepScrubMarker $true -Indented $false
            if ($null -ne $scrubbed) {
                $null = $sb.Append($scrubbed)
                $i = $end + 1
                continue
            }
        }
        else {
            $unescaped = $candidate
            $parsedJson = $null
            $rounds = 0
            for ($r = 1; $r -le 4; $r++) {
                $unescaped = [regex]::Replace($unescaped, '\\(\\|")', '$1')
                $tryScrubbed = Protect-JsonText -Text $unescaped -KeepScrubMarker $true -Indented $false
                if ($null -ne $tryScrubbed) {
                    $parsedJson = $tryScrubbed
                    $rounds = $r
                    break
                }
            }
            if ($null -ne $parsedJson) {
                $reEscaped = $parsedJson
                if ($bsCount -eq 2 -and $rounds -eq 2 -and $candidate.Contains('\\"')) {
                    # Non-standard 2-backslash quote escaping (\\" without \\\\ inside keys)
                    $reEscaped = $reEscaped.Replace('\', '\\').Replace('"', '\\"')
                }
                else {
                    for ($r = 0; $r -lt $rounds; $r++) {
                        $reEscaped = $reEscaped.Replace('\', '\\').Replace('"', '\"')
                    }
                }
                $null = $sb.Append($reEscaped)
                $i = $end + 1
                continue
            }
        }

        $null = $sb.Append($Text[$i])
        $i++
    }

    return $sb.ToString()
}

function ConvertFrom-SecureXml {
    param([string]$Text)

    $settings = [System.Xml.XmlReaderSettings]::new()
    $settings.DtdProcessing = [System.Xml.DtdProcessing]::Prohibit
    $settings.XmlResolver = $null
    $sr = [System.IO.StringReader]::new($Text)
    try {
        $xr = [System.Xml.XmlReader]::Create($sr, $settings)
        try {
            $doc = [System.Xml.XmlDocument]::new()
            $doc.XmlResolver = $null
            $doc.PreserveWhitespace = $true
            $doc.Load($xr)
            return $doc
        }
        finally {
            $xr.Dispose()
        }
    }
    finally {
        $sr.Dispose()
    }
}

function Protect-XmlNode {
    param(
        [System.Xml.XmlDocument]$Document,
        [System.Xml.XmlNode]$Node,
        [ref]$Changed
    )

    if ($null -eq $Node) { return }

    if ($Node -is [System.Xml.XmlElement]) {
        foreach ($attr in @($Node.Attributes)) {
            if ($attr.LocalName -match $sensitiveNamePattern -or $attr.Name -match $sensitiveNamePattern) {
                $null = $Node.Attributes.Remove($attr)
                $Changed.Value = $true
                continue
            }
            $cleanAttr = Protect-TextIfNeeded $attr.Value
            if (-not [string]::Equals($cleanAttr, $attr.Value, [StringComparison]::Ordinal)) {
                $attr.Value = $cleanAttr
                $Changed.Value = $true
            }
        }

        if ($Node.LocalName -match $sensitiveNamePattern) {
            if ($Node.LocalName -match '(?i)xc_password|api_key') {
                if ($Node.ParentNode -is [System.Xml.XmlElement]) {
                    $replacement = $Document.CreateElement('scrubbed')
                    $null = $replacement.AppendChild($Document.CreateTextNode('[scrubbed]'))
                    $null = $Node.ParentNode.ReplaceChild($replacement, $Node)
                    $Changed.Value = $true
                    return
                }
            }
            $needsTextReset = $true
            if ($Node.ChildNodes.Count -eq 1 -and $Node.FirstChild.NodeType -eq [System.Xml.XmlNodeType]::Text -and $Node.InnerText -ceq '[scrubbed]') {
                $needsTextReset = $false
            }
            if ($needsTextReset) {
                while ($Node.HasChildNodes) {
                    $null = $Node.RemoveChild($Node.FirstChild)
                }
                $null = $Node.AppendChild($Document.CreateTextNode('[scrubbed]'))
                $Changed.Value = $true
            }
            return
        }

        foreach ($child in @($Node.ChildNodes)) {
            Protect-XmlNode -Document $Document -Node $child -Changed $Changed
        }
        return
    }

    if ($Node -is [System.Xml.XmlText] -or $Node -is [System.Xml.XmlCDataSection]) {
        $cleanText = Protect-TextIfNeeded $Node.Value
        if (-not [string]::Equals($cleanText, $Node.Value, [StringComparison]::Ordinal)) {
            $Node.Value = $cleanText
            $Changed.Value = $true
        }
        return
    }

    if ($Node -is [System.Xml.XmlComment]) {
        $cleanComment = Protect-TextIfNeeded $Node.Value
        if (-not [string]::Equals($cleanComment, $Node.Value, [StringComparison]::Ordinal)) {
            $Node.Value = $cleanComment.Replace('--', '- -')
            $Changed.Value = $true
        }
        return
    }

    foreach ($child in @($Node.ChildNodes)) {
        Protect-XmlNode -Document $Document -Node $child -Changed $Changed
    }
}

function Protect-XmlText {
    param([string]$Text)

    if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
    $trimmed = $Text.Trim()
    if (-not ($trimmed.StartsWith('<') -and $trimmed.EndsWith('>'))) {
        return $null
    }

    try {
        $doc = ConvertFrom-SecureXml -Text $Text
        $changed = $false
        Protect-XmlNode -Document $doc -Node $doc.DocumentElement -Changed ([ref]$changed)
        if (-not $changed) {
            return $Text
        }
        $hasDecl = ($null -ne $doc.FirstChild -and $doc.FirstChild.NodeType -eq [System.Xml.XmlNodeType]::XmlDeclaration)
        $writerSettings = [System.Xml.XmlWriterSettings]::new()
        $writerSettings.OmitXmlDeclaration = (-not $hasDecl)
        $writerSettings.Encoding = New-Object System.Text.UTF8Encoding($false)
        $ms = [System.IO.MemoryStream]::new()
        try {
            $xw = [System.Xml.XmlWriter]::Create($ms, $writerSettings)
            try { $doc.Save($xw) } finally { $xw.Dispose() }
            return [System.Text.Encoding]::UTF8.GetString($ms.ToArray())
        }
        finally {
            $ms.Dispose()
        }
    }
    catch {
        return $null
    }
}

function Protect-Text {
    param([string]$Text)

    if ([string]::IsNullOrEmpty($Text)) {
        return $Text
    }

    $result = $Text
    foreach ($secret in $script:SecretValues) {
        if ($secret.Length -ge 8) {
            $result = $result.Replace($secret, '[scrubbed]')
            $escaped = [uri]::EscapeDataString($secret)
            if ($escaped -ne $secret) {
                $result = $result.Replace($escaped, '[scrubbed]')
            }
        }
    }

    # Structure-aware JSON handling when the whole text is a valid JSON document/array.
    $jsonProtected = Protect-JsonText -Text $result -KeepScrubMarker $true -Indented $false
    if ($null -ne $jsonProtected) {
        return $jsonProtected
    }

    # Structure-aware XML handling when the whole text is a valid XML document/element.
    $xmlProtected = Protect-XmlText -Text $result
    if ($null -ne $xmlProtected) {
        return $xmlProtected
    }

    # Structure-aware handling for embedded JSON objects (raw or backslash-escaped) inside prose.
    $result = Protect-EmbeddedJson -Text $result

    # URL userinfo, e.g. http://user:pass@host/path. The whole userinfo (and its @) goes, so the
    # scrubbed URL cannot itself look like a credential-bearing URL.
    $result = $result -replace '(?i)(\b[a-z][a-z0-9+.-]*://)[^/\s"''<>@]+@', '$1[scrubbed]'
    # Scheme-relative userinfo, e.g. //user:pass@host/path. This is the form a redirect Location or
    # an embedded link takes, and it carries no scheme to anchor on.
    $result = $result -replace '(?i)(?<![:/\w])(//)[^/\s"''<>@]+@', '$1[scrubbed]'
    # Bare userinfo, e.g. user:pass@host. Only a user:pass pair is treated as a credential: plain
    # addresses (alice@example.com, @handle, mailto:) and time-like pairs (12:30@venue) stay intact.
    $result = $result -replace '(?i)(?<![\w:/.])(?!(?:mailto|tel|urn|data|magnet|file|ftp|sftp|ssh|git|news|irc|sip|sms|geo|callto|about|blob|javascript)\b)(?!\d+:\d+@)[a-z0-9._~%+-]+:[^\s"''@/:<>]+@', '[scrubbed]'
    # Credential query parameters.
    $result = $result -replace ('(?i)([?&](?:' + $script:CredentialMemberPattern + ')=)[^&\s"''<>]*'), '$1[scrubbed]'
    # Authorization header values embedded in text.
    $result = $result -replace '(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]{8,}', '$1 [scrubbed]'

    # Embedded XML/HTML snippets (e.g. inside prose or escaped strings):
    # 1) Remove credential attributes inside <tag ...> in any quote style (escaped or unescaped)
    #    so access_token="val" never degrades into unquoted invalid XML like access_token=[scrubbed].
    if ($result.Contains('<')) {
        $attrRemovalPattern = '(?i)\s+(?:' + $script:CredentialMemberPattern + ')\s*=\s*(?:\\*"(?:[^"\\]|\\.)*?\\*"|\\*''(?:[^''\\]|\\.)*?\\*''|[^\s"'';<>]+(?<!/))'
        $result = [regex]::Replace($result, '(?s)<[A-Za-z_:][^>]*>', {
            param($m)
            return [regex]::Replace($m.Value, $attrRemovalPattern, '')
        })
        # 2) XML/HTML credential elements, with or without attributes or namespace prefix.
        $xmlElemPattern = '(?is)<(?<tag>(?:[A-Za-z_][\w.-]*:)?(?:' + $script:CredentialMemberPattern + '))(?<attrs>\s+(?:[^>"''\\]|\\.|"(?:[^"\\]|\\.)*"|''(?:[^''\\]|\\.)*'')*)?>(?<inner>(?:(?!</\k<tag>\s*>).)*)</\k<tag>\s*>'
        $result = [regex]::Replace($result, $xmlElemPattern, {
            param($m)
            $tag = $m.Groups['tag'].Value
            if ($tag -match '(?i)xc_password|api_key') {
                return '<scrubbed>[scrubbed]</scrubbed>'
            }
            return "<$tag$($m.Groups['attrs'].Value)>[scrubbed]</$tag>"
        })
    }

    # Non-greedy fallback for malformed/truncated JSON credential members (quoted or numeric/bool/null
    # values) with unescaped or matching backslash-escaped quotes. Never eats across sibling members or outer closing quotes.
    $result = $result -replace ('(?i)"(?:' + $script:CredentialMemberPattern + ')"\s*:\s*(?:"(?:[^"\\]|\\.)*?"|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|true\b|false\b|null\b)'), '[scrubbed]'
    $result = $result -replace ('(?i)(\\+")(?:' + $script:CredentialMemberPattern + ')\1\s*:\s*(?:\1(?:(?!(?<!\\)\1).)*?\1|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|true\b|false\b|null\b)'), '[scrubbed]'

    # Credential assignments in free text, quoted (either style, escaped or not) or bare, after '='
    # or ':'. Only the value is replaced, so the surrounding text keeps its meaning.
    $result = $result -replace ('(?i)(\b(?:' + $script:CredentialKeyPattern + ')\b\s*[=:]\s*)(?!\[scrubbed\])(?:"(?:[^"\\]|\\.)*?"|(?<qbs>\\+)"(?:(?!(?<!\\)\k<qbs>").)*?\k<qbs>"|''(?:[^''\\]|\\.)*?''|(?<qbs2>\\+)''(?:(?!(?<!\\)\k<qbs2>'').)*?\k<qbs2>''|[^\s"''<>&,;}\]\\]+)'), '$1[scrubbed]'
    # Last resort: the exact tokens the capture must not ship, removed from prose too.
    $result = $result -replace '(?i)xc_password|api_key|"password"', '[scrubbed]'

    return $result
}

# The audit never calls Protect-Text. It has its own expressions and it also looks through escaped
# layers, so a wrong scrub rule (for example a label removed while the value stayed) cannot hide the
# same text from the check.
function Get-TextAuditLayers {
    param([string]$Text)

    $layers = New-Object System.Collections.Generic.List[string]
    if ([string]::IsNullOrEmpty($Text)) { return $layers }

    $layers.Add($Text)
    $current = $Text
    for ($round = 0; $round -lt 3; $round++) {
        # Undo one JSON string-escaping layer at a time: \\ and \" in a single pass.
        # A secret that survived an escaped form shows up as plain text on one of these layers.
        $next = [regex]::Replace($current, '\\(\\|")', '$1')
        if ($next -eq $current) { break }
        $layers.Add($next)
        $current = $next
    }
    if ($Text.Contains('&') -and $Text.Contains(';')) {
        $decoded = [System.Net.WebUtility]::HtmlDecode($Text)
        if ($decoded -ne $Text) { $layers.Add($decoded) }
    }
    return $layers
}

function Find-TextViolations {
    param([string]$Text)

    $violations = New-Object System.Collections.Generic.List[string]
    if ([string]::IsNullOrEmpty($Text)) { return $violations }

    $hasBackslash = $Text.Contains('\')
    # Always check registered secret values, even when the text contains no credential keywords or
    # punctuation (e.g. a registered hex API key in innocuous prose).
    foreach ($secret in $script:SecretValues) {
        if ($secret.Length -lt 8) { continue }
        $escaped = [uri]::EscapeDataString($secret)
        $checkLayers = if ($hasBackslash) { Get-TextAuditLayers -Text $Text } else { @($Text) }
        foreach ($layer in $checkLayers) {
            if ($layer.Contains($secret)) {
                $violations.Add('API key value')
                break
            }
            if ($escaped -ne $secret -and $layer.Contains($escaped)) {
                $violations.Add('escaped API key value')
                break
            }
        }
    }

    # Cheap gate for pattern-based checks: a string with none of these shapes cannot hold a
    # credential pattern this audit looks for.
    if ($Text -notmatch '(?i)password|passwd|pwd|api[_-]?key|apikey|xc[_-]?password|xcpassword|secret|token|bearer|basic|authorization|jwt|@|\\|&') {
        return $violations
    }
    $layers = Get-TextAuditLayers -Text $Text

    foreach ($layer in $layers) {
        if ($layer -match $forbiddenContentPattern) {
            $violations.Add('forbidden token')
            break
        }
    }

    $memberPattern = '(?i)"(?:' + $script:CredentialMemberPattern + ')"\s*:\s*(?!"\[scrubbed\]")(?:"|''|-?\d|true\b|false\b|null\b|\{|\[)'
    $assignmentPattern = '(?i)\b(?:' + $script:CredentialKeyPattern + ')\b\s*[=:]\s*(?!\[scrubbed\])(?:\\*["'']|[^\s"''<>&,;}\]])'
    $authorizationPattern = '(?i)\b(?:bearer|basic)\s+(?!\[scrubbed\])[a-z0-9._~+/=-]{8,}'
    $xmlElemPattern = '(?is)<(?<tag>(?:[A-Za-z_][\w.-]*:)?(?:' + $script:CredentialMemberPattern + '))(?:\s+(?:[^>"''\\]|\\.|"(?:[^"\\]|\\.)*"|''(?:[^''\\]|\\.)*'')*)?>(?<inner>(?:(?!</\k<tag>\s*>).)*)</\k<tag>\s*>'
    $xmlAttrPattern = '(?i)<[A-Za-z_:][\w.:-]*(?:\s+[A-Za-z_:][\w.:-]*\s*=\s*(?:\\*"(?:[^"\\]|\\.)*\\*"|\\*''(?:[^''\\]|\\.)*\\*''|[^\s"'';<>]+))*\s+(?:' + $script:CredentialMemberPattern + ')\s*='
    $userInfoPatterns = @(
        '(?i)(?:\b[a-z][a-z0-9+.-]*:)?//[^/\s"''<>@]+@',
        '(?i)(?<![\w:/.])(?!(?:mailto|tel|urn|data|magnet|file|ftp|sftp|ssh|git|news|irc|sip|sms|geo|callto|about|blob|javascript)\b)(?!\d+:\d+@)[a-z0-9._~%+-]+:[^\s"''@/:<>]+@'
    )

    $found = $false
    foreach ($layer in $layers) {
        if ($layer -match $memberPattern) { $violations.Add('credential member value'); $found = $true; break }
    }
    if (-not $found) {
        foreach ($layer in $layers) {
            if ($layer -match $assignmentPattern) { $violations.Add('credential assignment'); break }
        }
    }
    $found = $false
    foreach ($layer in $layers) {
        if ($layer -match $authorizationPattern) { $violations.Add('authorization value'); $found = $true; break }
    }
    if (-not $found) {
        foreach ($layer in $layers) {
            foreach ($pattern in $userInfoPatterns) {
                if ($layer -match $pattern) { $violations.Add('URL userinfo'); $found = $true; break }
            }
            if ($found) { break }
        }
    }
    foreach ($layer in $layers) {
        if ($layer.Contains('<')) {
            $elemMatches = [regex]::Matches($layer, $xmlElemPattern)
            $elemDirty = $false
            foreach ($em in $elemMatches) {
                if ($em.Groups['inner'].Value.Trim() -ne '[scrubbed]') {
                    $elemDirty = $true
                    break
                }
            }
            if ($elemDirty) {
                $violations.Add('XML credential element')
                break
            }
        }
    }
    foreach ($layer in $layers) {
        if ($layer.Contains('<') -and $layer -match $xmlAttrPattern) {
            $violations.Add('XML credential attribute')
            break
        }
    }

    return $violations
}

function Find-XmlViolations {
    param([System.Xml.XmlNode]$Node)

    $violations = New-Object System.Collections.Generic.List[string]
    if ($null -eq $Node) { return $violations }

    if ($Node -is [System.Xml.XmlDocument]) {
        foreach ($violation in (Find-XmlViolations -Node $Node.DocumentElement)) { $violations.Add($violation) }
        return $violations
    }

    if ($Node -is [System.Xml.XmlElement]) {
        foreach ($attr in @($Node.Attributes)) {
            if ($attr.LocalName -match $sensitiveNamePattern -or $attr.Name -match $sensitiveNamePattern) {
                $violations.Add('XML credential attribute')
            }
            foreach ($violation in (Find-TextViolations -Text $attr.Value)) { $violations.Add($violation) }
        }
        if ($Node.LocalName -match $sensitiveNamePattern) {
            $hasChildElements = $false
            foreach ($child in $Node.ChildNodes) {
                if ($child -is [System.Xml.XmlElement]) { $hasChildElements = $true; break }
            }
            if ($hasChildElements -or $Node.InnerText.Trim() -ne '[scrubbed]') {
                $violations.Add('XML credential element')
            }
            return $violations
        }
        foreach ($child in $Node.ChildNodes) {
            foreach ($violation in (Find-XmlViolations -Node $child)) { $violations.Add($violation) }
        }
        return $violations
    }

    if ($Node -is [System.Xml.XmlText] -or $Node -is [System.Xml.XmlCDataSection] -or $Node -is [System.Xml.XmlComment]) {
        foreach ($violation in (Find-TextViolations -Text $Node.Value)) { $violations.Add($violation) }
    }

    return $violations
}

# Walks a parsed payload so member names and string values are audited after JSON unescaping, which is
# the layer a raw-byte scan cannot see.
function Find-JsonViolations {
    param($Node, [System.Collections.Generic.HashSet[string]]$Seen = $null)

    $violations = New-Object System.Collections.Generic.List[string]
    if ($null -eq $Node) { return $violations }

    if ($Node -is [string]) {
        # Repeated values (dates, ids, channel names) are audited once per file.
        if ($null -ne $Seen -and -not $Seen.Add($Node)) { return $violations }
        foreach ($violation in (Find-TextViolations -Text $Node)) { $violations.Add($violation) }
        return $violations
    }

    if ($Node -is [System.Management.Automation.PSCustomObject]) {
        foreach ($property in @($Node.PSObject.Properties)) {
            if ($property.Name -match $sensitiveNamePattern) {
                $violations.Add('sensitive member survived')
                continue
            }
            foreach ($violation in (Find-JsonViolations -Node $property.Value -Seen $Seen)) { $violations.Add($violation) }
        }
        return $violations
    }

    if ($Node -is [System.Collections.IDictionary]) {
        foreach ($key in @($Node.Keys)) {
            if ([string]$key -match $sensitiveNamePattern) {
                $violations.Add('sensitive member survived')
                continue
            }
            foreach ($violation in (Find-JsonViolations -Node $Node[$key] -Seen $Seen)) { $violations.Add($violation) }
        }
        return $violations
    }

    if ($Node -is [System.Collections.IEnumerable] -and $Node -isnot [string]) {
        foreach ($item in $Node) {
            foreach ($violation in (Find-JsonViolations -Node $item -Seen $Seen)) { $violations.Add($violation) }
        }
    }

    return $violations
}

function Assert-TextIsClean {
    param([string]$Text, [string]$What)

    $violations = @(Find-TextViolations -Text $Text | Select-Object -Unique)
    if ($violations.Count -gt 0) {
        throw ("{0} is not clean after scrubbing: {1}." -f $What, ($violations -join ', '))
    }
}

function Assert-JsonTextIsClean {
    param([string]$Text, [string]$What)

    Assert-TextIsClean -Text $Text -What $What
    $parsed = $null
    try { $parsed = $Text | ConvertFrom-Json }
    catch { throw ("{0} is not valid JSON after scrubbing: {1}" -f $What, $_.Exception.Message) }
    if ($null -ne $parsed) {
        $seen = New-Object System.Collections.Generic.HashSet[string]
        $jsonViolations = @(Find-JsonViolations -Node $parsed -Seen $seen | Select-Object -Unique)
        if ($jsonViolations.Count -gt 0) {
            throw ("{0} is not clean after scrubbing: {1}." -f $What, ($jsonViolations -join ', '))
        }
    }
}

function Assert-XmlTextIsClean {
    param([string]$Text, [string]$What)

    Assert-TextIsClean -Text $Text -What $What
    $doc = $null
    try { $doc = ConvertFrom-SecureXml -Text $Text }
    catch { throw ("{0} is not valid XML after scrubbing: {1}" -f $What, $_.Exception.Message) }
    $xmlViolations = @(Find-XmlViolations -Node $doc | Select-Object -Unique)
    if ($xmlViolations.Count -gt 0) {
        throw ("{0} is not clean after scrubbing: {1}." -f $What, ($xmlViolations -join ', '))
    }
}

# Only strings that can contain a credential are run through the full scrub. This keeps the pass
# over a 7000-programme guide fast without skipping any payload field.
function Protect-TextIfNeeded {
    param([string]$Text)

    if ([string]::IsNullOrEmpty($Text)) { return $Text }

    $needsScrub = $Text -match '(?i)password|passwd|pwd|api[_-]?key|apikey|xc[_-]?password|xcpassword|secret|token|bearer|basic|authorization|jwt|://|@'
    if (-not $needsScrub) {
        foreach ($secret in $script:SecretValues) {
            if ($secret.Length -ge 8) {
                if ($Text.Contains($secret)) { $needsScrub = $true; break }
                $escaped = [uri]::EscapeDataString($secret)
                if ($escaped -ne $secret -and $Text.Contains($escaped)) { $needsScrub = $true; break }
            }
        }
    }
    if (-not $needsScrub) { return $Text }
    return Protect-Text $Text
}

# Scrubs every string value of a parsed payload before it is serialized. Doing this in the object
# graph means a JSON string value is scrubbed while its quotes are real quotes, not \" escapes.
function Protect-NodeStrings {
    param($Node)

    if ($null -eq $Node) { return }

    if ($Node -is [string]) { return }

    if ($Node -is [System.Management.Automation.PSCustomObject]) {
        foreach ($property in @($Node.PSObject.Properties)) {
            $value = $property.Value
            if ($value -is [string]) {
                $clean = Protect-TextIfNeeded $value
                if (-not [object]::ReferenceEquals($clean, $value)) { $Node.($property.Name) = $clean }
            }
            else {
                Protect-NodeStrings -Node $value
            }
        }
        return
    }

    if ($Node -is [System.Collections.IDictionary]) {
        foreach ($key in @($Node.Keys)) {
            $value = $Node[$key]
            if ($value -is [string]) {
                $clean = Protect-TextIfNeeded $value
                if (-not [object]::ReferenceEquals($clean, $value)) { $Node[$key] = $clean }
            }
            else {
                Protect-NodeStrings -Node $value
            }
        }
        return
    }

    if ($Node -is [System.Collections.IList]) {
        for ($index = 0; $index -lt $Node.Count; $index++) {
            $value = $Node[$index]
            if ($value -is [string]) {
                $clean = Protect-TextIfNeeded $value
                if (-not [object]::ReferenceEquals($clean, $value)) { $Node[$index] = $clean }
            }
            else {
                Protect-NodeStrings -Node $value
            }
        }
    }
}

function Remove-SensitiveMembers {
    param($Node)

    if ($null -eq $Node) {
        return
    }

    if ($Node -is [System.Management.Automation.PSCustomObject]) {
        foreach ($property in @($Node.PSObject.Properties)) {
            if ($property.Name -match $sensitiveNamePattern) {
                $Node.PSObject.Properties.Remove($property.Name)
                $script:ScrubbedCount++
                continue
            }
            Remove-SensitiveMembers -Node $property.Value
        }
        return
    }

    if ($Node -is [System.Collections.IDictionary]) {
        foreach ($key in @($Node.Keys)) {
            if ([string]$key -match $sensitiveNamePattern) {
                $Node.Remove($key)
                $script:ScrubbedCount++
                continue
            }
            Remove-SensitiveMembers -Node $Node[$key]
        }
        return
    }

    if ($Node -is [System.Collections.IEnumerable] -and $Node -isnot [string]) {
        foreach ($item in $Node) {
            Remove-SensitiveMembers -Node $item
        }
    }
}

function Assert-ApiKeyShape {
    param([string]$Value, [string]$Source)

    if ($Value.Length -lt 16) {
        Fail "the Dispatcharr API key from $Source looks too short; refusing to use it."
    }
    if ($Value -notmatch '^[\x21-\x7E]{16,512}$') {
        Fail "the Dispatcharr API key from $Source has an unexpected shape; refusing to use it."
    }
}

function Get-DispatcharrApiKey {
    if (-not [string]::IsNullOrWhiteSpace($DispatcharrApiKeyFile)) {
        if (-not (Test-Path -LiteralPath $DispatcharrApiKeyFile)) {
            Fail "the API key file '$DispatcharrApiKeyFile' does not exist."
        }
        $value = ([System.IO.File]::ReadAllText($DispatcharrApiKeyFile)).Trim()
        Assert-ApiKeyShape -Value $value -Source 'the key file'
        $script:SecretValues.Add($value)
        Write-Host "API key loaded from file (length $($value.Length))."
        return $value
    }

    if (-not [string]::IsNullOrWhiteSpace($env:GRAINWAVE_DISPATCHARR_API_KEY)) {
        $value = $env:GRAINWAVE_DISPATCHARR_API_KEY.Trim()
        Assert-ApiKeyShape -Value $value -Source 'GRAINWAVE_DISPATCHARR_API_KEY'
        $script:SecretValues.Add($value)
        Write-Host "API key loaded from GRAINWAVE_DISPATCHARR_API_KEY (length $($value.Length))."
        return $value
    }

    if ([string]::IsNullOrWhiteSpace($SshHost)) {
        Fail 'no Dispatcharr API key source: pass -DispatcharrApiKeyFile, set GRAINWAVE_DISPATCHARR_API_KEY, or configure -SshHost.'
    }
    if ($SshHost -notmatch '^[A-Za-z0-9._@:-]+$') {
        Fail "refusing ssh host '$SshHost': it contains characters ssh would treat as options or syntax."
    }
    # The path is interpolated into a remote shell command, so allow only characters that cannot
    # break out of the single-quoted argument.
    if ($SshApiKeyPath -notmatch '^[A-Za-z0-9._/@+-]+$') {
        Fail "refusing remote key path '$SshApiKeyPath': it contains characters that are unsafe to quote in a remote shell."
    }

    $remoteCommand = "sudo -n cat -- '$SshApiKeyPath'"
    $sshArgs = @('-o', 'BatchMode=yes', '-o', 'ConnectTimeout=10', '--', $SshHost, $remoteCommand)
    $stderrPath = [System.IO.Path]::GetTempFileName()
    try {
        $value = (& ssh @sshArgs 2>$stderrPath | Out-String).Trim()
        $exitCode = $LASTEXITCODE
        $stderr = ''
        if (Test-Path -LiteralPath $stderrPath) {
            $stderr = ([System.IO.File]::ReadAllText($stderrPath)).Trim()
        }
        # Register a plausible key before any diagnostic, so a key echoed to stderr is scrubbed too.
        if ($value.Length -ge 8 -and $value.Length -le 4096) { $script:SecretValues.Add($value) }
        if ($exitCode -ne 0 -or [string]::IsNullOrWhiteSpace($value)) {
            $diag = if ($stderr) { " stderr: $(Protect-Text $stderr)" } else { '' }
            Fail "could not read the Dispatcharr API key over ssh from $SshHost ($SshApiKeyPath); exit code $exitCode.$diag Pass -DispatcharrApiKeyFile instead."
        }
        if ($stderr) {
            Write-Warning "ssh reported on stderr while reading the key: $(Protect-Text $stderr)"
        }
    }
    finally {
        Remove-Item -LiteralPath $stderrPath -Force -ErrorAction SilentlyContinue
    }

    Assert-ApiKeyShape -Value $value -Source "ssh $SshHost"
    Write-Host "API key loaded over ssh from $SshHost (length $($value.Length))."
    return $value
}

# ---------------------------------------------------------------- HTTP

function Assert-RequestTarget {
    param([Uri]$Target, [string]$Purpose, [string]$Context)

    if ($Target.Scheme -ne 'http' -and $Target.Scheme -ne 'https') {
        throw "refusing '${Purpose}'${Context}: only http and https are allowed."
    }
    if (-not [string]::IsNullOrEmpty($Target.UserInfo)) {
        throw "refusing '${Purpose}'${Context}: URL userinfo is not allowed."
    }
    if (-not $script:AllowedHosts.Contains($Target.Authority.ToLowerInvariant())) {
        throw "refusing '${Purpose}'${Context}: host $($Target.Authority) is not one of the configured sources."
    }
    if ($Target.AbsolutePath -match '(?i)/settings') {
        throw "refusing '${Purpose}'${Context}: settings endpoints are never requested."
    }
}

function Assert-SameOriginTarget {
    param(
        [Uri]$Origin,
        [Uri]$Target,
        [bool]$SawHttps,
        [string]$Purpose,
        [string]$Context,
        [string]$Transition = 'redirect'
    )

    Assert-RequestTarget -Target $Target -Purpose $Purpose -Context $Context
    if (-not $Target.Authority.Equals($Origin.Authority, [StringComparison]::OrdinalIgnoreCase)) {
        throw "refusing a $Transition from $($Origin.Authority) to $($Target.Authority) for '$Purpose': credentials never cross hosts."
    }
    if ($SawHttps -and -not $Target.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)) {
        throw "refusing an https-to-$($Target.Scheme) downgrade $Transition on $($Target.Authority) for '$Purpose'."
    }
}

function Assert-RedirectTarget {
    param(
        [Uri]$Origin,
        [Uri]$Target,
        [bool]$SawHttps,
        [string]$Purpose,
        [int]$Hop
    )

    Assert-SameOriginTarget -Origin $Origin -Target $Target -SawHttps $SawHttps `
        -Purpose $Purpose -Context " (redirect hop $Hop)" -Transition 'redirect'
}

function Resolve-PaginationTarget {
    param(
        [Uri]$Origin,
        [Uri]$CurrentUri,
        $NextLink,
        [bool]$SawHttps,
        [string]$Purpose,
        [int]$FromPage
    )

    if ($null -eq $NextLink) {
        return $null
    }
    if ($NextLink -isnot [string]) {
        throw "refusing non-string pagination link on page $FromPage for '$Purpose'."
    }
    if ([string]::IsNullOrWhiteSpace($NextLink)) {
        return $null
    }

    $parsed = $null
    if (-not [Uri]::TryCreate($NextLink, [UriKind]::RelativeOrAbsolute, [ref]$parsed)) {
        throw "refusing invalid pagination link on page $FromPage for '$Purpose'."
    }
    $resolved = $null
    if ($parsed.IsAbsoluteUri) {
        $resolved = $parsed
    }
    elseif (-not [Uri]::TryCreate($CurrentUri, $parsed, [ref]$resolved)) {
        throw "refusing invalid relative pagination link on page $FromPage for '$Purpose'."
    }

    Assert-SameOriginTarget -Origin $Origin -Target $resolved -SawHttps $SawHttps `
        -Purpose $Purpose -Context " (pagination from page $FromPage)" -Transition 'pagination link'
    return $resolved
}

function Resolve-DispatcharrGridUri {
    param(
        [Uri]$Origin,
        [Uri]$TrustedHttpsUri,
        [bool]$SawHttps,
        [datetime]$WindowStart,
        [datetime]$WindowEnd,
        [int]$ChannelProfileId
    )

    if ($null -eq $Origin) {
        throw "refusing 'dispatcharr grid': missing Dispatcharr origin URI."
    }

    $baseUri = $Origin
    if ($SawHttps) {
        if ($null -eq $TrustedHttpsUri -or -not $TrustedHttpsUri.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)) {
            throw "refusing 'dispatcharr grid': HTTPS was observed during Dispatcharr capture without a trusted HTTPS authority."
        }
        Assert-SameOriginTarget -Origin $Origin -Target $TrustedHttpsUri -SawHttps $true `
            -Purpose 'dispatcharr grid' -Context '' -Transition 'trusted authority'
        $baseUri = $TrustedHttpsUri
    }

    $basePath = $Origin.AbsolutePath.TrimEnd('/')
    $candidateText = '{0}{1}/api/epg/grid/?start={2}&end={3}&channel_profile_id={4}' -f `
        $baseUri.GetLeftPart([UriPartial]::Authority), `
        $basePath, `
        $WindowStart.ToString('yyyy-MM-ddTHH:mm:ssZ'), `
        $WindowEnd.ToString('yyyy-MM-ddTHH:mm:ssZ'), `
        $ChannelProfileId

    $gridUri = $null
    if (-not [Uri]::TryCreate($candidateText, [UriKind]::Absolute, [ref]$gridUri)) {
        throw "refusing 'dispatcharr grid': invalid grid URI."
    }

    Assert-SameOriginTarget -Origin $Origin -Target $gridUri -SawHttps $SawHttps `
        -Purpose 'dispatcharr grid' -Context '' -Transition 'grid endpoint'

    $expectedPath = "$basePath/api/epg/grid/"
    if (-not $gridUri.AbsolutePath.Equals($expectedPath, [StringComparison]::Ordinal)) {
        throw "refusing 'dispatcharr grid': unexpected grid path '$($gridUri.AbsolutePath)'."
    }

    return $gridUri
}

function Add-RequestRecord {
    param(
        [string]$Purpose,
        [int]$Hop,
        [string]$HostName,
        [string]$Path,
        [int]$Status,
        [long]$Bytes,
        [long]$ElapsedMs,
        [string]$ErrorText
    )

    $script:Requests.Add([pscustomobject]@{
        purpose    = $Purpose
        method     = 'GET'
        hop        = $Hop
        host       = $HostName
        path       = Protect-Text $Path
        status     = $Status
        bytes      = $Bytes
        elapsedMs  = [int]$ElapsedMs
        error      = if ($ErrorText) { Protect-Text $ErrorText } else { $null }
    })
}

function Invoke-ReadOnlyGet {
    param(
        [string]$Uri,
        [string]$Purpose,
        [hashtable]$Headers = @{},
        [switch]$AsText,
        [int]$TimeoutSec = 180,
        [switch]$RequireHttps,
        [switch]$IncludeMetadata
    )

    $origin = [Uri]$Uri
    Assert-RequestTarget -Target $origin -Purpose $Purpose -Context ''
    if ($RequireHttps -and -not $origin.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)) {
        throw "refusing an https-to-$($origin.Scheme) downgrade request on $($origin.Authority) for '$Purpose'."
    }

    $handler = [System.Net.Http.SocketsHttpHandler]::new()
    # Redirects are handled below; the default automatic redirect would forward X-API-Key to
    # whatever host the source names.
    $handler.AllowAutoRedirect = $false
    $handler.AutomaticDecompression = [System.Net.DecompressionMethods]::GZip -bor [System.Net.DecompressionMethods]::Deflate

    $client = [System.Net.Http.HttpClient]::new($handler)
    $client.Timeout = [timespan]::FromSeconds($TimeoutSec)
    $current = $origin
    $sawHttps = $RequireHttps.IsPresent -or $origin.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)
    $stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
    $bytes = $null
    $status = 0

    try {
        for ($hop = 0; $hop -le $script:MaxRedirects; $hop++) {
            $status = 0
            $request = $null
            $response = $null
            try {
                if ($hop -gt 0) {
                    Assert-RedirectTarget -Origin $origin -Target $current -SawHttps $sawHttps -Purpose $Purpose -Hop $hop
                }
                if ($current.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)) {
                    $sawHttps = $true
                }

                $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Get, $current)
                $request.Headers.TryAddWithoutValidation('User-Agent', 'Grainwave-FixtureCapture/1.0') | Out-Null
                foreach ($name in $Headers.Keys) {
                    $null = $request.Headers.TryAddWithoutValidation($name, [string]$Headers[$name])
                }

                $response = $client.Send($request)
                $status = [int]$response.StatusCode

                if ($status -in 301, 302, 303, 307, 308) {
                    $location = $null
                    if ($response.Headers.Location) { $location = $response.Headers.Location }
                    Add-RequestRecord -Purpose $Purpose -Hop $hop -HostName $current.Authority `
                        -Path $current.PathAndQuery -Status $status -Bytes 0 `
                        -ElapsedMs $stopwatch.ElapsedMilliseconds -ErrorText $null
                    if ($null -eq $location) {
                        throw "redirect without a Location header from $($current.Authority) for '$Purpose'."
                    }
                    $current = if ($location.IsAbsoluteUri) { $location } else { [Uri]::new($current, $location) }
                    if ($hop -eq $script:MaxRedirects) {
                        throw "too many redirects for '$Purpose'."
                    }
                    continue
                }

                $bytes = $response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
                Add-RequestRecord -Purpose $Purpose -Hop $hop -HostName $current.Authority `
                    -Path $current.PathAndQuery -Status $status -Bytes $bytes.Length `
                    -ElapsedMs $stopwatch.ElapsedMilliseconds -ErrorText $null
            }
            catch {
                $message = $_.Exception.Message
                if ($_.Exception.InnerException) { $message = $_.Exception.InnerException.Message }
                if ($status -eq 0) {
                    Add-RequestRecord -Purpose $Purpose -Hop $hop -HostName $current.Authority `
                        -Path $current.PathAndQuery -Status 0 -Bytes 0 `
                        -ElapsedMs $stopwatch.ElapsedMilliseconds -ErrorText $message
                }
                if ($message -like 'refusing*') {
                    throw $message
                }
                throw ("GET {0}{1} ({2}) failed: {3}" -f $current.Authority, $current.AbsolutePath, $Purpose, $message)
            }
            finally {
                if ($response) { $response.Dispose() }
                if ($request) { $request.Dispose() }
            }

            break
        }
    }
    finally {
        $stopwatch.Stop()
        $client.Dispose()
    }

    if ($status -ne 200) {
        throw ("GET {0}{1} ({2}) returned HTTP {3}." -f $origin.Authority, $origin.AbsolutePath, $Purpose, $status)
    }

    $text = [System.Text.Encoding]::UTF8.GetString($bytes)
    if ([string]::IsNullOrWhiteSpace($text) -and -not $AsText) {
        throw "GET $($origin.Authority)$($origin.AbsolutePath) ($Purpose) returned an empty body."
    }
    if ($IncludeMetadata) {
        $payload = if ($AsText) { $text } else { $text | ConvertFrom-Json }
        return [pscustomobject]@{
            Payload  = $payload
            FinalUri = $current
            SawHttps = $sawHttps
        }
    }
    if ($AsText) {
        return $text
    }

    return ($text | ConvertFrom-Json)
}

function Invoke-TeamarrGet {
    param([string]$Path, [string]$Purpose, [switch]$AsText)

    if ($teamarrAllowedPaths -notcontains $Path) {
        throw "refusing Teamarr path '$Path' ($Purpose): only $($teamarrAllowedPaths -join ', ') are allowed."
    }

    $uri = ($TeamarrUrl.TrimEnd('/')) + $Path
    return Invoke-ReadOnlyGet -Uri $uri -Purpose $Purpose -AsText:$AsText
}

# ---------------------------------------------------------------- output directory

# A rerun may replace a previous capture only when that capture is provably this script's output.
# Anything else is refused before a byte is written.
function Initialize-OutputDirectory {
    if (Test-Path -LiteralPath $OutDir) {
        $existing = @(Get-ChildItem -LiteralPath $OutDir -Force)
        if ($existing.Count -gt 0) {
            $priorManifestPath = Join-Path $OutDir 'capture-manifest.json'
            if (-not (Test-Path -LiteralPath $priorManifestPath -PathType Leaf)) {
                Fail "refusing to write into '$OutDir': it is not empty and has no capture-manifest.json proving this script created it."
            }
            try {
                $prior = [System.IO.File]::ReadAllText($priorManifestPath) | ConvertFrom-Json
            }
            catch {
                Fail "refusing to write into '$OutDir': its capture-manifest.json cannot be read."
            }
            if ($prior.generator -ne $script:Generator) {
                Fail "refusing to write into '$OutDir': its capture-manifest.json was not written by $($script:Generator)."
            }

            foreach ($priorFile in @($prior.files)) {
                $name = [string]$priorFile.name
                if ([string]::IsNullOrWhiteSpace($name)) { continue }
                if ($name -ne [System.IO.Path]::GetFileName($name) -or $name -match '^\.\.?$') {
                    Fail "refusing to clean '$OutDir': its manifest lists an unsafe file name."
                }
                $target = Join-Path $OutDir $name
                if (Test-Path -LiteralPath $target -PathType Leaf) {
                    Remove-Item -LiteralPath $target -Force
                }
            }
            Remove-Item -LiteralPath $priorManifestPath -Force

            $leftover = @(Get-ChildItem -LiteralPath $OutDir -Force)
            if ($leftover.Count -gt 0) {
                $names = ($leftover | Select-Object -First 10 | ForEach-Object { $_.Name }) -join ', '
                Fail "refusing to clean '$OutDir': it still contains files this script did not write ($names)."
            }
        }
    }

    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $script:OutDirPrepared = $true
}

# ---------------------------------------------------------------- writing

function Read-FileText {
    param([string]$Path)

    if ($Path.EndsWith('.gz', [StringComparison]::OrdinalIgnoreCase)) {
        $stream = [System.IO.File]::OpenRead($Path)
        try {
            $gzip = [System.IO.Compression.GZipStream]::new($stream, [System.IO.Compression.CompressionMode]::Decompress)
            try {
                $reader = [System.IO.StreamReader]::new($gzip, [System.Text.Encoding]::UTF8)
                try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
            }
            finally { $gzip.Dispose() }
        }
        finally { $stream.Dispose() }
    }

    return [System.IO.File]::ReadAllText($Path)
}

function Write-FixtureText {
    param(
        [string]$Directory,
        [string]$Name,
        [string]$Text,
        [string]$Kind
    )

    if ($Name.EndsWith('.json', [StringComparison]::OrdinalIgnoreCase)) {
        $safeText = Protect-JsonText -Text $Text -KeepScrubMarker $false -Indented $true
        if ($null -eq $safeText) {
            throw "$Name is not valid JSON before writing."
        }
        Assert-JsonTextIsClean -Text $safeText -What $Name
    }
    elseif ($Name.EndsWith('.xmltv', [StringComparison]::OrdinalIgnoreCase) -or $Name.EndsWith('.xml', [StringComparison]::OrdinalIgnoreCase)) {
        $safeText = Protect-XmlText -Text $Text
        if ($null -eq $safeText) {
            throw "$Name is not valid XML before writing."
        }
        Assert-XmlTextIsClean -Text $safeText -What $Name
    }
    else {
        $safeText = Protect-Text $Text
        Assert-TextIsClean -Text $safeText -What $Name
    }

    $path = Join-Path $Directory $Name
    [System.IO.File]::WriteAllText($path, $safeText, (New-Object System.Text.UTF8Encoding($false)))
    $tracked = [pscustomobject]@{ Path = $path; Kind = $Kind }
    $script:WrittenFiles.Add($tracked)
    $gzipped = $false

    if ((Get-Item -LiteralPath $path).Length -gt $GzipThresholdBytes) {
        $gzipPath = "$path.gz"
        try {
            $stream = [System.IO.File]::OpenRead($path)
            try {
                $output = [System.IO.File]::Create($gzipPath)
                try {
                    $gzip = [System.IO.Compression.GZipStream]::new($output, [System.IO.Compression.CompressionLevel]::Optimal, $false)
                    try { $stream.CopyTo($gzip) } finally { $gzip.Dispose() }
                }
                finally { $output.Dispose() }
            }
            finally { $stream.Dispose() }
        }
        catch {
            # Never leave the cleartext file or a truncated .gz behind after a gzip failure.
            Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
            Remove-Item -LiteralPath $gzipPath -Force -ErrorAction SilentlyContinue
            $script:WrittenFiles.Remove($tracked)
            throw
        }
        Remove-Item -LiteralPath $path -Force
        $tracked.Path = $gzipPath
        $path = $gzipPath
        $gzipped = $true
    }

    # Verify structural parsing on the written artifact (including after gzip decompression).
    $writtenText = Read-FileText -Path $path
    if ($Name.EndsWith('.json', [StringComparison]::OrdinalIgnoreCase)) {
        $null = $writtenText | ConvertFrom-Json
    }
    elseif ($Name.EndsWith('.xmltv', [StringComparison]::OrdinalIgnoreCase) -or $Name.EndsWith('.xml', [StringComparison]::OrdinalIgnoreCase)) {
        $null = ConvertFrom-SecureXml -Text $writtenText
    }

    return [pscustomobject]@{
        name   = (Split-Path -Leaf $path)
        kind   = $Kind
        bytes  = (Get-Item -LiteralPath $path).Length
        gzip   = $gzipped
        sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    }
}

# ---------------------------------------------------------------- ESPN trimming

function ConvertTo-TrimmedEspnEvent {
    param($Event)

    $competition = $null
    if ($Event.competitions -and @($Event.competitions).Count -gt 0) {
        $competition = @($Event.competitions)[0]
    }

    $competitors = New-Object System.Collections.Generic.List[object]
    if ($competition -and $competition.competitors) {
        foreach ($competitor in @($competition.competitors)) {
            $team = $null
            if ($competitor.team) {
                $teamOut = [ordered]@{
                    id               = $competitor.team.id
                    location         = $competitor.team.location
                    name             = $competitor.team.name
                    displayName      = $competitor.team.displayName
                    shortDisplayName = $competitor.team.shortDisplayName
                    abbreviation     = $competitor.team.abbreviation
                }
                $logo = $competitor.team.logo
                if (-not $logo -and $competitor.team.logos -and @($competitor.team.logos).Count -gt 0) {
                    $logo = @($competitor.team.logos)[0].href
                }
                if ($logo) { $teamOut['logo'] = $logo }
                $team = [pscustomobject]$teamOut
            }

            $competitorOut = [ordered]@{
                id       = $competitor.id
                homeAway = $competitor.homeAway
            }
            if ($null -ne $competitor.winner) { $competitorOut['winner'] = [bool]$competitor.winner }
            if ($null -ne $competitor.score -and [string]$competitor.score -ne '') { $competitorOut['score'] = [string]$competitor.score }
            if ($team) { $competitorOut['team'] = $team }

            if ($competitor.records) {
                $records = @($competitor.records |
                    Where-Object { $_.type -eq 'total' -and $_.summary } |
                    ForEach-Object { [pscustomobject]@{ type = $_.type; summary = $_.summary } })
                if ($records.Count -gt 0) { $competitorOut['records'] = $records }
            }

            $competitors.Add([pscustomobject]$competitorOut)
        }
    }

    $competitionOut = [ordered]@{ competitors = $competitors.ToArray() }

    if ($competition -and $competition.broadcasts) {
        $broadcasts = @($competition.broadcasts |
            Where-Object { $_.names -and @($_.names).Count -gt 0 } |
            ForEach-Object { [pscustomobject]@{ market = $_.market; names = @($_.names) } })
        if ($broadcasts.Count -gt 0) { $competitionOut['broadcasts'] = $broadcasts }
    }

    if ($competition -and $competition.venue -and $competition.venue.fullName) {
        $venueOut = [ordered]@{ fullName = $competition.venue.fullName }
        if ($competition.venue.address -and $competition.venue.address.city) {
            $venueOut['address'] = [pscustomobject]@{ city = $competition.venue.address.city }
        }
        $competitionOut['venue'] = [pscustomobject]$venueOut
    }

    # The scoreboard parser reads competition.odds[0] (provider, details, overUnder, spread,
    # pointSpread, moneyline, awayTeamOdds/homeTeamOdds). Keep that first block and drop the rest.
    if ($competition -and $competition.odds -and @($competition.odds).Count -gt 0) {
        $odds = @($competition.odds)[0]
        if ($odds) {
            $oddsOut = [ordered]@{}
            foreach ($field in @('provider', 'details', 'overUnder', 'spread', 'pointSpread', 'moneyline', 'awayTeamOdds', 'homeTeamOdds')) {
                if ($null -ne $odds.$field) { $oddsOut[$field] = $odds.$field }
            }
            if ($oddsOut.Count -gt 0) { $competitionOut['odds'] = @([pscustomobject]$oddsOut) }
        }
    }

    $eventOut = [ordered]@{
        id           = $Event.id
        date         = $Event.date
        name         = $Event.name
        shortName    = $Event.shortName
        competitions = @([pscustomobject]$competitionOut)
    }
    if ($Event.uid) { $eventOut['uid'] = $Event.uid }

    if ($Event.status -and $Event.status.type) {
        $statusOut = [ordered]@{
            type = [ordered]@{
                name        = $Event.status.type.name
                state       = $Event.status.type.state
                completed   = $Event.status.type.completed
                detail      = $Event.status.type.detail
                shortDetail = $Event.status.type.shortDetail
            }
        }
        if ($null -ne $Event.status.displayClock) { $statusOut['displayClock'] = $Event.status.displayClock }
        if ($null -ne $Event.status.period) { $statusOut['period'] = $Event.status.period }
        $eventOut['status'] = [pscustomobject]$statusOut
    }

    return [pscustomobject]$eventOut
}

# ---------------------------------------------------------------- leagues and selection

function Resolve-EspnLeague {
    param([string]$LeagueId)

    $key = $LeagueId.Trim().ToLowerInvariant()
    if ($script:EspnLeagueAliases.ContainsKey($key)) { $key = $script:EspnLeagueAliases[$key] }
    if ($script:EspnLeagueTable.Contains($key)) {
        $entry = $script:EspnLeagueTable[$key]
        return [pscustomobject]@{ Id = $key; Path = $entry.Path; Groups = @($entry.Groups) }
    }
    # Teamarr passes ESPN's own ids straight through; unlisted football/basketball/hockey ids are
    # namespaced by sport in the table above, and the remaining dotted ids are soccer competitions.
    if ($key -match '^[a-z]{2,4}\.[a-z0-9]+$') {
        return [pscustomobject]@{ Id = $key; Path = "soccer/$key"; Groups = @() }
    }
    return $null
}

function Test-SelectedChannel {
    param($Channel)

    if ([string]$Channel.name -match $ChannelNamePattern) {
        return $true
    }

    if ($null -eq $Channel.channel_number) {
        return $false
    }

    $number = [double]$Channel.channel_number
    return ($number -ge 7000 -and $number -le 7999)
}

function Select-ChannelProjection {
    param($Channel)

    $fields = @(
        'id', 'uuid', 'channel_number', 'name', 'tvg_id', 'effective_tvg_id',
        'epg_data_id', 'effective_epg_data_id', 'channel_group_id', 'effective_channel_group_id',
        'logo_id', 'effective_logo_id', 'hidden_from_output', 'is_adult', 'is_radio',
        'user_level', 'catchup_days', 'auto_created'
    )

    $projected = [ordered]@{}
    foreach ($field in $fields) {
        if ($null -ne $Channel.PSObject.Properties[$field]) {
            $projected[$field] = $Channel.$field
        }
    }

    return [pscustomobject]$projected
}

# ---------------------------------------------------------------- main

if (-not $OutDir) {
    if ([string]::IsNullOrWhiteSpace($PSScriptRoot)) {
        Fail 'cannot locate the repository: run the script from a file or pass -OutDir.'
    }
    $repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
    if (-not $Date) {
        $Date = [datetime]::UtcNow.ToString('yyyyMMdd')
    }
    $OutDir = Join-Path (Split-Path $repoRoot -Parent) "grainwave-gateway\tests\Grainwave.Sports.Tests\Fixtures\live\$Date"
}

if ($StartUtc) {
    $windowStart = [datetime]::Parse($StartUtc, [Globalization.CultureInfo]::InvariantCulture,
        [Globalization.DateTimeStyles]::AdjustToUniversal -bor [Globalization.DateTimeStyles]::AssumeUniversal)
}
else {
    $windowStart = [datetime]::UtcNow.AddHours(-1)
}
$windowStart = $windowStart.ToUniversalTime()
$windowEnd = $windowStart.AddHours($WindowHours)

foreach ($url in @($DispatcharrUrl, $TeamarrUrl, $EspnBaseUrl)) {
    $null = $script:AllowedHosts.Add(([Uri]$url).Authority.ToLowerInvariant())
}

# Resolve the credential before anything is written, so every payload is scrubbed against it. A
# Teamarr-only run still scrubs with a key that is already available locally, because Teamarr payloads
# can quote the Dispatcharr key; it never reaches for ssh in that case.
$apiKey = $null
if (-not $SkipDispatcharr) {
    $apiKey = Get-DispatcharrApiKey
}
elseif (-not $SkipTeamarr -and (-not [string]::IsNullOrWhiteSpace($DispatcharrApiKeyFile) -or -not [string]::IsNullOrWhiteSpace($env:GRAINWAVE_DISPATCHARR_API_KEY))) {
    $apiKey = Get-DispatcharrApiKey
}

Initialize-OutputDirectory

$manifest = [ordered]@{
    generator        = $script:Generator
    outcome          = 'incomplete'
    capturedUtc      = Get-UtcStamp
    windowStartUtc   = $windowStart.ToString('o')
    windowEndUtc     = $windowEnd.ToString('o')
    channelProfileId = $ChannelProfileId
    channelSelection = "name contains /$ChannelNamePattern/ or channel_number 7000-7999"
    scrubbedFields   = 0
    teamarr          = 'skipped'
    requests         = @()
    counts           = [ordered]@{}
    notes            = @(
        'Channels are projected to gateway fields; stream URLs, overrides and other credential-bearing members are dropped.',
        'Grid programmes are limited to the selected channels through their tvg ids. A tvg id shared with an unselected channel also brings that channel''s programmes.',
        'ESPN events are trimmed to the fields the game index and scoreboard need (teams with logos, scores, status, broadcasts, venue with city, first odds block); links are not captured.',
        'ESPN leagues are the four plan leagues plus every ESPN league id Teamarr managed channels reference.',
        'Anything larger than 1 MB is gzipped and the plain file removed.'
    )
}
$manifestFiles = New-Object System.Collections.Generic.List[object]
$failure = $null
$teamarrChannels = @()
$espnEventIds = New-Object System.Collections.Generic.HashSet[string]
$gridTvgIds = New-Object System.Collections.Generic.HashSet[string]
$teamarrLeagues = @()

try {
    # ------------------------------------------------ Teamarr (optional)

    $teamarrManaged = $null
    $teamarrXmltv = $null
    if ($SkipTeamarr) {
        Write-Output 'Teamarr: skipped (-SkipTeamarr).'
    }
    else {
        try {
            $teamarrManaged = Invoke-TeamarrGet -Path '/api/v1/channels/managed' -Purpose 'teamarr managed channels'
            $teamarrXmltv = Invoke-TeamarrGet -Path '/api/v1/epg/xmltv' -Purpose 'teamarr xmltv' -AsText
            $manifest.teamarr = 'captured'
            Write-Output "Teamarr: $($teamarrManaged.total) managed channels, XMLTV $([math]::Round($teamarrXmltv.Length / 1024, 1)) KB."
        }
        catch {
            $reason = $_.Exception.Message
            # A refused path is a bug in this script, not a source outage: fail rather than
            # record it as Teamarr being unavailable.
            if ($reason -like 'refusing*') {
                Fail $reason
            }
            $manifest.teamarr = 'unavailable'
            $marker = @(
                'Teamarr capture skipped; the rest of the capture continued.',
                "teamarr URL: $TeamarrUrl",
                "at: $(Get-UtcStamp)",
                "reason: $reason"
            ) -join [Environment]::NewLine
            $manifestFiles.Add((Write-FixtureText -Directory $OutDir -Name 'teamarr-unavailable.txt' -Text $marker -Kind 'teamarr-marker'))
            Write-Warning "Teamarr unavailable, wrote teamarr-unavailable.txt: $reason"
        }
    }

    if ($teamarrManaged -and $null -ne $teamarrManaged.channels) {
        Remove-SensitiveMembers -Node $teamarrManaged
        Protect-NodeStrings -Node $teamarrManaged
        $teamarrChannels = @($teamarrManaged.channels)
        $teamarrLeagues = @($teamarrChannels | Where-Object { $_.league } | ForEach-Object { [string]$_.league } | Sort-Object -Unique)
        $json = $teamarrManaged | ConvertTo-Json -Depth 12
        $manifestFiles.Add((Write-FixtureText -Directory $OutDir -Name 'teamarr-managed-channels.json' -Text $json -Kind 'teamarr-managed'))
        $manifest.counts['teamarrManagedChannels'] = $teamarrChannels.Count
    }

    if ($teamarrXmltv) {
        $manifestFiles.Add((Write-FixtureText -Directory $OutDir -Name 'teamarr-epg.xmltv' -Text $teamarrXmltv -Kind 'teamarr-xmltv'))
    }

    # ------------------------------------------------ Dispatcharr

    $selectedChannels = @()
    $keptProgrammes = 0
    $totalProgrammes = 0
    if ($SkipDispatcharr) {
        Write-Output 'Dispatcharr: skipped (-SkipDispatcharr).'
    }
    else {
        $headers = @{ 'X-API-Key' = $apiKey }

        $dispatchOrigin = [Uri]$DispatcharrUrl
        $dispatchSawHttps = $dispatchOrigin.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)
        $dispatchTrustedHttpsUri = if ($dispatchSawHttps) { $dispatchOrigin } else { $null }
        $channelsUri = '{0}/api/channels/channels/?page_size=10000&channel_profile_id={1}' -f $DispatcharrUrl.TrimEnd('/'), $ChannelProfileId
        $allChannels = New-Object System.Collections.Generic.List[object]
        $pageUri = $channelsUri
        $page = 0
        while ($pageUri) {
            $page++
            $pageResult = Invoke-ReadOnlyGet -Uri $pageUri -Purpose "dispatcharr channels page $page" `
                -Headers $headers -RequireHttps:$dispatchSawHttps -IncludeMetadata
            $channelsResponse = $pageResult.Payload
            if ($pageResult.SawHttps -or ($null -ne $pageResult.FinalUri -and $pageResult.FinalUri.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase))) {
                $dispatchSawHttps = $true
                if ($null -eq $pageResult.FinalUri -or -not $pageResult.FinalUri.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)) {
                    throw "refusing dispatcharr pagination result on page ${page}: HTTPS was observed without a trusted HTTPS final URI."
                }
                Assert-SameOriginTarget -Origin $dispatchOrigin -Target $pageResult.FinalUri -SawHttps $true `
                    -Purpose "dispatcharr channels page $page" -Context '' -Transition 'response'
                $dispatchTrustedHttpsUri = $pageResult.FinalUri
            }
            foreach ($channelRow in @($channelsResponse.results)) { $allChannels.Add($channelRow) }
            $nextUri = Resolve-PaginationTarget -Origin $dispatchOrigin -CurrentUri $pageResult.FinalUri `
                -NextLink $channelsResponse.next -SawHttps $dispatchSawHttps `
                -Purpose "dispatcharr channels page $($page + 1)" -FromPage $page
            if ($null -eq $nextUri) {
                $pageUri = $null
                continue
            }
            if ($page -ge 20) { throw 'refusing to page the Dispatcharr channel list more than 20 times.' }
            if ($nextUri.Scheme.Equals('https', [StringComparison]::OrdinalIgnoreCase)) {
                $dispatchSawHttps = $true
            }
            $pageUri = $nextUri.AbsoluteUri
        }
        Write-Output "Dispatcharr: $($allChannels.Count) channels in profile $ChannelProfileId."

        $selectedChannels = @($allChannels | Where-Object { Test-SelectedChannel -Channel $_ } | ForEach-Object { Select-ChannelProjection -Channel $_ })
        $tvgIds = New-Object System.Collections.Generic.HashSet[string]
        foreach ($channel in $selectedChannels) {
            foreach ($candidate in @($channel.effective_tvg_id, $channel.tvg_id)) {
                if (-not [string]::IsNullOrWhiteSpace([string]$candidate)) {
                    $null = $tvgIds.Add([string]$candidate)
                }
            }
        }
        Write-Output "Dispatcharr: $($selectedChannels.Count) selected channels, $($tvgIds.Count) distinct tvg ids."
        Protect-NodeStrings -Node $selectedChannels

        $gridUri = Resolve-DispatcharrGridUri -Origin $dispatchOrigin -TrustedHttpsUri $dispatchTrustedHttpsUri `
            -SawHttps $dispatchSawHttps -WindowStart $windowStart -WindowEnd $windowEnd -ChannelProfileId $ChannelProfileId
        $grid = Invoke-ReadOnlyGet -Uri $gridUri.AbsoluteUri -Purpose 'dispatcharr grid' -Headers $headers -RequireHttps:$dispatchSawHttps
        # Structural scrub before the programmes are copied, so credential members never reach text.
        Remove-SensitiveMembers -Node $grid
        Protect-NodeStrings -Node $grid
        $allProgrammes = @($grid.data)
        $totalProgrammes = $allProgrammes.Count
        $pickedProgrammes = @($allProgrammes | Where-Object { $_.tvg_id -and $tvgIds.Contains([string]$_.tvg_id) })
        $keptProgrammes = $pickedProgrammes.Count
        foreach ($programme in $pickedProgrammes) {
            if ($programme.tvg_id) { $null = $gridTvgIds.Add([string]$programme.tvg_id) }
        }
        Write-Output "Dispatcharr: kept $keptProgrammes of $totalProgrammes programmes in the $WindowHours-hour window."

        $channelsFixture = [ordered]@{
            capturedUtc      = Get-UtcStamp
            windowStartUtc   = $windowStart.ToString('o')
            windowEndUtc     = $windowEnd.ToString('o')
            channelProfileId = $ChannelProfileId
            channelSelection = $manifest.channelSelection
            source           = 'Dispatcharr /api/channels/channels/'
            channels         = $selectedChannels
        }
        $manifestFiles.Add((Write-FixtureText -Directory $OutDir -Name 'dispatcharr-channels.json' `
            -Text ($channelsFixture | ConvertTo-Json -Depth 8) -Kind 'dispatcharr-channels'))

        $gridFixture = [ordered]@{
            capturedUtc      = Get-UtcStamp
            windowStartUtc   = $windowStart.ToString('o')
            windowEndUtc     = $windowEnd.ToString('o')
            channelProfileId = $ChannelProfileId
            source           = 'Dispatcharr /api/epg/grid/'
            tvgIds           = @($tvgIds | Sort-Object)
            programmes       = $pickedProgrammes
        }
        $manifestFiles.Add((Write-FixtureText -Directory $OutDir -Name 'dispatcharr-grid.json' `
            -Text ($gridFixture | ConvertTo-Json -Depth 8) -Kind 'dispatcharr-grid'))

        $manifest.counts['dispatcharrChannelsTotal'] = $allChannels.Count
        $manifest.counts['dispatcharrChannelsSelected'] = $selectedChannels.Count
        $manifest.counts['dispatcharrTvgIds'] = $tvgIds.Count
        $manifest.counts['dispatcharrProgrammesTotal'] = $totalProgrammes
        $manifest.counts['dispatcharrProgrammesKept'] = $keptProgrammes
        $headers = $null
    }

    # ------------------------------------------------ ESPN

    if ($SkipEspn) {
        Write-Output 'ESPN: skipped (-SkipEspn).'
    }
    else {
        # The window covers six hours but scoreboard files are per UTC date; one day either side
        # covers the timezone edge for the game index's ±90 minute matching.
        $espnDates = @()
        $day = $windowStart.Date.AddDays(-1)
        $lastDay = $windowEnd.Date.AddDays(1)
        while ($day -le $lastDay) {
            $espnDates += $day.ToString('yyyyMMdd')
            $day = $day.AddDays(1)
        }

        $espnLeagueRequests = [ordered]@{}
        $unresolvedLeagues = New-Object System.Collections.Generic.List[string]
        foreach ($leagueId in $EspnLeagues) {
            $resolved = Resolve-EspnLeague -LeagueId $leagueId
            if ($null -eq $resolved) {
                $unresolvedLeagues.Add($leagueId)
                Write-Warning "unknown ESPN league '$leagueId'; skipping."
                continue
            }
            if (-not $espnLeagueRequests.Contains($resolved.Id)) {
                $espnLeagueRequests[$resolved.Id] = [pscustomobject]@{
                    Id = $resolved.Id; Path = $resolved.Path; Groups = @($resolved.Groups); Source = 'default'
                }
            }
        }
        foreach ($leagueId in $teamarrLeagues) {
            $resolved = Resolve-EspnLeague -LeagueId $leagueId
            if ($null -eq $resolved) {
                $unresolvedLeagues.Add($leagueId)
                Write-Warning "Teamarr league '$leagueId' has no ESPN scoreboard path; its events cannot be captured."
                continue
            }
            if (-not $espnLeagueRequests.Contains($resolved.Id)) {
                $espnLeagueRequests[$resolved.Id] = [pscustomobject]@{
                    Id = $resolved.Id; Path = $resolved.Path; Groups = @($resolved.Groups); Source = 'teamarr'
                }
            }
            elseif ($espnLeagueRequests[$resolved.Id].Source -eq 'default') {
                $espnLeagueRequests[$resolved.Id].Source = 'default+teamarr'
            }
        }

        $manifest.counts['espnLeagues'] = @($espnLeagueRequests.Values | ForEach-Object {
            [pscustomobject]@{ id = $_.Id; path = $_.Path; groups = @($_.Groups); source = $_.Source }
        })
        $manifest.counts['espnDates'] = $espnDates
        if ($unresolvedLeagues.Count -gt 0) {
            $manifest.counts['espnLeaguesUnresolved'] = @($unresolvedLeagues | Sort-Object -Unique)
        }

        $espnCounts = [ordered]@{}
        foreach ($league in $espnLeagueRequests.Values) {
            $leagueId = $league.Id
            $groups = @($league.Groups)
            if ($groups.Count -eq 0) { $groups = @('') }

            $written = 0
            foreach ($espnDate in $espnDates) {
                $eventsById = [ordered]@{}
                $okRequests = 0
                foreach ($group in $groups) {
                    $espnUri = '{0}/apis/site/v2/sports/{1}/scoreboard?dates={2}&limit=500&enable=odds' -f `
                        $EspnBaseUrl.TrimEnd('/'), $league.Path, $espnDate
                    if ($group) { $espnUri += "&groups=$group" }

                    try {
                        $scoreboard = Invoke-ReadOnlyGet -Uri $espnUri -Purpose "espn $leagueId $espnDate" -TimeoutSec 60
                        $okRequests++
                    }
                    catch {
                        $reason = $_.Exception.Message
                        # A refused target is a script bug, not a source outage: fail rather than warn.
                        if ($reason -like 'refusing*') { throw }
                        Write-Warning "ESPN scoreboard failed for $leagueId $espnDate (group '$group'): $reason"
                        continue
                    }

                    foreach ($event in @($scoreboard.events)) {
                        if ($null -eq $event) { continue }
                        $key = [string]$event.id
                        if ([string]::IsNullOrWhiteSpace($key) -or $eventsById.Contains($key)) { continue }
                        $eventsById[$key] = ConvertTo-TrimmedEspnEvent -Event $event
                        $null = $espnEventIds.Add($key)
                    }
                }

                # An empty scoreboard is a real result and is recorded as such; a failed
                # request is not, so nothing is written for that date.
                if ($okRequests -eq 0) { continue }

                Protect-NodeStrings -Node $eventsById
                $fixture = [ordered]@{
                    capturedUtc    = Get-UtcStamp
                    league         = $leagueId
                    espnPath       = $league.Path
                    scoreboardDate = $espnDate
                    windowStartUtc = $windowStart.ToString('o')
                    windowEndUtc   = $windowEnd.ToString('o')
                    events         = @($eventsById.Values)
                }
                $manifestFiles.Add((Write-FixtureText -Directory $OutDir -Name "espn-$leagueId-$espnDate.json" `
                    -Text ($fixture | ConvertTo-Json -Depth 16) -Kind 'espn-scoreboard'))
                $written++
            }

            $espnCounts[$leagueId] = $written
            Write-Output "ESPN: $leagueId -> $written day file(s)."
        }
        $manifest.counts['espnFilesPerLeague'] = $espnCounts
    }

    # ------------------------------------------------ cross-source coverage

    if ($teamarrChannels.Count -gt 0) {
        $withEvent = @($teamarrChannels | Where-Object { $_.event_id })
        $inEspn = @($withEvent | Where-Object { $espnEventIds.Contains([string]$_.event_id) })
        $inGrid = @($withEvent | Where-Object { $_.tvg_id -and $gridTvgIds.Contains([string]$_.tvg_id) })
        $coverage = [ordered]@{
            teamarrEvents           = $withEvent.Count
            teamarrEventsInEspn     = $inEspn.Count
            teamarrEventsInGrid     = $inGrid.Count
            teamarrEventsInBoth     = @($inEspn | Where-Object { $_.tvg_id -and $gridTvgIds.Contains([string]$_.tvg_id) }).Count
        }
        $missing = @($withEvent | Where-Object { -not $espnEventIds.Contains([string]$_.event_id) } |
            ForEach-Object { [pscustomobject]@{ event_id = $_.event_id; league = $_.league; event_date = $_.event_date } })
        if ($missing.Count -gt 0) {
            $coverage['teamarrEventsMissingFromEspn'] = @($missing | Select-Object -First 50)
        }
        $manifest.counts['crossSource'] = $coverage
        Write-Output ("Coverage: {0} Teamarr events, {1} in an ESPN scoreboard, {2} in the grid, {3} in both." -f `
            $coverage.teamarrEvents, $coverage.teamarrEventsInEspn, $coverage.teamarrEventsInGrid, $coverage.teamarrEventsInBoth)
        if ($missing.Count -gt 0) {
            $missingLeagues = @($missing | ForEach-Object { [string]$_.league } | Sort-Object -Unique) -join ', '
            Write-Warning "Teamarr events without a captured ESPN event: $($missing.Count) (leagues: $missingLeagues). Recorded in the manifest; nothing was fabricated."
        }
    }

    # ------------------------------------------------ scrub verification

    $violations = New-Object System.Collections.Generic.List[string]
    foreach ($entry in $script:WrittenFiles) {
        $name = Split-Path -Leaf $entry.Path
        $text = Read-FileText -Path $entry.Path
        foreach ($violation in @(Find-TextViolations -Text $text | Select-Object -Unique)) {
            $violations.Add("$name ($violation)")
        }
        if ($entry.Path -like '*.json' -or $entry.Path -like '*.json.gz') {
            $parsed = $null
            try { $parsed = $text | ConvertFrom-Json }
            catch { $violations.Add("$name (invalid JSON)") }
            if ($null -ne $parsed) {
                $seen = New-Object System.Collections.Generic.HashSet[string]
                foreach ($violation in @(Find-JsonViolations -Node $parsed -Seen $seen | Select-Object -Unique)) {
                    $violations.Add("$name ($violation)")
                }
            }
        }
        if ($entry.Path -like '*.xmltv' -or $entry.Path -like '*.xmltv.gz' -or $entry.Path -like '*.xml' -or $entry.Path -like '*.xml.gz') {
            $xmlDoc = $null
            try { $xmlDoc = ConvertFrom-SecureXml -Text $text }
            catch { $violations.Add("$name (invalid XML)") }
            if ($null -ne $xmlDoc) {
                foreach ($violation in @(Find-XmlViolations -Node $xmlDoc | Select-Object -Unique)) {
                    $violations.Add("$name ($violation)")
                }
            }
        }
    }
    if ($violations.Count -gt 0) {
        Fail ("scrub check failed; these files were removed: {0}" -f (($violations | Sort-Object -Unique) -join ', '))
    }

    # ------------------------------------------------ manifest

    $attempted = -not ($SkipDispatcharr -and $SkipTeamarr -and $SkipEspn)
    if ($manifestFiles.Count -eq 0 -and $attempted) {
        Fail "no fixtures were captured into $OutDir; every source was skipped or failed."
    }

    $manifest.outcome = 'ok'
    $manifest.scrubbedFields = $script:ScrubbedCount
    $manifest.requests = $script:Requests.ToArray()
    $manifest.files = $manifestFiles.ToArray()
    Remove-SensitiveMembers -Node $manifest
    Protect-NodeStrings -Node $manifest
    # The request trail records redirect hops and transport errors. Audit it structurally, not only as
    # text, so a credential in a redirect Location cannot reach the manifest.
    $manifestViolations = @(Find-JsonViolations -Node $manifest | Select-Object -Unique)
    if ($manifestViolations.Count -gt 0) {
        Fail ("manifest audit failed; these files were removed: {0}" -f ($manifestViolations -join ', '))
    }
    $manifestPath = Join-Path $OutDir 'capture-manifest.json'
    $manifestText = $manifest | ConvertTo-Json -Depth 12
    Assert-JsonTextIsClean -Text $manifestText -What 'capture-manifest.json'
    [System.IO.File]::WriteAllText($manifestPath, $manifestText, (New-Object System.Text.UTF8Encoding($false)))
    $script:WrittenFiles.Add([pscustomobject]@{ Path = $manifestPath; Kind = 'manifest' })
    $writtenManifestText = [System.IO.File]::ReadAllText($manifestPath)
    Assert-JsonTextIsClean -Text $writtenManifestText -What 'capture-manifest.json (on disk)'
    $manifestFiles.Add([pscustomobject]@{
        name   = 'capture-manifest.json'
        kind   = 'manifest'
        bytes  = (Get-Item -LiteralPath $manifestPath).Length
        gzip   = $false
        sha256 = (Get-FileHash -LiteralPath $manifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
    })

    Write-Output ''
    Write-Output "Wrote $($manifestFiles.Count) file(s) to $OutDir"
    foreach ($file in ($manifestFiles | Sort-Object name)) {
        $suffix = if ($file.gzip) { ' (gzip)' } else { '' }
        Write-Output ('  {0,-40} {1,10} bytes{2}' -f $file.name, $file.bytes, $suffix)
    }
    Write-Output "Requests: $($script:Requests.Count) (all GET). Scrubbed members: $($script:ScrubbedCount). Scrub check: clean."
}
catch {
    $failure = $_
}

if ($failure) {
    $stack = $failure.ScriptStackTrace
    if ($stack) {
        Fail ("{0}{1}{2}" -f $failure.Exception.Message, [Environment]::NewLine, $stack)
    }
    Fail $failure.Exception.Message
}
