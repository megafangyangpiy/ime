# megaMyIME 一体化架构与路线 1 → 路线 3 演进蓝图

> **定位**：属于你自己的离线双端输入法系统（安卓主力 26 键 + 九宫格 + Windows 小狼毫），由私有服务器 `198.44.178.50` 提供每日分层热词构建与可开关的双向个人词库互通。

---

## 1. 仓库全貌

```text
E:\shurufa\
├── docs\
│   ├── 方案设计.md                     # 早期选型背景文档
│   └── megaMyIME-架构与演进.md         # 本文件（当前唯一权威蓝图）
├── server\                             # 部署到 198.44.178.50:/opt/rime-builder/
│   ├── build.sh                        # 分层打包：万象 Base + dict-nightly + 每日热词 + 373M LTS 模型 + manifest.json
│   ├── fetch_hotwords.py               # 多源公开热词抓取 + pypinyin 注音 → dicts/hot.dict.yaml
│   ├── hot-manual.txt                  # 手动热词表（随时增补）
│   ├── overrides\
│   │   ├── default.custom.yaml         # 同时开启 26 键 (wanxiang) + 9 键 (wanxiang_t9)
│   │   └── custom_phrase.txt           # 个人固定短语模板
│   ├── page.html                       # megaMyIME 双端安装与版本状态页
│   ├── README.md                       # 服务端部署命令速查
│   └── sync-server\
│       ├── sync_server.py              # 零依赖私有双端词库互通 API（Bearer Token + 原子写）
│       ├── megamyime-sync.service      # systemd 常驻服务
│       └── Caddyfile.snippet           # Caddy 反代片段
├── windows\                            # Windows 端（小狼毫 + 托盘助手）
│   ├── megamyime_tray.py               # 系统托盘 + 命令行助手（分层热词更新 + 双端互通开关）
│   ├── install-windows.ps1             # 一键接入与自启配置脚本
│   └── requirements.txt                # pystray + pillow
└── android\                            # 安卓端 megaMyIME (org.megarecharge.myime)
    ├── README.md                       # Fork 同文 + 路线 1 → 路线 3 替换指南
    ├── .github\workflows\
    │   └── build-megamyime.yml         # GitHub Actions 自动编译签名并发布至服务器
    └── megamyime-module\
        ├── cloud\
        │   ├── MegaServerConfig.kt     # 私有服务器地址、Token、互通开关持久化
        │   ├── MegaPackUpdater.kt      # manifest.json 分层增量更新（373M 模型仅下一次）
        │   └── MegaSyncManager.kt      # Rime 原生无冲突双向词库合并
        └── ui\
            └── MegaControlActivity.kt  # 原生一体化控制中心界面
```

---

## 2. 数据流与隐私边界

| 数据类型 | 方向 | 触发条件 | 说明 |
|---|---|---|---|
| 373M 语法模型 (`wanxiang-lts-zh-hans.gram`) | 服务器 → 双端 | 仅首次安装 / SHA256 变化时 | 负责「维护权利 / 权力斗争 / 全力以赴」上下文纠歧 |
| 夜间词库 + 每日热词 (`dicts-delta.zip`, ~25MB) | 服务器 → 双端 | 点「一键更新」 | 不覆盖 `*.userdb`、`sync/`、`installation.yaml` 与已有 `custom_phrase.txt` |
| 个人词频快照 (`sync/<device_id>/*.userdb.txt`) | 电脑 ↔ 服务器 ↔ 手机 | **仅当「双端互通开关」开启** | 依赖 Rime 原生按设备 ID 合并，零冲突；开关关闭后零联网 |
| 按键输入 / 上下文文本 | **永不离开本机** | — | 服务端和客户端均无按键采集代码 |

---

## 3. 落地顺序（推荐按此推进）

1. **第一步：上线服务端（约 5 分钟）**
   按 [server/README.md](file:///e:/shurufa/server/README.md) 把 `server/` 和 `windows/` 上传到 `198.44.178.50`，跑通首次 `build.sh` 并启动 `megamyime-sync` 与 Caddy 反代，保存好生成的 `Token`。
2. **第二步：接入 Windows 端（约 3 分钟）**
   在本机运行 `powershell -ExecutionPolicy Bypass -File E:\shurufa\windows\install-windows.ps1`，填入 Token，即可体验万象 26 键 + 每日热词 + 托盘互通开关。
3. **第三步：产出安卓 `megaMyIME.apk` v1.0（路线 1 一体化）**
   按 [android/README.md](file:///e:/shurufa/android/README.md) Fork `osfans/trime`，放入 `megamyime-module/` 和 `build-megamyime.yml`，push 后由 GitHub Actions 自动产出并发布 `megaMyIME.apk` 到 `https://study.megarecharge.org/rime/`。
4. **第四步：按需迭代 UI 手感（向路线 3 演进）**
   在保持 `cloud/` 与服务端完全不变的前提下，依次用现代原生组件替换候选栏 → 剪贴板/Emoji 面板 → 26 键视图 → 带左侧拼音筛选列的真·九宫格视图。
