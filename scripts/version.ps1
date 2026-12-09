# Grainwave build versions
#
# Prints key=value lines for scripts/build-remote.ps1:
#   name=<upstream versionName>-grainwave.<commits since the fork base>
#   upstream=<X.Y.Z>
#   commits=<n>
#   base=<sha>
#
# The Gradle build runs on a remote build host from a remote-pytest snapshot that carries no
# history (the synced tree has no .git), so the version is computed from this
# clone and passed to Gradle as -PsiloVersionName.
#
# The fork base is the upstream commit recorded in docs/fork/UPSTREAM_BASE at
# bootstrap. "commits since fork base" is git rev-list --count <base>..HEAD.
#
# The upstream versionName is the newest X.Y.Z among v* tags, matching
# scripts/release-version.py (a tester tag such as v1.2.0-beta.33 belongs to
# version 1.2.0). Tags are read locally and, when this clone has none (the
# bootstrap fetches one branch and no tags), from a git remote with ls-remote.

[CmdletBinding()]
param(
    [string]$RepoRoot
)

$ErrorActionPreference = 'Stop'

function Fail([string]$Message) {
    [Console]::Error.WriteLine("version.ps1: $Message")
    exit 1
}

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    if ([string]::IsNullOrWhiteSpace($PSScriptRoot)) {
        Fail 'cannot locate the Grainwave clone: run the script from a file or pass -RepoRoot <path>.'
    }
    $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
}

if (-not (Test-Path -LiteralPath (Join-Path $RepoRoot '.git'))) {
    Fail "no git repository at '$RepoRoot' (expected a .git entry). Pass -RepoRoot <path> to the Grainwave clone."
}

$previous = Get-Location
try {
    Set-Location -LiteralPath $RepoRoot

    git rev-parse --is-inside-work-tree *> $null
    if ($LASTEXITCODE -ne 0) { Fail "'$RepoRoot' is inside a .git directory that git cannot read." }

    $basePath = Join-Path $RepoRoot 'docs\fork\UPSTREAM_BASE'
    if (-not (Test-Path -LiteralPath $basePath)) {
        Fail "no fork base at '$basePath'; record the upstream commit there first."
    }
    $base = (Get-Content -LiteralPath $basePath -TotalCount 1).Trim()
    if ($base -notmatch '^[0-9a-f]{40}$') {
        Fail "docs/fork/UPSTREAM_BASE must hold one full 40-character commit SHA (got '$base')."
    }
    git cat-file -e "$base^{commit}" 2>$null
    if ($LASTEXITCODE -ne 0) {
        Fail "fork base $base is not in this clone; run 'git fetch upstream main'."
    }

    $commits = (git rev-list --count "$base..HEAD" | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $commits -notmatch '^\d+$') {
        Fail "git rev-list --count $base..HEAD failed."
    }

    $names = @(git tag --list 'v*' 2>$null | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($LASTEXITCODE -ne 0) { Fail 'git tag --list failed.' }

    if ($names.Count -eq 0) {
        # The fork bootstrap fetches one branch, which can leave this clone with
        # no tags. Read them from a remote rather than failing a fresh checkout.
        $remotes = @(git remote 2>$null | ForEach-Object { $_.Trim() } | Where-Object { $_ })
        if ($LASTEXITCODE -ne 0) { Fail 'git remote failed.' }
        $ordered = @()
        foreach ($preferred in @('upstream', 'origin')) {
            if ($remotes -contains $preferred) { $ordered += $preferred }
        }
        $ordered += @($remotes | Where-Object { $_ -ne 'upstream' -and $_ -ne 'origin' })
        foreach ($remote in $ordered) {
            $refs = @(git ls-remote --tags $remote 2>$null)
            if ($LASTEXITCODE -ne 0) { continue }
            foreach ($line in $refs) {
                $ref = ($line -split "`t")[-1]
                if ($ref -like '*^{}') { continue }
                if ($ref -match '^refs/tags/(.+)$') { $names += $Matches[1] }
            }
            if ($names.Count -gt 0) { break }
        }
        if ($names.Count -eq 0) {
            Fail "no v* tags found locally or on a git remote; run 'git fetch --tags'."
        }
    }

    $version = $null
    $rank = [long]-1
    foreach ($tagName in $names) {
        if ($tagName -notmatch '^v(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$') { continue }
        $major = [int]$Matches[1]
        $minor = [int]$Matches[2]
        $patch = [int]$Matches[3]
        $candidate = ([long]$major * 1000000) + ([long]$minor * 1000) + [long]$patch
        if ($candidate -gt $rank) {
            $rank = $candidate
            $version = "$major.$minor.$patch"
        }
    }
    if (-not $version) { Fail "no vX.Y.Z tag could be parsed from: $($names -join ', ')" }

    Write-Output "name=$version-grainwave.$commits"
    Write-Output "upstream=$version"
    Write-Output "commits=$commits"
    Write-Output "base=$base"
} finally {
    Set-Location -LiteralPath $previous
}
