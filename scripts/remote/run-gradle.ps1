# The Gradle half of a Grainwave build on the build host.
#
# remote-pytest hands the job one command line and the job tree has no .git, so
# the Gradle argument vector travels in run-gradle.args (one argument per line)
# and its shape is checked against run-gradle.guard before anything runs. A
# vector mangled in transit fails loudly (exit 96) instead of building the
# wrong thing.
#
# A leading "sign-env", <path> pair dot-sources the release signing file into
# this same session, so its variables reach the Gradle child process and are
# never printed. Missing signing variables stop a release build (exit 95)
# rather than letting Gradle produce an unsigned APK that looks signed.
#
#   pwsh -NoProfile -ExecutionPolicy Bypass -File run-gradle.ps1 [-Variant debug|release] [-Store play|foss] [-Outbox <dir>]

param(
    [ValidateSet('debug', 'release')]
    [string]$Variant = 'debug',

    # The `store` flavor of the app modules. APK outputs live under
    # outputs/apk/<store>/<variant>; scripts/build-remote.ps1 passes the same
    # value it used to pick the assemble tasks.
    [ValidateSet('play', 'foss')]
    [string]$Store = 'play',

    # The build host directory the job drops APKs into. scripts/build-remote.ps1
    # passes the same path and scp's the files back to dist\.
    [string]$Outbox = 'C:\ci\outbox\grainwave'
)

$ErrorActionPreference = 'Stop'

$argsPath = Join-Path $PSScriptRoot 'run-gradle.args'
$guardPath = Join-Path $PSScriptRoot 'run-gradle.guard'
$markerPath = Join-Path $PSScriptRoot 'last-exit.txt'
$jobRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (-not [IO.Path]::IsPathRooted($Outbox)) { $Outbox = [IO.Path]::GetFullPath((Join-Path $jobRoot $Outbox)) }

function Write-Marker([string]$Text) {
    [IO.File]::WriteAllText($markerPath, $Text + [Environment]::NewLine)
}

if (-not (Test-Path -LiteralPath $argsPath)) {
    throw "run-gradle: missing $argsPath"
}

$raw = [IO.File]::ReadAllText($argsPath)
$vector = @()
foreach ($line in $raw.Split([char]10)) {
    if ($line -eq '') { continue }
    $vector += $line.TrimEnd([char]13)
}
if ($vector.Count -eq 0) { throw 'run-gradle: empty argument file' }

$lead = @($vector | ForEach-Object { [string]$_[0] }) -join '|'
$want = (Get-Content -LiteralPath $guardPath -Raw).Trim()
if ($lead -ne $want) {
    Write-Output 'run-gradle: argument vector changed in transit; refusing to build'
    Write-Output ("  got:      {0}" -f $lead)
    Write-Output ("  expected: {0}" -f $want)
    Write-Marker 'exit=96 vector-mismatch'
    exit 96
}

$i = 0
if ($vector[0] -eq 'sign-env') {
    if ($vector.Count -lt 2) { throw 'run-gradle: sign-env line has no path' }
    $signEnv = $vector[1]
    if (-not (Test-Path -LiteralPath $signEnv)) {
        Write-Output "run-gradle: signing environment $signEnv is missing; refusing to build"
        Write-Marker 'exit=95 signenv-missing'
        exit 95
    }
    . $signEnv

    $keystore = $env:SILO_RELEASE_KEYSTORE
    $storePassword = $env:SILO_RELEASE_KEYSTORE_PASSWORD
    $alias = $env:SILO_RELEASE_KEY_ALIAS
    $keyPassword = $env:SILO_RELEASE_KEY_PASSWORD
    $keystoreSet = -not [string]::IsNullOrWhiteSpace($keystore)
    $storeChars = 0
    if (-not [string]::IsNullOrWhiteSpace($storePassword)) { $storeChars = $storePassword.Length }
    Write-Output ("sign-env: keystore={0} aliasGrainwave={1} storePasswordChars={2} keyPassword={3}" -f `
            $keystoreSet, ($alias -eq 'grainwave'), $storeChars, (-not [string]::IsNullOrWhiteSpace($keyPassword)))

    if (-not $keystoreSet -or $storeChars -eq 0 -or [string]::IsNullOrWhiteSpace($alias)) {
        Write-Output 'run-gradle: signing environment is empty; refusing to build'
        Write-Marker 'exit=95 signenv-empty'
        exit 95
    }
    if (-not (Test-Path -LiteralPath $keystore)) {
        Write-Output "run-gradle: keystore $keystore is missing; refusing to build"
        Write-Marker 'exit=95 keystore-missing'
        exit 95
    }
    $i = 2
} elseif ($Variant -eq 'release') {
    Write-Output 'run-gradle: release build without a signing environment; refusing to build'
    Write-Marker 'exit=95 signenv-missing'
    exit 95
}

if ($i -ge $vector.Count) { throw 'run-gradle: argument vector has no executable' }
$exe = $vector[$i]
if ([string]::IsNullOrWhiteSpace($exe)) { throw 'run-gradle: argument vector has no executable' }
# Resolve a relative Gradle launcher against the job tree, never the caller's
# directory: remote-pytest runs the job with the tree as its cwd, and a mistaken
# invocation from elsewhere must not reach another checkout's wrapper.
if (-not [IO.Path]::IsPathRooted($exe)) {
    $exe = [IO.Path]::GetFullPath((Join-Path $jobRoot $exe))
}
$rest = @()
for ($j = $i + 1; $j -lt $vector.Count; $j++) { $rest += $vector[$j] }

Write-Output ("run-gradle: {0}/{1} {2} with {3} argument(s)" -f $Store, $Variant, $exe, $rest.Count)

# Gradle reads System.in, so stdin comes from an empty file: in a non-interactive
# job PowerShell's debugger prompt can otherwise swallow the build. Gradle's
# streams go to files (Start-Process cannot re-dispatch them) and are replayed
# line by line afterwards.
$outFile = Join-Path $env:TEMP 'grainwave-gradle-out.txt'
$errFile = Join-Path $env:TEMP 'grainwave-gradle-err.txt'
$inFile = Join-Path $env:TEMP 'grainwave-gradle-stdin.txt'
[IO.File]::WriteAllText($inFile, '')
$gradleProc = Start-Process -FilePath $exe -ArgumentList $rest -NoNewWindow -Wait -PassThru `
    -WorkingDirectory $jobRoot `
    -RedirectStandardOutput $outFile -RedirectStandardError $errFile -RedirectStandardInput $inFile

$merged = @()
if (Test-Path -LiteralPath $outFile) {
    foreach ($line in (Get-Content -LiteralPath $outFile)) { $merged += [string]$line }
}
if (Test-Path -LiteralPath $errFile) {
    foreach ($line in (Get-Content -LiteralPath $errFile)) { $merged += [string]$line }
}
foreach ($line in $merged) {
    [Console]::Out.WriteLine([string]$line)
}
Remove-Item -LiteralPath $outFile, $errFile, $inFile -Force -ErrorAction SilentlyContinue

$code = $gradleProc.ExitCode
Write-Output ("run-gradle: gradle exit={0}" -f $code)

if ($code -ne 0) {
    Write-Marker ('exit=' + $code + ' gradle-failed')
    exit $code
}

# A run that asked only for tests, lint or compilation has no APK to collect; that is a pass, not exit 94.
$requestedApk = @($rest | Where-Object { $_ -notmatch '^-' -and $_ -match '(assemble|package|install|bundle)|(^|:)build$' }).Count -gt 0
if (-not $requestedApk) {
    Write-Output 'run-gradle: no APK task requested; nothing to collect'
    Write-Marker 'exit=0 no-apk-task'
    exit 0
}

New-Item -Force -ItemType Directory $Outbox | Out-Null
Get-ChildItem -LiteralPath $Outbox -Filter '*.apk' -File -ErrorAction SilentlyContinue |
    Remove-Item -Force -ErrorAction SilentlyContinue

$apks = @()
foreach ($module in @('androidApp', 'androidTvApp')) {
    $apkDir = Join-Path $jobRoot (Join-Path $module "build\outputs\apk\$Store\$Variant")
    if (-not (Test-Path -LiteralPath $apkDir)) { continue }
    Get-ChildItem -LiteralPath $apkDir -Recurse -File -Filter '*.apk' | ForEach-Object {
        Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $Outbox $_.Name) -Force
        $apks += $_.Name
    }
}

$androidTestApks = @()
$androidTestApksByModule = @{}
if ($Variant -eq 'debug') {
    foreach ($androidTestModule in @('livetv-tv', 'livetv-phone')) {
        $moduleApks = @()
        $androidTestApkDir = Join-Path $jobRoot (Join-Path $androidTestModule 'build\outputs\apk\androidTest\debug')
        if (Test-Path -LiteralPath $androidTestApkDir) {
            Get-ChildItem -LiteralPath $androidTestApkDir -Recurse -File -Filter '*.apk' | ForEach-Object {
                Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $Outbox $_.Name) -Force
                $moduleApks += $_.Name
            }
        }
        $androidTestApksByModule[$androidTestModule] = $moduleApks
        $androidTestApks += $moduleApks
    }
}

$requestedTvAndroidTest = ($Variant -eq 'debug') -and ($rest -contains ':livetv-tv:assembleDebugAndroidTest')
$requestedPhoneAndroidTest = ($Variant -eq 'debug') -and ($rest -contains ':livetv-phone:assembleDebugAndroidTest')
$requestedAndroidTest = $requestedTvAndroidTest -or $requestedPhoneAndroidTest
$requestedAppAssemble = @($rest | Where-Object { $_ -match '^:(androidApp|androidTvApp):assemble' }).Count -gt 0

if ($requestedAndroidTest -and -not $requestedAppAssemble) {
    if ($requestedTvAndroidTest -and $androidTestApksByModule['livetv-tv'].Count -eq 0) {
        Write-Output 'run-gradle: no APKs in livetv-tv androidTest/debug build outputs'
        Write-Marker 'exit=94 no-apks'
        exit 94
    }
    if ($requestedPhoneAndroidTest -and $androidTestApksByModule['livetv-phone'].Count -eq 0) {
        Write-Output 'run-gradle: no APKs in livetv-phone androidTest/debug build outputs'
        Write-Marker 'exit=94 no-apks'
        exit 94
    }
} else {
    if ($apks.Count -eq 0) {
        Write-Output "run-gradle: no APKs in androidApp/androidTvApp build outputs for the $Store/$Variant variant"
        Write-Marker 'exit=94 no-apks'
        exit 94
    }
    if ($requestedTvAndroidTest -and $androidTestApksByModule['livetv-tv'].Count -eq 0) {
        Write-Output 'run-gradle: no APKs in livetv-tv androidTest/debug build outputs'
        Write-Marker 'exit=94 no-apks'
        exit 94
    }
    if ($requestedPhoneAndroidTest -and $androidTestApksByModule['livetv-phone'].Count -eq 0) {
        Write-Output 'run-gradle: no APKs in livetv-phone androidTest/debug build outputs'
        Write-Marker 'exit=94 no-apks'
        exit 94
    }
}

$allApks = @($apks + $androidTestApks)
Write-Output ("run-gradle: {0} APK(s) copied to {1}" -f $allApks.Count, $Outbox)
$allApks | Sort-Object | ForEach-Object { Write-Output "  $_" }
exit 0
