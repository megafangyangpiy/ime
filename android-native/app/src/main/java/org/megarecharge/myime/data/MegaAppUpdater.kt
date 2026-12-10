package org.megarecharge.myime.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.megarecharge.myime.BuildConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * megaMyIME 应用内自更新器（检查 manifest.json -> 下载校验 -> 拉起安装器覆盖升级）。
 */
class MegaAppUpdater(private val prefs: MegaPrefs) {
    data class CheckResult(
        val hasUpdate: Boolean,
        val currentVersionName: String,
        val remoteVersionName: String,
        val remoteVersionCode: Int,
        val apkUrl: String,
        val apkBytes: Long,
        val apkSha256: String,
        val message: String,
    )

    suspend fun checkUpdate(): CheckResult = withContext(Dispatchers.IO) {
        val baseUrl = prefs.packBaseUrl.trimEnd('/')
        val manifest = JSONObject(httpGetText("$baseUrl/manifest.json?t=${System.currentTimeMillis()}"))
        val appInfo = manifest.optJSONObject("clients")?.optJSONObject("android_megamyime")
            ?: return@withContext CheckResult(
                false, BuildConfig.VERSION_NAME, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
                "", 0L, "", "当前已是最新版本 v${BuildConfig.VERSION_NAME}",
            )

        val remoteCode = appInfo.optInt("version_code", 0)
        val remoteName = appInfo.optString("version_name", manifest.optString("version", ""))
        val relPath = appInfo.optString("path", "megaMyIME.apk")
        val apkBytes = appInfo.optLong("bytes", 0L)
        val apkSha = appInfo.optString("sha256", "")
        val hasUpdate = remoteCode > BuildConfig.VERSION_CODE

        CheckResult(
            hasUpdate = hasUpdate,
            currentVersionName = BuildConfig.VERSION_NAME,
            remoteVersionName = remoteName,
            remoteVersionCode = remoteCode,
            apkUrl = "$baseUrl/$relPath?v=$remoteCode",
            apkBytes = apkBytes,
            apkSha256 = apkSha,
            message = if (hasUpdate) "发现新版本 v$remoteName（当前 v${BuildConfig.VERSION_NAME}）" else "当前已是最新版本 v${BuildConfig.VERSION_NAME}",
        )
    }

    suspend fun downloadApk(context: Context, check: CheckResult, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            // 下载前实时拉取最新 manifest，防止页面停留期间发了新版导致旧 SHA256 校验失败
            val active = runCatching { checkUpdate() }.getOrDefault(check)
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val part = File(dir, "megaMyIME.apk.part")
            val finalFile = File(dir, "megaMyIME.apk")
            val conn = (URL(active.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "megaMyIME/3.0")
            }
            try {
                if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else active.apkBytes
                var read = 0L
                var lastPct = -1
                val buf = ByteArray(65536)
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(part).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            read += n
                            if (total > 0) {
                                val pct = ((read * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            if (active.apkSha256.isNotBlank() && !sha256(part).equals(active.apkSha256, ignoreCase = true)) {
                part.delete()
                throw IllegalStateException("安装包 SHA256 校验失败")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!part.renameTo(finalFile)) {
                part.copyTo(finalFile, overwrite = true)
                part.delete()
            }
            finalFile
        }

    fun launchInstall(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        return true
    }

    private fun httpGetText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "megaMyIME/3.0")
        }
        return try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(65536)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
