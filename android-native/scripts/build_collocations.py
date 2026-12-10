#!/usr/bin/env python3
"""Build compact binary Chinese context collocation index (collocations.zip)
from rime-ice (base + ext + tencent) and moegirl dictionaries.

Packaged as a ZIP archive (collocations.zip -> collocations.bin) rather than .gz
because Android aapt2 strips the .gz extension during APK asset packaging.

Each entry encodes a (prefix_1_to_3_chars, continuation_1_to_4_chars) collocation
into a sorted 64-bit integer:
  top 56 bits = FNV-1a-64(UTF-8 "prefix\\tword") & ~0xFF
  low  8 bits = quantized score (1..255)

Stored as big-endian count (uint32) followed by unsigned LEB128 deltas between
consecutive uint64 entries, deflated at level 9 inside collocations.zip.

Usage:
  python3 build_collocations.py <rime-ice-cn_dicts-dir> <moegirl.dict.yaml> <out-collocations.zip>
"""
import math
import os
import struct
import sys
import zipfile

FNV_OFFSET = 0xCBF29CE484222325
FNV_PRIME = 0x100000001B3
MASK64 = 0xFFFFFFFFFFFFFFFF


def fnv1a64(text: str) -> int:
    h = FNV_OFFSET
    for b in text.encode("utf-8"):
        h ^= b
        h = (h * FNV_PRIME) & MASK64
    return h


def is_cjk(s: str) -> bool:
    return all("\u4e00" <= ch <= "\u9fff" for ch in s)


def encode_uvarint(val: int, buf: bytearray):
    while val >= 0x80:
        buf.append((val & 0x7F) | 0x80)
        val >>= 7
    buf.append(val)


def main():
    ice_dir, moegirl_path, out_gz = sys.argv[1], sys.argv[2], sys.argv[3]
    best_multi = {}   # plen >= 2 -> score (1..255)
    best_single = {}  # plen == 1 -> score (1..255)

    def add_pair(prefix: str, word: str, raw_weight: int, source_bonus: int = 0):
        plen, wlen = len(prefix), len(word)
        if plen < 1 or plen > 3 or wlen < 1 or wlen > 4:
            return
        if plen == 1 and wlen == 1 and raw_weight < 120:
            return
        if plen == 1 and wlen >= 2 and raw_weight < 80:
            return
        log_w = int(math.log1p(max(raw_weight, 1)) * 15)
        len_bonus = (plen - 1) * 40 + min(wlen, 3) * 10
        sc = max(10, min(255, log_w + len_bonus + source_bonus))
        k56 = fnv1a64(f"{prefix}\t{word}") & 0xFFFFFFFFFFFFFF00
        target = best_single if plen == 1 else best_multi
        if sc > target.get(k56, 0):
            target[k56] = sc

    def harvest_phrase(phrase: str, weight: int, bonus: int = 0):
        n = len(phrase)
        if n < 2 or n > 7 or not is_cjk(phrase):
            return
        # Split phrase into prefix (1..3 chars) + word (1..4 chars)
        for split in range(1, n):
            prefix = phrase[max(0, split - 3) : split]
            word = phrase[split:]
            if 1 <= len(word) <= 4:
                add_pair(prefix, word, weight, bonus)
                # Also add 2-char suffix of a 3-char prefix (e.g. "会拼尽全力" -> "拼尽"+"全力")
                if len(prefix) == 3:
                    add_pair(prefix[1:], word, weight, bonus)

    def scan_yaml(path: str, default_w: int, min_w: int, bonus: int = 0):
        in_body = False
        with open(path, "r", encoding="utf-8") as f:
            for raw in f:
                s = raw.strip()
                if s == "...":
                    in_body = True
                    continue
                if not in_body or not s or s.startswith("#"):
                    continue
                parts = s.split("\t")
                phrase = parts[0].strip()
                if len(phrase) < 2 or len(phrase) > 7:
                    continue
                # Weight can be in col 2 (base/ext) or col 1 (tencent)
                w = default_w
                if len(parts) >= 3 and parts[2].isdigit():
                    w = int(parts[2])
                elif len(parts) == 2 and parts[1].isdigit():
                    w = int(parts[1])
                if w >= min_w:
                    harvest_phrase(phrase, w, bonus)

    scan_yaml(os.path.join(ice_dir, "base.dict.yaml"), default_w=80, min_w=20, bonus=20)
    scan_yaml(os.path.join(ice_dir, "ext.dict.yaml"), default_w=120, min_w=50, bonus=15)
    scan_yaml(os.path.join(ice_dir, "tencent.dict.yaml"), default_w=150, min_w=95, bonus=18)
    scan_yaml(moegirl_path, default_w=120, min_w=50, bonus=10)

    # Curated high-precision disambiguation pairs for classic Chinese homophones (quanli, etc.)
    curated = [
        # 全力 vs 权利 vs 权力
        ("使出", "全力", 255), ("拼尽", "全力", 255), ("竭尽", "全力", 255), ("倾尽", "全力", 255),
        ("用尽", "全力", 255), ("拿出", "全力", 255), ("付出", "全力", 255), ("发挥", "全力", 250),
        ("尽", "全力", 230), ("以", "全力", 215), ("出", "全力", 220), ("付诸", "全力", 250),
        ("不遗", "余力", 250),
        ("合法", "权利", 255), ("维护", "权利", 255), ("保障", "权利", 255), ("侵犯", "权利", 255),
        ("基本", "权利", 255), ("公民", "权利", 255), ("正当", "权利", 255), ("人身", "权利", 255),
        ("享有", "权利", 255), ("拥有", "权利", 255), ("放弃", "权利", 250), ("保留", "权利", 250),
        ("民主", "权利", 250), ("政治", "权利", 245), ("消费者", "权利", 255), ("受教育", "权利", 250),
        ("行使", "权力", 255), ("滥用", "权力", 255), ("国家", "权力", 255), ("最高", "权力", 250),
        ("公", "权力", 240), ("行政", "权力", 255), ("司法", "权力", 255), ("立法", "权力", 255),
        ("手中", "权力", 250), ("掌握", "权力", 255), ("移交", "权力", 255), ("下放", "权力", 255),
        ("集中", "权力", 250), ("争夺", "权力", 255),
        # 反映 vs 反应
        ("强烈", "反应", 245), ("化学", "反应", 255), ("连锁", "反应", 255), ("不良", "反应", 255),
        ("过敏", "反应", 255), ("第一", "反应", 250), ("没有", "反应", 245), ("做出", "反应", 250),
        ("如实", "反映", 255), ("群众", "反映", 255), ("向上级", "反映", 255), ("深刻", "反映", 250),
        ("集中", "反映", 250), ("充分", "反映", 250),
        # 制定 vs 制订 vs 指定
        ("讨论", "制订", 240), ("起草", "制订", 245), ("共同", "制定", 250), ("依法", "制定", 255),
        ("研究", "制定", 250), ("位置", "指定", 240), ("由你", "指定", 245),
        # 截止 vs 截至
        ("时间", "截止", 250), ("报名", "截止", 255), ("活动", "截止", 250), ("目前已", "截止", 250),
        # 必须 vs 必需
        ("生活", "必需", 255), ("日常", "必需", 250), ("我们", "必须", 245), ("绝对", "必须", 245),
        # 登录 vs 登陆
        ("扫码", "登录", 255), ("密码", "登录", 255), ("账号", "登录", 255), ("点击", "登录", 255),
        ("台风", "登陆", 255), ("抢滩", "登陆", 255), ("成功", "登陆", 240),
        # 度过 vs 渡过
        ("难关", "渡过", 250), ("顺利", "渡过", 245), ("愉快", "度过", 250), ("共同", "度过", 245),
        # 法治 vs 法制
        ("全面", "法治", 250), ("建设", "法治", 250), ("健全", "法制", 250),
        # 做 vs 作
        ("努力", "做", 220), ("动手", "做", 230), ("开始", "做", 220), ("代表", "作", 250), ("处女", "作", 250),
    ]
    for p, w, sc in curated:
        k56 = fnv1a64(f"{p}\t{w}") & 0xFFFFFFFFFFFFFF00
        if len(p) == 1:
            best_single[k56] = sc
        else:
            best_multi[k56] = sc

    top_multi = sorted(best_multi.items(), key=lambda kv: kv[1], reverse=True)[:380_000]
    top_single = sorted(best_single.items(), key=lambda kv: kv[1], reverse=True)[:120_000]
    merged = dict(top_single)
    for k56, sc in top_multi:
        if sc > merged.get(k56, 0):
            merged[k56] = sc

    packed = sorted(k56 | sc for k56, sc in merged.items())

    buf = bytearray()
    buf.extend(struct.pack(">I", len(packed)))
    prev = 0
    for val in packed:
        encode_uvarint(val - prev, buf)
        prev = val

    os.makedirs(os.path.dirname(os.path.abspath(out_gz)), exist_ok=True)
    with zipfile.ZipFile(out_gz, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr("collocations.bin", bytes(buf))

    print(f"Built {out_gz}: {len(packed)} collocations, raw={len(buf)/1048576:.2f}MB, zip={os.path.getsize(out_gz)/1048576:.2f}MB")


if __name__ == "__main__":
    main()
