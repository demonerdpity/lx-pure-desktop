$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
    throw 'This install/uninstall smoke may only run in an isolated GitHub-hosted Windows job.'
}
$root=Split-Path -Parent $PSScriptRoot
Set-Location $root
$display='LXPureDeskCompose'
$x64='HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'
$x32='HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*'
$current='HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'
function Get-Registration($key) {
    @(Get-ItemProperty $key -ErrorAction SilentlyContinue | Where-Object {$_.DisplayName -eq $display})
}
if((Get-Registration $current).Count -or (Get-Registration $x64).Count -or (Get-Registration $x32).Count) {
    throw 'Installer smoke requires that no old copy is registered.'
}
$setups=@(Get-ChildItem build/compose/binaries/main/exe/LXPureDeskCompose-*.exe)
if($setups.Count -ne 1) {throw 'Exactly one sealed installer is required.'}
$setup=$setups[0]
$sig=(Get-AuthenticodeSignature $setup.FullName).Status
Write-Output "Installer Authenticode: $sig"
$log=Join-Path $root 'build\windows-setup-install.log'
$run=Start-Process -FilePath $setup.FullName -ArgumentList @('/quiet','/norestart','/l*v',('"{0}"' -f $log)) -PassThru
$localBase=[IO.Path]::GetFullPath($env:LOCALAPPDATA).TrimEnd('\')+'\'
try {
    if(-not $run.WaitForExit(90000)) {
        Stop-Process -Id $run.Id -Force
        throw 'Timed out waiting for the per-user installer'
    }
    if($run.ExitCode -ne 0) { throw "Setup returned $($run.ExitCode)" }
    $registered=@(Get-Registration $current)
    if($registered.Count -ne 1 -or (Get-Registration $x64).Count -or (Get-Registration $x32).Count) {
        throw 'Setup did not register exactly one copy for the current user'
    }
    $options=@()
    if($registered[0].InstallLocation) {
        $options+=Join-Path $registered[0].InstallLocation 'LXPureDeskCompose.exe'
    }
    $options+=Join-Path $env:LOCALAPPDATA 'LXPureDeskCompose\LXPureDeskCompose.exe'
    $options+=Join-Path $env:LOCALAPPDATA 'Programs\LXPureDeskCompose\LXPureDeskCompose.exe'
    $launcher=$options | Where-Object {
        [IO.Path]::GetFullPath($_).StartsWith($localBase,[StringComparison]::OrdinalIgnoreCase) -and (Test-Path $_ -PathType Leaf)
    } | Select-Object -First 1
    if(-not $launcher) {throw 'Per-user launcher was not found in the expected local program directory'}
    $env:LX_BENCH_INSTALLED_EXE=$launcher
    Write-Output 'PASS Setup.exe installed and registered under the current user only'
    & "$PSScriptRoot/sample-windows-tray.ps1"
    $bench=Get-Content build/windows-memory.json -Raw | ConvertFrom-Json
    if($bench.result -ne 'pass-tray' -or $bench.targetsPassed -ne $true) {
        throw 'Installed-app lifecycle or resource budget failed'
    }
} finally {
    Remove-Item Env:LX_BENCH_INSTALLED_EXE -ErrorAction SilentlyContinue
    $registration=@(Get-Registration $current)
    if($registration.Count -eq 1) {
        $productCode=$registration[0].PSChildName
        if($productCode -match '^\{[A-Fa-f0-9-]{36}\}$') {
            $remove=Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/x',$productCode,'/quiet','/norestart') -PassThru
            if(-not $remove.WaitForExit(75000) -or $remove.ExitCode -ne 0) {throw 'Could not remove the one ephemeral runner install'}
            if((Get-Registration $current).Count) {throw 'Unexpected remaining runner registration'}
            Write-Output 'PASS only the ephemeral runner install was unregistered'
        } else {throw 'Unknown uninstaller identity; no removal attempted'}
    }
}
