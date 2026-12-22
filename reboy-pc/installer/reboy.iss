; Installateur Windows (Inno Setup), sans droits administrateur.
[Setup]
AppId={{6E0C7B0E-5B0B-4B57-9C1C-5D0B9F6E52A1}
AppName=ReBoy
AppVersion={#Version}
AppPublisher=ReBoy
DefaultDirName={localappdata}\Programs\ReBoy
DisableProgramGroupPage=yes
DisableDirPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
SetupIconFile=..\assets\reboy.ico
UninstallDisplayIcon={app}\reboy.exe
OutputDir=..\dist
OutputBaseFilename=ReBoyPC-Installer
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"

[Files]
Source: "..\dist\ReBoy\*"; DestDir: "{app}"; Flags: recursesubdirs ignoreversion

[Icons]
Name: "{autoprograms}\ReBoy"; Filename: "{app}\reboy.exe"
Name: "{autodesktop}\ReBoy"; Filename: "{app}\reboy.exe"

[Run]
Filename: "{app}\reboy.exe"; Description: "Lancer ReBoy"; Flags: nowait postinstall skipifsilent
