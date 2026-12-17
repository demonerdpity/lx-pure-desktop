$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
    throw 'The test configures a temporary proxy only in a disposable Windows runner.'
}
$env:LX_CI_SYNTHETIC='1'
$root=(Resolve-Path -LiteralPath build).Path
$old=(Get-ChildItem -LiteralPath "$root/source-ab-binaries/044" -Filter 'LXPureDeskKotlin-0.4.4-win-x64-Setup.exe' -Recurse -File).FullName
$new=(Get-ChildItem -LiteralPath "$root/source-ab-binaries/045" -Filter 'LXPureDeskKotlin-0.4.5-win-x64-Setup.exe' -Recurse -File).FullName
if((Get-FileHash -LiteralPath $old -Algorithm SHA256).Hash -ne 'ca97d27b449a51642e79987c9c48b8ab47969e3de08394c16def21c152787e8c' -or
   (Get-FileHash -LiteralPath $new -Algorithm SHA256).Hash -ne '39f68e968828fc952898a6e9699da9bd240bf9b65c26a746f62fc5f1c3ddbccf') {
   throw 'An installed input is not the exact previously proven Setup.'
}
$url='https://gh-proxy.org/raw.githubusercontent.com/pdone/lx-music-source/main/xinghai/latest.js'
$portPath=Join-Path $root 'source-ab-port.txt'
$logPath=Join-Path $root 'source-ab-hosts.txt'
$denyPath=Join-Path $root 'source-ab-deny'
$node=(Get-Command node.exe).Source
$relay=Start-Process $node -ArgumentList @('tools/fixtures/source-import-connect.cjs',('"{0}"' -f $portPath),('"{0}"' -f $logPath),('"{0}"' -f $denyPath)) -PassThru
$key='HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
$backup=Get-ItemProperty -LiteralPath $key
function Install-Exact([string]$setup,[string]$version) {
    $install=Start-Process -FilePath $setup -ArgumentList '/quiet','/norestart' -PassThru
    if(-not $install.WaitForExit(120000) -or $install.ExitCode -ne 0) {throw "Actual $version Setup did not install."}
    $found=@("$env:LOCALAPPDATA\LXPureDeskKotlin\LXPureDeskKotlin.exe","$env:LOCALAPPDATA\Programs\LXPureDeskKotlin\LXPureDeskKotlin.exe") |
        Where-Object {Test-Path -LiteralPath $_} | Select-Object -First 1
    if(-not $found) {throw "No actual $version launcher."}
    return $found
}
function Run-Source([string]$launcher,[string]$phase) {
    $report=Join-Path $root "source-ab-$phase.txt"
    Clear-Content -LiteralPath $logPath
    $app=Start-Process -FilePath $launcher -ArgumentList @('--ci-preview-link-import-smoke',$url,('"{0}"' -f $report)) -PassThru
    if(-not $app.WaitForExit(55000)) {$app.Kill();throw "$phase installed application timed out."}
    if(-not (Test-Path -LiteralPath $report)){throw "$phase app did not produce any proof."}
    $connections=@(Get-Content -LiteralPath $logPath)
    $proof=Get-Content -LiteralPath $report -Raw
    Write-Host "$phase exit=$($app.ExitCode) proxy connects=$($connections.Count): $proof"
    return @{result=$proof;exit=$app.ExitCode;hops=$connections}
}
try {
    for($wait=0; $wait -lt 30 -and -not (Test-Path -LiteralPath $portPath); $wait++) {Start-Sleep -Milliseconds 250}
    $port=[int](Get-Content -LiteralPath $portPath)
    [void](New-Item -ItemType File -Path $logPath)
    if($null -ne $backup.PSObject.Properties['AutoConfigURL']) {Remove-ItemProperty -LiteralPath $key -Name AutoConfigURL}
    [void](New-ItemProperty -LiteralPath $key ProxyEnable -Value 1 -PropertyType DWord -Force)
    [void](New-ItemProperty -LiteralPath $key ProxyServer -Value "127.0.0.1:$port" -PropertyType String -Force)
    [void](New-ItemProperty -LiteralPath $key ProxyOverride -Value '' -PropertyType String -Force)
    [void](New-Item -ItemType File -Path $denyPath)
    $oldApp=Install-Exact $old '0.4.4'
    $before=Run-Source $oldApp 'A-old-proxy-refuses'
    if($before.hops.Count -ne 0 -or $before.exit -notin @(0,74)) {throw 'Did not prove 0.4.4 ignores the controlled proxy.'}
    if($before.exit -eq 0 -and $before.result -notlike 'PASS actual installed 0.4.4*') {throw 'Old installed proof has the wrong version.'}
    $newApp=Install-Exact $new '0.4.5'
    $refused=Run-Source $newApp 'B-new-proxy-refuses'
    if($refused.hops.Count -ne 1 -or $refused.hops[0] -ne 'gh-proxy.org:443' -or $refused.exit -ne 74 -or $refused.result -notmatch 'HTTP 403') {
        throw 'Did not prove new installed proxy selection and explicit refusal without fallback.'
    }
    Remove-Item -LiteralPath $denyPath
    $allowed=Run-Source $newApp 'B-new-proxy-allows'
    if($allowed.hops.Count -lt 1 -or $allowed.hops[0] -ne 'gh-proxy.org:443' -or $allowed.exit -ne 0 -or
        $allowed.result -notlike 'PASS actual installed 0.4.5*saved=1; active=0; no script evaluation') {
        throw 'Did not prove actual direct input via a valid Windows proxy.'
    }
    Write-Host 'PASS exact installed A/B: 0.4.4 ignored the same controlled Windows system proxy; 0.4.5 honored both allow and refuse without executing source.'
} finally {
    if(-not $relay.HasExited) {$relay.Kill()}
    foreach($name in @('ProxyEnable','ProxyServer','ProxyOverride','AutoConfigURL')) {
        if($null -eq $backup.PSObject.Properties[$name]) {Remove-ItemProperty -LiteralPath $key $name -ErrorAction SilentlyContinue}
        else {[void](Set-ItemProperty -LiteralPath $key $name -Value $backup.$name)}
    }
}
