$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or $env:GITHUB_REPOSITORY -ne 'demonerdpity/lx-pure-desktop' -or $env:GITHUB_REF -ne 'refs/heads/ci/installed-drag-artwork') { throw 'Installer verification is isolated to the named Windows runner.' }
$jdk=Join-Path $env:JAVA_HOME 'bin\jpackage.exe'
$root=(Get-Location).Path
$image=(Resolve-Path 'build/compose/binaries/main/app/LXPureDeskKotlin').Path
if(-not (Test-Path (Join-Path $image 'LXPureDeskKotlin.exe') -PathType Leaf)) { throw 'Expected the already built Compose app image.' }
$dest=Join-Path $root 'build/compose/binaries/main/exe'
$resources=(Resolve-Path 'tools/windows-preview-jpackage').Path
$temp=Join-Path $env:RUNNER_TEMP 'lx044-jpackage-options'
$env:LX_MSI_OPTIONS_PROOF=Join-Path $root 'build/windows-installer-options.txt'
& $jdk --type exe --app-image $image --dest $dest --temp $temp --resource-dir $resources --name LXPureDeskKotlin --app-version '0.4.7' --vendor 'LX Pure Desk contributors' --win-per-user-install --win-menu --win-menu-group 'LX Pure Desk' --win-dir-chooser --win-shortcut --win-shortcut-prompt
if($LASTEXITCODE) { throw 'jpackage could not build the interactive preview.' }
if(-not (Test-Path -LiteralPath $env:LX_MSI_OPTIONS_PROOF -PathType Leaf)) {throw 'The embedded MSI was not adjusted and inspected.'}
Get-Content -LiteralPath $env:LX_MSI_OPTIONS_PROOF
$msi=@(Get-ChildItem -LiteralPath $temp -Recurse -File -Filter '*.msi')
if($msi.Count -ne 1) {throw 'Expected one inspected MSI to be embedded in Setup.'}
$exe=Join-Path $dest 'LXPureDeskKotlin-0.4.7.exe'
python -c "import mmap,sys; m=open(sys.argv[1],'rb').read(); f=open(sys.argv[2],'rb'); exe=mmap.mmap(f.fileno(),0,access=mmap.ACCESS_READ); assert len(m)>1000000 and exe.find(m)>=0, 'Inspected MSI is not byte-for-byte inside the tested EXE'" $msi[0].FullName $exe
if($LASTEXITCODE) {throw 'Could not match inspected MSI to final Setup.'}
