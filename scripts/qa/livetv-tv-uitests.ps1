#Requires -Version 7.0
<#
.SYNOPSIS
    Runs all Compose instrumentation tests in livetv-tv/src/androidTest on the emulator host
    Android TV emulator (jl-tv, emulator-5554) without Unified Test Platform.

.DESCRIPTION
    `:livetv-tv:connectedDebugAndroidTest` pulls Android's UTP artifact graph, which is
    not backfilled in gradle/verification-metadata.xml. Instead, `:livetv-tv:assembleDebugAndroidTest`
    builds the self-contained library instrumentation APK using the verified runtime
    classpath, and this script installs and executes it directly via `adb shell am instrument -w -r`.

    Steps:
      1. Ensure emulator host emulator jl-tv (emulator-5554) is attached and booted
         (starts via <emulator-invoke-script> start if absent;
         stops in finally unless -KeepEmulator).
      2. Locate dist\livetv-tv-debug-androidTest.apk, resolve its test package name via
         aapt/aapt2 dump badging on emulator host (or AndroidManifest.xml inside the APK), scp to
         emulator host temp, and `adb install -r -t`. Never touches the main app's data (no pm clear).
      3. Run `adb shell am instrument -w -r -e class <cls> <pkg>/androidx.test.runner.AndroidJUnitRunner`
         for every test class under livetv-tv/src/androidTest/kotlin/** with bounded polling/timeout.
      4. Parse INSTRUMENTATION_STATUS / INSTRUMENTATION_RESULT streams into per-test
         PASS/FAIL results (with 6-line failure stack heads), write
         output/evidence/task-47-silo-livetv-uitests.txt, and print the table.
      5. Uninstall the test APK in finally and exit 0 only when every test passes.

    All ssh/adb calls tolerate the OpenSSH post-quantum banner on stderr and PowerShell
    CLIXML progress records by framing machine-parsed regions with explicit markers.

.PARAMETER LocalApk
    Path to the assembled androidTest APK. Defaults to dist\livetv-tv-debug-androidTest.apk.

.PARAMETER Classes
    Optional subset of fully qualified androidTest class names to run. Defaults to all
    @Test classes discovered under livetv-tv/src/androidTest/kotlin/**.

.PARAMETER KeepEmulator
    Leave the emulator host emulator running after the test run completes.

.PARAMETER BootTimeoutSeconds
    Maximum seconds to wait for emulator attachment and sys.boot_completed=1.

.PARAMETER PerClassTimeoutSeconds
    Maximum seconds allowed for each `am instrument` class invocation.

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/livetv-tv-uitests.ps1
#>
[CmdletBinding()]
param(
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\livetv-tv-debug-androidTest.apk'),
    [string[]]$Classes = @(),
    [switch]$KeepEmulator,
    [int]$BootTimeoutSeconds = 120,
    [int]$PerClassTimeoutSeconds = 120,
    [string]$EvidencePath = (Join-Path $PSScriptRoot '..\..\output\evidence\task-47-silo-livetv-uitests.txt'),
    [string]$EmulatorInvokePath = $(if ($env:EMULATOR_INVOKE_PATH) { $env:EMULATOR_INVOKE_PATH } else { '<emulator-invoke-script>' }),
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }),
    [string]$Serial = 'emulator-5554',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe',
    [string]$BuildToolsRoot = 'C:\ci\android-sdk\build-tools',
    [string]$RemoteTmpDir = 'C:\ci\outbox\grainwave\livetv-tv-uitests-tmp'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$RunnerClass = 'androidx.test.runner.AndroidJUnitRunner'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-livetv-uitests-" + $PID)

$steps = [System.Collections.Generic.List[string]]::new()
$testResults = [System.Collections.Generic.List[psobject]]::new()
$installedTestPackage = $null
$resolvedApkPath = $null
$testPackage = $null
$uninstallStatus = 'not-installed'
$emulatorStopStatus = if ($KeepEmulator) { 'kept (-KeepEmulator)' } else { 'not-run' }
$abortMessage = $null

function Add-StepLog {
    param([Parameter(Mandatory)][string]$Message)
    $steps.Add($Message)
    Write-Host "[livetv-uitests] $Message"
}

function Invoke-BoxBPowerShell {
    param([Parameter(Mandatory)][string]$ScriptText)

    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$ScriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))
    $output = & ssh -o BatchMode=yes $SshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
    $rc = $LASTEXITCODE
    return [pscustomobject]@{
        ExitCode = $rc
        Output   = (($output | Out-String) -split "`r?`n")
    }
}

function Invoke-BoxBAdb {
    param(
        [Parameter(Mandatory)][string]$AdbArgs,
        [switch]$AllowFailure
    )

    $remoteScript = @"
& '$AdbPath' -s '$Serial' $AdbArgs
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    if ($res.ExitCode -ne 0 -and -not $AllowFailure) {
        throw "adb ($AdbArgs) failed (exit $($res.ExitCode)): $($res.Output -join ' | ')"
    }
    return ($res.Output -join "`n")
}

function Resolve-AndroidTestApkPath {
    param([string]$RequestedPath)

    if (Test-Path -LiteralPath $RequestedPath) {
        return (Resolve-Path -LiteralPath $RequestedPath).Path
    }
    $distDir = Join-Path $RepoRoot 'dist'
    if (Test-Path -LiteralPath $distDir) {
        $match = Get-ChildItem -LiteralPath $distDir -Filter '*livetv-tv*androidTest*.apk' -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTimeUtc -Descending |
            Select-Object -First 1
        if ($match) {
            return $match.FullName
        }
    }
    throw "androidTest APK not found at '$RequestedPath' (nor in '$distDir'). Build it first with: pwsh -NoProfile -File scripts/build-remote.ps1 -Variant debug -Tasks :livetv-tv:assembleDebugAndroidTest"
}

function Get-ManifestPackageFromApkBytes {
    param([Parameter(Mandatory)][byte[]]$Bytes)

    if ($Bytes.Length -lt 8) {
        throw 'AndroidManifest.xml inside APK is too small.'
    }

    # Plain XML fallback (unlikely inside compiled APKs, handled safely).
    $head = [Text.Encoding]::UTF8.GetString($Bytes, 0, [Math]::Min(64, $Bytes.Length)).TrimStart()
    if ($head.StartsWith('<')) {
        [xml]$doc = [Text.Encoding]::UTF8.GetString($Bytes)
        if ($doc.manifest -and $doc.manifest.package) {
            return [string]$doc.manifest.package
        }
        throw 'Plain AndroidManifest.xml does not contain manifest/@package.'
    }

    # Android Binary XML (AXML): magic 0x00080003 (RES_XML_TYPE).
    $magic = [BitConverter]::ToUInt16($Bytes, 0)
    $headerSize = [BitConverter]::ToUInt16($Bytes, 2)
    if ($magic -ne 0x0003) {
        throw ("Unexpected AndroidManifest.xml binary header 0x{0:X4}" -f $magic)
    }

    $strings = [System.Collections.Generic.List[string]]::new()
    $pos = [int]$headerSize
    while ($pos + 8 -le $Bytes.Length) {
        $chunkType = [BitConverter]::ToUInt16($Bytes, $pos)
        $chunkHeaderSize = [BitConverter]::ToUInt16($Bytes, $pos + 2)
        $chunkSize = [BitConverter]::ToUInt32($Bytes, $pos + 4)
        if ($chunkSize -lt 8 -or ($pos + $chunkSize) -gt $Bytes.Length) {
            break
        }

        if ($chunkType -eq 0x0001) {
            # RES_STRING_POOL_TYPE
            $stringCount = [BitConverter]::ToUInt32($Bytes, $pos + 8)
            $flags = [BitConverter]::ToUInt32($Bytes, $pos + 16)
            $stringsStart = [BitConverter]::ToUInt32($Bytes, $pos + 20)
            $isUtf8 = ($flags -band 0x100) -ne 0
            $offsetsBase = $pos + $chunkHeaderSize
            $poolBase = $pos + [int]$stringsStart

            for ($i = 0; $i -lt $stringCount; $i++) {
                $strOff = [BitConverter]::ToUInt32($Bytes, $offsetsBase + ($i * 4))
                $p = $poolBase + [int]$strOff
                if ($isUtf8) {
                    $c1 = $Bytes[$p]; $p++
                    if (($c1 -band 0x80) -ne 0) { $p++ }
                    $bLen = [int]$Bytes[$p]; $p++
                    if (($bLen -band 0x80) -ne 0) {
                        $bLen = (($bLen -band 0x7F) -shl 8) -bor [int]$Bytes[$p]
                        $p++
                    }
                    $strings.Add([Text.Encoding]::UTF8.GetString($Bytes, $p, $bLen))
                }
                else {
                    $cLen = [int][BitConverter]::ToUInt16($Bytes, $p); $p += 2
                    if (($cLen -band 0x8000) -ne 0) {
                        $cLen = (($cLen -band 0x7FFF) -shl 16) -bor [int][BitConverter]::ToUInt16($Bytes, $p)
                        $p += 2
                    }
                    $strings.Add([Text.Encoding]::Unicode.GetString($Bytes, $p, $cLen * 2))
                }
            }
        }
        elseif ($chunkType -eq 0x0102) {
            # RES_XML_START_ELEMENT_TYPE
            $nameIdx = [BitConverter]::ToInt32($Bytes, $pos + 20)
            $attrStart = [BitConverter]::ToUInt16($Bytes, $pos + 24)
            $attrSize = [BitConverter]::ToUInt16($Bytes, $pos + 26)
            $attrCount = [BitConverter]::ToUInt16($Bytes, $pos + 28)
            $elemName = if ($nameIdx -ge 0 -and $nameIdx -lt $strings.Count) { $strings[$nameIdx] } else { '' }
            if ($elemName -eq 'manifest') {
                $attrBase = $pos + 16 + [int]$attrStart
                for ($a = 0; $a -lt $attrCount; $a++) {
                    $ao = $attrBase + ($a * [int]$attrSize)
                    if ($ao + 20 -gt $pos + $chunkSize) { break }
                    $attrNameIdx = [BitConverter]::ToInt32($Bytes, $ao + 4)
                    $attrRawValIdx = [BitConverter]::ToInt32($Bytes, $ao + 8)
                    $attrValType = $Bytes[$ao + 15]
                    $attrData = [BitConverter]::ToInt32($Bytes, $ao + 16)
                    $attrName = if ($attrNameIdx -ge 0 -and $attrNameIdx -lt $strings.Count) { $strings[$attrNameIdx] } else { '' }
                    if ($attrName -eq 'package') {
                        $valIdx = if ($attrRawValIdx -ge 0) { $attrRawValIdx } elseif ($attrValType -eq 0x03) { $attrData } else { -1 }
                        if ($valIdx -ge 0 -and $valIdx -lt $strings.Count) {
                            return $strings[$valIdx]
                        }
                    }
                }
            }
        }

        $pos += [int]$chunkSize
    }

    throw 'Could not locate manifest/@package in binary AndroidManifest.xml.'
}

function Resolve-ApkPackageName {
    param(
        [Parameter(Mandatory)][string]$RemoteApkPath,
        [Parameter(Mandatory)][string]$LocalApkPath
    )

    $remoteScript = @"
`$aapt = Get-ChildItem -Path '$BuildToolsRoot' -Filter 'aapt.exe' -Recurse -File -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending | Select-Object -First 1
if (-not `$aapt) {
    `$aapt = Get-ChildItem -Path '$BuildToolsRoot' -Filter 'aapt2.exe' -Recurse -File -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1
}
if (-not `$aapt) {
    Write-Output 'LIVETV_BADGING_NO_AAPT'
    exit 0
}
Write-Output ('LIVETV_AAPT_PATH=' + `$aapt.FullName)
Write-Output 'LIVETV_BADGING_START'
& `$aapt.FullName dump badging '$RemoteApkPath'
`$rc = `$LASTEXITCODE
Write-Output 'LIVETV_BADGING_END'
exit `$rc
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    $inBlock = $false
    foreach ($rawLine in $res.Output) {
        $line = ([string]$rawLine).TrimEnd("`r")
        if ($line -eq 'LIVETV_BADGING_START') { $inBlock = $true; continue }
        if ($line -eq 'LIVETV_BADGING_END') { $inBlock = $false; continue }
        if ($inBlock -and $line -match "package:\s*name='([^']+)'") {
            return [pscustomobject]@{
                Package = $Matches[1]
                Source  = 'aapt dump badging (emulator host)'
            }
        }
    }

    # Fallback: read AndroidManifest.xml directly from the APK archive.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($LocalApkPath)
    try {
        $entry = $zip.GetEntry('AndroidManifest.xml')
        if (-not $entry) {
            throw "AndroidManifest.xml not found inside '$LocalApkPath'."
        }
        $stream = $entry.Open()
        try {
            $ms = [IO.MemoryStream]::new()
            try {
                $stream.CopyTo($ms)
                $pkg = Get-ManifestPackageFromApkBytes -Bytes $ms.ToArray()
                return [pscustomobject]@{
                    Package = $pkg
                    Source  = 'AndroidManifest.xml (System.IO.Compression)'
                }
            }
            finally { $ms.Dispose() }
        }
        finally { $stream.Dispose() }
    }
    finally { $zip.Dispose() }
}

function Get-DiscoveredAndroidTestClasses {
    $root = Join-Path $RepoRoot 'livetv-tv\src\androidTest\kotlin'
    if (-not (Test-Path -LiteralPath $root)) {
        throw "androidTest source root not found: $root"
    }

    $found = [System.Collections.Generic.List[string]]::new()
    $files = Get-ChildItem -LiteralPath $root -Recurse -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Extension -in @('.kt', '.java') } |
        Sort-Object FullName

    foreach ($file in $files) {
        $content = Get-Content -LiteralPath $file.FullName -Raw
        if ($content -notmatch '(?m)@(?:org\.junit\.)?Test\b') { continue }
        $pkg = ''
        if ($content -match '(?m)^\s*package\s+([A-Za-z_][\w.]*)') {
            $pkg = $Matches[1]
        }
        $cls = ''
        if ($content -match '(?m)^\s*(?:(?:public|internal|open|final)\s+)*class\s+([A-Za-z_]\w*)') {
            $cls = $Matches[1]
        }
        if ($pkg -and $cls) {
            $found.Add("$pkg.$cls")
        }
    }

    return @($found | Sort-Object -Unique)
}

function Get-BootCompletedProp {
    $bootOut = Invoke-BoxBAdb -AdbArgs 'shell getprop sys.boot_completed' -AllowFailure
    $vals = @($bootOut -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^(0|1)$' })
    if ($vals.Count -eq 0) { return '' }
    return ($vals | Select-Object -Last 1)
}

function Wait-EmulatorBooted {
    param([int]$TimeoutSec)

    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
        $attached = $devicesOut -match "(?m)^$([regex]::Escape($Serial))\s+device\b"
        if ($attached) {
            $booted = Get-BootCompletedProp
            if ($booted -eq '1') {
                return $true
            }
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

function Get-StackHead {
    param([string]$Text, [int]$MaxLines = 6)

    if ([string]::IsNullOrWhiteSpace($Text)) { return @() }
    $lines = @($Text -split "`r?`n" | ForEach-Object { $_.TrimEnd("`r") } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    return @($lines | Select-Object -First $MaxLines)
}

function Parse-InstrumentationStream {
    param(
        [Parameter(Mandatory)][string[]]$Lines,
        [Parameter(Mandatory)][string]$RequestedClass,
        [bool]$TimedOut = $false,
        [int]$TimeoutSeconds = 120
    )

    $results = [System.Collections.Generic.List[psobject]]::new()
    $status = [ordered]@{}
    $instrResult = [ordered]@{}
    $lastSection = ''
    $lastKey = ''
    $instrCode = $null
    $numTestsDeclared = $null

    foreach ($raw in $Lines) {
        $line = ([string]$raw).TrimEnd("`r")
        if ($line -match '^INSTRUMENTATION_STATUS:\s*([^=]+)=(.*)$') {
            $lastSection = 'STATUS'
            $lastKey = $Matches[1].Trim()
            $status[$lastKey] = $Matches[2]
            continue
        }
        if ($line -match '^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$') {
            $code = [int]$Matches[1]
            $lastSection = ''
            $lastKey = ''

            if ($status.Contains('numtests') -and $status['numtests'] -match '^\d+$') {
                $numTestsDeclared = [int]$status['numtests']
            }

            # Status code 1 is test-start; 0=PASS, -1=ERROR, -2=FAILURE, -3=IGNORED, -4=ASSUMPTION_FAILURE.
            if ($code -ne 1) {
                $tClass = if ($status.Contains('class') -and -not [string]::IsNullOrWhiteSpace($status['class'])) { $status['class'].Trim() } else { $RequestedClass }
                $tName = if ($status.Contains('test') -and -not [string]::IsNullOrWhiteSpace($status['test'])) { $status['test'].Trim() } else { '(instrumentation)' }
                $outcome = switch ($code) {
                    0  { 'PASS' }
                    -3 { 'SKIP' }
                    default { 'FAIL' }
                }
                $stackText = ''
                if ($outcome -ne 'PASS') {
                    if ($status.Contains('stack') -and -not [string]::IsNullOrWhiteSpace($status['stack'])) {
                        $stackText = $status['stack']
                    }
                    elseif ($status.Contains('Error') -and -not [string]::IsNullOrWhiteSpace($status['Error'])) {
                        $stackText = $status['Error']
                    }
                    elseif ($status.Contains('stream') -and -not [string]::IsNullOrWhiteSpace($status['stream'])) {
                        $stackText = $status['stream']
                    }
                }
                $results.Add([pscustomobject]@{
                    Class      = $tClass
                    Test       = $tName
                    Status     = $outcome
                    Code       = $code
                    StackHead  = @(Get-StackHead -Text $stackText -MaxLines 6)
                })
            }

            $status = [ordered]@{}
            continue
        }
        if ($line -match '^INSTRUMENTATION_RESULT:\s*([^=]+)=(.*)$') {
            $lastSection = 'RESULT'
            $lastKey = $Matches[1].Trim()
            $instrResult[$lastKey] = $Matches[2]
            continue
        }
        if ($line -match '^INSTRUMENTATION_CODE:\s*(-?\d+)\s*$') {
            $instrCode = [int]$Matches[1]
            $lastSection = ''
            $lastKey = ''
            continue
        }

        if ($lastSection -eq 'STATUS' -and $lastKey) {
            $status[$lastKey] = $status[$lastKey] + "`n" + $line
        }
        elseif ($lastSection -eq 'RESULT' -and $lastKey) {
            $instrResult[$lastKey] = $instrResult[$lastKey] + "`n" + $line
        }
    }

    if ($TimedOut) {
        $results.Add([pscustomobject]@{
            Class      = $RequestedClass
            Test       = '(timeout)'
            Status     = 'FAIL'
            Code       = -99
            StackHead  = @("am instrument timed out after ${TimeoutSeconds}s")
        })
    }
    elseif ($results.Count -eq 0) {
        $errSource = @(
            $status['Error'],
            $instrResult['longMsg'],
            $instrResult['shortMsg'],
            $instrResult['stream']
        ) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -First 1
        $head = @(Get-StackHead -Text ([string]$errSource) -MaxLines 6)
        if ($head.Count -eq 0) {
            $head = @("No test results emitted (INSTRUMENTATION_CODE=$instrCode)")
        }
        $results.Add([pscustomobject]@{
            Class      = $RequestedClass
            Test       = '(runner)'
            Status     = 'FAIL'
            Code       = $(if ($null -ne $instrCode) { $instrCode } else { -1 })
            StackHead  = $head
        })
    }
    elseif (($instrResult.Contains('shortMsg') -and -not [string]::IsNullOrWhiteSpace($instrResult['shortMsg'])) -or
            ($null -ne $numTestsDeclared -and $results.Count -lt $numTestsDeclared)) {
        $errSource = @(
            $instrResult['longMsg'],
            $instrResult['shortMsg'],
            $instrResult['stream']
        ) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -First 1
        $head = @(Get-StackHead -Text ([string]$errSource) -MaxLines 6)
        if ($head.Count -eq 0) {
            $head = @("Incomplete instrumentation run: $($results.Count)/$numTestsDeclared test(s) completed")
        }
        $results.Add([pscustomobject]@{
            Class      = $RequestedClass
            Test       = '(incomplete-run)'
            Status     = 'FAIL'
            Code       = $(if ($null -ne $instrCode) { $instrCode } else { -1 })
            StackHead  = $head
        })
    }

    return [pscustomobject]@{
        Tests            = @($results)
        NumTestsDeclared = $numTestsDeclared
        InstrumentationCode = $instrCode
    }
}

function Invoke-InstrumentClass {
    param(
        [Parameter(Mandatory)][string]$Component,
        [Parameter(Mandatory)][string]$TestClass,
        [Parameter(Mandatory)][string]$TestPkg,
        [Parameter(Mandatory)][int]$TimeoutSec
    )

    $safeName = ($TestClass -replace '[^A-Za-z0-9_.-]', '_')
    $remoteOut = Join-Path $RemoteTmpDir "$safeName.out.txt"
    $remoteErr = Join-Path $RemoteTmpDir "$safeName.err.txt"

    $remoteScript = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
Remove-Item -LiteralPath '$remoteOut', '$remoteErr' -Force -ErrorAction SilentlyContinue
`$adbArgs = @('-s', '$Serial', 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class', '$TestClass', '$Component')
`$proc = Start-Process -FilePath '$AdbPath' -ArgumentList `$adbArgs -NoNewWindow -PassThru -RedirectStandardOutput '$remoteOut' -RedirectStandardError '$remoteErr'
`$deadline = (Get-Date).AddSeconds($TimeoutSec)
`$timedOut = `$false
while (-not `$proc.HasExited) {
    if ((Get-Date) -ge `$deadline) {
        `$timedOut = `$true
        try { `$proc.Kill() } catch { }
        & '$AdbPath' -s '$Serial' shell am force-stop '$TestPkg' | Out-Null
        break
    }
    Start-Sleep -Milliseconds 500
}
`$exitCode = if (`$timedOut) { 124 } else { `$proc.ExitCode }
Write-Output ('LIVETV_INSTRUMENT_TIMED_OUT=' + `$timedOut)
Write-Output ('LIVETV_INSTRUMENT_EXIT=' + `$exitCode)
Write-Output 'LIVETV_INSTRUMENT_START'
if (Test-Path -LiteralPath '$remoteOut') {
    Get-Content -LiteralPath '$remoteOut' | ForEach-Object { Write-Output `$_ }
}
if (Test-Path -LiteralPath '$remoteErr') {
    Get-Content -LiteralPath '$remoteErr' | ForEach-Object { Write-Output `$_ }
}
Write-Output 'LIVETV_INSTRUMENT_END'
exit 0
"@

    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    if ($res.ExitCode -ne 0) {
        throw "Failed to execute instrumentation for $TestClass on emulator host (ssh exit $($res.ExitCode))."
    }

    $timedOut = $false
    $inStream = $false
    $streamLines = [System.Collections.Generic.List[string]]::new()
    foreach ($rawLine in $res.Output) {
        $line = ([string]$rawLine).TrimEnd("`r")
        if ($line -eq 'LIVETV_INSTRUMENT_TIMED_OUT=True') { $timedOut = $true; continue }
        if ($line -eq 'LIVETV_INSTRUMENT_START') { $inStream = $true; continue }
        if ($line -eq 'LIVETV_INSTRUMENT_END') { $inStream = $false; continue }
        if ($inStream) {
            $streamLines.Add($line)
        }
    }

    return Parse-InstrumentationStream -Lines @($streamLines) -RequestedClass $TestClass -TimedOut $timedOut -TimeoutSeconds $TimeoutSec
}

New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null

try {
    # --- 1. Resolve APK + test class list locally before touching emulator host ------
    $resolvedApkPath = Resolve-AndroidTestApkPath -RequestedPath $LocalApk
    $apkFileName = [IO.Path]::GetFileName($resolvedApkPath)
    $apkBytes = (Get-Item -LiteralPath $resolvedApkPath).Length
    Add-StepLog "Resolved androidTest APK: $resolvedApkPath ($apkBytes bytes)."

    $targetClasses = if ($Classes.Count -gt 0) { @($Classes) } else { Get-DiscoveredAndroidTestClasses }
    if ($targetClasses.Count -eq 0) {
        throw 'No androidTest classes found under livetv-tv/src/androidTest/kotlin.'
    }
    Add-StepLog "Discovered $($targetClasses.Count) androidTest class(es): $($targetClasses -join ', ')."

    # --- 2. Ensure jl-tv emulator is attached and booted ---------------------
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices' -AllowFailure
    if ($devicesOut -notmatch "(?m)^$([regex]::Escape($Serial))\s+device\b") {
        if (-not (Test-Path -LiteralPath $EmulatorInvokePath)) {
            throw "Emulator '$Serial' is not attached and invoke script was not found at '$EmulatorInvokePath'."
        }
        Add-StepLog "Emulator '$Serial' not attached; starting via $EmulatorInvokePath start..."
        $startOut = & pwsh -NoProfile -NonInteractive -File $EmulatorInvokePath start -HostName $SshTarget 2>&1
        $startRc = $LASTEXITCODE
        if ($startRc -ne 0) {
            throw "Emulator start failed (exit $startRc): $(($startOut | Out-String).Trim())"
        }
    }

    if (-not (Wait-EmulatorBooted -TimeoutSec $BootTimeoutSeconds)) {
        throw "Emulator '$Serial' did not reach device + sys.boot_completed=1 within ${BootTimeoutSeconds}s."
    }
    Add-StepLog "Emulator '$Serial' attached and booted (sys.boot_completed=1)."

    # --- 3. Copy APK to emulator host temp, read package name, install -r -t ---------
    $mkRes = Invoke-BoxBPowerShell -ScriptText "New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null; exit 0"
    if ($mkRes.ExitCode -ne 0) {
        throw "Failed to create emulator host temp directory '$RemoteTmpDir'."
    }

    $remoteApkPath = Join-Path $RemoteTmpDir $apkFileName
    $remoteScpPath = $remoteApkPath.Replace('\', '/')
    & scp -o BatchMode=yes -q $resolvedApkPath "${SshTarget}:$remoteScpPath" 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "scp of '$resolvedApkPath' to '${SshTarget}:$remoteScpPath' failed (exit $LASTEXITCODE)."
    }
    Add-StepLog "Copied $apkFileName to emulator host ($remoteApkPath)."

    $pkgInfo = Resolve-ApkPackageName -RemoteApkPath $remoteApkPath -LocalApkPath $resolvedApkPath
    $testPackage = $pkgInfo.Package
    Add-StepLog "Resolved test APK package '$testPackage' via $($pkgInfo.Source)."

    $installOut = Invoke-BoxBAdb -AdbArgs "install -r -t '$remoteApkPath'" -AllowFailure
    if ($installOut -notmatch '\bSuccess\b') {
        $tail = ($installOut -split "`r?`n" | Where-Object { $_ -and $_ -notmatch 'post-quantum' } | Select-Object -Last 3) -join ' | '
        throw "adb install -r -t '$remoteApkPath' failed: $tail"
    }
    $installedTestPackage = $testPackage
    Add-StepLog "Installed $testPackage with 'adb install -r -t' (app data untouched; no pm clear)."

    # --- 4. Run am instrument -w -r for each androidTest class ---------------
    $component = "$testPackage/$RunnerClass"
    foreach ($cls in $targetClasses) {
        Add-StepLog "Running $component (-e class $cls)..."
        $parsed = Invoke-InstrumentClass -Component $component -TestClass $cls -TestPkg $testPackage -TimeoutSec $PerClassTimeoutSeconds
        foreach ($t in $parsed.Tests) {
            $testResults.Add($t)
            $line = "[livetv-uitests] {0,-4} {1}#{2}" -f $t.Status, $t.Class, $t.Test
            Write-Host $line
            foreach ($stackLine in $t.StackHead) {
                Write-Host "       $stackLine"
            }
        }
    }
}
catch {
    $abortMessage = $_.Exception.Message
    Add-StepLog "Aborted: $abortMessage"
}
finally {
    # --- 5. Uninstall test APK (never touch app data) & clean temp files -----
    if ($installedTestPackage) {
        try {
            Invoke-BoxBAdb -AdbArgs "shell am force-stop $installedTestPackage" -AllowFailure | Out-Null
            $uninstallOut = Invoke-BoxBAdb -AdbArgs "uninstall $installedTestPackage" -AllowFailure
            if ($uninstallOut -match '\bSuccess\b') {
                $uninstallStatus = "Success ($installedTestPackage)"
            }
            else {
                $uninstallStatus = "non-Success: $(($uninstallOut -split "`r?`n" | Where-Object { $_ -and $_ -notmatch 'post-quantum' } | Select-Object -Last 1))"
            }
            Add-StepLog "Uninstall $installedTestPackage -> $uninstallStatus"
        }
        catch {
            $uninstallStatus = "error: $($_.Exception.Message)"
            Add-StepLog "Uninstall $installedTestPackage failed: $($_.Exception.Message)"
        }
    }

    try {
        Invoke-BoxBPowerShell -ScriptText "Remove-Item -Recurse -Force -ErrorAction SilentlyContinue '$RemoteTmpDir'; exit 0" | Out-Null
    }
    catch { }
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir

    if (-not $KeepEmulator) {
        if (Test-Path -LiteralPath $EmulatorInvokePath) {
            Add-StepLog "Stopping emulator host emulator via $EmulatorInvokePath stop..."
            try {
                $stopOut = & pwsh -NoProfile -NonInteractive -File $EmulatorInvokePath stop -HostName $SshTarget 2>&1
                if ($LASTEXITCODE -eq 0) {
                    $emulatorStopStatus = 'stopped'
                    Add-StepLog 'Stopped emulator host emulator.'
                }
                else {
                    $emulatorStopStatus = "exit $LASTEXITCODE"
                    Add-StepLog "Emulator stop returned exit ${LASTEXITCODE}: $(($stopOut | Out-String).Trim())"
                }
            }
            catch {
                $emulatorStopStatus = "error: $($_.Exception.Message)"
                Add-StepLog "Emulator stop failed: $($_.Exception.Message)"
            }
        }
        else {
            $emulatorStopStatus = 'invoke.ps1 missing'
            Add-StepLog "Emulator invoke script not found at $EmulatorInvokePath; skipping stop."
        }
    }
    else {
        Add-StepLog 'Keeping emulator host emulator running (-KeepEmulator).'
    }

    # --- 6. Write evidence & print summary table -----------------------------
    $passedCount = @($testResults | Where-Object { $_.Status -eq 'PASS' }).Count
    $failedCount = @($testResults | Where-Object { $_.Status -eq 'FAIL' }).Count
    $skippedCount = @($testResults | Where-Object { $_.Status -eq 'SKIP' }).Count
    $totalCount = $testResults.Count
    $allPassed = (-not $abortMessage) -and ($totalCount -gt 0) -and ($failedCount -eq 0) -and ($skippedCount -eq 0) -and ($passedCount -eq $totalCount)
    $verdict = if ($allPassed) { 'PASS' } else { 'FAIL' }

    $report = [System.Collections.Generic.List[string]]::new()
    $report.Add('Gate 47 — :livetv-tv androidTest Compose UI tests (emulator host jl-tv emulator)')
    $report.Add("Timestamp: $(Get-Date -Format 'yyyy-MM-ddTHH:mm:ssK')")
    $report.Add("Serial:    $Serial ($SshTarget)")
    $report.Add("APK:       $(if ($resolvedApkPath) { $resolvedApkPath } else { $LocalApk })")
    $report.Add("Package:   $(if ($testPackage) { $testPackage } else { '(unresolved)' })")
    $report.Add("Runner:    $RunnerClass")
    $report.Add("Uninstall: $uninstallStatus")
    $report.Add("Emulator:  $emulatorStopStatus")
    if ($abortMessage) {
        $report.Add("Abort:     $abortMessage")
    }
    $report.Add('')
    $report.Add('Results:')
    $report.Add('STATUS | TEST')
    $report.Add('-------+----------------------------------------------------------------------')
    if ($testResults.Count -eq 0) {
        $report.Add('FAIL   | (no tests executed)')
    }
    else {
        foreach ($t in $testResults) {
            $report.Add(("{0,-6} | {1}#{2}" -f $t.Status, $t.Class, $t.Test))
            foreach ($s in $t.StackHead) {
                $report.Add("       |   $s")
            }
        }
    }
    $report.Add('')
    $report.Add("Summary: total=$totalCount passed=$passedCount failed=$failedCount skipped=$skippedCount verdict=$verdict")
    $report.Add('')
    $report.Add('Steps:')
    foreach ($st in $steps) {
        $report.Add("  - $st")
    }

    $evidenceDir = Split-Path -Parent $EvidencePath
    if ($evidenceDir) {
        New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
    }
    [IO.File]::WriteAllText($EvidencePath, ($report -join "`n") + "`n", [Text.UTF8Encoding]::new($false))

    Write-Host ''
    foreach ($line in $report) {
        Write-Host $line
    }
}

if (-not $abortMessage -and $testResults.Count -gt 0 -and
    @($testResults | Where-Object { $_.Status -ne 'PASS' }).Count -eq 0) {
    exit 0
}
exit 1
