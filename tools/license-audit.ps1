#Requires -Version 7.0
<#
.SYNOPSIS
    Audits SPDX license headers and fork branding across the Grainwave tree.

.DESCRIPTION
    Runs five rules and exits 0 only when every rule passes. Every finding is
    printed with its file path so a failure is actionable.

    (a) SPDX headers: every *.kt, *.kts, *.cs and *.ps1 file under livetv-*/
        must carry an `SPDX-License-Identifier` line in its first five lines,
        and the identifier must be the tree-wide AGPL-3.0-or-later.
        Build outputs (bin, obj, build, .gradle) and generated trees are skipped.
    (b) Brand strings: `damontecres`, `Wholphin` and `KeyIdentifier` may appear
        only in documentation, NOTICE/TRADEMARK/LICENSE files, or comment lines
        (attribution comments). Any other occurrence fails the rule.
    (c) Upstream brand assets: files that upstream ships as Silo brand artwork
        inside a brand-asset directory (a `res` directory holding upstream's
        "SILO BRAND ASSETS" NOTICE) must be removed or replaced by the fork. A
        file whose working-tree content still hashes to the `upstream/main` blob
        fails the rule. The single retained referential asset documented in
        docs/ICON.md under the TRADEMARK.md referential-use exception is
        allowed, and only while docs/ICON.md still documents it. When no
        `upstream/main` ref exists the rule prints
        "SKIP (c): upstream/main not available" and does not fail.
    (d) Reference-only competitors: `AerioTV` and `OwnTV` must not appear in
        Kotlin or C# code; documentation may name them.
    (e) App label: every `app_name` string resource must be `Grainwave`, no
        Gradle `resValue` may override it, and the phone and TV manifests must
        resolve their `android:label` through `@string/app_name`. The audit
        prints the effective label it read for each app.

.PARAMETER RepoRoot
    Repository root to audit. Defaults to the parent of this script's folder.

.PARAMETER SelfTest
    Creates a throwaway `livetv-selftest` module inside the repository with one
    Kotlin file that has no SPDX header and one that has it, runs the real
    rule (a) enumeration, asserts the bare file is reported (failure semantics)
    and the compliant file is not, then deletes the temporary module in a
    finally block. Exits 0 only when the missing header was detected.

.EXAMPLE
    pwsh tools/license-audit.ps1

    Audits the whole tree; exit 0 means compliant.

.EXAMPLE
    pwsh tools/license-audit.ps1 -SelfTest

    Proves the audit still fails on a file without an SPDX header.

.NOTES
    Read-only except for the -SelfTest temporary module, which is always
    removed. Requires `git`; rule (c) additionally requires the `upstream`
    remote to be fetched.
#>
[CmdletBinding()]
param(
    [string]$RepoRoot = (Split-Path -Parent $PSScriptRoot),
    [switch]$SelfTest
)

$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

# Directories never walked: VCS metadata, fork-private workspace, build outputs,
# packaging staging, dependency caches.
$script:SkipDirectoryName = @(
    '.git', '.omo', '.gradle', '.idea', '.vs', 'node_modules', 'dist',
    'bin', 'obj', 'build', 'out', 'generated'
)

$script:CodeExtension = @('.kt', '.kts', '.cs', '.ps1')

# Extensions treated as text by rule (b). Binaries (artwork, media, archives)
# are skipped instead of being decoded.
$script:TextExtension = @(
    '.kt', '.kts', '.cs', '.csproj', '.props', '.sln', '.ps1', '.psm1', '.md',
    '.xml', '.json', '.yaml', '.yml', '.txt', '.toml', '.properties', '.gradle',
    '.sh', '.sql', '.html', '.css', '.js', '.ts', '.conf', '.py', '.rb', '.ftl',
    '.example', '.env', '.dockerfile', '.editorconfig', '.gitattributes',
    '.gitignore', '.graphql', '.proto', '.csv', '.ini', '.bat', '.cmd'
)

$script:TextFileName = @('NOTICE', 'LICENSE', 'Dockerfile', 'Makefile', '.gitignore', '.gitattributes')

$script:BrandPattern = @('damontecres', 'Wholphin', 'KeyIdentifier')
$script:ForbiddenCodeBrand = @('AerioTV', 'OwnTV')
$script:ExpectedLicenseId = 'AGPL-3.0-or-later'
$script:ExpectedAppName = 'Grainwave'

# Comment leaders that make a brand-string mention an attribution comment.
$script:CommentLeader = @('//', '///', '/*', '*/', '*', '#', ';', '--', '<!--', 'REM ')

# Brand asset directories to consult when upstream's NOTICE files are missing.
$script:FallbackBrandDirectory = @(
    'androidApp/src/androidMain/res',
    'androidTvApp/src/androidMain/res',
    'android-shared/src/androidMain/res'
)

# Upstream artwork name patterns inside the brand directories. Third-party
# marks that live there (for example a provider logo) are not Silo brand art and
# must not match, so only Silo-prefixed names and the identity words are listed.
$script:BrandAssetNamePattern = '(?i)(^|/)(?:silo[_.-][^/]*|[^/]*(?:wordmark|word_mark|_mark|banner|splash|project_icon|ic_launcher)[^/]*)\.(?:png|jpe?g|webp|gif|svg|xml|mp4|webm|json)$'

# Upstream files that match the name pattern but are not visual identity, with
# the reason printed on every run.
$script:NonBrandUpstreamFile = @{
    'android-shared/src/androidMain/res/raw/silo_catalog_keep.xml' = 'resource-shrinker tools:keep rule, not artwork'
}

# Upstream brand assets deliberately retained under the TRADEMARK.md
# "Uses that are always fine" referential-use exception. Each entry must stay
# documented in the doc file below or it becomes a violation again.
$script:ReferentialBrandAsset = @(
    'android-shared/src/androidMain/res/drawable-nodpi/silo_project_icon.png'
)
$script:ReferentialBrandDoc = 'docs/ICON.md'

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

function Write-Line {
    param([string]$Text = '')
    Write-Output $Text
}

function Get-RelativePath {
    param([string]$BasePath, [string]$FullPath)

    # Normalize separators first: .NET enumeration and -Path parameters can
    # hand back either separator, and a prefix test must not depend on that.
    $base = $BasePath.Replace('\', '/').TrimEnd('/')
    $normalized = $FullPath.Replace('\', '/')
    if ($normalized.StartsWith($base, [System.StringComparison]::OrdinalIgnoreCase)) {
        return $normalized.Substring($base.Length).TrimStart('/')
    }
    return $normalized
}

function Get-TreeFile {
    <#
      Enumerates files below RootPath, pruning skipped directories so no build
      output or VCS metadata is walked. Returns absolute paths, sorted.
    #>
    param(
        [Parameter(Mandatory)][string]$RootPath,
        [string[]]$Extension = @()
    )

    $found = [System.Collections.Generic.List[string]]::new()
    if (-not [System.IO.Directory]::Exists($RootPath)) {
        return , $found
    }

    $pending = [System.Collections.Generic.Stack[string]]::new()
    $pending.Push($RootPath)
    while ($pending.Count -gt 0) {
        $dir = $pending.Pop()
        foreach ($entry in [System.IO.Directory]::EnumerateFileSystemEntries($dir)) {
            $leaf = [System.IO.Path]::GetFileName($entry)
            if ([System.IO.Directory]::Exists($entry)) {
                if ($script:SkipDirectoryName -contains $leaf) { continue }
                $pending.Push($entry)
                continue
            }
            if ($Extension.Count -gt 0) {
                $ext = [System.IO.Path]::GetExtension($leaf).ToLowerInvariant()
                if ($Extension -notcontains $ext) { continue }
            }
            $found.Add($entry)
        }
    }

    $sorted = $found.ToArray()
    [System.Array]::Sort($sorted, [System.StringComparer]::OrdinalIgnoreCase)
    return , $sorted
}

function Read-SpdxHeader {
    <#
      Reads the first five lines of a file and returns the SPDX identifier it
      found (or $null). Used by rule (a) and by -SelfTest, so the probe exercises
      the production check.
    #>
    param([Parameter(Mandatory)][string]$LiteralPath)

    $head = Get-Content -LiteralPath $LiteralPath -TotalCount 5 -ErrorAction Stop
    foreach ($line in $head) {
        $probe = [regex]::Match($line, 'SPDX-License-Identifier:\s*(?<identifier>\S+)')
        if ($probe.Success) {
            return $probe.Groups['identifier'].Value.Trim()
        }
    }
    return $null
}

function Invoke-GitCommand {
    param(
        [Parameter(Mandatory)][string[]]$GitArgument,
        [switch]$AllowFailure
    )

    $stdout = & git -C $RepoRoot @GitArgument 2>$null
    $status = $LASTEXITCODE
    if ($status -ne 0 -and -not $AllowFailure) {
        throw "git $($GitArgument -join ' ') failed with exit code $status"
    }
    if ($status -ne 0) { return $null }
    return ($stdout -join "`n")
}

function Get-LineCommentIndex {
    <#
      Returns the index of the earliest comment leader in Line, or -1. A "//"
      that follows a colon is part of a URL scheme and is ignored.
    #>
    param([string]$Line)

    $best = -1
    foreach ($leader in $script:CommentLeader) {
        $index = $Line.IndexOf($leader, [System.StringComparison]::Ordinal)
        while ($index -ge 0) {
            if ($leader -eq '//' -and $index -gt 0 -and $Line[$index - 1] -eq ':') {
                $index = $Line.IndexOf($leader, $index + 1, [System.StringComparison]::Ordinal)
                continue
            }
            break
        }
        if ($index -ge 0 -and ($best -lt 0 -or $index -lt $best)) { $best = $index }
    }
    return $best
}

function Test-DocumentationPath {
    <#
      True for paths where naming a third-party project is attribution rather
      than branding: Markdown, NOTICE/TRADEMARK/LICENSE files, and docs/.
    #>
    param([string]$RelativePath)

    $leaf = [System.IO.Path]::GetFileName($RelativePath)
    if ($RelativePath.StartsWith('docs/', [System.StringComparison]::OrdinalIgnoreCase)) { return $true }
    if ($leaf -match '^(?i)(NOTICE|LICENSE|COPYING|TRADEMARK|THIRD_PARTY_NOTICES)') { return $true }
    if ([System.IO.Path]::GetExtension($leaf).ToLowerInvariant() -eq '.md') { return $true }
    return $false
}

# ---------------------------------------------------------------------------
# Rule (a): SPDX headers on fork-owned source files
# ---------------------------------------------------------------------------

function Get-RuleASourceFile {
    $files = [System.Collections.Generic.List[string]]::new()

    foreach ($dir in [System.IO.Directory]::EnumerateDirectories($RepoRoot, 'livetv-*')) {
        foreach ($file in (Get-TreeFile -RootPath $dir -Extension $script:CodeExtension)) {
            $files.Add($file)
        }
    }

    $sorted = $files.ToArray()
    [System.Array]::Sort($sorted, [System.StringComparer]::OrdinalIgnoreCase)
    return , $sorted
}

function Get-RuleAFinding {
    param([string[]]$FilePath)

    $finding = [System.Collections.Generic.List[object]]::new()
    foreach ($path in $FilePath) {
        $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $path
        try {
            $identifier = Read-SpdxHeader -LiteralPath $path
        }
        catch {
            $finding.Add([pscustomobject]@{
                    Path   = $relative
                    Detail = "unreadable: $($_.Exception.Message)"
                })
            continue
        }

        if ($null -eq $identifier) {
            $finding.Add([pscustomobject]@{
                    Path   = $relative
                    Detail = 'no SPDX-License-Identifier in the first 5 lines'
                })
            continue
        }
        if ($identifier -ne $script:ExpectedLicenseId) {
            $finding.Add([pscustomobject]@{
                    Path   = $relative
                    Detail = "SPDX-License-Identifier is '$identifier', expected '$($script:ExpectedLicenseId)'"
                })
        }
    }

    return , $finding
}

# ---------------------------------------------------------------------------
# Rule (b): third-party client names outside attribution comments and docs
# ---------------------------------------------------------------------------

function Get-RuleBFinding {
    $finding = [System.Collections.Generic.List[object]]::new()
    $accepted = [System.Collections.Generic.List[object]]::new()

    $candidates = Get-TreeFile -RootPath $RepoRoot -Extension $script:TextExtension
    foreach ($extra in $script:TextFileName) {
        $direct = Join-Path $RepoRoot $extra
        if ([System.IO.File]::Exists($direct)) { $candidates += $direct }
    }

    foreach ($path in $candidates) {
        $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $path
        if (Test-DocumentationPath -RelativePath $relative) { continue }

        $lines = $null
        try {
            $lines = @(Get-Content -LiteralPath $path -ErrorAction Stop)
        }
        catch {
            continue
        }

        for ($number = 0; $number -lt $lines.Count; $number++) {
            $line = $lines[$number]
            foreach ($needle in $script:BrandPattern) {
                $at = $line.IndexOf($needle, [System.StringComparison]::OrdinalIgnoreCase)
                if ($needle -ceq 'KeyIdentifier') {
                    $at = $line.IndexOf($needle, [System.StringComparison]::Ordinal)
                }
                if ($at -lt 0) { continue }

                $commentAt = Get-LineCommentIndex -Line $line
                $isComment = ($commentAt -ge 0 -and $commentAt -le $at)
                $entry = [pscustomobject]@{
                    Path = $relative
                    Line = $number + 1
                    Term = $needle
                    Text = $line.Trim()
                }
                if ($isComment) { $accepted.Add($entry) } else { $finding.Add($entry) }
            }
        }
    }

    return [pscustomobject]@{ Finding = $finding; Accepted = $accepted }
}

# ---------------------------------------------------------------------------
# Rule (c): upstream Silo brand assets still present unchanged
# ---------------------------------------------------------------------------

function Get-BrandAssetDirectory {
    <#
      Brand-asset directories are those holding an upstream "SILO BRAND ASSETS"
      NOTICE. Falls back to the documented list when the NOTICE is gone.
    #>
    $directory = [System.Collections.Generic.List[string]]::new()

    foreach ($root in [System.IO.Directory]::EnumerateDirectories($RepoRoot)) {
        $name = [System.IO.Path]::GetFileName($root)
        if ($script:SkipDirectoryName -contains $name) { continue }
        foreach ($notice in (Get-TreeFile -RootPath $root -Extension @(''))) {
            $leaf = [System.IO.Path]::GetFileName($notice)
            if ($leaf -ne 'NOTICE') { continue }
            $content = Get-Content -LiteralPath $notice -Raw -ErrorAction SilentlyContinue
            if ($null -eq $content) { continue }
            if ($content -notmatch '(?i)SILO BRAND ASSETS') { continue }
            $relative = Get-RelativePath -BasePath $RepoRoot -FullPath ([System.IO.Path]::GetDirectoryName($notice))
            if (-not $directory.Contains($relative)) { $directory.Add($relative) }
        }
    }

    if ($directory.Count -eq 0) {
        foreach ($fallback in $script:FallbackBrandDirectory) {
            if ([System.IO.Directory]::Exists((Join-Path $RepoRoot $fallback))) { $directory.Add($fallback) }
        }
    }

    $sorted = $directory.ToArray()
    [System.Array]::Sort($sorted, [System.StringComparer]::OrdinalIgnoreCase)
    return , $sorted
}

function Get-RuleCFinding {
    $finding = [System.Collections.Generic.List[object]]::new()
    $report = [pscustomobject]@{
        Skipped  = $false
        Message  = ''
        BrandDir = @()
        Retained = @()
        Replaced = 0
        Removed  = 0
        Finding  = $finding
    }

    $ref = Invoke-GitCommand -GitArgument @('rev-parse', '--verify', '--quiet', 'upstream/main^{commit}') -AllowFailure
    if ([string]::IsNullOrWhiteSpace($ref)) {
        $report.Skipped = $true
        $report.Message = 'SKIP (c): upstream/main not available'
        return $report
    }
    $report.Message = "comparing against upstream/main at $($ref.Substring(0, [Math]::Min(12, $ref.Length)))"

    $report.BrandDir = Get-BrandAssetDirectory

    $documentedReferential = @()
    $docPath = Join-Path $RepoRoot $script:ReferentialBrandDoc
    if ([System.IO.File]::Exists($docPath)) {
        $documentedReferential = Get-Content -LiteralPath $docPath -Raw
    }

    foreach ($dir in $report.BrandDir) {
        $upstreamFiles = Invoke-GitCommand -GitArgument @('ls-tree', '-r', '--name-only', 'upstream/main', '--', $dir) -AllowFailure
        if ([string]::IsNullOrWhiteSpace($upstreamFiles)) { continue }

        foreach ($upstreamPath in ($upstreamFiles -split "`n")) {
            if ([string]::IsNullOrWhiteSpace($upstreamPath)) { continue }
            if (-not [regex]::IsMatch($upstreamPath, $script:BrandAssetNamePattern)) { continue }
            if ($script:NonBrandUpstreamFile.ContainsKey($upstreamPath)) { continue }

            $localPath = Join-Path $RepoRoot $upstreamPath
            if (-not [System.IO.File]::Exists($localPath)) {
                $report.Removed++
                continue
            }

            $upstreamBlob = Invoke-GitCommand -GitArgument @('rev-parse', '--verify', '--quiet', "upstream/main:$upstreamPath") -AllowFailure
            $localBlob = Invoke-GitCommand -GitArgument @('hash-object', '--', $upstreamPath) -AllowFailure
            if ([string]::IsNullOrWhiteSpace($upstreamBlob) -or [string]::IsNullOrWhiteSpace($localBlob)) { continue }

            if ($upstreamBlob.Trim() -ne $localBlob.Trim()) {
                $report.Replaced++
                continue
            }

            if ($script:ReferentialBrandAsset -contains $upstreamPath) {
                if ($null -ne $documentedReferential -and $documentedReferential.Contains($upstreamPath)) {
                    $report.Retained = @($report.Retained) + $upstreamPath
                    continue
                }
                $finding.Add([pscustomobject]@{
                        Path   = $upstreamPath
                        Detail = "retained unchanged but no longer documented in $($script:ReferentialBrandDoc)"
                    })
                continue
            }

            $finding.Add([pscustomobject]@{
                    Path   = $upstreamPath
                    Detail = 'upstream Silo brand asset still present, byte-identical to upstream/main'
                })
        }
    }

    return $report
}

# ---------------------------------------------------------------------------
# Rule (d): reference-only competitor names in code
# ---------------------------------------------------------------------------

function Get-RuleDFinding {
    $finding = [System.Collections.Generic.List[object]]::new()
    $candidates = Get-TreeFile -RootPath $RepoRoot -Extension @('.kt', '.cs')

    foreach ($path in $candidates) {
        $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $path
        if (Test-DocumentationPath -RelativePath $relative) { continue }

        $lines = $null
        try {
            $lines = @(Get-Content -LiteralPath $path -ErrorAction Stop)
        }
        catch {
            continue
        }

        for ($number = 0; $number -lt $lines.Count; $number++) {
            foreach ($needle in $script:ForbiddenCodeBrand) {
                if ($lines[$number].IndexOf($needle, [System.StringComparison]::Ordinal) -lt 0) { continue }
                $finding.Add([pscustomobject]@{
                        Path = $relative
                        Line = $number + 1
                        Term = $needle
                    })
            }
        }
    }

    return , $finding
}

# ---------------------------------------------------------------------------
# Rule (e): app display name
# ---------------------------------------------------------------------------

function Get-RuleEReport {
    $finding = [System.Collections.Generic.List[object]]::new()
    $labels = [System.Collections.Generic.List[object]]::new()
    $defined = [System.Collections.Generic.List[object]]::new()

    $resRoot = [System.Collections.Generic.List[string]]::new()
    foreach ($dir in [System.IO.Directory]::EnumerateDirectories($RepoRoot)) {
        $name = [System.IO.Path]::GetFileName($dir)
        if ($script:SkipDirectoryName -contains $name) { continue }
        foreach ($resDir in [System.IO.Directory]::EnumerateDirectories($dir, 'res', [System.IO.SearchOption]::AllDirectories)) {
            $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $resDir
            if ($relative -notmatch '(^|/)build/') { $resRoot.Add($resDir) }
        }
    }

    foreach ($resDir in $resRoot) {
        foreach ($file in (Get-TreeFile -RootPath $resDir -Extension @('.xml'))) {
            $leaf = [System.IO.Path]::GetFileName($file)
            if ($leaf -notlike 'strings*') { continue }
            $folder = [System.IO.Path]::GetFileName([System.IO.Path]::GetDirectoryName($file))
            if ($folder -notlike 'values*') { continue }

            $content = Get-Content -LiteralPath $file -Raw
            foreach ($probe in [regex]::Matches($content, '<string\s+name="app_name"[^>]*>(?<value>[^<]*)</string>')) {
                $value = $probe.Groups['value'].Value
                $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $file
                $defined.Add([pscustomobject]@{ Path = $relative; Value = $value })
                if ($value -ne $script:ExpectedAppName) {
                    $finding.Add([pscustomobject]@{
                            Path   = $relative
                            Detail = "app_name is '$value', expected '$($script:ExpectedAppName)'"
                        })
                }
            }
        }
    }

    # A Gradle resValue would silently override the string resource.
    foreach ($buildFile in (Get-TreeFile -RootPath $RepoRoot -Extension @('.kts', '.gradle'))) {
        $content = Get-Content -LiteralPath $buildFile -Raw -ErrorAction SilentlyContinue
        if ($null -eq $content) { continue }
        foreach ($probe in [regex]::Matches($content, 'resValue\s*\(\s*(?:resType\s*=\s*)?"string"\s*,\s*(?:name\s*=\s*)?"app_name"\s*,\s*(?:value\s*=\s*)?"(?<value>[^"]*)"')) {
            $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $buildFile
            $value = $probe.Groups['value'].Value
            if ($value -ne $script:ExpectedAppName) {
                $finding.Add([pscustomobject]@{
                        Path   = $relative
                        Detail = "resValue app_name is '$value', expected '$($script:ExpectedAppName)'"
                    })
            }
        }
    }

    # The manifests must resolve their label through @string/app_name.
    foreach ($appModule in @('androidApp', 'androidTvApp')) {
        $manifest = Join-Path $RepoRoot "$appModule/src/androidMain/AndroidManifest.xml"
        if (-not [System.IO.File]::Exists($manifest)) { continue }
        $content = Get-Content -LiteralPath $manifest -Raw
        $relative = Get-RelativePath -BasePath $RepoRoot -FullPath $manifest
        $labelProbe = [regex]::Match($content, '<application[^>]*?android:label="(?<label>[^"]*)"')
        if (-not $labelProbe.Success) {
            $finding.Add([pscustomobject]@{
                    Path   = $relative
                    Detail = 'no android:label attribute on <application>'
                })
            continue
        }
        $label = $labelProbe.Groups['label'].Value
        $effective = $label
        if ($label -eq '@string/app_name') {
            $default = $defined | Where-Object { $_.Path -match '/values/' } | Select-Object -First 1
            if ($null -ne $default) { $effective = "$label -> '$($default.Value)' (from $($default.Path))" }
        }
        else {
            $finding.Add([pscustomobject]@{
                    Path   = $relative
                    Detail = "android:label is '$label'; it must be @string/app_name"
                })
        }
        $labels.Add([pscustomobject]@{ App = $appModule; Label = $effective })
    }

    if ($defined.Count -eq 0) {
        $finding.Add([pscustomobject]@{
                Path   = '(repo)'
                Detail = 'no app_name string resource found; the label cannot be verified'
            })
    }

    return [pscustomobject]@{ Finding = $finding; Labels = $labels; Defined = $defined }
}

# ---------------------------------------------------------------------------
# Self test: the rule (a) check must fail a synthetic headerless Kotlin file
# ---------------------------------------------------------------------------

if ($SelfTest) {
    $probeRoot = Join-Path $RepoRoot 'livetv-selftest'
    $probeLeaf = Join-Path $probeRoot 'src/main/kotlin/app/grainwave/selftest'
    $code = 1

    try {
        if ([System.IO.Directory]::Exists($probeRoot)) {
            Remove-Item -LiteralPath $probeRoot -Recurse -Force
        }
        [void][System.IO.Directory]::CreateDirectory($probeLeaf)

        $missing = Join-Path $probeLeaf 'SelfTestMissingHeader.kt'
        Set-Content -LiteralPath $missing -Value @(
            'package app.grainwave.selftest',
            '',
            'internal object SelfTestMissingHeader'
        ) -Encoding utf8NoBOM

        $compliant = Join-Path $probeLeaf 'SelfTestWithHeader.kt'
        Set-Content -LiteralPath $compliant -Value @(
            "// SPDX-License-Identifier: $($script:ExpectedLicenseId)",
            'package app.grainwave.selftest',
            '',
            'internal object SelfTestWithHeader'
        ) -Encoding utf8NoBOM

        Write-Line 'Grainwave license & brand audit - self test'
        Write-Line "repo: $RepoRoot"
        Write-Line ''
        Write-Line "SELF TEST probe module: $(Get-RelativePath -BasePath $RepoRoot -FullPath $probeRoot)/"

        $sources = Get-RuleASourceFile
        $probeSeen = @($sources | Where-Object { $_ -like "$probeRoot*" })
        $finding = Get-RuleAFinding -FilePath $sources
        $flagged = @($finding | Where-Object { $_.Path -like 'livetv-selftest/*' })

        $detected = @($flagged | Where-Object { $_.Path -like '*SelfTestMissingHeader.kt' })
        $falsePositive = @($flagged | Where-Object { $_.Path -like '*SelfTestWithHeader.kt' })

        Write-Line "rule (a) enumerated probe files: $($probeSeen.Count) of 2"
        foreach ($item in $flagged) {
            Write-Line "  FLAGGED $($item.Path) - $($item.Detail)"
        }

        if ($probeSeen.Count -ne 2) {
            Write-Line 'SELF TEST FAIL: the rule (a) enumeration did not pick up both probe files'
        }
        elseif ($detected.Count -ne 1) {
            Write-Line 'SELF TEST FAIL: the headerless Kotlin probe was not reported'
        }
        elseif ($falsePositive.Count -ne 0) {
            Write-Line 'SELF TEST FAIL: the compliant Kotlin probe was reported'
        }
        else {
            Write-Line 'SELF TEST PASS: headerless probe reported (exit 1 semantics), compliant probe clean'
            $code = 0
        }
        Write-Line ''
        Write-Line "RESULT: $(if ($code -eq 0) { 'PASS' } else { 'FAIL' }) (exit $code)"
    }
    finally {
        if ([System.IO.Directory]::Exists($probeRoot)) {
            Remove-Item -LiteralPath $probeRoot -Recurse -Force
        }
    }

    exit $code
}

# ---------------------------------------------------------------------------
# Audit
# ---------------------------------------------------------------------------

$violation = [System.Collections.Generic.List[object]]::new()

Write-Line 'Grainwave license & brand audit'
Write-Line "repo: $RepoRoot"
Write-Line "time: $((Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ'))"
Write-Line ''

# Rule (a)
$sourceFiles = Get-RuleASourceFile
$ruleA = Get-RuleAFinding -FilePath $sourceFiles
foreach ($item in $ruleA) { $violation.Add([pscustomobject]@{ Rule = 'a'; Path = $item.Path; Detail = $item.Detail }) }
Write-Line "[$(if ($ruleA.Count -eq 0) { 'PASS' } else { 'FAIL' })] (a) SPDX headers: $($sourceFiles.Count) source files audited, $($ruleA.Count) violation(s)"
foreach ($item in $ruleA) { Write-Line "  - $($item.Path): $($item.Detail)" }

# Rule (b)
$ruleB = Get-RuleBFinding
foreach ($item in $ruleB.Finding) { $violation.Add([pscustomobject]@{ Rule = 'b'; Path = "$($item.Path):$($item.Line)"; Detail = "$($item.Term) outside an attribution comment: $($item.Text)" }) }
Write-Line "[$(if ($ruleB.Finding.Count -eq 0) { 'PASS' } else { 'FAIL' })] (b) brand strings: $($ruleB.Finding.Count) violation(s); $($ruleB.Accepted.Count) attribution mention(s) accepted"
foreach ($item in $ruleB.Finding) { Write-Line "  - $($item.Path):$($item.Line): '$($item.Term)' in code - $($item.Text)" }
foreach ($item in $ruleB.Accepted) { Write-Line "  = allowed comment mention $($item.Path):$($item.Line): '$($item.Term)'" }

# Rule (c)
$ruleC = Get-RuleCFinding
foreach ($item in $ruleC.Finding) { $violation.Add([pscustomobject]@{ Rule = 'c'; Path = $item.Path; Detail = $item.Detail }) }
if ($ruleC.Skipped) {
    Write-Line "[SKIP] (c) upstream brand assets: $($ruleC.Message)"
}
else {
    Write-Line "[$(if ($ruleC.Finding.Count -eq 0) { 'PASS' } else { 'FAIL' })] (c) upstream brand assets: $($ruleC.Finding.Count) violation(s); $($ruleC.Replaced) replaced, $($ruleC.Removed) removed, $(@($ruleC.Retained).Count) retained referential"
    Write-Line "  $($ruleC.Message)"
    foreach ($dir in $ruleC.BrandDir) { Write-Line "  brand directory: $dir" }
    foreach ($item in $script:NonBrandUpstreamFile.GetEnumerator()) {
        Write-Line "  = excluded non-brand upstream file: $($item.Key) ($($item.Value))"
    }
    foreach ($item in $ruleC.Retained) { Write-Line "  = retained under the TRADEMARK.md referential-use exception (documented in $($script:ReferentialBrandDoc)): $item" }
    foreach ($item in $ruleC.Finding) { Write-Line "  - $($item.Path): $($item.Detail)" }
}

# Rule (d)
$ruleD = Get-RuleDFinding
foreach ($item in $ruleD) { $violation.Add([pscustomobject]@{ Rule = 'd'; Path = "$($item.Path):$($item.Line)"; Detail = "$($item.Term) in code" }) }
Write-Line "[$(if ($ruleD.Count -eq 0) { 'PASS' } else { 'FAIL' })] (d) reference-only competitors (AerioTV/OwnTV) in *.kt and *.cs: $($ruleD.Count) violation(s)"
foreach ($item in $ruleD) { Write-Line "  - $($item.Path):$($item.Line): $($item.Term)" }

# Rule (e)
$ruleE = Get-RuleEReport
foreach ($item in $ruleE.Finding) { $violation.Add([pscustomobject]@{ Rule = 'e'; Path = $item.Path; Detail = $item.Detail }) }
Write-Line "[$(if ($ruleE.Finding.Count -eq 0) { 'PASS' } else { 'FAIL' })] (e) app label: $($ruleE.Finding.Count) violation(s); $(@($ruleE.Defined).Count) app_name definition(s)"
foreach ($item in $ruleE.Defined | Where-Object { $_.Path -match '/values/' }) { Write-Line "  app_name (default locale): '$($item.Value)' in $($item.Path)" }
foreach ($item in $ruleE.Labels) { Write-Line "  built label $($item.App): $($item.Label)" }
foreach ($item in $ruleE.Finding) { Write-Line "  - $($item.Path): $($item.Detail)" }

# Summary
Write-Line ''
Write-Line 'Summary'
foreach ($rule in @('a', 'b', 'c', 'd', 'e')) {
    $count = @($violation | Where-Object { $_.Rule -eq $rule }).Count
    Write-Line "  rule ($rule): $count violation(s)"
}
Write-Line "  total: $($violation.Count) violation(s)"

if ($violation.Count -eq 0) {
    Write-Line ''
    Write-Line 'RESULT: PASS (exit 0)'
    exit 0
}

Write-Line ''
Write-Line 'RESULT: FAIL (exit 1)'
foreach ($item in $violation) {
    Write-Line "  [rule $($item.Rule)] $($item.Path) - $($item.Detail)"
}
exit 1
