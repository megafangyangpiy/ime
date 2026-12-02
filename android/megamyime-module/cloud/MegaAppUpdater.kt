package com.osfans.trime.mega.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.osfans.trime.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * megaMyIME 应用内自更新器（直接检查私有服务器 manifest.json 并下载安装最新 APK）。
 *
 * 无需打开浏览器手动下载，全程通过 SHA256 校验保证安装包完整安全。
 */
class MegaAppUpdater(
    private val config: MegaServerConfig,
) {
    data class CheckResult(
        val hasUpdate: Boolean,
        val currentVersionName: String,
        val currentVersionCode: Int,
        val remoteVersionName: String,
        val remoteVersionCode: Int,
        val apkUrl: String,
        val apkBytes: Long,
        val apkSha256: String,
        val message: String,
    )

    suspend fun checkUpdate(): CheckResult = withContext(Dispatchers.IO) {
        val baseUrl = config.packBaseUrl.trimEnd('/')
        val manifestText = httpGetText("$baseUrl/manifest.json")
        val manifest = JSONObject(manifestText)
        val clients = manifest.optJSONObject("clients")
        val appInfo = clients?.optJSONObject("android_megamyime")
            ?: return@withContext CheckResult(
                hasUpdate = false,
                currentVersionName = BuildConfig.VERSION_NAME,
                currentVersionCode = BuildConfig.VERSION_CODE,
                remoteVersionName = BuildConfig.VERSION_NAME,
                remoteVersionCode = BuildConfig.VERSION_CODE,
                apkUrl = "",
                apkBytes = 0L,
                apkSha256 = "",
                message = "服务器尚未发布新版 APK",
            )

        val remoteCode = appInfo.optInt("version_code", 0)
        val remoteName = appInfo.optString("version_name", manifest.optString("version", ""))
        val relPath = appInfo.optString("path", "megaMyIME.apk")
        val apkBytes = appInfo.optLong("bytes", 0L)
        val apkSha = appInfo.optString("sha256", "")
        val hasUpdate = remoteCode > BuildConfig.VERSION_CODE

        val msg = if (hasUpdate) {
            "发现新版本 v$remoteName（当前 v${BuildConfig.VERSION_NAME}）"
        } else {
            "当前已是最新版本 v${BuildConfig.VERSION_NAME}"
        }

        CheckResult(
            hasUpdate = hasUpdate,
            currentVersionName = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
            remoteVersionName = remoteName,
            remoteVersionCode = remoteCode,
            apkUrl = "$baseUrl/$relPath",
            apkBytes = apkBytes,
            apkSha256 = apkSha,
            message = msg,
        )
    }

    suspend fun downloadApk(
        context: Context,
        check: CheckResult,
        onProgress: (percent: Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        require(check.apkUrl.isNotBlank()) { "下载地址为空" }
        val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val partFile = File(updateDir, "megaMyIME.apk.part")
        val finalFile = File(updateDir, "megaMyIME.apk")

        val conn = (URL(check.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "megaMyIME-Updater/2.0")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("下载失败：HTTP ${conn.responseCode}")
            }
            val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else check.apkBytes
            var read = 0L
            var lastPct = -1
            val buf = ByteArray(65536)
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(partFile).use { output ->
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

        if (check.apkSha256.isNotBlank()) {
            val actual = sha256(partFile)
            if (!actual.equals(check.apkSha256, ignoreCase = true)) {
                partFile.delete()
                throw IllegalStateException("安装包完整性校验失败，请重试")
            }
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        finalFile
    }

    /**
     * 拉起系统安装器安装已下载的 APK；若尚未授予「安装未知应用」权限，先引导到系统授权开关。
     * 返回 true 表示已拉起安装器，false 表示已跳转授权页（授权后再点一次安装即可）。
     */
    fun launchInstall(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }

    private fun httpGetText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "megaMyIME-Updater/2.0")
        }
        return try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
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
