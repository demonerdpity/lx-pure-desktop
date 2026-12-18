$ErrorActionPreference='Stop'
if($env:RUNNER_ENVIRONMENT -ne 'github-hosted'){throw 'Disposable GitHub Windows required'}
$asset=(Get-ChildItem build/delivered -Recurse -File -Filter 'LXPureDeskKotlin-0.4.6-win-x64-Setup.exe').FullName
if((Get-FileHash $asset -Algorithm SHA256).Hash -ne '3926b25b6abd3aaddabed46483b19aa15bc7a12accf00b396868b0cd0cbaf940'){throw 'Wrong delivered binary'}
$p=Start-Process $asset -ArgumentList '/quiet','/norestart' -PassThru
if(-not $p.WaitForExit(120000) -or $p.ExitCode -ne 0){throw 'Delivered Setup did not install'}
$app=@("$env:LOCALAPPDATA\LXPureDeskKotlin\LXPureDeskKotlin.exe","$env:LOCALAPPDATA\Programs\LXPureDeskKotlin\LXPureDeskKotlin.exe") | Where-Object {Test-Path $_} | Select-Object -First 1
if(-not $app){throw 'Installed app not found'}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes,System.Windows.Forms
Add-Type @'
using System.Runtime.InteropServices;
public static class MouseAudit {
[DllImport("user32.dll")] public static extern bool SetCursorPos(int x,int y);
[DllImport("user32.dll")] public static extern void mouse_event(int flags,int x,int y,int data,int extra);
}
'@
$proc=Start-Process $app -PassThru
$root=[Windows.Automation.AutomationElement]::RootElement
$filter=[Windows.Automation.PropertyCondition]::new([Windows.Automation.AutomationElement]::ProcessIdProperty,$proc.Id)
function Get-Ui([string]$label) {
  for($wait=0;$wait -lt 16;$wait++){
    foreach($window in $root.FindAll([Windows.Automation.TreeScope]::Children,$filter)){
      foreach($el in $window.FindAll([Windows.Automation.TreeScope]::Subtree,[Windows.Automation.Condition]::TrueCondition)){
        if($el.Current.Name -like $label -and -not $el.Current.IsOffscreen -and -not $el.Current.BoundingRectangle.IsEmpty){return $el}
      }
    }
    Start-Sleep -Milliseconds 450
  }
  throw "Visible application control not found: $label"
}
function Click-Ui([string]$label) {
  $item=Get-Ui $label;$r=$item.Current.BoundingRectangle
  [void][MouseAudit]::SetCursorPos([int]($r.X+$r.Width/2),[int]($r.Y+$r.Height/2))
  [MouseAudit]::mouse_event(2,0,0,0,0);[MouseAudit]::mouse_event(4,0,0,0,0)
}
try {
  Click-Ui '设置'
  Click-Ui '自定义音源管理*'
  foreach($slug in @('xinghai','suyin','changqing')){
    Click-Ui '在线链接*'
    Click-Ui 'HTTPS 音源链接*'
    $link="https://gh-proxy.org/raw.githubusercontent.com/pdone/lx-music-source/main/$slug/latest.js"
    Set-Clipboard -Value $link
    [Windows.Forms.SendKeys]::SendWait('^v')
    Click-Ui '读取链接'
    [void](Get-Ui '确认导入音源')
    [void](Get-Ui '导入并启用')
    Click-Ui '先保存为停用'
    Write-Host "PASS $slug exact delivered GUI input through confirmation and disabled save; did not approve unknown domains or run script."
  }
} finally {
  Set-Clipboard -Value ''
  if(-not $proc.HasExited){Stop-Process -Id $proc.Id -Force}
}
