package org.megarecharge.myime.data

import android.content.Context
import android.content.SharedPreferences

enum class KeyboardLayoutMode(val id: String, val label: String) {
    QWERTY_26("26", "26 键全拼"),
    T9_9("9", "九宫格 T9"),
    ;

    companion object {
        fun fromId(id: String?): KeyboardLayoutMode = entries.firstOrNull { it.id == id } ?: QWERTY_26
    }
}

enum class KeyboardThemeId(val id: String, val label: String) {
    AUTO("auto", "跟随系统"),
    LIGHT("light", "极简浅白"),
    DARK("dark", "纯黑护眼"),
    MIST("mist", "雾蓝质感"),
    ;

    companion object {
        fun fromId(id: String?): KeyboardThemeId = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * megaMyIME 统一本地配置中心（清晰、极简，只保留真正日用的选项）。
 */
class MegaPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("megamyime_prefs_v3", Context.MODE_PRIVATE)

    // --- 键盘与手感 ---
    var layoutMode: KeyboardLayoutMode
        get() = KeyboardLayoutMode.fromId(prefs.getString("layout_mode", KeyboardLayoutMode.QWERTY_26.id))
        set(v) = prefs.edit().putString("layout_mode", v.id).apply()

    var themeId: KeyboardThemeId
        get() = KeyboardThemeId.fromId(prefs.getString("theme_id", KeyboardThemeId.AUTO.id))
        set(v) = prefs.edit().putString("theme_id", v.id).apply()

    /** 键盘高度缩放（85 ~ 125，默认 100） */
    var keyboardHeightPercent: Int
        get() = prefs.getInt("keyboard_height_pct", 100).coerceIn(85, 125)
        set(v) = prefs.edit().putInt("keyboard_height_pct", v.coerceIn(85, 125)).apply()

    /** 按键震动时长（ms）：0=关闭, 8=轻脆, 16=适中, 28=强劲 */
    var vibrationMs: Int
        get() = prefs.getInt("vibration_ms", 10).coerceIn(0, 40)
        set(v) = prefs.edit().putInt("vibration_ms", v.coerceIn(0, 40)).apply()

    var keyPopupPreview: Boolean
        get() = prefs.getBoolean("key_popup_preview", true)
        set(v) = prefs.edit().putBoolean("key_popup_preview", v).apply()

    var swipeSpaceCursor: Boolean
        get() = prefs.getBoolean("swipe_space_cursor", true)
        set(v) = prefs.edit().putBoolean("swipe_space_cursor", v).apply()

    var swipeBackspaceDelete: Boolean
        get() = prefs.getBoolean("swipe_backspace_delete", true)
        set(v) = prefs.edit().putBoolean("swipe_backspace_delete", v).apply()

    // --- 智能与习惯大脑 ---
    var habitLearningEnabled: Boolean
        get() = prefs.getBoolean("habit_learning_enabled", true)
        set(v) = prefs.edit().putBoolean("habit_learning_enabled", v).apply()

    var adaptiveTouchEnabled: Boolean
        get() = prefs.getBoolean("adaptive_touch_enabled", true)
        set(v) = prefs.edit().putBoolean("adaptive_touch_enabled", v).apply()

    var contextRerankEnabled: Boolean
        get() = prefs.getBoolean("context_rerank_enabled", true)
        set(v) = prefs.edit().putBoolean("context_rerank_enabled", v).apply()

    var fuzzyPinyinEnabled: Boolean
        get() = prefs.getBoolean("fuzzy_pinyin_enabled", false)
        set(v) = prefs.edit().putBoolean("fuzzy_pinyin_enabled", v).apply()

    // --- 私有服务器与双端互通 ---
    var packBaseUrl: String
        get() = prefs.getString("pack_base_url", DEFAULT_PACK_URL) ?: DEFAULT_PACK_URL
        set(v) = prefs.edit().putString("pack_base_url", v.trim().trimEnd('/')).apply()

    var syncBaseUrl: String
        get() = prefs.getString("sync_base_url", DEFAULT_SYNC_URL) ?: DEFAULT_SYNC_URL
        set(v) = prefs.edit().putString("sync_base_url", v.trim().trimEnd('/')).apply()

    var syncToken: String
        get() = prefs.getString("sync_token", "") ?: ""
        set(v) = prefs.edit().putString("sync_token", v.trim()).apply()

    var deviceId: String
        get() = prefs.getString("device_id", "android-phone") ?: "android-phone"
        set(v) = prefs.edit().putString("device_id", v.trim().ifBlank { "android-phone" }).apply()

    var syncEnabled: Boolean
        get() = prefs.getBoolean("sync_enabled", false)
        set(v) = prefs.edit().putBoolean("sync_enabled", v).apply()

    var installedModelSha256: String
        get() = prefs.getString("installed_model_sha256", "") ?: ""
        set(v) = prefs.edit().putString("installed_model_sha256", v).apply()

    var installedDeltaSha256: String
        get() = prefs.getString("installed_delta_sha256", "") ?: ""
        set(v) = prefs.edit().putString("installed_delta_sha256", v).apply()

    var installedDictVersion: String
        get() = prefs.getString("installed_dict_version", "") ?: ""
        set(v) = prefs.edit().putString("installed_dict_version", v).apply()

    var lastSyncTimeMs: Long
        get() = prefs.getLong("last_sync_time_ms", 0L)
        set(v) = prefs.edit().putLong("last_sync_time_ms", v).apply()

    companion object {
        const val DEFAULT_PACK_URL = "https://study.megarecharge.org/rime"
        const val DEFAULT_SYNC_URL = "https://study.megarecharge.org/rime-sync"
    }
}
