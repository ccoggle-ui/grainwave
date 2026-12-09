#Requires -Version 7.0
<#
.SYNOPSIS
    Gate 9 (G0) functional QA script: sign in to Silo on emulator host Android TV emulator
    and play ~30s of a library item to verify upstream VOD playback.

.DESCRIPTION
    Drives the headless Android TV emulator on emulator host over ssh/adb using D-pad
    keyevents and uiautomator dumps. Reads credentials strictly from environment
    variables SILO_QA_USER and SILO_QA_PASSWORD, passing them over ssh stdin to
    adb shell stdin so secrets never appear on any command line or log.
#>
[CmdletBinding()]
param(
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [int]$PlaySeconds = 30,
    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence'),
    [switch]$NoClear,
    [switch]$ExpectSignInError,
    [string]$NegativeScreenshotPath = '',
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }),
    [string]$Serial = 'emulator-5554',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$PackageName = 'us.beaconops.grainwave'
$MainActivity = 'us.beaconops.grainwave/org.siloserver.silo.tv.MainTvActivity'
$RemoteTmpDir = 'C:\ci\outbox\grainwave\gate9-tmp'
$RemoteUiDump = '/sdcard/grainwave_gate9_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_gate9_screen.png'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-gate9-" + $PID)

$KEYCODE_DPAD_UP = 19
$KEYCODE_DPAD_DOWN = 20
$KEYCODE_DPAD_LEFT = 21
$KEYCODE_DPAD_RIGHT = 22
$KEYCODE_DPAD_CENTER = 23
$KEYCODE_BACK = 4
$KEYCODE_DEL = 67

$stepsTaken = [System.Collections.Generic.List[string]]::new()
$playbackStateLine = ''
$logcatExcerpt = '(not collected)'
$finalVerdict = 'FAIL'

function Add-StepLog {
    param([string]$Message)
    $stepsTaken.Add($Message)
    Write-Host "[gate9] $Message"
}

function Fail-Gate {
    param(
        [string]$Message,
        [int]$ExitCode = 1
    )
    Write-Error "[gate9] FAIL: $Message"
    throw [System.InvalidOperationException]::new($Message)
}

function ConvertTo-AdbInputTextEscaped {
    <#
    .SYNOPSIS
        Escapes arbitrary text for Android `input text` executed inside /system/bin/sh.
    #>
    param([Parameter(Mandatory)][string]$Text)

    if ($Text -match '[\r\n\0]') {
        throw 'Input text must not contain CR, LF, or NUL characters.'
    }
    # Android `input text` decodes %s as space; POSIX single quotes neutralize all
    # shell metacharacters except single quote itself (escaped as '\'' ).
    $withSpaces = $Text.Replace(' ', '%s')
    $posixQuoted = "'" + $withSpaces.Replace("'", "'\''") + "'"
    return $posixQuoted
}

function Invoke-BoxBPowerShell {
    param(
        [Parameter(Mandatory)][string]$ScriptText,
        [string]$StdinText = ''
    )

    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$ScriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))

    if ([string]::IsNullOrEmpty($StdinText)) {
        $output = & ssh -o BatchMode=yes $SshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
        $rc = $LASTEXITCODE
        return [pscustomobject]@{
            ExitCode = $rc
            Output   = ($output | Out-String).Trim()
        }
    }

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = 'ssh'
    $psi.Arguments = "-o BatchMode=yes $SshTarget `"powershell -NoProfile -NonInteractive -EncodedCommand $encoded`""
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $proc = [System.Diagnostics.Process]::Start($psi)
    try {
        $proc.StandardInput.Write($StdinText)
        if (-not $StdinText.EndsWith("`n")) {
            $proc.StandardInput.Write("`n")
        }
        $proc.StandardInput.Close()
        $stdout = $proc.StandardOutput.ReadToEnd()
        $stderr = $proc.StandardError.ReadToEnd()
        $proc.WaitForExit()
        $combined = ($stdout + "`n" + $stderr).Trim()
        return [pscustomobject]@{
            ExitCode = $proc.ExitCode
            Output   = $combined
        }
    }
    finally {
        $proc.Dispose()
    }
}

function Invoke-BoxBAdb {
    <#
    .SYNOPSIS
        Runs non-secret adb subcommands on emulator host. Never pass credentials here.
    #>
    param([Parameter(Mandatory)][string]$AdbArgs)

    $remoteScript = @"
& '$AdbPath' -s '$Serial' $AdbArgs
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    if ($res.ExitCode -ne 0) {
        throw "adb ($AdbArgs) failed (exit $($res.ExitCode)): $($res.Output)"
    }
    return $res.Output
}

function Invoke-AdbInputTextSecret {
    <#
    .SYNOPSIS
        Sends text to `adb shell input text` strictly via ssh stdin -> adb shell stdin.
        Neither the raw value nor the escaped command line ever appears in argv or logs.
    #>
    param([Parameter(Mandatory)][string]$Text)

    $escaped = ConvertTo-AdbInputTextEscaped -Text $Text
    $adbShellPayload = "input text $escaped`nexit`n"

    $remoteScript = @"
`$psi = New-Object System.Diagnostics.ProcessStartInfo
`$psi.FileName = '$AdbPath'
`$psi.Arguments = '-s $Serial shell'
`$psi.UseShellExecute = `$false
`$psi.RedirectStandardInput = `$true
`$psi.RedirectStandardOutput = `$true
`$psi.RedirectStandardError = `$true
`$p = [System.Diagnostics.Process]::Start(`$psi)
`$line = [Console]::In.ReadToEnd()
`$p.StandardInput.Write(`$line)
`$p.StandardInput.Close()
`$out = `$p.StandardOutput.ReadToEnd()
`$err = `$p.StandardError.ReadToEnd()
`$p.WaitForExit()
if (`$p.ExitCode -ne 0) {
    Write-Error "adb shell stdin input failed (exit `$(`$p.ExitCode))"
    exit `$p.ExitCode
}
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript -StdinText $adbShellPayload
    if ($res.ExitCode -ne 0) {
        throw "Failed to inject text via adb shell stdin (exit $($res.ExitCode))."
    }
}

function Send-KeyEvent {
    param([Parameter(Mandatory)][int]$KeyCode)
    Invoke-BoxBAdb -AdbArgs "shell input keyevent $KeyCode" | Out-Null
}

function Get-UiDumpXml {
    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $remotePull = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null
exit `$LASTEXITCODE
"@
    $localXml = Join-Path $LocalTmpDir 'ui.xml'
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/ui.xml'

    # The TV emulator answers "null root node returned by UiTestAutomationBridge"
    # while the app window is still coming up, so retry the dump for a bounded
    # wall-clock window instead of failing on the first attempt.
    $dumpRetryDelayMs = 3000
    $dumpDeadlineUtc = [DateTime]::UtcNow.AddSeconds(90)
    while ($true) {
        $res = Invoke-BoxBPowerShell -ScriptText $remotePull
        $nullRootNode = $res.Output -match 'null root node'
        $emptyDump = [string]::IsNullOrWhiteSpace($res.Output)
        if ($res.ExitCode -ne 0 -or $nullRootNode) {
            if (($nullRootNode -or $emptyDump) -and [DateTime]::UtcNow -lt $dumpDeadlineUtc) {
                Start-Sleep -Milliseconds $dumpRetryDelayMs
                continue
            }
            throw "uiautomator dump failed: $($res.Output)"
        }
        & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $localXml 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw "scp ui.xml from emulator host failed (exit $LASTEXITCODE)"
        }
        if ((Test-Path -LiteralPath $localXml) -and (Get-Item -LiteralPath $localXml).Length -gt 0) {
            break
        }
        Remove-Item -LiteralPath $localXml -Force -ErrorAction SilentlyContinue
        if ([DateTime]::UtcNow -ge $dumpDeadlineUtc) {
            throw "uiautomator dump failed: $($res.Output)"
        }
        Start-Sleep -Milliseconds $dumpRetryDelayMs
    }
    [xml]$xml = Get-Content -Raw -Encoding UTF8 $localXml
    return $xml
}

function Save-EmulatorScreenshot {
    param([Parameter(Mandatory)][string]$LocalPath)

    $dir = Split-Path -Parent $LocalPath
    if ($dir) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    $remotePng = Join-Path $RemoteTmpDir 'screen.png'
    $remoteCap = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
& '$AdbPath' -s '$Serial' shell screencap -p '$RemoteScreenshot' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteScreenshot' '$remotePng' | Out-Null
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteCap
    if ($res.ExitCode -ne 0) {
        throw "screencap failed: $($res.Output)"
    }
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/screen.png'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $LocalPath 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "scp screenshot from emulator host failed (exit $LASTEXITCODE)"
    }
}

function Get-UiNodes {
    param([Parameter(Mandatory)][xml]$Xml)
    return $Xml.SelectNodes('//node')
}

function Get-NodeSubtreeText {
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $parts = [System.Collections.Generic.List[string]]::new()
    if (-not [string]::IsNullOrWhiteSpace($Node.GetAttribute('text'))) {
        $parts.Add($Node.GetAttribute('text'))
    }
    if (-not [string]::IsNullOrWhiteSpace($Node.GetAttribute('content-desc'))) {
        $parts.Add($Node.GetAttribute('content-desc'))
    }
    foreach ($desc in $Node.SelectNodes('.//node')) {
        $t = $desc.GetAttribute('text')
        $cd = $desc.GetAttribute('content-desc')
        if (-not [string]::IsNullOrWhiteSpace($t)) { $parts.Add($t) }
        if (-not [string]::IsNullOrWhiteSpace($cd)) { $parts.Add($cd) }
    }
    return ($parts -join ' | ')
}

function Get-FocusedNode {
    param([Parameter(Mandatory)][xml]$Xml)
    return $Xml.SelectSingleNode('//node[@focused="true"]')
}

function Test-UiMatches {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Pattern,
        [switch]$FocusableOnly
    )
    $xpath = if ($FocusableOnly) { '//node[@focusable="true"]' } else { '//node' }
    foreach ($n in $Xml.SelectNodes($xpath)) {
        $t = $n.GetAttribute('text')
        $cd = $n.GetAttribute('content-desc')
        if ($t -match $Pattern -or $cd -match $Pattern) {
            return $n
        }
    }
    return $null
}

function Wait-UiCondition {
    param(
        [Parameter(Mandatory)][scriptblock]$Condition,
        [int]$TimeoutSeconds = 15,
        [int]$PollMs = 800,
        [string]$Description = 'UI state'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $lastXml = $null
    while ((Get-Date) -lt $deadline) {
        $lastXml = Get-UiDumpXml
        if (& $Condition $lastXml) {
            return $lastXml
        }
        Start-Sleep -Milliseconds $PollMs
    }
    throw "Timed out after ${TimeoutSeconds}s waiting for $Description"
}

function Move-FocusToNodeText {
    param(
        [Parameter(Mandatory)][int]$DirectionKey,
        [Parameter(Mandatory)][string]$TargetPattern,
        [int]$MaxMoves = 6,
        [string]$TargetName = $TargetPattern
    )
    for ($i = 0; $i -le $MaxMoves; $i++) {
        $xml = Get-UiDumpXml
        $focused = Get-FocusedNode -Xml $xml
        if ($focused) {
            $summary = Get-NodeSubtreeText -Node $focused
            if ($summary -match $TargetPattern) {
                return $xml
            }
        }
        if ($i -lt $MaxMoves) {
            Send-KeyEvent -KeyCode $DirectionKey
            Start-Sleep -Milliseconds 350
        }
    }
    throw "Could not move D-pad focus to '$TargetName' within $MaxMoves moves."
}

function Get-AppPid {
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' shell pidof $PackageName; exit 0"
    $pidText = $res.Output.Trim()
    if ($pidText -match '^\d+') {
        return ($pidText -split '\s+')[0]
    }
    return $null
}

function Get-MediaSessionInfo {
    $raw = Invoke-BoxBAdb -AdbArgs 'shell dumpsys media_session'
    $lines = $raw -split "`r?`n"
    $allPlaybackStateLines = @($lines | Where-Object { $_ -match 'state=PlaybackState' } | ForEach-Object { $_.Trim() })

    $inAppSession = $false
    $appPlaybackLines = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $lines) {
        if ($line -match '^\s{4}\S' -and $line -notmatch '^\s{6}') {
            $inAppSession = $false
        }
        if ($line -match [regex]::Escape($PackageName)) {
            $inAppSession = $true
        }
        if ($inAppSession -and $line -match 'state=PlaybackState') {
            $appPlaybackLines.Add($line.Trim())
        }
    }

    $playingLine = $appPlaybackLines | Where-Object { $_ -match 'state=(PLAYING\(3\)|3\b)' } | Select-Object -First 1
    if (-not $playingLine) {
        $playingLine = $allPlaybackStateLines | Where-Object { $_ -match 'state=(PLAYING\(3\)|3\b)' } | Select-Object -First 1
    }

    return [pscustomobject]@{
        IsPlaying            = [bool]$playingLine
        PlayingLine          = $playingLine
        AppPlaybackLines     = $appPlaybackLines
        AllPlaybackStateLines = $allPlaybackStateLines
    }
}

function Get-FilteredLogcat {
    param(
        [string]$AppPid,
        [string]$UserSecret,
        [string]$PasswordSecret
    )
    $pidArg = if ($AppPid) { "--pid=$AppPid" } else { '' }
    $cmd = if ($pidArg) {
        "shell logcat -d $pidArg *:E"
    } else {
        "shell logcat -d -b crash *:E"
    }
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' $cmd; exit 0"
    $lines = $res.Output -split "`r?`n"
    if (-not $AppPid) {
        $lines = $lines | Where-Object { $_ -match [regex]::Escape($PackageName) -or $_ -match 'FATAL EXCEPTION' }
    }
    $scrubbed = foreach ($line in $lines) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        $safe = $line
        if (-not [string]::IsNullOrEmpty($UserSecret)) {
            $safe = $safe.Replace($UserSecret, '[REDACTED_USER]')
        }
        if (-not [string]::IsNullOrEmpty($PasswordSecret)) {
            $safe = $safe.Replace($PasswordSecret, '[REDACTED_PASSWORD]')
        }
        $safe
    }
    if (-not $scrubbed -or $scrubbed.Count -eq 0) {
        return '(no ERROR/FATAL logcat lines for package)'
    }
    return (($scrubbed | Select-Object -Last 60) -join "`n")
}

function Write-VodEvidenceFile {
    param(
        [Parameter(Mandatory)][string]$Path,
        [Parameter(Mandatory)][string[]]$Steps,
        [string]$PlaybackLine,
        [string]$LogcatText,
        [Parameter(Mandatory)][string]$Verdict
    )
    $dir = Split-Path -Parent $Path
    if ($dir) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    $sb = [System.Text.StringBuilder]::new()
    [void]$sb.AppendLine('Steps taken:')
    foreach ($s in $Steps) {
        [void]$sb.AppendLine("- $s")
    }
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('PlaybackState:')
    [void]$sb.AppendLine($(if ($PlaybackLine) { $PlaybackLine } else { '(none captured)' }))
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('Logcat excerpt (ERROR/FATAL for us.beaconops.grainwave; logcat cleared before credential entry, filtered by --pid and *:E, and scrubbed for env secret strings; framework/third-party error messages outside exact secret match cannot be statically guaranteed absent):')
    [void]$sb.AppendLine($LogcatText)
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine($Verdict)
    [IO.File]::WriteAllText($Path, $sb.ToString(), [Text.Encoding]::UTF8)
}

$qaUser = $env:SILO_QA_USER
$qaPassword = $env:SILO_QA_PASSWORD
if ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword)) {
    [Console]::Error.WriteLine('[gate9] FAIL: SILO_QA_USER and SILO_QA_PASSWORD environment variables must both be set.')
    exit 2
}

New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null

$scriptExitCode = 0
$appPid = $null

try {
    # 1. Verify emulator and package
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices'
    if ($devicesOut -notmatch "(?m)^$([regex]::Escape($Serial))\s+device\b") {
        Fail-Gate "Emulator '$Serial' is not attached in 'device' state on $SshTarget. Start it with <emulator-invoke-script> start."
    }
    $pkgOut = Invoke-BoxBAdb -AdbArgs "shell pm list packages $PackageName"
    if ($pkgOut -notmatch "package:$([regex]::Escape($PackageName))\b") {
        Fail-Gate "Package '$PackageName' is not installed on $Serial."
    }
    Add-StepLog "Verified emulator $Serial attached and package $PackageName installed."

    # 2. Reset & launch app
    Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" | Out-Null
    if (-not $NoClear) {
        Invoke-BoxBAdb -AdbArgs "shell pm clear $PackageName" | Out-Null
        Add-StepLog "Force-stopped and cleared app data for $PackageName."
    } else {
        Add-StepLog "Force-stopped $PackageName (-NoClear specified; app data preserved)."
    }

    Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null
    $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity"
    if ($startOut -match 'Status:\s*ok') {
        Add-StepLog "am start -W reported Status: ok for $MainActivity."
    } else {
        # On a loaded emulator a cold start can report 'Status: timeout' after ~11s even
        # though the activity does come up, so confirm the resume state before failing.
        $launchConfirmed = $false
        $pollLine = ''
        $pollDeadline = (Get-Date).AddSeconds(60)
        while ((Get-Date) -lt $pollDeadline) {
            Start-Sleep -Seconds 3
            try {
                $activityDump = Invoke-BoxBAdb -AdbArgs 'shell dumpsys activity activities'
            } catch {
                continue
            }
            $pollLine = (@($activityDump -split "`r?`n" | Where-Object {
                $_ -match 'mResumedActivity|topResumedActivity' -and $_ -match [regex]::Escape($PackageName)
            }) | Select-Object -First 1)
            if ($pollLine) {
                $launchConfirmed = $true
                break
            }
        }
        if (-not $launchConfirmed) {
            Fail-Gate "Failed to launch $MainActivity ($startOut)."
        }
        Add-StepLog "am start -W did not report 'Status: ok'; launch confirmed via dumpsys activity: $($pollLine.Trim())"
    }
    Start-Sleep -Seconds 3
    $appPid = Get-AppPid
    if (-not $appPid) {
        Fail-Gate "$PackageName process not running after launch."
    }
    Add-StepLog "Launched $MainActivity (pid=$appPid)."

    # 3. Onboarding -> Enter server address
    $xml = Wait-UiCondition -TimeoutSeconds 20 -Description 'onboarding or sign-in screen' -Condition {
        param($x)
        (Test-UiMatches $x 'Enter server address') -or
        (Test-UiMatches $x 'Enter your\s+server address') -or
        (Test-UiMatches $x 'Sign in with a password') -or
        (Test-UiMatches $x 'Username')
    }

    if (Test-UiMatches $xml 'Enter server address') {
        Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_DOWN -TargetPattern 'Enter server address' -MaxMoves 4 -TargetName 'Enter server address' | Out-Null
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
        $xml = Wait-UiCondition -TimeoutSeconds 10 -Description 'server address entry screen' -Condition {
            param($x)
            [bool](Test-UiMatches $x 'Enter your\s+server address')
        }
        Add-StepLog 'Selected "Enter server address" on onboarding screen.'
    }

    # 4. Enter server URL & connect (if still on server setup)
    if (Test-UiMatches $xml 'Enter your\s+server address') {
        $urlEdit = $xml.SelectSingleNode('//node[@class="android.widget.EditText"]')
        if (-not $urlEdit) {
            Fail-Gate 'Server URL EditText not found on server setup screen.'
        }
        if ($urlEdit.GetAttribute('focused') -ne 'true') {
            Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_UP -TargetPattern 'media\.example\.com|server' -MaxMoves 4 -TargetName 'Server URL field' | Out-Null
        }
        $existingUrl = $urlEdit.GetAttribute('text')
        if (-not [string]::IsNullOrEmpty($existingUrl)) {
            for ($k = 0; $k -lt ($existingUrl.Length + 4); $k++) {
                Send-KeyEvent -KeyCode $KEYCODE_DEL
            }
        }
        Invoke-AdbInputTextSecret -Text $ServerUrl
        Start-Sleep -Milliseconds 800

        $xmlAfterUrl = Get-UiDumpXml
        $urlEditAfter = $xmlAfterUrl.SelectSingleNode('//node[@class="android.widget.EditText"]')
        if (-not $urlEditAfter -or $urlEditAfter.GetAttribute('text') -ne $ServerUrl) {
            Fail-Gate "Server URL field did not accept expected URL '$ServerUrl'."
        }

        Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_DOWN -TargetPattern '^Connect$' -MaxMoves 5 -TargetName 'Connect button' | Out-Null
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
        Add-StepLog "Entered server URL ($ServerUrl) and pressed Connect."

        $xml = Wait-UiCondition -TimeoutSeconds 15 -Description 'cleartext dialog or sign-in screen' -Condition {
            param($x)
            (Test-UiMatches $x 'Connect without encryption\?') -or
            (Test-UiMatches $x 'Sign in with a password') -or
            (Test-UiMatches $x 'Sign in with\s+a password') -or
            (Test-UiMatches $x '^Username$') -or
            (Test-UiMatches $x 'Error:|Could not|Unable to|unreachable')
        }

        if (Test-UiMatches $xml 'Connect without encryption\?') {
            Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_RIGHT -TargetPattern '^Connect$' -MaxMoves 3 -TargetName 'Cleartext Connect button' | Out-Null
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
            Add-StepLog 'Confirmed cleartext HTTP connection dialog.'
            $xml = Wait-UiCondition -TimeoutSeconds 15 -Description 'sign-in screen after server connect' -Condition {
                param($x)
                (Test-UiMatches $x 'Sign in with a password') -or
                (Test-UiMatches $x 'Sign in with\s+a password') -or
                (Test-UiMatches $x '^Username$') -or
                (Test-UiMatches $x 'Error:|Could not|Unable to|unreachable')
            }
        }

        if ((Test-UiMatches $xml 'Enter your\s+server address') -and (Test-UiMatches $xml 'Error:|Could not|Unable to|unreachable')) {
            $errNode = Test-UiMatches $xml 'Error:|Could not|Unable to|unreachable'
            Fail-Gate "Server connection failed: $($errNode.GetAttribute('text')) $($errNode.GetAttribute('content-desc'))"
        }
    }

    # 5. Device code screen -> Sign in with a password
    if (Test-UiMatches $xml 'Sign in with a password') {
        Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_DOWN -TargetPattern 'Sign in with a password' -MaxMoves 4 -TargetName 'Sign in with a password' | Out-Null
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
        $xml = Wait-UiCondition -TimeoutSeconds 10 -Description 'username/password form' -Condition {
            param($x)
            [bool]($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]'))
        }
        Add-StepLog 'Opened password sign-in form.'
    }

    # Verify we are on the password form
    $pwField = $xml.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')
    if (-not $pwField) {
        Fail-Gate 'Password EditText not found on sign-in screen.'
    }

    # Clear logcat immediately prior to typing credentials
    Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null

    # Focus Username EditText (non-password EditText)
    $userField = $xml.SelectSingleNode('//node[@class="android.widget.EditText" and @password="false"]')
    if (-not $userField) {
        Fail-Gate 'Username EditText not found on sign-in screen.'
    }
    if ($userField.GetAttribute('focused') -ne 'true') {
        Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_UP -TargetPattern 'Username' -MaxMoves 4 -TargetName 'Username field' | Out-Null
    }
    Invoke-AdbInputTextSecret -Text $qaUser
    Start-Sleep -Milliseconds 400

    # Move down to Password EditText and verify focus landed on password="true"
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
    Start-Sleep -Milliseconds 400
    $xmlPw = Get-UiDumpXml
    $focusedPw = $xmlPw.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true" and @focused="true"]')
    if (-not $focusedPw) {
        Fail-Gate 'Focus did not land on Password EditText after DPAD_DOWN from Username.'
    }
    Invoke-AdbInputTextSecret -Text $qaPassword
    Start-Sleep -Milliseconds 400

    # DPAD_DOWN from Password lands on "Use your phone instead" due to horizontal width overlap;
    # navigate DPAD_LEFT until "Sign in" is focused.
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
    Start-Sleep -Milliseconds 400
    Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_LEFT -TargetPattern '^Sign in$' -MaxMoves 4 -TargetName 'Sign in button' | Out-Null
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
    Add-StepLog 'Entered credentials from SILO_QA_USER/SILO_QA_PASSWORD via stdin and submitted Sign in.'

    # 6. Wait for post-login transition or error
    $postLoginXml = Wait-UiCondition -TimeoutSeconds 20 -Description 'sign-in result (home, profile picker, or error)' -Condition {
        param($x)
        (Test-UiMatches $x '^Error:') -or
        (Test-UiMatches $x 'Incorrect username or password') -or
        (Test-UiMatches $x "Who['’]s watching|Signed in as|Manage profiles") -or
        ((Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$'))
    }

    $signInErrNode = Test-UiMatches $postLoginXml '^Error:|Incorrect username or password'
    if ($signInErrNode) {
        $errMsg = Get-NodeSubtreeText -Node $signInErrNode
        $pidNow = Get-AppPid
        if (-not $pidNow) {
            Fail-Gate "App crashed after sign-in attempt ($errMsg)."
        }
        if ($ExpectSignInError) {
            if ($NegativeScreenshotPath) {
                Save-EmulatorScreenshot -LocalPath $NegativeScreenshotPath
            }
            Add-StepLog "Negative test verified: app remained alive (pid=$pidNow) on sign-in screen with error: $errMsg"
            $finalVerdict = 'PASS'
            return
        }
        Fail-Gate "Sign-in rejected by server: $errMsg"
    }

    if ($ExpectSignInError) {
        Fail-Gate 'Expected sign-in error for negative test, but no error was shown.'
    }

    # Handle Profile Selection if shown
    if (Test-UiMatches $postLoginXml "Who['’]s watching|Signed in as|Manage profiles") {
        Add-StepLog 'Profile selection screen displayed; selecting first profile.'
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
        $postLoginXml = Wait-UiCondition -TimeoutSeconds 20 -Description 'Home screen after profile selection' -Condition {
            param($x)
            (Test-UiMatches $x 'Search') -and (Test-UiMatches $x '^Home$')
        }
    }

    if (-not ((Test-UiMatches $postLoginXml 'Search') -and (Test-UiMatches $postLoginXml '^Home$'))) {
        Fail-Gate 'Did not reach Home screen after sign-in.'
    }

    Start-Sleep -Seconds 3
    $signinPng = Join-Path $EvidenceDir 'task-9-silo-livetv-signin.png'
    Save-EmulatorScreenshot -LocalPath $signinPng
    Add-StepLog "Reached Home screen and saved $signinPng."

    # 7. Open first library item (if Home empty, switch to first library tab)
    $homeXml = Get-UiDumpXml
    if (Test-UiMatches $homeXml 'Nothing to watch yet|Refresh') {
        Add-StepLog 'Home has no items; opening first media library tab from top bar.'
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP
        Start-Sleep -Milliseconds 500
        # Move right past Home to first library tab (before For You / Calendar)
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT
        Start-Sleep -Milliseconds 400
        $tabXml = Get-UiDumpXml
        $focusedTab = Get-FocusedNode -Xml $tabXml
        $tabLabel = if ($focusedTab) { Get-NodeSubtreeText -Node $focusedTab } else { '' }
        if ($tabLabel -match 'For You|Calendar') {
            Fail-Gate 'No media library tab found next to Home on empty Home screen.'
        }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
        Start-Sleep -Seconds 2
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN
        Start-Sleep -Milliseconds 600
        Add-StepLog "Navigated to library tab ($tabLabel) and focused first item."
    }

    # Open the focused library item
    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
    Add-StepLog 'Opened first library item.'

    # Check whether playback started directly or item detail opened
    $deadlineDetail = (Get-Date).AddSeconds(12)
    $startedDirectly = $false
    while ((Get-Date) -lt $deadlineDetail) {
        $ms = Get-MediaSessionInfo
        if ($ms.IsPlaying) {
            $startedDirectly = $true
            break
        }
        $detailXml = Get-UiDumpXml
        $focusedDetail = Get-FocusedNode -Xml $detailXml
        $focusedText = if ($focusedDetail) { Get-NodeSubtreeText -Node $focusedDetail } else { '' }
        if ($focusedText -match '^(Play|Resume)\b' -or (Test-UiMatches $detailXml '^(Play|Resume)(\s|$)')) {
            if ($focusedText -notmatch '^(Play|Resume)\b') {
                Move-FocusToNodeText -DirectionKey $KEYCODE_DPAD_UP -TargetPattern '^(Play|Resume)\b' -MaxMoves 4 -TargetName 'Play/Resume button' | Out-Null
            }
            Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER
            Add-StepLog 'Pressed Play/Resume on item detail screen.'
            break
        }
        Start-Sleep -Milliseconds 700
    }

    # 8. Wait for PLAYING state, sustain for $PlaySeconds, verify PlaybackState=3
    $playDeadline = (Get-Date).AddSeconds(25)
    $reachedPlaying = $startedDirectly
    while (-not $reachedPlaying -and (Get-Date) -lt $playDeadline) {
        $ms = Get-MediaSessionInfo
        if ($ms.IsPlaying) {
            $reachedPlaying = $true
            break
        }
        Start-Sleep -Seconds 1
    }
    if (-not $reachedPlaying) {
        Fail-Gate 'MediaSession never entered PLAYING (state=3) within 25s.'
    }
    Add-StepLog "Playback reached PLAYING; waiting ${PlaySeconds}s."

    Start-Sleep -Seconds $PlaySeconds

    $msAfter = Get-MediaSessionInfo
    if (-not $msAfter.IsPlaying) {
        $observed = ($msAfter.AllPlaybackStateLines -join '; ')
        Fail-Gate "MediaSession was not PLAYING (state=3) after ${PlaySeconds}s (observed: $observed)."
    }
    $playbackStateLine = $msAfter.PlayingLine
    Add-StepLog "Verified PlaybackState after ${PlaySeconds}s: $playbackStateLine"

    $vodPng = Join-Path $EvidenceDir 'task-9-silo-livetv-vod.png'
    Save-EmulatorScreenshot -LocalPath $vodPng
    Add-StepLog "Saved playback screenshot $vodPng."

    $finalVerdict = 'PASS'
}
catch {
    $scriptExitCode = 1
    $finalVerdict = 'FAIL'
    Add-StepLog "Aborted with error: $($_.Exception.Message)"
}
finally {
    if (-not $appPid) {
        $appPid = Get-AppPid
    }
    $logcatExcerpt = Get-FilteredLogcat -AppPid $appPid -UserSecret $qaUser -PasswordSecret $qaPassword

    if (-not $ExpectSignInError) {
        $vodTxt = Join-Path $EvidenceDir 'task-9-silo-livetv-vod.txt'
        Write-VodEvidenceFile -Path $vodTxt -Steps $stepsTaken.ToArray() -PlaybackLine $playbackStateLine -LogcatText $logcatExcerpt -Verdict $finalVerdict
        Write-Host "[gate9] Wrote evidence to $vodTxt ($finalVerdict)"
    }

    # Cleanup remote and local temp artifacts
    Invoke-BoxBPowerShell -ScriptText @"
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' '$RemoteScreenshot' 2>`$null | Out-Null
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue '$RemoteTmpDir'
exit 0
"@ | Out-Null
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir
}

exit $scriptExitCode
