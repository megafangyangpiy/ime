package org.megarecharge.myime.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.megarecharge.myime.engine.MegaRimeEngine
import org.megarecharge.myime.habit.MegaHabitEngine
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * megaMyIME 私有双端互通管理器（同步 Rime 词库快照 + 四层习惯大脑快照）。
 *
 * 严格遵循互通开关：关闭时不发起任何网络请求。
 */
class MegaSyncManager(
    private val prefs: MegaPrefs,
    private val engine: MegaRimeEngine,
    private val habitEngine: MegaHabitEngine,
) {
    data class SyncResult(val skipped: Boolean, val uploaded: Int, val downloaded: Int, val message: String)

    private data class RemoteFile(val path: String, val mtime: Long, val sha256: String)

    suspend fun syncNow(force: Boolean = false): SyncResult = withContext(Dispatchers.IO) {
        if (!force && !prefs.syncEnabled) {
            return@withContext SyncResult(true, 0, 0, "双端互通开关已关闭")
        }
        val token = prefs.syncToken
        if (token.isBlank()) throw IllegalStateException("请先填写服务器同步 Token")

        val deviceId = prefs.deviceId
        val syncBase = prefs.syncBaseUrl.trimEnd('/')
        val userDir = engine.userDir

        // 1. 导出 Rime 个人词库 + 导出本地四层习惯大脑快照
        if (engine.hasDictReady()) {
            engine.syncUserData()
        }
        val localDevDir = File(File(userDir, "sync"), deviceId).apply { mkdirs() }
        val habitFile = File(localDevDir, "mega_habits.json")
        habitFile.writeText(habitEngine.exportSnapshotJson(), Charsets.UTF_8)

        // 2. 拉取服务端同步文件清单
        val listJson = JSONObject(String(apiGetBytes("$syncBase/api/sync/list", token), Charsets.UTF_8))
        val remoteArr = listJson.optJSONArray("files")
        val remoteMap = HashMap<String, RemoteFile>()
        if (remoteArr != null) {
            for (i in 0 until remoteArr.length()) {
                val o = remoteArr.getJSONObject(i)
                val p = o.getString("path")
                remoteMap[p] = RemoteFile(p, o.optLong("mtime", 0L), o.optString("sha256", ""))
            }
        }

        // 3. 上传本机 sync 目录快照（含 userdb.txt 与 mega_habits.json）
        var uploaded = 0
        localDevDir.listFiles()?.filter { it.isFile }?.forEach { f ->
            val rel = "sync/$deviceId/${f.name}"
            if (remoteMap[rel]?.sha256 != sha256(f)) {
                apiPutBytes("$syncBase/api/sync/file/${encodeRel(rel)}", token, f.readBytes(), f.lastModified() / 1000L)
                uploaded++
            }
        }

        // 4. 双向同步固定短语 shared/custom_phrase.txt
        val phraseLocal = File(userDir, "custom_phrase.txt")
        val phraseRemote = remoteMap["shared/custom_phrase.txt"]
        if (phraseLocal.isFile) {
            val lSha = sha256(phraseLocal)
            val lMt = phraseLocal.lastModified() / 1000L
            if (phraseRemote == null || (phraseRemote.sha256 != lSha && lMt >= phraseRemote.mtime)) {
                apiPutBytes("$syncBase/api/sync/file/shared/custom_phrase.txt", token, phraseLocal.readBytes(), lMt)
                uploaded++
            } else if (phraseRemote.sha256 != lSha && phraseRemote.mtime > lMt) {
                phraseLocal.writeBytes(apiGetBytes("$syncBase/api/sync/file/shared/custom_phrase.txt", token))
                phraseLocal.setLastModified(phraseRemote.mtime * 1000L)
            }
        } else if (phraseRemote != null) {
            phraseLocal.writeBytes(apiGetBytes("$syncBase/api/sync/file/shared/custom_phrase.txt", token))
        }

        // 5. 拉取其他设备的 Rime 快照与习惯快照并合并
        var downloaded = 0
        var rimeMerged = false
        for ((rel, info) in remoteMap) {
            if (!rel.startsWith("sync/")) continue
            val parts = rel.split('/')
            if (parts.size != 3 || parts[1] == deviceId) continue
            val target = File(File(File(userDir, "sync"), parts[1]), parts[2])
            if (target.isFile && sha256(target) == info.sha256) continue
            target.parentFile?.mkdirs()
            val bytes = apiGetBytes("$syncBase/api/sync/file/${encodeRel(rel)}", token)
            target.writeBytes(bytes)
            downloaded++
            if (parts[2] == "mega_habits.json") {
                runCatching { habitEngine.mergeSnapshotJson(String(bytes, Charsets.UTF_8)) }
            } else {
                rimeMerged = true
            }
        }

        if (rimeMerged && engine.hasDictReady()) {
            engine.syncUserData()
        }
        habitEngine.dirtyForSync = false
        prefs.lastSyncTimeMs = System.currentTimeMillis()
        SyncResult(false, uploaded, downloaded, "云端同步完成：上传 $uploaded 个，合并 $downloaded 个")
    }

    /** 后台静默自动云端备份：仅当用户开启同步、填好 Token 且有新增个人词库变动（距上次同步 >= 5 分钟）时自动触发。 */
    suspend fun syncIfDue(minIntervalMs: Long = 5 * 60_000L) {
        if (!prefs.syncEnabled || prefs.syncToken.isBlank() || !habitEngine.dirtyForSync) return
        val now = System.currentTimeMillis()
        if (now - prefs.lastSyncTimeMs < minIntervalMs) return
        if (!autoSyncInFlight.compareAndSet(false, true)) return
        try {
            runCatching { syncNow(force = false) }
        } finally {
            autoSyncInFlight.set(false)
        }
    }

    private fun encodeRel(rel: String): String =
        rel.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun apiGetBytes(urlStr: String, token: String): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("User-Agent", "megaMyIME/3.0")
        }
        return try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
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
            setRequestProperty("User-Agent", "megaMyIME/3.0")
            setRequestProperty("X-File-Mtime", mtimeSec.toString())
        }
        try {
            conn.outputStream.use { it.write(data) }
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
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
        private val autoSyncInFlight = AtomicBoolean(false)
    }
}
