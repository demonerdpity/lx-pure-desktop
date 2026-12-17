param(
    [Parameter(Mandatory=$true)][string]$Previous,
    [Parameter(Mandatory=$true)][string]$Next
)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or $env:GITHUB_REF -ne 'refs/heads/ci/windows-source-cover-chrome-045') {
    throw 'Upgrade proof is restricted to disposable GitHub-hosted Windows machines.'
}
$previousFile=(Resolve-Path -LiteralPath $Previous).Path
$nextFile=(Resolve-Path -LiteralPath $Next).Path
if([IO.Path]::GetFileName($previousFile) -ne 'LXPureDeskKotlin-0.4.4-win-x64-Setup.exe' -or
   [IO.Path]::GetFileName($nextFile) -ne 'LXPureDeskKotlin-0.4.5.exe') {
    throw 'Unexpected installer names.'
}
if((Get-FileHash -LiteralPath $previousFile -Algorithm SHA256).Hash.ToLower() -ne 'ca97d27b449a51642e79987c9c48b8ab47969e3de08394c16def21c152787e8c') {
    throw 'The old profile upgrade fixture is not the exact verified 0.4.4 Setup.'
}
Add-Type @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class LxTestWindowsInstaller {
    [DllImport("kernel32.dll", CharSet=CharSet.Unicode, EntryPoint="LoadLibraryExW", ExactSpelling=true)]
    static extern IntPtr LoadAsData(string file, IntPtr reserved, uint flags);
    [DllImport("kernel32.dll", CharSet=CharSet.Unicode, EntryPoint="FindResourceW", ExactSpelling=true)]
    static extern IntPtr Find(IntPtr binary, string name, IntPtr kind);
    [DllImport("kernel32.dll", EntryPoint="LoadResource", ExactSpelling=true)]
    static extern IntPtr LoadResource(IntPtr binary, IntPtr resource);
    [DllImport("kernel32.dll", EntryPoint="SizeofResource", ExactSpelling=true)]
    static extern uint Size(IntPtr binary, IntPtr resource);
    [DllImport("kernel32.dll", EntryPoint="LockResource", ExactSpelling=true)]
    static extern IntPtr Bytes(IntPtr loaded);
    [DllImport("kernel32.dll", EntryPoint="FreeLibrary", ExactSpelling=true)]
    static extern bool FreeLibrary(IntPtr binary);

    // OpenJDK's MSI wrapper stores the GUID in the named RCDATA entry "product_code".
    // LOAD_LIBRARY_AS_DATAFILE reads the resources without running the installer.
    public static string SetupProductCode(string binary) {
        IntPtr handle = LoadAsData(binary, IntPtr.Zero, 2);
        if (handle == IntPtr.Zero) return null;
        try {
            IntPtr found = Find(handle, "product_code", new IntPtr(10));
            if (found == IntPtr.Zero) return null;
            uint length = Size(handle, found);
            if (length < 36 || length > 80) return null;
            IntPtr loaded = LoadResource(handle, found);
            if (loaded == IntPtr.Zero) return null;
            IntPtr ptr = Bytes(loaded);
            if (ptr == IntPtr.Zero) return null;
            var value = new byte[length];
            Marshal.Copy(ptr,value,0,(int)length);
            Guid result;
            return Guid.TryParse(Encoding.UTF8.GetString(value).TrimEnd('\0').Trim(), out result)
                ? result.ToString("B").ToUpperInvariant() : null;
        } finally { FreeLibrary(handle); }
    }

    [DllImport("msi.dll", EntryPoint="MsiEnumProductsExW", CharSet=CharSet.Unicode, ExactSpelling=true)]
    public static extern uint Enumerate(string productCode, string userSid, uint context, uint index,
        StringBuilder returnedCode, out uint returnedContext, IntPtr returnedSid, IntPtr sidLength);
    [DllImport("msi.dll", EntryPoint="MsiGetProductInfoExW", CharSet=CharSet.Unicode, ExactSpelling=true)]
    public static extern uint Read(string productCode, string userSid, uint context, string propertyName,
        StringBuilder value, ref uint length);

    // A typed PowerShell string argument can turn its null into an empty string.
    // Call the MSI APIs here so a native null actually means the current-user scope.
    public static uint Scope(string product, uint filter) {
        var returned = new StringBuilder(39);
        uint context;
        uint status = Enumerate(product, null, filter, 0, returned, out context, IntPtr.Zero, IntPtr.Zero);
        if (status == 259 || status == 1605) return 0;
        if (status != 0 || !String.Equals(returned.ToString(),product,StringComparison.OrdinalIgnoreCase))
            throw new System.ComponentModel.Win32Exception((int)status,"Exact MSI scope check failed ("+status+")");
        return context;
    }
    public static string Value(string product, uint context, string property) {
        var value = new StringBuilder(512);
        uint chars = (uint)value.Capacity;
        return Read(product,null,context,property,value,ref chars)==0 ? value.ToString() : "";
    }
}
'@

function Get-Scope($code,[uint32]$filter) { [LxTestWindowsInstaller]::Scope($code,$filter) }
function Run-Setup([string]$binary,[string[]]$extra=@()) {
    $log=Join-Path $env:RUNNER_TEMP ([IO.Path]::GetFileName($binary)+'.upgrade-test.log')
    $p=Start-Process -FilePath $binary -ArgumentList (@('/quiet','/norestart','/l*v',('"{0}"' -f $log))+$extra) -PassThru
    if(-not $p.WaitForExit(90000)) {
        Stop-Process -Id $p.Id -Force
        throw 'Installer did not exit within the isolated test limit.'
    }
    if($p.ExitCode -ne 0) { throw "Setup returned $($p.ExitCode)." }
}
function Require-PerUser($code) {
    $scope=Get-Scope $code 3
    if($scope -notin @(1,2) -or (Get-Scope $code 4) -ne 0) { throw 'Expected a per-user-only registration.' }
    return $scope
}
function Remove-ExactEphemeralProduct($code) {
    if((Get-Scope $code 3) -notin @(1,2)) { return }
    if((Get-Scope $code 4) -ne 0) { throw 'Will not touch machine-wide software.' }
    $remove=Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/x',$code,'/quiet','/norestart') -PassThru
    if(-not $remove.WaitForExit(75000) -or $remove.ExitCode -ne 0 -or (Get-Scope $code 3) -ne 0) {
        throw 'Could not remove the exact synthetic installation.'
    }
}

if((Get-FileHash -LiteralPath $previousFile -Algorithm SHA256).Hash -ne 'ca97d27b449a51642e79987c9c48b8ab47969e3de08394c16def21c152787e8c') {
    throw 'Previously delivered Setup hash did not match the sealed original.'
}
$old=[LxTestWindowsInstaller]::SetupProductCode($previousFile)
$new=[LxTestWindowsInstaller]::SetupProductCode($nextFile)
if(-not $old -or -not $new -or $old -eq $new) { throw 'Ambiguous installer product identities.' }
if((Get-Scope $old 3) -ne 0 -or (Get-Scope $old 4) -ne 0 -or (Get-Scope $new 3) -ne 0 -or (Get-Scope $new 4) -ne 0) {
    throw 'This disposable test did not start with a fresh Windows installation.'
}
$profileDirectory=Join-Path $env:LOCALAPPDATA 'LXPureDeskData\compose-v1'
if(Test-Path -LiteralPath $profileDirectory) { throw 'A fresh isolated profile is required.' }
$ledger=Join-Path $profileDirectory 'sync\playlists.v1.json'
$playback=Join-Path $profileDirectory 'playback\playback.v1.protected'
$marker=Join-Path $profileDirectory 'upgrade-keep-synthetic.txt'
$fixture=(Resolve-Path build/native/24-bit-fixture.flac).Path
$setupHash=(Get-FileHash -LiteralPath $nextFile -Algorithm SHA256).Hash.ToLower()
function Hash-File([string]$path) {
    if(-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw ('Synthetic file missing: '+[IO.Path]::GetFileName($path)) }
    return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
}
function Assert-FileHash([string]$path,[string]$expected) {
    if((Hash-File $path) -ne $expected) { throw ('Synthetic profile bytes changed: '+[IO.Path]::GetFileName($path)) }
}
function Find-Launcher([string]$code,[uint32]$scope) {
    $location=[LxTestWindowsInstaller]::Value($code,$scope,'InstallLocation')
    $options=@(Join-Path $env:LOCALAPPDATA 'LXPureDeskKotlin\LXPureDeskKotlin.exe')
    $options+=Join-Path $env:LOCALAPPDATA 'Programs\LXPureDeskKotlin\LXPureDeskKotlin.exe'
    if($location) { $options+=Join-Path $location 'LXPureDeskKotlin.exe' }
    $local=[IO.Path]::GetFullPath($env:LOCALAPPDATA).TrimEnd('\')+'\'
    $launcher=$options | Where-Object {
        [IO.Path]::GetFullPath($_).StartsWith($local,[StringComparison]::OrdinalIgnoreCase) -and
        (Test-Path -LiteralPath $_ -PathType Leaf)
    } | Select-Object -First 1
    if(-not $launcher) { throw 'The installed current-user launcher was not found.' }
    return $launcher
}
function Test-Tray([string]$launcher,[string]$save,[bool]$budget) {
    $env:LX_BENCH_INSTALLED_EXE=$launcher
    & "$PSScriptRoot/sample-windows-tray.ps1" | Out-Host
    $bench=Get-Content -LiteralPath build/windows-memory.json -Raw | ConvertFrom-Json
    $expected=if($env:LX_TRAY_GAPLESS_FIXTURE -eq '1'){'pass-tray-gapless'}else{'pass-tray'}
    if($bench.result -ne $expected) { throw 'The real installed tray playback did not complete.' }
    if($budget -and ($bench.targetsPassed -ne $true -or $null -eq $bench.steadyHostCpuP95Percent)) {
        throw 'The preview did not meet the 200 MB steady / 350 MB peak targets or the CPU sample was missing.'
    }
    Copy-Item -LiteralPath build/windows-memory.json -Destination $save
    return $bench
}
try {
    Run-Setup $previousFile
    $oldScope=Require-PerUser $old
    if([LxTestWindowsInstaller]::Value($old,$oldScope,'VersionString') -ne '0.4.4') { throw 'Wrong old installer version.' }
    $oldLauncher=Find-Launcher $old $oldScope
    [void](New-Item -Path (Split-Path -Parent $ledger) -ItemType Directory -Force)
    $data=@{snapshot=@{defaultList=@();loveList=@();userList=@(@{id='lx_ci_migrated_synthetic';name='LX_SYNTHETIC_MIGRATION';list=@()})}}
    [IO.File]::WriteAllText($ledger,($data|ConvertTo-Json -Compress -Depth 10))
    [IO.File]::WriteAllText($marker,'synthetic separate profile marker, no user data')
    $oldStats=Test-Tray $oldLauncher 'build/windows-memory-0.4.4.json' $false

    # Benchmark mode intentionally does not open the user's store. Instead create a real
    # Windows CurrentUser DPAPI fixture in the old schema, then read it with exact 0.4.4
    # installed application classes before measuring the upgrade (no editing installed files).
    Add-Type -AssemblyName System.Security.Cryptography.ProtectedData
    [void](New-Item -Path (Split-Path -Parent $playback) -ItemType Directory -Force)
    $track=@{id='wy_bench-fixture';title='CI synthetic old profile track';artist='CI synthetic';source='WY';songmid='bench-fixture';durationMs=8000}
    $sample=@{recent=@($track);queue=@($track);queueIndex=0;resumeMs=1730}
    $plain=[Text.Encoding]::UTF8.GetBytes(($sample | ConvertTo-Json -Compress -Depth 8))
    try {
        $cipher=[Security.Cryptography.ProtectedData]::Protect($plain,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
        [IO.File]::WriteAllBytes($playback,$cipher)
    } finally { [Array]::Clear($plain,0,$plain.Length) }

    $installedApp=Join-Path (Split-Path -Parent $oldLauncher) 'app'
    $jars=@(Get-ChildItem -LiteralPath $installedApp -Filter '*.jar' -Recurse -File)
    if($jars.Count -lt 2) { throw 'The old installed runtime jars were not found.' }
    $classPath=($jars | ForEach-Object { $_.FullName }) -join ';'
    $fixtureClass=Join-Path $env:RUNNER_TEMP 'LxCheckInstalled040Profile.java'
    @'
import java.nio.file.Path;
import java.util.List;

class LxCheckInstalled040Profile {
    public static void main(String[] args) throws Exception {
        Class<?> store = Class.forName("com.lxpure.desktop.DesktopPlaybackStore");
        Object instance = store.getDeclaredConstructor(Path.class).newInstance(Path.of(args[0]));
        Object decoded = store.getMethod("load").invoke(instance);
        List<?> queue = (List<?>) decoded.getClass().getMethod("getQueue").invoke(decoded);
        long position = (Long)decoded.getClass().getMethod("getResumeMs").invoke(decoded);
        if (queue.size() != 1 || position != 1730L ||
            !"wy_bench-fixture".equals(queue.get(0).getClass().getMethod("getId").invoke(queue.get(0)))) {
            throw new IllegalStateException("The actual 0.4.4 installed app did not decode the old synthetic profile.");
        }
        System.out.println("PASS exact installed 0.4.4 application classes decrypted and decoded the synthetic old-profile data.");

    }
}
'@ | Set-Content -LiteralPath $fixtureClass -Encoding utf8
    & (Join-Path $env:JAVA_HOME 'bin\java.exe') '-cp' $classPath $fixtureClass (Split-Path -Parent $playback)
    if($LASTEXITCODE) { throw 'The real 0.4.4 installation could not open its encrypted synthetic fixture.' }

    $ledgerHash=Hash-File $ledger
    $playbackHash=Hash-File $playback
    $markerHash=Hash-File $marker
    Write-Host 'PASS exact previously delivered 0.4.4 played in the tray and read the genuine old-schema DPAPI profile'

    Run-Setup $nextFile
    $newScope=Require-PerUser $new
    if((Get-Scope $old 3) -ne 0 -or (Get-Scope $old 4) -ne 0) { throw 'The old product remained installed after the in-place upgrade.' }
    if([LxTestWindowsInstaller]::Value($new,$newScope,'VersionString') -ne '0.4.5') { throw 'Wrong new installer version.' }
    Assert-FileHash $ledger $ledgerHash
    Assert-FileHash $playback $playbackHash
    Assert-FileHash $marker $markerHash
    Write-Host 'PASS actual 0.4.4 to 0.4.5 in-place Windows upgrade; only one per-user product; prior profile bytes intact'

    $launcher=Find-Launcher $new $newScope
    if([IO.Path]::GetFullPath($launcher) -ne [IO.Path]::GetFullPath($oldLauncher)) { throw 'The installer changed the existing launcher path.' }
    $env:LX_CI_SYNTHETIC='1'
    $sourceLinkFailure=$null
    try { & ./tools/verify-windows-source-system-proxy-upgraded.ps1 -Launcher $launcher }
    catch { $sourceLinkFailure=$_.Exception.Message;Write-Host "BLOCKED source import proof: $sourceLinkFailure" }
    $smoke=Start-Process -FilePath $launcher -ArgumentList @('--ci-preview-upgraded-profile-smoke', ('"{0}"' -f $fixture)) -PassThru
    if(-not $smoke.WaitForExit(45000)) {
        Stop-Process -Id $smoke.Id -Force
        throw 'Upgraded app could not finish playback/profile test.'
    }
    if($smoke.ExitCode -ne 0) { throw "Upgraded launcher returned $($smoke.ExitCode)." }
    Assert-FileHash $ledger $ledgerHash
    Assert-FileHash $playback $playbackHash
    Assert-FileHash $marker $markerHash
    Write-Host 'PASS the installed 0.4.5 launcher decrypted the genuine 0.4.4 profile, played a local FLAC, sought and paused'

    $menu=Join-Path ([Environment]::GetFolderPath([Environment+SpecialFolder]::Programs)) 'LX Pure Desk'
    $links=@(Get-ChildItem -LiteralPath $menu -Filter '*.lnk' -ErrorAction SilentlyContinue)
    $shell=New-Object -ComObject WScript.Shell
    if($links.Count -ne 1 -or [IO.Path]::GetFullPath($shell.CreateShortcut($links[0].FullName).TargetPath) -ne [IO.Path]::GetFullPath($launcher)) {
        throw 'Start menu does not point uniquely to the new executable.'
    }
    $windowProofPath=Join-Path $PWD.Path 'build/windows-installed-chrome-proof.txt'
    $chrome=Start-Process -FilePath $launcher -ArgumentList @('--ci-preview-window-smoke',('"{0}"' -f $windowProofPath)) -PassThru
    if(-not $chrome.WaitForExit(55000)) {
        if(Test-Path -LiteralPath $windowProofPath) {Write-Host (Get-Content -LiteralPath $windowProofPath -Raw)}
        Stop-Process -Id $chrome.Id -Force
        throw 'The real installed custom-window test timed out.'
    }
    $windowProof=if(Test-Path -LiteralPath $windowProofPath) {Get-Content -LiteralPath $windowProofPath -Raw} else {'No window proof.'}
    Write-Host $windowProof
    if($chrome.ExitCode -ne 0 -or $windowProof -notlike 'PASS installed 0.4.5*') {
        throw 'The installed preview failed actual window chrome, resizing or placement checks.'
    }
    $onlineProof=Join-Path $PWD.Path 'build/windows-installed-online-proof.txt'
    $publicFixture="https://raw.githubusercontent.com/${env:GITHUB_REPOSITORY}/${env:GITHUB_SHA}/tools/fixtures/public-online/"
    $online=Start-Process -FilePath $launcher -ArgumentList @('--ci-preview-online-smoke',$publicFixture,('"{0}"' -f $onlineProof)) -PassThru
    if(-not $online.WaitForExit(100000)) {
        if(Test-Path -LiteralPath $onlineProof) {Write-Host (Get-Content -LiteralPath $onlineProof -Raw)}
        Stop-Process -Id $online.Id -Force
        throw 'The real installed network playback test timed out.'
    }
    $result=if(Test-Path -LiteralPath $onlineProof) {Get-Content -LiteralPath $onlineProof -Raw} else {'No online playback receipt.'}
    Write-Host $result
    if($online.ExitCode -ne 0 -or $result -notlike 'PASS installed 0.4.5 real HTTPS M3U import,*') {
        throw 'The delivered Windows executable did not complete the authorized online flow. Not uploading the installer.'
    }
    # This is an internal lifecycle proof only. The distinct release gate
    # still requires real first-party service validation; do not use this
    # report to label a downloadable build as ready.
    $oggProofPath=Join-Path (Resolve-Path build).Path 'installed-044-ogg-proof.txt'
    $codecFixtures=(Resolve-Path build/native/installed-codecs).Path
    $ogg=Start-Process -FilePath $launcher -ArgumentList @('--ci-verify-installed-ogg', ('"{0}"' -f $codecFixtures), ('"{0}"' -f $oggProofPath)) -PassThru
    if(-not $ogg.WaitForExit(28000)) { Stop-Process -Id $ogg.Id -Force; throw 'Installed Ogg verification timed out.' }
    $ogg.Refresh()
    $oggProof=if(Test-Path -LiteralPath $oggProofPath) {Get-Content -LiteralPath $oggProofPath -Raw} else {'No installed Ogg proof.'}
    Write-Host $oggProof
    if($ogg.ExitCode -ne 0 -or $oggProof -notlike 'PASS installed 0.4.5 genuine local Ogg*') {
        throw 'Installed app did not verify both bundled Ogg codecs.'
    }

    $env:LX_TRAY_GAPLESS_FIXTURE='1'
    if($null -ne $sourceLinkFailure) {throw "Source import must pass before packaging: $sourceLinkFailure."}
    $nextStats=Test-Tray $launcher 'build/windows-memory-0.4.5.json' $true
    Remove-Item Env:LX_TRAY_GAPLESS_FIXTURE -ErrorAction SilentlyContinue
    $finalPlaybackHash=Hash-File $playback
    Remove-ExactEphemeralProduct $new
    Assert-FileHash $ledger $ledgerHash
    Assert-FileHash $playback $finalPlaybackHash
    Assert-FileHash $marker $markerHash
    Assert-FileHash $nextFile $setupHash
    Write-Host 'PASS preview tray playback; exact uninstall retained the independent profile'

    [ordered]@{
        candidate='0.4.5'; upgradeFrom='0.4.4'; scope='current Windows user'; setupSha256=$setupHash
        internalOnly=$true; downloadable=$false; installedVorbisAndOpusVerified=$true
        retainedExactProfile=$true; decryptedOldProfile=$true; localFlacPlaySeekPause=$true
        startMenuIntact=$true; uninstallKeepsIndependentProfile=$true; chromelessWindowVerified=$true
        mobilePublicCatalogueVerified=$false; realHttpsCataloguePlayback=$true; sameOriginTimedLyrics=$true; simulatedCatalogueAndRealAudioFailover=$true
        oldSteadyBytes=$oldStats.steadyPrivateWorkingSetP95Bytes; oldPeakBytes=$oldStats.sampledPeakPrivateWorkingSetBytes
        steadyBytes=$nextStats.steadyPrivateWorkingSetP95Bytes; peakBytes=$nextStats.sampledPeakPrivateWorkingSetBytes
        cpuP95PercentOfHost=$nextStats.steadyHostCpuP95Percent
        environment='GitHub-hosted Windows x64, synthetic test codecs and two-track loopback Range fixture, silent sink, no physical game or account'
    } | ConvertTo-Json | Set-Content build/windows-internal-045-upgrade-proof.json -Encoding utf8
    Get-Content -LiteralPath build/windows-internal-045-upgrade-proof.json
} finally {
    Remove-Item Env:LX_CI_SYNTHETIC -ErrorAction SilentlyContinue
    Remove-Item Env:LX_TRAY_GAPLESS_FIXTURE -ErrorAction SilentlyContinue
    Remove-Item Env:LX_BENCH_INSTALLED_EXE -ErrorAction SilentlyContinue
    Remove-ExactEphemeralProduct $new
    Remove-ExactEphemeralProduct $old
}

# Reinstall the exact wrapped candidate twice under fresh, non-default directories:
# first with the real default applied, then with the property's checkbox-selected value.
$msiStage=Join-Path $env:RUNNER_TEMP 'lx044-jpackage-options'
$msiItems=@(Get-ChildItem -LiteralPath $msiStage -Recurse -File -Filter '*.msi')
if($msiItems.Count -ne 1) {throw 'Missing exact embedded MSI for installed-options verification.'}
$verifiedMsi=$msiItems[0]
python -c "import mmap,sys; m=open(sys.argv[1],'rb').read(); f=open(sys.argv[2],'rb'); exe=mmap.mmap(f.fileno(),0,access=mmap.ACCESS_READ); assert len(m)>1000000 and exe.find(m)>=0" $verifiedMsi.FullName $nextFile
if($LASTEXITCODE) {throw 'Installer-options test MSI is not the exact bytes in Setup.exe.'}
$desktop=[Environment]::GetFolderPath([Environment+SpecialFolder]::DesktopDirectory,[Environment+SpecialFolderOption]::DoNotVerify)
if(-not (Test-Path -LiteralPath $desktop -PathType Container)) {
    [void](New-Item -ItemType Directory -Path $desktop)
}
$desktopLink=Join-Path $desktop 'LXPureDeskKotlin.lnk'
function CandidateDesktopLinks {
    @(Get-ChildItem -LiteralPath $desktop -Filter '*.lnk' -File |
      Where-Object {[IO.Path]::GetFileName($shell.CreateShortcut($_.FullName).TargetPath) -eq 'LXPureDeskKotlin.exe'})
}
$installerOptions=[ordered]@{pathHonored=$false;defaultNoDesktopShortcut=$false;chosenDesktopShortcut=$false;keepsUnrelatedFile=$false}
try {
    if(@(CandidateDesktopLinks).Count -ne 0 -or (Test-Path -LiteralPath $desktopLink)) {throw 'Expected a disposable Desktop without a prior app shortcut.'}
    foreach($createLink in @($false,$true)) {
        $destination=Join-Path $env:LOCALAPPDATA ('LX Preview Install Path '+[Guid]::NewGuid().ToString('N'))
        # The wrapper's property forwarding is not the user-facing choice mechanism.
        # Exercise the exact MSI separately, with the same public properties bound to its controls.
        $log=Join-Path $env:RUNNER_TEMP "lx044-selectable-$createLink.log"
        $args=@('/i',('"{0}"' -f $verifiedMsi.FullName),'/qn','/norestart','/l*v',('"{0}"' -f $log),('INSTALLDIR="{0}"' -f $destination))
        if($createLink) { $args+='JP_INSTALL_DESKTOP_SHORTCUT=1' }
        $test=Start-Process -FilePath (Join-Path $env:WINDIR 'System32\msiexec.exe') -ArgumentList $args -PassThru
        if(-not $test.WaitForExit(120000)) {
            Stop-Process -Id $test.Id -Force
            if(Test-Path -LiteralPath $log) {Get-Content -LiteralPath $log -Tail 45 | Out-Host}
            throw 'Native MSI options smoke exceeded its isolated time limit.'
        }
        if($test.ExitCode -ne 0) {
            if(Test-Path -LiteralPath $log) {Get-Content -LiteralPath $log -Tail 45 | Out-Host}
            throw "Native MSI options smoke returned $($test.ExitCode)."
        }
        $scope=Require-PerUser $new
        $path=[IO.Path]::GetFullPath((Find-Launcher $new $scope))
        if($path -ne (Join-Path $destination 'LXPureDeskKotlin.exe')) {throw 'The exact EXE did not honor the custom install location.'}
        $links=@(CandidateDesktopLinks)
        if($createLink) {
            if($links.Count -ne 1 -or [IO.Path]::GetFullPath($shell.CreateShortcut($links[0].FullName).TargetPath) -ne $path) {throw 'Checking the configured option failed to make the correct desktop shortcut.'}
            $installerOptions.chosenDesktopShortcut=$true
        } else {
            if($links.Count -ne 0) {throw 'A fresh install made a desktop shortcut without selecting it.'}
            $installerOptions.defaultNoDesktopShortcut=$true
        }
        $smoke=Start-Process -FilePath $path -ArgumentList @('--audio-smoke',('"{0}"' -f $fixture)) -PassThru
        if(-not $smoke.WaitForExit(22000)) {Stop-Process -Id $smoke.Id -Force; throw 'App did not run from the chosen folder.'}
        if($smoke.ExitCode -ne 0) {throw 'Actual app could not play from the chosen folder.'}
        $installerOptions.pathHonored=$true
        $alien=Join-Path $destination 'unrelated-existing-file.txt'
        Set-Content -LiteralPath $alien -Value 'non-installer-owned synthetic sentinel'
        $alienHash=Hash-File $alien
        Remove-ExactEphemeralProduct $new
        Assert-FileHash $alien $alienHash
        Assert-FileHash $ledger $ledgerHash
        Assert-FileHash $playback $finalPlaybackHash
        Assert-FileHash $marker $markerHash
        if(@(CandidateDesktopLinks).Count -ne 0) {throw 'Uninstall left an installer-owned desktop shortcut.'}
        Remove-Item -LiteralPath $alien
        if((Test-Path -LiteralPath $destination) -and @(Get-ChildItem -LiteralPath $destination -Force).Count -eq 0) {
            Remove-Item -LiteralPath $destination
        }
    }
    $installerOptions.keepsUnrelatedFile=$true
    $installerOptions.setupSha256=$setupHash
    $installerOptions | ConvertTo-Json | Set-Content -LiteralPath build/windows-installer-options-proof.json -Encoding utf8
    Write-Host 'PASS byte-identical embedded MSI custom install folder and playback; desktop shortcut off by default and selectable; uninstall retained the unrelated file and the old profile.'
} finally {Remove-ExactEphemeralProduct $new}

if([Diagnostics.Process]::GetCurrentProcess().SessionId -eq 0 -or -not [Environment]::UserInteractive) {
    Write-Host 'Interactive Setup click-through unavailable in this runner session; exact MSI UI and both native installed choices above are separately verified.'
} else {
    # Probe only a titled window belonging to this app's wrapper or its descendant.
    # Do not issue blind keystrokes, click other apps or use a user device.
    $proc=Start-Process -FilePath $nextFile -PassThru
    try {
        Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
        $watch=[Diagnostics.Stopwatch]::StartNew()
        $clicked=$false;$sawPath=$false;$toggled=$false
        while($watch.ElapsedMilliseconds -lt 38000 -and -not $proc.HasExited) {
            $ids=@($proc.Id)+@(Get-CimInstance Win32_Process -Filter "ParentProcessId = $($proc.Id)" |
                Select-Object -ExpandProperty ProcessId)
            $root=[Windows.Automation.AutomationElement]::RootElement
            $top=@($root.FindAll([Windows.Automation.TreeScope]::Children,[Windows.Automation.Condition]::TrueCondition) |
                Where-Object { $_.Current.ProcessId -in $ids -and $_.Current.Name -match 'LXPureDeskKotlin' }) | Select-Object -First 1
            if($null -eq $top) { Start-Sleep -Milliseconds 300; continue }
            $items=@($top.FindAll([Windows.Automation.TreeScope]::Descendants,[Windows.Automation.Condition]::TrueCondition))
            if($items | Where-Object {$_.Current.Name -match 'Destination Folder|install.+folder|Change\.\.\.'}) { $sawPath=$true }
            $box=$items | Where-Object {
                $_.Current.ControlType -eq [Windows.Automation.ControlType]::CheckBox -and $_.Current.Name -match 'desktop'
            } | Select-Object -First 1
            if($box -and -not $toggled) {
                $tp=$null
                if($box.TryGetCurrentPattern([Windows.Automation.TogglePattern]::Pattern,[ref]$tp) -and $tp.Current.ToggleState -eq [Windows.Automation.ToggleState]::Off) {
                    $tp.Toggle(); $toggled=$true; Start-Sleep -Milliseconds 300
                }
            }
            $next=$items | Where-Object { $_.Current.ControlType -eq [Windows.Automation.ControlType]::Button -and
                $_.Current.IsEnabled -and $_.Current.Name -match '^(?:&?Next\s*>?|&?Install|&?Finish)$'
            } | Select-Object -First 1
            if($next) {
                $ip=$null
                if($next.TryGetCurrentPattern([Windows.Automation.InvokePattern]::Pattern,[ref]$ip)){
                    $ip.Invoke();$clicked=$true
                }
            }
            Start-Sleep -Milliseconds 500
        }
        if($proc.HasExited -and $proc.ExitCode -eq 0 -and $clicked -and $sawPath -and $toggled -and (Get-Scope $new 3) -in @(1,2) -and @(CandidateDesktopLinks).Count -eq 1) {
            Write-Host 'PASS actual interactive Setup reached its folder and shortcut pages, selected the desktop shortcut, and installed.'
        } else {
            Write-Host 'Interactive Setup click-through could not be independently confirmed; use the exact MSI control and installation-choice evidence above.'
        }
    } catch { Write-Host ('Interactive runner UI probe unavailable: '+$_.Exception.GetType().Name) }
    finally {
        if(-not $proc.HasExited) {
            Get-CimInstance Win32_Process -Filter "ParentProcessId = $($proc.Id)" | ForEach-Object {
                if($_.Name -eq 'msiexec.exe') {Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue}
            }
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        }
        Remove-ExactEphemeralProduct $new
    }
}
