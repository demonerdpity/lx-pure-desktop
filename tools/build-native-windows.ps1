$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
& python tools/fetch-native-audio.py
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$vswhere = Join-Path (Join-Path $env:ProgramFiles '\..\Program Files (x86)\Microsoft Visual Studio\Installer') 'vswhere.exe'
if (-not (Test-Path $vswhere)) { $vswhere = 'C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe' }
$vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (-not $vs) { throw 'Visual C++ build tools for x64 unavailable' }
$vars = Join-Path $vs 'VC\Auxiliary\Build\vcvars64.bat'
$native = Join-Path $root 'build\native'
$res = Join-Path $root 'build\desktop-resources\windows-x64'
New-Item -ItemType Directory -Force $native,$res | Out-Null
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c11 /D_CRT_SECURE_NO_WARNINGS /LD "{1}" /Fo"{2}\lxaudio.obj" /Fe"{2}\lxaudio.dll" /link ole32.lib user32.lib winmm.lib advapi32.lib /INCREMENTAL:NO' -f $vars,(Join-Path $root 'native\lxaudio.c'),$native
& cmd.exe /D /S /C $line
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Copy-Item (Join-Path $native 'lxaudio.dll') $res
$file = Join-Path $native '24-bit-fixture.flac'
[IO.File]::WriteAllBytes($file,[Convert]::FromBase64String((Get-Content native/tests/24-bit-fixture.flac.b64 -Raw)))
& python native/tests/verify_flac.py (Join-Path $native 'lxaudio.dll') $file
if ($LASTEXITCODE) { exit $LASTEXITCODE }
