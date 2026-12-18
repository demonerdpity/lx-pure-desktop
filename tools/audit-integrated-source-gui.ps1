$ErrorActionPreference='Stop'
if($env:RUNNER_ENVIRONMENT -ne 'github-hosted'){throw 'Disposable GitHub Windows required'}
$app=Join-Path $env:LOCALAPPDATA 'LX Outer Wizard Chosen Path/LXPureDeskKotlin.exe'
if(-not (Test-Path -LiteralPath $app -PathType Leaf)){throw 'The same Setup must install at the verified custom path first'}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes,System.Windows.Forms,System.Drawing
Add-Type @'
using System.Runtime.InteropServices;
public static class MouseAudit {
[StructLayout(LayoutKind.Sequential)]
public struct Rect { public int left,top,right,bottom; }
[DllImport("user32.dll")] public static extern bool GetWindowRect(System.IntPtr hwnd,out Rect rect);
[DllImport("user32.dll")] public static extern bool SetForegroundWindow(System.IntPtr hWnd);
[DllImport("user32.dll")] public static extern bool SetWindowPos(System.IntPtr hWnd,System.IntPtr after,int x,int y,int cx,int cy,uint flags);
[DllImport("user32.dll")] public static extern System.IntPtr GetForegroundWindow();
[DllImport("user32.dll")] public static extern bool SetCursorPos(int x,int y);
[DllImport("user32.dll")] public static extern void mouse_event(int flags,int x,int y,int data,int extra);
}
'@
$errFile=Join-Path (Resolve-Path build).Path 'isolated-ui-stderr.txt'
$outFile=Join-Path (Resolve-Path build).Path 'isolated-ui-stdout.txt'
$proc=Get-Process -Name LXPureDeskKotlin -ErrorAction SilentlyContinue | Where-Object {$_.Path -eq $app -and $_.MainWindowHandle -ne 0} | Select-Object -First 1
if(-not $proc){
  $proc=Start-Process $app -WorkingDirectory (Split-Path -Parent $app) -RedirectStandardOutput $outFile -RedirectStandardError $errFile -PassThru
}
Write-Host "Using installed same-path app pid=$($proc.Id)"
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
  for($i=0;$i -lt 72;$i++){
    $visible=Get-Process -Name LXPureDeskKotlin -ErrorAction SilentlyContinue | Where-Object {$_.Path -eq $app -and $_.MainWindowHandle -ne 0} | Select-Object -First 1
    if($visible){$proc=$visible;break}
    Start-Sleep -Milliseconds 250
  }
  $filter=[Windows.Automation.PropertyCondition]::new([Windows.Automation.AutomationElement]::ProcessIdProperty,$proc.Id)
  Write-Host "Visible owner pid=$($proc.Id)"
  $hwnd=$proc.MainWindowHandle
  if($hwnd -eq 0){
    Write-Host "Launcher pid=$($proc.Id) exited=$($proc.HasExited) session=$([Diagnostics.Process]::GetCurrentProcess().SessionId)"
    if($proc.HasExited){Write-Host "Original GUI launcher exit code $($proc.ExitCode)"}
    foreach($file in @($errFile,$outFile)){if(Test-Path $file){Get-Content -LiteralPath $file -Tail 35}}
    Get-Process -Name LXPureDeskKotlin,javaw -ErrorAction SilentlyContinue | ForEach-Object {
      Write-Host "Audit process name=$($_.ProcessName) Id=$($_.Id) Handle=$($_.MainWindowHandle) Session=$($_.SessionId)"
    }
    throw "App launched but did not expose a native window"
  }
  [void][MouseAudit]::SetForegroundWindow($hwnd)
  Start-Sleep -Milliseconds 450
  if([MouseAudit]::GetForegroundWindow() -ne $hwnd){throw "Cannot safely capture unfocused app"}
  $r=[MouseAudit+Rect]::new()
  if(-not [MouseAudit]::GetWindowRect($hwnd,[ref]$r)){throw "No measured application window"}
  Write-Host "APP_RECT $($r.left),$($r.top),$($r.right),$($r.bottom)"
  function Save-AuditFrame([string]$stage) {
  Write-Host "CAPTURE_STAGE $stage"
  $bmp=[Drawing.Bitmap]::new($r.right-$r.left,$r.bottom-$r.top)
  $gfx=[Drawing.Graphics]::FromImage($bmp)
  try {
    $gfx.CopyFromScreen($r.left,$r.top,0,0,$bmp.Size)
    $scaled=[Drawing.Bitmap]::new($bmp,[Drawing.Size]::new(600,[int]($bmp.Height*600/$bmp.Width)))
    $jpg=[IO.MemoryStream]::new()
    try{
      $scaled.Save($jpg,[Drawing.Imaging.ImageFormat]::Jpeg)
      $data=[Convert]::ToBase64String($jpg.ToArray())
      for($x=0;$x -lt $data.Length;$x+=1000){Write-Host ('AUDIT_JPEG '+$stage+' '+$data.Substring($x,[Math]::Min(1000,$data.Length-$x)))}
    }finally{$jpg.Dispose();$scaled.Dispose()}
  }finally{$gfx.Dispose();$bmp.Dispose()}
  }
  function Click-Captured([int]$x,[int]$y) {
    [void][MouseAudit]::SetCursorPos(($r.left+[int]($x*($r.right-$r.left)/600)),($r.top+[int]($y*($r.right-$r.left)/600)))
    [MouseAudit]::mouse_event(2,0,0,0,0);[MouseAudit]::mouse_event(4,0,0,0,0)
    Start-Sleep -Milliseconds 500
  }
  # Coordinates from the previous genuine installed window capture, scaled to current bounds.
  Click-Captured 38 161
  foreach($slug in @('xinghai','suyin','changqing')){
    Click-Captured 174 102
    Click-Captured 240 192
    Set-Clipboard -Value "https://gh-proxy.org/raw.githubusercontent.com/pdone/lx-music-source/main/$slug/latest.js"
    [Windows.Forms.SendKeys]::SendWait('^v')
    Start-Sleep -Milliseconds 400
    Click-Captured 416 233
    Start-Sleep -Seconds 10
    Save-AuditFrame $slug
    if($slug -eq 'suyin') {
      # Only this documented public directory is in scope, not the other declared hosts.
      Click-Captured 228 214
      [Windows.Forms.SendKeys]::SendWait('^a')
      Set-Clipboard -Value 'oiapi.net'
      [Windows.Forms.SendKeys]::SendWait('^v')
      [Windows.Forms.SendKeys]::SendWait('^a')
      Set-Clipboard -Value 'NOT-COPIED-FROM-TEXTBOX'
      [Windows.Forms.SendKeys]::SendWait('^c')
      if((Get-Clipboard -Raw).Trim() -ne 'oiapi.net'){throw 'Only the explicitly verified catalog domain can be enabled'}
      Click-Captured 411 253
    } else {
      # These two originals stay disabled until an authorized playback path is independently known.
      Click-Captured 355 253
    }
    Start-Sleep -Milliseconds 850
    Save-AuditFrame ("saved-"+$slug)
    if($slug -eq 'suyin'){Click-Captured 345 200}else{Click-Captured 371 201}
  }
  Save-AuditFrame 'integrated-source-list'
  Click-Captured 35 73
  Start-Sleep -Milliseconds 650
  Save-AuditFrame 'integrated-documented-search-entry'
  $publicTitle='Monkeys Spinning Monkeys'
  $searchFocused=$false
  foreach($y in @(74,87,104,59)){
    Click-Captured 246 $y
    [Windows.Forms.SendKeys]::SendWait('^a')
    Set-Clipboard -Value $publicTitle
    [Windows.Forms.SendKeys]::SendWait('^v')
    [Windows.Forms.SendKeys]::SendWait('^a')
    Set-Clipboard -Value 'NOT-COPIED-FROM-SEARCH-INPUT'
    [Windows.Forms.SendKeys]::SendWait('^c')
    if((Get-Clipboard -Raw).Trim() -eq $publicTitle){$searchFocused=$true;break}
  }
  if(!$searchFocused){throw 'The actual search box could not be independently verified'}
  [Windows.Forms.SendKeys]::SendWait('{ENTER}')
  Start-Sleep -Seconds 7
  Save-AuditFrame 'integrated-documented-search-results'
  # Scoped NetEase catalogue only; no play and no credentialed provider request.
  Click-Captured 149 106
  Start-Sleep -Seconds 7
  Save-AuditFrame 'integrated-netease-public-search'
  Click-Captured 33 134
  Start-Sleep -Milliseconds 750
  $initialWidth=$r.right-$r.left
  if(-not [MouseAudit]::SetWindowPos($hwnd,[IntPtr]::Zero,8,10,960,650,4)){throw 'Could not fit exact installed app window onto the isolated screen'}
  Start-Sleep -Milliseconds 650
  if(-not [MouseAudit]::GetWindowRect($hwnd,[ref]$r)){throw 'No visible settings bounds'}
  Save-AuditFrame 'integrated-settings-before-platform-scope'
  $currentWidth=$r.right-$r.left
  Click-Captured 145 ([int](195*$initialWidth/$currentWidth))
  Start-Sleep -Milliseconds 850
  Save-AuditFrame 'integrated-settings-after-platform-scope'
} finally {
  Set-Clipboard -Value ''
  if(-not $proc.HasExited){Stop-Process -Id $proc.Id -Force}
}
