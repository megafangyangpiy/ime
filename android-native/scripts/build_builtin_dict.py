#!/usr/bin/env python3
"""Build rich commercial-grade Simplified Chinese Rime bundle (mega_26 + mega_t9)
combining:
  - rime-ice (8105 + base + ext + top common-char 3~4 char Tencent terms)
  - moegirl (ACG / games / anime / internet culture: 明日方舟, 黑神话悟空, 罗德岛, 阿米娅, 绝区零...)
  - wanxiang (diming places + mingren celebrities)

Usage:
  python3 build_builtin_dict.py <wx-base.zip> <rime-ice-dir> <moegirl.dict.yaml> <out-rime_builtin.zip>
"""
import io
import math
import os
import re
import sys
import zipfile

TONE_MAP = str.maketrans("āáǎàōóǒòēéěèīíǐìūúǔùǖǘǚǜüńňǹ", "aaaaooooeeeeiiiiuuuuvvvvvnnn")
STOP_CHARS = set("〇一二三四五六七八九十百千万的了着吗呢吧啊呀哦过得地是和与或把被让给在从向往")


def clean_py(py: str) -> str:
    py = py.split(";")[0].translate(TONE_MAP)
    py = py.replace("ḿ", "me").replace("m̀", "me")
    return re.sub(r"[^a-z ]", "", py.lower()).strip()


DEFAULT_YAML = """config_version: '2.0'
schema_list:
  - schema: mega_26
  - schema: mega_t9
menu:
  page_size: 8
ascii_composer:
  good_old_caps_lock: true
  switch_key:
    Caps_Lock: clear
    Shift_L: noop
    Shift_R: noop
    Control_L: noop
    Control_R: noop
"""

MEGA_26_YAML = """schema:
  schema_id: mega_26
  name: 全拼
  version: '2.0'

switches:
  - name: ascii_mode
    reset: 0
    states: [中文, 英文]

engine:
  processors:
    - ascii_composer
    - speller
    - selector
    - navigator
    - express_editor
  segmentors:
    - ascii_segmentor
    - matcher
    - abc_segmentor
    - fallback_segmentor
  translators:
    - script_translator
  filters:
    - uniquifier

speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba
  delimiter: " '"
  algebra:
    - derive/^zh/z/
    - derive/^z([^h])/zh$1/
    - derive/^ch/c/
    - derive/^c([^h])/ch$1/
    - derive/^sh/s/
    - derive/^s([^h])/sh$1/
    - derive/ing$/in/
    - derive/in$/ing/
    - derive/eng$/en/
    - derive/en$/eng/
    - derive/ang$/an/
    - derive/an$/ang/
    - abbrev/^([a-z]).+$/$1/
    - abbrev/^([zcs]h).+$/$1/
    - derive/^([nl])ve$/$1ue/
    - derive/^([jqxy])u/$1v/

grammar:
  language: wanxiang-lts-zh-hans
  collocation_max_length: 8
  collocation_min_length: 2

translator:
  dictionary: mega_core
  prism: mega_26
  user_dict: mega_user
  enable_user_dict: true
  enable_completion: true
  enable_sentence: true
  encode_commit_history: true
  contextual_suggestions: true
  max_homophones: 10
"""

MEGA_T9_YAML = """schema:
  schema_id: mega_t9
  name: 九键
  version: '2.0'

switches:
  - name: ascii_mode
    reset: 0
    states: [中文, 英文]

engine:
  processors:
    - ascii_composer
    - speller
    - selector
    - navigator
    - express_editor
  segmentors:
    - ascii_segmentor
    - matcher
    - abc_segmentor
    - fallback_segmentor
  translators:
    - script_translator
  filters:
    - uniquifier

speller:
  alphabet: zyxwvutsrqponmlkjihgfedcba98765432
  initials: zyxwvutsrqponmlkjihgfedcba98765432
  delimiter: " '"
  algebra:
    - derive/^zh/z/
    - derive/^z([^h])/zh$1/
    - derive/^ch/c/
    - derive/^c([^h])/ch$1/
    - derive/^sh/s/
    - derive/^s([^h])/sh$1/
    - derive/ing$/in/
    - derive/in$/ing/
    - derive/eng$/en/
    - derive/en$/eng/
    - derive/ang$/an/
    - derive/an$/ang/
    - derive/^([nl])ve$/$1ue/
    - derive/^([jqxy])u/$1v/
    - derive/^(.*)$/\\U$1/
    - abbrev/^([A-Z]).+$/$1/
    - xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/22233344455566677778889999/

grammar:
  language: wanxiang-lts-zh-hans
  collocation_max_length: 8
  collocation_min_length: 2

translator:
  dictionary: mega_core
  prism: mega_t9
  user_dict: mega_user
  enable_user_dict: true
  enable_completion: true
  enable_sentence: true
  encode_commit_history: true
  contextual_suggestions: true
  max_homophones: 10
  spelling_hints: 30
  always_show_comments: true
"""


def main():
    wx_zip, ice_dir, moegirl_path, dst_zip = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
    char_py = {}
    char_w = {}
    word_best = {}

    def add_entry(word: str, py: str, w: int):
        if not word or not py:
            return
        syls = py.split()
        if len(syls) != len(word):
            return
        key = (word, py)
        if w > word_best.get(key, -1):
            word_best[key] = w

    # 1. 8105 character table
    in_body = False
    with open(os.path.join(ice_dir, "8105.dict.yaml"), "r", encoding="utf-8") as f:
        for raw in f:
            s = raw.strip()
            if s == "...":
                in_body = True
                continue
            if not in_body or not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            if len(parts) >= 2:
                ch, py = parts[0].strip(), clean_py(parts[1])
                w = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 10
                add_entry(ch, py, max(w, 10))
                if len(ch) == 1 and py and w > char_w.get(ch, -1):
                    char_w[ch] = max(w, 1)
                    char_py[ch] = py

    def load_file(path: str, min_w: int, limit: int, default_w: int, boost: int = 1, max_len: int = 7):
        body = False
        rows = []
        with open(path, "r", encoding="utf-8") as f:
            for raw in f:
                s = raw.strip()
                if s == "...":
                    body = True
                    continue
                if not body or not s or s.startswith("#"):
                    continue
                parts = s.split("\t")
                if len(parts) < 2:
                    continue
                word = parts[0].strip()
                if not word or len(word) > max_len:
                    continue
                py = clean_py(parts[1])
                w = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else default_w
                if w >= min_w:
                    rows.append((w * boost, word, py))
        rows.sort(key=lambda x: x[0], reverse=True)
        for w, word, py in rows[:limit]:
            add_entry(word, py, w)

    # 2. rime-ice base + ext
    load_file(os.path.join(ice_dir, "base.dict.yaml"), min_w=15, limit=180000, default_w=50, boost=1, max_len=7)
    load_file(os.path.join(ice_dir, "ext.dict.yaml"), min_w=50, limit=120000, default_w=100, boost=140, max_len=6)

    # 3. moegirl (games, anime, culture: 2~6 chars, filter noisy particle sentences)
    body = False
    moe_candidates = []
    with open(moegirl_path, "r", encoding="utf-8") as f:
        for raw in f:
            s = raw.strip()
            if s == "...":
                body = True
                continue
            if not body or not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            if len(parts) < 2:
                continue
            word = parts[0].strip()
            if not (2 <= len(word) <= 6) or (set(word) & STOP_CHARS):
                continue
            py = clean_py(parts[1])
            if not py:
                continue
            # Score by character familiarity so major titles (明日方舟, 黑神话悟空, 罗德岛, 阿米娅) come first
            score = sum(math.log(char_w.get(c, 2) + 1) for c in word) / len(word)
            moe_candidates.append((score, word, py))
    moe_candidates.sort(key=lambda x: x[0], reverse=True)
    for _, word, py in moe_candidates[:100000]:
        add_entry(word, py, 18000 if len(word) >= 3 else 3500)

    # 4. wanxiang places + celebrities from wx-base.zip
    with zipfile.ZipFile(wx_zip, "r") as zf:
        for suffix, lim in [("dicts/diming.dict.yaml", 25000), ("dicts/mingren.dict.yaml", 18000)]:
            target = next((n for n in zf.namelist() if n.endswith(suffix)), None)
            if not target:
                continue
            body = False
            rows = []
            with io.TextIOWrapper(zf.open(target), encoding="utf-8") as f:
                for raw in f:
                    s = raw.strip()
                    if s == "...":
                        body = True
                        continue
                    if not body or not s or s.startswith("#"):
                        continue
                    parts = s.split("\t")
                    if len(parts) < 2:
                        continue
                    word = parts[0].strip()
                    if not (2 <= len(word) <= 5):
                        continue
                    py = clean_py(parts[1])
                    w = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 80
                    rows.append((w, word, py))
            rows.sort(key=lambda x: x[0], reverse=True)
            for w, word, py in rows[:lim]:
                add_entry(word, py, max(w * 20, 6000 if len(word) >= 3 else 1500))

    # 5. Tencent 3~4 char high-familiarity proper terms across ALL initials
    body = False
    tc_scored = []
    with open(os.path.join(ice_dir, "tencent.dict.yaml"), "r", encoding="utf-8") as f:
        for raw in f:
            s = raw.strip()
            if s == "...":
                body = True
                continue
            if not body or not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            word = parts[0].strip()
            if not (3 <= len(word) <= 4) or (set(word) & STOP_CHARS):
                continue
            syls = [char_py.get(c) for c in word]
            if not all(syls):
                continue
            score = sum(math.log(char_w.get(c, 1) + 1) for c in word) / len(word)
            tc_scored.append((score, word, " ".join(syls)))
    tc_scored.sort(key=lambda x: x[0], reverse=True)
    for _, word, py in tc_scored[:75000]:
        add_entry(word, py, 16000)

    # Guarantee key legal/collocation phrases
    add_entry("维护权利", "wei hu quan li", 25000)
    add_entry("合法权利", "he fa quan li", 25000)
    add_entry("明日方舟", "ming ri fang zhou", 35000)

    sorted_entries = sorted(word_best.items(), key=lambda kv: kv[1], reverse=True)
    lines = [f"{w}\t{py}\t{wt}" for (w, py), wt in sorted_entries]
    dict_body = (
        "---\nname: mega_core\nversion: '2.0'\nsort: by_weight\nuse_preset_vocabulary: false\n...\n"
        + "\n".join(lines)
        + "\n"
    )

    os.makedirs(os.path.dirname(os.path.abspath(dst_zip)), exist_ok=True)
    with zipfile.ZipFile(dst_zip, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as out:
        out.writestr("default.yaml", DEFAULT_YAML)
        out.writestr("mega_26.schema.yaml", MEGA_26_YAML)
        out.writestr("mega_t9.schema.yaml", MEGA_T9_YAML)
        out.writestr("mega_core.dict.yaml", dict_body)

    print(f"Built {dst_zip}: {len(lines)} entries, {os.path.getsize(dst_zip)/1048576:.2f} MB")


if __name__ == "__main__":
    main()
