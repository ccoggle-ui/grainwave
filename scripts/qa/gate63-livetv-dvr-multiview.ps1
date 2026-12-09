#Requires -Version 7.0
<#
.SYNOPSIS
    Run the G7 TV DVR and multi-view journeys on emulator host.
.DESCRIPTION
    Uses D-pad and uiautomator through SSH. D1 creates a two-minute recording
    through the public gateway, plays it through the TV and deletes it in finally.
    D2 enters multi-view from the guide while a different channel is playing.
    D3 reports the unsupported third-tile path as skipped. D4 stops the app
    and checks the stream count against the count at startup.
    Set SILO_QA_USER and SILO_QA_PASSWORD for D1 and the D2/D3 capability check.
    Never pass secrets on the CLI.
    Exit 0 on success, 1 on failure, 3 when the app needs sign-in.
.PARAMETER Steps
    D1 through D4, as an array or comma-separated string.
.PARAMETER SkipInstall
    Use the already installed APK.
.PARAMETER KeepEmulator
    Leave the emulator running; the app is always force-stopped.
.EXAMPLE
    pwsh -NoProfile -File scripts/qa/gate63-livetv-dvr-multiview.ps1 -Steps D1 -SkipInstall -KeepEmulator
#>
[CmdletBinding()]
param(
    [string[]]$Steps = @('D1','D2','D3','D4'),
    [switch]$SkipInstall,
    [switch]$KeepEmulator,
    [string]$LocalApk = (Join-Path $PSScriptRoot '..\..\dist\androidTvApp-universal-debug.apk')
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$ProgressPreference = 'SilentlyContinue'
$target = $(if ($env:SILO_EMULATOR_SSH) { $env:SILO_EMULATOR_SSH } else { '<ssh-user>@192.0.2.20' })
$adb = 'C:\ci\android-sdk\platform-tools\adb.exe'
$serial = 'emulator-5554'
$package = 'us.beaconops.grainwave'
$activity = "$package/org.siloserver.silo.tv.MainTvActivity"
$remoteDir = 'C:\ci\outbox\grainwave\gate63-tmp'
$remoteApk = 'C:\ci\outbox\grainwave\gate63.apk'
$localDir = Join-Path $env:TEMP ("gate63-" + [guid]::NewGuid().ToString('N'))
$evidence = (Join-Path $PSScriptRoot '..\..\output\evidence')
$guardPath = (Join-Path $PSScriptRoot '..\..\tools\device\streams-guard.ps1')
$emulatorPath = $(if ($env:EMULATOR_INVOKE_PATH) { $env:EMULATOR_INVOKE_PATH } else { '<emulator-invoke-script>' })
$gateway = 'http://192.0.2.10:8996/livetv/api/v1'
$script:checks = [System.Collections.Generic.List[object]]::new()
$script:secrets = [System.Collections.Generic.List[string]]::new()
$script:signIn = $false
$script:recordId = $null
$script:token = $null
$multiViewLabel = 'Open in multi-view'
$script:d2StageIndex = 0
$script:d2LivePerf = [System.Collections.Generic.List[string]]::new()
$script:d2Keys = [System.Collections.Generic.List[string]]::new()
$script:recordKeys = $false

function Protect-Text([string]$text) {
    foreach ($secret in $script:secrets) {
        if ($secret) { $text = $text.Replace($secret, '<redacted>') }
    }
    $text = [regex]::Replace($text, '(?i)(bearer\s+)[^\s"'',;}]+', '$1<redacted>')
    return [regex]::Replace($text, '(?i)(token|password)(["'']?\s*[:=]\s*["'']?)[^"''\s,}]+', '$1$2<redacted>')
}
function Check([string]$name, [string]$status, [string]$detail = '') {
    $script:checks.Add([pscustomobject]@{ Status = $status; Name = $name })
    Write-Host (Protect-Text "[gate63] $status $name - $detail")
}
function Box([string]$scriptText) {
    $wrapped = "`$ProgressPreference='SilentlyContinue'; `$ErrorActionPreference='Stop';`n$scriptText"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($wrapped))
    $output = & ssh -o BatchMode=yes $target "powershell -NoProfile -NonInteractive -EncodedCommand $encoded" 2>&1
    return [pscustomobject]@{ Code = $LASTEXITCODE; Text = ($output | Out-String) }
}
function Adb([string]$command) {
    $result = Box "& '$adb' -s '$serial' $command; exit `$LASTEXITCODE"
    if ($result.Code -ne 0) { throw "adb command failed (exit $($result.Code))" }
    return $result.Text
}
function Key([int]$code) {
    if ($script:recordKeys) { [void]$script:d2Keys.Add("keyevent $code") }
    [void](Adb "shell input keyevent $code")
}
function Dump {
    $remoteXml = "$remoteDir\ui.xml"
    $deviceXml = '/sdcard/gate63-ui.xml'
    $result = Box @"
New-Item -ItemType Directory -Force '$remoteDir' | Out-Null
& '$adb' -s '$serial' shell rm -f '$deviceXml' | Out-Null
& '$adb' -s '$serial' shell uiautomator dump '$deviceXml' | Out-Null
if (`$LASTEXITCODE -ne 0) { exit 1 }
& '$adb' -s '$serial' pull '$deviceXml' '$remoteXml' | Out-Null
exit `$LASTEXITCODE
"@
    if ($result.Code -ne 0) { return $null }
    $localXml = Join-Path $localDir 'ui.xml'
    & scp -q -o BatchMode=yes "${target}:C:/ci/outbox/grainwave/gate63-tmp/ui.xml" $localXml 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { return $null }
    try { return [xml](Get-Content -Raw $localXml) } catch { return $null }
}
function Wait-Ui([scriptblock]$condition, [int]$seconds = 30) {
    $deadline = [DateTime]::UtcNow.AddSeconds($seconds)
    do {
        $tree = Dump
        if ($tree -and (& $condition $tree)) { return $tree }
    } while ([DateTime]::UtcNow -lt $deadline)
    return $null
}
function Find-Node([xml]$tree, [string]$pattern) {
    foreach ($node in $tree.SelectNodes('//node')) {
        if ($node.GetAttribute('text') -match $pattern -or $node.GetAttribute('content-desc') -match $pattern) { return $node }
    }
    return $null
}
function Focused([xml]$tree) {
    $nodes = @($tree.SelectNodes('//node[@focused="true"]'))
    if ($nodes.Count) { return $nodes[-1] }
    return $null
}
function Rect([string]$bounds) {
    if ($bounds -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        return @{ x1=[int]$Matches[1]; y1=[int]$Matches[2]; x2=[int]$Matches[3]; y2=[int]$Matches[4] }
    }
    return $null
}
function Select-Node([string]$pattern, [int]$attempts = 20) {
    for ($index = 0; $index -lt $attempts; $index++) {
        $tree = Dump
        if (-not $tree) { continue }
        $node = Find-Node $tree $pattern
        if (-not $node) { continue }
        $dest = Rect $node.GetAttribute('bounds')
        $focus = Focused $tree
        $current = if ($focus) { Rect $focus.GetAttribute('bounds') } else { $null }
        if (-not $dest) { continue }
        $x = ($dest.x1 + $dest.x2) / 2; $y = ($dest.y1 + $dest.y2) / 2
        if ($current -and $x -ge $current.x1 -and $x -le $current.x2 -and $y -ge $current.y1 -and $y -le $current.y2) {
            Key 23
            return $true
        }
        if (-not $current) { Key 20 }
        elseif ($y -lt $current.y1) { Key 19 }
        elseif ($y -gt $current.y2) { Key 20 }
        elseif ($x -lt $current.x1) { Key 21 }
        else { Key 22 }
    }
    return $false
}
function Screenshot([string]$name) {
    $result = Box @"
New-Item -ItemType Directory -Force '$remoteDir' | Out-Null
& '$adb' -s '$serial' shell screencap -p /sdcard/gate63.png
if (`$LASTEXITCODE -ne 0) { exit 1 }
& '$adb' -s '$serial' pull /sdcard/gate63.png '$remoteDir\screen.png' | Out-Null
exit `$LASTEXITCODE
"@
    if ($result.Code -ne 0) { throw 'screencap failed' }
    & scp -q -o BatchMode=yes "${target}:C:/ci/outbox/grainwave/gate63-tmp/screen.png" (Join-Path $evidence $name) 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'screenshot copy failed' }
}
function Guard {
    if (-not (Test-Path $guardPath)) { return $null }
    $output = & pwsh -NoProfile -NonInteractive -File $guardPath -Mode Check -TargetHost primary 2>&1
    if ($LASTEXITCODE -ne 0) { return $null }
    $numbers = @($output | ForEach-Object { "$_".Trim() } | Where-Object { $_ -match '^\d+$' })
    if ($numbers.Count) { return [int]$numbers[-1] }
    return $null
}
function Request([string]$method, [string]$uri, $body = $null, [string]$token = '') {
    $client = [Net.Http.HttpClient]::new()
    $client.Timeout = [TimeSpan]::FromSeconds(12)
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method), $uri)
    try {
        if ($token) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $token) }
        if ($null -ne $body) {
            $request.Content = [Net.Http.StringContent]::new(($body | ConvertTo-Json -Compress), [Text.Encoding]::UTF8, 'application/json')
        }
        $response = $client.Send($request)
        try {
            $text = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            $json = $null
            if ($text) { try { $json = $text | ConvertFrom-Json } catch { } }
            return [pscustomobject]@{ Status = [int]$response.StatusCode; Json = $json }
        } finally { $response.Dispose() }
    } finally { $request.Dispose(); $client.Dispose() }
}
function Open-Guide {
    for ($index = 0; $index -lt 8; $index++) { Key 19 }
    for ($index = 0; $index -lt 10; $index++) {
        $tree = Dump
        if ($tree) {
            $focus = Focused $tree
            if ($focus -and ($focus.OuterXml -match 'Live TV')) { Key 23; break }
        }
        Key 22
    }
    return Wait-Ui { param($tree) [bool](Find-Node $tree '^Live TV settings$') } 45
}
function Position([xml]$tree) {
    $node = Find-Node $tree '^\d+:\d\d(?::\d\d)? / \d+:\d\d'
    if (-not $node) { return $null }
    $value = $node.GetAttribute('text').Split('/')[0].Trim()
    $parts = @($value.Split(':') | ForEach-Object { [int]$_ })
    $seconds = 0
    foreach ($part in $parts) { $seconds = $seconds * 60 + $part }
    return $seconds
}

function Focus-AiringCell {
    for ($index = 0; $index -lt 30; $index++) {
        $tree = Dump
        if (-not $tree) { continue }
        $focus = Focused $tree
        if ($focus -and $focus.OuterXml -cmatch 'text="LIVE"') { return $tree }
        Key 20
    }
    return $null
}

function Enter-D2Stage([int]$number, [string]$name) {
    $script:d2StageIndex = $number
    $script:d2Stage = $name
    Write-Host "[gate63] D2 stage: $name"
}
function Save-D2Stage {
    $number = $script:d2StageIndex
    $name = $script:d2Stage
    if ($number -lt 1 -or -not $name) { return }
    $slug = ($name -replace '[^a-z0-9]+', '-').Trim('-')
    $base = "task-63-d2-stage-$number-$slug"
    try {
        $tree = Dump
        if ($tree) { $tree.Save((Join-Path $evidence "$base.xml")) }
        else { Write-Host "[gate63] D2 stage $number dump unavailable" }
    } catch { Write-Host (Protect-Text "[gate63] D2 stage $number dump failed: $($_.Exception.Message)") }
    try { Screenshot "$base.png" }
    catch { Write-Host (Protect-Text "[gate63] D2 stage $number screenshot failed: $($_.Exception.Message)") }
}
function Get-GuideChannelName([System.Xml.XmlElement]$cell) {
    $row = $cell.ParentNode
    while ($row -and $row.GetAttribute('class') -ne 'android.widget.HorizontalScrollView') { $row = $row.ParentNode }
    if (-not $row) { return $null }
    $previous = $row.PreviousSibling
    while ($previous) {
        if ($previous -is [System.Xml.XmlElement]) {
            $label = $previous.GetAttribute('text').Trim()
            if ($label -and $label -notmatch '^\d+$') { return $label }
        }
        $previous = $previous.PreviousSibling
    }
    return $null
}
function Test-D2Pixels([xml]$tree, [string]$path) {
    $players = @($tree.SelectNodes('//node[contains(@resource-id, ":id/exo_ad_overlay")]'))
    if ($players.Count -ne 2) { return $false }
    $rectangles = @($players | ForEach-Object { Rect $_.GetAttribute('bounds') } | Sort-Object { $_.x1 })
    if ($rectangles.Count -ne 2 -or -not $rectangles[0] -or -not $rectangles[1] -or
        $rectangles[0].x2 -gt $rectangles[1].x1) { return $false }
    Add-Type -AssemblyName System.Drawing
    $bitmap = [System.Drawing.Bitmap]::new($path)
    try {
        foreach ($rect in $rectangles) {
            if ($rect.x1 -lt 0 -or $rect.y1 -lt 0 -or $rect.x2 -gt $bitmap.Width -or $rect.y2 -gt $bitmap.Height -or
                $rect.x2 -le $rect.x1 -or $rect.y2 -le $rect.y1) { return $false }
            $minValue = 255; $maxValue = 0
            # Sample the inner video region, avoiding borders and bottom labels.
            for ($rowIndex = 2; $rowIndex -le 7; $rowIndex++) {
                for ($columnIndex = 2; $columnIndex -le 8; $columnIndex++) {
                    $x = [int]($rect.x1 + ($rect.x2 - $rect.x1) * $columnIndex / 10)
                    $y = [int]($rect.y1 + ($rect.y2 - $rect.y1) * $rowIndex / 10)
                    $pixel = $bitmap.GetPixel($x, $y)
                    $brightness = ([int]$pixel.R + [int]$pixel.G + [int]$pixel.B) / 3
                    $minValue = [Math]::Min($minValue, $brightness)
                    $maxValue = [Math]::Max($maxValue, $brightness)
                }
            }
            if ($maxValue -lt 16 -or ($maxValue - $minValue) -lt 10) { return $false }
        }
        return $true
    } finally { $bitmap.Dispose() }
}
function Add-D2LivePerf([string]$log) {
    foreach ($line in ($log -split "\r?\n")) {
        $text = "$line".Trim()
        if (-not $text -or $text -notmatch 'LivePerf') { continue }
        if ($text -notmatch '(?i)(tune_start|first_frame)') { continue }
        if (-not $script:d2LivePerf.Contains($text)) { [void]$script:d2LivePerf.Add($text) }
    }
}
function Get-DialogLabels([xml]$tree) {
    $labels = [System.Collections.Generic.List[string]]::new()
    foreach ($node in $tree.SelectNodes('//node')) {
        if ($node.GetAttribute('focusable') -ne 'true') { continue }
        if ($node.GetAttribute('enabled') -eq 'false') { continue }
        $candidates = @($node.GetAttribute('text'), $node.GetAttribute('content-desc'))
        foreach ($child in $node.SelectNodes('.//node')) {
            $candidates += @($child.GetAttribute('text'), $child.GetAttribute('content-desc'))
        }
        foreach ($candidate in $candidates) {
            $value = "$candidate".Trim()
            if ($value -and -not $labels.Contains($value)) { [void]$labels.Add($value) }
        }
    }
    return $labels
}

function Save-D2Failure {
    try {
        $tree = Dump
        if ($tree) { $tree.Save((Join-Path $evidence 'task-63-d2-failed-dump.xml')) }
        else { Write-Host '[gate63] D2 failure dump unavailable' }
    } catch { Write-Host (Protect-Text "[gate63] D2 failure dump failed: $($_.Exception.Message)") }
    try { Screenshot 'task-63-d2-failed.png' }
    catch { Write-Host (Protect-Text "[gate63] D2 failure screenshot failed: $($_.Exception.Message)") }
}

$stepList = @($Steps | ForEach-Object { "$_" -split '[,\s]+' } | Where-Object { $_ } | ForEach-Object { $_.ToUpperInvariant() } | Select-Object -Unique)
$baseline = $null
$exitCode = 0
$d2Stage = 'startup'
$d2FailureCaptured = $false
New-Item -ItemType Directory -Force $localDir, $evidence | Out-Null
try {
    if (@($stepList | Where-Object { $_ -notin @('D1','D2','D3','D4') }).Count) { throw 'Invalid step; use D1 through D4.' }
    $baseline = Guard
    if ($null -eq $baseline) { Check 'stream baseline' 'SKIP' 'streams-guard unavailable' }
    else { Check 'stream baseline' 'PASS' "count $baseline" }
    if (@($stepList | Where-Object { $_ -in @('D1','D2','D3') }).Count) {
        if (-not $SkipInstall) {
            if (-not (Test-Path $LocalApk)) { throw 'Debug APK not found' }
            $result = Box "New-Item -ItemType Directory -Force 'C:\ci\outbox\grainwave' | Out-Null"
            if ($result.Code -ne 0) { throw 'Cannot create remote APK directory' }
            & scp -q -o BatchMode=yes $LocalApk "${target}:C:/ci/outbox/grainwave/gate63.apk" 2>&1 | Out-Null
            if ($LASTEXITCODE -ne 0) { throw 'APK copy failed' }
            [void](Adb "install -r '$remoteApk'")
        }
        [void](Adb "shell am force-stop $package")
        [void](Adb "shell am start -W -n $activity")
        Start-Sleep -Seconds 50
        $tree = Wait-Ui { param($tree) (Find-Node $tree '^Home$') -or (Find-Node $tree 'Sign in|Username|Enter server address') } 40
        if (-not $tree -or -not (Find-Node $tree '^Home$')) { $script:signIn = $true; throw 'App is not on signed-in Home' }
        [void](Adb "shell am broadcast -a app.grainwave.livetv.debug.SET_GATEWAY -p $package --es url http://192.0.2.10:8996")
    }
    if ('D1' -in $stepList) {
        $qaUser = $env:SILO_QA_USER; $qaPassword = $env:SILO_QA_PASSWORD
        if (-not $qaUser -or -not $qaPassword) { throw 'D1 requires SILO_QA_USER and SILO_QA_PASSWORD' }
        $script:secrets.Add($qaUser); $script:secrets.Add($qaPassword)
        $login = Request 'POST' 'http://192.0.2.10:8095/api/v2/auth/login' @{ username=$qaUser; password=$qaPassword }
        if ($login.Status -ne 200 -or -not $login.Json.access_token) { throw "Silo login failed (HTTP $($login.Status))" }
        $script:token = [string]$login.Json.access_token; $script:secrets.Add($script:token)
        $catalog = Request 'GET' "$gateway/channels" $null $script:token
        if ($catalog.Status -ne 200 -or -not $catalog.Json.channels.Count) { throw "Channel catalog failed (HTTP $($catalog.Status))" }
        $channel = $catalog.Json.channels[0]
        $start = [DateTimeOffset]::UtcNow.AddSeconds(10)
        $title = 'gate63-' + [guid]::NewGuid().ToString('N')
        $created = Request 'POST' "$gateway/recordings" @{ channelId=[int]$channel.id; start=$start.ToString('o'); end=$start.AddMinutes(2).ToString('o'); title=$title } $script:token
        if ($created.Status -ne 201 -or -not $created.Json.id) { throw "Recording create failed (HTTP $($created.Status))" }
        $script:recordId = [string]$created.Json.id
        $deadline = [DateTime]::UtcNow.AddMinutes(4)
        $record = $null
        do {
            $list = Request 'GET' "$gateway/recordings" $null $script:token
            if ($list.Status -ne 200) { throw "Recording list failed (HTTP $($list.Status))" }
            $record = @($list.Json.recordings | Where-Object { [string]$_.id -eq $script:recordId }) | Select-Object -First 1
            if ($record.status -in @('failed','stopped')) { throw "Recording status $($record.status)" }
        } while (($null -eq $record -or $record.status -ne 'completed' -or -not $record.playable) -and [DateTime]::UtcNow -lt $deadline)
        if (-not $record -or $record.status -ne 'completed' -or -not $record.playable) { throw 'Recording did not complete within four minutes' }
        Check 'D1 recording completed' 'PASS'
        if (-not (Open-Guide)) { throw 'D1 cannot reach guide' }
        if (-not (Select-Node '^Recordings$')) { throw 'D1 cannot focus Recordings tab' }
        $tree = Wait-Ui { param($tree) [bool](Find-Node $tree ([regex]::Escape($title))) } 40
        if (-not $tree) { throw 'D1 created recording not visible in list' }
        $playNodes = @($tree.SelectNodes('//node[@text="Play" or @content-desc="Play"]'))
        if ($playNodes.Count -ne 1) { throw 'D1 cannot safely identify its Play button among multiple recordings' }
        Key 20
        $tree = Dump
        if (-not $tree -or -not (Focused $tree)) { throw 'D1 Down did not give a row focus' }
        if (-not (Select-Node '^Play$')) { throw 'D1 cannot focus Play with D-pad' }
        $tree = Wait-Ui { param($tree) $null -ne (Position $tree) } 45
        if (-not $tree) { throw 'D1 recording player overlay not visible' }
        $before = Position $tree
        Key 90
        $tree = Wait-Ui { param($tree) $value = Position $tree; $null -ne $value -and $value -ge ($before + 20) } 30
        if (-not $tree) { throw 'D1 position did not move by at least 20 seconds after +30 seek' }
        if (Find-Node $tree "Couldn't play that recording") { throw 'D1 player reports an error' }
        Screenshot 'task-63-silo-livetv-recording.png'
        Check 'D1 playback and seek' 'PASS' 'recording player position advanced after fast-forward'
        [void](Adb "shell am force-stop $package")
    }
    $accountLimit = $null
    if ('D2' -in $stepList -or 'D3' -in $stepList) {
        try {
            if (-not $script:token -and $env:SILO_QA_USER -and $env:SILO_QA_PASSWORD) {
                $script:secrets.Add($env:SILO_QA_USER); $script:secrets.Add($env:SILO_QA_PASSWORD)
                $capLogin = Request 'POST' 'http://192.0.2.10:8095/api/v2/auth/login' @{ username=$env:SILO_QA_USER; password=$env:SILO_QA_PASSWORD }
                if ($capLogin.Status -eq 200 -and $capLogin.Json.access_token) {
                    $script:token = [string]$capLogin.Json.access_token
                    $script:secrets.Add($script:token)
                }
            }
            if ($script:token) {
                $me = Request 'GET' "$gateway/me" $null $script:token
                if ($me.Status -eq 200 -and $null -ne $me.Json.streamLimit) { $accountLimit = [int]$me.Json.streamLimit }
            }
        } catch {
            Check 'account capability' 'SKIP' 'gateway capability request unavailable'
        }
        if ($null -eq $accountLimit) { Check 'account stream limit' 'SKIP' 'GET /me unavailable or credentials missing' }
        else { Check 'account stream limit' 'PASS' "GET /me streamLimit=$accountLimit; device cap is separate" }
    }
    $multiViewActionVisible = $null
    if ('D2' -in $stepList) {
        try {
            if ('D1' -in $stepList) {
                [void](Adb "shell am start -W -n $activity")
                $tree = Wait-Ui { param($tree) [bool](Find-Node $tree '^Home$') } 90
                if (-not $tree) { throw 'D2 cannot return to Home after D1' }
            }
            Enter-D2Stage 1 'tune'
            $d2Baseline = Guard
            [void](Adb 'logcat -c')
            $tree = Open-Guide
            if (-not $tree) { throw 'D2 cannot reach guide' }
            $tree = Focus-AiringCell
            if (-not $tree) { throw 'D2 cannot focus an airing guide cell' }
            $firstCell = Focused $tree
            $firstChannelName = Get-GuideChannelName $firstCell
            if (-not $firstChannelName) { throw 'D2 cannot identify the playing channel name in the guide dump' }
            $firstRect = Rect $firstCell.GetAttribute('bounds')
            if (-not $firstRect) { throw 'D2 airing cell has no bounds' }
            Key 23
            $deadline = [DateTime]::UtcNow.AddSeconds(45)
            $firstFrame = $false
            do {
                $log = Adb 'logcat -d -v brief -s LivePerf:I *:S'
                Add-D2LivePerf $log
                if ($log -match 'first_frame') { $firstFrame = $true; break }
            } while ([DateTime]::UtcNow -lt $deadline)
            if (-not $firstFrame) { throw 'D2 no LivePerf first_frame within 45 seconds' }
            Save-D2Stage
            Enter-D2Stage 2 'select other channel'
            Key 4
            $tree = Wait-Ui { param($tree) [bool](Find-Node $tree '^Live TV settings$') } 30
            if (-not $tree) { throw 'D2 Back did not return to guide' }
            $tree = Focus-AiringCell
            if (-not $tree) { throw 'D2 cannot refocus the airing cell' }
            $firstCell = Focused $tree
            $firstRect = Rect $firstCell.GetAttribute('bounds')
            Key 20
            $tree = Dump
            $secondCell = if ($tree) { Focused $tree } else { $null }
            $secondChannelName = if ($secondCell) { Get-GuideChannelName $secondCell } else { $null }
            $secondRect = if ($secondCell) { Rect $secondCell.GetAttribute('bounds') } else { $null }
            if (-not $secondRect -or -not $firstRect -or $secondRect.y1 -eq $firstRect.y1) {
                throw 'D2 Down did not focus a different guide channel row'
            }
            if (-not $secondChannelName -or $secondChannelName -eq $firstChannelName) {
                throw 'D2 cannot identify two distinct guide channel names'
            }
            Write-Host (Protect-Text "[gate63] D2 guide channels: $firstChannelName | $secondChannelName")
            Save-D2Stage
            Enter-D2Stage 3 'open actions'
            [void](Adb 'shell input keyevent --longpress 23')
            $dialog = Wait-Ui { param($tree) [bool](Find-Node $tree '^(Add to favorites|Remove from favorites)$') } 15
            if (-not $dialog) { throw 'D2 channel actions did not open after D-pad long press' }
            Save-D2Stage
            $dialogLabels = @(Get-DialogLabels $dialog)
            Write-Host (Protect-Text "[gate63] D2 actions: $($dialogLabels -join ' | ')")
            $multiViewActionVisible = $dialogLabels -contains $multiViewLabel
            Write-Host "[gate63] D2 multi-view label '$multiViewLabel' in dialog: $multiViewActionVisible"
            if (-not $multiViewActionVisible) {
                $reason = if ($accountLimit -eq 1) { 'GET /me streamLimit=1 caps maxTiles at 1' }
                    elseif ($null -eq $accountLimit) { 'GET /me unavailable; device maxTiles is not exposed by the gateway' }
                    else { "GET /me streamLimit=$accountLimit; device maxTiles is not exposed by the gateway" }
                Write-Host (Protect-Text "[gate63] D2 multi-view hidden; $reason.")
                throw 'multi-view action hidden (device capability or account limit)'
            }
            if ($accountLimit -eq 1) { throw 'D2 action visible despite GET /me streamLimit=1' }
            Enter-D2Stage 4 'choose multi-view action'
            [void](Adb 'logcat -c')
            $script:d2Keys.Clear()
            $script:recordKeys = $true
            $multiViewSelected = $false
            try {
                for ($attempt = 0; $attempt -lt 8; $attempt++) {
                    $tree = Dump
                    $focusLabel = $null
                    $targetVisible = $false
                    if ($tree) {
                        $targetVisible = [bool](Find-Node $tree ("^" + [regex]::Escape($multiViewLabel) + "$"))
                        $focusNode = Focused $tree
                        if ($focusNode) {
                            $candidates = @($focusNode.GetAttribute('text'), $focusNode.GetAttribute('content-desc'))
                            foreach ($child in $focusNode.SelectNodes('.//node')) {
                                $candidates += @($child.GetAttribute('text'), $child.GetAttribute('content-desc'))
                            }
                            $focusLabel = @($candidates | ForEach-Object { "$_".Trim() } | Where-Object { $_ } | Select-Object -First 1)
                        }
                    }
                    if ($focusLabel) {
                        Write-Host (Protect-Text "[gate63] D2 dialog focus: '$focusLabel' target-visible=$targetVisible")
                    } else {
                        Write-Host "[gate63] D2 dialog focus: unreadable target-visible=$targetVisible"
                    }
                    if ($focusLabel -and $focusLabel -eq $multiViewLabel) {
                        Key 23
                        $multiViewSelected = $true
                        break
                    }
                    Key 20
                }
                if ($multiViewSelected) {
                    $dialogGone = Wait-Ui { param($tree) -not (Find-Node $tree '^(Add to favorites|Remove from favorites)$') } 15
                    Write-Host "[gate63] D2 dialog closed after selecting multi-view: $([bool]$dialogGone)"
                }
            } finally { $script:recordKeys = $false }
            Write-Host "[gate63] D2 multi-view key sequence: $($script:d2Keys -join ' > ')"
            if (-not $multiViewSelected) { throw 'D2 cannot select Open in multi-view' }
            Save-D2Stage
            Enter-D2Stage 5 'tile check'
            $deadline = [DateTime]::UtcNow.AddSeconds(60)
            $tileSignal = $null
            $during = $null
            $guardObserved = $false
            $namesObserved = $false
            $audioOn = @(); $audioMuted = @()
            $tileTextsLogged = $false
            do {
                $tree = Dump
                $tileSignal = $null
                if ($tree) {
                    $nodes = @($tree.SelectNodes('//node'))
                    if (-not $tileTextsLogged) {
                        $tileTexts = [System.Collections.Generic.List[string]]::new()
                        foreach ($node in $nodes) {
                            foreach ($candidate in @($node.GetAttribute('text'), $node.GetAttribute('content-desc'))) {
                                $value = "$candidate".Trim()
                                if ($value -and -not $tileTexts.Contains($value)) { [void]$tileTexts.Add($value) }
                                if ($tileTexts.Count -ge 20) { break }
                            }
                            if ($tileTexts.Count -ge 20) { break }
                        }
                        Write-Host (Protect-Text "[gate63] D2 tile texts: $($tileTexts -join ' | ')")
                        $tileTextsLogged = $true
                    }
                    $audioOn = @($nodes | Where-Object { $_.GetAttribute('state-description') -eq 'Audio on' -or $_.GetAttribute('content-desc') -match '\bAudio on\b' })
                    $audioMuted = @($nodes | Where-Object { $_.GetAttribute('state-description') -eq 'Audio muted' -or $_.GetAttribute('content-desc') -match '\bAudio muted\b' })
                    $firstVisible = [bool](Find-Node $tree ("^" + [regex]::Escape($firstChannelName) + "$"))
                    $secondVisible = [bool](Find-Node $tree ("^" + [regex]::Escape($secondChannelName) + "$"))
                    $namesObserved = $firstVisible -and $secondVisible
                    $badStatus = Find-Node $tree 'Tuning\.\.\.|Channel unavailable|Not enough decoders'
                    if (-not $badStatus) {
                        if ($namesObserved) { $tileSignal = 'both guide channel names in UI dump' }
                        elseif ($audioOn.Count -eq 1 -and $audioMuted.Count -eq 1) { $tileSignal = 'one Audio on and one Audio muted UI node' }
                        else {
                            Screenshot 'task-63-d2-pixel-check.png'
                            if (Test-D2Pixels $tree (Join-Path $evidence 'task-63-d2-pixel-check.png')) {
                                $tileSignal = 'pixel fallback: two separate player regions have non-black varied pixels'
                            }
                        }
                    }
                }
                $countNow = Guard
                if ($null -ne $countNow) {
                    $guardObserved = $true
                    $during = $countNow
                    if ($null -ne $d2Baseline -and $during -gt $d2Baseline + 2) {
                        throw "D2 stream count $during exceeds pre-multiview baseline $d2Baseline + 2"
                    }
                }
                $guardSatisfied = $null -eq $d2Baseline -or ($guardObserved -and $during -eq $d2Baseline + 2)
                if ($tileSignal -and $guardSatisfied) { break }
            } while ([DateTime]::UtcNow -lt $deadline)
            if (-not $tileSignal) {
                throw 'D2 two tiles not observed: both guide channel names were not exposed together in the UI dump; audio and pixel fallback did not establish two tiles'
            }
            if ($null -ne $d2Baseline -and $guardObserved -and $during -ne $d2Baseline + 2) {
                throw "D2 streams did not rise by 2: pre-multiview $d2Baseline, observed $during"
            }
            if ($null -eq $d2Baseline -or -not $guardObserved) { Check 'D2 stream bound' 'SKIP' 'streams-guard unavailable before or during multi-view' }
            else { Check 'D2 stream bound' 'PASS' "count $during, pre-multiview baseline $d2Baseline" }
            if ($audioOn.Count -eq 1 -and $audioMuted.Count -eq 1) { Check 'D2 audio focus' 'PASS' 'one Audio on and one Audio muted' }
            elseif ($audioOn.Count -eq 0 -and $audioMuted.Count -eq 0) { Check 'D2 audio focus' 'SKIP' 'UI dump does not expose tile stateDescription' }
            else { throw "D2 audio semantics: $($audioOn.Count) on, $($audioMuted.Count) muted" }
            Screenshot 'task-63-silo-livetv-multiview.png'
            Check 'D2 two tiles' 'PASS' $tileSignal
            Save-D2Stage
            Key 4
            $fatal = Adb 'logcat -d -v brief'
            if ($fatal -match '(?s)FATAL EXCEPTION:.*?Process: us\.beaconops\.grainwave(?:,|\s)') { throw 'D2 package FATAL EXCEPTION in logcat' }
            Check 'D2 fatal logcat' 'PASS' 'no package FATAL EXCEPTION'
        } catch {
            Write-Host "[gate63] D2 failed at stage: $d2Stage"
            Save-D2Stage
            Save-D2Failure
            $d2FailureCaptured = $true
            throw
        } finally {
            [void](Adb "shell am force-stop $package")
        }
    }
    if ('D3' -in $stepList) {
        if ($null -ne $accountLimit -and $null -ne $multiViewActionVisible) {
            Check 'D3 observed entry' 'PASS' "GET /me streamLimit=$accountLimit; multi-view action visible=$multiViewActionVisible"
        }
        Check 'D3 third tile' 'SKIP' 'No in-session add-tile action; device maxTiles and the hidden-entry branch cannot be verified from /me alone.'
    }
} catch {
    if ('D2' -in $stepList -and -not $d2FailureCaptured) {
        Write-Host "[gate63] D2 failed before journey at stage: $d2Stage"
        Save-D2Failure
    }
    Check 'journey' 'FAIL' $_.Exception.Message
    if ($script:signIn) { $exitCode = 3 } else { $exitCode = 1 }
} finally {
    if ($script:recordId -and $script:token) {
        try {
            $deleted = Request 'DELETE' "$gateway/recordings/$([uri]::EscapeDataString($script:recordId))" $null $script:token
            if ($deleted.Status -in @(200,204,404)) { Check 'D1 cleanup' 'PASS' }
            else { Check 'D1 cleanup' 'FAIL' "DELETE returned HTTP $($deleted.Status)"; $exitCode = 1 }
        } catch { Check 'D1 cleanup' 'FAIL' $_.Exception.GetType().Name; $exitCode = 1 }
    }
    try { [void](Adb "shell am force-stop $package") } catch { Check 'force-stop' 'FAIL' $_.Exception.Message; $exitCode = 1 }
    if ('D4' -in $stepList) {
        if ($null -eq $baseline) { Check 'D4 streams returned' 'SKIP' 'baseline unavailable' }
        else {
            $deadline = [DateTime]::UtcNow.AddSeconds(60)
            $after = $null
            do { $after = Guard } while ($null -ne $after -and $after -gt $baseline -and [DateTime]::UtcNow -lt $deadline)
            if ($null -eq $after) { Check 'D4 streams returned' 'SKIP' 'streams-guard unavailable' }
            elseif ($after -le $baseline) { Check 'D4 streams returned' 'PASS' "count $after, baseline $baseline" }
            else { Check 'D4 streams returned' 'FAIL' "count $after, baseline $baseline"; $exitCode = 1 }
        }
    }
    if (-not $KeepEmulator -and (Test-Path $emulatorPath)) {
        & pwsh -NoProfile -NonInteractive -File $emulatorPath stop -HostName $target 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { Check 'emulator stop' 'FAIL' "exit $LASTEXITCODE"; $exitCode = 1 }
    }
    Remove-Item -Recurse -Force $localDir -ErrorAction SilentlyContinue
    $passCount = @($script:checks | Where-Object Status -eq 'PASS').Count
    $failCount = @($script:checks | Where-Object Status -eq 'FAIL').Count
    $skipCount = @($script:checks | Where-Object Status -eq 'SKIP').Count
    $verdict = if ($failCount -or $exitCode) { 'FAIL' } else { 'PASS' }
    Write-Host "[gate63] verdict: $verdict ($passCount pass, $failCount fail, $skipCount skip)"
}
exit $exitCode
