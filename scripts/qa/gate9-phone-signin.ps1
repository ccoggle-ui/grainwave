#Requires -Version 7.0
<#
.SYNOPSIS
    Gate 9 (G0) functional QA script: sign in to Silo on emulator host Android phone emulator
    and play ~30s of a library item to verify upstream VOD playback.

.DESCRIPTION
    Drives the headless Android phone emulator on emulator host over ssh/adb using touch
    taps derived from uiautomator dumps. Reads credentials strictly from environment
    variables SILO_QA_USER and SILO_QA_PASSWORD, passing them over ssh stdin to
    adb shell stdin so secrets never appear on any command line or log.

    -ResumeSignedIn starts from the emulator's current state: it never force-stops,
    never clears app data, never touches the server and never types credentials
    (SILO_QA_USER/SILO_QA_PASSWORD are not required). Use it to re-run only the
    post-login half (onboarding tour dismissal, profile picker, Home, first item,
    Play, PLAYING verification, evidence) against an already signed-in device.
#>
[CmdletBinding()]
param(
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [string]$Serial = 'emulator-5556',
    [int]$PlaySeconds = 30,
    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence'),
    [switch]$NoClear,
    [switch]$ResumeSignedIn,
    [switch]$ExpectSignInError,
    [string]$NegativeScreenshotPath = '',
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }),
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$PackageName = 'us.beaconops.grainwave'
$MainActivity = 'us.beaconops.grainwave/org.siloserver.silo.android.MainActivity'
$RemoteTmpDir = 'C:\ci\outbox\grainwave\gate9-phone-tmp'
$RemoteUiDump = '/sdcard/grainwave_gate9_phone_ui.xml'
$RemoteScreenshot = '/sdcard/grainwave_gate9_phone_screen.png'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-gate9-phone-" + $PID)

$KEYCODE_DEL = 67

$signInErrPattern = '^Error:|Incorrect username or password|Invalid username or password|That sign-in didn.t work|Unable to sign in|couldn.t sign'

$stepsTaken = [System.Collections.Generic.List[string]]::new()
$playbackStateLine = ''
$logcatExcerpt = '(not collected)'
$finalVerdict = 'FAIL'

function Add-StepLog {
    param([string]$Message)
    $stepsTaken.Add($Message)
    Write-Host "[gate9-phone] $Message"
}

function Fail-Gate {
    param([string]$Message)
    Write-Error "[gate9-phone] FAIL: $Message"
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

function Get-UiDumpXml {
    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $remotePull = @"
New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null
& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null
exit `$LASTEXITCODE
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remotePull
    if ($res.ExitCode -ne 0) {
        throw "uiautomator dump failed: $($res.Output)"
    }
    $localXml = Join-Path $LocalTmpDir 'ui.xml'
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/ui.xml'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $localXml 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "scp ui.xml from emulator host failed (exit $LASTEXITCODE)"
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

function Get-BoundsRect {
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $b = $Node.GetAttribute('bounds')
    if ($b -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        throw "Unexpected node bounds format: '$b'"
    }
    $x1 = [int]$Matches[1]
    $y1 = [int]$Matches[2]
    $x2 = [int]$Matches[3]
    $y2 = [int]$Matches[4]
    return [pscustomobject]@{
        X1 = $x1; Y1 = $y1; X2 = $x2; Y2 = $y2
        CenterX = [int](($x1 + $x2) / 2)
        CenterY = [int](($y1 + $y2) / 2)
    }
}

function Get-ClickableTarget {
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $curr = $Node
    while ($curr -and $curr -is [System.Xml.XmlElement] -and $curr.Name -eq 'node') {
        if ($curr.GetAttribute('clickable') -eq 'true') {
            return $curr
        }
        $curr = $curr.ParentNode
    }
    return $null
}

function Invoke-TapNode {
    param([Parameter(Mandatory)][System.Xml.XmlElement]$Node)
    $target = Get-ClickableTarget -Node $Node
    if (-not $target) {
        $target = $Node
    }
    $rect = Get-BoundsRect -Node $target
    Invoke-BoxBAdb -AdbArgs "shell input tap $($rect.CenterX) $($rect.CenterY)" | Out-Null
    return $rect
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

function Test-UiMatches {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Pattern,
        [switch]$ClickableOnly
    )
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        $cd = $n.GetAttribute('content-desc')
        if ($t -match $Pattern -or $cd -match $Pattern) {
            if ($ClickableOnly) {
                $clickTarget = Get-ClickableTarget -Node $n
                if (-not $clickTarget) { continue }
                return $clickTarget
            }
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
    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml
        if (& $Condition $xml) {
            return $xml
        }
        Start-Sleep -Milliseconds $PollMs
    }
    throw "Timed out after ${TimeoutSeconds}s waiting for $Description"
}

function Test-OnboardingTourVisible {
    <#
    .SYNOPSIS
        Detects the app's first-run onboarding tour: a pager card with 7 page dots,
        a "Skip" button top-right and a "Show me" button at the bottom.
    #>
    param([Parameter(Mandatory)][xml]$Xml)

    $skip = $Xml.SelectSingleNode('//node[@text="Skip" or @content-desc="Skip"]')
    if (-not $skip) {
        return $false
    }
    $showMe = $Xml.SelectSingleNode('//node[@text="Show me" or @content-desc="Show me"]')
    return [bool]$showMe
}

function Wait-PostLoginScreen {
    <#
    .SYNOPSIS
        Waits for a post-login destination (Home, profile picker) or a sign-in error,
        dismissing the first-run onboarding tour and any other blocking prompt on the
        way. Returns the XML of the first recognized destination screen.
    #>
    param(
        [int]$TimeoutSeconds = 45,
        [int]$PollMs = 900,
        [string]$Description = 'post-login screen (home, profile picker, onboarding tour, or error)'
    )

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $tourSkipped = $false
    $dismissals = 0

    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml

        if (Test-UiMatches $xml $script:signInErrPattern) {
            return [pscustomobject]@{ Xml = $xml; TourSkipped = $tourSkipped; Dismissals = $dismissals }
        }
        if (Test-UiMatches $xml "Who['’]s watching|Signed in as|Manage profiles") {
            return [pscustomobject]@{ Xml = $xml; TourSkipped = $tourSkipped; Dismissals = $dismissals }
        }
        if ((Test-UiMatches $xml '^Home$') -and (Test-UiMatches $xml '^Libraries$')) {
            return [pscustomobject]@{ Xml = $xml; TourSkipped = $tourSkipped; Dismissals = $dismissals }
        }

        if (Test-OnboardingTourVisible -Xml $xml) {
            $skipNode = Test-UiMatches $xml '^Skip$'
            if (-not $skipNode) {
                $skipNode = $xml.SelectSingleNode('//node[@content-desc="Skip"]')
            }
            if (-not $skipNode) {
                throw 'Onboarding tour detected but its Skip button could not be located.'
            }
            $rect = Invoke-TapNode -Node $skipNode
            $tourSkipped = $true
            Add-StepLog "First-run onboarding tour detected; tapped Skip at ($($rect.CenterX),$($rect.CenterY))."
            Start-Sleep -Milliseconds 1500
            continue
        }

        # Post-tour confirmation or a system permission prompt can sit between the tour and Home.
        $allowBtn = $xml.SelectSingleNode('//node[@resource-id="com.android.permissioncontroller:id/permission_allow_button"]')
        if ($allowBtn) {
            $rect = Invoke-TapNode -Node $allowBtn
            $dismissals++
            Add-StepLog "Tapped Allow on system permission prompt ($($rect.CenterX),$($rect.CenterY))."
            Start-Sleep -Milliseconds 1000
            continue
        }

        $confirmNode = $null
        foreach ($pattern in @('^Skip$', '^Got it$', '^Done$', '^No thanks$', '^Not now$', '^Maybe later$')) {
            $confirmNode = Test-UiMatches $xml $pattern -ClickableOnly
            if ($confirmNode) { break }
        }
        if ($confirmNode) {
            $label = Get-NodeSubtreeText -Node $confirmNode
            $rect = Invoke-TapNode -Node $confirmNode
            $dismissals++
            Add-StepLog "Dismissed post-login prompt '$label' ($($rect.CenterX),$($rect.CenterY))."
            Start-Sleep -Milliseconds 1000
            continue
        }

        Start-Sleep -Milliseconds $PollMs
    }

    throw "Timed out after ${TimeoutSeconds}s waiting for $Description"
}

function Find-FirstMediaCardNode {
    param([Parameter(Mandatory)][xml]$Xml)
    foreach ($n in $Xml.SelectNodes('//node[@clickable="true"]')) {
        $rect = Get-BoundsRect -Node $n
        # Exclude top chrome (y < 280) and bottom navigation bar (y > 2050)
        if ($rect.CenterY -lt 280 -or $rect.CenterY -gt 2050) {
            continue
        }
        $summary = Get-NodeSubtreeText -Node $n
        if ([string]::IsNullOrWhiteSpace($summary)) {
            continue
        }
        if ($summary -match '^(Explore all|Refresh|Retry|Search|Home|Libraries|For You|Calendar|Downloads|Sort|Filter|All)$') {
            continue
        }
        # Media cards typically have meaningful height (>= 120px) compared to chip/tab pills
        if (($rect.Y2 - $rect.Y1) -ge 120) {
            return $n
        }
    }
    return $null
}

function Get-AppPid {
    $res = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' shell pidof $PackageName; exit 0"
    # ssh banner/warning lines arrive on stderr and are merged into the output, so match any
    # line that consists solely of pids rather than anchoring on the start of the output.
    $pidLine = $res.Output -split "`r?`n" | Where-Object { $_ -match '^\s*\d+(\s+\d+)*\s*$' } | Select-Object -Last 1
    if ($pidLine) {
        return ($pidLine.Trim() -split '\s+')[0]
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
        IsPlaying             = [bool]$playingLine
        PlayingLine           = $playingLine
        AppPlaybackLines      = $appPlaybackLines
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
        # ssh's own banner/warnings are merged from stderr and are not logcat output.
        if ($line -match '^\*\* |^#< CLIXML') { continue }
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
    $kept = @($scrubbed)
    $fatalIndex = -1
    for ($i = 0; $i -lt $kept.Count; $i++) {
        if ($kept[$i] -match 'FATAL EXCEPTION') { $fatalIndex = $i; break }
    }
    if ($fatalIndex -ge 0) {
        # Keep the exception header and its top frames: that is where the cause is stated.
        $lastIndex = [Math]::Min($kept.Count - 1, $fatalIndex + 29)
        return ($kept[$fatalIndex..$lastIndex] -join "`n")
    }
    return (($kept | Select-Object -Last 60) -join "`n")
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
if (-not $ResumeSignedIn -and ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword))) {
    [Console]::Error.WriteLine('[gate9-phone] FAIL: SILO_QA_USER and SILO_QA_PASSWORD environment variables must both be set (they are not needed with -ResumeSignedIn).')
    exit 2
}

New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null

$scriptExitCode = 0
$appPid = $null

try {
    # 1. Verify emulator and package
    $devicesOut = Invoke-BoxBAdb -AdbArgs 'devices'
    if ($devicesOut -notmatch "(?m)^$([regex]::Escape($Serial))\s+device\b") {
        Fail-Gate "Emulator '$Serial' is not attached in 'device' state on $SshTarget."
    }
    $pkgOut = Invoke-BoxBAdb -AdbArgs "shell pm list packages $PackageName"
    if ($pkgOut -notmatch "package:$([regex]::Escape($PackageName))\b") {
        Fail-Gate "Package '$PackageName' is not installed on $Serial."
    }
    Add-StepLog "Verified emulator $Serial attached and package $PackageName installed."

    # 2. Reset & launch app
    if ($ResumeSignedIn) {
        Add-StepLog "Resume mode: not force-stopping or clearing $PackageName; using the device's current signed-in state."
        $focus = Invoke-BoxBPowerShell -ScriptText "& '$AdbPath' -s '$Serial' shell dumpsys window | Select-String 'mCurrentFocus'; exit 0"
        if ($focus.Output -notmatch [regex]::Escape($MainActivity)) {
            $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity"
            if ($startOut -notmatch 'Status:\s*ok') {
                Fail-Gate "Failed to bring $MainActivity to the foreground ($startOut)."
            }
            Start-Sleep -Seconds 3
            Add-StepLog "App was not in the foreground; relaunched $MainActivity without clearing data."
        } else {
            Add-StepLog 'App is already in the foreground; leaving it as-is.'
        }
    } else {
        Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" | Out-Null
        if (-not $NoClear) {
            Invoke-BoxBAdb -AdbArgs "shell pm clear $PackageName" | Out-Null
            Add-StepLog "Force-stopped and cleared app data for $PackageName."
        } else {
            Add-StepLog "Force-stopped $PackageName (-NoClear specified; app data preserved)."
        }

        $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity"
        if ($startOut -notmatch 'Status:\s*ok') {
            Fail-Gate "Failed to launch $MainActivity ($startOut)."
        }
        Start-Sleep -Seconds 3
    }

    Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null
    $appPid = Get-AppPid
    if (-not $appPid) {
        Fail-Gate "$PackageName process not running after launch."
    }
    Add-StepLog "App is running (pid=$appPid)."

    if ($ResumeSignedIn) {
        # A previous run can leave the app on a detail or player screen; walk back to a
        # top-level destination before waiting for the post-login screen.
        $foregroundXml = Get-UiDumpXml
        $onDestination = [bool]((Test-UiMatches $foregroundXml '^Home$') -or
            (Test-OnboardingTourVisible -Xml $foregroundXml) -or
            (Test-UiMatches $foregroundXml "Who['’]s watching|Signed in as|Manage profiles"))
        $backPresses = 0
        while (-not $onDestination -and $backPresses -lt 3) {
            Invoke-BoxBAdb -AdbArgs "shell input keyevent 4" | Out-Null
            $backPresses++
            Start-Sleep -Seconds 2
            $foregroundXml = Get-UiDumpXml
            $onDestination = [bool]((Test-UiMatches $foregroundXml '^Home$') -or
                (Test-OnboardingTourVisible -Xml $foregroundXml) -or
                (Test-UiMatches $foregroundXml "Who['’]s watching|Signed in as|Manage profiles"))
        }
        if ($backPresses -gt 0) {
            Add-StepLog "Pressed Back $backPresses time(s) to leave a detail/player screen and reach a top-level screen."
        }

        $resumed = Wait-PostLoginScreen -TimeoutSeconds 45
        $postLoginXml = $resumed.Xml
        if (-not $resumed.TourSkipped) {
            Add-StepLog 'No onboarding tour present; already past first-run.'
        }
        $errNode = Test-UiMatches $postLoginXml $signInErrPattern
        if ($errNode) {
            Fail-Gate "Sign-in error visible on device: $(Get-NodeSubtreeText -Node $errNode)"
        }
        if (-not ((Test-UiMatches $postLoginXml '^Home$') -and (Test-UiMatches $postLoginXml '^Libraries$')) -and
            -not (Test-UiMatches $postLoginXml "Who['’]s watching|Signed in as|Manage profiles")) {
            Fail-Gate 'Did not reach Home or profile selection in -ResumeSignedIn mode.'
        }
        Add-StepLog 'Resuming from the device''s current signed-in state; skipped server and credential entry.'
    } else {
        # 3. Dismiss runtime notification permission prompt if shown, then reach ServerSetup or Login
        $xml = Wait-UiCondition -TimeoutSeconds 20 -Description 'permission prompt, server setup, or sign-in screen' -Condition {
            param($x)
            ($x.SelectSingleNode('//node[@resource-id="com.android.permissioncontroller:id/permission_allow_button"]')) -or
            (Test-UiMatches $x 'Connect to\s+your server') -or
            (Test-UiMatches $x '^Sign in$') -or
            (($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')))
        }

        $allowBtn = $xml.SelectSingleNode('//node[@resource-id="com.android.permissioncontroller:id/permission_allow_button"]')
        if ($allowBtn) {
            $rect = Invoke-TapNode -Node $allowBtn
            Add-StepLog "Tapped Allow on notifications permission prompt ($($rect.CenterX),$($rect.CenterY))."
            $xml = Wait-UiCondition -TimeoutSeconds 15 -Description 'server setup or sign-in screen after permission' -Condition {
                param($x)
                (Test-UiMatches $x 'Connect to\s+your server') -or
                (Test-UiMatches $x '^Sign in$') -or
                (($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')))
            }
        }

        # 4. Server Setup screen (if shown)
        if (Test-UiMatches $xml 'Connect to\s+your server') {
            $urlEdit = $xml.SelectSingleNode('//node[@class="android.widget.EditText"]')
            if (-not $urlEdit) {
                Fail-Gate 'Server URL EditText not found on ServerSetup screen.'
            }
            if ($urlEdit.GetAttribute('focused') -ne 'true') {
                $rect = Invoke-TapNode -Node $urlEdit
                Start-Sleep -Milliseconds 500
                $xml = Get-UiDumpXml
                $urlEdit = $xml.SelectSingleNode('//node[@class="android.widget.EditText"]')
            }
            $clearBtn = $xml.SelectSingleNode('//node[@content-desc="Clear"]')
            if ($clearBtn) {
                Invoke-TapNode -Node $clearBtn | Out-Null
                Start-Sleep -Milliseconds 300
            } else {
                $existingUrl = $urlEdit.GetAttribute('text')
                if (-not [string]::IsNullOrEmpty($existingUrl)) {
                    for ($k = 0; $k -lt ($existingUrl.Length + 4); $k++) {
                        Invoke-BoxBAdb -AdbArgs "shell input keyevent $KEYCODE_DEL" | Out-Null
                    }
                }
            }

            Invoke-AdbInputTextSecret -Text $ServerUrl
            Start-Sleep -Milliseconds 700

            # Re-dump to get post-IME layout bounds and verify typed URL
            $xmlAfterUrl = Get-UiDumpXml
            $urlEditAfter = $xmlAfterUrl.SelectSingleNode('//node[@class="android.widget.EditText"]')
            if (-not $urlEditAfter -or $urlEditAfter.GetAttribute('text') -ne $ServerUrl) {
                Fail-Gate "Server URL field did not accept expected URL '$ServerUrl'."
            }

            $continueNode = Test-UiMatches $xmlAfterUrl '^Continue$' -ClickableOnly
            if (-not $continueNode) {
                Fail-Gate 'Continue button not found on ServerSetup screen.'
            }
            $rect = Invoke-TapNode -Node $continueNode
            Add-StepLog "Entered server URL ($ServerUrl) and tapped Continue ($($rect.CenterX),$($rect.CenterY))."

            $xml = Wait-UiCondition -TimeoutSeconds 15 -Description 'cleartext dialog or sign-in screen' -Condition {
                param($x)
                (Test-UiMatches $x 'Connect without encryption\?') -or
                ($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')) -or
                (Test-UiMatches $x 'Error:|Could not|Unable to|unreachable')
            }

            if (Test-UiMatches $xml 'Connect without encryption\?') {
                $connectNode = Test-UiMatches $xml '^Connect$' -ClickableOnly
                if (-not $connectNode) {
                    Fail-Gate 'Connect button not found on cleartext HTTP dialog.'
                }
                $rect = Invoke-TapNode -Node $connectNode
                Add-StepLog "Tapped Connect on cleartext HTTP confirmation dialog ($($rect.CenterX),$($rect.CenterY))."
                $xml = Wait-UiCondition -TimeoutSeconds 15 -Description 'sign-in screen after server connect' -Condition {
                    param($x)
                    ($x.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')) -or
                    (Test-UiMatches $x 'Error:|Could not|Unable to|unreachable')
                }
            }

            if ((Test-UiMatches $xml 'Connect to\s+your server') -and (Test-UiMatches $xml 'Error:|Could not|Unable to|unreachable')) {
                $errNode = Test-UiMatches $xml 'Error:|Could not|Unable to|unreachable'
                Fail-Gate "Server connection failed: $($errNode.GetAttribute('text')) $($errNode.GetAttribute('content-desc'))"
            }
        }

        # 5. Sign-in form
        $pwField = $xml.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')
        if (-not $pwField) {
            Fail-Gate 'Password EditText not found on sign-in screen.'
        }

        # Clear logcat immediately prior to typing credentials
        Invoke-BoxBAdb -AdbArgs 'logcat -c' | Out-Null

        $userField = $xml.SelectSingleNode('//node[@class="android.widget.EditText" and @password="false"]')
        if (-not $userField) {
            Fail-Gate 'Username EditText not found on sign-in screen.'
        }
        if ($userField.GetAttribute('focused') -ne 'true') {
            Invoke-TapNode -Node $userField | Out-Null
            Start-Sleep -Milliseconds 400
        }
        Invoke-AdbInputTextSecret -Text $qaUser
        Start-Sleep -Milliseconds 400

        # Re-dump, tap Password EditText, verify focus, inject password
        $xmlBeforePw = Get-UiDumpXml
        $pwField = $xmlBeforePw.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')
        if (-not $pwField) {
            Fail-Gate 'Password EditText disappeared before password entry.'
        }
        Invoke-TapNode -Node $pwField | Out-Null
        Start-Sleep -Milliseconds 400
        $xmlPwFocus = Get-UiDumpXml
        $focusedPw = $xmlPwFocus.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true" and @focused="true"]')
        if (-not $focusedPw) {
            Fail-Gate 'Password EditText did not gain focus after tap.'
        }
        Invoke-AdbInputTextSecret -Text $qaPassword
        Start-Sleep -Milliseconds 400

        # Re-dump and tap Sign in button
        $xmlSubmit = Get-UiDumpXml
        $signInBtn = Test-UiMatches $xmlSubmit '^Sign in$' -ClickableOnly
        if (-not $signInBtn) {
            Fail-Gate 'Sign in button not found on login screen.'
        }
        $rect = Invoke-TapNode -Node $signInBtn
        Add-StepLog "Entered credentials from SILO_QA_USER/SILO_QA_PASSWORD via stdin and tapped Sign in ($($rect.CenterX),$($rect.CenterY))."

        # 6. Wait for post-login transition (onboarding tour, profile picker, home) or error
        $signInWait = Wait-PostLoginScreen -TimeoutSeconds 45
        $postLoginXml = $signInWait.Xml
        if ($signInWait.TourSkipped) {
            Add-StepLog 'Dismissed the first-run onboarding tour before reaching the post-login screen.'
        }

    }

    $signInErrNode = Test-UiMatches $postLoginXml $signInErrPattern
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
        Add-StepLog 'Profile selection screen displayed; tapping first profile.'
        $profileTile = $null
        foreach ($n in $postLoginXml.SelectNodes('//node[@clickable="true"]')) {
            $cd = $n.GetAttribute('content-desc')
            $summary = Get-NodeSubtreeText -Node $n
            if ($summary -match 'Change server|Change account|Sign out|Manage|Add profile|^Add$') {
                continue
            }
            $rect = Get-BoundsRect -Node $n
            if ($rect.CenterY -ge 400 -and $rect.CenterY -le 1800 -and -not [string]::IsNullOrWhiteSpace("$cd$summary")) {
                $profileTile = $n
                break
            }
        }
        if (-not $profileTile) {
            Fail-Gate 'Could not locate a clickable profile tile on ProfileSelection screen.'
        }
        $rect = Invoke-TapNode -Node $profileTile
        Add-StepLog "Tapped first profile tile ($($rect.CenterX),$($rect.CenterY))."
        $postLoginXml = Wait-UiCondition -TimeoutSeconds 20 -Description 'Home screen after profile selection' -Condition {
            param($x)
            (Test-UiMatches $x '^Home$') -and (Test-UiMatches $x '^Libraries$')
        }
    }

    if (-not ((Test-UiMatches $postLoginXml '^Home$') -and (Test-UiMatches $postLoginXml '^Libraries$'))) {
        Fail-Gate 'Did not reach Home screen after sign-in.'
    }

    Start-Sleep -Seconds 3
    $signinPng = Join-Path $EvidenceDir 'task-9-silo-livetv-phone-signin.png'
    Save-EmulatorScreenshot -LocalPath $signinPng
    Add-StepLog "Reached Home screen and saved $signinPng."

    # 7. Open first library item (if Home empty, tap Libraries tab first)
    $homeXml = Get-UiDumpXml
    if (Test-UiMatches $homeXml 'Nothing to watch yet') {
        $libTab = Test-UiMatches $homeXml '^Libraries$' -ClickableOnly
        if (-not $libTab) {
            Fail-Gate 'Home is empty and Libraries tab not found.'
        }
        $rect = Invoke-TapNode -Node $libTab
        Add-StepLog "Home empty; tapped Libraries tab ($($rect.CenterX),$($rect.CenterY))."
        Start-Sleep -Seconds 2
        $homeXml = Get-UiDumpXml
    }

    $cardNode = Find-FirstMediaCardNode -Xml $homeXml
    if (-not $cardNode) {
        # If Libraries tab was tapped and only library folders/chips showed, wait a bit more
        Start-Sleep -Seconds 2
        $homeXml = Get-UiDumpXml
        $cardNode = Find-FirstMediaCardNode -Xml $homeXml
    }
    if (-not $cardNode) {
        Fail-Gate 'No clickable library media item card found on Home or Libraries.'
    }
    $cardRect = Invoke-TapNode -Node $cardNode
    Add-StepLog "Tapped first library item ($($cardRect.CenterX),$($cardRect.CenterY))."

    # Wait for detail screen Play/Resume button or direct playback
    $deadlineDetail = (Get-Date).AddSeconds(15)
    $startedDirectly = $false
    while ((Get-Date) -lt $deadlineDetail) {
        $ms = Get-MediaSessionInfo
        if ($ms.IsPlaying) {
            $startedDirectly = $true
            break
        }
        $detailXml = Get-UiDumpXml
        $playBtn = Test-UiMatches $detailXml '^(Play|Resume)(\s|$)' -ClickableOnly
        if ($playBtn) {
            $rect = Invoke-TapNode -Node $playBtn
            Add-StepLog "Tapped Play/Resume button ($($rect.CenterX),$($rect.CenterY))."
            Start-Sleep -Seconds 1
            $afterPlayXml = Get-UiDumpXml
            if (Test-UiMatches $afterPlayXml 'Continue Watching\?') {
                $resumeBtn = Test-UiMatches $afterPlayXml '^Resume$' -ClickableOnly
                if (-not $resumeBtn) {
                    $resumeBtn = Test-UiMatches $afterPlayXml 'Play from Beginning' -ClickableOnly
                }
                if ($resumeBtn) {
                    $r2 = Invoke-TapNode -Node $resumeBtn
                    Add-StepLog "Confirmed Continue Watching dialog ($($r2.CenterX),$($r2.CenterY))."
                }
            }
            break
        }
        Start-Sleep -Milliseconds 800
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
        $pidAfterPlay = Get-AppPid
        if (-not $pidAfterPlay) {
            Fail-Gate 'App process died (crash) while opening the library item and starting playback; see the logcat excerpt for the FATAL EXCEPTION.'
        }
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

    # The system's one-time immersive-mode hint ("Viewing full screen") can sit over the
    # video, so dismiss it before capturing the playback evidence screenshot.
    $playXml = Get-UiDumpXml
    if (Test-UiMatches $playXml 'Viewing full screen') {
        $clingOk = $playXml.SelectSingleNode('//node[@resource-id="android:id/ok"]')
        if (-not $clingOk) {
            $clingOk = Test-UiMatches $playXml '^Got it$' -ClickableOnly
        }
        if ($clingOk) {
            $rect = Invoke-TapNode -Node $clingOk
            Add-StepLog "Dismissed system 'Viewing full screen' hint ($($rect.CenterX),$($rect.CenterY))."
            Start-Sleep -Seconds 2
        }
    }

    $vodPng = Join-Path $EvidenceDir 'task-9-silo-livetv-phone-vod.png'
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
        $vodTxt = Join-Path $EvidenceDir 'task-9-silo-livetv-phone-vod.txt'
        Write-VodEvidenceFile -Path $vodTxt -Steps $stepsTaken.ToArray() -PlaybackLine $playbackStateLine -LogcatText $logcatExcerpt -Verdict $finalVerdict
        Write-Host "[gate9-phone] Wrote evidence to $vodTxt ($finalVerdict)"
    }

    Invoke-BoxBPowerShell -ScriptText @"
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' '$RemoteScreenshot' 2>`$null | Out-Null
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue '$RemoteTmpDir'
exit 0
"@ | Out-Null
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir
}

exit $scriptExitCode
