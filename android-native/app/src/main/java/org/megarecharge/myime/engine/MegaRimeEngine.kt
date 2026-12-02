package org.megarecharge.myime.engine

import android.content.Context
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Rime
import com.osfans.trime.core.RimeResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.megarecharge.myime.BuildConfig
import java.io.File
import java.util.concurrent.Executors

/**
 * megaMyIME 单线程安全 Rime 引擎封装。
 *
 * 严格单线程调度所有 librime JNI 调用（杜绝多线程崩溃），并负责：
 * - 启动与热部署（自动锁定万象简体中文与上下文纠歧选项）；
 * - 26 键（wanxiang）与九宫格（wanxiang_t9）瞬时切换；
 * - 候选获取、选词、删除词条、用户词典同步。
 */
class MegaRimeEngine(context: Context) {
    private val appCtx = context.applicationContext
    private val rimeDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mega-rime-engine").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    val sharedDir: File = File(appCtx.filesDir, "rime_shared").apply { mkdirs() }
    val userDir: File = File(appCtx.filesDir, "rime_user").apply { mkdirs() }

    @Volatile
    var isStarted: Boolean = false
        private set

    @Volatile
    var currentSchemaId: String = "wanxiang"
        private set

    fun hasDictReady(): Boolean =
        File(userDir, "wanxiang.schema.yaml").isFile &&
            File(userDir, "wanxiang-lts-zh-hans.gram").isFile

    suspend fun ensureStarted(fullCheck: Boolean = false) = withContext(rimeDispatcher) {
        if (isStarted && !fullCheck) return@withContext
        if (isStarted) {
            runCatching { Rime.exitRime() }
            isStarted = false
        }
        Rime.startupRime(
            sharedDir.absolutePath,
            userDir.absolutePath,
            BuildConfig.VERSION_NAME,
            fullCheck,
        )
        isStarted = true
        applyDefaultSimplifiedOptions()
    }

    suspend fun deploy(targetSchema: String = currentSchemaId) = withContext(rimeDispatcher) {
        if (isStarted) {
            runCatching { Rime.exitRime() }
            isStarted = false
        }
        Rime.startupRime(
            sharedDir.absolutePath,
            userDir.absolutePath,
            BuildConfig.VERSION_NAME,
            true,
        )
        isStarted = true
        Rime.selectRimeSchemas(arrayOf("wanxiang", "wanxiang_t9"))
        if (Rime.selectRimeSchema(targetSchema)) {
            currentSchemaId = targetSchema
        }
        applyDefaultSimplifiedOptions()
    }

    suspend fun switchSchema(schemaId: String) = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        if (currentSchemaId == schemaId) return@withContext
        Rime.clearRimeComposition()
        if (Rime.selectRimeSchema(schemaId)) {
            currentSchemaId = schemaId
            applyDefaultSimplifiedOptions()
        }
    }

    private fun applyDefaultSimplifiedOptions() {
        runCatching {
            Rime.setRimeOption("ascii_mode", false)
            Rime.setRimeOption("s2s", true)
            Rime.setRimeOption("s2t", false)
            Rime.setRimeOption("context_reorder", true)
            Rime.setRimeOption("abbrev", true)
        }
    }

    suspend fun processKey(keycode: Int, mask: Int = 0): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        val handled = Rime.processRimeKey(keycode, mask)
        readSnapshot(handled)
    }

    suspend fun selectCandidate(index: Int): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        val handled = Rime.selectRimeCandidate(index, true)
        readSnapshot(handled)
    }

    suspend fun deleteCandidate(index: Int): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        val handled = Rime.deleteRimeCandidate(index, true)
        readSnapshot(handled)
    }

    suspend fun commitComposition(): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        val handled = Rime.commitRimeComposition()
        readSnapshot(handled)
    }

    suspend fun clearComposition(): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        Rime.clearRimeComposition()
        readSnapshot(true)
    }

    suspend fun syncUserData(): Boolean = withContext(rimeDispatcher) {
        if (!isStarted) ensureStarted(false)
        Rime.syncRimeUserData()
    }

    private fun readSnapshot(handled: Boolean): EngineSnapshot {
        val resp: RimeResponse = Rime.getRimeResponse(false)
        val rawInput = runCatching { Rime.getRimeRawInput() }.getOrDefault("")
        val extraCandidates: Array<CandidateProto> =
            if (resp.candidates.candidates.size < 24 && rawInput.isNotEmpty()) {
                runCatching { Rime.getRimeCandidates(0, 32) }.getOrDefault(resp.candidates.candidates)
            } else {
                resp.candidates.candidates
            }
        return EngineSnapshot(
            handled = handled,
            commitText = resp.commit.text,
            preedit = resp.composition.preedit.orEmpty(),
            rawInput = rawInput,
            candidates = extraCandidates.toList(),
            isComposing = resp.status.isComposing || rawInput.isNotEmpty(),
        )
    }

    data class EngineSnapshot(
        val handled: Boolean,
        val commitText: String?,
        val preedit: String,
        val rawInput: String,
        val candidates: List<CandidateProto>,
        val isComposing: Boolean,
    )

    companion object {
        const val KEY_BACKSPACE = 0xff08
        const val KEY_RETURN = 0xff0d
        const val KEY_ESCAPE = 0xff1b
        const val KEY_SPACE = 0x0020
    }
}
