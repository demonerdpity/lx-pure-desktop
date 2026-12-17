$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
  throw 'Use the disposable GitHub hosted runner only.'
}
$env:LX_CI_SYNTHETIC='1'
$candidate=(Resolve-Path -LiteralPath build/compose/binaries/main/exe/LXPureDeskKotlin-0.4.4.exe).Path
$install=Start-Process -FilePath $candidate -ArgumentList '/quiet','/norestart' -PassThru
if(-not $install.WaitForExit(120000) -or $install.ExitCode -ne 0) {throw 'Could not install exact Setup.'}
$launcher=@("$env:LOCALAPPDATA\LXPureDeskKotlin\LXPureDeskKotlin.exe","$env:LOCALAPPDATA\Programs\LXPureDeskKotlin\LXPureDeskKotlin.exe") | Where-Object {Test-Path -LiteralPath $_} | Select-Object -First 1
if(-not $launcher) {throw 'Per-user launcher could not be found.'}
$root=(Resolve-Path build).Path
$portPath=Join-Path $root 'source-proxy-port.txt'
$logPath=Join-Path $root 'source-proxy-hosts.txt'
$denyPath=Join-Path $root 'source-proxy-deny'
$node=(Get-Command node.exe).Source
$relay=Start-Process $node -ArgumentList @('tools/fixtures/source-import-connect.cjs',('"{0}"' -f $portPath),('"{0}"' -f $logPath),('"{0}"' -f $denyPath)) -PassThru
$key='HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
$backup=Get-ItemProperty -LiteralPath $key
function Run-Import([string]$slug,[bool]$allow) {
  $url="https://gh-proxy.org/raw.githubusercontent.com/pdone/lx-music-source/main/$slug/latest.js"
  $report=Join-Path $root "$slug-$allow-source-proof.txt"
  Clear-Content -LiteralPath $logPath
  $app=Start-Process -FilePath $launcher -ArgumentList @('--ci-preview-link-import-smoke',$url,('"{0}"' -f $report)) -PassThru
  if(-not $app.WaitForExit(55000)) { $app.Kill(); throw "${slug}: installed app timed out." }
  if(-not (Test-Path -LiteralPath $report)) {throw "$slug has no installed-app receipt."}
  $proof=Get-Content -LiteralPath $report -Raw
  $connections=@(Get-Content -LiteralPath $logPath)
  Write-Host "$slug allowed=$allow, connections=$($connections.Count): $proof"
  if($connections.Count -lt 1 -or $connections[0] -ne 'gh-proxy.org:443') {throw 'System proxy was not used for the original URL.'}
  if($allow) {
    if($app.ExitCode -ne 0 -or $proof -notlike 'PASS actual installed * HTTPS import:*; saved=1; active=0; no script evaluation') {throw "$slug import was not proven."}
  } else {
    if($app.ExitCode -ne 74 -or $connections.Count -ne 1 -or $proof -notmatch 'HTTP 403') {throw 'A CONNECT refusal must not retry to the original, downgrade to direct, or import any source.'}
  }
}
try {
  for($wait=0; $wait -lt 30 -and -not (Test-Path -LiteralPath $portPath); $wait++) {Start-Sleep -Milliseconds 250}
  $port=[int](Get-Content -LiteralPath $portPath)
  [void](New-Item -ItemType File -Path $logPath)
  [void](New-ItemProperty -LiteralPath $key ProxyEnable -Value 1 -PropertyType DWord -Force)
  [void](New-ItemProperty -LiteralPath $key ProxyServer -Value "127.0.0.1:$port" -PropertyType String -Force)
  [void](New-ItemProperty -LiteralPath $key ProxyOverride -Value '' -PropertyType String -Force)
  [void](New-Item -ItemType File -Path $denyPath)
  Run-Import 'xinghai' $false
  Remove-Item -LiteralPath $denyPath
  foreach($source in @('xinghai','suyin','changqing')) { Run-Import $source $true }
} finally {
  if(-not $relay.HasExited) { $relay.Kill() }
  foreach($name in @('ProxyEnable','ProxyServer','ProxyOverride')) {
    if($null -eq $backup.PSObject.Properties[$name]) {Remove-ItemProperty -LiteralPath $key $name -ErrorAction SilentlyContinue}
    else {[void](Set-ItemProperty -LiteralPath $key $name -Value $backup.$name)}
  }
}
