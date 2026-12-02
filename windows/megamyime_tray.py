#!/usr/bin/env python3
"""
megaMyIME Windows 托盘与命令行助手（搭配小狼毫 Weasel）

能力：
  1. 分层增量更新词库/热词：读取服务器 manifest.json，373M 模型仅在 SHA256 变化时下载，
     日常热词与夜间词库走 dicts-delta.zip 秒级更新，并自动触发小狼毫部署；
  2. 双端词库互通开关：开启后将本机 Rime sync 目录与服务器双向合并，关闭后零联网请求；
  3. 同时支持系统托盘常驻（需 pystray + pillow）与零依赖命令行模式（--update / --sync / --toggle-sync）。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path
from typing import Any, Dict, Optional

DEFAULT_CONFIG: Dict[str, Any] = {
    "server_pack_base": "https://study.megarecharge.org/rime",
    "server_sync_base": "https://study.megarecharge.org/rime-sync",
    "sync_token": "",
    "device_id": "win-pc",
    "sync_enabled": False,
    "sync_interval_minutes": 30,
    "rime_dir": os.path.join(os.environ.get("APPDATA", ""), "Rime"),
}

CONFIG_DIR = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "megaMyIME"
CONFIG_PATH = CONFIG_DIR / "config.json"
STATE_PATH = CONFIG_DIR / "state.json"
LOG_PATH = CONFIG_DIR / "megamyime.log"

PROTECTED_TOP = {"build", "sync", "installation.yaml"}


def log(msg: str) -> None:
    line = f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {msg}"
    print(line, flush=True)
    try:
        CONFIG_DIR.mkdir(parents=True, exist_ok=True)
        with open(LOG_PATH, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except OSError:
        pass


def load_json(path: Path, default: Dict[str, Any]) -> Dict[str, Any]:
    if path.is_file():
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            merged = dict(default)
            merged.update(data)
            return merged
        except Exception:
            pass
    return dict(default)


def save_json(path: Path, data: Dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1048576), b""):
            h.update(chunk)
    return h.hexdigest()


def find_weasel_deployer() -> Optional[Path]:
    # 1. 优先从 Windows 注册表读取官方 WeaselRoot（兼容安装到 E:\Rime 等任意路径）
    try:
        import winreg  # type: ignore

        for hive, subkey in [
            (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Rime\Weasel"),
            (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Rime\Weasel"),
            (winreg.HKEY_CURRENT_USER, r"SOFTWARE\Rime\Weasel"),
        ]:
            try:
                with winreg.OpenKey(hive, subkey) as k:
                    root, _ = winreg.QueryValueEx(k, "WeaselRoot")
                    exe = Path(root) / "WeaselDeployer.exe"
                    if exe.is_file():
                        return exe
            except OSError:
                continue
    except ImportError:
        pass

    # 2. 兜底扫描默认安装目录
    candidates = [
        Path(os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")) / "Rime",
        Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Rime",
    ]
    for root in candidates:
        if not root.is_dir():
            continue
        for p in sorted(root.glob("weasel-*/WeaselDeployer.exe"), reverse=True):
            return p
    return None


def find_weasel_server() -> Optional[Path]:
    dep = find_weasel_deployer()
    if dep:
        srv = dep.parent / "WeaselServer.exe"
        if srv.is_file():
            return srv
    return None


def run_weasel(flag: str) -> bool:
    dep = find_weasel_deployer()
    if not dep:
        log("未找到 WeaselDeployer.exe，请先安装小狼毫。")
        return False
    log(f"调用小狼毫：{dep.name} {flag}")
    try:
        subprocess.run([str(dep), flag], check=False, timeout=180)
        return True
    except Exception as exc:
        log(f"调用小狼毫失败：{exc}")
        return False


def ensure_installation_yaml(rime_dir: Path, device_id: str) -> None:
    inst = rime_dir / "installation.yaml"
    if inst.is_file():
        return
    rime_dir.mkdir(parents=True, exist_ok=True)
    sync_dir = (rime_dir / "sync").as_posix()
    inst.write_text(
        f'distribution_code_name: Weasel\n'
        f'distribution_name: "小狼毫"\n'
        f'installation_id: "{device_id}"\n'
        f'sync_dir: "{sync_dir}"\n',
        encoding="utf-8",
    )
    log(f"已初始化 installation.yaml (device_id={device_id})")


def download_file(url: str, dest: Path, headers: Optional[Dict[str, str]] = None) -> None:
    req = urllib.request.Request(url, headers=headers or {"User-Agent": "megaMyIME-Win/1.0"})
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    with urllib.request.urlopen(req, timeout=120) as resp, open(tmp, "wb") as out:
        shutil.copyfileobj(resp, out, length=262144)
    tmp.replace(dest)


def update_packs(cfg: Dict[str, Any]) -> bool:
    base = cfg["server_pack_base"].rstrip("/")
    rime_dir = Path(cfg["rime_dir"])
    rime_dir.mkdir(parents=True, exist_ok=True)
    ensure_installation_yaml(rime_dir, cfg["device_id"])
    state = load_json(STATE_PATH, {})

    manifest_url = f"{base}/manifest.json"
    log(f"检查服务器词库清单：{manifest_url}")
    req = urllib.request.Request(manifest_url, headers={"User-Agent": "megaMyIME-Win/1.0"})
    with urllib.request.urlopen(req, timeout=20) as resp:
        manifest = json.loads(resp.read().decode("utf-8"))

    changed = False
    layers = manifest.get("layers", {})

    # 1. 检查 373M 语法模型（仅在缺失或 SHA256 变化时下载）
    model_info = layers.get("model")
    if model_info:
        model_name = Path(model_info["path"]).name
        model_dest = rime_dir / model_name
        need_model = (not model_dest.is_file()) or (state.get("model_sha256") != model_info["sha256"])
        if need_model:
            if model_dest.is_file() and sha256_file(model_dest) == model_info["sha256"]:
                state["model_sha256"] = model_info["sha256"]
            else:
                log(f"下载语法模型 ({model_info['bytes'] // 1048576} MB)...")
                # 若被 WeaselServer 占用，先退出算法服务再覆盖
                srv = find_weasel_server()
                if srv and model_dest.is_file():
                    subprocess.run([str(srv), "/q"], check=False)
                    time.sleep(1)
                download_file(f"{base}/{model_info['path']}", model_dest)
                if sha256_file(model_dest) != model_info["sha256"]:
                    raise RuntimeError("模型文件 SHA256 校验失败")
                state["model_sha256"] = model_info["sha256"]
                changed = True
                if srv:
                    subprocess.Popen([str(srv)])
        else:
            log("语法模型已是最新，跳过 373MB 下载。")

    # 2. 检查增量词库/热词包 dicts-delta.zip
    delta_info = layers.get("delta")
    if delta_info and state.get("delta_sha256") != delta_info["sha256"]:
        log(f"下载最新词库与热词增量包 ({delta_info['bytes'] / 1048576:.1f} MB)...")
        with tempfile.TemporaryDirectory() as td:
            zip_path = Path(td) / "dicts-delta.zip"
            download_file(f"{base}/{delta_info['path']}", zip_path)
            if sha256_file(zip_path) != delta_info["sha256"]:
                raise RuntimeError("增量包 SHA256 校验失败")
            with zipfile.ZipFile(zip_path, "r") as zf:
                for info in zf.infolist():
                    if info.is_dir():
                        continue
                    rel = info.filename.replace("\\", "/").lstrip("/")
                    top = rel.split("/")[0]
                    if top in PROTECTED_TOP or top.endswith(".userdb"):
                        continue
                    target = rime_dir / rel
                    # 不覆盖用户已修改的个人固定短语文件
                    if rel == "custom_phrase.txt" and target.is_file():
                        continue
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with zf.open(info) as s, open(target, "wb") as d:
                        shutil.copyfileobj(s, d)
        state["delta_sha256"] = delta_info["sha256"]
        state["version"] = manifest.get("version", "")
        changed = True
    else:
        log("词库与热词已是最新。")

    save_json(STATE_PATH, state)
    if changed:
        run_weasel("/deploy")
        log(f"更新并部署完成（版本 {manifest.get('version')}，热词 {manifest.get('hotword_count', 0)} 条）。")
    return changed


def api_request(cfg: Dict[str, Any], method: str, path: str, body: Optional[bytes] = None, extra_headers: Optional[Dict[str, str]] = None) -> tuple[int, bytes, Any]:
    token = cfg.get("sync_token", "").strip()
    if not token:
        raise RuntimeError("未配置 sync_token，请先在 config.json 填写服务器同步令牌")
    base = cfg["server_sync_base"].rstrip("/")
    url = f"{base}{path}"
    headers = {
        "Authorization": f"Bearer {token}",
        "User-Agent": "megaMyIME-Win/1.0",
    }
    if extra_headers:
        headers.update(extra_headers)
    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.status, resp.read(), resp.headers


def sync_personal_dict(cfg: Dict[str, Any], force: bool = False) -> bool:
    if not force and not cfg.get("sync_enabled", False):
        log("双端互通开关已关闭，跳过同步。")
        return False

    rime_dir = Path(cfg["rime_dir"])
    device_id = cfg.get("device_id", "win-pc")
    ensure_installation_yaml(rime_dir, device_id)

    # 1. 先触发本机 Rime 导出最新 *.userdb.txt 快照
    run_weasel("/sync")

    # 2. 获取服务器文件清单
    _, raw, _ = api_request(cfg, "GET", "/api/sync/list")
    remote_map = {item["path"]: item for item in json.loads(raw.decode("utf-8")).get("files", [])}

    # 3. 上传本机 sync/<device_id>/* 到服务器
    local_dev_dir = rime_dir / "sync" / device_id
    uploaded = 0
    if local_dev_dir.is_dir():
        for p in local_dev_dir.iterdir():
            if not p.is_file():
                continue
            rel = f"sync/{device_id}/{p.name}"
            digest = sha256_file(p)
            if remote_map.get(rel, {}).get("sha256") == digest:
                continue
            data = p.read_bytes()
            api_request(
                cfg,
                "PUT",
                f"/api/sync/file/{urllib.parse.quote(rel)}",
                body=data,
                extra_headers={"X-File-Mtime": str(int(p.stat().st_mtime))},
            )
            uploaded += 1

    # 4. 双向同步共享个人短语 shared/custom_phrase.txt（按较新 mtime 优先）
    phrase_local = rime_dir / "custom_phrase.txt"
    phrase_remote = remote_map.get("shared/custom_phrase.txt")
    if phrase_local.is_file():
        local_sha = sha256_file(phrase_local)
        local_mt = int(phrase_local.stat().st_mtime)
        if not phrase_remote or (phrase_remote["sha256"] != local_sha and local_mt >= phrase_remote["mtime"]):
            api_request(
                cfg,
                "PUT",
                "/api/sync/file/shared/custom_phrase.txt",
                body=phrase_local.read_bytes(),
                extra_headers={"X-File-Mtime": str(local_mt)},
            )
            uploaded += 1
        elif phrase_remote["sha256"] != local_sha and phrase_remote["mtime"] > local_mt:
            _, pdata, _ = api_request(cfg, "GET", "/api/sync/file/shared/custom_phrase.txt")
            phrase_local.write_bytes(pdata)
            os.utime(phrase_local, (phrase_remote["mtime"], phrase_remote["mtime"]))
    elif phrase_remote:
        _, pdata, _ = api_request(cfg, "GET", "/api/sync/file/shared/custom_phrase.txt")
        phrase_local.write_bytes(pdata)

    # 5. 拉取其他设备（如 android-phone）的快照到本机 sync/<other_id>/
    downloaded = 0
    for rel, info in remote_map.items():
        if not rel.startswith("sync/"):
            continue
        parts = rel.split("/")
        if len(parts) != 3 or parts[1] == device_id:
            continue
        target = rime_dir / "sync" / parts[1] / parts[2]
        if target.is_file() and sha256_file(target) == info["sha256"]:
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        _, fdata, _ = api_request(cfg, "GET", f"/api/sync/file/{urllib.parse.quote(rel)}")
        target.write_bytes(fdata)
        downloaded += 1

    # 6. 若拉取到新设备词库，再次调用 Rime sync 完成无冲突合并
    if downloaded > 0:
        run_weasel("/sync")

    log(f"双端同步完成：上传 {uploaded} 个，拉取合并 {downloaded} 个。")
    return True


def run_tray() -> int:
    try:
        import pystray  # type: ignore
        from PIL import Image, ImageDraw  # type: ignore
    except ImportError:
        log("未安装 pystray / pillow，请运行: pip install -r requirements.txt（或使用 --update / --sync 命令行模式）")
        return 1

    cfg = load_json(CONFIG_PATH, DEFAULT_CONFIG)
    save_json(CONFIG_PATH, cfg)
    stop_event = threading.Event()

    def make_icon(enabled: bool):
        img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        color = (37, 99, 235, 255) if enabled else (120, 130, 145, 255)
        draw.rounded_rectangle((4, 4, 60, 60), radius=16, fill=color)
        draw.text((19, 18), "M", fill=(255, 255, 255, 255))
        return img

    def bg_loop():
        while not stop_event.wait(60):
            cur = load_json(CONFIG_PATH, DEFAULT_CONFIG)
            if not cur.get("sync_enabled"):
                continue
            interval = max(5, int(cur.get("sync_interval_minutes", 30))) * 60
            st = load_json(STATE_PATH, {})
            if time.time() - st.get("last_sync_ts", 0) >= interval:
                try:
                    sync_personal_dict(cur, force=False)
                    st["last_sync_ts"] = time.time()
                    save_json(STATE_PATH, st)
                except Exception as exc:
                    log(f"后台自动同步失败：{exc}")

    def on_update(icon, _item):
        def _job():
            try:
                update_packs(load_json(CONFIG_PATH, DEFAULT_CONFIG))
            except Exception as exc:
                log(f"更新词库失败：{exc}")
        threading.Thread(target=_job, daemon=True).start()

    def on_sync_now(icon, _item):
        def _job():
            try:
                sync_personal_dict(load_json(CONFIG_PATH, DEFAULT_CONFIG), force=True)
            except Exception as exc:
                log(f"手动同步失败：{exc}")
        threading.Thread(target=_job, daemon=True).start()

    def on_toggle_sync(icon, _item):
        cur = load_json(CONFIG_PATH, DEFAULT_CONFIG)
        cur["sync_enabled"] = not bool(cur.get("sync_enabled", False))
        save_json(CONFIG_PATH, cur)
        icon.icon = make_icon(cur["sync_enabled"])
        log(f"双端互通开关 -> {'开启' if cur['sync_enabled'] else '关闭'}")

    def is_sync_on(_item) -> bool:
        return bool(load_json(CONFIG_PATH, DEFAULT_CONFIG).get("sync_enabled", False))

    def on_open_settings(icon, _item):
        def _show():
            try:
                import tkinter as tk
                from tkinter import messagebox
            except Exception as exc:
                log(f"无法打开图形设置窗口：{exc}")
                return
            cur = load_json(CONFIG_PATH, DEFAULT_CONFIG)
            win = tk.Tk()
            win.title("megaMyIME 设置")
            win.geometry("460x290")
            win.resizable(False, False)

            fields = [
                ("词库服务器地址", "server_pack_base", False),
                ("同步 API 地址", "server_sync_base", False),
                ("双端同步 Token", "sync_token", True),
                ("本机设备 ID", "device_id", False),
            ]
            vars_map: Dict[str, Any] = {}
            for idx, (label, key, is_secret) in enumerate(fields):
                tk.Label(win, text=label, anchor="w").grid(row=idx, column=0, padx=14, pady=8, sticky="w")
                v = tk.StringVar(value=str(cur.get(key, "")))
                vars_map[key] = v
                tk.Entry(win, textvariable=v, width=38, show="*" if is_secret else "").grid(
                    row=idx, column=1, padx=10, pady=8, sticky="we"
                )

            sync_var = tk.BooleanVar(value=bool(cur.get("sync_enabled", False)))
            tk.Checkbutton(win, text="开启电脑 ↔ 手机双端个人词库互通", variable=sync_var).grid(
                row=len(fields), column=0, columnspan=2, padx=14, pady=8, sticky="w"
            )

            def _save():
                for key, v in vars_map.items():
                    cur[key] = v.get().strip()
                cur["sync_enabled"] = bool(sync_var.get())
                save_json(CONFIG_PATH, cur)
                icon.icon = make_icon(cur["sync_enabled"])
                log(f"已通过窗口保存设置（互通={'开启' if cur['sync_enabled'] else '关闭'}）")
                messagebox.showinfo("megaMyIME", "设置已保存")
                win.destroy()

            tk.Button(win, text="保存设置", width=16, command=_save).grid(
                row=len(fields) + 1, column=0, columnspan=2, pady=12
            )
            win.mainloop()

        threading.Thread(target=_show, daemon=True).start()

    def on_open_cfg(icon, _item):
        CONFIG_DIR.mkdir(parents=True, exist_ok=True)
        os.startfile(str(CONFIG_DIR))  # type: ignore[attr-defined]

    def on_quit(icon, _item):
        stop_event.set()
        icon.stop()

    menu = pystray.Menu(
        pystray.MenuItem("立即更新词库 / 热词", on_update),
        pystray.MenuItem("双端词库互通（开关）", on_toggle_sync, checked=is_sync_on),
        pystray.MenuItem("立即同步个人词库", on_sync_now),
        pystray.MenuItem("重新部署小狼毫", lambda i, it: threading.Thread(target=run_weasel, args=("/deploy",), daemon=True).start()),
        pystray.Menu.SEPARATOR,
        pystray.MenuItem("设置服务器与 Token...", on_open_settings),
        pystray.MenuItem("打开配置与日志目录", on_open_cfg),
        pystray.MenuItem("退出 megaMyIME 助手", on_quit),
    )

    threading.Thread(target=bg_loop, daemon=True).start()
    icon = pystray.Icon("megaMyIME", make_icon(bool(cfg.get("sync_enabled"))), "megaMyIME 双端助手", menu)
    log("megaMyIME Windows 托盘助手已启动。")
    icon.run()
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="megaMyIME Windows 双端同步与词库更新助手")
    parser.add_argument("--update", action="store_true", help="检查并更新词库与热词")
    parser.add_argument("--sync", action="store_true", help="执行一次个人词库双端同步")
    parser.add_argument("--force", action="store_true", help="忽略互通开关强制同步一次")
    parser.add_argument("--toggle-sync", choices=["on", "off"], help="开启或关闭双端互通开关")
    parser.add_argument("--set-token", default="", help="写入服务器同步 Token")
    parser.add_argument("--status", action="store_true", help="打印当前状态")
    args = parser.parse_args()

    cfg = load_json(CONFIG_PATH, DEFAULT_CONFIG)
    if args.set_token:
        cfg["sync_token"] = args.set_token.strip()
        save_json(CONFIG_PATH, cfg)
        log("已保存同步 Token。")
        return 0
    if args.toggle_sync:
        cfg["sync_enabled"] = args.toggle_sync == "on"
        save_json(CONFIG_PATH, cfg)
        log(f"双端互通已{'开启' if cfg['sync_enabled'] else '关闭'}。")
        return 0
    if args.status:
        st = load_json(STATE_PATH, {})
        print(json.dumps({"config": {**cfg, "sync_token": "***" if cfg["sync_token"] else ""}, "state": st}, ensure_ascii=False, indent=2))
        return 0
    if args.update:
        save_json(CONFIG_PATH, cfg)
        update_packs(cfg)
        return 0
    if args.sync:
        save_json(CONFIG_PATH, cfg)
        sync_personal_dict(cfg, force=args.force)
        return 0

    return run_tray()


if __name__ == "__main__":
    raise SystemExit(main())
