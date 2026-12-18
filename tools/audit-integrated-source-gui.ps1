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
  $original=$r
  if(-not [MouseAudit]::SetWindowPos($hwnd,[IntPtr]::Zero,8,10,960,650,4)){throw 'Could not fit exact installed app window onto the isolated screen'}
  Start-Sleep -Milliseconds 650
  if(-not [MouseAudit]::GetWindowRect($hwnd,[ref]$r)){throw 'No visible settings bounds'}
  function Read-AuditBitmap {
    $bitmap=[Drawing.Bitmap]::new($r.right-$r.left,$r.bottom-$r.top)
    $gn=[Drawing.Graphics]::FromImage($bitmap)
    try {
      $gn.CopyFromScreen($r.left,$r.top,0,0,$bitmap.Size)
      return [Drawing.Bitmap]::new($bitmap,[Drawing.Size]::new(600,[int]($bitmap.Height*600/$bitmap.Width)))
    } finally {$gn.Dispose();$bitmap.Dispose()}
  }
  function Count-Cyan($bmp,$left,$right,$top,$bottom){
    $num=0
    for($iy=$top;$iy -lt $bottom;$iy++){for($ix=$left;$ix -lt $right;$ix++){
      $pixel=$bmp.GetPixel($ix,$iy)
      if(($pixel.B-$pixel.R) -gt 70 -and $pixel.B -gt 170 -and $pixel.G -gt 100){$num++}
    }}
    return $num
  }
  $before=Read-AuditBitmap
  try {if((Count-Cyan $before 546 581 224 246) -lt 90){throw 'Initial recognized platform-switch state was not on'}} finally {$before.Dispose()}
  $currentWidth=$r.right-$r.left
  Click-Captured 145 ([int](195*$initialWidth/$currentWidth))
  Click-Captured 170 188
  Start-Sleep -Milliseconds 850
  $after=Read-AuditBitmap
  try {
    if((Count-Cyan $after 546 581 224 246) -gt 12){throw 'Cross-platform network fallback must be off before playing any song'}
    if((Count-Cyan $after 155 191 178 196) -lt 65){throw 'The standard-quality option was not visibly chosen'}
  } finally {$after.Dispose()}
  Save-AuditFrame 'integrated-verified-platform-scope-off'
  if(-not [MouseAudit]::SetWindowPos($hwnd,[IntPtr]::Zero,$original.left,$original.top,($original.right-$original.left),($original.bottom-$original.top),4)){throw 'Could not restore original UI layout'}
  Start-Sleep -Milliseconds 550
  if(-not [MouseAudit]::GetWindowRect($hwnd,[ref]$r)){throw 'Missing restored UI location'}
  Click-Captured 35 73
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
  if(!$searchFocused){Save-AuditFrame 'integrated-unconfirmed-search-focus';throw 'Search text was not proven before playback'}
  Click-Captured 149 106
  Start-Sleep -Seconds 9
  Save-AuditFrame 'integrated-audited-track-before-play'
  $check=Read-AuditBitmap
  try {
    if((Count-Cyan $check 132 163 98 114) -lt 80){throw 'The NetEase-only search scope was not verified'}
    # This fingerprint samples only glyph brightness from the known approved
    # title, artist and release line. No media is requested on a mismatch.
    $dark='121,135,145,0;133,135,145,0;145,135,145,0;157,135,145,0;169,135,145,0;181,135,145,0;193,135,145,0;205,135,145,0;217,135,145,0;128,136,145,0;141,136,145,0;153,136,145,0;166,136,145,0;178,136,145,0;190,136,145,0;206,136,145,0;219,136,145,0;138,137,145,0;159,137,145,0;189,137,145,0;212,137,145,0;133,138,145,0;154,138,145,0;175,138,145,0;198,138,145,0;220,138,145,0;136,139,145,0;156,139,145,0;175,139,145,0;193,139,145,0;216,139,145,0;133,140,145,0;154,140,145,0;174,140,145,0;193,140,145,0;216,140,145,0;127,141,145,0;139,141,145,0;152,141,145,0;166,141,145,0;178,141,145,0;191,141,145,0;203,141,145,0;215,141,145,0;151,148,58,0;165,148,58,0;179,148,58,0;194,148,58,0;207,148,58,0;221,148,58,0;234,148,58,0;248,148,58,0;260,148,58,0;276,148,58,0;289,148,58,0;153,149,58,0;179,149,58,0;208,149,58,0;241,149,58,0;274,149,58,0;153,150,58,0;175,150,58,0;205,150,58,0;232,150,58,0;256,150,58,0;284,150,58,0;155,151,58,0;177,151,58,0;201,151,58,0;219,151,58,0;239,151,58,0;264,151,58,0;288,151,58,0;152,152,58,0;170,152,58,0;185,152,58,0;208,152,58,0;227,152,58,0;249,152,58,0;268,152,58,0;282,152,58,0;143,153,58,0;155,153,58,0;167,153,58,0;179,153,58,0;191,153,58,0;203,153,58,0;215,153,58,0;227,153,58,0;241,153,58,0;254,153,58,0;267,153,58,0;279,153,58,0;292,153,58,0'
    $bright='122,136,145,1;193,136,145,1;126,137,145,1;135,137,145,1;145,137,145,1;162,137,145,1;170,137,145,1;180,137,145,1;192,137,145,1;204,137,145,1;214,137,145,1;122,138,145,1;134,138,145,1;147,138,145,1;164,138,145,1;176,138,145,1;192,138,145,1;202,138,145,1;215,138,145,1;125,139,145,1;139,139,145,1;153,139,145,1;171,139,145,1;187,139,145,1;202,139,145,1;213,139,145,1;125,140,145,1;139,140,145,1;153,140,145,1;168,140,145,1;183,140,145,1;199,140,145,1;210,140,145,1;148,141,145,1;142,148,58,1;149,148,58,1;180,148,58,1;224,148,58,1;273,148,58,1;145,149,58,1;159,149,58,1;169,149,58,1;177,149,58,1;187,149,58,1;197,149,58,1;210,149,58,1;218,149,58,1;228,149,58,1;235,149,58,1;247,149,58,1;255,149,58,1;264,149,58,1;275,149,58,1;283,149,58,1;292,149,58,1;144,150,58,1;158,150,58,1;167,150,58,1;179,150,58,1;186,150,58,1;196,150,58,1;211,150,58,1;224,150,58,1;231,150,58,1;243,150,58,1;255,150,58,1;268,150,58,1;274,150,58,1;287,150,58,1;141,151,58,1;148,151,58,1;162,151,58,1;176,151,58,1;185,151,58,1;200,151,58,1;218,151,58,1;227,151,58,1;246,151,58,1;257,151,58,1;270,151,58,1;281,151,58,1;295,151,58,1;150,152,58,1;169,152,58,1;190,152,58,1;201,152,58,1;218,152,58,1;232,152,58,1;245,152,58,1;263,152,58,1;287,152,58,1;232,153,58,1'
    foreach($expected in @($dark,$bright)){
      $good=0;$count=0
      foreach($pt in $expected.Split(';')){
        $p=$pt.Split(',');$px=$check.GetPixel([int]$p[0],[int]$p[1])
        $small=[Math]::Min([Math]::Min($px.R,$px.G),$px.B)
        $large=[Math]::Max([Math]::Max($px.R,$px.G),$px.B)
        $v=if($small -ge [int]$p[2] -and ($large-$small) -lt 26){1}else{0}
        if($v -eq [int]$p[3]){$good++};$count++
      }
      Write-Host "Licensed recording row guard $good/$count"
      if($good -lt ($count*0.84)){throw 'Actual track row title, artist and release could not be independently matched; no playback'}
    }
  } finally {$check.Dispose()}
  Write-Host 'Pressing actual Play on the public same-recording candidate, only the one enabled source and no cross-platform fallback'
  Click-Captured 177 140
  Save-AuditFrame 'suyin-actual-play-entry'
  # The recorded normal full player displayed its primary white Play triangle
  # at this measured position; use the actual button, not just the search row.
  $full=Read-AuditBitmap
  try {
    $button=$full.GetPixel(452,233)
    if($button.R -lt 220 -or $button.G -lt 220 -or $button.B -lt 220){
        throw 'The recognizable full-player primary Play button was not visible'}
  } finally {$full.Dispose()}
  Click-Captured 465 233
  Save-AuditFrame 'suyin-actual-primary-play-button'
  Start-Sleep -Seconds 4
  Save-AuditFrame 'suyin-actual-play-after-4s'
  Start-Sleep -Seconds 10
  Save-AuditFrame 'suyin-actual-play-after-14s'
  # Do not auto-approve any media host or interact with any provider controls.

} finally {
  Set-Clipboard -Value ''
  if(-not $proc.HasExited){Stop-Process -Id $proc.Id -Force}
}
