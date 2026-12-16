$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$app = if($env:LX_BENCH_INSTALLED_EXE) { Get-Item $env:LX_BENCH_INSTALLED_EXE } else {
    Get-ChildItem build/compose/binaries/main/app -Filter LXPureDeskCompose.exe -Recurse | Select-Object -First 1
}
if (-not $app) { throw 'Packaged Windows launcher was not found' }
$fixture = (Resolve-Path build/native/24-bit-fixture.flac).Path
$out = Join-Path $root 'build/windows-bench-marker.txt'
if (Test-Path $out) { Remove-Item $out }
$env:LX_CI_SYNTHETIC='1'
$env:LX_TRAY_RANGE_FIXTURE='1'
$serverFile=Join-Path $root 'tools/fixtures/lx-tray-range.cjs'
$benchServer=Start-Process -FilePath (Get-Command node).Source -ArgumentList @(('"{0}"' -f $serverFile),('"{0}"' -f $fixture)) -PassThru
$samples = [Collections.Generic.List[object]]::new()
$proc = $null
try {
    $serverReady=$false
    for($tries=0;$tries -lt 32;$tries++) {
        if($benchServer.HasExited) {throw 'The loopback synthetic media fixture failed to start'}
        try {
            if((Invoke-RestMethod 'http://127.0.0.1:19529/ready' -TimeoutSec 1) -eq 'LX_SYNTHETIC_RANGE') {
                $serverReady=$true;break
            }
        } catch {Start-Sleep -Milliseconds 175}
    }
    if(-not $serverReady) {throw 'No synthetic Range fixture available'}
    $start = [Diagnostics.Stopwatch]::StartNew()
    $proc = Start-Process -FilePath $app.FullName -ArgumentList @('--ci-tray-fixture', ('"{0}"' -f $fixture), ('"{0}"' -f $out)) -PassThru
    while((-not $proc.HasExited) -and $start.Elapsed.TotalSeconds -lt 42) {
        $rootId = [uint32]$proc.Id
        $pids = [Collections.Generic.HashSet[uint32]]::new()
        [void]$pids.Add($rootId)
        $children = Get-CimInstance Win32_Process | Select-Object ProcessId,ParentProcessId
        do {
            $previous = $pids.Count
            foreach($p in $children) { if($pids.Contains([uint32]$p.ParentProcessId)) { [void]$pids.Add([uint32]$p.ProcessId) } }
        } while($previous -ne $pids.Count)
        $phase = if(Test-Path $out) { Get-Content $out -Raw } else { 'starting' }
        $work = @(Get-CimInstance Win32_PerfFormattedData_PerfProc_Process |
            Where-Object { $pids.Contains([uint32]$_.IDProcess) })
        if ($work.Count) {
            $bytes = ($work | Measure-Object -Property WorkingSetPrivate -Sum).Sum
            if ($bytes -gt 0) { $samples.Add([pscustomobject]@{
                phase=$phase; seconds=[Math]::Round($start.Elapsed.TotalSeconds,2)
                processCount=$work.Count; privateWorkingSetBytes=[long]$bytes
                cpuPercentOfHost=[math]::Round((($work | Measure-Object -Property PercentProcessorTime -Sum).Sum / [Environment]::ProcessorCount),3)
            }) }
        }
        Start-Sleep -Milliseconds 750
        $proc.Refresh()
    }
} finally {
    if($proc -and -not $proc.HasExited) { Stop-Process -Id $proc.Id -Force }
    if(-not $benchServer.HasExited) { Stop-Process -Id $benchServer.Id -Force }
    Remove-Item Env:LX_TRAY_RANGE_FIXTURE -ErrorAction SilentlyContinue
}
$result = if(Test-Path $out) { Get-Content $out -Raw } else { 'no-marker' }
$steady=@($samples | Where-Object { $_.phase -in @('playing-tray','playing-hidden-no-tray') } |
    Sort-Object privateWorkingSetBytes)
$p95 = if ($steady.Count -ge 5) { $steady[[Math]::Ceiling($steady.Count*0.95)-1].privateWorkingSetBytes } else { $null }
$cpu = @($steady | Sort-Object cpuPercentOfHost)
$p95Cpu=if($cpu.Count -ge 5) { $cpu[[Math]::Ceiling($cpu.Count*0.95)-1].cpuPercentOfHost } else { $null }
$peak = if($samples.Count) { [long]($samples | Measure-Object -Property privateWorkingSetBytes -Maximum).Maximum } else { $null }
$gate = if ($p95 -and $peak -and $result -like 'pass*') { ($p95 -le 200000000 -and $peak -le 350000000) } else { $null }
[pscustomobject]@{
    environment='GitHub-hosted Windows Server x64; synthetic QuickJS source and loopback Range 24-bit FLAC; silent sink; no real game or physical audio';
    result=$result; steadyHostCpuP95Percent=$p95Cpu; steadyPrivateWorkingSetP95Bytes=$p95; sampledPeakPrivateWorkingSetBytes=$peak; targetsPassed=$gate; samples=$samples
} | ConvertTo-Json -Depth 5 | Set-Content build/windows-memory.json -Encoding utf8
Get-Content build/windows-memory.json
if($result -notlike 'pass*') { Write-Warning 'The hosted environment did not complete the packaged-app tray scenario; no pass claimed.' }
elseif ($gate -ne $true) { Write-Warning 'Resources were unmeasured or did not meet the target; this is not a release.' }
