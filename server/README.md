# megaMyIME · 服务器端（词库分层构建 + 热词 + 私有双端互通）

运行在 `198.44.178.50`，负责两件事：
1. **每日分层构建**：拉取万象 Base + 夜间词库 (`dict-nightly`) + LTS 373M 语法模型 + 抓取公开热词自动注音，发布 `manifest.json`、增量包 `dicts-delta.zip` 与独立模型文件。
2. **私有双端互通 API**：为 Windows 小狼毫与安卓 `megaMyIME` 提供带 Bearer Token 鉴权的个人词库中转（只存 `sync/<device_id>/*` 和 `shared/custom_phrase.txt`）。

## 目录结构

| 文件 | 作用 |
|---|---|
| `build.sh` | 分层构建脚本（生成 `manifest.json`、`dicts-delta.zip`、`hotwords-only.zip`、`model/*.gram`） |
| `fetch_hotwords.py` | 多源公开热词抓取 + `pypinyin` 自动注音 → `dicts/hot.dict.yaml` |
| `hot-manual.txt` | 个人手动补充热词表 |
| `overrides/` | 预置覆写配置（同时开启 26 键 `wanxiang` 和 9 键 `wanxiang_t9`） |
| `page.html` | 双端（安卓 + Windows）统一安装与状态页 |
| `sync-server/` | 零依赖 Python 私有双端互通 API + systemd 服务 + Caddy 反代片段 |

## 首次部署到 `198.44.178.50`

```bash
# 1. 上传服务端文件与 Windows 脚本
scp -r E:/shurufa/server/* root@198.44.178.50:/opt/rime-builder/
ssh root@198.44.178.50 "mkdir -p /opt/rime-builder/windows"
scp E:/shurufa/windows/megamyime_tray.py E:/shurufa/windows/install-windows.ps1 root@198.44.178.50:/opt/rime-builder/windows/

# 2. 登录服务器安装热词注音依赖（仅一个包）
ssh root@198.44.178.50 '
  pip3 install -U pypinyin || apt-get update && apt-get install -y python3-pypinyin
  chmod +x /opt/rime-builder/build.sh /opt/rime-builder/fetch_hotwords.py /opt/rime-builder/sync-server/sync_server.py
'

# 3. 首次构建词库（首次下载 373M 模型，之后走缓存，约 1 分钟）
ssh root@198.44.178.50 'nohup /opt/rime-builder/build.sh > /var/log/rime-builder.log 2>&1 &'

# 4. 配置每日 04:00 自动更新词库与热词
ssh root@198.44.178.50 '(crontab -l 2>/dev/null | grep -v rime-builder; echo "0 4 * * * /opt/rime-builder/build.sh >> /var/log/rime-builder.log 2>&1") | crontab -'

# 5. 启动私有双端互通服务（生成随机 Token，请妥善保存用于电脑和手机填表）
ssh root@198.44.178.50 '
  TOKEN=$(openssl rand -hex 24)
  echo "MEGASYNC_TOKEN=$TOKEN" > /opt/rime-builder/sync-server/sync.env
  echo "MEGASYNC_ROOT=/var/lib/megamyime-sync" >> /opt/rime-builder/sync-server/sync.env
  chmod 600 /opt/rime-builder/sync-server/sync.env
  cp /opt/rime-builder/sync-server/megamyime-sync.service /etc/systemd/system/
  systemctl daemon-reload
  systemctl enable --now megamyime-sync
  echo "=== 请保存你的同步 Token ==="
  echo "$TOKEN"
'
```

最后把 `sync-server/Caddyfile.snippet` 里的 `/rime-sync/*` 反代配置加入你的 `Caddyfile` 并 `systemctl reload caddy`，验证：

```bash
curl -s https://study.megarecharge.org/rime-sync/api/health
# 期望返回：{"ok": true, "service": "megaMyIME-sync"}
```
