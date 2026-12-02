package com.osfans.trime.mega.cloud

import android.content.Context
import android.content.SharedPreferences

/**
 * megaMyIME 私有服务器与双端互通配置持久化。
 *
 * 隐私保证：
 * - 仅在用户主动点击「更新词库」或明确开启「双端互通开关」时才访问用户自己的私有服务器；
 * - 绝不上传任何按键事件或输入上下文，仅同步 Rime 导出的个人词库快照。
 */
class MegaServerConfig(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var packBaseUrl: String
        get() = prefs.getString(KEY_PACK_URL, DEFAULT_PACK_URL) ?: DEFAULT_PACK_URL
        set(value) = prefs.edit().putString(KEY_PACK_URL, value.trim().trimEnd('/')).apply()

    var syncBaseUrl: String
        get() = prefs.getString(KEY_SYNC_URL, DEFAULT_SYNC_URL) ?: DEFAULT_SYNC_URL
        set(value) = prefs.edit().putString(KEY_SYNC_URL, value.trim().trimEnd('/')).apply()

    var syncToken: String
        get() = prefs.getString(KEY_SYNC_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SYNC_TOKEN, value.trim()).apply()

    var deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, DEFAULT_DEVICE_ID) ?: DEFAULT_DEVICE_ID
        set(value) = prefs.edit().putString(KEY_DEVICE_ID, value.trim()).apply()

    /** 双端词库互通总开关（默认关闭，开启后才允许与服务器交换个人词库） */
    var syncEnabled: Boolean
        get() = prefs.getBoolean(KEY_SYNC_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_SYNC_ENABLED, value).apply()

    /** 仅在 WiFi 下自动检查热词更新 */
    var wifiOnlyUpdate: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    var installedModelSha256: String
        get() = prefs.getString(KEY_MODEL_SHA, "") ?: ""
        set(value) = prefs.edit().putString(KEY_MODEL_SHA, value).apply()

    var installedDeltaSha256: String
        get() = prefs.getString(KEY_DELTA_SHA, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DELTA_SHA, value).apply()

    var installedVersion: String
        get() = prefs.getString(KEY_VERSION, "") ?: ""
        set(value) = prefs.edit().putString(KEY_VERSION, value).apply()

    companion object {
        private const val PREFS_NAME = "megamyime_cloud_prefs"
        private const val KEY_PACK_URL = "pack_base_url"
        private const val KEY_SYNC_URL = "sync_base_url"
        private const val KEY_SYNC_TOKEN = "sync_token"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_SYNC_ENABLED = "sync_enabled"
        private const val KEY_WIFI_ONLY = "wifi_only_update"
        private const val KEY_MODEL_SHA = "installed_model_sha256"
        private const val KEY_DELTA_SHA = "installed_delta_sha256"
        private const val KEY_VERSION = "installed_version"

        const val DEFAULT_PACK_URL = "https://study.megarecharge.org/rime"
        const val DEFAULT_SYNC_URL = "https://study.megarecharge.org/rime-sync"
        const val DEFAULT_DEVICE_ID = "android-phone"
    }
}
