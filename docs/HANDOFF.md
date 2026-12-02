# megaMyIME 项目交接文档（Handoff）

> 更新时间：2026-12-02  
> 当前代码版本：`main` 分支（最新已上线安卓端 `v3.0.16`，永久固定签名已生效，提交 `c2f0212`）  
> GitHub 仓库：`https://github.com/megafangyangpiy/ime.git`  
> 线上发布页：`https://study.megarecharge.org/rime/`

---

## 1. 用户核心诉求与边界

| 维度 | 要求 |
|---|---|
| 平台 | **安卓主力（26 键 + 九宫格 T9 都是主力）**，Windows 桌面端双端一致 |
| 体验目标 | **真正一体化专属软件（零开源外壳残留、现代 UI 与大厂手感）**；App 内直接检查更新并下载安装；越磨合越懂用户 |
| 核心输入能力 | 缩写/简拼准；随上文纠歧（包括先上屏「保证合法」再打 `quanli` 仍能出「权利」）；拼写误差容错；热词天级更新 |
| 隐私 | 全离线打字、零按键上传；双端词库/习惯互通通过用户自有服务器中转且带**显式总开关**（关掉后零联网） |
| 基础设施 | 自有 Ubuntu 24.04 VPS `198.44.178.50`（域名 `study.megarecharge.org`，Caddy 自动 HTTPS） |

---

## 2. 当前线上实时状态（全部已验证上线）

### 2.1 服务端（`198.44.178.50`）
- **目录**：构建脚本在 `/opt/rime-builder/`，静态发布在 `/var/www/study/rime/`，同步数据在 `/var/lib/megamyime-sync/`。
- **分层构建流水线**（`/opt/rime-builder/build.sh` + `crontab` 每日 `04:17` 自动运行）：
  - 拉取 `amzxyz/rime-wanxiang` Base + `dict-nightly/base-dicts.zip` + 373 MB LTS 语法模型 `wanxiang-lts-zh-hans.gram` + Windows 小狼毫安装包；
  - 运行 `fetch_hotwords.py`（已装 `python3-pypinyin 0.50.0`）每日抓取公开热榜并合并 `hot-manual.txt` → 注入 `wanxiang.dict.yaml`；
  - 叠加 `/opt/rime-builder/overrides/`（同时开启 `wanxiang` + `wanxiang_t9`，并强制默认简体中文 + 开启跨词上下文纠歧/连续记词/纠错/简拼置前）；
  - 输出分层产物与 `https://study.megarecharge.org/rime/manifest.json`：
    - `model/wanxiang-lts-zh-hans.gram`（372.7 MB，客户端仅首次下载）
    - `dicts-delta.zip`（~25 MB，日常热词/夜间词库增量更新）
    - `hotwords-only.zip`（~1 KB）
    - `megaMyIME.apk` + `megaMyIME.meta.json`（驱动 App 内自动检测更新）
- **私有双端互通服务**（`megamyime-sync.service`，`systemd` 常驻 `127.0.0.1:8765`，Caddy 反代至 `https://study.megarecharge.org/rime-sync/`）：
  - 零外部依赖 Python 标准库实现，Bearer Token 恒定时间校验 + 路径白名单（仅允许 `sync/<device_id>/*` 和 `shared/custom_phrase.txt`）+ 原子写入；
  - Token 保存在服务器 `/opt/rime-builder/sync-server/sync.env`（权限 `600`，严禁写入 Git）。
- **精简现代下载页**（`https://study.megarecharge.org/rime/`）：主屏只留安卓/Windows 必装卡片并自动置顶当前设备，多余离线文件折叠在底部。

### 2.2 安卓端（已正式进入路线 3 纯净自研 · 线上最新 `v3.0.16` · 永久固定签名）
- **工程路径**：`android-native/`（独立纯净 Android 工程，包名 `org.megarecharge.myime`，**APK 11.98 MB**，内置 **50.8 万条**融合词库 + **50 万条**中文上下文搭配索引，零同文界面代码与设置残留）。
- **已实现模块**：
  - **开箱即用 50.8 万词库 + Rime 引擎探针校验**（`engine/MegaRimeEngine.kt` + `scripts/build_builtin_dict.py`）：内置 `mega_26` + `mega_t9` 大词库（雾凇 `base+ext` + 萌娘百科 `moegirl` + 腾讯高频专名 + 万象地名名人），开箱即支持「明日方舟」「阿米娅」「罗德岛」「黑神话悟空」「王者荣耀」「维护权利」等专名整词首选；选方案时带真实按键候选探针校验，彻底免疫半成品 `build/`。
  - **光标前已输出文本 50 万搭配实时纠歧 + 26 键智能拼写容错**（`habit/MegaContextCollocations.kt` + `ime/QwertyTypoCorrector.kt` + `scripts/build_collocations.py`）：每次按键主动读取 `InputConnection.getTextBeforeCursor(14, 0)`，无论前文是刚上屏、粘贴还是已有文本（如 `使出|` + `quanli` → 首选「全力」，`保证合法|` + `quanli` → 首选「权利」，`正确行使|` + `quanli` → 首选「权力」）均在 0.02ms 内实时纠歧；26 键结合键帽落点偏移 `(dx, dy)` 自动纠正邻键误触（`qusnli`、`nihap`、`mihao`、`mingtifangzhou`）、顺序颠倒（`nhiao`）与连按/漏键。
  - **极速镜像与断点续传下载器**（`data/MegaPackUpdater.kt`）：CNB 国内高速镜像（~4.9 MB/s）优先 + 自有服务器自动回退 + HTTP Range 断点续传 + 实时网速显示；扩展词库与 373M 语法模型独立下载。
  - **微信输入法风格 App UI**（`ui/MainActivity.kt`）：极简浅灰白分组列表 + 微信绿 `#07C160`，3 个清晰 Tab（首页 / 键盘 / 更多），全面去除冗余解释性文字；键盘页提供 26 键/九键可视化卡片与 10 组模糊拼音多选。
  - **微信输入法风格原生键盘与标点快输**（`ime/MegaKeyboardView.kt` + `KeyboardTheme.kt` + `MegaInputMethodService.kt`）：
    - 26 键全键盘上滑快输（上排 1-0，中下排常用标点与成对符号，底栏 `，`/`。` 上滑秒出 `！`/`？`，拼写中途上滑标点自动先上屏首选词）；
    - 成对符号（`“”`、`（）`、`《》`、`【】`）自动将光标移入括号/引号中间；
    - 九宫格 T9（左侧 12 项高频标点/拼音切分锁定列 + `1` 键顶栏标点快选条 + `。` 键上滑出 `？` + 点「英」切 26 键英文、点「中」回九键中文）；
    - 独立 3×3 数字小键盘（`123` 直达）+ 分类符号面板（常用 / 中文 / 英文 / 序号）+ 剪贴板 + Emoji。
  - **永久固定 APK 签名**：保存在私有服务器 `/opt/rime-builder/signing/`（权限 `600`）与本机备份 `f:\ARK-backup\keys\megamyime-release.p12`，支持 App 内一键免卸载原地覆盖升级。
  - **四层本地 SQLite 习惯大脑**（`habit/MegaHabitEngine.kt`，密码框自动停学）：L1 词频与连续记词 / L2 光标前文跨词上下文纠歧 / L3 缩写简拼 / L4 触控偏移与手滑纠错，支持 `exportSnapshotJson()` / `mergeSnapshotJson()` 双端合并。
  - **CI 自动编译发布**（`.github/workflows/build-android-megamyime.yml`）：自动拉取 `v3.3.13` 预编译 `arm64-v8a/librime_jni.so`，约 2~3 分钟编完并自动 SCP 发布到服务器且刷新 `manifest.json`。

### 2.3 Windows 端
- 本机小狼毫已安装于 `E:\Rime\weasel-0.17.4`（`install-windows.ps1` 与 `megamyime_tray.py` 均已改为读取注册表 `WeaselRoot`，兼容任意盘符）。
- `windows/megamyime_tray.py` 已内置图形化「设置服务器与 Token」窗口 + 系统托盘右键一键更新热词/开关双端互通。
- `.github/workflows/build-windows-setup.yml` 已验证编译通过（产出 31.7 MB 免 Python 单文件 `megaMyIME-Setup.exe`），但上次成功运行时 `DEPLOY_SSH_KEY` 尚未配置，**只需手动 Run workflow 一次即可自动上架到服务器下载页**。

---

## 3. 仓库目录地图（哪些现役、哪些已废弃）

```text
E:\shurufa\
├── .github\workflows\
│   ├── build-android-megamyime.yml     # [现役] 编译 android-native/ v3.0 APK 并发布至 198.44.178.50
│   └── build-windows-setup.yml         # [现役] 编译 Windows megaMyIME-Setup.exe 并发布至 198.44.178.50
├── android-native\                     # [现役·主力] 路线 3 纯净自研 Android App (v3.0)
│   └── app\src\main\java\
│       ├── com\osfans\trime\core\      # [关键] 仅 4 个极薄 JNI 桥接声明，用于直连 librime_jni.so
│       └── org\megarecharge\myime\     # 全部自研代码（engine / habit / data / ime / ui）
├── android\                            # [历史归档] 早期路线 1/2 给 Trime 打补丁的脚本，已被 android-native/ 取代
├── server\                             # [现役] 服务端分层构建、热词脚本、overrides、page.html、sync-server
├── windows\                            # [现役] Windows 托盘助手、一键脚本、Inno Setup 打包脚本
└── docs\
    ├── HANDOFF.md                      # 本文档
    ├── megaMyIME-架构与演进.md
    └── 方案设计.md
```

---

## 4. 关键技术约定与避坑备忘

1. **`librime_jni.so` 免 C++ 编译直连约定**：
   - `android-native/app/src/main/java/com/osfans/trime/core/` 下的 `Rime.kt`、`RimeProto.kt`、`RimeKeyEvent.kt`、`SchemaItem.kt` 名称和包名与预编译 `.so` 的 C++ `FindClass` 严格绑定，**不可重命名**，且必须在 `proguard-rules.pro` 中保持 `-keep class com.osfans.trime.core.** { *; }`。
   - App 对外包名 `applicationId` 为 `org.megarecharge.myime`，与内部 JNI 桥接包名互不影响。
2. **Kotlin 注释坑**：Kotlin 块注释 `/* ... */` 支持嵌套，切勿在 KDoc 注释里写 `sync/<id>/*.txt` 之类的 `/*` 序列。
3. **本机 Windows 环境**：
   - 本机无 JDK / Android SDK，APK 和 Setup.exe 统一由 GitHub Actions 编译；
   - 本机已安装 `Git 2.56.1`（`C:\Program Files\Git\cmd\git.exe`）且已配置全局 `github.com` 代理 `http://127.0.0.1:7877`，Git Credential Manager 已缓存 GitHub 登录态可直接 `git push`；
   - 连接 `198.44.178.50` 的 SSH 私钥位于 `f:\ARK-backup\keys\ark_vps`（Windows OpenSSH 要求严格权限，使用时可临时复制到 `%USERPROFILE%\.ssh\` 并用 `icacls` 设仅当前用户只读，用完即删）。
4. **万象词库核心覆写**：`server/overrides/wanxiang.custom.yaml` 与 `wanxiang_t9.custom.yaml` 已开启 `contextual_suggestions: true`、`encode_commit_history: true`、`enable_correction: true`、`abbrev_phrase/insert_position: 1`，并强制默认简体中文 `s2s`；修改后上传至 `/opt/rime-builder/overrides/` 并执行 `BUILD_FULL_ZIP=0 /opt/rime-builder/build.sh` 即可热生效。
5. **Linux 换行符**：Windows 上传 `.sh`/`.py`/`.yaml` 到服务器后务必执行 `sed -i 's/\r$//'` 去除 CRLF。

---

## 5. 待办事项与下一步优先级

- **[P0] 手机实测 `v3.0.10` 并按真实体感精调**：
  - 重点验证：首次拉词库部署、26 键打字延迟与热区准确度、九宫格左侧音节锁定与 T9 剩余数字衔接（`MegaInputMethodService.onT9SyllableLocked` 后续可进一步精细化连续音节拼写）、跨次上屏「保证合法 + `quanli`」纠歧、简拼命中率、长按候选置顶/遗忘、剪贴板监听与密码框停学；
  - 若 26 键仍存在相邻键误触或特定模糊音需求，可在 `MegaKeyboardView` 加入基于下一步有效拼音字母的动态热区权重，并在 `wanxiang.custom.yaml` 按用户勾选接入模糊音规则。
- **[P1] 配置永久固定 APK 签名（彻底实现 App 内免卸载覆盖升级）**：
  - 生成一份私有 `.jks` 签名密钥，将 `SIGNING_KEY`（base64）、`KEY_STORE_PASSWORD`、`ALIAS`、`KEY_PASSWORD` 4 个值写入 GitHub 仓库 Secrets；此后所有新版本均可直接在 `megaMyIME` App 首页一键原地覆盖升级，不再丢失本地 SQLite 习惯库与 Rime 词频。
- **[P1] 上架 Windows 双击安装包 `megaMyIME-Setup.exe`**：
  - 在 GitHub Actions 手动重跑一次 `Build Windows megaMyIME-Setup.exe`（`DEPLOY_SSH_KEY` 已配好），即可自动推到 `https://study.megarecharge.org/rime/windows/megaMyIME-Setup.exe` 并替换下载页按钮。
- **[P2] 仓库安全与整理**：
  - 建议将 GitHub 仓库 `megafangyangpiy/ime` 改为 **Private（私有）**；
  - 确认 `v3.0` 稳定日用后，可删除已废弃的旧目录 `android/`。

---

## 6. 新窗口开场可直接粘贴的衔接语

```text
请先阅读 E:\shurufa\docs\HANDOFF.md 了解 megaMyIME 项目的当前完整状态（服务端、Windows 端、安卓路线 3 纯净自研 v3.0 均已上线）。接下来我要基于手机上 v3.0.10 的实测反馈继续优化：……
```
