#!/usr/bin/env python3
"""
megaMyIME 自动源码注入与深度精简脚本（面向 osfans/trime v3.3.13）

作用：
  1. 改独立包名 org.megarecharge.myime 与应用名 megaMyIME（去除 Trime/同文 残留文案）；
  2. 添加 INTERNET 权限（仅连接用户私有服务器）并注册 MegaControlActivity；
  3. 复制 megaMyIME 的 cloud/ 与 ui/ 模块；
  4. 彻底精简 MainFragment.kt（首页仅留：词库热词更新、双端互通开关、方案/键盘/候选栏/主题/剪贴板），
     隐藏原版极客与开源残留菜单；
  5. 精简 MainActivity.kt 右上角菜单，移除「开发者」「关于」等残留入口。

用法：
  python3 android/apply_megamyime_patch.py <trime_src_dir>
"""

from __future__ import annotations

import re
import shutil
import sys
from pathlib import Path

APP_ID = "org.megarecharge.myime"
APP_NAME = "megaMyIME"
APP_NAME_DEBUG = "megaMyIME (Debug)"
APP_SLOGAN = "离线智能中文输入法 · 私有双端互通"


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
        txt = re.sub(
            r'(<string name="trime_app_slogan">)[^<]*(</string>)',
            rf"\g<1>{APP_SLOGAN}\g<2>",
            txt,
        )
        if txt != orig:
            xml.write_text(txt, encoding="utf-8", newline="\n")
            patched += 1
    print(f"[patch] strings.xml updated in {patched} locale files -> {APP_NAME}")


def patch_manifest(trime_dir: Path) -> None:
    p = trime_dir / "app" / "src" / "main" / "AndroidManifest.xml"
    txt = p.read_text(encoding="utf-8")

    perm = '    <uses-permission android:name="android.permission.INTERNET" />'
    if "android.permission.INTERNET" not in txt:
        anchor = '<uses-permission android:name="android.permission.VIBRATE" />'
        if anchor not in txt:
            raise RuntimeError("未找到 AndroidManifest.xml 权限锚点")
        txt = txt.replace(anchor, anchor + "\n" + perm, 1)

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
            "首次使用请点此一键拉取简体词库与 373M 语法模型"
        } else {
            "当前词库版本：$ver · 点此一键更新热词或配置服务器"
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
            addCategory("词库与双端互通") {
                isIconSpaceReserved = false

                cloudPref = Preference(ctx).apply {
                    title = "一键更新词库与热词"
                    summary = "点此自动下载并部署简体词库与语法模型"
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
                            if (enabled) "已开启双端互通（请确保已在云词库页填入 Token）" else "已关闭双端互通",
                            Toast.LENGTH_SHORT,
                        ).show()
                        true
                    }
                }
                addPreference(syncSwitch!!)
            }

            addCategory("输入设置") {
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
    patch_strings(trime_dir)
    patch_manifest(trime_dir)
    copy_mega_modules(script_dir, trime_dir)
    patch_main_fragment(trime_dir)
    patch_main_activity(trime_dir)
    print("[patch] ALL DONE - megaMyIME slim build ready!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
