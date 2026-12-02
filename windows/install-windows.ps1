# megaMyIME Windows 一键接入脚本
# 作用：检查小狼毫 → 下载/安装托盘助手 → 首次拉取分层词库与 373M 模型 → 部署

$ErrorActionPreference = "Stop"

$ServerPackBase = "https://study.megarecharge.org/rime"
$InstallDir = Join-Path $env:LOCALAPPDATA "megaMyIME"
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null

Write-Host "=== megaMyIME Windows 初始化 ===" -ForegroundColor Cyan

# 1. 检查小狼毫是否已安装（优先读取官方注册表 WeaselRoot，兼容任意安装盘）
function Find-WeaselDeployer {
    $regPaths = @(
        "HKLM:\SOFTWARE\WOW6432Node\Rime\Weasel",
        "HKLM:\SOFTWARE\Rime\Weasel",
        "HKCU:\SOFTWARE\Rime\Weasel"
    )
    foreach ($rp in $regPaths) {
        $root = (Get-ItemProperty -Path $rp -Name "WeaselRoot" -ErrorAction SilentlyContinue).WeaselRoot
        if ($root) {
            $exe = Join-Path $root "WeaselDeployer.exe"
            if (Test-Path $exe) { return (Get-Item $exe) }
        }
    }
    return Get-ChildItem -Path "${env:ProgramFiles(x86)}\Rime","${env:ProgramFiles}\Rime" -Filter "WeaselDeployer.exe" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
}

$Weasel = Find-WeaselDeployer
if (-not $Weasel) {
    Write-Warning "未检测到小狼毫（Weasel），正在从你的服务器下载安装程序..."
    $Installer = Join-Path $InstallDir "weasel-installer.exe"
    Invoke-WebRequest -Uri "$ServerPackBase/windows/weasel-installer.exe" -OutFile $Installer
    Write-Host "已弹出安装向导，请完成安装（装完后脚本将自动继续）..." -ForegroundColor Yellow
    Start-Process $Installer -Wait
    $Weasel = Find-WeaselDeployer
    if (-not $Weasel) {
        Write-Error "仍未检测到小狼毫安装目录，请确认安装完成后再试。"
        exit 1
    }
}
Write-Host "已找到小狼毫：$($Weasel.FullName)" -ForegroundColor Green

# 2. 复制或下载托盘脚本
$LocalScript = Join-Path $PSScriptRoot "megamyime_tray.py"
$TargetScript = Join-Path $InstallDir "megamyime_tray.py"
if ($PSScriptRoot -and (Test-Path $LocalScript)) {
    Copy-Item $LocalScript $TargetScript -Force
} else {
    Invoke-WebRequest -Uri "$ServerPackBase/windows/megamyime_tray.py" -OutFile $TargetScript
}

# 3. 安装托盘可选依赖（不影响命令行模式）
Write-Host "安装托盘依赖 (pystray, pillow)..."
python -m pip install --quiet --upgrade pystray pillow

# 4. 可选配置双端互通 Token
$Token = Read-Host "请输入服务器双端同步 Token（留空可稍后再配，默认关闭互通）"
if ($Token) {
    python $TargetScript --set-token $Token
    $Enable = Read-Host "是否现在开启双端词库互通？(y/N)"
    if ($Enable -match '^[Yy]') {
        python $TargetScript --toggle-sync on
    }
}

# 5. 首次拉取分层包（373M 模型 + 词库/热词）并自动部署小狼毫
Write-Host "正在从服务器拉取词库与语法模型..." -ForegroundColor Cyan
python $TargetScript --update

# 6. 创建开机自启快捷方式（托盘后台运行）
$StartupDir = [Environment]::GetFolderPath("Startup")
$ShortcutPath = Join-Path $StartupDir "megaMyIME.lnk"
$Pythonw = (Get-Command pythonw -ErrorAction SilentlyContinue).Source
if ($Pythonw) {
    $WshShell = New-Object -ComObject WScript.Shell
    $Shortcut = $WshShell.CreateShortcut($ShortcutPath)
    $Shortcut.TargetPath = $Pythonw
    $Shortcut.Arguments = "`"$TargetScript`""
    $Shortcut.WorkingDirectory = $InstallDir
    $Shortcut.Save()
    Write-Host "已添加开机托盘自启：$ShortcutPath" -ForegroundColor Green
    Start-Process $Pythonw -ArgumentList "`"$TargetScript`""
}

Write-Host "`n=== 完成！现在即可用小狼毫输入，托盘右键可随时更新热词或开关双端互通 ===" -ForegroundColor Green
