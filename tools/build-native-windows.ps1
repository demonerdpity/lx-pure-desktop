$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
& python tools/fetch-native-audio.py
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$vswhere = Join-Path (Join-Path $env:ProgramFiles '\..\Program Files (x86)\Microsoft Visual Studio\Installer') 'vswhere.exe'
if (-not (Test-Path $vswhere)) { $vswhere = 'C:\Program Files (x86)\Microsoft Visual Studio\Installer\vswhere.exe' }
$vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (-not $vs) { throw 'Visual C++ build tools for x64 unavailable' }
if (-not (Get-Command cmake -ErrorAction SilentlyContinue)) {
    $vsCmake = Join-Path $vs 'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin'
    if (Test-Path (Join-Path $vsCmake 'cmake.exe')) { $env:Path = "$vsCmake;$env:Path" }
}
$vars = Join-Path $vs 'VC\Auxiliary\Build\vcvars64.bat'
$native = Join-Path $root 'build\native'
$res = Join-Path $root 'build\desktop-resources\windows-x64'
New-Item -ItemType Directory -Force $native,$res | Out-Null
& python tools/fetch-xiph-audio.py
if ($LASTEXITCODE) { exit $LASTEXITCODE }
$xiph=Join-Path $root 'build\official-xiph'
$prefix=Join-Path $xiph 'msvc-x64'
foreach($library in @('libogg-1.3.6','libvorbis-1.3.7','opus-1.6.1')) {
    # Quote each native argument: PowerShell otherwise treats the dotted policy
    # version as two tokens. CMake 3.15 also enables selecting the static MSVC CRT.
    $configure=@(
        '-S',(Join-Path $xiph $library),'-B',(Join-Path $xiph "$library-msvc"),'-A','x64',
        "-DCMAKE_INSTALL_PREFIX:PATH=$prefix","-DCMAKE_PREFIX_PATH:PATH=$prefix",
        '-DCMAKE_POLICY_VERSION_MINIMUM:STRING=3.15','-DCMAKE_POLICY_DEFAULT_CMP0091:STRING=NEW',
        '-DCMAKE_MSVC_RUNTIME_LIBRARY:STRING=MultiThreaded','-DCMAKE_C_FLAGS_RELEASE:STRING=/O2 /MT /DNDEBUG',
        '-DBUILD_SHARED_LIBS:BOOL=OFF','-DBUILD_TESTING:BOOL=OFF'
    )
    & cmake @configure
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
    & cmake --build (Join-Path $xiph "$library-msvc") --config Release --target install --parallel 2
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
}
$include=Join-Path $prefix 'include'
$xlink=Join-Path $prefix 'lib'
$opusInclude=Join-Path $include 'opus'
$opusFile=Join-Path $xiph 'opusfile-0.12'
$opusFileInclude=Join-Path $opusFile 'include'
$opusObj=Join-Path $native 'opusfile-obj'
New-Item -ItemType Directory -Force $opusObj | Out-Null
$opusFiles=@('info','internal','opusfile','stream')
$opusSources=($opusFiles | ForEach-Object { '"' + (Join-Path $opusFile ("src\"+$_+'.c')) + '"' }) -join ' '
$opusObjects=($opusFiles | ForEach-Object { '"' + (Join-Path $opusObj ($_+'.obj')) + '"' }) -join ' '
$opusLib=Join-Path $native 'lxopusfile.lib'
$line='call "{0}" && cl.exe /nologo /O2 /MT /std:c11 /D_CRT_SECURE_NO_WARNINGS /I"{1}" /I"{2}" /I"{3}" /c {4} /Fo"{5}\\" && lib.exe /nologo /OUT:"{6}" {7}' -f $vars,$include,$opusInclude,$opusFileInclude,$opusSources,$opusObj,$opusLib,$opusObjects
& cmd.exe /D /S /C $line
if($LASTEXITCODE) { exit $LASTEXITCODE }
$linked=@('ogg','vorbis','vorbisfile','opus') | ForEach-Object {
    $library=$_
    $candidates=@(Get-ChildItem -LiteralPath $xlink -Filter '*.lib' -File |
        Where-Object { $_.BaseName -in @($library,"lib$library","$library-static","lib$library-static") })
    if($candidates.Count -ne 1) { throw "Expected one Xiph library: $library" }
    '"' + $candidates[0].FullName + '"'
}
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c11 /D_CRT_SECURE_NO_WARNINGS /DLX_ENABLE_VORBIS /DLX_ENABLE_OPUS /I"{3}" /I"{5}" /I"{6}" /LD "{1}" /Fo"{2}\lxaudio.obj" /Fe"{2}\lxaudio.dll" /link "{7}" {4} ole32.lib user32.lib winmm.lib advapi32.lib mfuuid.lib /INCREMENTAL:NO' -f $vars,(Join-Path $root 'native\lxaudio.c'),$native,$include,($linked -join ' '),$opusInclude,$opusFileInclude,$opusLib
& cmd.exe /D /S /C $line
if ($LASTEXITCODE) { exit $LASTEXITCODE }
Copy-Item (Join-Path $native 'lxaudio.dll') $res
$licenses=Join-Path $res 'licenses'
New-Item -ItemType Directory -Force $licenses | Out-Null
Copy-Item (Join-Path $xiph 'libogg-1.3.6\COPYING') (Join-Path $licenses 'Xiph-libogg.txt')
Copy-Item (Join-Path $xiph 'libvorbis-1.3.7\COPYING') (Join-Path $licenses 'Xiph-libvorbis.txt')
Copy-Item (Join-Path $xiph 'opus-1.6.1\COPYING') (Join-Path $licenses 'Xiph-libopus.txt')
Copy-Item (Join-Path $xiph 'opusfile-0.12\COPYING') (Join-Path $licenses 'Xiph-opusfile.txt')
$line = 'call "{0}" && cl.exe /nologo /O2 /MT /std:c++20 /EHsc /LD "{1}" /Fo"{2}\lxmedia.obj" /Fe"{2}\lxmedia.dll" /link windowsapp.lib runtimeobject.lib user32.lib ole32.lib uuid.lib dwmapi.lib /INCREMENTAL:NO' -f $vars,(Join-Path $root 'native\windows_media.cpp'),$native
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
