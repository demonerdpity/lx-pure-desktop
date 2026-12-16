param(
    [Parameter(Mandatory=$true)][string]$Previous,
    [Parameter(Mandatory=$true)][string]$Next
)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
    throw 'Migration proof is restricted to disposable GitHub-hosted Windows machines.'
}
$previousFile=(Resolve-Path -LiteralPath $Previous).Path
$nextFile=(Resolve-Path -LiteralPath $Next).Path
if([IO.Path]::GetFileName($previousFile) -ne 'LXPureDeskCompose-0.3.5.exe' -or
   [IO.Path]::GetFileName($nextFile) -ne 'LXPureDeskKotlin-0.3.6.exe') {
    throw 'Unexpected legacy or new installer name.'
}
if((Get-FileHash -LiteralPath $previousFile -Algorithm SHA256).Hash -ne 'de911302a610582fb6d26df3768a6f25f6f211abca07f33b759a3a19b7900af3') {
    throw 'Unexpected legacy installer bytes.'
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
function Run-Setup([string]$binary) {
    $log=Join-Path $env:RUNNER_TEMP ([IO.Path]::GetFileName($binary)+'.upgrade-test.log')
    $p=Start-Process -FilePath $binary -ArgumentList @('/quiet','/norestart','/l*v',('"{0}"' -f $log)) -PassThru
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

$old=[LxTestWindowsInstaller]::SetupProductCode($previousFile)
$new=[LxTestWindowsInstaller]::SetupProductCode($nextFile)
if(-not $old -or -not $new -or $old -eq $new) { throw 'Ambiguous installer product identities.' }
if((Get-Scope $old 3) -ne 0 -or (Get-Scope $old 4) -ne 0 -or
   (Get-Scope $new 3) -ne 0 -or (Get-Scope $new 4) -ne 0) {
    throw 'The disposable test is not starting with a clean system.'
}
$legacy=Join-Path $env:LOCALAPPDATA 'LXPureDeskCompose\sync\playlists.v1.json'
$data=Join-Path $env:LOCALAPPDATA 'LXPureDeskData'
$newProfile=Join-Path $data 'compose-v1\sync\playlists.v1.json'
if(Test-Path $legacy -ErrorAction SilentlyContinue) { throw 'Unexpected legacy profile.' }
if(Test-Path $data -ErrorAction SilentlyContinue) { throw 'Unexpected previous new-profile data.' }

function Require-FileHash($file,$expected) {
    if(-not (Test-Path -LiteralPath $file -PathType Leaf) -or
       (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $expected) {
        throw 'A synthetic user profile payload is absent or changed.'
    }
}
function Run-Packaged-ProfilePath([string]$app) {
    $env:LX_CI_SYNTHETIC='1'
    $p=Start-Process -FilePath $app -ArgumentList '--ci-migrated-profile-smoke' -PassThru
    if(-not $p.WaitForExit(45000)) {
        Stop-Process -Id $p.Id -Force
        throw 'The packaged migration path did not finish.'
    }
    if($p.ExitCode -ne 0) { throw "Packaged profile smoke returned $($p.ExitCode)." }
}
try {
    Run-Setup $previousFile
    $oldScope=Require-PerUser $old
    if([LxTestWindowsInstaller]::Value($old,$oldScope,'VersionString') -ne '0.3.5') {
        throw 'The expected previous version did not install.'
    }
    [void](New-Item -Path (Split-Path -Parent $legacy) -ItemType Directory -Force)
    $fixture=@{snapshot=@{ defaultList=@();loveList=@();userList=@(
        @{id='lx_ci_migrated_synthetic';name='LX_SYNTHETIC_MIGRATION';list=@()}
    )}}
    [IO.File]::WriteAllText($legacy,($fixture|ConvertTo-Json -Compress -Depth 10))
    $expected=(Get-FileHash -LiteralPath $legacy -Algorithm SHA256).Hash

    Run-Setup $nextFile
    $newScope=Require-PerUser $new
    [void](Require-PerUser $old)
    if([LxTestWindowsInstaller]::Value($new,$newScope,'VersionString') -ne '0.3.6') {
        throw 'The expected new version did not install.'
    }
    Require-FileHash $legacy $expected
    Write-Output 'PASS both exact installations coexist and the old library remains byte-for-byte intact'

    $location=[LxTestWindowsInstaller]::Value($new,$newScope,'InstallLocation')
    $options=@(Join-Path $env:LOCALAPPDATA 'LXPureDeskKotlin\LXPureDeskKotlin.exe')
    $options+=Join-Path $env:LOCALAPPDATA 'Programs\LXPureDeskKotlin\LXPureDeskKotlin.exe'
    if($location) { $options+=Join-Path $location 'LXPureDeskKotlin.exe' }
    $launcher=$options|Where-Object { Test-Path -LiteralPath $_ -PathType Leaf }|Select-Object -First 1
    if(-not $launcher) {throw 'The new per-user launcher is missing.'}

    Run-Packaged-ProfilePath $launcher
    Require-FileHash $legacy $expected
    Require-FileHash $newProfile $expected
    Write-Output 'PASS real installed 0.3.6 app copied and opened the old library in its separate data folder'

    Remove-ExactEphemeralProduct $old
    Require-FileHash $newProfile $expected
    Run-Packaged-ProfilePath $launcher
    Write-Output 'PASS the new app still opens the copied library after uninstalling the old app'

    $programs=[Environment]::GetFolderPath([Environment+SpecialFolder]::Programs)
    $group=Join-Path $programs 'LX Pure Desk'
    $links=@(Get-ChildItem -LiteralPath $group -Filter '*.lnk' -ErrorAction SilentlyContinue)
    if($links.Count -lt 1) { throw 'The installed app is missing from the current-user Start menu.' }
    $shell=New-Object -ComObject WScript.Shell
    $suitable=@($links|Where-Object {
        $shortcut=$shell.CreateShortcut($_.FullName).TargetPath
        $shortcut -and [IO.Path]::GetFullPath($shortcut) -eq [IO.Path]::GetFullPath($launcher)
    })
    if($suitable.Count -ne 1) { throw 'The Start menu shortcut does not uniquely identify the correct launcher.' }
    Write-Output 'PASS current-user Start menu opens the correct installed launcher'

    Remove-ExactEphemeralProduct $new
    Require-FileHash $newProfile $expected
    Write-Output 'PASS uninstalling the new installer no longer removes its separate user data'
} finally {
    Remove-Item Env:LX_CI_SYNTHETIC -ErrorAction SilentlyContinue
    Remove-ExactEphemeralProduct $new
    Remove-ExactEphemeralProduct $old
}
