; Windows installer of NOX (Inno Setup 6 or later). Build it with installer\build-installer.ps1, which first
; publishes publish\NOX\NOX.exe; the version is read from NOX.exe. Output: installer\Output\NOX-Setup-<version>.exe
#define MyAppName "NOX"
#define MyAppVersion GetStringFileInfo(AddBackslash(SourcePath) + "..\publish\NOX\NOX.exe", "ProductVersion")
#define MyAppPublisher "NoxProject"
#define MyAppExeName "NOX.exe"
#define MyIconSource "..\src\Client.Windows\Assets\NoxWindows.ico"
#define MyShortcutIcon "NOX-Logo-" + MyAppVersion + ".ico"

[Setup]
AppId={{6F7F3A42-A84F-48A3-9A47-4A21E6D7C5D1}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
VersionInfoVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={localappdata}\Programs\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
OutputDir=Output
OutputBaseFilename=NOX-Setup-{#MyAppVersion}
SetupIconFile={#MyIconSource}
UninstallDisplayIcon={app}\{#MyAppExeName}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
PrivilegesRequired=lowest
; NOX 4.0 can stay running in the notification area: setup closes it through the Restart Manager
; (NOX quits when asked, see App.OnSessionEnding) before replacing NOX.exe, without asking the user.
CloseApplications=force
RestartApplications=no

[Languages]
Name: "italian"; MessagesFile: "compiler:Languages\Italian.isl"

[Tasks]
Name: "desktopicon"; Description: "Crea un collegamento sul desktop"; GroupDescription: "Collegamenti:"; Flags: unchecked

[Files]
Source: "..\publish\NOX\{#MyAppExeName}"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#MyIconSource}"; DestDir: "{app}"; DestName: "{#MyShortcutIcon}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\{#MyShortcutIcon}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\{#MyShortcutIcon}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "Avvia {#MyAppName}"; Flags: nowait postinstall skipifsilent
