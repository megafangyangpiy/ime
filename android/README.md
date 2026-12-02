# megaMyIME 双端全自动成品构建说明（安卓 APK + Windows Setup.exe）

> **零手工改上游源码、零本地编译环境要求**：把 `E:\shurufa` 推送到一个你自己的 **GitHub 私有仓库**，两条 GitHub Actions 流水线就会自动产出正式可用的 **安卓 `megaMyIME.apk`** 与 **Windows 双击安装包 `megaMyIME-Setup.exe`**，并自动发布到 `https://study.megarecharge.org/rime/`。

---

## 只需要做一次的 3 步上线

1. **在 GitHub 新建一个私有仓库**（例如 `megaMyIME`），把本地 `E:\shurufa` 整个目录推送到 `main` 分支（已配好 `.gitignore`）。
2. **在 GitHub 仓库 → `Settings` → `Secrets and variables` → `Actions` 添加 Secrets**：
   - **自动推送到你的服务器（强烈推荐，填完即全自动上架下载页）**：
     - `DEPLOY_SSH_KEY`：粘贴 `f:\ARK-backup\keys\ark_vps` 私钥全文
   - **正式固定签名（可选，填完后以后安卓版本升级免卸载保留数据）**：
     - `SIGNING_KEY`（`.jks` 文件的 base64）、`KEY_STORE_PASSWORD`、`ALIAS`、`KEY_PASSWORD`
     - *若暂不填，Actions 会自动生成临时签名照常出 APK。*
3. **在 GitHub 仓库 → `Actions` 页面手动点运行**：
   - **`Build Android megaMyIME APK`**：自动拉取 `osfans/trime v3.3.13` → 执行 `android/apply_megamyime_patch.py` → 编译 `arm64-v8a` → 自动发布 `megaMyIME.apk` 到服务器（首次约 10 分钟，之后命中 JNI 缓存约 2 分钟）。
   - **`Build Windows megaMyIME-Setup.exe`**：自动用 PyInstaller + Inno Setup 打包免 Python 单文件安装包 → 自动发布 `megaMyIME-Setup.exe` 到服务器（约 3 分钟）。

---

## 阶段 2 → 阶段 3：向「路线 3 顶级 UI 手感」演进

`android/megamyime-module/cloud/` 下的服务器更新与互通模块已与 Trime UI 彻底解耦。后续按模块逐块替换即可平滑演进到现代原生手感：

| 阶段 | 替换模块 | 体验目标 |
|---|---|---|
| **阶段 2A** | 候选栏 & 工具栏 | 现代横滑候选流 + 下拉展开 + 顶部快捷 26/9 键切换按钮 |
| **阶段 2B** | 剪贴板 / Emoji / 符号 | 现代剪贴板历史置顶、搜索与分类 Emoji 面板 |
| **阶段 3A** | 26 键键盘视图 | 智能热区防误触、空格滑动移光标、退格左滑删词、线性马达震动 |
| **阶段 3B** | 九宫格（T9）键盘视图 | **左侧独立拼音切分锁定列** + 右侧 3×3 九宫格 + 万象 373M 语法模型 |
