package org.megarecharge.myime.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.megarecharge.myime.engine.MegaRimeEngine
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * megaMyIME 分层增量词库与 373M 语法模型更新器（零依赖标准库）。
 */
class MegaPackUpdater(
    private val prefs: MegaPrefs,
    private val engine: MegaRimeEngine,
) {
    data class UpdateResult(
        val updated: Boolean,
        val version: String,
        val hotwordCount: Int,
        val message: String,
    )

    suspend fun checkAndUpdate(
        onProgress: (stage: String, percent: Int) -> Unit = { _, _ -> },
    ): UpdateResult = withContext(Dispatchers.IO) {
        val userDir = engine.userDir.apply { mkdirs() }
        ensureInstallationYaml(userDir)

        onProgress("正在检查服务器词库清单...", 5)
        val baseUrl = prefs.packBaseUrl.trimEnd('/')
        val manifest = JSONObject(httpGetText("$baseUrl/manifest.json"))
        val version = manifest.optString("version", "")
        val hotwordCount = manifest.optInt("hotword_count", 0)
        val layers = manifest.getJSONObject("layers")

        var changed = false

        // 1. 373M 语法模型（仅首次或 SHA256 变化时下载）
        val modelObj = layers.optJSONObject("model")
        if (modelObj != null) {
            val relPath = modelObj.getString("path")
            val expectedSha = modelObj.getString("sha256")
            val totalBytes = modelObj.optLong("bytes", 0L)
            val modelFile = File(userDir, File(relPath).name)

            val ok = modelFile.isFile && (
                prefs.installedModelSha256 == expectedSha || sha256(modelFile) == expectedSha
                )
            if (ok) {
                prefs.installedModelSha256 = expectedSha
            } else {
                val part = File(userDir, "${modelFile.name}.part")
                downloadWithProgress("$baseUrl/$relPath", part, totalBytes) { pct ->
                    onProgress("首次下载 373M 语法模型 ($pct%)...", 10 + pct / 2)
                }
                if (sha256(part) != expectedSha) {
                    part.delete()
                    throw IllegalStateException("语法模型 SHA256 校验失败，请重试")
                }
                if (!part.renameTo(modelFile)) {
                    part.copyTo(modelFile, overwrite = true)
                    part.delete()
                }
                prefs.installedModelSha256 = expectedSha
                changed = true
            }
        }

        // 2. 夜间词库 + 今日热词增量包（~25MB，秒级完成）
        val deltaObj = layers.optJSONObject("delta")
        if (deltaObj != null) {
            val relPath = deltaObj.getString("path")
            val expectedSha = deltaObj.getString("sha256")
            val totalBytes = deltaObj.optLong("bytes", 0L)
            val needDelta = prefs.installedDeltaSha256 != expectedSha || !File(userDir, "wanxiang.schema.yaml").isFile

            if (needDelta) {
                val tmpZip = File(userDir, ".mega-delta.zip.part")
                try {
                    downloadWithProgress("$baseUrl/$relPath", tmpZip, totalBytes) { pct ->
                        onProgress("下载最新词库与热词 ($pct%)...", 62 + pct / 5)
                    }
                    if (sha256(tmpZip) != expectedSha) {
                        throw IllegalStateException("词库增量包校验失败")
                    }
                    onProgress("正在解压词库与简体方案...", 85)
                    safeExtractZip(tmpZip, userDir)
                    prefs.installedDeltaSha256 = expectedSha
                    prefs.installedDictVersion = version
                    changed = true
                } finally {
                    tmpZip.delete()
                }
            }
        }

        if (changed || !engine.isStarted) {
            onProgress("正在编译词库与加载语法模型（首次约 30~60 秒）...", 92)
            val targetSchema = if (prefs.layoutMode == KeyboardLayoutMode.T9_9) "wanxiang_t9" else "wanxiang"
            engine.deploy(targetSchema)
            onProgress("部署完成，已就绪", 100)
            UpdateResult(true, version, hotwordCount, "已更新至 $version（热词 $hotwordCount 条）")
        } else {
            onProgress("词库已是最新", 100)
            UpdateResult(false, version, hotwordCount, "当前词库已是最新（$version）")
        }
    }

    private fun ensureInstallationYaml(userDir: File) {
        val inst = File(userDir, "installation.yaml")
        if (inst.isFile) return
        val syncDir = File(userDir, "sync").absolutePath
        inst.writeText(
            """
            distribution_code_name: megaMyIME
            distribution_name: "megaMyIME"
            installation_id: "${prefs.deviceId}"
            sync_dir: "$syncDir"
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
    }

    private fun safeExtractZip(zipFile: File, dstDir: File) {
        val canonical = dstDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            val buf = ByteArray(65536)
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (entry.isDirectory || name.isBlank()) {
                    zis.closeEntry()
                    continue
                }
                val top = name.substringBefore('/')
                if (top in PROTECTED_TOP || top.endsWith(".userdb")) {
                    zis.closeEntry()
                    continue
                }
                val target = File(dstDir, name)
                if (!target.canonicalPath.startsWith(canonical)) {
                    zis.closeEntry()
                    continue
                }
                if (name == "custom_phrase.txt" && target.isFile) {
                    zis.closeEntry()
                    continue
                }
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { out ->
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
                zis.closeEntry()
            }
        }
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

    private fun downloadWithProgress(urlStr: String, dest: File, expectedBytes: Long, onPercent: (Int) -> Unit) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "megaMyIME/3.0")
        }
        try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else expectedBytes
            var read = 0L
            var lastPct = -1
            val buf = ByteArray(65536)
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = ((read * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onPercent(pct)
                            }
                        }
                    }
                }
            }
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

    companion object {
        private val PROTECTED_TOP = setOf("build", "sync", "installation.yaml")
    }
}
