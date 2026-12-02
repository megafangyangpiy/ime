#!/usr/bin/env python3
"""Generate compact built-in Simplified Chinese Rime bundle (mega_26 + mega_t9, ~1.2 MB)
from rime-wanxiang-base.zip so megaMyIME types Chinese on both 26-key and T9 out-of-the-box."""
import io
import os
import re
import sys
import zipfile

TONE_MAP = str.maketrans("āáǎàōóǒòēéěèīíǐìūúǔùǖǘǚǜüńňǹ", "aaaaooooeeeeiiiiuuuuvvvvvnnn")


def clean_py(py: str) -> str:
    py = py.split(";")[0].translate(TONE_MAP)
    py = py.replace("ḿ", "me").replace("m̀", "me")
    return re.sub(r"[^a-z ]", "", py.lower()).strip()


def load_from_zip(zf: zipfile.ZipFile, suffix: str, min_weight: int, limit: int, seen: set, out: list):
    target = next((n for n in zf.namelist() if n.endswith(suffix)), None)
    if not target:
        raise FileNotFoundError(f"Missing {suffix} in zip")
    in_body = False
    items = []
    with io.TextIOWrapper(zf.open(target), encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if line == "...":
                in_body = True
                continue
            if not in_body or not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            word = parts[0].strip()
            py = clean_py(parts[1])
            if not word or not py:
                continue
            w = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 10
            if w < min_weight:
                continue
            items.append((w, word, py))
    items.sort(key=lambda x: x[0], reverse=True)
    for w, word, py in items[:limit]:
        key = (word, py)
        if key not in seen:
            seen.add(key)
            out.append(f"{word}\t{py}\t{w}")


DEFAULT_YAML = """config_version: '1.0'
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
  name: 内置全拼
  version: '1.0'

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
  name: 内置九键
  version: '1.0'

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
"""


def main():
    src_zip, dst_zip = sys.argv[1], sys.argv[2]
    seen, entries = set(), []
    with zipfile.ZipFile(src_zip, "r") as zf:
        load_from_zip(zf, "dicts/zi.dict.yaml", 0, 9500, seen, entries)
        load_from_zip(zf, "dicts/jichu.dict.yaml", 5, 100000, seen, entries)

    dict_body = (
        "---\nname: mega_core\nversion: '1.0'\nsort: by_weight\nuse_preset_vocabulary: false\n...\n"
        + "\n".join(entries)
        + "\n"
    )
    os.makedirs(os.path.dirname(os.path.abspath(dst_zip)), exist_ok=True)
    with zipfile.ZipFile(dst_zip, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as out:
        out.writestr("default.yaml", DEFAULT_YAML)
        out.writestr("mega_26.schema.yaml", MEGA_26_YAML)
        out.writestr("mega_t9.schema.yaml", MEGA_T9_YAML)
        out.writestr("mega_core.dict.yaml", dict_body)
    print(f"Built {dst_zip}: {len(entries)} entries, {os.path.getsize(dst_zip)/1048576:.2f} MB")


if __name__ == "__main__":
    main()
