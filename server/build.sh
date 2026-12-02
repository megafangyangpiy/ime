#!/usr/bin/env bash
# megaMyIME 服务器端分层构建脚本
#
# 功能：
#   1. 下载并缓存：万象 Base 方案 + 万象夜间词库 (dict-nightly) + LTS 语法模型 (373MB) + 双端安装包
#   2. 抓取公开热词 + 合并 hot-manual.txt → 生成 dicts/hot.dict.yaml 并注入 wanxiang.dict.yaml
#   3. 叠加 overrides/（开启 26 键 wanxiang + 9 键 wanxiang_t9，以及个人主题覆写）
#   4. 输出分层包 + manifest.json（373MB 模型仅首次下载，日常热词/词库走增量秒更）
#
# 用法：
#   /opt/rime-builder/build.sh
#   BUILD_FULL_ZIP=0 /opt/rime-builder/build.sh    # 跳过完整大 zip 打包（更快）

set -euo pipefail

BASE_DIR="${BASE_DIR:-/opt/rime-builder}"
OUT_DIR="${OUT_DIR:-/var/www/study/rime}"
CACHE_DIR="$BASE_DIR/cache"
OVERRIDE_DIR="$BASE_DIR/overrides"
BUILD_FULL_ZIP="${BUILD_FULL_ZIP:-1}"

WANXIANG_URL="https://github.com/amzxyz/rime-wanxiang/releases/latest/download/rime-wanxiang-base.zip"
NIGHTLY_DICT_URL="https://github.com/amzxyz/rime-wanxiang/releases/download/dict-nightly/base-dicts.zip"
GRAM_URL="https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram"
TRIME_API="https://api.github.com/repos/osfans/trime/releases/latest"
TRIME_PATTERN="arm64-v8a-release.apk"
WEASEL_API="https://api.github.com/repos/rime/weasel/releases/latest"

log() { echo "[$(date '+%F %T')] $*"; }

# fetch <url> <dest> —— 与远端大小一致则走缓存；支持断点续传
fetch() {
  local url="$1" dest="$2" remote local_size
  if [[ -s "$dest" ]]; then
    remote=$(curl -sIL --max-time 30 "$url" | tr -d '\r' | awk 'tolower($1)=="content-length:"{v=$2} END{print v}')
    local_size=$(stat -c %s "$dest")
    if [[ -n "$remote" && "$remote" == "$local_size" ]]; then
      log "cached: $(basename "$dest") ($((local_size/1048576)) MB)"
      return 0
    fi
  fi
  log "downloading: $url"
  curl -sSL --fail --retry 3 --retry-delay 5 -C - --connect-timeout 20 -o "$dest.part" "$url"
  mv "$dest.part" "$dest"
  log "saved: $(basename "$dest") ($(( $(stat -c %s "$dest") / 1048576 )) MB)"
}

mkdir -p "$CACHE_DIR" "$OUT_DIR/model" "$OUT_DIR/windows"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

########## 1. 下载上游资源 ##########
fetch "$WANXIANG_URL" "$CACHE_DIR/rime-wanxiang-base.zip"
fetch "$NIGHTLY_DICT_URL" "$CACHE_DIR/base-dicts.zip"
fetch "$GRAM_URL" "$CACHE_DIR/wanxiang-lts-zh-hans.gram"

# 同文 Trime APK（兜底/初版前端；若 GitHub Actions 已推送 megaMyIME.apk 则优先展示 megaMyIME.apk）
trime_url=$(curl -s --max-time 30 "$TRIME_API" | python3 -c '
import json,sys
for a in json.load(sys.stdin).get("assets", []):
    if a["name"].endswith("'"$TRIME_PATTERN"'"): print(a["browser_download_url"]); break' || true)
trime_name="Trime.apk"
if [[ -n "$trime_url" ]]; then
  trime_name=$(basename "$trime_url")
  if [[ ! -s "$CACHE_DIR/$trime_name" ]]; then
    log "downloading: $trime_url"
    curl -sSL --fail --retry 3 -o "$CACHE_DIR/$trime_name" "$trime_url"
  fi
  find "$CACHE_DIR" -name 'com.osfans.trime-*.apk' ! -name "$trime_name" -delete 2>/dev/null || true
  cp "$CACHE_DIR/$trime_name" "$OUT_DIR/Trime.apk.tmp" && mv "$OUT_DIR/Trime.apk.tmp" "$OUT_DIR/Trime.apk"
fi

# Windows 小狼毫安装程序
weasel_url=$(curl -s --max-time 30 "$WEASEL_API" | python3 -c '
import json,sys
for a in json.load(sys.stdin).get("assets", []):
    if a["name"].endswith("-installer.exe"): print(a["browser_download_url"]); break' || true)
weasel_name=""
if [[ -n "$weasel_url" ]]; then
  weasel_name=$(basename "$weasel_url")
  if [[ ! -s "$CACHE_DIR/$weasel_name" ]]; then
    log "downloading: $weasel_url"
    curl -sSL --fail --retry 3 -o "$CACHE_DIR/$weasel_name" "$weasel_url"
  fi
  find "$CACHE_DIR" -name 'weasel-*-installer.exe' ! -name "$weasel_name" -delete 2>/dev/null || true
  cp "$CACHE_DIR/$weasel_name" "$OUT_DIR/windows/weasel-installer.exe.tmp" \
    && mv "$OUT_DIR/windows/weasel-installer.exe.tmp" "$OUT_DIR/windows/weasel-installer.exe"
fi

########## 2. 解压万象 Base + 叠加夜间词库 (dict-nightly) ##########
DIST="$TMP/rime"
mkdir -p "$DIST"

python3 - "$CACHE_DIR/rime-wanxiang-base.zip" "$CACHE_DIR/base-dicts.zip" "$DIST" <<'PY'
import os, sys, zipfile

def extract_zip(zip_path, dst_root, force_subdir=None):
    zf = zipfile.ZipFile(zip_path)
    names = [n for n in zf.namelist() if n.strip('/')]
    tops = {n.split('/')[0] for n in names}
    strip = len(tops) == 1 and all('/' in n for n in names)
    count = 0
    for info in zf.infolist():
        if info.is_dir():
            continue
        p = info.filename
        if strip:
            p = p.split('/', 1)[1]
        if force_subdir and not p.startswith(force_subdir + '/'):
            p = os.path.join(force_subdir, p)
        target = os.path.join(dst_root, p)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with zf.open(info) as s, open(target, 'wb') as d:
            d.write(s.read())
        count += 1
    return count, strip

c1, s1 = extract_zip(sys.argv[1], sys.argv[3])
print(f"base extracted: {c1} files (stripped={s1})")
c2, s2 = extract_zip(sys.argv[2], sys.argv[3], force_subdir="dicts")
print(f"nightly dicts overlaid: {c2} files (stripped={s2})")
PY

########## 3. 生成每日热词词典并挂载到 wanxiang.dict.yaml ##########
HOT_DICT="$DIST/dicts/hot.dict.yaml"
HOT_COUNT=0
if [[ -f "$BASE_DIR/fetch_hotwords.py" ]]; then
  python3 "$BASE_DIR/fetch_hotwords.py" \
    --out "$HOT_DICT" \
    --manual "$BASE_DIR/hot-manual.txt" \
    --history "$CACHE_DIR/hot-history.dict.yaml" || log "WARN: hotwords fetch had errors"
fi

if [[ -s "$HOT_DICT" ]]; then
  HOT_COUNT=$(awk 'f&&$0!=""&&$0!~/^#/{c++} /^\.\.\.$/{f=1} END{print c+0}' "$HOT_DICT")
  python3 - "$DIST/wanxiang.dict.yaml" <<'PY'
import sys
p = sys.argv[1]
txt = open(p, 'r', encoding='utf-8').read()
if 'dicts/hot' not in txt:
    marker = 'import_tables:'
    idx = txt.find(marker)
    if idx != -1:
        end_line = txt.find('\n', idx) + 1
        txt = txt[:end_line] + '  - dicts/hot           # megaMyIME 每日热词（服务端自动生成）\n' + txt[end_line:]
        open(p, 'w', encoding='utf-8', newline='\n').write(txt)
        print("injected dicts/hot into wanxiang.dict.yaml")
PY
fi

########## 4. 应用个人覆盖（26键 + 9键方案配置、主题等）##########
if [[ -d "$OVERRIDE_DIR" ]] && [[ -n "$(ls -A "$OVERRIDE_DIR" 2>/dev/null)" ]]; then
  log "applying overrides from $OVERRIDE_DIR"
  cp -r "$OVERRIDE_DIR"/. "$DIST"/
fi
rm -rf "$DIST/build" "$DIST/sync" "$DIST/installation.yaml" 2>/dev/null || true
find "$DIST" -maxdepth 1 -name '*.userdb' -type d -exec rm -rf {} + 2>/dev/null || true

########## 5. 分层打包 ##########
STAGE="$TMP/stage"
mkdir -p "$STAGE"

# 5.1 增量包 dicts-delta.zip（不含 373MB .gram 模型，日常更新仅 ~25MB）
python3 - "$DIST" "$STAGE/dicts-delta.zip" "$STAGE/hotwords-only.zip" <<'PY'
import os, sys, zipfile

root, delta_out, hot_out = sys.argv[1], sys.argv[2], sys.argv[3]
skip_top = {'build', 'sync', 'installation.yaml'}

with zipfile.ZipFile(delta_out, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
    for dp, dn, fn in os.walk(root):
        for f in fn:
            full = os.path.join(dp, f)
            rel = os.path.relpath(full, root).replace('\\', '/')
            if rel.endswith('.gram') or rel.split('/')[0] in skip_top:
                continue
            zf.write(full, rel)

hot_file = os.path.join(root, 'dicts', 'hot.dict.yaml')
with zipfile.ZipFile(hot_out, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
    if os.path.isfile(hot_file):
        zf.write(hot_file, 'dicts/hot.dict.yaml')
PY

# 5.2 模型独立发布（373MB，SHA256 不变时客户端绝不重复下载）
MODEL_OUT="$OUT_DIR/model/wanxiang-lts-zh-hans.gram"
if [[ ! -s "$MODEL_OUT" ]] || ! cmp -s "$CACHE_DIR/wanxiang-lts-zh-hans.gram" "$MODEL_OUT"; then
  log "updating published model file"
  cp "$CACHE_DIR/wanxiang-lts-zh-hans.gram" "$MODEL_OUT.tmp" && mv "$MODEL_OUT.tmp" "$MODEL_OUT"
fi

# 5.3 完整包 rime-latest.zip（兼容手动一次性下载解压）
if [[ "$BUILD_FULL_ZIP" == "1" ]]; then
  cp "$CACHE_DIR/wanxiang-lts-zh-hans.gram" "$DIST/"
  python3 - "$DIST" "$STAGE/rime-latest.zip" <<'PY'
import os, sys, zipfile
root, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=5) as zf:
    for dp, dn, fn in os.walk(root):
        for f in fn:
            full = os.path.join(dp, f)
            zf.write(full, os.path.relpath(full, root).replace('\\', '/'))
PY
  cp "$STAGE/rime-latest.zip" "$OUT_DIR/rime-latest.zip.tmp" && mv "$OUT_DIR/rime-latest.zip.tmp" "$OUT_DIR/rime-latest.zip"
fi

########## 6. 原子发布 + 生成 manifest.json ##########
cp "$STAGE/dicts-delta.zip" "$OUT_DIR/dicts-delta.zip.tmp" && mv "$OUT_DIR/dicts-delta.zip.tmp" "$OUT_DIR/dicts-delta.zip"
cp "$STAGE/hotwords-only.zip" "$OUT_DIR/hotwords-only.zip.tmp" && mv "$OUT_DIR/hotwords-only.zip.tmp" "$OUT_DIR/hotwords-only.zip"
[[ -f "$BASE_DIR/page.html" ]] && cp "$BASE_DIR/page.html" "$OUT_DIR/index.html"
[[ -f "$BASE_DIR/windows/megamyime_tray.py" ]] && cp "$BASE_DIR/windows/megamyime_tray.py" "$OUT_DIR/windows/"
[[ -f "$BASE_DIR/windows/install-windows.ps1" ]] && cp "$BASE_DIR/windows/install-windows.ps1" "$OUT_DIR/windows/"

BUILT_AT=$(date -u +%FT%TZ)
echo "$BUILT_AT" > "$OUT_DIR/build-time.txt"

python3 - "$OUT_DIR" "$BUILT_AT" "$trime_name" "$weasel_name" "$HOT_COUNT" <<'PY'
import hashlib, json, os, sys

out_dir, built_at, trime_name, weasel_name, hot_count = (
    sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], int(sys.argv[5])
)

def file_info(rel_path):
    full = os.path.join(out_dir, rel_path)
    if not os.path.isfile(full):
        return None
    h = hashlib.sha256()
    with open(full, 'rb') as f:
        for chunk in iter(lambda: f.read(1048576), b''):
            h.update(chunk)
    return {
        "path": rel_path.replace('\\', '/'),
        "bytes": os.path.getsize(full),
        "sha256": h.hexdigest(),
    }

mega_apk = file_info("megaMyIME.apk")
meta_path = os.path.join(out_dir, "megaMyIME.meta.json")
if mega_apk and os.path.isfile(meta_path):
    try:
        mega_meta = json.load(open(meta_path, "r", encoding="utf-8"))
        mega_apk["version_code"] = int(mega_meta.get("version_code", 0))
        mega_apk["version_name"] = str(mega_meta.get("version_name", ""))
    except Exception:
        pass
trime_apk = file_info("Trime.apk")
win_setup = file_info("windows/megaMyIME-Setup.exe")
weasel_exe = file_info("windows/weasel-installer.exe")
full_zip = file_info("rime-latest.zip")

manifest = {
    "app": "megaMyIME",
    "version": built_at[:10].replace("-", ".") + "." + built_at[11:16].replace(":", ""),
    "built": built_at,
    "hotword_count": hot_count,
    "schemas": ["wanxiang", "wanxiang_t9"],
    "layers": {
        "model": file_info("model/wanxiang-lts-zh-hans.gram"),
        "delta": file_info("dicts-delta.zip"),
        "hotwords": file_info("hotwords-only.zip"),
        "full": full_zip,
    },
    "clients": {
        "android_megamyime": mega_apk,
        "android_trime_fallback": {**(trime_apk or {}), "filename": trime_name} if trime_apk else None,
        "windows_setup": win_setup,
        "windows_weasel": {**(weasel_exe or {}), "filename": weasel_name} if weasel_exe else None,
    },
}

with open(os.path.join(out_dir, "manifest.json.tmp"), "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
os.replace(os.path.join(out_dir, "manifest.json.tmp"), os.path.join(out_dir, "manifest.json"))

# 向下兼容旧版 version.json
legacy = {
    "built": built_at,
    "zip_bytes": (full_zip or manifest["layers"]["delta"])["bytes"],
    "delta_bytes": manifest["layers"]["delta"]["bytes"],
    "model_bytes": manifest["layers"]["model"]["bytes"],
    "hotword_count": hot_count,
    "trime_apk": trime_name,
    "trime_bytes": (trime_apk or {}).get("bytes", 0),
    "has_megamyime_apk": mega_apk is not None,
}
with open(os.path.join(out_dir, "version.json"), "w", encoding="utf-8") as f:
    json.dump(legacy, f, ensure_ascii=False, indent=2)
PY

log "done: delta=$(( $(stat -c %s "$OUT_DIR/dicts-delta.zip") / 1048576 ))MB, hotwords=$HOT_COUNT -> $OUT_DIR"
