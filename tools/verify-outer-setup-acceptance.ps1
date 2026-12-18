param([Parameter(Mandatory)][string]$Setup)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or
   $env:GITHUB_REPOSITORY -ne 'demonerdpity/lx-pure-desktop' -or $env:GITHUB_REF -ne 'refs/heads/ci/outer-setup-acceptance'){
    throw 'Dedicated isolated Windows test only'
}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
Add-Type @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class LxOuterNative {
    [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h,StringBuilder name,int len);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern IntPtr SendMessageTimeout(IntPtr h,uint msg,IntPtr wp,IntPtr lp,uint flags,uint millis,out UIntPtr result);
    [DllImport("user32.dll", CharSet=CharSet.Unicode, EntryPoint="SendMessageTimeoutW")] static extern IntPtr SetMessageTimeout(IntPtr h,uint msg,IntPtr wp,string text,uint flags,uint millis,out UIntPtr result);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern int GetWindowText(IntPtr h,StringBuilder text,int len);
    public static string Class(int id) { var b=new StringBuilder(100); if(id!=0) GetClassName(new IntPtr(id),b,b.Capacity); return b.ToString(); }
    public static int Control(int id,uint msg) { UIntPtr r; if(SendMessageTimeout(new IntPtr(id),msg,IntPtr.Zero,IntPtr.Zero,2,2500,out r)==IntPtr.Zero) return -1; return (int)r.ToUInt32(); }
    public static bool SetText(int id,string text) { UIntPtr r; return SetMessageTimeout(new IntPtr(id),12,IntPtr.Zero,text,2,2500,out r)!=IntPtr.Zero && r.ToUInt32()!=0; }
    public static string Text(int id) {var b=new StringBuilder(520);GetWindowText(new IntPtr(id),b,b.Capacity);return b.ToString();}
    public static void Activate(int id) {SetForegroundWindow(new IntPtr(id));}
}
'@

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
    $handle=$a.Current.NativeWindowHandle
    return ([LxOuterNative]::Class($handle) -eq 'Button' -and [LxOuterNative]::Control($handle,245) -ge 0)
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
        $pick=@($items | Where-Object {$_.Current.ControlType -eq [Windows.Automation.ControlType]::Button -or [LxOuterNative]::Class($_.Current.NativeWindowHandle) -eq 'Button'})
        $signature=($items | ForEach-Object {$_.Current.ControlType.ProgrammaticName+'/'+[LxOuterNative]::Class($_.Current.NativeWindowHandle)+':'+$_.Current.Name}) -join ' | '
        if($signature -ne $last){Write-Host ('Exact product dialog controls: '+$signature);$last=$signature}
        [LxOuterNative]::Activate($top.Current.NativeWindowHandle)
        $pBtn=$pick | Where-Object {($_.Current.Name -replace '&','').Trim() -match '^Change(\.{3}|…)?$'} | Select-Object -First 1
        if($pBtn){$seenPath=$true}
        $edit=$items | Where-Object {$_.Current.ControlType -eq [Windows.Automation.ControlType]::Edit -or [LxOuterNative]::Class($_.Current.NativeWindowHandle) -in @('Edit','RichEdit20W')} | Select-Object -Last 1
        $ok=$pick | Where-Object {($_.Current.Name -replace '&','').Trim() -eq 'OK'} | Select-Object -First 1
        if($edit -and $ok -and $seenPath -and !$setPath) {
            $val=$null
            if($edit.TryGetCurrentPattern([Windows.Automation.ValuePattern]::Pattern,[ref]$val) -and !$val.Current.IsReadOnly) {
                $val.SetValue($dest)
                if($val.Current.Value -ne $dest){throw 'Window did not retain the chosen folder'}
            } else {
                $editHandle=$edit.Current.NativeWindowHandle
                if([LxOuterNative]::Class($editHandle) -notin @('Edit','RichEdit20W') -or ![LxOuterNative]::SetText($editHandle,$dest)){
                    throw 'Could not set the native folder path edit control'
                }
            }
            if(!(Invoke-Button $ok)){throw 'Cannot confirm installer folder through real UI'}
            $setPath=$true; Start-Sleep -Milliseconds 450; continue
        }
        if($seenPath -and !$setPath -and $pBtn) {
            if(!(Invoke-Button $pBtn)){throw 'Cannot open the outer installer folder chooser'}
            Start-Sleep -Milliseconds 450;continue
        }
        $shortcut=$items | Where-Object {
            ($_.Current.ControlType -eq [Windows.Automation.ControlType]::CheckBox -or [LxOuterNative]::Class($_.Current.NativeWindowHandle) -eq 'Button') -and $_.Current.Name -match 'desktop'
        } | Select-Object -First 1
        if($shortcut -and !$toggled) {
            $tp=$null
            if($shortcut.TryGetCurrentPattern([Windows.Automation.TogglePattern]::Pattern,[ref]$tp)){
                $sawOff=$tp.Current.ToggleState -eq [Windows.Automation.ToggleState]::Off
                if(!$sawOff){throw 'Desktop shortcut is selected by default'}
                $tp.Toggle()
                if($tp.Current.ToggleState -ne [Windows.Automation.ToggleState]::On){throw 'Desktop shortcut did not accept opt-in'}
            } else {
                $button=$shortcut.Current.NativeWindowHandle
                $sawOff=[LxOuterNative]::Control($button,240) -eq 0
                if(!$sawOff -or !(Invoke-Button $shortcut) -or [LxOuterNative]::Control($button,240) -ne 1){
                    throw 'The native checkbox default and opt-in were not observed'
                }
            }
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
        Write-Host "PASS real outer Setup.exe SHA256=$sha : custom path honored, desktop shortcut off by default and opt-in made correct shortcut, clicked Finish"
        $observed=@{}
        for($i=0;$i -lt 105;$i++){
            $app.Refresh()
            if($app.HasExited){throw 'Installed normal entry exited instead of showing its UI'}
            $ids=@($app.Id)+@(Get-Process -Name LXPureDeskKotlin -ErrorAction SilentlyContinue | Where-Object {
                $_.SessionId -eq $sameSession -and $_.Path -eq $entry
            } | Select-Object -ExpandProperty Id)
            $frames=@($automationRoot.FindAll([Windows.Automation.TreeScope]::Children,$all) |
                Where-Object {$_.Current.ProcessId -in $ids -and -not $_.Current.IsOffscreen})
            foreach($f in $frames){
                $b=$f.Current.BoundingRectangle
                $identity=$f.Current.Name+' / '+$f.Current.ClassName+' / '+[int]$b.Width+'x'+[int]$b.Height
                if(!$observed.ContainsKey($identity)){$observed[$identity]=$true; Write-Host "Installed normal entry top-level: $identity"}
                if($f.Current.Name -eq '轻雪音乐' -and $b.Width -ge 425 -and $b.Height -ge 440){$created=$true; break}
            }
            if($created){break}
            Start-Sleep -Milliseconds 350
        }
        if(!$created){throw 'Normal installed player window not found'}
    } finally {if(!$app.HasExited){$null=$app.CloseMainWindow()}}
    Write-Host "PASS outer Setup.exe SHA256=$sha : changed real folder, opted-in shortcut (default off), clicked Finish, shortcut points to custom path, normal player opened"
} finally {
    if(!$startInfo.HasExited){$startInfo.CloseMainWindow() | Out-Null}
}
