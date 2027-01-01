#ifndef MyAppVersion
  #define MyAppVersion "2.15.26"
#endif

[Setup]
AppId={{B4E7C1F2-9A34-4D8E-8C21-7D5F9A2B1E04}
AppName=TalqaPhone
AppVersion={#MyAppVersion}
AppVerName=TalqaPhone {#MyAppVersion}
AppPublisher=TalqaPhone
AppPublisherURL=https://hmaki1993.github.io/TalqaPhone/
AppSupportURL=https://hmaki1993.github.io/TalqaPhone/
AppUpdatesURL=https://hmaki1993.github.io/TalqaPhone/
DefaultDirName={localappdata}\TalqaPhone
DisableDirPage=no
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
CloseApplications=yes
RestartApplications=no
SetupIconFile=TalqaPhone_v2.ico
UninstallDisplayIcon={app}\TalqaPhone_v2.ico
UninstallDisplayName=TalqaPhone
OutputDir=..
OutputBaseFilename=TalqaPhone_Setup
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Additional shortcuts:"
Name: "autostart"; Description: "Start TalqaPhone automatically with Windows"; GroupDescription: "Startup:"

[Files]
Source: "TalqaPhone.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "clip_img.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "pc_remote_agent.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "wpd_usb.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "mtp_bridge.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "wasapi_capture.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "Microsoft.Web.WebView2.Core.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "Microsoft.Web.WebView2.WinForms.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "WebView2Loader.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "server.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "connection_manager.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "remote_tunnel.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "ui.html"; DestDir: "{app}"; Flags: ignoreversion
Source: "version.json"; DestDir: "{app}"; Flags: ignoreversion
Source: "qrcode.min.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "pdf.min.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "pdf.worker.min.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "pdf-lib.min.js"; DestDir: "{app}"; Flags: ignoreversion
Source: "TalqaPhone.apk"; DestDir: "{app}"; Flags: ignoreversion
Source: "TalqaClip.apk"; DestDir: "{app}"; Flags: ignoreversion
Source: "TalqaPhone.ico"; DestDir: "{app}"; Flags: ignoreversion
Source: "TalqaPhone_v2.ico"; DestDir: "{app}"; Flags: ignoreversion
Source: "logo_talqaphone.png"; DestDir: "{app}"; Flags: ignoreversion
Source: "logo_talqaphone_light.png"; DestDir: "{app}"; Flags: ignoreversion
Source: "Run_TalqaPhone_Admin.bat"; DestDir: "{app}"; Flags: ignoreversion
Source: "launch_scrcpy.vbs"; DestDir: "{app}"; Flags: ignoreversion
Source: "start_bg.vbs"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\TalqaPhone_Release\bin\*"; DestDir: "{app}\bin"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\TalqaPhone"; Filename: "{app}\TalqaPhone.exe"
Name: "{autoprograms}\Uninstall TalqaPhone"; Filename: "{uninstallexe}"
Name: "{autodesktop}\TalqaPhone"; Filename: "{app}\TalqaPhone.exe"; Tasks: desktopicon

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "TalqaPhone"; ValueData: """{app}\TalqaPhone.exe"" --background"; Flags: uninsdeletevalue; Tasks: autostart

[Run]
Filename: "{app}\TalqaPhone.exe"; Description: "Launch TalqaPhone"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
Type: files; Name: "{app}\companion.json"
Type: files; Name: "{app}\ip.txt"
Type: files; Name: "{app}\clip_history.json"
Type: files; Name: "{app}\archive_prefs.json"
Type: files; Name: "{app}\autobackup_prefs.json"

[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  Result := '';
  Exec('taskkill.exe', '/F /IM TalqaPhone.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM clip_img.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM pc_remote_agent.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM wpd_usb.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM mtp_bridge.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM wasapi_capture.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM cloudflared.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM adb.exe /T', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(400);
end;
