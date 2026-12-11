#Requires -Version 7.0
# SPDX-License-Identifier: AGPL-3.0-or-later
<#
.SYNOPSIS
    Sign a connected real device into Grainwave and capture Home.
.DESCRIPTION
    Uses local adb, D-pad on TV and UI-derived taps on phone. Existing app data
    is preserved unless -Clear is given. Set SILO_QA_USER and SILO_QA_PASSWORD
    in the environment. Credentials are sent to adb shell over stdin, never in
    process arguments.
.PARAMETER Kind
    Device type: phone or tv.
.PARAMETER Serial
    Connected adb serial. Defaults to the selected real device in devices.json.
.PARAMETER ServerUrl
    Silo server address typed into the app. Defaults to $env:SILO_SERVER_URL or
    http://192.0.2.10:8095. Use your public HTTPS URL (e.g. https://silo.example.invalid)
    so the public gateway advertises its /livetv endpoint and the Live TV tab exists.
.PARAMETER Clear
    Runs `pm clear us.beaconops.grainwave` before launching, so onboarding
    starts from a fresh state.
.EXAMPLE
    pwsh tools/device/signin.ps1 -Kind tv -ServerUrl https://silo.example.invalid -Clear
#>
[CmdletBinding()]
param(
    [ValidateSet('phone', 'tv')]
    [string]$Kind = 'tv',
    [string]$Serial,
    [string]$ServerUrl = $(if ($env:SILO_SERVER_URL) { $env:SILO_SERVER_URL } else { 'http://192.0.2.10:8095' }),
    [switch]$Clear
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$adbPath = if ($env:ADB_PATH) { $env:ADB_PATH } else { 'adb' }
$packageName = 'us.beaconops.grainwave'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$inventory = Get-Content -Raw (Join-Path $PSScriptRoot 'devices.json') | ConvertFrom-Json
$targetTier = if ($Kind -eq 'tv') { 'real-4k' } else { 'real-phone' }
$device = $inventory | Where-Object { $_.tier -eq $targetTier } | Select-Object -First 1
if (-not $device) { throw "Device inventory entry not found for tier: $targetTier" }
if (-not $Serial) {
    $Serial = if ($device.ip) { "$($device.ip):$($device.adbPort)" } else { $device.serial }
}
$qaUser = $env:SILO_QA_USER
$qaPassword = $env:SILO_QA_PASSWORD
if ([string]::IsNullOrEmpty($qaUser) -or [string]::IsNullOrEmpty($qaPassword)) {
    throw 'SILO_QA_USER and SILO_QA_PASSWORD must be set.'
}
$activity = if ($Kind -eq 'tv') { 'org.siloserver.silo.tv.MainTvActivity' } else { 'org.siloserver.silo.android.MainActivity' }
$dumpPath = '/sdcard/grainwave_signin_ui.xml'
$screenPath = '/sdcard/grainwave_signin_screen.png'
$localXml = Join-Path ([IO.Path]::GetTempPath()) ("grainwave-signin-" + [guid]::NewGuid().ToString('N') + '.xml')

function Invoke-Adb {
    param([Parameter(Mandatory)][string[]]$Arguments)
    $result = & $adbPath -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb failed (exit $LASTEXITCODE)." }
    return ($result | Out-String)
}

function Send-Text {
    param([Parameter(Mandatory)][string]$Text)
    if ($Text -match '[\r\n\0]') { throw 'Input text cannot contain CR, LF or NUL.' }
    $quoted = "'" + $Text.Replace(' ', '%s').Replace("'", "'\''") + "'"
    $startInfo = [Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $adbPath
    foreach ($part in @('-s', $Serial, 'shell')) { [void]$startInfo.ArgumentList.Add($part) }
    $startInfo.UseShellExecute = $false
    $startInfo.RedirectStandardInput = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($startInfo)
    try {
        $process.StandardInput.Write("input text $quoted`nexit`n")
        $process.StandardInput.Close()
        $outputTask = $process.StandardOutput.ReadToEndAsync()
        $errorTask = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        [void]$outputTask.GetAwaiter().GetResult()
        [void]$errorTask.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) { throw 'adb shell text input failed.' }
    } finally { $process.Dispose() }
}

function Test-ServerUrlMatch {
    param([string]$Actual, [string]$Expected)
    if ([string]::IsNullOrEmpty($Actual)) { return $false }
    $left = $Actual.Trim().TrimEnd('/')
    $right = $Expected.Trim().TrimEnd('/')
    return [string]::Equals($left, $right, [StringComparison]::OrdinalIgnoreCase)
}

function Get-Ui {
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    while ([DateTime]::UtcNow -lt $deadline) {
        $dumpResult = & $adbPath -s $Serial shell uiautomator dump $dumpPath 2>&1 | Out-String
        $dumpExit = $LASTEXITCODE
        if ($dumpResult -match 'null root node' -or [string]::IsNullOrWhiteSpace($dumpResult)) {
            Start-Sleep -Seconds 3
            continue
        }
        if ($dumpExit -ne 0 -or $dumpResult -notmatch 'UI hierchary dumped to|UI hierarchy dumped to') {
            throw 'uiautomator dump failed.'
        }
        Invoke-Adb @('pull', $dumpPath, $localXml) | Out-Null
        return [xml](Get-Content -Raw -Encoding UTF8 $localXml)
    }
    throw 'uiautomator did not return a root node within 90 seconds.'
}

function Find-Node {
    param([xml]$Xml, [string]$Pattern, [switch]$ClickableOnly)
    foreach ($node in $Xml.SelectNodes('//node')) {
        if ($node.GetAttribute('text') -match $Pattern -or $node.GetAttribute('content-desc') -match $Pattern) {
            if (-not $ClickableOnly) { return $node }
            $current = $node
            while ($current -is [System.Xml.XmlElement] -and $current.Name -eq 'node') {
                if ($current.GetAttribute('clickable') -eq 'true') { return $current }
                $current = $current.ParentNode
            }
        }
    }
    return $null
}

function Tap-Node {
    param([System.Xml.XmlElement]$Node)
    $current = $Node
    while ($current -is [System.Xml.XmlElement] -and $current.Name -eq 'node') {
        if ($current.GetAttribute('clickable') -eq 'true') { $Node = $current; break }
        $current = $current.ParentNode
    }
    if ($Node.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'Invalid UI bounds.' }
    $x = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
    $y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
    Invoke-Adb @('shell', 'input', 'tap', "$x", "$y") | Out-Null
}

function Send-Key {
    param([int]$Key)
    Invoke-Adb @('shell', 'input', 'keyevent', "$Key") | Out-Null
}

function Clear-FocusedText {
    # Select all (Ctrl+A, keycombination 113 29) in the focused field, then
    # delete, so a retry replaces the old value instead of appending to it.
    Invoke-Adb @('shell', 'input', 'keycombination', '113', '29') | Out-Null
    Send-Key 67
}

function Focus-Text {
    param([string]$Pattern, [int]$Direction, [int]$MaxMoves = 6)
    for ($index = 0; $index -le $MaxMoves; $index++) {
        $ui = Get-Ui
        $focused = $ui.SelectSingleNode('//node[@focused="true"]')
        if ($focused -and (Find-Node ([xml]("<root>" + $focused.OuterXml + "</root>")) $Pattern)) { return }
        if ($index -lt $MaxMoves) { Send-Key $Direction; Start-Sleep -Milliseconds 350 }
    }
    throw 'Could not move focus to the requested control.'
}

function Wait-Ui {
    param([scriptblock]$Condition, [int]$Seconds = 30)
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $ui = Get-Ui
        if (& $Condition $ui) { return $ui }
        Start-Sleep -Milliseconds 800
    }
    throw 'Timed out waiting for the expected screen.'
}

function Is-Home {
    param([xml]$Xml)
    if ($Kind -eq 'tv') { return [bool]((Find-Node $Xml '^Home$') -and (Find-Node $Xml 'Search')) }
    return [bool]((Find-Node $Xml '^Home$') -and (Find-Node $Xml '^Libraries$'))
}

try {
    if ($Clear) {
        Invoke-Adb @('shell', 'pm', 'clear', $packageName) | Out-Null
        Write-Host 'Cleared app data; onboarding will start fresh.'
    }
    $startResult = Invoke-Adb @('shell', 'am', 'start', '-W', '-n', "$packageName/$activity")
    if ($startResult -notmatch 'Status:\s*ok') {
        $deadline = [DateTime]::UtcNow.AddSeconds(60)
        $resumed = $false
        while ([DateTime]::UtcNow -lt $deadline) {
            $activityDump = Invoke-Adb @('shell', 'dumpsys', 'activity', 'activities')
            if ($activityDump -match "(?m)^.*(?:mResumedActivity|topResumedActivity).*$([regex]::Escape($activity))") { $resumed = $true; break }
            Start-Sleep -Seconds 3
        }
        if (-not $resumed) { throw 'App activity did not resume.' }
    }
    $ui = Wait-Ui {
        param($view)
        (Is-Home $view) -or (Find-Node $view "Who['’]s watching|Signed in as|Manage profiles|Enter server address|Enter your\s+server address|Connect to\s+your server|Sign in with a password") -or
        $view.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]') -or
        $view.SelectSingleNode('//node[@resource-id="com.android.permissioncontroller:id/permission_allow_button"]')
    }
    $allow = $ui.SelectSingleNode('//node[@resource-id="com.android.permissioncontroller:id/permission_allow_button"]')
    if ($allow) { Tap-Node $allow; $ui = Wait-Ui { param($view) (Find-Node $view 'Connect to\s+your server') -or $view.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]') -or (Is-Home $view) } }
    if ($Kind -eq 'tv' -and (Find-Node $ui 'Enter server address')) {
        Focus-Text 'Enter server address' 20 4
        Send-Key 23
        $ui = Wait-Ui { param($view) Find-Node $view 'Enter your\s+server address' }
    }
    if (Find-Node $ui 'Enter your\s+server address|Connect to\s+your server') {
        $field = $ui.SelectSingleNode('//node[@class="android.widget.EditText"]')
        if (-not $field) { throw 'Server address field not found.' }
        if ($Kind -eq 'phone') { Tap-Node $field } elseif ($field.GetAttribute('focused') -ne 'true') { Focus-Text 'media\.example\.com|server' 19 4 }
        $clear = Find-Node $ui '^Clear$' -ClickableOnly
        if ($Kind -eq 'phone' -and $clear) { Tap-Node $clear } else {
            $existing = $field.GetAttribute('text')
            if ($existing) { for ($index = 0; $index -lt ($existing.Length + 4); $index++) { Send-Key 67 } }
        }
        Send-Text $ServerUrl
        $ui = Get-Ui
        $field = $ui.SelectSingleNode('//node[@class="android.widget.EditText"]')
        if (-not $field -or -not (Test-ServerUrlMatch $field.GetAttribute('text') $ServerUrl)) { throw 'Server address was not entered correctly.' }
        if ($Kind -eq 'tv') { Focus-Text '^Connect$' 20 5; Send-Key 23 } else {
            $button = Find-Node $ui '^Continue$' -ClickableOnly
            if (-not $button) { throw 'Continue button not found.' }
            Tap-Node $button
        }
        $ui = Wait-Ui { param($view) (Find-Node $view 'Connect without encryption\?|Sign in with a password|Error:|Could not|Unable to|unreachable') -or $view.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]') }
        if (Find-Node $ui 'Connect without encryption\?') {
            if ($Kind -eq 'tv') { Focus-Text '^Connect$' 22 3; Send-Key 23 } else {
                $button = Find-Node $ui '^Connect$' -ClickableOnly
                if (-not $button) { throw 'Cleartext Connect button not found.' }
                Tap-Node $button
            }
            $ui = Wait-Ui { param($view) (Find-Node $view 'Sign in with a password|Error:|Could not|Unable to|unreachable') -or $view.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]') }
        }
        if (Find-Node $ui 'Error:|Could not|Unable to|unreachable') { throw 'Server connection failed.' }
    }
    if ($Kind -eq 'tv' -and (Find-Node $ui 'Sign in with a password') -and -not $ui.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')) {
        Focus-Text 'Sign in with a password' 20 4
        Send-Key 23
        $ui = Wait-Ui { param($view) $view.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]') }
    }
    $userField = $ui.SelectSingleNode('//node[@class="android.widget.EditText" and @password="false"]')
    $passwordField = $ui.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')
    if ($userField -and $passwordField) {
        if ($Kind -eq 'phone') { Tap-Node $userField } elseif ($userField.GetAttribute('focused') -ne 'true') { Focus-Text 'Username' 19 4 }
        Clear-FocusedText
        Send-Text $qaUser
        if ($Kind -eq 'phone') {
            $ui = Get-Ui
            $passwordField = $ui.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true"]')
            if (-not $passwordField) { throw 'Password field disappeared.' }
            Tap-Node $passwordField
        } else { Send-Key 20 }
        $ui = Get-Ui
        if (-not $ui.SelectSingleNode('//node[@class="android.widget.EditText" and @password="true" and @focused="true"]')) { throw 'Password field did not gain focus.' }
        Clear-FocusedText
        Send-Text $qaPassword
        if ($Kind -eq 'tv') { Send-Key 20; Focus-Text '^Sign in$' 21 4; Send-Key 23 } else {
            $ui = Get-Ui
            $button = Find-Node $ui '^Sign in$' -ClickableOnly
            if (-not $button) { throw 'Sign in button not found.' }
            Tap-Node $button
        }
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    $reachedHome = $false
    while ([DateTime]::UtcNow -lt $deadline) {
        $ui = Get-Ui
        if (Is-Home $ui) { $reachedHome = $true; break }
        if (Find-Node $ui '^Error:|Incorrect username or password|Invalid username or password|That sign-in didn.t work|Unable to sign in|couldn.t sign') { throw 'Sign-in was rejected.' }
        if (Find-Node $ui "Who['’]s watching|Signed in as|Manage profiles") {
            if ($Kind -eq 'tv') { Send-Key 23 } else {
                $profile = $null
                foreach ($node in $ui.SelectNodes('//node[@clickable="true"]')) {
                    $summary = ($node.SelectNodes('.//node') | ForEach-Object { $_.GetAttribute('text') + ' ' + $_.GetAttribute('content-desc') }) -join ' '
                    $summary = $node.GetAttribute('text') + ' ' + $node.GetAttribute('content-desc') + ' ' + $summary
                    if ($summary -match 'Change server|Change account|Sign out|Manage|Add profile|^\s*Add\s*$') { continue }
                    if ($node.GetAttribute('bounds') -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$' -and (([int]$Matches[2] + [int]$Matches[4]) / 2) -ge 400 -and (([int]$Matches[2] + [int]$Matches[4]) / 2) -le 1800 -and $summary.Trim()) { $profile = $node; break }
                }
                if (-not $profile) { throw 'Profile tile not found.' }
                Tap-Node $profile
            }
        } elseif ($Kind -eq 'phone') {
            $allow = $ui.SelectSingleNode('//node[@resource-id="com.android.permissioncontroller:id/permission_allow_button"]')
            if ($allow) { Tap-Node $allow } else {
                $dismiss = Find-Node $ui '^Skip$|^Got it$|^Done$|^No thanks$|^Not now$|^Maybe later$' -ClickableOnly
                if ($dismiss) { Tap-Node $dismiss }
            }
        }
        Start-Sleep -Milliseconds 900
    }
    if (-not $reachedHome) { throw 'Did not reach Home.' }
    $evidenceDir = Join-Path $repoRoot 'output/evidence'
    New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
    $screenshot = Join-Path $evidenceDir "task-68-signin-$Kind.png"
    Invoke-Adb @('shell', 'screencap', '-p', $screenPath) | Out-Null
    Invoke-Adb @('pull', $screenPath, $screenshot) | Out-Null
    Write-Host "Reached Home; saved $screenshot."
} finally {
    Remove-Item -LiteralPath $localXml -Force -ErrorAction SilentlyContinue
    & $adbPath -s $Serial shell rm -f $dumpPath $screenPath 2>&1 | Out-Null
}
