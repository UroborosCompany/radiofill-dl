; Установщик RadioFill DL (Inno Setup 6.3+ / 7). Собирается scripts\build.py:
;   ISCC /DAppVersion=1.0.0 /DSourceDir="...\dist\RadioFill DL" /DOutputDir="...\release" installer\radiofill_dl.iss
;
; Ставится для текущего пользователя (без прав администратора) в %LOCALAPPDATA%\Programs\RadioFill DL.
; Внутри — всё нужное для работы: Python, Qt, libmpv, Deno, FFmpeg, yt-dlp, ytmusicapi, numpy, PyAV.
; Данные пользователя (%APPDATA%\RadioFillDL) при удалении остаются, если не согласиться их удалить.

#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
#ifndef RootDir
  #define RootDir ".."
#endif
#ifndef SourceDir
  #define SourceDir RootDir + "\dist\RadioFill DL"
#endif
#ifndef OutputDir
  #define OutputDir RootDir + "\release"
#endif

#define AppName "RadioFill DL"
#define AppExe "RadioFill DL.exe"
; тот же ID, что WIN_APP_ID в app/__init__.py — иначе значок на панели задач «раздвоится»
#define AppUserModelID "RadioFill.RadioFillDL.2"
; то же имя, что RUNNING_MUTEX в app/main.py — установщик попросит закрыть запущенную программу
#define AppMutexName "RadioFillDL.Running"

[Setup]
AppId={{6E0B8F3A-1C2D-4B7E-9F45-3D8A2C71B590}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher=RadioFill
VersionInfoVersion={#AppVersion}
VersionInfoProductName={#AppName}
VersionInfoDescription={#AppName} Setup
DefaultDirName={autopf}\{#AppName}
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
DisableWelcomePage=no
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
OutputDir={#OutputDir}
OutputBaseFilename=RadioFill_DL_{#AppVersion}_setup
SetupIconFile={#RootDir}\resources\icon.ico
UninstallDisplayIcon={app}\{#AppExe}
UninstallDisplayName={#AppName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
AppMutex={#AppMutexName}
CloseApplications=yes
RestartApplications=no
ShowLanguageDialog=auto
UsePreviousAppDir=yes
UsePreviousTasks=yes

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "ru"; MessagesFile: "compiler:Languages\Russian.isl"

[CustomMessages]
en.DeleteUserData=Also delete your RadioFill DL data (settings, favorites, playlists, history, YouTube Music sign-in)?%n%nRecordings in the Music folder are not deleted.
ru.DeleteUserData=Удалить также ваши данные RadioFill DL (настройки, избранное, плейлисты, историю, вход в YouTube Music)?%n%nЗаписи эфира в папке «Музыка» не удаляются.
en.UninstallEntry=Uninstall {#AppName}
ru.UninstallEntry=Удалить {#AppName}

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[InstallDelete]
; при обновлении — убрать файлы прошлой версии (иначе старые библиотеки смешаются с новыми)
Type: filesandordirs; Name: "{app}\_internal"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{#RootDir}\docs\ИНСТРУКЦИЯ.txt"; DestDir: "{app}"; Flags: ignoreversion isreadme skipifsourcedoesntexist

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"; AppUserModelID: "{#AppUserModelID}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"; AppUserModelID: "{#AppUserModelID}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Description: "{cm:LaunchProgram,{#AppName}}"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
; кэш и скачанные обновления yt-dlp / ytmusicapi / Deno — их можно удалять всегда
Type: filesandordirs; Name: "{localappdata}\RadioFillDL\cache"
Type: filesandordirs; Name: "{localappdata}\RadioFillDL\deps"
Type: dirifempty; Name: "{localappdata}\RadioFillDL"
Type: dirifempty; Name: "{app}"

[Code]
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  DataDir: String;
begin
  if CurUninstallStep = usPostUninstall then
  begin
    DataDir := ExpandConstant('{userappdata}\RadioFillDL');
    if DirExists(DataDir) then
      if SuppressibleMsgBox(CustomMessage('DeleteUserData'), mbConfirmation, MB_YESNO or MB_DEFBUTTON2, IDNO) = IDYES then
        DelTree(DataDir, True, True, True);
  end;
end;
