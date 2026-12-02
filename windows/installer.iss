; megaMyIME Windows 双击安装包（Inno Setup 脚本）
; 特点：
;   1. 内置 PyInstaller 打包后的 megaMyIME-Tray.exe（用户电脑无需安装 Python）；
;   2. 内置小狼毫安装程序：若注册表未检测到小狼毫则自动拉起安装向导，已安装则自动跳过；
;   3. 安装完成后自动拉取最新词库/373M模型并部署小狼毫，同时启动系统托盘助手。

#define MyAppName "megaMyIME"
#define MyAppVersion "1.0.0"
#define MyAppPublisher "megaMyIME"
#define MyAppExeName "megaMyIME-Tray.exe"

[Setup]
AppId={{8E9B3D24-4B7A-4F62-B29A-7D6E1C5A0119}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={localappdata}\megaMyIME
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputDir=dist_installer
OutputBaseFilename=megaMyIME-Setup
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "startup"; Description: "开机自动启动 megaMyIME 托盘助手（推荐）"; GroupDescription: "附加选项:"

[Files]
Source: "dist\megaMyIME-Tray.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "dist\weasel-installer.exe"; DestDir: "{tmp}"; Flags: deleteafterinstall

[Icons]
Name: "{group}\megaMyIME 托盘助手"; Filename: "{app}\{#MyAppExeName}"
Name: "{group}\卸载 megaMyIME"; Filename: "{uninstallexe}"
Name: "{userstartup}\megaMyIME"; Filename: "{app}\{#MyAppExeName}"; Tasks: startup

[Run]
; 仅在系统尚未安装小狼毫时自动弹出小狼毫安装向导并等待完成
Filename: "{tmp}\weasel-installer.exe"; StatusMsg: "正在安装小狼毫输入法引擎..."; Check: NeedWeaselInstall; Flags: waituntilterminated
; 首次安装完成后自动拉取分层词库与 373M 语法模型并部署小狼毫
Filename: "{app}\{#MyAppExeName}"; Parameters: "--update"; StatusMsg: "正在从服务器下载词库与语法模型并部署（首次约 1~2 分钟）..."; Flags: runhidden waituntilterminated
; 启动系统托盘助手
Filename: "{app}\{#MyAppExeName}"; Description: "立即启动 megaMyIME 托盘助手"; Flags: nowait postinstall skipifsilent

[Code]
function NeedWeaselInstall(): Boolean;
var
  Root: String;
begin
  Result := True;
  if RegQueryStringValue(HKLM, 'SOFTWARE\WOW6432Node\Rime\Weasel', 'WeaselRoot', Root) then
    if FileExists(AddBackslash(Root) + 'WeaselDeployer.exe') then
    begin
      Result := False;
      Exit;
    end;
  if RegQueryStringValue(HKLM, 'SOFTWARE\Rime\Weasel', 'WeaselRoot', Root) then
    if FileExists(AddBackslash(Root) + 'WeaselDeployer.exe') then
    begin
      Result := False;
      Exit;
    end;
  if RegQueryStringValue(HKCU, 'SOFTWARE\Rime\Weasel', 'WeaselRoot', Root) then
    if FileExists(AddBackslash(Root) + 'WeaselDeployer.exe') then
    begin
      Result := False;
      Exit;
    end;
end;
