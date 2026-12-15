#Requires -Version 7.0
<#
.SYNOPSIS
    Informational Live TV guide scroll-smoothness numbers from the emulator host Android TV
    emulator, read out of `adb shell dumpsys gfxinfo`. This is the substitute for the
    Gradle macrobenchmark LiveGuideScrollBenchmark.

.DESCRIPTION
    Nothing is installed and no app data is touched: the script assumes the universal
    debug TV APK is installed and the app is signed in. It then

      1. launches the app (force-stop, `am start -W`), waits up to -HomeTimeoutSeconds for
         the app's Home root, relaunches once when Home does not appear, then delivers the
         debug SET_GATEWAY broadcast to -GatewayUrl;
      2. walks the D-pad to the Live TV tab, opens the guide, and waits until the focused
         cell is airing now (its time range covers the emulator clock; one DPAD_DOWN,
         bounded 8 s, when focus stopped on the toolbar);
      3. resets the framework frame counters
         (`dumpsys gfxinfo us.beaconops.grainwave reset`);
      4. runs -Bursts scroll bursts. Each burst is ONE ssh round trip that sends a whole
         {20x DPAD_DOWN, 10x DPAD_RIGHT, 20x DPAD_UP, 10x DPAD_LEFT} round as a single
         `adb shell "input keyevent ...; input keyevent ..."` command, so ssh latency never
         lands inside the measurement window;
      5. reads the counters back and parses total frames, janky frames, the 50th/90th/95th/
         99th frame-time percentiles and the "Number ..." jank causes;
      6. writes output/evidence/task-47-silo-livetv-bench.txt and leaves the box on Home.

    The numbers come from a software-rendered emulator AVD. They are INFORMATIONAL ONLY,
    not a performance claim. The script exits 0 whenever it captured numbers and non-zero
    only when the measurement could not run.

    Parsing note: emulator host's ssh prints its post-quantum warning (and PowerShell CLIXML
    progress objects) on stderr, and stdout and stderr arrive merged. Nothing here matches
    a bare `^\d+` over that merged text. Every number is read out of a block the remote
    side itself bracketed with GRAINWAVE_GFXINFO_START / GRAINWAVE_GFXINFO_END, and every
    UI claim comes from `uiautomator dump`.

    Cleanup differs from scripts/qa/gate47-livetv-tv.ps1 on purpose: no stream is ever
    tuned here, so the app is not force-stopped afterwards. HOME just puts the launcher in
    front and the app process stays alive.

.PARAMETER GatewayUrl
    LAN Live TV gateway the debug SET_GATEWAY receiver is pointed at.

.PARAMETER SshTarget
    ssh destination of emulator host.

.PARAMETER Serial
    adb serial of the Android TV emulator on emulator host.

.PARAMETER AdbPath
    adb executable path on emulator host.

.PARAMETER EvidencePath
    Local evidence file to write. Its parent directory is created when missing.

.PARAMETER Bursts
    Number of scroll bursts inside one measurement window. Default 3.

.PARAMETER HomeTimeoutSeconds
    How long one launch gets to reach the app's Home root before the single relaunch.

.EXAMPLE
    pwsh -NoProfile -File scripts/qa/guide-jank.ps1

.NOTES
    No credentials and no token: the script never signs in and never calls the gateway. It
    only hands the app its gateway URL over the debug broadcast.
#>
[CmdletBinding()]
param(
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.0.2.10:8996' }),
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }),
    [string]$Serial = 'emulator-5554',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe',
    [string]$EvidencePath = (Join-Path $PSScriptRoot '..\..\output\evidence\task-47-silo-livetv-bench.txt'),
    [int]$Bursts = 3,
    [int]$HomeTimeoutSeconds = 60
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$VerbosePreference = 'SilentlyContinue'
$DebugPreference = 'SilentlyContinue'

$PackageName = 'us.beaconops.grainwave'
$MainActivity = 'us.beaconops.grainwave/org.siloserver.silo.tv.MainTvActivity'
$RemoteTmpDir = 'C:\ci\outbox\grainwave\guide-jank-tmp'
$RemoteUiDump = '/sdcard/grainwave_guidejank_ui.xml'
$LocalTmpDir = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-guide-jank-" + $PID)

$KEYCODE_HOME = 3
$KEYCODE_DPAD_UP = 19
$KEYCODE_DPAD_DOWN = 20
$KEYCODE_DPAD_LEFT = 21
$KEYCODE_DPAD_RIGHT = 22
$KEYCODE_DPAD_CENTER = 23

$TextGuideToolbarSettings = '^Live TV settings$'
$TextToolbarFocus = '^(Search|Live TV settings)$'
$TextTopBarHome = '^Home$'
$TextTopBarLiveTv = '^Live TV$'
# Airing cells carry no visible text marker (LIVE shows only on programmes flagged live), so a
# cell is airing when its "h:mm – h:mm AM/PM" range covers the emulator's local clock.
$GuideTimeRangePattern = '(\d{1,2}):(\d{2})\s*(AM|PM)?\s*[–-]\s*(\d{1,2}):(\d{2})\s*(AM|PM)'

function Get-DeviceNowMinutes {
    if ($script:deviceNowAt -and ((Get-Date) - $script:deviceNowAt).TotalSeconds -lt 30) {
        return $script:deviceNowMinutes
    }
    $out = (Invoke-BoxBAdb -AdbArgs 'shell date +%H:%M' -AllowFailure) -join "`n"
    if ($out -match '(\d{1,2}):(\d{2})') {
        $script:deviceNowMinutes = [int]$Matches[1] * 60 + [int]$Matches[2]
        $script:deviceNowAt = Get-Date
    }
    return $script:deviceNowMinutes
}

function Test-AiringText {
    param([string]$Text)
    if (-not $Text -or $Text -notmatch $GuideTimeRangePattern) { return $false }
    $toMinutes = { param([int]$h, [int]$m, [string]$ampm) (($h % 12) + $(if ($ampm -eq 'PM') { 12 } else { 0 })) * 60 + $m }
    $endAmPm = $Matches[6]
    $startAmPm = if ($Matches[3]) { $Matches[3] } else { $endAmPm }
    $start = & $toMinutes ([int]$Matches[1]) ([int]$Matches[2]) $startAmPm
    $end = & $toMinutes ([int]$Matches[4]) ([int]$Matches[5]) $endAmPm
    if (-not $Matches[3] -and $start -gt $end) {
        $start = & $toMinutes ([int]$Matches[1]) ([int]$Matches[2]) $(if ($endAmPm -eq 'PM') { 'AM' } else { 'PM' })
    }
    if ($end -le $start) { $end += 1440 }
    $now = Get-DeviceNowMinutes
    if ($null -eq $now) { return $false }
    if ($now -lt $start) { $now += 1440 }
    return ($now -ge $start -and $now -lt $end)
}

# One burst is exactly the round the macrobenchmark scrolls: 20 rows down, 10 cells right,
# 20 rows up, 10 cells left.
$VerticalSteps = 20
$HorizontalSteps = 10

$scriptExitCode = 0
$script:gfxNumbers = $null
$script:gfxRawLines = @()
$script:burstsSent = 0

function Add-StepLog {
    param([string]$Message)
    Write-Host "[guide-jank] $Message"
}

# --- emulator host plumbing ----------------------------------------------------------

function Invoke-BoxBPowerShell {
    <#
    .SYNOPSIS
        Runs a PowerShell snippet on emulator host over ssh and returns its merged output lines.
        stdout and stderr are merged, so callers must anchor parses on markers they print
        themselves.
    #>
    param([Parameter(Mandatory)][string]$ScriptText)

    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$ScriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))
    $output = & ssh -o BatchMode=yes -o ConnectTimeout=15 $SshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
    $rc = $LASTEXITCODE
    return [pscustomobject]@{
        ExitCode = $rc
        Output   = (($output | Out-String) -split "`r?`n")
    }
}

function Invoke-BoxBAdb {
    <#
    .SYNOPSIS
        Runs one adb subcommand on emulator host and returns its merged output text.
    #>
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

# --- UI dump helpers ---------------------------------------------------------

function Invoke-BoxBUiDump {
    <#
    .SYNOPSIS
        A uiautomator dump plus the scp pull, in one ssh round trip. The device-side file is
        deleted first, so a failed dump ("could not get idle state") returns $null instead of
        a stale tree.
    #>
    param()

    $remoteXml = Join-Path $RemoteTmpDir 'ui.xml'
    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add("New-Item -ItemType Directory -Force -Path '$RemoteTmpDir' | Out-Null")
    $lines.Add("& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' | Out-Null")
    $lines.Add("& '$AdbPath' -s '$Serial' shell uiautomator dump '$RemoteUiDump' | Out-Null")
    $lines.Add("& '$AdbPath' -s '$Serial' pull '$RemoteUiDump' '$remoteXml' | Out-Null")
    $lines.Add("exit `$LASTEXITCODE")

    $res = Invoke-BoxBPowerShell -ScriptText ($lines -join "`n")
    if ($res.ExitCode -ne 0) { return $null }

    $localXml = Join-Path $LocalTmpDir ('ui-' + [guid]::NewGuid().ToString('N') + '.xml')
    $remoteScpPath = ($RemoteTmpDir -replace '\\', '/') + '/ui.xml'
    & scp -o BatchMode=yes -q "${SshTarget}:$remoteScpPath" $localXml 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { return $null }
    try {
        [xml]$xml = Get-Content -Raw -Encoding UTF8 $localXml
        return $xml
    }
    catch {
        return $null
    }
    finally {
        Remove-Item -LiteralPath $localXml -Force -ErrorAction SilentlyContinue
    }
}

function Get-UiDumpXml {
    <#
    .SYNOPSIS
        A plain UI dump, retried a few times because uiautomator refuses to dump while the
        screen is animating.
    #>
    param([int]$Attempts = 3)

    for ($i = 1; $i -le $Attempts; $i++) {
        $xml = Invoke-BoxBUiDump
        if ($xml) { return $xml }
        Start-Sleep -Milliseconds 500
    }
    return $null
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
    $all = @($Xml.SelectNodes('//node[@focused="true"]'))
    if ($all.Count -eq 0) { return $null }
    return $all[$all.Count - 1]
}

function Get-FocusedText {
    param([Parameter(Mandatory)][xml]$Xml)
    $f = Get-FocusedNode -Xml $Xml
    if (-not $f) { return '' }
    return (Get-NodeSubtreeText -Node $f)
}

function Test-UiMatches {
    param(
        [Parameter(Mandatory)][xml]$Xml,
        [Parameter(Mandatory)][string]$Pattern
    )
    foreach ($n in $Xml.SelectNodes('//node')) {
        $t = $n.GetAttribute('text')
        $cd = $n.GetAttribute('content-desc')
        if ($t -match $Pattern -or $cd -match $Pattern) { return $n }
    }
    return $null
}

function Wait-UiConditionOrNull {
    <#
    .SYNOPSIS
        Bounded poll for a UI state. Returns $null on timeout so the caller decides whether
        that is fatal.
    #>
    param(
        [Parameter(Mandatory)][scriptblock]$Condition,
        [int]$TimeoutSeconds = 15,
        [int]$PollMs = 500,
        [string]$Description = 'UI state'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml
        if ($xml -and (& $Condition $xml)) { return $xml }
        Start-Sleep -Milliseconds $PollMs
    }
    Add-StepLog "Timed out after ${TimeoutSeconds}s waiting for $Description"
    return $null
}

# --- app launch and guide navigation ----------------------------------------

function Get-BootCompleted {
    <#
    .SYNOPSIS
        sys.boot_completed, parsed only between markers this script printed itself.
    #>
    $remoteScript = @"
& '$AdbPath' -s '$Serial' shell 'echo GRAINWAVE_BOOT_START; getprop sys.boot_completed; echo GRAINWAVE_BOOT_END'
exit 0
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    $joined = $res.Output -join "`n"
    if ($joined -match '(?s)GRAINWAVE_BOOT_START\s*(?<state>[01])') {
        return $Matches['state']
    }
    return $null
}

function Test-AppHomeRoot {
    param([xml]$Xml)
    if (-not $Xml) { return $false }
    return [bool]((Test-UiMatches $Xml 'Search') -and (Test-UiMatches $Xml $TextTopBarHome))
}

function Start-AppWithGateway {
    <#
    .SYNOPSIS
        Force-stops and relaunches the app, waits for the Home root, and delivers the debug
        SET_GATEWAY broadcast once the app is home and signed in.
    #>
    param([Parameter(Mandatory)][int]$TimeoutSeconds)

    Invoke-BoxBAdb -AdbArgs "shell am force-stop $PackageName" -AllowFailure | Out-Null
    $startOut = Invoke-BoxBAdb -AdbArgs "shell am start -W -n $MainActivity" -AllowFailure
    if ($startOut -notmatch 'Status:\s*ok') {
        throw "Failed to launch $MainActivity ($startOut)."
    }
    # The only fixed wait in this script: it belongs to the launch itself.
    Start-Sleep -Seconds 3

    $homeXml = Wait-UiConditionOrNull -TimeoutSeconds $TimeoutSeconds -PollMs 1200 -Description 'the app Home root' -Condition {
        param($x) Test-AppHomeRoot -Xml $x
    }
    $signedIn = Test-AppHomeRoot -Xml $homeXml

    $broadcastOk = $false
    $broadcastDetail = 'not sent (Home was not reached)'
    if ($signedIn) {
        Add-StepLog 'Home reached; sending the SET_GATEWAY debug broadcast.'
        $broadcastOut = Invoke-BoxBAdb -AdbArgs "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $PackageName --es url $GatewayUrl" -AllowFailure
        $broadcastOk = $broadcastOut -match 'Broadcast completed'
        $broadcastDetail = if ($broadcastOk) { $GatewayUrl } else { (@($broadcastOut -split "`r?`n") | Select-Object -Last 1) }
    }

    return [pscustomobject]@{
        SignedIn        = $signedIn
        BroadcastOk     = $broadcastOk
        BroadcastDetail = $broadcastDetail
    }
}

function Send-KeyEvent {
    param([Parameter(Mandatory)][int]$KeyCode, [int]$SettleMs = 350)
    Invoke-BoxBAdb -AdbArgs "shell input keyevent $KeyCode" -AllowFailure | Out-Null
    Start-Sleep -Milliseconds $SettleMs
}

function Move-FocusToTopBar {
    # Up to the shell's menu bar from wherever content focus is; the bar's tabs are the only
    # focusables whose label matches the tab list.
    for ($i = 0; $i -lt 6; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { continue }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match '^(Home|Live TV|Movies|Series|For You|Calendar|Audiobooks|[A-Z])$') { return $xml }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_UP -SettleMs 500
    }
    return (Get-UiDumpXml)
}

function Open-LiveTvGuideFromHome {
    <#
    .SYNOPSIS
        Walks the D-pad from Home to the Live TV tab, opens the guide and waits for a focused
        airing programme cell.
    #>
    param()

    $null = Move-FocusToTopBar
    for ($i = 0; $i -lt 8; $i++) {
        $barXml = Get-UiDumpXml
        if ($barXml -and (Get-FocusedText -Xml $barXml) -match $TextTopBarHome) { break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_LEFT -SettleMs 250
    }

    $reachedTab = $false
    $focused = ''
    for ($i = 0; $i -lt 9; $i++) {
        $xml = Get-UiDumpXml
        if (-not $xml) { continue }
        $focused = Get-FocusedText -Xml $xml
        if ($focused -match $TextTopBarLiveTv) { $reachedTab = $true; break }
        Send-KeyEvent -KeyCode $KEYCODE_DPAD_RIGHT -SettleMs 250
    }
    if (-not $reachedTab) {
        return [pscustomobject]@{
            ReachedTab     = $false
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = 'the Live TV tab never took focus on the top bar'
            NowFocusedXml  = $null
            NowFocusPath   = 'none'
        }
    }

    Send-KeyEvent -KeyCode $KEYCODE_DPAD_CENTER -SettleMs 2000
    $liveRoot = Wait-UiConditionOrNull -TimeoutSeconds 25 -PollMs 1000 -Description 'the Live TV destination' -Condition {
        param($x) [bool]((Test-UiMatches $x $TextGuideToolbarSettings) -or (Test-UiMatches $x 'Live TV is|Ask your server admin|No Live TV gateway|No channels'))
    }
    if (-not $liveRoot) {
        return [pscustomobject]@{
            ReachedTab     = $true
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = 'no Live TV toolbar and no availability text after OK on the tab'
            NowFocusedXml  = $null
            NowFocusPath   = 'none'
        }
    }
    if (-not (Test-UiMatches $liveRoot $TextGuideToolbarSettings)) {
        return [pscustomobject]@{
            ReachedTab     = $true
            FocusedTab     = $focused
            ToolbarVisible = $false
            Availability   = 'an availability screen instead of the guide (no Live TV gateway for this profile, or no channels)'
            NowFocusedXml  = $null
            NowFocusPath   = 'none'
        }
    }

    # The guide is up. Focus must land on an airing programme cell (its time range covers
    # the emulator clock).
    $nowFocusedXml = $null
    $nowFocusPath = 'none'
    if (Test-AiringText (Get-FocusedText -Xml $liveRoot)) {
        $nowFocusedXml = $liveRoot
        $nowFocusPath = 'auto focus'
    }
    else {
        $nowFocusedXml = Wait-UiConditionOrNull -TimeoutSeconds 15 -PollMs 500 -Description 'a focused airing cell' -Condition {
            param($x) Test-AiringText (Get-FocusedText -Xml $x)
        }
        if ($nowFocusedXml) {
            $nowFocusPath = 'auto focus'
        }
        else {
            # The app's auto focus can stop on the toolbar; Down from there goes to the entry
            # now cell.
            $toolbarXml = Get-UiDumpXml
            $toolbarFocused = if ($toolbarXml) { Get-FocusedText -Xml $toolbarXml } else { '' }
            if ($toolbarFocused -match $TextToolbarFocus) {
                Add-StepLog "Auto focus stopped on toolbar '$toolbarFocused'; pressing DPAD_DOWN once."
                Send-KeyEvent -KeyCode $KEYCODE_DPAD_DOWN -SettleMs 400
                $nowFocusedXml = Wait-UiConditionOrNull -TimeoutSeconds 8 -PollMs 500 -Description 'the airing now cell after DPAD_DOWN' -Condition {
                    param($x) Test-AiringText (Get-FocusedText -Xml $x)
                }
                if ($nowFocusedXml) { $nowFocusPath = 'after DPAD_DOWN' }
            }
            else {
                Add-StepLog "Auto focus ended on '$toolbarFocused', not the toolbar; no DPAD_DOWN fallback."
            }
        }
    }

    return [pscustomobject]@{
        ReachedTab     = $true
        FocusedTab     = $focused
        ToolbarVisible = $true
        Availability   = ''
        NowFocusedXml  = $nowFocusedXml
        NowFocusPath   = $nowFocusPath
    }
}

# --- gfxinfo measurement -----------------------------------------------------

function Get-GfxInfoText {
    <#
    .SYNOPSIS
        `dumpsys gfxinfo <pkg>` on emulator host, returned as the text between the markers the remote
        side printed around it. Merged stdout and stderr are never parsed by shape alone.
    #>
    $remoteScript = @"
Write-Output 'GRAINWAVE_GFXINFO_START'
& '$AdbPath' -s '$Serial' shell dumpsys gfxinfo ${PackageName}
Write-Output 'GRAINWAVE_GFXINFO_END'
exit 0
"@
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    $joined = $res.Output -join "`n"
    if ($joined -match '(?s)GRAINWAVE_GFXINFO_START\s*(?<body>.*?)\s*GRAINWAVE_GFXINFO_END') {
        return $Matches['body']
    }
    return $null
}

function Get-FirstMatch {
    param(
        [Parameter(Mandatory)][string]$Text,
        [Parameter(Mandatory)][string]$Pattern
    )
    if ($Text -match $Pattern) { return $Matches[1] }
    return ''
}

function ConvertFrom-GfxInfoText {
    <#
    .SYNOPSIS
        The frame counters this script reports, read out of the gfxinfo body only.
    #>
    param([Parameter(Mandatory)][string]$Text)

    return [ordered]@{
        TotalFrames           = Get-FirstMatch -Text $Text -Pattern 'Total frames rendered:\s*(\d+)'
        JankyFrames           = Get-FirstMatch -Text $Text -Pattern 'Janky frames:\s*(\d+)'
        JankyPercent          = Get-FirstMatch -Text $Text -Pattern 'Janky frames:\s*\d+\s*\(([\d.]+)%\)'
        Percentile50          = Get-FirstMatch -Text $Text -Pattern '50th percentile:\s*(\d+)ms'
        Percentile90          = Get-FirstMatch -Text $Text -Pattern '90th percentile:\s*(\d+)ms'
        Percentile95          = Get-FirstMatch -Text $Text -Pattern '95th percentile:\s*(\d+)ms'
        Percentile99          = Get-FirstMatch -Text $Text -Pattern '99th percentile:\s*(\d+)ms'
        MissedVsync           = Get-FirstMatch -Text $Text -Pattern 'Number Missed Vsync:\s*(\d+)'
        HighInputLatency      = Get-FirstMatch -Text $Text -Pattern 'Number High input latency:\s*(\d+)'
        SlowUiThread          = Get-FirstMatch -Text $Text -Pattern 'Number Slow UI thread:\s*(\d+)'
        SlowBitmapUploads     = Get-FirstMatch -Text $Text -Pattern 'Number Slow bitmap uploads:\s*(\d+)'
        SlowIssueDrawCommands = Get-FirstMatch -Text $Text -Pattern 'Number Slow issue draw commands:\s*(\d+)'
        FrameDeadlineMissed   = Get-FirstMatch -Text $Text -Pattern 'Number Frame deadline missed:\s*(\d+)'
    }
}

function Format-GfxNumber {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) { return '(not reported)' }
    return $Value
}

function Get-BurstKeychain {
    <#
    .SYNOPSIS
        One burst as a single `input keyevent` chain, so ONE `adb shell "...; ..."` call covers
        a whole round and ssh latency stays out of the measurement window.
    #>
    $seq = [System.Collections.Generic.List[int]]::new()
    foreach ($pair in @(
            @{ KeyCode = $KEYCODE_DPAD_DOWN; Count = $VerticalSteps },
            @{ KeyCode = $KEYCODE_DPAD_RIGHT; Count = $HorizontalSteps },
            @{ KeyCode = $KEYCODE_DPAD_UP; Count = $VerticalSteps },
            @{ KeyCode = $KEYCODE_DPAD_LEFT; Count = $HorizontalSteps }
        )) {
        for ($i = 0; $i -lt $pair.Count; $i++) { $seq.Add($pair.KeyCode) }
    }
    return ((@($seq) | ForEach-Object { "input keyevent $_" }) -join ';')
}

function Invoke-ScrollBurst {
    param(
        [Parameter(Mandatory)][string]$KeyChain,
        [Parameter(Mandatory)][int]$BurstNumber
    )

    $remoteScript = "& '$AdbPath' -s '$Serial' shell `"$KeyChain`"`nexit `$LASTEXITCODE"
    $res = Invoke-BoxBPowerShell -ScriptText $remoteScript
    if ($res.ExitCode -ne 0) {
        throw "Scroll burst $BurstNumber failed (exit $($res.ExitCode)): $($res.Output -join ' | ')"
    }
    return $res
}

function Wait-ScrollSettled {
    <#
    .SYNOPSIS
        Bounded poll until two consecutive dumps report the same focused text, so the next
        burst starts from a settled grid instead of a fixed sleep.
    #>
    param([int]$TimeoutSeconds = 12, [int]$PollMs = 400)

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $previous = $null
    while ((Get-Date) -lt $deadline) {
        $xml = Get-UiDumpXml
        if ($xml) {
            $text = Get-FocusedText -Xml $xml
            if ($null -ne $previous -and $text -eq $previous) { return $text }
            $previous = $text
        }
        Start-Sleep -Milliseconds $PollMs
    }
    return $previous
}

function Write-BenchEvidence {
    param(
        [Parameter(Mandatory)][System.Collections.Specialized.OrderedDictionary]$Numbers,
        # Not Mandatory: an empty array would be rejected by parameter binding, and a dump
        # with no matching label lines must still produce the evidence file.
        [string[]]$RawLines = @(),
        [Parameter(Mandatory)][string]$NowFocusPath,
        [Parameter(Mandatory)][int]$BurstsSent,
        [Parameter(Mandatory)][string]$GfxSource
    )

    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add('task-47-silo-livetv-bench.txt - Live TV guide scroll jank, informational')
    $lines.Add(("date: {0}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')))
    $lines.Add('device: emulator host Android TV emulator, AVD jl-tv x86, API 34, software-rendered (no GPU passthrough)')
    $lines.Add(("package: {0}" -f $PackageName))
    $lines.Add(("activity: {0}" -f $MainActivity))
    $lines.Add(("source: adb shell dumpsys gfxinfo {0} on {1} ({2})" -f $PackageName, $Serial, $SshTarget))
    $lines.Add('')
    $lines.Add('INFORMATIONAL ONLY - emulator numbers are not a performance claim')
    $lines.Add('')
    $lines.Add('--- parsed gfxinfo numbers ---')
    $lines.Add(("Total frames rendered: {0}" -f (Format-GfxNumber $Numbers['TotalFrames'])))
    $lines.Add(("Janky frames: {0} ({1}%)" -f (Format-GfxNumber $Numbers['JankyFrames']), (Format-GfxNumber $Numbers['JankyPercent'])))
    $lines.Add(("50th percentile: {0}ms" -f (Format-GfxNumber $Numbers['Percentile50'])))
    $lines.Add(("90th percentile: {0}ms" -f (Format-GfxNumber $Numbers['Percentile90'])))
    $lines.Add(("95th percentile: {0}ms" -f (Format-GfxNumber $Numbers['Percentile95'])))
    $lines.Add(("99th percentile: {0}ms" -f (Format-GfxNumber $Numbers['Percentile99'])))
    $lines.Add(("Number Missed Vsync: {0}" -f (Format-GfxNumber $Numbers['MissedVsync'])))
    $lines.Add(("Number High input latency: {0}" -f (Format-GfxNumber $Numbers['HighInputLatency'])))
    $lines.Add(("Number Slow UI thread: {0}" -f (Format-GfxNumber $Numbers['SlowUiThread'])))
    $lines.Add(("Number Slow bitmap uploads: {0}" -f (Format-GfxNumber $Numbers['SlowBitmapUploads'])))
    $lines.Add(("Number Slow issue draw commands: {0}" -f (Format-GfxNumber $Numbers['SlowIssueDrawCommands'])))
    $lines.Add(("Number Frame deadline missed: {0}" -f (Format-GfxNumber $Numbers['FrameDeadlineMissed'])))
    $lines.Add('')
    $lines.Add('--- raw gfxinfo lines those values came from ---')
    if ($RawLines.Count -eq 0) {
        $lines.Add('(none matched; the counters were not present in the dump)')
    }
    else {
        foreach ($raw in $RawLines) { $lines.Add($raw) }
    }
    $lines.Add('')
    $lines.Add('--- workload ---')
    $lines.Add(("starting focus: an airing guide cell ({0})" -f $NowFocusPath))
    $lines.Add(("reset: adb shell dumpsys gfxinfo {0} reset" -f $PackageName))
    $lines.Add(("{0} burst(s). Each burst is one ssh round trip that runs one adb shell command holding the whole round:" -f $BurstsSent))
    $lines.Add(("  {0}x KEYCODE_DPAD_DOWN (20); {1}x KEYCODE_DPAD_RIGHT (22); {2}x KEYCODE_DPAD_UP (19); {3}x KEYCODE_DPAD_LEFT (21)" -f $VerticalSteps, $HorizontalSteps, $VerticalSteps, $HorizontalSteps))
    $lines.Add('  shape: adb shell "input keyevent 20; input keyevent 20; ..." (key events separated by ";")')
    $lines.Add('  batching keeps ssh latency out of the measurement window')
    $lines.Add('between bursts: bounded uiautomator dump polling until the focused text stops changing (no fixed sleeps)')
    $lines.Add(("read: {0}" -f $GfxSource))
    $lines.Add('')
    $lines.Add('--- substitution note ---')
    $lines.Add('Live TV guide scroll jank from the Gradle macrobenchmark LiveGuideScrollBenchmark could not be')
    $lines.Add('produced here: the UTP dependency graph for that benchmark task was not verified, so this file')
    $lines.Add('substitutes framework frame counters from `dumpsys gfxinfo` on a software-rendered emulator.')
    $lines.Add('Treat the numbers as a smoke signal for regressions, never as a device performance claim.')
    $lines.Add('')

    $dir = Split-Path -Parent $EvidencePath
    if ($dir -and -not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    # ASCII, LF endings: the string is joined with LF and written byte-exact.
    [IO.File]::WriteAllText($EvidencePath, ($lines -join "`n"), [Text.Encoding]::ASCII)
}

# --- run ---------------------------------------------------------------------

try {
    New-Item -ItemType Directory -Force -Path $LocalTmpDir | Out-Null

    $boot = Get-BootCompleted
    if ($boot -ne '1') {
        throw "adb cannot see a booted emulator at serial '$Serial' on $SshTarget (sys.boot_completed='$(if ($boot) { $boot } else { 'unknown' })'). Start the emulator host emulator (<emulator-invoke-script> start) and rerun. This script does not install the app or start the emulator."
    }
    Add-StepLog "Emulator $Serial is booted. Installing nothing: the run assumes the TV debug APK is installed and signed in."

    $app = Start-AppWithGateway -TimeoutSeconds $HomeTimeoutSeconds
    if (-not $app.SignedIn) {
        Add-StepLog "Home was not reached within ${HomeTimeoutSeconds}s; relaunching once."
        $app = Start-AppWithGateway -TimeoutSeconds $HomeTimeoutSeconds
    }
    if (-not $app.SignedIn) {
        throw "The app never reached Home within ${HomeTimeoutSeconds}s, even after one relaunch. It must already be installed and signed in (this script does not install or clear app data), and the Live TV tab has to be present for the profile in use."
    }
    if (-not $app.BroadcastOk) {
        Add-StepLog "SET_GATEWAY was not confirmed ($($app.BroadcastDetail)); continuing, the app may use the public gateway."
    }

    Add-StepLog 'Opening the Live TV guide with the D-pad.'
    $guide = Open-LiveTvGuideFromHome
    if (-not $guide.ToolbarVisible) {
        throw "The Live TV guide did not open: $($guide.Availability). Measurement aborted."
    }
    if (-not $guide.NowFocusedXml) {
        throw 'The guide opened but no airing cell took focus (focus ended on the toolbar or elsewhere). Measurement aborted.'
    }
    Add-StepLog "Guide is up with an airing cell focused ($($guide.NowFocusPath)). Resetting gfxinfo."

    Invoke-BoxBAdb -AdbArgs "shell dumpsys gfxinfo $PackageName reset" -AllowFailure | Out-Null

    $keyChain = Get-BurstKeychain
    for ($b = 1; $b -le $Bursts; $b++) {
        Invoke-ScrollBurst -KeyChain $keyChain -BurstNumber $b | Out-Null
        $script:burstsSent = $b
        $settled = Wait-ScrollSettled
        Add-StepLog "Burst $b of $Bursts sent; focus settled on '$settled'."
    }
    $null = Wait-ScrollSettled

    $gfxSource = "adb shell dumpsys gfxinfo $PackageName"
    $gfxText = Get-GfxInfoText
    if (-not $gfxText) {
        throw "dumpsys gfxinfo returned nothing inside the GRAINWAVE_GFXINFO markers; the frame counters could not be read."
    }
    $numbers = ConvertFrom-GfxInfoText -Text $gfxText
    if (-not $numbers['TotalFrames']) {
        throw "dumpsys gfxinfo reported no 'Total frames rendered' line, so no frame statistics exist (the app may not be the foreground window, or hardware acceleration is off). Measurement aborted."
    }

    $labelPatterns = @(
        'Total frames rendered:', 'Janky frames:', '50th percentile:', '90th percentile:',
        '95th percentile:', '99th percentile:', 'Number Missed Vsync:',
        'Number High input latency:', 'Number Slow UI thread:', 'Number Slow bitmap uploads:',
        'Number Slow issue draw commands:', 'Number Frame deadline missed:'
    )
    $rawLines = [System.Collections.Generic.List[string]]::new()
    foreach ($line in ($gfxText -split "`r?`n")) {
        $trimmed = $line.Trim()
        if (-not $trimmed) { continue }
        foreach ($label in $labelPatterns) {
            if ($trimmed.StartsWith($label, [StringComparison]::Ordinal)) { $rawLines.Add($trimmed); break }
        }
        if ($rawLines.Count -ge 24) { break }
    }
    $script:gfxRawLines = @($rawLines)

    $script:gfxNumbers = $numbers
    Write-BenchEvidence -Numbers $numbers -RawLines $script:gfxRawLines -NowFocusPath $guide.NowFocusPath -BurstsSent $script:burstsSent -GfxSource $gfxSource

    Add-StepLog ("Captured: total frames {0}, janky {1} ({2}%), p50 {3}ms, p90 {4}ms, p95 {5}ms, p99 {6}ms" -f `
            (Format-GfxNumber $numbers['TotalFrames']), (Format-GfxNumber $numbers['JankyFrames']),
        (Format-GfxNumber $numbers['JankyPercent']), (Format-GfxNumber $numbers['Percentile50']),
        (Format-GfxNumber $numbers['Percentile90']), (Format-GfxNumber $numbers['Percentile95']),
        (Format-GfxNumber $numbers['Percentile99']))
    Add-StepLog "Evidence written to $EvidencePath"
    $scriptExitCode = 0
}
catch {
    $scriptExitCode = 1
    Write-Host "[guide-jank] FAILED: $($_.Exception.Message)"
}
finally {
    # Leave the box on Home. No stream was ever tuned, so the app is not force-stopped here.
    try {
        Invoke-BoxBAdb -AdbArgs "shell input keyevent $KEYCODE_HOME" -AllowFailure | Out-Null
        Add-StepLog 'Pressed HOME; the launcher is in front and the app process stays alive.'
    }
    catch {
        Add-StepLog "Could not press HOME: $($_.Exception.Message)"
    }

    try {
        Invoke-BoxBPowerShell -ScriptText @"
& '$AdbPath' -s '$Serial' shell rm -f '$RemoteUiDump' | Out-Null
Remove-Item -Recurse -Force -ErrorAction SilentlyContinue '$RemoteTmpDir'
exit 0
"@ | Out-Null
    }
    catch {
        Add-StepLog "Could not clean the emulator host temp files: $($_.Exception.Message)"
    }
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $LocalTmpDir

    if ($scriptExitCode -eq 0 -and $script:gfxNumbers) {
        Write-Host '[guide-jank] INFORMATIONAL ONLY - emulator frame counters, not a performance claim.'
        Write-Host ("[guide-jank] verdict: numbers captured ({0} burst(s)); nothing was installed or signed in." -f $script:burstsSent)
    }
    else {
        Write-Host '[guide-jank] verdict: no measurement (the frame counters could not be captured).'
    }
}

exit $scriptExitCode
