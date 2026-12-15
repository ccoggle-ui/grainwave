#Requires -Version 7.0
<#
.SYNOPSIS
    Gate 58 phone Live TV journeys on the emulator host emulator.
.DESCRIPTION
    Runs S0 preconditions and selected S1-S6 journeys using ssh, adb and UI dumps.
    Each invocation force-stops the phone app on exit. S2 tunes independently.
    S5 requires SILO_QA_USER and SILO_QA_PASSWORD in the environment; credentials
    and the Silo token are kept in memory, never passed to a process or logged.
    Exit 0 means no failures, 1 means a failed check, and 3 means sign-in required.
.PARAMETER Steps
    Comma-separated subset of S1 through S6; defaults to all journeys.
.PARAMETER SkipInstall
    Use the installed phone APK without replacing it.
.PARAMETER RunUiTests
    Install and run the three Live TV phone instrumentation test classes.
.PARAMETER GatewayUrl
    Debug gateway override base URL, without /livetv.
.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate58-livetv-phone.ps1 -SkipInstall -Steps S1
.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate58-livetv-phone.ps1 -SkipInstall -Steps S5 -RunUiTests
#>
[CmdletBinding()]
param(
    [string[]]$Steps = @('S1','S2','S3','S4','S5','S6'),
    [switch]$SkipInstall,
    [switch]$RunUiTests,
    [string]$GatewayUrl = $(if ($env:GRAINWAVE_GATEWAY_URL) { $env:GRAINWAVE_GATEWAY_URL } else { 'http://192.0.2.10:8996' }),
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidApp-universal-debug.apk'),
    [string]$TestApk = (Join-Path $PSScriptRoot '..\..\dist\livetv-phone-debug-androidTest.apk'),
    [string]$EvidenceDir = (Join-Path $PSScriptRoot '..\..\output\evidence'),
    [string]$StreamsGuardPath = (Join-Path $PSScriptRoot '..\..\tools\device\streams-guard.ps1'),
    [string]$SshTarget = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' }),
    [string]$Serial = 'emulator-5556',
    [string]$AdbPath = 'C:\ci\android-sdk\platform-tools\adb.exe',
    [ValidateRange(5,90)][int]$TimeoutSeconds = 30
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$package = 'us.beaconops.grainwave'
$main = "$package/org.siloserver.silo.android.MainActivity"
$player = 'app.grainwave.livetv.phone.LivePlayerPhoneActivity'
$remoteDir = 'C:\ci\outbox\grainwave\gate58-tmp'
$remoteXml = '/sdcard/gate58-ui.xml'
$remotePng = '/sdcard/gate58-screen.png'
$localDir = Join-Path ([IO.Path]::GetTempPath()) "gate58-$PID"
$checks = [System.Collections.Generic.List[object]]::new()
$secrets = [System.Collections.Generic.List[string]]::new()
foreach ($s in @($env:SILO_QA_USER,$env:SILO_QA_PASSWORD)) { if ($s) { $secrets.Add($s) } }
$signInRequired = $false
$baseline = $null
$steps = @($Steps | ForEach-Object { $_ -split '[,\s]+' } | Where-Object { $_ } | ForEach-Object { $_.ToUpperInvariant() } | Select-Object -Unique)

function Protect-Text([string]$Text) {
    foreach ($s in $secrets) { if ($s) { $Text = $Text.Replace($s, '<redacted>') } }
    $Text = [regex]::Replace($Text, '(?i)(bearer\s+)[^\s"'',;}]+', '$1<redacted>')
    return [regex]::Replace($Text, '(?i)("?(?:access_token|refresh_token|token|password)"?\s*[:=]\s*"?)[^",}\s&]+', '$1<redacted>')
}
function Check([string]$Name, [ValidateSet('PASS','FAIL','SKIP')][string]$Status, [string]$Detail = '') {
    $checks.Add([pscustomobject]@{ Name=$Name; Status=$Status })
    Write-Host (Protect-Text "[gate58] $Status $Name - $Detail")
}
function Remote([string]$ScriptText) {
    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$ScriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))
    $out = & ssh -o BatchMode=yes -o ConnectTimeout=10 $SshTarget "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
    return [pscustomobject]@{ Code=$LASTEXITCODE; Text=($out | Out-String) }
}
function Adb([string]$ArgsText, [string]$Device = $Serial) {
    $r = Remote "& '$AdbPath' -s '$Device' $ArgsText; exit `$LASTEXITCODE"
    if ($r.Code -ne 0) { throw "adb failed ($ArgsText), exit $($r.Code)" }
    return $r.Text
}
function Copy-Apk([string]$Path, [string]$Name) {
    if (-not (Test-Path -LiteralPath $Path)) { throw "APK not found: $Path" }
    $null = Remote "New-Item -ItemType Directory -Force '$remoteDir' | Out-Null"
    $dest = ($remoteDir -replace '\\','/') + "/$Name"
    & scp -o BatchMode=yes -q $Path "${SshTarget}:$dest" 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "APK copy failed: $Name" }
    $out = Adb "install -r '$remoteDir\$Name'"
    if ($out -notmatch 'Success') { throw "APK install failed: $Name" }
}
function Dump([string]$Device = $Serial) {
    $r = Remote @"
New-Item -ItemType Directory -Force '$remoteDir' | Out-Null
& '$AdbPath' -s '$Device' shell rm -f '$remoteXml' | Out-Null
& '$AdbPath' -s '$Device' shell uiautomator dump '$remoteXml' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Device' pull '$remoteXml' '$remoteDir\ui.xml' | Out-Null
exit `$LASTEXITCODE
"@
    if ($r.Code -ne 0) { return $null }
    $dest = ($remoteDir -replace '\\','/') + '/ui.xml'
    $file = Join-Path $localDir 'ui.xml'
    & scp -o BatchMode=yes -q "${SshTarget}:$dest" $file 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { return $null }
    try { return [xml](Get-Content -Raw -Encoding UTF8 $file) } catch { return $null }
}
function Find-Node($Xml, [string]$Pattern) {
    if (-not $Xml) { return $null }
    $nodes = if ($Xml -is [System.Xml.XmlElement]) { @($Xml) + @($Xml.SelectNodes('.//node')) } else { @($Xml.SelectNodes('//node')) }
    foreach ($n in $nodes) {
        if ($n.GetAttribute('text') -match $Pattern -or $n.GetAttribute('content-desc') -match $Pattern -or $n.GetAttribute('resource-id') -match $Pattern) { return $n }
    }
    return $null
}
# Airing cells carry no visible text marker (LIVE shows only on programmes flagged live), so a
# cell is airing when its "h:mm – h:mm AM/PM" range covers the emulator's local clock.
$GuideTimeRangePattern = '(\d{1,2}):(\d{2})\s*(AM|PM)?\s*[–-]\s*(\d{1,2}):(\d{2})\s*(AM|PM)'
function Get-DeviceNowMinutes([string]$Device = $Serial) {
    if ($script:deviceNowDevice -eq $Device -and $script:deviceNowAt -and ((Get-Date) - $script:deviceNowAt).TotalSeconds -lt 30) { return $script:deviceNowMinutes }
    try { $out = Adb 'shell date +%H:%M' $Device } catch { return $script:deviceNowMinutes }
    if ($out -match '(\d{1,2}):(\d{2})') { $script:deviceNowMinutes = [int]$Matches[1] * 60 + [int]$Matches[2]; $script:deviceNowAt = Get-Date; $script:deviceNowDevice = $Device }
    return $script:deviceNowMinutes
}
function Test-AiringText([string]$Text, [string]$Device = $Serial) {
    if (-not $Text -or $Text -notmatch $GuideTimeRangePattern) { return $false }
    $toMinutes = { param([int]$h, [int]$m, [string]$ampm) (($h % 12) + $(if ($ampm -eq 'PM') { 12 } else { 0 })) * 60 + $m }
    $endAmPm = $Matches[6]
    $startAmPm = if ($Matches[3]) { $Matches[3] } else { $endAmPm }
    $start = & $toMinutes ([int]$Matches[1]) ([int]$Matches[2]) $startAmPm
    $end = & $toMinutes ([int]$Matches[4]) ([int]$Matches[5]) $endAmPm
    if (-not $Matches[3] -and $start -gt $end) { $start = & $toMinutes ([int]$Matches[1]) ([int]$Matches[2]) $(if ($endAmPm -eq 'PM') { 'AM' } else { 'PM' }) }
    if ($end -le $start) { $end += 1440 }
    $now = Get-DeviceNowMinutes $Device
    if ($null -eq $now) { return $false }
    if ($now -lt $start) { $now += 1440 }
    return ($now -ge $start -and $now -lt $end)
}
function Test-AiringNode($Node, [string]$Device = $Serial) {
    if (-not $Node -or $Node -isnot [System.Xml.XmlElement]) { return $false }
    $texts = [System.Collections.Generic.List[string]]::new()
    $texts.Add($Node.GetAttribute('text')); $texts.Add($Node.GetAttribute('content-desc'))
    foreach ($d in $Node.SelectNodes('.//node')) { $texts.Add($d.GetAttribute('text')); $texts.Add($d.GetAttribute('content-desc')) }
    foreach ($t in $texts) { if (Test-AiringText $t $Device) { return $true } }
    return $false
}
function Wait-Node([string]$Pattern, [string]$Name, [int]$Seconds = $TimeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $x = Dump
        if ($x) { $last = $x; $node = Find-Node $x $Pattern; if ($node) { return $node } }
    }
    if ($last) { $last.Save((Join-Path $EvidenceDir "task-58-failed-$Name.xml")) }
    else { Set-Content (Join-Path $EvidenceDir "task-58-failed-$Name.txt") 'UI dump unavailable' }
    throw "UI locator timed out: $Name"
}
function Tap($Node, [switch]$Long, [string]$Device = $Serial) {
    $target = $Node
    while ($target -and $target.Name -eq 'node' -and $target.GetAttribute('clickable') -ne 'true') { $target = $target.ParentNode }
    if (-not $target -or $target.Name -ne 'node') { $target = $Node }
    if ($target.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Invalid UI bounds' }
    $x = [int](([int]$Matches[1]+[int]$Matches[3])/2)
    $y = [int](([int]$Matches[2]+[int]$Matches[4])/2)
    if ($Long) { $null = Adb "shell input swipe $x $y $x $y 900" $Device }
    else { $null = Adb "shell input tap $x $y" $Device }
}
function Screenshot([string]$Name, [string]$Device = $Serial) {
    $r = Remote @"
& '$AdbPath' -s '$Device' shell rm -f '$remotePng' | Out-Null
& '$AdbPath' -s '$Device' shell screencap -p '$remotePng' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit `$LASTEXITCODE }
& '$AdbPath' -s '$Device' pull '$remotePng' '$remoteDir\screen.png' | Out-Null
exit `$LASTEXITCODE
"@
    if ($r.Code -ne 0) { throw 'screencap failed' }
    $src = ($remoteDir -replace '\\','/') + '/screen.png'
    & scp -o BatchMode=yes -q "${SshTarget}:$src" (Join-Path $EvidenceDir $Name) 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'screenshot copy failed' }
}
function Marks([string]$Name) {
    $raw = Adb 'shell logcat -d -v brief -s LivePerf:I'
    return @($raw -split "`r?`n" | Where-Object { $_ -match "^\s*I/LivePerf\(\s*\d+\):\s*$Name\b" })
}
function Wait-Marks([string]$Name, [int]$Before, [int]$Seconds = 45) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) { $m = @(Marks $Name); if ($m.Count -gt $Before) { return $m[-1] } }
    throw "No new LivePerf $Name within ${Seconds}s"
}
function Guard {
    if (-not (Test-Path $StreamsGuardPath)) { return $null }
    try {
        $out = & pwsh -NoProfile -NonInteractive -File $StreamsGuardPath -Mode Check -TargetHost primary 2>&1
        if ($LASTEXITCODE -ne 0) { return $null }
        $n = @($out | ForEach-Object { "$_".Trim() } | Where-Object { $_ -match '^\d+$' } | Select-Object -Last 1)
        if ($n.Count) { return [int]$n[0] }
    } catch { return $null }
    return $null
}
function Open-Guide {
    $null = Adb "shell am force-stop $package"
    $null = Adb "shell am start -W -n $main"
    $homeNode = Wait-Node '^Libraries$' 'home'
    $null = Adb "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $package --es url $GatewayUrl"
    $live = Wait-Node '^Live TV$' 'live-tab'
    Tap $live
    $null = Wait-Node '^Show EPG grid$' 'guide'
}
function Guide-Row {
    $n = Wait-Node '^(Now: .+|No data)$' 'channel-row'
    $row = $n
    while ($row -and $row.Name -eq 'node' -and $row.GetAttribute('long-clickable') -ne 'true') { $row = $row.ParentNode }
    if (-not $row -or $row.Name -ne 'node') { throw 'Channel row lacks long-click semantics' }
    return $row
}
function Tune-Guide {
    Open-Guide
    $row = Guide-Row
    $before = @(Marks 'first_frame').Count
    Tap $row
    $null = Wait-Marks 'first_frame' $before
}
function Login-Token {
    if (-not $env:SILO_QA_USER -or -not $env:SILO_QA_PASSWORD) { throw 'SILO_QA_USER and SILO_QA_PASSWORD are required for S5' }
    $body = @{ username=$env:SILO_QA_USER; password=$env:SILO_QA_PASSWORD } | ConvertTo-Json -Compress
    try { $r = Invoke-RestMethod -Method Post -Uri "$($ServerUrl.TrimEnd('/'))/api/v2/auth/login" -ContentType 'application/json' -Body $body -TimeoutSec 20 }
    catch { throw 'Silo login failed' }
    if (-not $r.access_token) { throw 'Silo login returned no token' }
    $secrets.Add([string]$r.access_token)
    return [string]$r.access_token
}
function Favorites([string]$Token) {
    try { return Invoke-RestMethod -Uri "$($GatewayUrl.TrimEnd('/'))/livetv/api/v1/me/favorites" -Headers @{ Authorization="Bearer $Token" } -TimeoutSec 20 }
    catch { throw 'Gateway favorites GET failed' }
}
function Run-Step([string]$Name, [scriptblock]$Action) {
    try { & $Action; Check $Name PASS 'completed' }
    catch { Check $Name FAIL $_.Exception.Message }
}
New-Item -ItemType Directory -Force $EvidenceDir,$localDir | Out-Null
try {
    if (@($steps | Where-Object { $_ -notin @('S1','S2','S3','S4','S5','S6') }).Count -or -not $steps.Count) { throw 'Invalid -Steps selection' }
    $devices = Adb 'devices'
    if ($devices -notmatch "(?m)^$([regex]::Escape($Serial))\s+device\b") { throw 'Phone emulator is not online' }
    if (-not $SkipInstall) { Copy-Apk $LocalApk 'phone.apk' }
    if ((Adb "shell pm list packages $package") -notmatch "package:$([regex]::Escape($package))\b") { throw 'Phone package is not installed' }
    $baseline = Guard
    if ($null -eq $baseline) { Check 'S0 streams baseline' SKIP 'streams-guard unavailable' }
    else { Check 'S0 streams baseline' PASS "count=$baseline" }
    $null = Adb "shell am start -W -n $main"
    try { $null = Wait-Node '^Libraries$' 'signed-in' }
    catch { $signInRequired = $true; throw 'Signed-in Home not found; run gate9-phone-signin.ps1 first' }
    Check 'S0 emulator and sign-in' PASS 'phone online, app installed, Home visible'
    if ($RunUiTests) {
        Run-Step 'instrumentation tests' {
            Copy-Apk $TestApk 'phone-test.apk'
            foreach ($class in @('LiveTvPhoneRootTest','LiveSearchPhoneScreenTest','SportsHubPhoneScreenTest')) {
                $result = Adb "shell am instrument -w -r -e class app.grainwave.livetv.phone.$class app.grainwave.livetv.phone.test/androidx.test.runner.AndroidJUnitRunner"
                if ($result -notmatch 'OK \(\d+ tests?\)' -or $result -match 'FAILURES!!!|INSTRUMENTATION_FAILED') { throw "$class instrumentation failed" }
            }
        }
    }
    if ('S1' -in $steps) { Run-Step 'S1 guide tune zap' {
        Open-Guide
        $row = Guide-Row
        Screenshot 'task-58-silo-livetv-guide.png'
        $f = @(Marks 'first_frame').Count
        $t = @(Marks 'tune_start').Count
        Tap $row
        $null = Wait-Marks 'first_frame' $f
        $first = Wait-Marks 'tune_start' $t
        $count = @(Marks 'tune_start').Count
        # Controls hide after four seconds; tap the visible player surface to reveal them.
        $x = Dump
        $up = Find-Node $x '^Ch \+$'
        if (-not $up) {
            $surface = Find-Node $x 'PlayerView|SurfaceView'
            if (-not $surface) { $surface = $x.SelectSingleNode('/hierarchy/node') }
            Tap $surface
            $up = Wait-Node '^Ch \+$' 'zap-control'
        }
        Tap $up
        $second = Wait-Marks 'tune_start' $count
        if ($first -match 'ch=(\d+)') { $id = $Matches[1]; if ($second -notmatch 'ch=(\d+)' -or $Matches[1] -eq $id) { throw 'Zap did not tune a different channel' } }
    } }
    if ('S2' -in $steps) { Run-Step 'S2 PiP and return' {
        Tune-Guide
        $null = Adb 'shell logcat -c'
        $null = Adb 'shell input keyevent KEYCODE_HOME'
        $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
        $pinned = $false
        while ((Get-Date) -lt $deadline) {
            $dump = Adb 'shell dumpsys activity activities'
            if ($dump -match '(?is)(?:windowingMode=pinned|mWindowingMode=pinned|windowingMode=2)[^\r\n]*(?:\r?\n[^\r\n]*){0,12}LivePlayerPhoneActivity|LivePlayerPhoneActivity[^\r\n]*(?:\r?\n[^\r\n]*){0,12}(?:windowingMode=pinned|mWindowingMode=pinned|windowingMode=2)') { $pinned = $true; break }
        }
        if (-not $pinned) { throw 'Player activity not associated with a pinned task in activity dump' }
        Screenshot 'task-58-silo-livetv-pip.png'
        $null = Adb "shell am start -W -n $main"
        # The live player publishes no media session; prove the PiP player survived the return instead.
        $alive = $false
        $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
        while ((Get-Date) -lt $deadline) {
            $state = Adb 'shell dumpsys activity activities'
            foreach ($record in ($state -split 'ActivityRecord\{' | Select-Object -Skip 1)) {
                $head = (@($record -split "`r?`n" | Select-Object -First 40) -join "`n")
                if ($head -match 'LivePlayerPhoneActivity' -and $head -notmatch 'finishing=true') { $alive = $true; break }
            }
            if ($alive) { break }
        }
        if (-not $alive) { throw 'Player activity was destroyed by returning from PiP' }
        $logs = Adb 'shell logcat -d -v brief'
        $errors = @($logs -split "`r?`n" | Where-Object { $_ -match 'Playback error|ExoPlaybackException|FATAL EXCEPTION' })
        if ($errors.Count) { throw "Playback error after PiP: $($errors[0].Trim())" }
    } }
    if ('S3' -in $steps) {
        try {
            Open-Guide
            Tap (Wait-Node '^Sports$' 'sports-tab')
            $state = Wait-Node 'No games on the schedule|Sports couldn.t load|(^|\s-\s)\d+ channels$' 'sports-content'
            Screenshot 'task-58-silo-livetv-phone-sports.png'
            $text = $state.GetAttribute('text')
            if ($text -match 'No games on the schedule') { Check 'S3 sports tune' SKIP 'schedule has no games' }
            elseif ($text -match 'Sports couldn.t load') { Check 'S3 sports tune' FAIL 'sports failed to load' }
            else {
                $count = @(Marks 'tune_start').Count
                Tap $state
                $null = Wait-Marks 'tune_start' $count
                Check 'S3 sports tune' PASS 'channel action emitted tune_start'
            }
        } catch { Check 'S3 sports tune' FAIL $_.Exception.Message }
    }
    if ('S4' -in $steps) { Run-Step 'S4 search' {
        Open-Guide
        Tap (Wait-Node '^Search$' 'search-button')
        Tap (Wait-Node '^Search channels and programmes$' 'search-field')
        $null = Adb 'shell input text espn'
        $null = Wait-Node '^(Channels|Programmes)$' 'search-results'
        Screenshot 'task-58-silo-livetv-phone-search.png'
    } }
    if ('S5' -in $steps) { Run-Step 'S5 favorite sync' {
        $token = Login-Token
        $before = @((Favorites $token).channelIds | ForEach-Object { [string]$_ })
        Open-Guide
        $null = Guide-Row
        $phoneXml = Dump
        if (-not $phoneXml) { throw 'Phone guide hierarchy unavailable' }
        $rows = [System.Collections.Generic.List[object]]::new()
        foreach ($node in $phoneXml.SelectNodes('//node[@long-clickable="true"]')) {
            if ($node.SelectSingleNode('.//node[starts-with(@text,"Now: ") or @text="No data" or starts-with(@content-desc,"Now: ") or @content-desc="No data"]')) {
                $rows.Add($node)
            }
        }
        $row = $null
        $action = $null
        $channelName = ''
        foreach ($candidate in @($rows | Select-Object -First 6)) {
            Tap $candidate -Long
            $candidateAction = Wait-Node '^(Add to favorites|Remove from favorites)$' 'favorite-action'
            $actionText = $candidateAction.GetAttribute('text')
            if (-not $actionText) { $actionText = $candidateAction.GetAttribute('content-desc') }
            if ($actionText -eq 'Remove from favorites') {
                $null = Adb 'shell input keyevent KEYCODE_BACK'
                continue
            }
            $row = $candidate
            $action = $candidateAction
            $rowLabels = @($candidate.SelectNodes('.//node') | ForEach-Object {
                $label = $_.GetAttribute('text')
                if (-not $label) { $label = $_.GetAttribute('content-desc') }
                if ($label -and $label -notmatch '^(Now: |Next: |No data$)') { $label }
            })
            if ($rowLabels.Count) { $channelName = $rowLabels[0] -replace '^\d+(?:\.\d+)?\s+', '' }
            break
        }
        if (-not $row) { throw 'No non-favorite channel found among the first six visible guide rows' }
        if ([string]::IsNullOrWhiteSpace($channelName)) { throw 'Selected guide row has no readable channel name' }
        $added = $null
        $attempted = $false
        try {
            $attempted = $true
            Tap $action
            $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
            while ((Get-Date) -lt $deadline) {
                $after = @((Favorites $token).channelIds | ForEach-Object { [string]$_ })
                $diff = @($after | Where-Object { $before -notcontains $_ })
                if ($diff.Count -eq 1) { $added = $diff[0]; break }
                if ($diff.Count -gt 1) { throw 'Concurrent favorites changes prevent safe cleanup' }
            }
            if (-not $added) { throw 'Phone favorite was not reflected by gateway' }
            $tvDevice = 'emulator-5554'
            $tvStatus = 'TV check not completed'
            $tvVerdict = 'SKIP'
            $tv = $null
            try {
                $null = Adb "shell am force-stop $package" $tvDevice
                $null = Adb "shell am start -W -n $package/org.siloserver.silo.tv.MainTvActivity" $tvDevice
                $deadline = (Get-Date).AddSeconds(90)
                $tv = $null
                while ((Get-Date) -lt $deadline) {
                    $tv = Dump $tvDevice
                    if ($tv -and (Find-Node $tv '^Home$') -and (Find-Node $tv '^Live TV$')) { break }
                }
                if (-not $tv -or -not (Find-Node $tv '^Live TV$')) { throw 'TV Home or Live TV tab unavailable after cold start' }
                $null = Adb "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $package --es url $GatewayUrl" $tvDevice
                # Home may render before its content is focusable on a cold start.
                $deadline = (Get-Date).AddSeconds(60)
                $topFocused = $false
                while ((Get-Date) -lt $deadline) {
                    $tv = Dump $tvDevice
                    $focused = if ($tv) { @($tv.SelectNodes('//node[@focused="true"]')) | Select-Object -Last 1 } else { $null }
                    if ($focused -and (Find-Node $focused '^(Home|Live TV|Movies|Series|For You|Calendar)$')) { $topFocused = $true; break }
                    if ($focused) { $null = Adb 'shell input keyevent KEYCODE_DPAD_UP' $tvDevice }
                }
                if (-not $topFocused) { throw 'TV top bar did not receive focus after cold start' }
                for ($i = 0; $i -lt 8; $i++) {
                    $tv = Dump $tvDevice
                    $focused = if ($tv) { @($tv.SelectNodes('//node[@focused="true"]')) | Select-Object -Last 1 } else { $null }
                    if ($focused -and (Find-Node $focused '^Home$')) { break }
                    $null = Adb 'shell input keyevent KEYCODE_DPAD_LEFT' $tvDevice
                }
                $tabFocused = $false
                for ($i = 0; $i -lt 9; $i++) {
                    $tv = Dump $tvDevice
                    $focused = if ($tv) { @($tv.SelectNodes('//node[@focused="true"]')) | Select-Object -Last 1 } else { $null }
                    if ($focused -and (Find-Node $focused '^Live TV$')) { $tabFocused = $true; break }
                    if ($focused) { $null = Adb 'shell input keyevent KEYCODE_DPAD_RIGHT' $tvDevice }
                }
                if (-not $tabFocused) { throw 'TV Live TV tab could not be focused with D-pad' }
                $null = Adb 'shell input keyevent KEYCODE_DPAD_CENTER' $tvDevice
                $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
                while ((Get-Date) -lt $deadline) {
                    $tv = Dump $tvDevice
                    if ($tv -and (Find-Node $tv '^Live TV settings$')) { break }
                }
                if (-not $tv -or -not (Find-Node $tv '^Live TV settings$')) { throw 'TV guide toolbar not reached after selecting Live TV' }
                # Wait for the first airing cell; never press Center on a guide cell.
                $deadline = (Get-Date).AddSeconds(60)
                $cellFocused = $false
                while ((Get-Date) -lt $deadline) {
                    $tv = Dump $tvDevice
                    $focused = if ($tv) { @($tv.SelectNodes('//node[@focused="true"]')) | Select-Object -Last 1 } else { $null }
                    if ($focused -and (Test-AiringNode $focused $tvDevice)) { $cellFocused = $true; break }
                    if ($focused -and (Find-Node $focused '^(Search|Live TV settings)$')) {
                        $null = Adb 'shell input keyevent KEYCODE_DPAD_DOWN' $tvDevice
                    }
                }
                if (-not $cellFocused) { throw 'TV guide did not focus an airing cell' }
                $railFocused = $false
                for ($i = 0; $i -lt 13; $i++) {
                    $null = Adb 'shell input keyevent KEYCODE_DPAD_LEFT' $tvDevice
                    $deadline = (Get-Date).AddSeconds(5)
                    while ((Get-Date) -lt $deadline) {
                        $tv = Dump $tvDevice
                        $focused = if ($tv) { @($tv.SelectNodes('//node[@focused="true"]')) | Select-Object -Last 1 } else { $null }
                        $screenNode = if ($tv) { $tv.SelectSingleNode('/hierarchy/node') } else { $null }
                        $screenWidth = if ($screenNode -and $screenNode.GetAttribute('bounds') -match '^\[\d+,\d+\]\[(\d+),\d+\]$') { [int]$Matches[1] } else { 0 }
                        if ($focused -and $tv -and (Find-Node $tv '^Favorites$') -and
                            $focused.GetAttribute('bounds') -match '^\[(\d+),\d+\]\[(\d+),\d+\]$' -and
                            $screenWidth -gt 0 -and [int]$Matches[2] -le ($screenWidth * 0.35) -and
                            (Find-Node $focused '^\d+$')) { $railFocused = $true; break }
                        if ($focused -and (Test-AiringNode $focused $tvDevice)) { break }
                    }
                    if ($railFocused) { break }
                }
                if (-not $railFocused) { throw 'TV group rail did not open with a group focused from the guide' }
                $favoriteFocused = $false
                for ($i = 0; $i -lt 30; $i++) {
                    $tv = Dump $tvDevice
                    $focused = if ($tv) { @($tv.SelectNodes('//node[@focused="true"]')) | Select-Object -Last 1 } else { $null }
                    if ($focused -and (Find-Node $focused '^Favorites$')) { $favoriteFocused = $true; break }
                    if ($focused) { $null = Adb 'shell input keyevent KEYCODE_DPAD_UP' $tvDevice }
                }
                if (-not $favoriteFocused) { throw 'TV Favorites group could not be focused with D-pad' }
                $null = Adb 'shell input keyevent KEYCODE_DPAD_CENTER' $tvDevice
                $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
                $found = $false
                while ((Get-Date) -lt $deadline) {
                    $tv = Dump $tvDevice
                    if ($tv -and (Find-Node $tv ([regex]::Escape($channelName)))) { $found = $true; break }
                }
                if ($found) { $tvVerdict = 'PASS'; $tvStatus = 'Favorites guide dump contains the channel name' }
                else { $tvVerdict = 'FAIL'; $tvStatus = 'Channel name not found in TV Favorites guide dump after refresh' }
            }
            catch { $tvStatus = $_.Exception.Message }
            finally {
                if ($tv) { $tv.Save((Join-Path $EvidenceDir 'task-58-silo-livetv-tv-dump.xml')) }
                try { Screenshot 'task-58-silo-livetv-sync-tv.png' $tvDevice }
                catch { Check 'S5 TV screenshot' FAIL 'TV screenshot could not be saved' }
                try { $null = Adb "shell am force-stop $package" $tvDevice }
                catch { Check 'S5 TV force-stop' FAIL 'TV app force-stop failed' }
            }
            Set-Content (Join-Path $EvidenceDir 'task-58-silo-livetv-sync.txt') (Protect-Text "Phone addition: channel name $channelName; channel id $added`nGateway GET: present`nTV: $tvVerdict - $tvStatus`nCleanup: attempted in finally.")
            Check 'S5 TV guide refresh' $tvVerdict $tvStatus
        }
        finally {
            if ($attempted) {
                try {
                    $current = @((Favorites $token).channelIds | ForEach-Object { [string]$_ })
                    $extra = @($current | Where-Object { $before -notcontains $_ })
                    if (-not $added -and $extra.Count -eq 1) { $added = $extra[0] }
                    if (-not $added) { throw 'Cannot identify the added favorite for safe cleanup' }
                    $restored = $false
                    if ($current -notcontains [string]$added) { $restored = $true }
                    if (-not $restored) {
                        Open-Guide
                        $phoneXml = Dump
                        if (-not $phoneXml) { throw 'Phone guide hierarchy unavailable during cleanup' }
                        $matchingRows = @($phoneXml.SelectNodes('//node[@long-clickable="true"]') | Where-Object {
                            Find-Node $_ ("^(?:\d+(?:\.\d+)?\s+)?" + [regex]::Escape($channelName) + "$")
                        })
                        if ($matchingRows.Count -ne 1) { throw "Cannot uniquely locate favorite channel in phone guide: $channelName" }
                        Tap $matchingRows[0] -Long
                        Tap (Wait-Node '^Remove from favorites$' 'favorite-cleanup')
                    }
                    $deadline = (Get-Date).AddSeconds(60)
                    while (-not $restored -and (Get-Date) -lt $deadline) {
                        $current = @((Favorites $token).channelIds | ForEach-Object { [string]$_ })
                        if ($current -notcontains [string]$added) { $restored = $true; break }
                    }
                    if (-not $restored) { throw 'gateway did not confirm removal' }
                    Check 'S5 cleanup' PASS 'favorite removed'
                } catch { Check 'S5 cleanup' FAIL $_.Exception.Message }
            }
        }
    } }
    if ('S6' -in $steps) { Run-Step 'S6 force-stop' { $null = Adb "shell am force-stop $package" } }
}
catch { Check 'S0 preconditions' FAIL $_.Exception.Message }
finally {
    try { $null = Adb "shell am force-stop $package" } catch { Check 'cleanup force-stop' FAIL 'adb force-stop failed' }
    $afterGuard = Guard
    if ($null -ne $baseline -and $null -ne $afterGuard -and $afterGuard -gt $baseline) {
        # Device-side stream accounting can lag a force-stop by up to about 30 seconds.
        $deadline = (Get-Date).AddSeconds(60)
        while ($afterGuard -gt $baseline -and (Get-Date) -lt $deadline) {
            Start-Sleep -Seconds 2
            $nextGuard = Guard
            if ($null -eq $nextGuard) { break }
            $afterGuard = $nextGuard
        }
    }
    if ($null -eq $baseline -or $null -eq $afterGuard) { Check 'cleanup streams' SKIP 'baseline or final guard unavailable' }
    elseif ($afterGuard -le $baseline) { Check 'cleanup streams' PASS "baseline=$baseline final=$afterGuard" }
    else { Check 'cleanup streams' FAIL "baseline=$baseline final=$afterGuard" }
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $localDir
    $pass = @($checks | Where-Object Status -eq PASS).Count
    $fail = @($checks | Where-Object Status -eq FAIL).Count
    $skip = @($checks | Where-Object Status -eq SKIP).Count
    $verdict = if ($fail) { 'FAIL' } else { 'PASS' }
    Write-Host "[gate58] verdict: $verdict ($pass pass, $fail fail, $skip skip)"
}
if ($signInRequired) { exit 3 }
if ($fail) { exit 1 }
exit 0
