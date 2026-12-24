; Modern Windows 11 Setup script for 轻雪音乐 (LX Pure Desk)
; Built with Inno Setup 6.7+ (WizardStyle=modern dynamic)

#ifndef AppVersion
  #define AppVersion "0.6.10"
#endif

#define AppName "轻雪音乐"
#define AppNameEn "LXPureDesk"
#define AppExeName "LXPureDeskKotlin.exe"
#define AppPublisher "LX Pure Desk"
#define AppURL "https://github.com/demonerdpity/lx-pure-desktop"
#ifndef DistDir
#define DistDir "..\..\build\compose\binaries\main\app\LXPureDeskKotlin"
#endif

[Setup]
AppId={{8F6C42B1-9E3A-4D72-A1C5-6E2F90B84C31}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppPublisher}
AppPublisherURL={#AppURL}
AppSupportURL={#AppURL}
AppUpdatesURL={#AppURL}/releases
DefaultDirName={autopf}\{#AppNameEn}
DefaultGroupName={#AppName}
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=..\..\build\compose\binaries\main\exe
OutputBaseFilename=LXPureDesk-{#AppVersion}-Setup
SetupIconFile=..\..\src\desktopMain\resources\lx\app-icon.ico
UninstallDisplayIcon={app}\{#AppExeName}
UninstallDisplayName={#AppName}
Compression=lzma2/ultra64
SolidCompression=yes
LZMAUseSeparateProcess=yes

; Modern Windows 11 Dark/Light adaptive wizard UI
WizardStyle=modern dynamic
WizardImageFile=wizard-sidebar-light.png
WizardImageFileDynamicDark=wizard-sidebar-dark.png
WizardSmallImageFile=wizard-badge.png
WizardSmallImageFileDynamicDark=wizard-badge.png
WizardImageAlphaFormat=defined

; Streamlined modern flow: Dir + Shortcuts on one clean page -> Install -> Finish
DisableWelcomePage=yes
DisableProgramGroupPage=yes
DisableReadyPage=yes
DisableDirPage=no
ShowLanguageDialog=no
CloseApplications=yes
RestartApplications=no

[Languages]
Name: "chinesesimplified"; MessagesFile: "ChineseSimplified.isl"

[Messages]
chinesesimplified.SelectDirLabel3=选择 {#AppName} 的安装位置，并按需勾选快捷方式。
chinesesimplified.SelectDirBrowseLabel=点击「立即安装」开始安装，或点击「浏览」更改目标文件夹。
chinesesimplified.ButtonNext=立即安装
chinesesimplified.FinishedHeadingLabel={#AppName} 安装完成
chinesesimplified.FinishedLabelNoIcons={#AppName} {#AppVersion} 已就绪，现在即可畅听音乐。
chinesesimplified.FinishedLabel={#AppName} {#AppVersion} 已安装到你的电脑。

[Files]
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExeName}"; IconFilename: "{app}\{#AppExeName}"; Check: CreateDesktopShortcut
Name: "{autoprograms}\{#AppName}\{#AppName}"; Filename: "{app}\{#AppExeName}"; IconFilename: "{app}\{#AppExeName}"; Check: CreateStartMenuShortcut
Name: "{autoprograms}\{#AppName}\卸载 {#AppName}"; Filename: "{uninstallexe}"; Check: CreateStartMenuShortcut

[Run]
Filename: "{app}\{#AppExeName}"; Description: "立即启动 {#AppName}"; Flags: nowait postinstall skipifsilent

[Code]
var
  DesktopCheck: TNewCheckBox;
  StartMenuCheck: TNewCheckBox;

procedure InitializeWizard();
var
  BaseTop: Integer;
begin
  BaseTop := WizardForm.DirEdit.Top + WizardForm.DirEdit.Height + ScaleY(24);

  DesktopCheck := TNewCheckBox.Create(WizardForm.SelectDirPage);
  DesktopCheck.Parent := WizardForm.SelectDirPage;
  DesktopCheck.Left := WizardForm.DirEdit.Left;
  DesktopCheck.Top := BaseTop;
  DesktopCheck.Width := WizardForm.DirEdit.Width;
  DesktopCheck.Height := ScaleY(22);
  DesktopCheck.Caption := '创建桌面快捷方式';
  DesktopCheck.Checked := True;

  StartMenuCheck := TNewCheckBox.Create(WizardForm.SelectDirPage);
  StartMenuCheck.Parent := WizardForm.SelectDirPage;
  StartMenuCheck.Left := WizardForm.DirEdit.Left;
  StartMenuCheck.Top := DesktopCheck.Top + DesktopCheck.Height + ScaleY(10);
  StartMenuCheck.Width := WizardForm.DirEdit.Width;
  StartMenuCheck.Height := ScaleY(22);
  StartMenuCheck.Caption := '创建开始菜单快捷方式';
  StartMenuCheck.Checked := True;
end;

function CreateDesktopShortcut(): Boolean;
begin
  Result := DesktopCheck.Checked;
end;

function CreateStartMenuShortcut(): Boolean;
begin
  Result := StartMenuCheck.Checked;
end;
