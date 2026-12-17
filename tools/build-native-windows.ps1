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
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c11 /D_CRT_SECURE_NO_WARNINGS /LD "{1}" /Fo"{2}\lxaudio.obj" /Fe"{2}\lxaudio.dll" /link ole32.lib user32.lib winmm.lib advapi32.lib mfuuid.lib /INCREMENTAL:NO' -f $vars,(Join-Path $root 'native\lxaudio.c'),$native
& cmd.exe /D /S /C $line
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Copy-Item (Join-Path $native 'lxaudio.dll') $res
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c++20 /EHsc /LD "{1}" /Fo"{2}\lxmedia.obj" /Fe"{2}\lxmedia.dll" /link windowsapp.lib runtimeobject.lib user32.lib /INCREMENTAL:NO' -f $vars,(Join-Path $root 'native\windows_media.cpp'),$native
& cmd.exe /D /S /C $line
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Copy-Item (Join-Path $native 'lxmedia.dll') $res
$vendor = Join-Path $root 'native\vendor'
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c11 /D_CRT_SECURE_NO_WARNINGS /I"{1}" "{2}" /Fo"{3}\verify_gapless.obj" /Fe"{3}\verify_gapless.exe" /link /INCREMENTAL:NO' -f $vars,$vendor,(Join-Path $root 'native\tests\verify_gapless_mixer.c'),$native
& cmd.exe /D /S /C $line
if ($LASTEXITCODE) { exit $LASTEXITCODE }
& (Join-Path $native 'verify_gapless.exe')
if ($LASTEXITCODE) { exit $LASTEXITCODE }


& python tools/fetch-quickjs.py
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$qjs = Join-Path $root 'build\quickjs-source'
$files = @((Join-Path $root 'native\lxsandbox.c'))
$files += @('quickjs.c','libregexp.c','libunicode.c','dtoa.c') | ForEach-Object { Join-Path $qjs $_ }
$inputs = ($files | ForEach-Object { '"' + $_ + '"' }) -join ' '
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c11 /experimental:c11atomics /D_CRT_SECURE_NO_WARNINGS /D_GNU_SOURCE /DWIN32_LEAN_AND_MEAN /D_WIN32_WINNT=0x0601 /I"{1}" /LD {2} /Fo"{3}\\" /Fe"{3}\lxsandbox.dll" /link /INCREMENTAL:NO' -f $vars,$qjs,$inputs,$native
& cmd.exe /D /S /C $line
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Copy-Item (Join-Path $native 'lxsandbox.dll') $res

$file = Join-Path $native '24-bit-fixture.flac'
[IO.File]::WriteAllBytes($file,[Convert]::FromBase64String((Get-Content native/tests/24-bit-fixture.flac.b64 -Raw)))
& python native/tests/verify_flac.py (Join-Path $native 'lxaudio.dll') $file
if ($LASTEXITCODE) { exit $LASTEXITCODE }

$m4a=Join-Path $native '合成 AAC 样本.m4a'
[IO.File]::WriteAllBytes($m4a,[Convert]::FromBase64String((Get-Content native/tests/synthetic-aac-fixture.b64 -Raw)))
& python native/tests/verify_m4a.py (Join-Path $native 'lxaudio.dll') $m4a
if($LASTEXITCODE) { exit $LASTEXITCODE }
& python native/tests/verify_gapless_m4a.py (Join-Path $native 'lxaudio.dll') $m4a
if($LASTEXITCODE) { exit $LASTEXITCODE }
