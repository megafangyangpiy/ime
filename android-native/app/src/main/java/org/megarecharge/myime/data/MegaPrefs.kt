package org.megarecharge.myime.data

import android.content.Context
import android.content.SharedPreferences
import org.megarecharge.myime.BuildConfig

enum class KeyboardLayoutMode(val id: String, val label: String) {
    QWERTY_26("26", "26键"),
    T9_9("9", "九键"),
    ;

    companion object {
        fun fromId(id: String?): KeyboardLayoutMode = entries.firstOrNull { it.id == id } ?: QWERTY_26
    }
}

enum class KeyboardThemeId(val id: String, val label: String) {
    AUTO("auto", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色"),
    MIST("mist", "雾蓝"),
    ;

    companion object {
        fun fromId(id: String?): KeyboardThemeId = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class FuzzyRule(val id: String, val label: String) {
    Z_ZH("z_zh", "z / zh"),
    C_CH("c_ch", "c / ch"),
    S_SH("s_sh", "s / sh"),
    IN_ING("in_ing", "in / ing"),
    EN_ENG("en_eng", "en / eng"),
    AN_ANG("an_ang", "an / ang"),
    N_L("n_l", "n / l"),
    F_H("f_h", "f / h"),
    R_L("r_l", "r / l"),
    K_G("k_g", "k / g"),
    ;

    companion object {
        val DEFAULT_SET: Set<String> = setOf(Z_ZH.id, C_CH.id, S_SH.id, IN_ING.id, EN_ENG.id, AN_ANG.id)
    }
}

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

    /** 单个按键大小缩放（85 ~ 120，默认 100，控制键帽宽高、间距与字号） */
    var keySizePercent: Int
        get() = prefs.getInt("key_size_pct", 100).coerceIn(85, 120)
        set(v) = prefs.edit().putInt("key_size_pct", v.coerceIn(85, 120)).apply()

    /** 键盘底部抬高空隙（0 ~ 48dp，默认 20dp，避免全面屏底部上滑误触） */
    var bottomLiftDp: Int
        get() = prefs.getInt("bottom_lift_dp", 20).coerceIn(0, 48)
        set(v) = prefs.edit().putInt("bottom_lift_dp", v.coerceIn(0, 48)).apply()

    /** 按键震动时长（ms）：0=关, 8=轻, 16=中, 28=强 */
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

    // --- 模糊拼音 ---
    var fuzzyPinyinEnabled: Boolean
        get() = prefs.getBoolean("fuzzy_pinyin_enabled", true)
        set(v) = prefs.edit().putBoolean("fuzzy_pinyin_enabled", v).apply()

    var fuzzyRules: Set<String>
        get() = prefs.getStringSet("fuzzy_rules", FuzzyRule.DEFAULT_SET) ?: FuzzyRule.DEFAULT_SET
        set(v) = prefs.edit().putStringSet("fuzzy_rules", v.toSet()).apply()

    // --- 习惯与智能 ---
    var habitLearningEnabled: Boolean
        get() = prefs.getBoolean("habit_learning_enabled", true)
        set(v) = prefs.edit().putBoolean("habit_learning_enabled", v).apply()

    var adaptiveTouchEnabled: Boolean
        get() = prefs.getBoolean("adaptive_touch_enabled", false)
        set(v) = prefs.edit().putBoolean("adaptive_touch_enabled", v).apply()

    var contextRerankEnabled: Boolean
        get() = prefs.getBoolean("context_rerank_enabled", true)
        set(v) = prefs.edit().putBoolean("context_rerank_enabled", v).apply()

    // --- 私有服务器与双端互通 ---
    var packBaseUrl: String
        get() = prefs.getString("pack_base_url", DEFAULT_PACK_URL) ?: DEFAULT_PACK_URL
        set(v) = prefs.edit().putString("pack_base_url", v.trim().trimEnd('/')).apply()

    var syncBaseUrl: String
        get() = prefs.getString("sync_base_url", DEFAULT_SYNC_URL) ?: DEFAULT_SYNC_URL
        set(v) = prefs.edit().putString("sync_base_url", v.trim().trimEnd('/')).apply()

    var syncToken: String
        get() {
            val saved = prefs.getString("sync_token", "")?.trim().orEmpty()
            return saved.ifBlank { BuildConfig.DEFAULT_SYNC_TOKEN }
        }
        set(v) = prefs.edit().putString("sync_token", v.trim()).apply()

    var deviceId: String
        get() = prefs.getString("device_id", "android-phone") ?: "android-phone"
        set(v) = prefs.edit().putString("device_id", v.trim().ifBlank { "android-phone" }).apply()

    var syncEnabled: Boolean
        get() = prefs.getBoolean("sync_enabled", BuildConfig.DEFAULT_SYNC_TOKEN.isNotBlank())
        set(v) = prefs.edit().putBoolean("sync_enabled", v).apply()

    var installedModelSha256: String
        get() = prefs.getString("installed_model_sha256", "") ?: ""
        set(v) = prefs.edit().putString("installed_model_sha256", v).apply()

    var installedDeltaSha256: String
        get() = prefs.getString("installed_delta_sha256", "") ?: ""
        set(v) = prefs.edit().putString("installed_delta_sha256", v).apply()

    var installedBaseTag: String
        get() = prefs.getString("installed_base_tag", "") ?: ""
        set(v) = prefs.edit().putString("installed_base_tag", v).apply()

    var installedDictVersion: String
        get() = prefs.getString("installed_dict_version", "") ?: ""
        set(v) = prefs.edit().putString("installed_dict_version", v).apply()

    var lastSyncTimeMs: Long
        get() = prefs.getLong("last_sync_time_ms", 0L)
        set(v) = prefs.edit().putLong("last_sync_time_ms", v).apply()

    companion object {
        const val DEFAULT_PACK_URL = "https://study.megarecharge.org/rime"
        const val DEFAULT_SYNC_URL = "https://study.megarecharge.org/rime-sync"
        const val CNB_MODEL_URL =
            "https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/model/wanxiang-lts-zh-hans.gram"
        const val CNB_BASE_ZIP_URL =
            "https://cnb.cool/amzxyz/rime-wanxiang/-/releases/latest/download/rime-wanxiang-base.zip"
    }
}
