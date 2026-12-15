<#
.SYNOPSIS
    Builds Grainwave on a remote build host through remote-pytest and copies the APKs back to dist\.
.DESCRIPTION
    Gradle never runs on this workstation. The build runs as a remote-pytest
    exec job on the build host: the working tree is synced (uncommitted edits included)
    and that job tree has no history, which is why the version comes from
    scripts/version.ps1 here and travels to Gradle as -PsiloVersionName.

    remote-pytest starts the job command with the job tree as its working
    directory and gives it one command line, so the Gradle argument vector
    (with test filters) is written to scripts/remote/run-gradle.args next to
    scripts/remote/run-gradle.ps1 in the synced tree. run-gradle.ps1 checks
    that vector against run-gradle.guard before running anything.

    Release builds source the signing env script on the build host (never
    through remote-pytest --env, which logs) and the job refuses to build
    without the four SILO_RELEASE_* variables, so it cannot write an unsigned
    APK that looks signed.

    -WhatIf prints the exact remote command line and the Gradle argument vector
    without writing files, queueing a job, or touching the build host.
.PARAMETER Variant
    debug    assemble<Store>Debug tasks (default)
    release  assemble<Store>Release tasks; requires the signing environment on the build host
.PARAMETER Store
    The `store` product flavor of the app modules: play (default) or foss.
    Only affects the default assemble tasks and the app modules' unit-test
    tasks; modules without that flavor dimension keep their plain debug tasks.
.PARAMETER Tasks
    Gradle tasks to run. Defaults to :androidApp:assemblePlayDebug and
    :androidTvApp:assemblePlayDebug (or the Release equivalents, or the Foss
    equivalents with -Store foss).
.PARAMETER Tests
    Fully qualified JUnit class names. Each class is located in a module's test
    source set and passed to that module's test<Store>DebugUnitTest task as --tests
    (testDebugUnitTest for modules without the `store` flavor).
.PARAMETER SignEnvPath
    The signing file on the build host. Point it at a nonexistent path with -WhatIf to
    simulate a missing signing environment.
.PARAMETER Outbox
    The build host directory run-gradle.ps1 drops APKs into before they are scp'd back.
.EXAMPLE
    .\scripts\build-remote.ps1 -Variant debug -WhatIf
.EXAMPLE
    .\scripts\build-remote.ps1 -Variant debug -Tests app.grainwave.livetv.di.LiveTvCoreModuleTest
#>
[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('debug', 'release')]
    [string]$Variant,

    [ValidateSet('play', 'foss')]
    [string]$Store = 'play',

    [string[]]$Tasks,

    [string[]]$Tests,

    # The signing file on the build host. Only the release variant reads it.
    [string]$SignEnvPath = $(if ($env:GRAINWAVE_SIGN_ENV_PATH) { $env:GRAINWAVE_SIGN_ENV_PATH } else { 'C:\ci\sign-env.ps1' }),

    # The build host directory the job drops APKs into. run-gradle.ps1 defaults to
    # the same path; keep the two in step if this changes.
    [string]$Outbox = 'C:\ci\outbox\grainwave',

    # RAM cap for the remote-pytest job. Gradle asks for 6g and the Kotlin
    # daemon 3g, so 12g leaves the rest of the build host alone.
    [int]$MemGb = 12,

    # Wall-clock cap for the remote job, including the first dependency download.
    [int]$TimeoutMin = 180,

    # Minutes remote-pytest may queue for a free slot and RAM.
    [int]$WaitMin = 60
)

$ErrorActionPreference = 'Stop'

# Gradle task names capitalize the flavor: assemblePlayDebug, testFossDebugUnitTest.
$storeTaskInfix = if ($Store -eq 'foss') { 'Foss' } else { 'Play' }

$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$remoteHost = if ($env:GRAINWAVE_BUILD_HOST) { $env:GRAINWAVE_BUILD_HOST } else { '<ssh-user>@192.0.2.20' }

function Fail([string]$Message, [int]$Code = 1) {
    [Console]::Error.WriteLine("build-remote.ps1: $Message")
    exit $Code
}

function Split-List([string[]]$Values) {
    return @($Values |
            ForEach-Object { $_ -split ',' } |
            ForEach-Object { $_.Trim() } |
            Where-Object { $_ })
}

$Tasks = Split-List $Tasks
$Tests = Split-List $Tests

if ($Tasks.Count -eq 0) {
    if ($Variant -eq 'release') {
        $Tasks = @(":androidApp:assemble${storeTaskInfix}Release", ":androidTvApp:assemble${storeTaskInfix}Release")
    } else {
        $Tasks = @(":androidApp:assemble${storeTaskInfix}Debug", ":androidTvApp:assemble${storeTaskInfix}Debug")
    }
}
foreach ($task in $Tasks) {
    if ($task -notmatch '^:[\w.-]+(:[\w.-]+)+$') {
        Fail "unexpected Gradle task '$task' (expected a path such as :androidApp:assemblePlayDebug)"
    }
}

if ($Tests.Count -gt 0 -and $Variant -ne 'debug') {
    Fail 'unit tests run on the debug variant only (both apps disable release host tests)'
}

# Locate each test class in a module's test source set and map it to that
# module's unit-test task. Guessing a task would fail Gradle's --tests filter
# with "No tests found" instead of running the test.
function Resolve-TestTasks([string[]]$ClassNames) {
    $modules = @(Get-ChildItem -LiteralPath $repo -Directory |
            Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'build.gradle.kts') })
    $map = [ordered]@{}
    foreach ($className in $ClassNames) {
        $parts = $className.Split('.')
        if ($parts.Length -lt 2) {
            Fail "test name '$className' must be a fully qualified class name"
        }
        $simple = $parts[-1]
        $package = ($parts[0..($parts.Length - 2)] -join '.')

        $hits = @()
        foreach ($module in $modules) {
            $sourceRoot = Join-Path $module.FullName 'src'
            if (-not (Test-Path -LiteralPath $sourceRoot)) { continue }
            $files = @(Get-ChildItem -LiteralPath $sourceRoot -Recurse -File -ErrorAction SilentlyContinue |
                    Where-Object { $_.Name -eq "$simple.kt" -or $_.Name -eq "$simple.java" })
            foreach ($file in $files) {
                if ($file.FullName -notmatch '\\src\\(test|androidUnitTest|androidHostTest|commonTest|jvmTest)\\') { continue }
                $declared = Select-String -LiteralPath $file.FullName -Pattern '^\s*package\s+([A-Za-z_][\w.]*)' |
                    Select-Object -First 1
                if ($declared -and $declared.Matches[0].Groups[1].Value -eq $package) {
                    $hits += [pscustomobject]@{ Module = $module.Name; File = $file.FullName }
                }
            }
        }

        if ($hits.Count -eq 0) {
            Fail "no test source for '$className' under any module's test source set (create the test before using -Tests)"
        }
        $hitModules = @($hits | ForEach-Object { $_.Module } | Sort-Object -Unique)
        if ($hitModules.Count -gt 1) {
            Fail ("test class '$className' exists in more than one module: " + (($hits | ForEach-Object { $_.File }) -join ', '))
        }

        # The app modules carry the `store` flavor, so their unit-test task is
        # test<Store>DebugUnitTest; other modules keep testDebugUnitTest.
        if ($hitModules[0] -in @('androidApp', 'androidTvApp')) {
            $testTask = ':' + $hitModules[0] + ":test${storeTaskInfix}DebugUnitTest"
        } else {
            $testTask = ':' + $hitModules[0] + ':testDebugUnitTest'
        }
        if (-not $map.Contains($testTask)) { $map[$testTask] = @() }
        $map[$testTask] += $className
    }
    return $map
}

$testTasks = Resolve-TestTasks $Tests

# Version: <upstream versionName>-grainwave.<commits since docs/fork/UPSTREAM_BASE>.
$versionLines = @(& (Join-Path $PSScriptRoot 'version.ps1') -RepoRoot $repo)
if ($LASTEXITCODE -ne 0) { Fail 'scripts\version.ps1 failed' }
$versionName = $versionLines |
    Where-Object { $_ -like 'name=*' } |
    ForEach-Object { $_ -replace '^name=', '' } |
    Select-Object -First 1
if (-not $versionName) { Fail 'scripts\version.ps1 did not print a name= line' }

# The Gradle argument vector. Gradle gets an explicit memory budget because the
# job cap is shared with the Kotlin daemon and the Android tooling.
$gradleArgs = @(
    '.\gradlew.bat'
    '--no-daemon'
    '-Dorg.gradle.jvmargs=-Xmx6g'
    '-Pkotlin.daemon.jvmargs=-Xmx3g'
    "-PsiloVersionName=$versionName"
)
foreach ($task in $Tasks) { $gradleArgs += $task }
foreach ($testTask in $testTasks.Keys) {
    $gradleArgs += $testTask
    foreach ($className in $testTasks[$testTask]) {
        $gradleArgs += '--tests'
        $gradleArgs += $className
    }
}
foreach ($arg in $gradleArgs) {
    if ($arg -match '[\r\n]') { Fail 'a Gradle argument contains a line break' }
}

$argLines = @()
if ($Variant -eq 'release') {
    $argLines += 'sign-env'
    $argLines += $SignEnvPath
}
$argLines += $gradleArgs

if ($Outbox -match '\s') { Fail "the outbox path must not contain whitespace (got '$Outbox')" }

$remoteArgs = @(
    'remote-pytest'
    'exec'
    '--target'
    'b'
    '--mem-gb'
    ([string]$MemGb)
    '--timeout-min'
    ([string]$TimeoutMin)
    '--wait-min'
    ([string]$WaitMin)
    '--tail'
    '120'
    '--'
    'pwsh'
    '-NoProfile'
    '-ExecutionPolicy'
    'Bypass'
    '-File'
    'scripts\remote\run-gradle.ps1'
    '-Outbox'
    $Outbox
    '-Variant'
    $Variant
    '-Store'
    $Store
)
$remoteCommand = $remoteArgs -join ' '

Write-Output "build-remote: $Variant/$Store $versionName on build host via remote-pytest"
Write-Output 'build-remote: remote command line:'
Write-Output "  $remoteCommand"
Write-Output 'build-remote: gradle argument vector (scripts/remote/run-gradle.args):'
foreach ($line in $argLines) { Write-Output "  $line" }

if ($WhatIfPreference) {
    if ($Variant -eq 'release') {
        if ($PSBoundParameters.ContainsKey('SignEnvPath')) {
            # A dry run cannot probe the build host, so an explicit -SignEnvPath is
            # checked as a local stand-in for the file that must exist there.
            if (-not (Test-Path -LiteralPath $SignEnvPath)) {
                Write-Output 'signing env missing on build host'
                exit 2
            }
            Write-Output 'build-remote: signing env simulation: -SignEnvPath exists'
        } else {
            Write-Output 'build-remote: -WhatIf does not probe the build host for the signing file; pass -SignEnvPath <path> to simulate the check'
        }
    }
    Write-Output 'build-remote: WhatIf: nothing was queued, written or copied'
    exit 0
}

if ($Variant -eq 'release') {
    $probe = (& ssh -o BatchMode=yes $remoteHost "if exist `"$SignEnvPath`" (echo present) else (echo missing)") -join ''
    if ($LASTEXITCODE -ne 0) { Fail 'cannot reach build host over ssh' }
    if ($probe.Trim() -ne 'present') {
        Write-Output 'signing env missing on build host'
        exit 2
    }
}

if (-not (Get-Command remote-pytest -ErrorAction SilentlyContinue)) {
    Fail 'remote-pytest is not on PATH'
}

# A previous failed job can leave stale APKs in the outbox; empty it before the
# run so dist\ can only receive files from this build.
& ssh -o BatchMode=yes $remoteHost "if exist `"$Outbox\*.apk`" del /q `"$Outbox\*.apk`"" *> $null
if ($LASTEXITCODE -ne 0) { Fail "cannot clear the build host outbox ($Outbox)" }

$argsPath = Join-Path $repo 'scripts\remote\run-gradle.args'
$guardPath = Join-Path $repo 'scripts\remote\run-gradle.guard'
[IO.File]::WriteAllText($argsPath, ($argLines -join "`n") + "`n")
[IO.File]::WriteAllText($guardPath, ((@($argLines | ForEach-Object { [string]$_[0] }) -join '|') + "`n"))

$remoteExe = $remoteArgs[0]
$remoteRest = @($remoteArgs | Select-Object -Skip 1)
Push-Location -LiteralPath $repo
try {
    & $remoteExe @remoteRest
    $rc = $LASTEXITCODE
} finally {
    Pop-Location
    Remove-Item -LiteralPath $argsPath, $guardPath -Force -ErrorAction SilentlyContinue
}
if ($rc -ne 0) { Fail "remote build failed (remote-pytest exit $rc)" }

$outboxRemote = $Outbox.Replace('\', '/')
$listing = & ssh -o BatchMode=yes $remoteHost "dir /b `"$Outbox\*.apk`"" 2>&1
if ($LASTEXITCODE -ne 0 -or -not $listing) { Fail "no APKs in the build host outbox ($Outbox)" }
$apks = @($listing | Where-Object { $_ -match '\.apk$' })
if ($apks.Count -eq 0) { Fail "no APKs in the build host outbox ($Outbox)" }

$dist = Join-Path $repo 'dist'
New-Item -Force -ItemType Directory $dist | Out-Null
& scp -q "${remoteHost}:$outboxRemote/*.apk" "$dist/"
if ($LASTEXITCODE -ne 0) { Fail 'scp of the APKs back to dist\ failed' }

& ssh -o BatchMode=yes $remoteHost "del /q `"$Outbox\*.apk`"" *> $null
if ($LASTEXITCODE -ne 0) { Fail 'emptying the build host outbox failed' }

Write-Output "build-remote: $($apks.Count) APK(s) in $dist"
$apks | Sort-Object | ForEach-Object { Write-Output "  $_" }
exit 0
