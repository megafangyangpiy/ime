#!/usr/bin/env python3
"""
megaMyIME 公开热词抓取与 Rime 词典生成器

功能：
  1. 从多个公开热榜源（百度热搜 / 微博热搜 / 头条热榜等，单向只读）抓取近期热词；
  2. 合并个人手动热词表 hot-manual.txt；
  3. 清洗去重（仅保留 2~8 字纯中文词条，过滤广告/噪音）；
  4. 使用 pypinyin 自动标注拼音（不带声调，兼容万象全拼/双拼/T9）；
  5. 输出标准 Rime 词典文件 dicts/hot.dict.yaml。

依赖：
  pip3 install pypinyin
  （未安装 pypinyin 时，仍会保留 hot-manual.txt 中已带拼音的词条，不中断主构建流程）
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import sys
import urllib.request
from typing import Dict, List, Tuple

USER_AGENT = (
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
)

CJK_RE = re.compile(r"^[\u4e00-\u9fff]{2,8}$")
DEFAULT_WEIGHT = 5000


def http_get_json(url: str, timeout: int = 12) -> dict:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8", errors="ignore"))


def fetch_baidu_hot() -> List[str]:
    """百度实时热搜（公开 JSON 接口）"""
    url = "https://top.baidu.com/api/board?platform=wise&tab=realtime"
    data = http_get_json(url)
    words: List[str] = []
    for card in data.get("data", {}).get("cards", []):
        for item in card.get("content", []):
            w = (item.get("word") or item.get("query") or "").strip()
            if w:
                words.append(w)
    return words


def fetch_toutiao_hot() -> List[str]:
    """今日头条热榜（公开 JSON 接口）"""
    url = "https://www.toutiao.com/hot-event/hot-board/?origin=toutiao_pc"
    data = http_get_json(url)
    words: List[str] = []
    for item in data.get("data", []):
        title = (item.get("Title") or "").strip()
        if title:
            words.append(title)
    return words


def fetch_bilibili_hot() -> List[str]:
    """B 站热搜关键词（公开接口，贴近年轻网络热词）"""
    url = "https://app.bilibili.com/x/v2/search/trending/ranking?limit=50"
    data = http_get_json(url)
    words: List[str] = []
    for item in data.get("data", {}).get("list", []):
        w = (item.get("keyword") or item.get("show_name") or "").strip()
        if w:
            words.append(w)
    return words


def extract_clean_terms(raw_items: List[str]) -> List[str]:
    """
    从热榜标题中提取适合作为输入法词条的 2~8 字纯中文短词。
    长标题不直接整句入库，避免污染候选栏。
    """
    seen = set()
    result: List[str] = []
    for raw in raw_items:
        # 按标点/空白/引号切分短语
        parts = re.split(r"[\s，。！？、：；“”\"'‘’（）()【】\[\]《》<>·—\-|/#]+", raw)
        for p in parts:
            p = p.strip()
            if CJK_RE.match(p) and p not in seen:
                seen.add(p)
                result.append(p)
    return result


def load_manual_file(path: str) -> List[Tuple[str, str, int]]:
    """
    读取手动热词表 hot-manual.txt。
    每行格式支持：
      词语
      词语<TAB>pin yin
      词语<TAB>pin yin<TAB>权重
    """
    entries: List[Tuple[str, str, int]] = []
    if not path or not os.path.isfile(path):
        return entries
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            cols = line.split("\t")
            word = cols[0].strip()
            if not word:
                continue
            py = cols[1].strip() if len(cols) >= 2 else ""
            weight = int(cols[2]) if len(cols) >= 3 and cols[2].isdigit() else DEFAULT_WEIGHT * 2
            entries.append((word, py, weight))
    return entries


def to_pinyin(word: str) -> str:
    try:
        from pypinyin import Style, lazy_pinyin  # type: ignore
    except ImportError:
        return ""
    syllables = lazy_pinyin(word, style=Style.NORMAL, errors="ignore")
    if len(syllables) != len(word):
        return ""
    # Rime 标准拼音用 v 表示 ü（如 nv, lv）
    clean = [s.lower().replace("ü", "v") for s in syllables if s.isalpha()]
    if len(clean) != len(word):
        return ""
    return " ".join(clean)


def load_existing_hot_dict(path: str) -> Dict[str, Tuple[str, int]]:
    """保留历史已抓到的热词（滚动沉淀，避免榜单下架后热词立即消失）"""
    existing: Dict[str, Tuple[str, int]] = {}
    if not path or not os.path.isfile(path):
        return existing
    in_body = False
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            if s == "...":
                in_body = True
                continue
            if not in_body or not s or s.startswith("#"):
                continue
            cols = s.split("\t")
            if len(cols) >= 2:
                w = cols[0].strip()
                py = cols[1].strip()
                wt = int(cols[2]) if len(cols) >= 3 and cols[2].isdigit() else DEFAULT_WEIGHT
                existing[w] = (py, wt)
    return existing


def main() -> int:
    parser = argparse.ArgumentParser(description="生成 megaMyIME Rime 热词词典")
    parser.add_argument("--out", required=True, help="输出 dict.yaml 路径，如 dicts/hot.dict.yaml")
    parser.add_argument("--manual", default="", help="手动热词文件路径 hot-manual.txt")
    parser.add_argument("--history", default="", help="历史热词缓存文件（可选，用于滚动累计）")
    parser.add_argument("--max-words", type=int, default=3000, help="热词库最大词条数")
    args = parser.parse_args()

    # 1. 保留历史缓存
    merged: Dict[str, Tuple[str, int]] = {}
    if args.history:
        merged.update(load_existing_hot_dict(args.history))

    # 2. 拉取多源公开热词（任一源失败不影响其它源）
    raw_hot: List[str] = []
    sources = [
        ("baidu", fetch_baidu_hot),
        ("bilibili", fetch_bilibili_hot),
        ("toutiao", fetch_toutiao_hot),
    ]
    for name, fn in sources:
        try:
            items = fn()
            raw_hot.extend(items)
            print(f"[hotwords] {name}: fetched {len(items)} items", file=sys.stderr)
        except Exception as exc:
            print(f"[hotwords] {name}: skipped ({exc})", file=sys.stderr)

    auto_terms = extract_clean_terms(raw_hot)
    added_auto = 0
    for term in auto_terms:
        if term in merged:
            continue
        py = to_pinyin(term)
        if py:
            merged[term] = (py, DEFAULT_WEIGHT)
            added_auto += 1

    # 3. 合并手动热词（高优先级，覆盖自动注音）
    manual_entries = load_manual_file(args.manual)
    for word, py, weight in manual_entries:
        if not py:
            py = to_pinyin(word)
        if py:
            merged[word] = (py, weight)

    # 限制规模（保留最新的 max_words 条）
    items_list = list(merged.items())
    if len(items_list) > args.max_words:
        items_list = items_list[-args.max_words :]

    now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    header = (
        "# Rime dictionary (auto-generated by megaMyIME server)\n"
        "# encoding: utf-8\n"
        "---\n"
        "name: hot\n"
        f'version: "{now}"\n'
        "sort: by_weight\n"
        "use_preset_vocabulary: false\n"
        "...\n"
    )
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write(header)
        for word, (py, weight) in items_list:
            f.write(f"{word}\t{py}\t{weight}\n")

    if args.history and os.path.abspath(args.history) != os.path.abspath(args.out):
        os.makedirs(os.path.dirname(os.path.abspath(args.history)), exist_ok=True)
        with open(args.history, "w", encoding="utf-8", newline="\n") as f:
            f.write(header)
            for word, (py, weight) in items_list:
                f.write(f"{word}\t{py}\t{weight}\n")

    print(
        f"[hotwords] wrote {len(items_list)} entries "
        f"(new_auto={added_auto}, manual={len(manual_entries)}) -> {args.out}",
        file=sys.stderr,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
