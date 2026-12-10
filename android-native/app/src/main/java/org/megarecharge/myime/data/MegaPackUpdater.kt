package org.megarecharge.myime.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.megarecharge.myime.engine.MegaRimeEngine
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * megaMyIME 极速分层词库与语法模型下载器：
 * - 国内高速镜像（CNB 4~5 MB/s）优先 + 自有服务器自动回退；
 * - 支持 HTTP Range 断点续传与实时网速显示；
 * - 基础词库（~26MB，数秒可用）与 373M 语法模型完全解耦。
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

    /** 安装/更新基础词库与每日热词（约 26MB 首次，日常热词 <5KB，装完即可打中文）。 */
    suspend fun updateDictAndHotwords(
        onProgress: (stage: String, percent: Int) -> Unit = { _, _ -> },
    ): UpdateResult = withContext(Dispatchers.IO) {
        val userDir = engine.userDir.apply { mkdirs() }
        engine.ensureInstallationYaml(prefs.deviceId)

        onProgress("检查词库版本...", 5)
        val baseUrl = prefs.packBaseUrl.trimEnd('/')
        val manifest = runCatching { JSONObject(httpGetText("$baseUrl/manifest.json")) }.getOrNull()
        val version = manifest?.optString("version", "").orEmpty()
        val hotwordCount = manifest?.optInt("hotword_count", 0) ?: 0
        val layers = manifest?.optJSONObject("layers")
        val deltaObj = layers?.optJSONObject("delta")
        val hotObj = layers?.optJSONObject("hotwords")

        var changed = false

        // 1. 首次下载完整 50万+ 万象词库：优先从 CNB 高速镜像拉取 26MB 万象 Base（约 5 秒）
        if (!engine.hasFullDictReady()) {
            val baseZip = File(userDir, ".mega-base.zip.part")
            val deltaUrl = deltaObj?.optString("path")?.takeIf { it.isNotBlank() }?.let { "$baseUrl/$it" }
            val urls = buildList {
                add(MegaPrefs.CNB_BASE_ZIP_URL)
                if (deltaUrl != null) add(deltaUrl)
            }
            try {
                downloadWithResume(urls, baseZip, 26_200_000L) { pct, speed ->
                    val sp = if (speed.isNotEmpty()) " · $speed" else ""
                    onProgress("下载基础词库 $pct%$sp", 10 + (pct * 55) / 100)
                }
                onProgress("解压基础词库...", 68)
                safeExtractZip(baseZip, userDir)
                prefs.installedBaseTag = version.ifBlank { "cnb" }
                changed = true
            } finally {
                baseZip.delete()
            }
        }

        // 2. 叠加自有服务器最新每日热词（~1.5 KB，瞬间完成）
        if (hotObj != null) {
            val hotPath = hotObj.optString("path", "")
            val hotSha = hotObj.optString("sha256", "")
            if (hotPath.isNotBlank() && (prefs.installedDeltaSha256 != hotSha || !File(userDir, "dicts/hot.dict.yaml").isFile)) {
                val hotZip = File(userDir, ".mega-hot.zip.part")
                try {
                    onProgress("同步每日热词...", 74)
                    downloadWithResume(listOf("$baseUrl/$hotPath"), hotZip, hotObj.optLong("bytes", 0L)) { _, _ -> }
                    safeExtractZip(hotZip, userDir)
                    injectHotDictImport(userDir)
                    prefs.installedDeltaSha256 = hotSha
                    prefs.installedDictVersion = version
                    changed = true
                } catch (_: Exception) {
                    // 热词失败不影响基础词库使用
                } finally {
                    hotZip.delete()
                }
            }
        }

        // 3. 仅在词库/热词有变动或尚未编译完成时才重写配置并部署，避免无变动时误触发重编译
        if (changed || !engine.hasFullCompiledBuild() || !engine.isStarted) {
            engine.writeLocalOverrides(prefs, includeFullWanxiang = true)
            onProgress(
                if (engine.hasFullCompiledBuild()) "正在增量更新热词..." else "正在编译完整词库（首次约 30~60 秒）...",
                85,
            )
            val isT9 = prefs.layoutMode == KeyboardLayoutMode.T9_9
            val ok = engine.deploy(
                isT9 = isT9,
                prefs = prefs,
                includeFullWanxiang = true,
                wipeBuildFirst = false,
            )
            onProgress(if (ok) "完整词库已就绪" else "已就绪", 100)
            UpdateResult(
                updated = true,
                version = version.ifBlank { "已安装" },
                hotwordCount = hotwordCount,
                message = if (hotwordCount > 0) "已更新（热词 $hotwordCount 条）" else "完整词库已就绪",
            )
        } else {
            onProgress("完整词库已是最新", 100)
            UpdateResult(false, version, hotwordCount, "完整词库已是最新")
        }
    }

    /** 独立下载 373M LTS 语法模型（CNB 高速镜像优先 + HTTP Range 断点续传）。 */
    suspend fun updateGramModel(
        onProgress: (stage: String, percent: Int) -> Unit = { _, _ -> },
    ): UpdateResult = withContext(Dispatchers.IO) {
        val userDir = engine.userDir.apply { mkdirs() }
        engine.ensureInstallationYaml(prefs.deviceId)

        onProgress("检查语法模型...", 3)
        val baseUrl = prefs.packBaseUrl.trimEnd('/')
        val manifest = runCatching { JSONObject(httpGetText("$baseUrl/manifest.json")) }.getOrNull()
        val version = manifest?.optString("version", "").orEmpty()
        val modelObj = manifest?.optJSONObject("layers")?.optJSONObject("model")
        val expectedSha = modelObj?.optString("sha256", "").orEmpty()
        val expectedBytes = modelObj?.optLong("bytes", 390_786_092L) ?: 390_786_092L
        val ownRel = modelObj?.optString("path", "model/wanxiang-lts-zh-hans.gram") ?: "model/wanxiang-lts-zh-hans.gram"

        val modelFile = File(userDir, "wanxiang-lts-zh-hans.gram")
        val alreadyOk = modelFile.isFile && modelFile.length() > 100_000_000L && (
            expectedSha.isBlank() ||
                prefs.installedModelSha256 == expectedSha ||
                sha256(modelFile) == expectedSha
            )
        if (alreadyOk) {
            if (expectedSha.isNotBlank()) prefs.installedModelSha256 = expectedSha
            onProgress("语法模型已是最新", 100)
            return@withContext UpdateResult(false, version, 0, "语法模型已是最新")
        }

        val partFile = File(userDir, "wanxiang-lts-zh-hans.gram.part")
        val partShaFile = File(userDir, "wanxiang-lts-zh-hans.gram.part.sha")
        if (expectedSha.isNotBlank()) {
            val savedPartSha = if (partShaFile.isFile) runCatching { partShaFile.readText(Charsets.UTF_8).trim() }.getOrDefault("") else ""
            if (partFile.isFile && savedPartSha != expectedSha) {
                // 上游语法模型已更新版本：清理旧版残留 .part，防止新旧版本错位拼接导致校验失败
                partFile.delete()
            }
            runCatching { partShaFile.writeText(expectedSha, Charsets.UTF_8) }
        }
        val urls = listOf(
            MegaPrefs.CNB_MODEL_URL,
            "$baseUrl/$ownRel",
        )
        downloadWithResume(urls, partFile, expectedBytes) { pct, speed ->
            val sp = if (speed.isNotEmpty()) " · $speed" else ""
            onProgress("下载语法模型 $pct%$sp", 5 + (pct * 80) / 100)
        }

        onProgress("校验语法模型...", 88)
        if (expectedSha.isNotBlank()) {
            val actual = sha256(partFile)
            if (!actual.equals(expectedSha, ignoreCase = true)) {
                partFile.delete()
                partShaFile.delete()
                throw IllegalStateException("文件校验失败，已清理残留，请重新点击下载")
            }
            prefs.installedModelSha256 = expectedSha
        }

        if (modelFile.exists()) modelFile.delete()
        if (!partFile.renameTo(modelFile)) {
            partFile.copyTo(modelFile, overwrite = true)
            partFile.delete()
        }
        partShaFile.delete()

        if (engine.hasDictReady()) {
            onProgress("加载语法模型...", 94)
            val isT9 = prefs.layoutMode == KeyboardLayoutMode.T9_9
            engine.deploy(isT9 = isT9, prefs = prefs)
        }
        onProgress("语法模型已就绪", 100)
        UpdateResult(true, version, 0, "语法模型已就绪")
    }

    /** 将 dicts/hot 注入 wanxiang.dict.yaml 的 import_tables（若尚未注入）。 */
    private fun injectHotDictImport(userDir: File) {
        val dictFile = File(userDir, "wanxiang.dict.yaml")
        if (!dictFile.isFile) return
        val txt = dictFile.readText(Charsets.UTF_8)
        if ("dicts/hot" in txt) return
        val idx = txt.indexOf("import_tables:")
        if (idx < 0) return
        val endLine = txt.indexOf('\n', idx)
        if (endLine < 0) return
        val updated = txt.substring(0, endLine + 1) + "  - dicts/hot\n" + txt.substring(endLine + 1)
        dictFile.writeText(updated, Charsets.UTF_8)
    }

    private fun safeExtractZip(zipFile: File, dstDir: File) {
        val canonical = dstDir.canonicalPath + File.separator
        // 先检测是否所有条目都在同一个顶层目录下（如 rime-wanxiang-base/）
        val allNames = ArrayList<String>()
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                val n = e.name.replace('\\', '/').trimStart('/')
                if (n.isNotBlank()) allNames += n
                zis.closeEntry()
            }
        }
        val tops = allNames.map { it.substringBefore('/') }.toSet()
        val stripPrefix = if (tops.size == 1 && allNames.all { '/' in it }) tops.first() + "/" else null

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            val buf = ByteArray(65536)
            while (true) {
                val entry = zis.nextEntry ?: break
                var name = entry.name.replace('\\', '/').trimStart('/')
                if (stripPrefix != null && name.startsWith(stripPrefix)) {
                    name = name.removePrefix(stripPrefix)
                }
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
        val conn = openFollowRedirects(urlStr, 0L, 12_000, 15_000)
        return try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** 多镜像自动回退 + HTTP Range 断点续传 + 自动重试 + 实时网速计算。 */
    private fun downloadWithResume(
        urls: List<String>,
        dest: File,
        expectedBytes: Long,
        onProgress: (percent: Int, speedText: String) -> Unit,
    ) {
        var lastError: Exception? = null
        for (url in urls) {
            for (attempt in 1..3) {
                try {
                    downloadSingleAttempt(url, dest, expectedBytes, onProgress)
                    return
                } catch (e: Exception) {
                    lastError = e
                    // 若服务器返回 416（本地 part 超过远端大小），清空重下
                    if (e.message?.contains("416") == true) {
                        dest.delete()
                    }
                }
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    private fun downloadSingleAttempt(
        urlStr: String,
        dest: File,
        expectedBytes: Long,
        onProgress: (percent: Int, speedText: String) -> Unit,
    ) {
        val existing = if (dest.isFile) dest.length() else 0L
        if (expectedBytes > 0 && existing == expectedBytes) {
            onProgress(100, "")
            return
        }
        if (expectedBytes > 0 && existing > expectedBytes) {
            dest.delete()
        }
        val resumeFrom = if (dest.isFile) dest.length() else 0L
        val conn = openFollowRedirects(urlStr, resumeFrom, 15_000, 45_000)
        try {
            val code = conn.responseCode
            if (code == 416) throw IllegalStateException("HTTP 416")
            if (code !in 200..299) throw IllegalStateException("HTTP $code")

            val isPartial = code == HttpURLConnection.HTTP_PARTIAL && resumeFrom > 0L
            val contentLen = conn.contentLengthLong
            val total = when {
                isPartial && contentLen > 0 -> resumeFrom + contentLen
                contentLen > 0 -> contentLen
                else -> expectedBytes
            }

            var written = if (isPartial) resumeFrom else 0L
            var lastReportTs = System.currentTimeMillis()
            var bytesSinceReport = 0L
            var lastPct = -1
            val buf = ByteArray(131072) // 128KB 缓冲，提升高速网络吞吐

            BufferedInputStream(conn.inputStream, 131072).use { input ->
                RandomAccessFile(dest, "rw").use { raf ->
                    if (isPartial) {
                        raf.seek(resumeFrom)
                    } else {
                        raf.setLength(0L)
                    }
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        written += n
                        bytesSinceReport += n

                        val now = System.currentTimeMillis()
                        val elapsed = now - lastReportTs
                        val pct = if (total > 0) ((written * 100) / total).toInt().coerceIn(0, 100) else 0
                        if (elapsed >= 500 || pct != lastPct) {
                            val speed = if (elapsed >= 250) formatSpeed(bytesSinceReport * 1000L / elapsed) else ""
                            if (elapsed >= 500) {
                                lastReportTs = now
                                bytesSinceReport = 0L
                            }
                            lastPct = pct
                            onProgress(pct, speed)
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** 手动处理跨协议/跨域 301/302/307/308 重定向（HttpURLConnection 默认不跨域名或协议透传 Range）。 */
    private fun openFollowRedirects(
        startUrl: String,
        resumeFrom: Long,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        var current = startUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "megaMyIME/3.1")
                setRequestProperty("Accept-Encoding", "identity")
                if (resumeFrom > 0L) {
                    setRequestProperty("Range", "bytes=$resumeFrom-")
                }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("重定向地址为空")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    private fun formatSpeed(bytesPerSec: Long): String = when {
        bytesPerSec >= 1024 * 1024 -> String.format("%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024 -> "${bytesPerSec / 1024} KB/s"
        else -> "$bytesPerSec B/s"
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(131072)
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
