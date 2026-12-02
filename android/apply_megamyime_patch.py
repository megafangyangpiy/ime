#!/usr/bin/env python3
"""
megaMyIME 自动源码重构与去品牌化注入脚本（面向 osfans/trime v3.3.13）

作用：
  1. 改独立包名 org.megarecharge.myime、递增版本号（支持 App 内自更新比对）；
  2. 替换专属 megaMyIME 蓝紫渐变几何 M 矢量自适应图标，彻底移除同文/Trime 图标；
  3. 全局替换所有中英文 strings.xml 与向导文案中的「同文输入法 / 同文 / Trime」；
  4. 添加 INTERNET 与 REQUEST_INSTALL_PACKAGES 权限并注册 MegaControlActivity；
  5. 复制 megaMyIME 的 cloud/（含 MegaAppUpdater）与现代卡片式 ui/ 模块；
  6. 用极简主页替换 MainFragment.kt，并移除 MainActivity.kt 右上角「开发者 / 关于」残留。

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
APP_SLOGAN = "离线智能中文输入法 · 私有双端互通"

MEGA_VERSION_CODE = int(os.environ.get("MEGA_VERSION_CODE", "20270001"))
MEGA_VERSION_NAME = os.environ.get("MEGA_VERSION_NAME", "2.0.0")


def patch_gradle(trime_dir: Path) -> None:
    p = trime_dir / "app" / "build.gradle.kts"
    txt = p.read_text(encoding="utf-8")
    txt, n1 = re.subn(
        r'applicationId\s*=\s*"com\.osfans\.trime"',
        f'applicationId = "{APP_ID}"',
        txt,
        count=1,
    )
    if n1 == 0 and f'applicationId = "{APP_ID}"' not in txt:
        raise RuntimeError(f"未在 {p} 找到 applicationId")

    txt = re.sub(r"versionCode\s*=\s*\d+", f"versionCode = {MEGA_VERSION_CODE}", txt, count=1)
    txt = re.sub(r'versionName\s*=\s*"[^"]+"', f'versionName = "{MEGA_VERSION_NAME}"', txt, count=1)
    p.write_text(txt, encoding="utf-8", newline="\n")
    print(f"[patch] build.gradle.kts -> id={APP_ID}, versionCode={MEGA_VERSION_CODE}, versionName={MEGA_VERSION_NAME}")


def patch_icons(trime_dir: Path) -> None:
    """替换为专属 megaMyIME 蓝紫渐变 + 几何白色 M 现代自适应图标。"""
    res_dir = trime_dir / "app" / "src" / "main" / "res"
    drawable_dir = res_dir / "drawable"
    mipmap_v26 = res_dir / "mipmap-anydpi-v26"
    drawable_dir.mkdir(parents=True, exist_ok=True)
    mipmap_v26.mkdir(parents=True, exist_ok=True)

    bg_xml = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:startX="10"
                android:startY="10"
                android:endX="98"
                android:endY="98"
                android:type="linear">
                <item android:color="#FF2563EB" android:offset="0.0" />
                <item android:color="#FF4F46E5" android:offset="1.0" />
            </gradient>
        </aapt:attr>
    </path>
</vector>
'''
    fg_xml = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <!-- 现代几何白色 M 字标（居中于 66dp 安全区） -->
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M31,74 L31,34 L41.5,34 L54,53.5 L66.5,34 L77,34 L77,74 L67.8,74 L67.8,48.8 L56.6,66 L51.4,66 L40.2,48.8 L40.2,74 Z" />
</vector>
'''
    adaptive_xml = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_mega_icon_bg" />
    <foreground android:drawable="@drawable/ic_mega_icon_fg" />
    <monochrome android:drawable="@drawable/ic_mega_icon_fg" />
</adaptive-icon>
'''
    (drawable_dir / "ic_mega_icon_bg.xml").write_text(bg_xml, encoding="utf-8", newline="\n")
    (drawable_dir / "ic_mega_icon_fg.xml").write_text(fg_xml, encoding="utf-8", newline="\n")
    (mipmap_v26 / "ic_app_icon.xml").write_text(adaptive_xml, encoding="utf-8", newline="\n")
    (mipmap_v26 / "ic_app_icon_round.xml").write_text(adaptive_xml, encoding="utf-8", newline="\n")
    print("[patch] replaced app launcher icons with megaMyIME adaptive vector icon")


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
        txt = re.sub(
            r'(<string name="trime_app_slogan">)[^<]*(</string>)',
            rf"\g<1>{APP_SLOGAN}\g<2>",
            txt,
        )
        # 彻底清除界面文案里的「同文输入法 / 同文 / Trime」品牌残留（仅替换文本内容，不改 name 属性）
        def clean_text(m: re.Match[str]) -> str:
            head, body, tail = m.group(1), m.group(2), m.group(3)
            body = body.replace("同文输入法", APP_NAME)
            body = body.replace("同文輸入法", APP_NAME)
            body = body.replace("同文", APP_NAME)
            body = body.replace("Trime", APP_NAME)
            return head + body + tail

        txt = re.sub(r'(<string\s+name="[^"]+">)(.*?)(</string>)', clean_text, txt, flags=re.DOTALL)
        if txt != orig:
            xml.write_text(txt, encoding="utf-8", newline="\n")
            patched += 1
    print(f"[patch] debranded strings.xml across {patched} locale files -> {APP_NAME}")


def patch_manifest(trime_dir: Path) -> None:
    p = trime_dir / "app" / "src" / "main" / "AndroidManifest.xml"
    txt = p.read_text(encoding="utf-8")

    anchor = '<uses-permission android:name="android.permission.VIBRATE" />'
    if anchor not in txt:
        raise RuntimeError("未找到 AndroidManifest.xml 权限锚点")

    perms = []
    if "android.permission.INTERNET" not in txt:
        perms.append('    <uses-permission android:name="android.permission.INTERNET" />')
    if "android.permission.REQUEST_INSTALL_PACKAGES" not in txt:
        perms.append('    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />')
    if perms:
        txt = txt.replace(anchor, anchor + "\n" + "\n".join(perms), 1)

    act_block = (
        '\n        <activity\n'
        '            android:name="com.osfans.trime.mega.ui.MegaControlActivity"\n'
        '            android:exported="true"\n'
        '            android:label="megaMyIME 控制中心" />\n'
    )
    if "MegaControlActivity" not in txt:
        idx = txt.rfind("</application>")
        if idx == -1:
            raise RuntimeError("未找到 </application>")
        txt = txt[:idx] + act_block + txt[idx:]

    p.write_text(txt, encoding="utf-8", newline="\n")
    print("[patch] AndroidManifest.xml -> added INTERNET, REQUEST_INSTALL_PACKAGES & MegaControlActivity")


def copy_mega_modules(script_dir: Path, trime_dir: Path) -> None:
    src_root = script_dir / "megamyime-module"
    dst_root = trime_dir / "app" / "src" / "main" / "java" / "com" / "osfans" / "trime" / "mega"
    if dst_root.exists():
        shutil.rmtree(dst_root)
    shutil.copytree(src_root, dst_root)
    files = list(dst_root.rglob("*.kt"))
    print(f"[patch] copied {len(files)} megaMyIME Kotlin files -> {dst_root}")


def patch_main_fragment(trime_dir: Path) -> None:
    """用极简专属主页替换原版 Trime 杂乱的 9 项极客主页。"""
    p = trime_dir / "app" / "src" / "main" / "java" / "com" / "osfans" / "trime" / "ui" / "main" / "MainFragment.kt"
    clean_kt = '''package com.osfans.trime.ui.main

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import com.osfans.trime.BuildConfig
import com.osfans.trime.R
import com.osfans.trime.mega.cloud.MegaServerConfig
import com.osfans.trime.mega.ui.MegaControlActivity
import com.osfans.trime.ui.common.PaddingPreferenceFragment
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.navigateWithAnim

class MainFragment : PaddingPreferenceFragment() {
    private val viewModel: MainViewModel by activityViewModels()
    private var cloudPref: Preference? = null
    private var syncSwitch: SwitchPreferenceCompat? = null

    override fun onStart() {
        super.onStart()
        viewModel.enableTopOptionsMenu()
        refreshMegaStatus()
    }

    override fun onStop() {
        viewModel.disableTopOptionsMenu()
        super.onStop()
    }

    private fun refreshMegaStatus() {
        val cfg = MegaServerConfig(requireContext())
        val ver = cfg.installedVersion
        cloudPref?.summary = if (ver.isBlank()) {
            "软件 v${BuildConfig.VERSION_NAME} · 首次使用点此一键拉取简体词库与模型"
        } else {
            "软件 v${BuildConfig.VERSION_NAME} · 词库 $ver · 检查软件更新与热词"
        }
        syncSwitch?.isChecked = cfg.syncEnabled
    }

    private fun PreferenceGroup.addSimpleEntry(
        titleText: String,
        summaryText: String,
        @DrawableRes iconRes: Int,
        route: NavigationRoute,
    ) {
        addPreference(
            Preference(requireContext()).apply {
                title = titleText
                summary = summaryText
                setIcon(iconRes)
                setOnPreferenceClickListener {
                    findNavController().navigateWithAnim(route)
                    true
                }
            },
        )
    }

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        val ctx = requireContext()
        val cfg = MegaServerConfig(ctx)

        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addCategory("megaMyIME 更新与互通") {
                isIconSpaceReserved = false

                cloudPref = Preference(ctx).apply {
                    title = "词库更新 · 软件升级中心"
                    summary = "检查新版 APK、一键更新每日热词并部署"
                    setIcon(R.drawable.ic_baseline_refresh_reversed_24)
                    setOnPreferenceClickListener {
                        startActivity(Intent(ctx, MegaControlActivity::class.java))
                        true
                    }
                }
                addPreference(cloudPref!!)

                syncSwitch = SwitchPreferenceCompat(ctx).apply {
                    title = "电脑 ↔ 手机词库互通"
                    summary = "仅同步个人词频与短语，关闭后零联网请求"
                    isChecked = cfg.syncEnabled
                    isIconSpaceReserved = false
                    setOnPreferenceChangeListener { _, newValue ->
                        val enabled = newValue as Boolean
                        cfg.syncEnabled = enabled
                        Toast.makeText(
                            ctx,
                            if (enabled) "已开启双端互通" else "已关闭双端互通",
                            Toast.LENGTH_SHORT,
                        ).show()
                        true
                    }
                }
                addPreference(syncSwitch!!)
            }

            addCategory("键盘与输入") {
                isIconSpaceReserved = false
                addSimpleEntry(
                    "输入方案（26 键 / 九宫格）",
                    "切换万象全拼 26 键与万象九宫格",
                    R.drawable.ic_round_view_list_24,
                    NavigationRoute.SchemaList,
                )
                addSimpleEntry(
                    "键盘与手感",
                    "按键高度、震动反馈、长按与滑动行为",
                    R.drawable.ic_baseline_keyboard_24,
                    NavigationRoute.VirtualKeyboard,
                )
                addSimpleEntry(
                    "候选栏",
                    "候选字号、排版与显示样式",
                    R.drawable.ic_baseline_list_alt_24,
                    NavigationRoute.CandidatesWindow,
                )
                addSimpleEntry(
                    "外观主题",
                    "键盘皮肤与日夜配色",
                    R.drawable.ic_baseline_color_lens_24,
                    NavigationRoute.Theme,
                )
                addSimpleEntry(
                    "剪贴板",
                    "历史记录与常用文本管理",
                    R.drawable.ic_clipboard_24,
                    NavigationRoute.Clipboard,
                )
            }
        }
        refreshMegaStatus()
    }
}
'''
    p.write_text(clean_kt, encoding="utf-8", newline="\n")
    print("[patch] MainFragment.kt -> replaced with slim megaMyIME home screen")


def patch_main_activity(trime_dir: Path) -> None:
    """移除右上角菜单中 Trime 原生「开发者」「关于」残留项，仅保留部署与试打。"""
    p = trime_dir / "app" / "src" / "main" / "java" / "com" / "osfans" / "trime" / "ui" / "main" / "MainActivity.kt"
    txt = p.read_text(encoding="utf-8")
    pattern = re.compile(
        r'\s*menu\.item\(R\.string\.developer\)\s*\{[^}]*\},\s*menu\.item\(R\.string\.about\)\s*\{[^}]*\},?',
        re.DOTALL,
    )
    new_txt, n = pattern.subn("", txt, count=1)
    if n > 0:
        p.write_text(new_txt, encoding="utf-8", newline="\n")
        print("[patch] MainActivity.kt -> removed Developer & About toolbar clutter")
    else:
        print("[patch] MainActivity.kt -> Developer/About menu already clean")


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
    patch_icons(trime_dir)
    patch_strings(trime_dir)
    patch_manifest(trime_dir)
    copy_mega_modules(script_dir, trime_dir)
    patch_main_fragment(trime_dir)
    patch_main_activity(trime_dir)
    print("[patch] ALL DONE - megaMyIME v2.0 ready to build!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
