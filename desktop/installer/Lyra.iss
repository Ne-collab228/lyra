; Установщик Lyra for Windows (Inno Setup 6.3+, проверялся на 6.7).
; Сборка:  ISCC.exe /DAppVersion=0.1.0 [/DSourceDir=...] [/DOutputDir=...] Lyra.iss
; Результат: Lyra-Setup-<версия>.exe
;
; Тихая установка:     Lyra-Setup-X.exe /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CURRENTUSER /DIR="C:\Папка" [/TASKS=desktopicon]
; Для всех пользователей: /ALLUSERS (нужны права администратора)
; Тихое удаление:      unins000.exe /VERYSILENT /SUPPRESSMSGBOXES [/REMOVEUSERDATA=1]  (без ключа данные пользователя остаются, кроме профиля браузера Lyra)
; Нужна 64-битная Windows 10 версии 2004 (сборка 19041) или новее, в том числе Windows 11; на более старых — понятный отказ.

#ifndef AppVersion
  #define AppVersion "0.1.0"
#endif
#ifndef SourceDir
  ; результат :desktop:createDistributable
  #define SourceDir "..\build\compose\binaries\main\app\Lyra"
#endif
#ifndef OutputDir
  #define OutputDir "..\build\installer"
#endif

#define AppName "Lyra"
#define AppExe "Lyra.exe"
#define AppUserModelId "Lyra.Desktop"

[Setup]
; Не менять: по этому идентификатору установка поверх старой версии находит прежнюю.
AppId={{4C592AD3-E7C9-4FE8-8DD4-03281DBDF12C}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher=Lyra contributors
AppCopyright=GPL-3.0
VersionInfoVersion={#AppVersion}.0
VersionInfoProductName={#AppName}
VersionInfoDescription=Установщик Lyra for Windows

; Сборка Windows проверяется в коде (см. InitializeSetup): там сообщение называет нужную версию.
MinVersion=10.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible

; По умолчанию — только для текущего пользователя, без прав администратора. В начале установки Inno
; предлагает выбрать «для всех пользователей» (тогда запросит администратора), /CURRENTUSER и /ALLUSERS — для тихого режима.
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog commandline
DefaultDirName={autopf}\{#AppName}
UsePreviousAppDir=yes
DisableProgramGroupPage=yes
DisableDirPage=no

; Классический мастер: приветствие, лицензия, папка, задачи, готовность, прогресс, завершение.
DisableWelcomePage=no
WizardStyle=modern
LicenseFile=..\..\LICENSE
ShowLanguageDialog=auto
LanguageDetectionMethod=uilanguage

; Установка поверх: закрыть работающую Lyra (Restart Manager + запасной вариант в коде), не перезапускать её сама.
CloseApplications=yes
RestartApplications=no

SetupIconFile=lyra.ico
UninstallDisplayIcon={app}\{#AppExe}
UninstallDisplayName={#AppName}
OutputDir={#OutputDir}
OutputBaseFilename=Lyra-Setup-{#AppVersion}
Compression=lzma2/max
SolidCompression=yes
WizardResizable=no

[Languages]
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"
Name: "english"; MessagesFile: "compiler:Default.isl"

[CustomMessages]
russian.WindowsTooOld=Для Lyra нужна 64-битная Windows 10 версии 2004 (сборка 19041) или новее, либо Windows 11. Обновите Windows. Установка прервана.
english.WindowsTooOld=Lyra requires 64-bit Windows 10 version 2004 (build 19041) or later, or Windows 11. Please update Windows. Setup will now exit.
russian.DirIsUserData=Эта папка предназначена для данных Lyra (%LOCALAPPDATA%\Lyra). Выберите другую папку для программы.
english.DirIsUserData=This folder is used for Lyra user data (%LOCALAPPDATA%\Lyra). Please choose another folder for the program.
russian.Optimizing=Ускоряется запуск Lyra. Это занимает меньше минуты…
english.Optimizing=Speeding up Lyra startup. This takes less than a minute…
russian.RemoveUserData=Удалить также данные пользователя: настройки, кэш, журналы и сохранённый вход в аккаунт (%LOCALAPPDATA%\Lyra)?%n%nЕсли нажать «Нет», они сохранятся для следующей установки. Отдельный профиль браузера Lyra удаляется в любом случае.
english.RemoveUserData=Also remove user data: settings, cache, logs and the saved account sign-in (%LOCALAPPDATA%\Lyra)?%n%nIf you choose No, they are kept for the next installation. The separate Lyra browser profile is removed in any case.

russian.DirNotAnsi=В пути «%1» есть символы, которых нет в кодовой странице этой Windows (%2). Лаунчер Java не запускается из такой папки. Выберите другую папку, например C:\Lyra.
english.DirNotAnsi=The path "%1" contains characters that the code page of this Windows (%2) cannot represent. The Java launcher cannot start from such a folder. Please choose another folder, for example C:\Lyra.

russian.DirForeign=Папка «%1» не пуста и в ней нет установки Lyra. Чтобы не затронуть чужие файлы, Lyra устанавливается только в пустую папку или в подпапку Lyra. Выберите пустую папку.
english.DirForeign=The folder "%1" is not empty and does not contain a Lyra installation. To protect your files, Lyra is installed only into an empty folder or into a "Lyra" subfolder. Please choose an empty folder.
russian.DirAppended=Lyra будет установлена в подпапку:%n%n%1%n%nВ выбранной папке уже есть другие файлы, их установщик не трогает.
english.DirAppended=Lyra will be installed into the subfolder:%n%n%1%n%nThe folder you selected already contains other files; the installer does not touch them.

[Tasks]
; Ярлык в меню «Пуск» создаётся всегда ([Icons]); здесь только то, что пользователь выбирает сам.
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[InstallDelete]
; Чистая замена: файлы прошлой версии (устаревшие jar, прежняя среда выполнения) удаляются до копирования новых.
; Данные пользователя лежат в %LOCALAPPDATA%\Lyra и сюда не входят.
; Выполняется только в папке с меткой установки Lyra (или признаками прежней установки), см. IsLyraOwnedApp: чужие папки app и runtime не трогаются.
Type: filesandordirs; Name: "{app}\app"; Check: IsLyraOwnedApp
Type: filesandordirs; Name: "{app}\runtime"; Check: IsLyraOwnedApp

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion
Source: "lyra-install.marker"; DestDir: "{app}"; DestName: ".lyra-install"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"; AppUserModelID: "{#AppUserModelId}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; WorkingDir: "{app}"; Tasks: desktopicon; AppUserModelID: "{#AppUserModelId}"

[Registry]
; Автозапуск включает только пользователь переключателем в настройках Lyra: установщик запись не создаёт (ValueType none),
; а при удалении программы убирает.
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: none; ValueName: "Lyra"; Flags: uninsdeletevalue dontcreatekey

[Run]
; Архив классов Java для быстрого запуска: строится из только что скопированных файлов (Java сверяет их пути, размеры и даты,
; поэтому заранее при сборке его не сделать), только для этой папки, без окон и без обращения к данным пользователя.
; Не получилось — установка продолжается, Lyra запускается без него, только дольше.
Filename: "{app}\{#AppExe}"; Parameters: "--build-cds"; WorkingDir: "{app}"; StatusMsg: "{cm:Optimizing}"; Flags: runhidden waituntilterminated
; «Запустить Lyra» на последней странице (в тихом режиме не выполняется). runasoriginaluser: при установке для всех
; пользователей программа запускается не от администратора.
Filename: "{app}\{#AppExe}"; Description: "{cm:LaunchProgram,{#AppName}}"; WorkingDir: "{app}"; Flags: nowait postinstall skipifsilent runasoriginaluser

[UninstallDelete]
; построены после копирования файлов (--build-cds), поэтому в журнале деинсталлятора их нет
Type: files; Name: "{app}\app\lyra.jsa"
Type: files; Name: "{app}\app\lyra.jsa.tmp"
; Файлы и подпапки, которые поставил установщик, удаляет сам деинсталлятор по своему журналу; саму папку — только если она опустела.
Type: dirifempty; Name: "{app}"

[Code]
const
  // Windows 10 2004 = 10.0.19041. GetWindowsVersion: старший байт — major, следующий — minor, младшие 16 бит — build.
  MinWindowsVersion = $0A004A61;

function UserDataDir: String;
begin
  Result := ExpandConstant('{localappdata}\Lyra');
end;

function SamePath(const A, B: String): Boolean;
begin
  Result := CompareText(RemoveBackslashUnlessRoot(A), RemoveBackslashUnlessRoot(B)) = 0;
end;

function IsUnder(const Path, Parent: String): Boolean;
var
  P, R: String;
begin
  P := AddBackslash(Lowercase(Path));
  R := AddBackslash(Lowercase(Parent));
  Result := Copy(P, 1, Length(R)) = R;
end;

function GetACP: Cardinal;
  external 'GetACP@kernel32.dll stdcall';

{ Лаунчер Java ищет runtime через «ANSI»-функции Windows: путь с символами вне системной кодовой страницы ломает запуск
  («could not find java.dll»). Проверено на CI: кодовая страница 1252 и кириллица в пути — отказ, символы Latin-1 в 1252 — работает.
  Проверка намеренно консервативная и без вызовов WinAPI с буферами: ASCII всегда можно; в 1252 — Latin-1; в 1251 — кириллица
  и Ё/ё; в остальных кодовых страницах (кроме UTF-8) — только ASCII. }
function PathUsableByLauncher(const Path: String): Boolean;
var
  I, C: Integer;
  Acp: Cardinal;
begin
  Result := True;
  Acp := GetACP;
  if Acp = 65001 then Exit;
  for I := 1 to Length(Path) do
  begin
    C := Ord(Path[I]);
    if C < 128 then Continue;
    if (Acp = 1252) and (C < 256) then Continue;
    if (Acp = 1251) and (((C >= $0410) and (C <= $044F)) or (C = $0401) or (C = $0451)) then Continue;
    Result := False;
    Exit;
  end;
end;

function DirNotAnsiText(const Path: String): String;
begin
  Result := FmtMessage(CustomMessage('DirNotAnsi'), [Path, IntToStr(GetACP)]);
end;

procedure InitializeWizard;
begin
  { предлагаем безопасную папку только в обычном режиме; явный /DIR в тихом режиме не подменяется, а отклоняется в PrepareToInstall }
  if (not WizardSilent) and (not PathUsableByLauncher(WizardDirValue)) then
    WizardForm.DirEdit.Text := 'C:\Lyra';
end;

function InitializeSetup: Boolean;
begin
  Result := True;
  if GetWindowsVersion < MinWindowsVersion then
  begin
    SuppressibleMsgBox(CustomMessage('WindowsTooOld'), mbCriticalError, MB_OK, IDOK);
    Result := False;
  end;
end;

function IsLyraInstall(const Dir: String): Boolean;
var
  D: String;
begin
  D := AddBackslash(Dir);
  Result := FileExists(D + '.lyra-install') or
    (FileExists(D + 'Lyra.exe') and FileExists(D + 'unins000.exe') and FileExists(D + 'app\Lyra.cfg')); { установки до появления метки }
end;

function IsLyraOwnedApp: Boolean;
begin
  Result := IsLyraInstall(ExpandConstant('{app}'));
end;

function DirIsEmptyOrMissing(const Dir: String): Boolean;
var
  FindRec: TFindRec;
begin
  Result := True;
  if not DirExists(Dir) then Exit;
  if FindFirst(AddBackslash(Dir) + '*', FindRec) then
  try
    repeat
      if (FindRec.Name <> '.') and (FindRec.Name <> '..') then
      begin
        Result := False;
        Exit;
      end;
    until not FindNext(FindRec);
  finally
    FindClose(FindRec);
  end;
end;

{ Безопасная папка установки. Своя прежняя установка — как есть; пустая папка с именем Lyra — как есть; иначе подпапка Lyra
  (если она пуста, не существует или это прежняя установка). Пустая строка — безопасной папки нет, установку нужно отклонить. }
function ResolveInstallDir(const Dir: String): String;
var
  D, Sub: String;
begin
  D := RemoveBackslashUnlessRoot(Dir);
  Result := D;
  if IsLyraInstall(D) then Exit;
  if CompareText(ExtractFileName(D), 'Lyra') = 0 then
  begin
    if not DirIsEmptyOrMissing(D) then Result := '';
    Exit;
  end;
  Sub := AddBackslash(D) + 'Lyra';
  if IsLyraInstall(Sub) or DirIsEmptyOrMissing(Sub) then Result := Sub else Result := '';
end;

{ Закрыть Lyra перед заменой файлов и удалением: сначала просьба сохраниться и выйти (Lyra.exe --quit), потом несколько секунд ожидания,
  и только после этого принудительное завершение. }
function LyraRunning: Boolean;
var
  Code: Integer;
begin
  Result := Exec(ExpandConstant('{cmd}'), '/C tasklist /FI "IMAGENAME eq {#AppExe}" /NH | find /I "{#AppExe}" >nul', '', SW_HIDE, ewWaitUntilTerminated, Code) and (Code = 0);
end;

procedure StopLyra(const Dir: String);
var
  Code, I: Integer;
  Exe: String;
begin
  if not LyraRunning then Exit;
  Exe := AddBackslash(Dir) + '{#AppExe}';
  if FileExists(Exe) then Exec(Exe, '--quit', Dir, SW_HIDE, ewWaitUntilTerminated, Code);
  for I := 1 to 20 do
  begin
    if not LyraRunning then Exit;
    Sleep(500);
  end;
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM {#AppExe}', '', SW_HIDE, ewWaitUntilTerminated, Code);
  Sleep(1500);
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/F /IM {#AppExe}', '', SW_HIDE, ewWaitUntilTerminated, Code);
  Sleep(500);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Safe: String;
begin
  Result := '';
  Safe := ResolveInstallDir(WizardDirValue);
  if Safe = '' then
  begin
    Result := FmtMessage(CustomMessage('DirForeign'), [WizardDirValue]);
    Exit;
  end;
  if CompareText(Safe, RemoveBackslashUnlessRoot(WizardDirValue)) <> 0 then
  begin
    // тихая установка в чужую папку: пробуем перейти в подпапку Lyra и проверяем, что {app} действительно сменился
    WizardForm.DirEdit.Text := Safe;
    if CompareText(RemoveBackslashUnlessRoot(ExpandConstant('{app}')), Safe) <> 0 then
    begin
      Result := FmtMessage(CustomMessage('DirForeign'), [WizardDirValue]);
      Exit;
    end;
  end;
  if not PathUsableByLauncher(Safe) then
  begin
    Result := DirNotAnsiText(Safe);
    Exit;
  end;
  StopLyra(Safe);
end;

{ Папку программы нельзя совмещать с папкой данных: при удалении программы данные пропали бы вместе с ней. }
function NextButtonClick(CurPageID: Integer): Boolean;
var
  Dir, Safe: String;
begin
  Result := True;
  if CurPageID = wpSelectDir then
  begin
    Dir := WizardDirValue;
    Safe := ResolveInstallDir(Dir);
    if Safe = '' then
    begin
      SuppressibleMsgBox(FmtMessage(CustomMessage('DirForeign'), [Dir]), mbError, MB_OK, IDOK);
      Result := False;
      Exit;
    end;
    if CompareText(Safe, RemoveBackslashUnlessRoot(Dir)) <> 0 then
    begin
      if not WizardSilent then MsgBox(FmtMessage(CustomMessage('DirAppended'), [Safe]), mbInformation, MB_OK);
      WizardForm.DirEdit.Text := Safe;
      Dir := Safe;
    end;
    if not PathUsableByLauncher(Dir) then
    begin
      SuppressibleMsgBox(DirNotAnsiText(Dir), mbError, MB_OK, IDOK);
      Result := False;
      Exit;
    end;
    if SamePath(Dir, UserDataDir) or IsUnder(Dir, UserDataDir) or IsUnder(UserDataDir, Dir) then
    begin
      SuppressibleMsgBox(CustomMessage('DirIsUserData'), mbError, MB_OK, IDOK);
      Result := False;
    end;
  end;
end;

function InitializeUninstall: Boolean;
var
  Code: Integer;
  Exe: String;
begin
  Result := True;
  StopLyra(ExpandConstant('{app}'));
  { скрытый браузер Lyra мог пережить принудительное завершение и держать файлы своего профиля в данных пользователя }
  Exe := ExpandConstant('{app}\{#AppExe}');
  if FileExists(Exe) then Exec(Exe, '--stop-browser', ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated, Code);
end;

{ Автозапуск был включён, а программа могла переехать в другую папку: запись ведёт на новый Lyra.exe. Отметку
  «отключено» из диспетчера задач (StartupApproved) установщик не трогает. }
procedure CurStepChanged(CurStep: TSetupStep);
var
  Key: String;
begin
  if CurStep <> ssPostInstall then Exit;
  Key := 'Software\Microsoft\Windows\CurrentVersion\Run';
  if RegValueExists(HKEY_CURRENT_USER, Key, 'Lyra') then
    RegWriteStringValue(HKEY_CURRENT_USER, Key, 'Lyra', '"' + ExpandConstant('{app}\{#AppExe}') + '" --tray');
end;

{ Удаление данных пользователя: в обычном режиме спрашиваем (по умолчанию «Нет»), в тихом — только с /REMOVEUSERDATA=1. }
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Remove: Boolean;
begin
  if CurUninstallStep <> usPostUninstall then Exit;
  { Профили браузера с входом в Google удаляются всегда, до вопроса и при тихом удалении: без программы они никому
    не нужны, а доступ к аккаунту в них полный. При обновлении этот код не выполняется: установка поверх деинсталлятор
    не запускает. }
  if DirExists(UserDataDir + '\browser') then
    DelTree(UserDataDir + '\browser', True, True, True);
  if DirExists(UserDataDir + '\login-profile') then
    DelTree(UserDataDir + '\login-profile', True, True, True);
  if UninstallSilent then
    Remove := ExpandConstant('{param:REMOVEUSERDATA|0}') = '1'
  else
    Remove := MsgBox(CustomMessage('RemoveUserData'), mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES;
  if Remove and DirExists(UserDataDir) then
    DelTree(UserDataDir, True, True, True);
end;
