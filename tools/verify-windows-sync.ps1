$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$commit = 'd47aca4284a7c4d9ef755df1f44fb0b0a5b2af36'
$fixture = Join-Path $root 'build\official-sync-fixture'
$server = Join-Path $fixture 'source'
New-Item -ItemType Directory -Force $server | Out-Null
& git -C $server init -q
if($LASTEXITCODE) { exit $LASTEXITCODE }
& git -C $server fetch -q --depth=1 https://github.com/lyswhut/lx-music-sync-server.git $commit
if($LASTEXITCODE) { exit $LASTEXITCODE }
& git -C $server checkout -q --detach FETCH_HEAD
if($LASTEXITCODE) { exit $LASTEXITCODE }
if((& git -C $server rev-parse HEAD).Trim() -ne $commit) { throw 'Official fixture commit mismatch' }

Push-Location $server
try {
    & npm.cmd ci --ignore-scripts --no-audit --no-fund --loglevel error
    if($LASTEXITCODE) { exit $LASTEXITCODE }
    & npm.cmd run build
    if($LASTEXITCODE) { exit $LASTEXITCODE }
} finally { Pop-Location }

$env:BIND_IP='127.0.0.1'
$env:PORT='19527'
$env:DATA_PATH=Join-Path $fixture 'synthetic-data'
$env:LOG_PATH=Join-Path $fixture 'synthetic-log'
$env:LX_USER_fixture='fixture-only-0195'
$env:LX_FIXTURE_URL='http://127.0.0.1:19527'
$env:LX_FIXTURE_SERVER=$server
$env:LX_FIXTURE_PEER=Join-Path $root 'tools\fixtures\lx-sync-fixture-peer.cjs'
$env:LX_AUTO_FIXTURE_PEER=Join-Path $root 'tools\fixtures\lx-auto-fixture-peer.cjs'

$stdout=Join-Path $fixture 'server.out.txt'
$stderr=Join-Path $fixture 'server.err.txt'
$argsForFixture=@{FilePath=(Get-Command node).Source; ArgumentList='./index.js';WorkingDirectory=$server;RedirectStandardError=$stderr;RedirectStandardOutput=$stdout;PassThru=$true}
$proc=Start-Process @argsForFixture
try {
    $ready=$false
    for($i=0;$i -lt 35;$i++) {
        try {
            $hello=Invoke-RestMethod ('{0}/hello' -f $env:LX_FIXTURE_URL) -TimeoutSec 1
            if($hello -eq 'Hello~::^-^::~v4~') { $ready=$true; break }
        } catch { }
        if($proc.HasExited) { break }
        Start-Sleep -Milliseconds 200
    }
    if(-not $ready) { throw 'Pinned loopback fixture did not start' }
    & gradle --no-daemon --console=plain desktopTest
    if($LASTEXITCODE) {
       $testExit = $LASTEXITCODE
       Get-ChildItem build/test-results/desktopTest/TEST-*.xml -ErrorAction SilentlyContinue | ForEach-Object {
          $report = [xml](Get-Content $_.FullName -Raw)
          Select-Xml -Xml $report -XPath '//testcase[failure]' | ForEach-Object {
             $case = $_.Node
             Write-Output ("Synthetic test failure: {0}.{1} — {2}" -f $case.classname,$case.name,$case.failure.message)
          }
       }
       exit $testExit
    }
    $xmls=Get-ChildItem build/test-results/desktopTest/TEST-*.xml | ForEach-Object { [xml](Get-Content $_.FullName -Raw) }
    if((($xmls | ForEach-Object { [int]$_.testsuite.skipped }) | Measure-Object -Sum).Sum) {
       throw 'A local official-server test was skipped'
    }
    $count=(($xmls | ForEach-Object { [int]$_.testsuite.tests }) | Measure-Object -Sum).Sum
    Write-Output "PASS $count Windows desktop regressions (official v2.1.2, isolated loopback, no skips)"
} finally {
    if(-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force }
}
