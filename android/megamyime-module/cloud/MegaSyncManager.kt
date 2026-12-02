package com.osfans.trime.mega.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * megaMyIME 私有双端词库互通管理器。
 *
 * 严格遵守「互通开关」：
 * - 当 config.syncEnabled == false（且非 force 手动触发）时直接返回，零网络请求；
 * - 同步流程完全依赖 Rime 原生文本快照合并机制：
 *   1. 调用 Rime.syncUserData() 导出本机 sync/<deviceId>/*.userdb.txt；
 *   2. 上传本机快照与个人固定短语 custom_phrase.txt 至私有服务器；
 *   3. 拉取其他设备（如 win-pc）的快照至本地 sync/<otherId>/；
 *   4. 若有新快照，再次调用 Rime.syncUserData() 完成无冲突合并。
 */
class MegaSyncManager(
    private val config: MegaServerConfig,
    private val rimeUserDir: File,
    private val onRimeSyncRequested: suspend () -> Boolean,
) {
    data class SyncResult(
        val skipped: Boolean,
        val uploaded: Int,
        val downloaded: Int,
        val message: String,
    )

    private data class RemoteFile(val path: String, val mtime: Long, val sha256: String)

    suspend fun syncNow(force: Boolean = false): SyncResult = withContext(Dispatchers.IO) {
        if (!force && !config.syncEnabled) {
            return@withContext SyncResult(
                skipped = true,
                uploaded = 0,
                downloaded = 0,
                message = "双端互通开关已关闭",
            )
        }
        val token = config.syncToken
        if (token.isBlank()) {
            throw IllegalStateException("请先在设置中填写服务器同步 Token")
        }

        val deviceId = config.deviceId
        val syncBase = config.syncBaseUrl.trimEnd('/')

        // 1. 导出本机最新词库快照
        onRimeSyncRequested()

        // 2. 拉取服务端清单
        val listJson = JSONObject(apiGetText("$syncBase/api/sync/list", token))
        val remoteArr = listJson.optJSONArray("files")
        val remoteMap = HashMap<String, RemoteFile>()
        if (remoteArr != null) {
            for (i in 0 until remoteArr.length()) {
                val item = remoteArr.getJSONObject(i)
                val p = item.getString("path")
                remoteMap[p] = RemoteFile(p, item.optLong("mtime", 0L), item.optString("sha256", ""))
            }
        }

        // 3. 上传本机 sync/<deviceId>/*
        var uploaded = 0
        val localDevDir = File(File(rimeUserDir, "sync"), deviceId)
        if (localDevDir.isDirectory) {
            localDevDir.listFiles()?.filter { it.isFile }?.forEach { file ->
                val rel = "sync/$deviceId/${file.name}"
                val digest = sha256(file)
                if (remoteMap[rel]?.sha256 != digest) {
                    apiPutBytes(
                        urlStr = "$syncBase/api/sync/file/${encodeRelPath(rel)}",
                        token = token,
                        data = file.readBytes(),
                        mtimeSec = file.lastModified() / 1000L,
                    )
                    uploaded++
                }
            }
        }

        // 4. 双向同步个人短语 custom_phrase.txt（新者优先）
        val phraseLocal = File(rimeUserDir, "custom_phrase.txt")
        val phraseRemote = remoteMap["shared/custom_phrase.txt"]
        if (phraseLocal.isFile) {
            val localSha = sha256(phraseLocal)
            val localMt = phraseLocal.lastModified() / 1000L
            if (phraseRemote == null || (phraseRemote.sha256 != localSha && localMt >= phraseRemote.mtime)) {
                apiPutBytes(
                    urlStr = "$syncBase/api/sync/file/shared/custom_phrase.txt",
                    token = token,
                    data = phraseLocal.readBytes(),
                    mtimeSec = localMt,
                )
                uploaded++
            } else if (phraseRemote.sha256 != localSha && phraseRemote.mtime > localMt) {
                val bytes = apiGetBytes("$syncBase/api/sync/file/shared/custom_phrase.txt", token)
                phraseLocal.writeBytes(bytes)
                phraseLocal.setLastModified(phraseRemote.mtime * 1000L)
            }
        } else if (phraseRemote != null) {
            val bytes = apiGetBytes("$syncBase/api/sync/file/shared/custom_phrase.txt", token)
            phraseLocal.writeBytes(bytes)
        }

        // 5. 拉取其他设备的同步快照（如 win-pc）
        var downloaded = 0
        for ((rel, info) in remoteMap) {
            if (!rel.startsWith("sync/")) continue
            val parts = rel.split('/')
            if (parts.size != 3 || parts[1] == deviceId) continue
            val target = File(File(File(rimeUserDir, "sync"), parts[1]), parts[2])
            if (target.isFile && sha256(target) == info.sha256) continue
            target.parentFile?.mkdirs()
            val bytes = apiGetBytes("$syncBase/api/sync/file/${encodeRelPath(rel)}", token)
            target.writeBytes(bytes)
            downloaded++
        }

        // 6. 合并其他设备词库进本机 userdb
        if (downloaded > 0) {
            onRimeSyncRequested()
        }

        SyncResult(
            skipped = false,
            uploaded = uploaded,
            downloaded = downloaded,
            message = "同步完成：上传 $uploaded 个，拉取合并 $downloaded 个",
        )
    }

    private fun encodeRelPath(rel: String): String =
        rel.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun apiGetText(urlStr: String, token: String): String =
        String(apiGetBytes(urlStr, token), Charsets.UTF_8)

    private fun apiGetBytes(urlStr: String, token: String): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("User-Agent", "megaMyIME-Android/1.0")
        }
        return try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("同步读取失败：HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun apiPutBytes(urlStr: String, token: String, data: ByteArray, mtimeSec: Long) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setFixedLengthStreamingMode(data.size)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("User-Agent", "megaMyIME-Android/1.0")
            setRequestProperty("X-File-Mtime", mtimeSec.toString())
        }
        try {
            conn.outputStream.use { it.write(data) }
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("同步上传失败：HTTP ${conn.responseCode}")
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
}
