#!/usr/bin/env python3
"""
megaMyIME 私有双端词库互通服务（零外部依赖，仅用 Python 3 标准库）

设计原则：
  - 只同步个人词库快照（sync/<device_id>/*）与个人短语（shared/custom_phrase.txt）；
  - 绝不接收、绝不记录任何按键日志；
  - Bearer Token 恒定时间校验 + 严格路径白名单防穿越 + 原子写入；
  - 建议仅监听 127.0.0.1:8765，由 Caddy 通过 HTTPS 反向代理到 /rime-sync/。

环境变量：
  MEGAsync_HOST   默认 127.0.0.1
  MEGAsync_PORT   默认 8765
  MEGAsync_ROOT   默认 /var/lib/megamyime-sync
  MEGAsync_TOKEN  必填：私有访问令牌（建议 openssl rand -hex 24）
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import posixpath
import re
import sys
import tempfile
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlparse

HOST = os.environ.get("MEGASYNC_HOST", "127.0.0.1")
PORT = int(os.environ.get("MEGASYNC_PORT", "8765"))
SYNC_ROOT = os.path.abspath(os.environ.get("MEGASYNC_ROOT", "/var/lib/megamyime-sync"))
API_TOKEN = os.environ.get("MEGASYNC_TOKEN", "").strip()
MAX_UPLOAD_BYTES = int(os.environ.get("MEGASYNC_MAX_BYTES", str(20 * 1024 * 1024)))

# 仅允许同步两类安全路径：
#   1. sync/<device_id>/<file>   (Rime 原生同步产物，如 *.userdb.txt / installation.yaml)
#   2. shared/custom_phrase.txt  (双端共享个人固定短语)
ALLOWED_PATH_RE = re.compile(
    r"^(sync/[A-Za-z0-9_-]{1,64}/[A-Za-z0-9._-]{1,128}|shared/custom_phrase\.txt)$"
)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def safe_resolve(rel_path: str) -> str | None:
    norm = posixpath.normpath(rel_path).lstrip("/")
    if ".." in norm.split("/") or not ALLOWED_PATH_RE.match(norm):
        return None
    abs_path = os.path.abspath(os.path.join(SYNC_ROOT, *norm.split("/")))
    if not abs_path.startswith(SYNC_ROOT + os.sep):
        return None
    return abs_path


class SyncHandler(BaseHTTPRequestHandler):
    server_version = "megaMyIME-Sync/1.0"

    def log_message(self, fmt: str, *args) -> None:
        sys.stderr.write(f"[sync] {self.address_string()} - {fmt % args}\n")

    def _send_json(self, status: int, payload: dict) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _check_auth(self) -> bool:
        if not API_TOKEN:
            self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "server token not configured"})
            return False
        auth = self.headers.get("Authorization", "")
        if not auth.startswith("Bearer "):
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "missing bearer token"})
            return False
        token = auth[7:].strip()
        if not hmac.compare_digest(token, API_TOKEN):
            self._send_json(HTTPStatus.FORBIDDEN, {"error": "invalid token"})
            return False
        return True

    def _strip_prefix(self, raw_path: str) -> str:
        # 兼容 Caddy 未去前缀（/rime-sync/api/...）与已去前缀（/api/...）两种反代写法
        path = urlparse(raw_path).path
        if path.startswith("/rime-sync/"):
            path = path[len("/rime-sync") :]
        return path

    def do_GET(self) -> None:
        path = self._strip_prefix(self.path)
        if path == "/api/health":
            self._send_json(HTTPStatus.OK, {"ok": True, "service": "megaMyIME-sync"})
            return

        if not self._check_auth():
            return

        if path == "/api/sync/list":
            files = []
            for dp, _, fn in os.walk(SYNC_ROOT):
                for name in fn:
                    full = os.path.join(dp, name)
                    rel = os.path.relpath(full, SYNC_ROOT).replace("\\", "/")
                    if not ALLOWED_PATH_RE.match(rel):
                        continue
                    st = os.stat(full)
                    files.append(
                        {
                            "path": rel,
                            "bytes": st.st_size,
                            "mtime": int(st.st_mtime),
                            "sha256": sha256_file(full),
                        }
                    )
            files.sort(key=lambda x: x["path"])
            self._send_json(HTTPStatus.OK, {"files": files})
            return

        if path.startswith("/api/sync/file/"):
            rel = unquote(path[len("/api/sync/file/") :])
            target = safe_resolve(rel)
            if not target:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "path not allowed"})
                return
            if not os.path.isfile(target):
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "file not found"})
                return
            st = os.stat(target)
            digest = sha256_file(target)
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(st.st_size))
            self.send_header("X-File-Sha256", digest)
            self.send_header("X-File-Mtime", str(int(st.st_mtime)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            with open(target, "rb") as f:
                while True:
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
            return

        self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown endpoint"})

    def do_PUT(self) -> None:
        if not self._check_auth():
            return
        path = self._strip_prefix(self.path)
        if not path.startswith("/api/sync/file/"):
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown endpoint"})
            return

        rel = unquote(path[len("/api/sync/file/") :])
        target = safe_resolve(rel)
        if not target:
            self._send_json(HTTPStatus.BAD_REQUEST, {"error": "path not allowed"})
            return

        try:
            length = int(self.headers.get("Content-Length", "-1"))
        except ValueError:
            length = -1
        if length < 0 or length > MAX_UPLOAD_BYTES:
            self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": "invalid or oversized body"})
            return

        os.makedirs(os.path.dirname(target), exist_ok=True)
        h = hashlib.sha256()
        fd, tmp_path = tempfile.mkstemp(prefix=".upload-", dir=os.path.dirname(target))
        try:
            remaining = length
            with os.fdopen(fd, "wb") as out:
                while remaining > 0:
                    chunk = self.rfile.read(min(65536, remaining))
                    if not chunk:
                        raise IOError("unexpected EOF")
                    out.write(chunk)
                    h.update(chunk)
                    remaining -= len(chunk)
            mtime_hdr = self.headers.get("X-File-Mtime", "").strip()
            if mtime_hdr.isdigit():
                ts = int(mtime_hdr)
                os.utime(tmp_path, (ts, ts))
            os.replace(tmp_path, target)
        except Exception as exc:
            try:
                os.unlink(tmp_path)
            except OSError:
                pass
            self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": str(exc)})
            return

        self._send_json(
            HTTPStatus.OK,
            {"ok": True, "path": rel, "bytes": length, "sha256": h.hexdigest()},
        )

    def do_DELETE(self) -> None:
        if not self._check_auth():
            return
        path = self._strip_prefix(self.path)
        if not path.startswith("/api/sync/file/"):
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "unknown endpoint"})
            return
        rel = unquote(path[len("/api/sync/file/") :])
        target = safe_resolve(rel)
        if not target:
            self._send_json(HTTPStatus.BAD_REQUEST, {"error": "path not allowed"})
            return
        if os.path.isfile(target):
            os.unlink(target)
        self._send_json(HTTPStatus.OK, {"ok": True, "deleted": rel})


def main() -> int:
    if not API_TOKEN:
        print("ERROR: 请设置环境变量 MEGASYNC_TOKEN（例如 openssl rand -hex 24）", file=sys.stderr)
        return 1
    os.makedirs(SYNC_ROOT, exist_ok=True)
    httpd = ThreadingHTTPServer((HOST, PORT), SyncHandler)
    print(f"[megaMyIME-sync] listening on http://{HOST}:{PORT} root={SYNC_ROOT}", file=sys.stderr)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
