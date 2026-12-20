<#
.SYNOPSIS
    Checks or starts an upstream merge against docs/fork/FORK.md's seam table.
.DESCRIPTION
    Refuses with "working tree not clean" (exit 3) if the git working tree has
    uncommitted changes. Fetches <Remote>/<Branch>, runs a merge with
    --no-commit --no-ff, lists any conflicted files, flags conflicts outside
    docs/fork/FORK.md's Seam Table as UNEXPECTED, and prints "conflicts: <n>".
    By default (dry run), the finally block always runs "git merge --abort" so
    no merge is left in progress. Pass -Apply to keep the merge state.
.EXAMPLE
    pwsh -NoProfile -File scripts/upstream-sync.ps1
.EXAMPLE
    pwsh -NoProfile -File scripts/upstream-sync.ps1 -Apply
#>
[CmdletBinding()]
param(
    [string]$Remote = 'upstream',
    [string]$Branch = 'main',
    [switch]$Apply,
    [string]$RepoRoot
)

$ErrorActionPreference = 'Stop'

function Fail([string]$Message, [int]$Code = 1) {
    [Console]::Error.WriteLine("upstream-sync.ps1: $Message")
    exit $Code
}

function Get-SeamFiles([string]$ForkDocPath) {
    if (-not (Test-Path -LiteralPath $ForkDocPath)) {
        Fail "missing seam document at '$ForkDocPath'."
    }
    $lines = Get-Content -LiteralPath $ForkDocPath
    $inTable = $false
    $seams = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

    foreach ($line in $lines) {
        if ($line -match '^\s*##\s+Seam Table\b') {
            $inTable = $true
            continue
        }
        if ($inTable -and $line -match '^\s*##\s+') {
            break
        }
        if (-not $inTable) {
            continue
        }
        if ($line -match '^\s*\|\s*([^|]+?)\s*\|') {
            $cell = $Matches[1].Trim()
            if ($cell -eq 'File' -or $cell -match '^-+$') {
                continue
            }
            # A cell may name several files, each in backticks: "`a.kt`, `b.kt`".
            $tokens = @([regex]::Matches($cell, '`([^`]+)`') | ForEach-Object { $_.Groups[1].Value })
            if ($tokens.Count -eq 0) {
                $tokens = @($cell)
            }
            foreach ($token in $tokens) {
                $normalized = $token.Trim('`').Trim() -replace '\\', '/'
                if (-not [string]::IsNullOrWhiteSpace($normalized)) {
                    [void]$seams.Add($normalized)
                }
            }
        }
    }
    return $seams
}

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    if ([string]::IsNullOrWhiteSpace($PSScriptRoot)) {
        Fail 'cannot locate repository root: pass -RepoRoot <path>.'
    }
    $RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
}

if (-not (Test-Path -LiteralPath (Join-Path $RepoRoot '.git'))) {
    Fail "no git repository at '$RepoRoot'."
}

$previous = Get-Location
try {
    Set-Location -LiteralPath $RepoRoot

    git rev-parse --is-inside-work-tree *> $null
    if ($LASTEXITCODE -ne 0) {
        Fail "'$RepoRoot' is not a readable git working tree."
    }

    git rev-parse -q --verify MERGE_HEAD *> $null
    if ($LASTEXITCODE -eq 0) {
        Fail 'a merge is already in progress; resolve or abort it first.' 2
    }

    $dirty = @(git status --porcelain)
    if ($LASTEXITCODE -ne 0) {
        Fail 'git status failed.'
    }
    if ($dirty.Count -gt 0) {
        [Console]::Error.WriteLine('working tree not clean')
        exit 3
    }

    $forkDocPath = Join-Path $RepoRoot 'docs\fork\FORK.md'
    $seamFiles = Get-SeamFiles -ForkDocPath $forkDocPath

    git fetch $Remote $Branch
    if ($LASTEXITCODE -ne 0) {
        Fail "git fetch $Remote $Branch failed."
    }

    $unexpectedCount = 0
    $conflictCount = 0
    $mergeStarted = $false

    try {
        $mergeStarted = $true
        git merge --no-commit --no-ff "$Remote/$Branch" *> $null

        $conflicted = @(git diff --name-only --diff-filter=U | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
        $conflictCount = $conflicted.Count

        foreach ($rawPath in $conflicted) {
            $path = ($rawPath.Trim()) -replace '\\', '/'
            if ($seamFiles.Contains($path)) {
                Write-Output "SEAM: $path"
            }
            else {
                Write-Output "UNEXPECTED: $path"
                $unexpectedCount++
            }
        }

        Write-Output "conflicts: $conflictCount"
    }
    finally {
        if ($mergeStarted -and -not $Apply) {
            git rev-parse -q --verify MERGE_HEAD *> $null
            if ($LASTEXITCODE -eq 0) {
                git merge --abort *> $null
            }
        }
    }

    if ($unexpectedCount -gt 0) {
        exit 1
    }
    exit 0
}
finally {
    Set-Location -LiteralPath $previous
}
