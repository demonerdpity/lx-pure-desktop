$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
    throw 'This install/uninstall smoke may only run in an isolated GitHub-hosted Windows job.'
}
$root=Split-Path -Parent $PSScriptRoot
Set-Location $root
$display='LXPureDeskCompose'
$registryPaths=@(
    'HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*',
    'HKCU:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*',
    'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*',
    'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*'
)
if(@($registryPaths | ForEach-Object {Get-ItemProperty $_ -ErrorAction SilentlyContinue} |
    Where-Object {$_.DisplayName -eq $display}).Count) { throw 'Setup test requires a fresh hosted Windows job.' }

# Query Windows Installer by the exact GUID written by this setup. ARP/registry presentation is optional.
# https://learn.microsoft.com/en-us/windows/win32/api/msi/nf-msi-msienumproductsexw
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
function Get-InstallContext([string]$code,[uint32]$scope) {
    return [LxTestWindowsInstaller]::Scope($code,$scope)
}
function Read-MsiValue([string]$code,[uint32]$scope,[string]$key) {
    return [LxTestWindowsInstaller]::Value($code,$scope,$key)
}
function Find-ProductCode([string]$installLog,[string]$appName) {
    if(-not (Test-Path $installLog -PathType Leaf)) {return $null}
    $content=Get-Content $installLog -Raw
    $expected=[regex]::Escape($appName)
    if($content -notmatch ('(?im)^Property\([SC]\): ProductName\s*=\s*{0}\s*$' -f $expected)) {return $null}
    $codes=@([regex]::Matches($content,'(?im)^Property\([SC]\): ProductCode\s*=\s*(\{[0-9A-F\-]{36}\})\s*$') |
        ForEach-Object {$_.Groups[1].Value.ToUpperInvariant()} | Select-Object -Unique)
    if($codes.Count -eq 1) {return $codes[0]}
    return $null
}

$setups=@(Get-ChildItem build/compose/binaries/main/exe/LXPureDeskCompose-*.exe)
if($setups.Count -ne 1) {throw 'Exactly one sealed installer is required.'}
$setup=$setups[0]
Write-Output ('Installer Authenticode: {0}' -f (Get-AuthenticodeSignature $setup.FullName).Status)
$log=Join-Path $root 'build\windows-setup-install.log'
$productCode=[LxTestWindowsInstaller]::SetupProductCode($setup.FullName)
if($productCode -and ((Get-InstallContext $productCode 3) -ne 0 -or (Get-InstallContext $productCode 4) -ne 0)) {
    throw 'The exact product was already registered before the clean hosted test'
}
$run=Start-Process -FilePath $setup.FullName -ArgumentList @('/quiet','/norestart','/l*v',('"{0}"' -f $log)) -PassThru
$localBase=[IO.Path]::GetFullPath($env:LOCALAPPDATA).TrimEnd('\')+'\'
try {
    if(-not $run.WaitForExit(90000)) {
        Stop-Process -Id $run.Id -Force
        throw 'Timed out waiting for the per-user installer'
    }
    if($run.ExitCode -ne 0) { throw "Setup returned $($run.ExitCode)" }
    if(-not $productCode) { $productCode=Find-ProductCode $log $display }
    if(-not $productCode) {throw 'Neither the setup resources nor the MSI log identified the exact product GUID'}
    $user=Get-InstallContext $productCode 3
    $machine=Get-InstallContext $productCode 4
    Write-Output "MSI installed contexts: currentUser=$user machine=$machine"
    if($user -notin @(1,2) -or $machine -ne 0) {throw 'The exact MSI product was not installed solely for the current user'}
    $options=@()
    $location=Read-MsiValue $productCode $user 'InstallLocation'
    if($location) { $options+=Join-Path $location 'LXPureDeskCompose.exe' }
    if(Test-Path $log -PathType Leaf) {
        $listed=[regex]::Match((Get-Content $log -Raw),'(?im)^Property\(S\): INSTALLDIR\s*=([^\r\n]+)')
        if($listed.Success) { $options+=Join-Path $listed.Groups[1].Value.Trim() 'LXPureDeskCompose.exe' }
    }
    $options+=Join-Path $env:LOCALAPPDATA 'LXPureDeskCompose\LXPureDeskCompose.exe'
    $options+=Join-Path $env:LOCALAPPDATA 'Programs\LXPureDeskCompose\LXPureDeskCompose.exe'
    $launcher=$options | Where-Object {
        [IO.Path]::GetFullPath($_).StartsWith($localBase,[StringComparison]::OrdinalIgnoreCase) -and (Test-Path $_ -PathType Leaf)
    } | Select-Object -First 1
    if(-not $launcher) {throw 'Per-user launcher was not found in the expected local program directory'}
    $env:LX_BENCH_INSTALLED_EXE=$launcher
    Write-Output 'PASS Setup.exe installed and Windows Installer confirms the current-user-only scope'
    & "$PSScriptRoot/sample-windows-tray.ps1"
    $bench=Get-Content build/windows-memory.json -Raw |ConvertFrom-Json
    if($bench.result -ne 'pass-tray' -or $bench.targetsPassed -ne $true) {throw 'Installed-app lifecycle or resource budget failed'}
} catch {
    if(Test-Path $log -PathType Leaf) {
        Select-String -Path $log -Pattern '^Property\([SC]\): (ProductName|ProductVersion|ALLUSERS|MSIINSTALLPERUSER|ProductState)\s*=' |
            ForEach-Object {$_.Line} | Select-Object -Unique
    }
    throw
} finally {
    Remove-Item Env:LX_BENCH_INSTALLED_EXE -ErrorAction SilentlyContinue
    if($productCode -and (Get-InstallContext $productCode 3) -in @(1,2) -and (Get-InstallContext $productCode 4) -eq 0) {
        $remove=Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/x',$productCode,'/quiet','/norestart') -PassThru
        if(-not $remove.WaitForExit(75000) -or $remove.ExitCode -ne 0) { throw 'Could not remove the ephemeral runner installation' }
        if((Get-InstallContext $productCode 3) -ne 0) {throw 'Unexpected remaining runner registration'}
        Write-Output 'PASS only the ephemeral runner install was unregistered'
    }
}
