$ErrorActionPreference='Stop'
if($env:RUNNER_ENVIRONMENT -ne 'github-hosted'){throw 'Disposable isolated Windows runner only'}
$env:LX_CI_SYNTHETIC='1'
$base=(Resolve-Path build).Path
$old=@(Get-ChildItem build/known-046 -Recurse -File -Filter 'LXPureDeskKotlin-0.4.6-win-x64-Setup.exe')
if($old.Count -ne 1 -or (Get-FileHash $old[0].FullName -Algorithm SHA256).Hash -ne '3926b25b6abd3aaddabed46483b19aa15bc7a12accf00b396868b0cd0cbaf940'){
    throw 'Expected precisely the original delivered 0.4.6.'
}
$new=(Resolve-Path 'build/compose/binaries/main/exe/LXPureDeskKotlin-0.4.7.exe').Path
$fixture="https://raw.githubusercontent.com/demonerdpity/lx-pure-desktop/$env:GITHUB_SHA/tools/fixtures/public-online/"
$port=Join-Path $base 'proxy-port.txt'
$marker=Join-Path $base 'proxy-mode-app-stage.txt'
$log=Join-Path $base 'proxy-phase-log.jsonl'
$deny=Join-Path $base 'proxy-refusal.txt'
$node=(Get-Command node.exe).Source
$relay=Start-Process $node -ArgumentList @('tools/fixtures/source-playback-connect.cjs',('"{0}"' -f $port),('"{0}"' -f $marker),('"{0}"' -f $log),('"{0}"' -f $deny)) -PassThru
$key='HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
$backup=Get-ItemProperty -LiteralPath $key
function Install-Test([string]$setup) {
    $p=Start-Process $setup -ArgumentList '/quiet','/norestart' -PassThru
    if(-not $p.WaitForExit(120000) -or $p.ExitCode -ne 0){throw 'Setup failed'}
    $app=@("$env:LOCALAPPDATA\LXPureDeskKotlin\LXPureDeskKotlin.exe","$env:LOCALAPPDATA\Programs\LXPureDeskKotlin\LXPureDeskKotlin.exe") |
        Where-Object {Test-Path $_} | Select-Object -First 1
    if(-not $app){throw 'No installed launcher'}
    return $app
}
function Run-Test([string]$app,[string]$label,[string]$expected) {
    Set-Content -LiteralPath $log -Value ''
    if(Test-Path $marker){Remove-Item $marker}
    $p=Start-Process $app -ArgumentList @('--ci-preview-online-smoke',$fixture,('"{0}"' -f $marker)) -PassThru
    if(-not $p.WaitForExit(95000)){ $p.Kill();throw "$label timeout" }
    $receipt=Get-Content $marker -Raw
    $events=@(Get-Content -LiteralPath $log | Where-Object {$_} | ForEach-Object {$_ | ConvertFrom-Json})
    $link=@($events | Where-Object {$_.stage -like 'TEST direct public script link import*'})
    $audio=@($events | Where-Object {$_.stage -like 'TEST mobile source test*' -or $_.stage -like 'TEST selecting the imported track*'})
    Write-Host "$label exit=$($p.ExitCode), link CONNECT=$($link.Count), source/playback CONNECT=$($audio.Count). $receipt"
    if($link.Count -lt 1){throw 'Established source-import proxy was not observed.'}
    if($expected -eq 'old'){
        if($p.ExitCode -ne 0 -or $receipt -notlike 'PASS installed 0.4.6*' -or $audio.Count -ne 0){throw 'Failed to prove old direct playback.'}
    } elseif($expected -eq 'allow'){
        if($p.ExitCode -ne 0 -or $receipt -notlike 'PASS installed 0.4.7*' -or $audio.Count -lt 2){throw 'Did not prove independent script/API and media/probe CONNECT followed by real playback.'}
    } else {
        if($p.ExitCode -ne 76 -or $audio.Count -lt 1 -or $receipt -notlike 'FAIL*mobile source test*'){throw 'The audio/source stage should fail, not go direct when proxy refuses.'}
    }
}
try {
    for($i=0;$i -lt 32 -and -not (Test-Path $port);$i++){Start-Sleep -Milliseconds 250}
    $listen=[int](Get-Content $port)
    if($null -ne $backup.PSObject.Properties['AutoConfigURL']){Remove-ItemProperty -LiteralPath $key -Name AutoConfigURL}
    [void](New-ItemProperty -LiteralPath $key ProxyEnable -Value 1 -PropertyType DWord -Force)
    [void](New-ItemProperty -LiteralPath $key ProxyServer -Value "127.0.0.1:$listen" -PropertyType String -Force)
    [void](New-ItemProperty -LiteralPath $key ProxyOverride -Value '' -PropertyType String -Force)
    $before=Install-Test $old[0].FullName
    Run-Test $before 'old-0.4.6' 'old'
    $after=Install-Test $new
    Run-Test $after 'new-0.4.7-allow' 'allow'
    foreach($code in @('403','407')){
        Set-Content -LiteralPath $deny -Value $code
        Run-Test $after "new-0.4.7-$code" 'deny'
    }
} finally {
    if(-not $relay.HasExited){$relay.Kill()}
    foreach($name in @('ProxyEnable','ProxyServer','ProxyOverride','AutoConfigURL')){
        if($null -eq $backup.PSObject.Properties[$name]){Remove-ItemProperty -LiteralPath $key $name -ErrorAction SilentlyContinue}
        else {[void](Set-ItemProperty -LiteralPath $key $name -Value $backup.$name)}
    }
}
