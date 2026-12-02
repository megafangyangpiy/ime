#!/usr/bin/env python3
"""
megaMyIME 自动源码注入脚本（面向 osfans/trime v3.3.13）

作用：
  将 megaMyIME 的包名、应用名、网络权限、云词库增量更新模块、双端互通开关与设置页入口
  幂等注入到拉取下来的 osfans/trime 源码树中，无需任何人工编辑上游文件。

用法：
  python3 android/apply_megamyime_patch.py <trime_src_dir>
"""

from __future__ import annotations

import os
import re
import shutil
import sys
from pathlib import Path

APP_ID = "org.megarecharge.myime"
APP_NAME = "megaMyIME"
APP_NAME_DEBUG = "megaMyIME (Debug)"


def patch_gradle(trime_dir: Path) -> None:
    p = trime_dir / "app" / "build.gradle.kts"
    txt = p.read_text(encoding="utf-8")
    new_txt, n = re.subn(
        r'applicationId\s*=\s*"com\.osfans\.trime"',
        f'applicationId = "{APP_ID}"',
        txt,
        count=1,
    )
    if n == 0 and f'applicationId = "{APP_ID}"' not in txt:
        raise RuntimeError(f"未在 {p} 找到 applicationId")
    p.write_text(new_txt, encoding="utf-8", newline="\n")
    print(f"[patch] build.gradle.kts -> applicationId={APP_ID}")


def patch_strings(trime_dir: Path) -> None:
    res_dir = trime_dir / "app" / "src" / "main" / "res"
    patched = 0
    for xml in res_dir.glob("values*/strings.xml"):
        txt = xml.read_text(encoding="utf-8")
        orig = txt
        txt = re.sub(
            r'(<string name="app_name_release">)[^<]*(</string>)',
            rf"\g<1>{APP_NAME}\g<2>",
            txt,
        )
        txt = re.sub(
            r'(<string name="app_name_debug">)[^<]*(</string>)',
            rf"\g<1>{APP_NAME_DEBUG}\g<2>",
            txt,
        )
        if txt != orig:
            xml.write_text(txt, encoding="utf-8", newline="\n")
            patched += 1
    print(f"[patch] strings.xml updated in {patched} locale files -> {APP_NAME}")


def patch_manifest(trime_dir: Path) -> None:
    p = trime_dir / "app" / "src" / "main" / "AndroidManifest.xml"
    txt = p.read_text(encoding="utf-8")

    perm = '    <uses-permission android:name="android.permission.INTERNET" />\n'
    if "android.permission.INTERNET" not in txt:
        anchor = '<uses-permission android:name="android.permission.VIBRATE" />'
        if anchor not in txt:
            raise RuntimeError("未找到 AndroidManifest.xml 权限锚点")
        txt = txt.replace(anchor, anchor + "\n" + perm.rstrip("\n"), 1)

    act_block = (
        '\n        <activity\n'
        '            android:name="com.osfans.trime.mega.ui.MegaControlActivity"\n'
        '            android:exported="true"\n'
        '            android:label="megaMyIME 云词库与双端互通" />\n'
    )
    if "MegaControlActivity" not in txt:
        idx = txt.rfind("</application>")
        if idx == -1:
            raise RuntimeError("未找到 </application>")
        txt = txt[:idx] + act_block + txt[idx:]

    p.write_text(txt, encoding="utf-8", newline="\n")
    print("[patch] AndroidManifest.xml -> added INTERNET permission & MegaControlActivity")


def copy_mega_modules(script_dir: Path, trime_dir: Path) -> None:
    src_root = script_dir / "megamyime-module"
    dst_root = trime_dir / "app" / "src" / "main" / "java" / "com" / "osfans" / "trime" / "mega"
    if dst_root.exists():
        shutil.rmtree(dst_root)
    shutil.copytree(src_root, dst_root)
    files = list(dst_root.rglob("*.kt"))
    print(f"[patch] copied {len(files)} megaMyIME Kotlin files -> {dst_root}")


def patch_main_fragment(trime_dir: Path) -> None:
    p = trime_dir / "app" / "src" / "main" / "java" / "com" / "osfans" / "trime" / "ui" / "main" / "MainFragment.kt"
    txt = p.read_text(encoding="utf-8")
    if "MegaControlActivity" in txt:
        print("[patch] MainFragment.kt already patched")
        return

    anchor = "preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {"
    if anchor not in txt:
        raise RuntimeError("未在 MainFragment.kt 找到 preferenceScreen 锚点")

    injection = anchor + """
            addPreference(
                androidx.preference.Preference(requireContext()).apply {
                    title = "megaMyIME 云词库与双端互通"
                    summary = "一键更新万象词库/热词 · 电脑手机词库互通开关"
                    setIcon(R.drawable.ic_baseline_refresh_reversed_24)
                    setOnPreferenceClickListener {
                        startActivity(
                            android.content.Intent(
                                requireContext(),
                                com.osfans.trime.mega.ui.MegaControlActivity::class.java,
                            ),
                        )
                        true
                    }
                },
            )"""
    txt = txt.replace(anchor, injection, 1)
    p.write_text(txt, encoding="utf-8", newline="\n")
    print("[patch] MainFragment.kt -> added top entry for MegaControlActivity")


def main() -> int:
    if len(sys.argv) != 2:
        print("用法: python3 apply_megamyime_patch.py <trime_src_dir>", file=sys.stderr)
        return 1
    script_dir = Path(__file__).resolve().parent
    trime_dir = Path(sys.argv[1]).resolve()
    if not (trime_dir / "app" / "build.gradle.kts").is_file():
        print(f"ERROR: {trime_dir} 不是有效的 Trime 源码目录", file=sys.stderr)
        return 1

    patch_gradle(trime_dir)
    patch_strings(trime_dir)
    patch_manifest(trime_dir)
    copy_mega_modules(script_dir, trime_dir)
    patch_main_fragment(trime_dir)
    print("[patch] ALL DONE - megaMyIME ready to build!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
