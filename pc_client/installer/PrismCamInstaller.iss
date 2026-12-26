; PrismCam Studio v3.3 — Production Windows Installer (Inno Setup 6)
; Zero portable mode. Silent DirectShow driver registration (x64 + x86).
; NTFS rename + MoveFileExW delay-delete prevents Error Code 5 on locked DLL upgrades.
; Nuclear zero-leftover uninstaller (passes Windows Uninstall & Revo Advanced Scan).

#define MyAppName "PrismCam"
#define MyAppVersion "3.3"
#define MyAppPublisher "PrismCam"
#define MyAppExeName "PrismCam-Client.exe"
#define DriverClsid "{7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}"
#define VideoCatClsid "{860BB310-5D01-11D0-BD3B-00A0C911CE86}"

[Setup]
AppId={{B4E7F192-6C3D-4A89-9E51-3D8B2A4F7C01}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
OutputDir=..\..\installer_out
OutputBaseFilename=PrismCam-Setup
SetupIconFile=..\assets\prismcam_icon.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
UninstallDisplayName={#MyAppName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=force
RestartApplications=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: checkedonce

[Files]
; PyInstaller --onedir application bundle
Source: "..\..\dist\PrismCam-Client\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
; Bundled read-only assets (SVG icons + synced app icon)
Source: "..\assets\*"; DestDir: "{app}\assets"; Flags: ignoreversion recursesubdirs createallsubdirs
; Bundled Google Platform Tools ADB for wired USB 4K60
Source: "..\adb_bin\*"; DestDir: "{app}\adb_bin"; Flags: ignoreversion recursesubdirs createallsubdirs
; DirectShow Virtual Camera Drivers (restartreplace + NTFS rename swap prevents Error Code 5)
Source: "..\..\build_driver_x64\Release\PrismCamDriver_x64.dll"; DestDir: "{app}"; Flags: ignoreversion restartreplace uninsrestartdelete
Source: "..\..\build_driver_x86\Release\PrismCamDriver_x86.dll"; DestDir: "{app}"; Flags: ignoreversion restartreplace uninsrestartdelete

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\assets\prismcam_icon.ico"
Name: "{group}\Uninstall {#MyAppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\assets\prismcam_icon.ico"; Tasks: desktopicon

[Run]
; Silent automatic registration of BOTH 64-bit and 32-bit DirectShow drivers
Filename: "{sys}\regsvr32.exe"; Parameters: "/s ""{app}\PrismCamDriver_x64.dll"""; Flags: runhidden waituntilterminated
Filename: "{syswow64}\regsvr32.exe"; Parameters: "/s ""{app}\PrismCamDriver_x86.dll"""; Flags: runhidden waituntilterminated
; Optional Finish-page Launch
Filename: "{app}\{#MyAppExeName}"; Description: "Launch {#MyAppName}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
; Silent automatic unregistration of BOTH drivers before file/registry scrub
Filename: "{sys}\regsvr32.exe"; Parameters: "/u /s ""{app}\PrismCamDriver_x64.dll"""; Flags: runhidden waituntilterminated; RunOnceId: "UnregPrismCamX64"
Filename: "{syswow64}\regsvr32.exe"; Parameters: "/u /s ""{app}\PrismCamDriver_x86.dll"""; Flags: runhidden waituntilterminated; RunOnceId: "UnregPrismCamX86"

[UninstallDelete]
; Nuclear zero-leftover cleanup across all standard & VirtualStore paths
Type: filesandordirs; Name: "{app}"
Type: filesandordirs; Name: "{localappdata}\PrismCam"
Type: filesandordirs; Name: "{userappdata}\PrismCam"
Type: filesandordirs; Name: "{commonappdata}\PrismCam"
Type: filesandordirs; Name: "{localappdata}\VirtualStore\Program Files\PrismCam"
Type: filesandordirs; Name: "{localappdata}\VirtualStore\Program Files (x86)\PrismCam"
Type: filesandordirs; Name: "{tmp}\PrismCam*"
Type: filesandordirs; Name: "{group}"
Type: files; Name: "{autodesktop}\PrismCam.lnk"

[Code]
const
  MOVEFILE_DELAY_UNTIL_REBOOT = $00000004;

function MoveFileExW(lpExistingFileName: String; lpNewFileName: Integer; dwFlags: DWORD): BOOL;
  external 'MoveFileExW@kernel32.dll stdcall';

procedure KillProcessByName(ExeName: String);
var
  ResultCode: Integer;
begin
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/F /T /IM "' + ExeName + '"', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
end;

function IsDllLocked(DllPath: String): Boolean;
var
  Stream: TFileStream;
begin
  Result := False;
  if not FileExists(DllPath) then Exit;
  try
    Stream := TFileStream.Create(DllPath, fmOpenReadWrite or fmShareExclusive);
    Stream.Free;
  except
    Result := True;
  end;
end;

procedure RetireLockedDll(DllPath: String);
var
  BackupPath: String;
begin
  if not FileExists(DllPath) then Exit;
  if not IsDllLocked(DllPath) then Exit;
  // NTFS allows renaming an in-use DLL so fresh DLL writes cleanly with ZERO Error Code 5!
  BackupPath := DllPath + '.old.' + IntToStr(Random(999999)) + '.tmp';
  if RenameFile(DllPath, BackupPath) then
    MoveFileExW(BackupPath, 0, MOVEFILE_DELAY_UNTIL_REBOOT);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  KillProcessByName('PrismCam-Client.exe');
  KillProcessByName('adb.exe');
  RetireLockedDll(ExpandConstant('{app}\PrismCamDriver_x64.dll'));
  RetireLockedDll(ExpandConstant('{app}\PrismCamDriver_x86.dll'));
  Result := '';
end;

function InitializeUninstall(): Boolean;
var
  X64Path, X86Path: String;
  Answer: Integer;
begin
  KillProcessByName('PrismCam-Client.exe');
  KillProcessByName('adb.exe');

  X64Path := ExpandConstant('{app}\PrismCamDriver_x64.dll');
  X86Path := ExpandConstant('{app}\PrismCamDriver_x86.dll');

  while IsDllLocked(X64Path) or IsDllLocked(X86Path) do
  begin
    Answer := MsgBox(
      'PrismCam Video driver DLL is currently in use by another app (such as OBS Studio, Zoom, Discord, Chrome, Brave, or Edge).' + #13#10 + #13#10 +
      'Please close those apps and click Retry so PrismCam can uninstall cleanly with zero leftovers.',
      mbError, MB_RETRYCANCEL
    );
    if Answer = IDCANCEL then
    begin
      Result := False;
      Exit;
    end;
  end;
  Result := True;
end;

procedure PurgeRegistryView(RootKey: Integer);
begin
  RegDeleteKeyIncludingSubkeys(RootKey, 'Software\PrismCam');
  RegDeleteKeyIncludingSubkeys(RootKey, 'Software\WOW6432Node\PrismCam');
  RegDeleteKeyIncludingSubkeys(RootKey, 'Software\Classes\CLSID\{#DriverClsid}');
  RegDeleteKeyIncludingSubkeys(RootKey, 'Software\Classes\WOW6432Node\CLSID\{#DriverClsid}');
  RegDeleteKeyIncludingSubkeys(RootKey, 'Software\Classes\CLSID\{#VideoCatClsid}\Instance\{#DriverClsid}');
  RegDeleteKeyIncludingSubkeys(RootKey, 'Software\Classes\WOW6432Node\CLSID\{#VideoCatClsid}\Instance\{#DriverClsid}');
  RegDeleteKeyIncludingSubkeys(RootKey, 'CLSID\{#DriverClsid}');
  RegDeleteKeyIncludingSubkeys(RootKey, 'CLSID\{#VideoCatClsid}\Instance\{#DriverClsid}');
  RegDeleteValue(RootKey, 'Software\Microsoft\Windows\CurrentVersion\Run', 'PrismCam');
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usPostUninstall then
  begin
    // Deep scrub across BOTH 64-bit and 32-bit registry views
    PurgeRegistryView(HKLM64);
    PurgeRegistryView(HKLM32);
    PurgeRegistryView(HKCU64);
    PurgeRegistryView(HKCU32);
    PurgeRegistryView(HKCR64);
    PurgeRegistryView(HKCR32);

    // Ensure data/install folders are completely removed
    DelTree(ExpandConstant('{localappdata}\PrismCam'), True, True, True);
    DelTree(ExpandConstant('{userappdata}\PrismCam'), True, True, True);
    DelTree(ExpandConstant('{commonappdata}\PrismCam'), True, True, True);
    DelTree(ExpandConstant('{localappdata}\VirtualStore\Program Files\PrismCam'), True, True, True);
    DelTree(ExpandConstant('{app}'), True, True, True);
  end;
end;
