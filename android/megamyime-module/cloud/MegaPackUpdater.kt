package com.osfans.trime.mega.cloud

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
import java.util.zip.ZipInputStream

/**
 * megaMyIME 分层增量词库与语法模型更新器。
 *
 * 工作流：
 * 1. 拉取服务器 manifest.json；
 * 2. 比对 373MB 语法模型 SHA256 —— 未变化则直接跳过，仅首次安装下载；
 * 3. 比对 dicts-delta.zip SHA256 —— 有更新则下载并安全解压到 Rime 用户目录（绝不覆盖 *.userdb / sync / installation.yaml / 已有 custom_phrase.txt）；
 * 4. 回调触发 Rime.deploy() 完成生效。
 */
class MegaPackUpdater(
    private val config: MegaServerConfig,
    private val rimeUserDir: File,
    private val onDeployRequested: suspend () -> Unit,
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
        if (!rimeUserDir.exists()) rimeUserDir.mkdirs()
        ensureInstallationYaml()

        onProgress("正在检查服务器词库清单...", 5)
        val baseUrl = config.packBaseUrl.trimEnd('/')
        val manifestText = httpGetText("$baseUrl/manifest.json")
        val manifest = JSONObject(manifestText)
        val version = manifest.optString("version", "")
        val hotwordCount = manifest.optInt("hotword_count", 0)
        val layers = manifest.getJSONObject("layers")

        var changed = false

        // 1. 语法模型层（373MB，SHA256 匹配则跳过）
        val modelObj = layers.optJSONObject("model")
        if (modelObj != null) {
            val relPath = modelObj.getString("path")
            val expectedSha = modelObj.getString("sha256")
            val totalBytes = modelObj.optLong("bytes", 0L)
            val modelFile = File(rimeUserDir, File(relPath).name)

            val alreadyGood = modelFile.isFile && (
                config.installedModelSha256 == expectedSha ||
                    sha256(modelFile) == expectedSha
                )

            if (alreadyGood) {
                config.installedModelSha256 = expectedSha
            } else {
                val partFile = File(rimeUserDir, "${modelFile.name}.part")
                downloadWithProgress("$baseUrl/$relPath", partFile, totalBytes) { pct ->
                    onProgress("首次下载语法模型 ($pct%)...", 10 + pct / 2)
                }
                if (sha256(partFile) != expectedSha) {
                    partFile.delete()
                    throw IllegalStateException("语法模型 SHA256 校验失败，请重试")
                }
                if (!partFile.renameTo(modelFile)) {
                    partFile.copyTo(modelFile, overwrite = true)
                    partFile.delete()
                }
                config.installedModelSha256 = expectedSha
                changed = true
            }
        }

        // 2. 词库与热词增量层（~25MB，日常更新秒级完成）
        val deltaObj = layers.optJSONObject("delta")
        if (deltaObj != null) {
            val relPath = deltaObj.getString("path")
            val expectedSha = deltaObj.getString("sha256")
            val totalBytes = deltaObj.optLong("bytes", 0L)

            if (config.installedDeltaSha256 != expectedSha) {
                val tmpZip = File(rimeUserDir, ".mega-delta.zip.part")
                try {
                    downloadWithProgress("$baseUrl/$relPath", tmpZip, totalBytes) { pct ->
                        onProgress("正在下载最新词库与热词 ($pct%)...", 60 + pct / 5)
                    }
                    if (sha256(tmpZip) != expectedSha) {
                        throw IllegalStateException("词库增量包 SHA256 校验失败")
                    }
                    onProgress("正在解压词库与方案...", 85)
                    safeExtractZip(tmpZip, rimeUserDir)
                    config.installedDeltaSha256 = expectedSha
                    config.installedVersion = version
                    changed = true
                } finally {
                    tmpZip.delete()
                }
            }
        }

        if (changed) {
            onProgress("正在部署词库与模型（首次约需 30~90 秒）...", 92)
            onDeployRequested()
            onProgress("更新并部署完成", 100)
            UpdateResult(
                updated = true,
                version = version,
                hotwordCount = hotwordCount,
                message = "已更新至 $version（热词 $hotwordCount 条）",
            )
        } else {
            onProgress("已是最新版本", 100)
            UpdateResult(
                updated = false,
                version = version,
                hotwordCount = hotwordCount,
                message = "当前词库已是最新（$version）",
            )
        }
    }

    private fun ensureInstallationYaml() {
        val inst = File(rimeUserDir, "installation.yaml")
        if (inst.isFile) return
        val syncDir = File(rimeUserDir, "sync").absolutePath
        inst.writeText(
            """
            distribution_code_name: megaMyIME
            distribution_name: "megaMyIME"
            installation_id: "${config.deviceId}"
            sync_dir: "$syncDir"
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
    }

    private fun safeExtractZip(zipFile: File, dstDir: File) {
        val dstCanonical = dstDir.canonicalPath + File.separator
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
                if (!target.canonicalPath.startsWith(dstCanonical)) {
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
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode} fetching $urlStr")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadWithProgress(
        urlStr: String,
        dest: File,
        expectedBytes: Long,
        onPercent: (Int) -> Unit,
    ) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode} downloading $urlStr")
            }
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
        private const val USER_AGENT = "megaMyIME-Android/1.0"
        private val PROTECTED_TOP = setOf("build", "sync", "installation.yaml")
    }
}
