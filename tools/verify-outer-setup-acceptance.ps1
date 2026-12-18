param([Parameter(Mandatory)][string]$Setup)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or
   $env:GITHUB_REPOSITORY -ne 'demonerdpity/lx-pure-desktop' -or $env:GITHUB_REF -ne 'refs/heads/ci/outer-setup-acceptance'){
    throw 'Dedicated isolated Windows test only'
}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$Setup=(Resolve-Path -LiteralPath $Setup).Path
$sha=(Get-FileHash -LiteralPath $Setup -Algorithm SHA256).Hash
$dest=Join-Path $env:LOCALAPPDATA 'LX Outer Wizard Chosen Path'
$entry=Join-Path $dest 'LXPureDeskKotlin.exe'
$desktop=[Environment]::GetFolderPath('DesktopDirectory')
if(Test-Path $dest){throw 'Expected unused test destination'}
$previous=@(Get-ChildItem -LiteralPath $desktop -Filter '*LXPureDeskKotlin*.lnk')
if($previous.Count){throw 'Expected isolated fresh install with no product shortcut'}
$startInfo=Start-Process -FilePath $Setup -PassThru
$automationRoot=[Windows.Automation.AutomationElement]::RootElement
$all=[Windows.Automation.Condition]::TrueCondition
$sameSession=[Diagnostics.Process]::GetCurrentProcess().SessionId
$seenPath=$false
$setPath=$false
$sawOff=$false
$toggled=$false
$clickedFinish=$false
$last=''
$watch=[Diagnostics.Stopwatch]::StartNew()
function Invoke-Button($a) {
    $p=$null
    if($a.TryGetCurrentPattern([Windows.Automation.InvokePattern]::Pattern,[ref]$p)){
        $p.Invoke();return $true
    }
    return $false
}
try {
    while($watch.Elapsed.TotalSeconds -lt 105) {
        $top=@($automationRoot.FindAll([Windows.Automation.TreeScope]::Children,$all) | Where-Object {
            try {
                if($_.Current.Name -notmatch 'LXPureDeskKotlin'){return $false}
                $owner=Get-Process -Id $_.Current.ProcessId -ErrorAction SilentlyContinue
                return $owner.SessionId -eq $sameSession -and ($owner.Id -eq $startInfo.Id -or $owner.ProcessName -eq 'msiexec')
            } catch {return $false}
        }) | Select-Object -Last 1
        if(!$top){if($clickedFinish -and (Test-Path $entry)){break}; Start-Sleep -Milliseconds 250; continue}
        $items=@($top.FindAll([Windows.Automation.TreeScope]::Descendants,$all) | Where-Object {$_.Current.IsEnabled -and -not $_.Current.IsOffscreen})
        $pick=@($items | Where-Object {$_.Current.ControlType -eq [Windows.Automation.ControlType]::Button})
        $signature=($items | ForEach-Object {$_.Current.ControlType.ProgrammaticName+':'+$_.Current.Name}) -join ' | '
        if($signature -ne $last){Write-Host ('Exact product dialog controls: '+$signature);$last=$signature}
        $pBtn=$pick | Where-Object {($_.Current.Name -replace '&','').Trim() -match '^Change(\.{3}|…)?$'} | Select-Object -First 1
        $pathContext=($signature -match 'folder|install to|destination')
        if($pBtn){$seenPath=$true}
        $edit=$items | Where-Object {$_.Current.ControlType -eq [Windows.Automation.ControlType]::Edit} | Select-Object -Last 1
        $ok=$pick | Where-Object {($_.Current.Name -replace '&','').Trim() -eq 'OK'} | Select-Object -First 1
        if($edit -and $ok -and $seenPath -and !$setPath) {
            $val=$null
            if($edit.TryGetCurrentPattern([Windows.Automation.ValuePattern]::Pattern,[ref]$val) -and !$val.Current.IsReadOnly) {
                $val.SetValue($dest)
                if($val.Current.Value -ne $dest){throw 'Window did not retain the chosen folder'}
                if(!(Invoke-Button $ok)){throw 'Cannot confirm installer folder through real UI'}
                $setPath=$true; Start-Sleep -Milliseconds 450; continue
            }
        }
        if($seenPath -and !$setPath -and $pBtn) {
            if(!(Invoke-Button $pBtn)){throw 'Cannot open the outer installer folder chooser'}
            Start-Sleep -Milliseconds 450;continue
        }
        $shortcut=$items | Where-Object {
            $_.Current.ControlType -eq [Windows.Automation.ControlType]::CheckBox -and $_.Current.Name -match 'desktop'
        } | Select-Object -First 1
        if($shortcut -and !$toggled) {
            $tp=$null
            if(!$shortcut.TryGetCurrentPattern([Windows.Automation.TogglePattern]::Pattern,[ref]$tp)){throw 'Setup checkbox is not toggleable'}
            $sawOff=$tp.Current.ToggleState -eq [Windows.Automation.ToggleState]::Off
            if(!$sawOff){throw 'Desktop shortcut is selected by default'}
            $tp.Toggle()
            if($tp.Current.ToggleState -ne [Windows.Automation.ToggleState]::On){throw 'Desktop shortcut did not accept opt-in'}
            $toggled=$true
        }
        $next=$pick | Where-Object {
            ($_.Current.Name -replace '&','').Trim() -match '^(?:Next\s*>?|Install|Finish)$'
        } | Select-Object -First 1
        if($next) {
            $action=($next.Current.Name -replace '&','').Trim()
            if($action -eq 'Install' -and (!$setPath -or !$toggled)){
                throw 'Installer presented Install before verifying both requested choices'
            }
            if((Invoke-Button $next) -and $action -eq 'Finish'){$clickedFinish=$true}
        }
        Start-Sleep -Milliseconds 450
    }
    if(!$seenPath -or !$setPath -or !$sawOff -or !$toggled -or !$clickedFinish -or !(Test-Path $entry)){
        throw "Outer Setup not independently verified: reachedFolder=$seenPath setFolder=$setPath defaultOff=$sawOff optedIn=$toggled finished=$clickedFinish installed=$(Test-Path $entry)"
    }
    $shell=New-Object -ComObject WScript.Shell
    $link=@(Get-ChildItem -LiteralPath $desktop -Filter '*.lnk' | Where-Object {
        $shell.CreateShortcut($_.FullName).TargetPath -eq $entry
    })
    if($link.Count -ne 1){throw 'Missing exact opted-in shortcut target at custom path'}
    $app=Start-Process -FilePath $entry -PassThru
    try {
        $created=$false
        for($i=0;$i -lt 40;$i++){
            $app.Refresh()
            if($app.HasExited){throw 'Installed normal entry exited instead of showing its UI'}
            if($app.MainWindowHandle -ne 0 -and $app.MainWindowTitle -eq '轻雪音乐'){$created=$true;break}
            Start-Sleep -Milliseconds 250
        }
        if(!$created){throw 'Normal installed player window not found'}
    } finally {if(!$app.HasExited){$null=$app.CloseMainWindow()}}
    Write-Host "PASS outer Setup.exe SHA256=$sha : changed real folder, opted-in shortcut (default off), clicked Finish, shortcut points to custom path, normal player opened"
} finally {
    if(!$startInfo.HasExited){$startInfo.CloseMainWindow() | Out-Null}
}
