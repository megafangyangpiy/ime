package org.megarecharge.myime.engine

import android.content.Context
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Rime
import com.osfans.trime.core.RimeResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.megarecharge.myime.BuildConfig
import org.megarecharge.myime.data.FuzzyRule
import org.megarecharge.myime.data.MegaPrefs
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * megaMyIME 单线程安全 Rime 引擎封装。
 *
 * 关键保障：
 * - 所有 librime JNI 调用严格串行于单线程；
 * - deploy() / syncUserData() 监听 native DeployMessage，真正等待后台维护线程完成后才切换方案；
 * - 解耦基础词库就绪与 373M 语法模型就绪，词库下完即可立即打中文；
 * - 动态合并核心覆写（跨词上下文纠歧/简拼置前/拼写纠错/简体默认）与用户模糊音配置。
 */
class MegaRimeEngine(context: Context) {
    private val appCtx = context.applicationContext
    private val rimeDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mega-rime-engine").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val lifecycleMutex = Mutex()
    private val pendingDeploy = AtomicReference<CompletableDeferred<Boolean>?>(null)

    val sharedDir: File = File(appCtx.filesDir, "rime_shared").apply { mkdirs() }
    val userDir: File = File(appCtx.filesDir, "rime_user").apply { mkdirs() }

    @Volatile
    var isStarted: Boolean = false
        private set

    @Volatile
    var isDeploying: Boolean = false
        private set

    @Volatile
    var currentSchemaId: String = "wanxiang"
        private set

    @Volatile
    var lastDeployOk: Boolean = false
        private set

    init {
        Rime.onNativeMessage = { type, params ->
            // rime_jni.cc: type == 3 -> "deploy", params[0] in {"start", "success", "failure"}
            if (type == 3) {
                val state = params.firstOrNull()?.toString()
                when (state) {
                    "success" -> pendingDeploy.getAndSet(null)?.complete(true)
                    "failure" -> pendingDeploy.getAndSet(null)?.complete(false)
                }
            }
        }
    }

    /** 基础词库已就绪（无需等待 373M 语法模型，即可直接打中文）。 */
    fun hasDictReady(): Boolean = File(userDir, "wanxiang.schema.yaml").isFile

    /** 373M LTS 语法模型已就绪。 */
    fun hasGramModelReady(): Boolean {
        val f = File(userDir, "wanxiang-lts-zh-hans.gram")
        return f.isFile && f.length() > 100_000_000L
    }

    /** Rime 是否已有编译好的方案产物。 */
    fun hasCompiledBuild(): Boolean = File(File(userDir, "build"), "wanxiang.schema.yaml").isFile

    /** 将核心调优配置与用户勾选的模糊音规则写入本地 custom.yaml。 */
    fun writeLocalOverrides(prefs: MegaPrefs) {
        userDir.mkdirs()

        // 1. default.custom.yaml
        File(userDir, "default.custom.yaml").writeText(
            """
            patch:
              schema_list:
                - schema: wanxiang
                - schema: wanxiang_t9
              menu/page_size: 8
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )

        val enabledFuzzy = if (prefs.fuzzyPinyinEnabled) prefs.fuzzyRules else emptySet()

        // 2. wanxiang.custom.yaml（26 键全拼 + 核心能力 + 模糊音）
        val sb26 = StringBuilder()
        sb26.appendLine("patch:")
        sb26.appendLine("  switches/@0/reset: 0")
        sb26.appendLine("  switches/@5/reset: 1")
        sb26.appendLine("  switches/@6/reset: 2")
        sb26.appendLine("  switches/@7/reset: 0")
        sb26.appendLine("  switches/@8/reset: 1")
        sb26.appendLine("  switches/@9/reset: 0")
        sb26.appendLine("  switches/@10/reset: 0")
        sb26.appendLine("  grammar/collocation_max_length: 8")
        sb26.appendLine("  translator/enable_user_dict: true")
        sb26.appendLine("  translator/enable_completion: true")
        sb26.appendLine("  translator/enable_correction: true")
        sb26.appendLine("  translator/encode_commit_history: true")
        sb26.appendLine("  translator/contextual_suggestions: true")
        sb26.appendLine("  translator/max_homophones: 10")
        sb26.appendLine("  abbrev_phrase/insert_position: 1")
        sb26.appendLine("  abbrev_phrase/max_candidates: 4")
        sb26.appendLine("  wanxiang_english/initial_quality: 0.8")
        sb26.appendLine("  wanxiang_english/max_candidates: 2")
        if (enabledFuzzy.isNotEmpty()) {
            sb26.appendLine("  speller/algebra:")
            sb26.appendLine("    __patch:")
            if (FuzzyRule.N_L.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_nl")
            if (FuzzyRule.F_H.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_hf")
            if (FuzzyRule.R_L.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_rl")
            if (FuzzyRule.K_G.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_kg")
            if (FuzzyRule.EN_ENG.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_en_eng")
            if (FuzzyRule.IN_ING.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_in_ing")
            if (FuzzyRule.C_CH.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_c_ch")
            if (FuzzyRule.Z_ZH.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_z_zh")
            if (FuzzyRule.S_SH.id in enabledFuzzy) sb26.appendLine("      - wanxiang_algebra:/模糊音_s_sh")
            if (FuzzyRule.AN_ANG.id in enabledFuzzy) {
                sb26.appendLine("      - __append:")
                sb26.appendLine("          - derive/(ā|á|ǎ|à|a)ng(.*)\$/\$1n\$2/")
                sb26.appendLine("          - derive/(ā|á|ǎ|à|a)n([^g].*)?\$/\$1ng\$2/")
            }
            sb26.appendLine("      - wanxiang_algebra:/base/全拼")
            sb26.appendLine("      - wanxiang_algebra:/26jian")
        }
        File(userDir, "wanxiang.custom.yaml").writeText(sb26.toString(), Charsets.UTF_8)

        // 3. wanxiang_t9.custom.yaml（九宫格 T9 + 核心能力 + 模糊音）
        val sbT9 = StringBuilder()
        sbT9.appendLine("patch:")
        sbT9.appendLine("  switches/@0/reset: 0")
        sbT9.appendLine("  switches/@6/reset: 1")
        sbT9.appendLine("  switches/@7/reset: 2")
        sbT9.appendLine("  switches/@8/reset: 0")
        sbT9.appendLine("  switches/@9/reset: 0")
        sbT9.appendLine("  switches/@10/reset: 0")
        sbT9.appendLine("  switches/@11/reset: 1")
        sbT9.appendLine("  grammar/collocation_max_length: 8")
        sbT9.appendLine("  translator/enable_user_dict: true")
        sbT9.appendLine("  translator/enable_completion: true")
        sbT9.appendLine("  translator/enable_correction: true")
        sbT9.appendLine("  translator/encode_commit_history: true")
        sbT9.appendLine("  translator/contextual_suggestions: true")
        sbT9.appendLine("  translator/max_homophones: 10")
        sbT9.appendLine("  abbrev_phrase/insert_position: 1")
        sbT9.appendLine("  abbrev_phrase/max_candidates: 3")
        if (enabledFuzzy.isNotEmpty()) {
            sbT9.appendLine("  speller/algebra:")
            sbT9.appendLine("    - xform/ⅱ//")
            sbT9.appendLine("    - xform/^(.*);.*\$/\$1/")
            sbT9.appendLine("    - xlit/āáǎàōóǒòēéěèīíǐìūúǔùǖǘǚǜüńňǹ/aaaaooooeeeeiiiiuuuuvvvvvnnn/")
            sbT9.appendLine("    - xform/ḿ/me/")
            sbT9.appendLine("    - xform/m̀/me/")
            sbT9.appendLine("    - derive/^ng\$/eng/")
            sbT9.appendLine("    - xform/^n\$/en/")
            if (FuzzyRule.Z_ZH.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^zh/z/")
                sbT9.appendLine("    - derive/^z([^h])/zh\$1/")
            }
            if (FuzzyRule.C_CH.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^ch/c/")
                sbT9.appendLine("    - derive/^c([^h])/ch\$1/")
            }
            if (FuzzyRule.S_SH.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^sh/s/")
                sbT9.appendLine("    - derive/^s([^h])/sh\$1/")
            }
            if (FuzzyRule.N_L.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^n/l/")
                sbT9.appendLine("    - derive/^l/n/")
            }
            if (FuzzyRule.F_H.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^f/h/")
                sbT9.appendLine("    - derive/^h/f/")
            }
            if (FuzzyRule.R_L.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^r/l/")
                sbT9.appendLine("    - derive/^l/r/")
            }
            if (FuzzyRule.K_G.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/^k/g/")
                sbT9.appendLine("    - derive/^g/k/")
            }
            if (FuzzyRule.IN_ING.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/ing\$/in/")
                sbT9.appendLine("    - derive/in\$/ing/")
            }
            if (FuzzyRule.EN_ENG.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/eng\$/en/")
                sbT9.appendLine("    - derive/en\$/eng/")
            }
            if (FuzzyRule.AN_ANG.id in enabledFuzzy) {
                sbT9.appendLine("    - derive/ang\$/an/")
                sbT9.appendLine("    - derive/an\$/ang/")
            }
            sbT9.appendLine("    - derive/^(.*)\$/\\U\$1/")
            sbT9.appendLine("    - derive/^([nl])ve\$/\$1ue/")
            sbT9.appendLine("    - derive/^([NL])VE\$/\$1UE/")
            sbT9.appendLine("    - derive/ong\$/on/")
            sbT9.appendLine("    - derive/iong\$/ion/")
            sbT9.appendLine("    - derive/ONG\$/ON/")
            sbT9.appendLine("    - derive/IONG\$/ION/")
            sbT9.appendLine("    - derive/^([jqxy])u/\$1v/")
            sbT9.appendLine("    - derive/^([JQXY])U/\$1V/")
            sbT9.appendLine("    - xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/22233344455566677778889999/")
        }
        File(userDir, "wanxiang_t9.custom.yaml").writeText(sbT9.toString(), Charsets.UTF_8)
    }

    suspend fun ensureStarted(targetSchema: String = currentSchemaId, prefs: MegaPrefs? = null) {
        if (!hasDictReady()) return
        if (isStarted && hasCompiledBuild()) {
            val cur = withContext(rimeDispatcher) {
                runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
            }
            if (cur == targetSchema) return
            if (cur.isNotBlank() && cur != ".default") {
                switchSchema(targetSchema)
                return
            }
        }
        if (!hasCompiledBuild()) {
            deploy(targetSchema, prefs)
            return
        }
        lifecycleMutex.withLock {
            if (isStarted) {
                val cur = withContext(rimeDispatcher) {
                    runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
                }
                if (cur.isNotBlank() && cur != ".default") {
                    if (cur != targetSchema) {
                        withContext(rimeDispatcher) {
                            if (Rime.selectRimeSchema(targetSchema)) {
                                currentSchemaId = targetSchema
                                applyDefaultSimplifiedOptions()
                            }
                        }
                    }
                    return
                }
            }
            val deferred = CompletableDeferred<Boolean>()
            pendingDeploy.set(deferred)
            withContext(rimeDispatcher) {
                if (isStarted) {
                    runCatching { Rime.exitRime() }
                    isStarted = false
                }
                Rime.startupRime(
                    sharedDir.absolutePath,
                    userDir.absolutePath,
                    BuildConfig.VERSION_NAME,
                    false,
                )
                isStarted = true
            }
            // 快速启动通常在几百毫秒内发出 deploy=success，最多等 15 秒
            withTimeoutOrNull(15_000L) { deferred.await() }
            pendingDeploy.set(null)

            val selected = withContext(rimeDispatcher) {
                val ok = Rime.selectRimeSchema(targetSchema)
                val actual = runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
                if (ok && actual.isNotBlank() && actual != ".default") {
                    currentSchemaId = actual
                    applyDefaultSimplifiedOptions()
                    true
                } else {
                    false
                }
            }
            if (!selected) {
                // build 损坏或过期，自动回退一次完整部署
                deployLocked(targetSchema, prefs)
            }
        }
    }

    suspend fun deploy(targetSchema: String = currentSchemaId, prefs: MegaPrefs? = null): Boolean =
        lifecycleMutex.withLock {
            deployLocked(targetSchema, prefs)
        }

    private suspend fun deployLocked(targetSchema: String, prefs: MegaPrefs?): Boolean {
        if (!hasDictReady()) return false
        isDeploying = true
        try {
            if (prefs != null) {
                writeLocalOverrides(prefs)
            }
            val deferred = CompletableDeferred<Boolean>()
            pendingDeploy.set(deferred)
            withContext(rimeDispatcher) {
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
            }
            // 真正等待 librime 后台部署线程完成编译（最长 3 分钟）
            val ok = withTimeoutOrNull(180_000L) { deferred.await() } ?: false
            pendingDeploy.set(null)

            val ready = withContext(rimeDispatcher) {
                Rime.selectRimeSchemas(arrayOf("wanxiang", "wanxiang_t9"))
                val selOk = Rime.selectRimeSchema(targetSchema) || Rime.selectRimeSchema("wanxiang")
                val actual = runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
                if (actual.isNotBlank() && actual != ".default") {
                    currentSchemaId = actual
                    applyDefaultSimplifiedOptions()
                    true
                } else {
                    selOk
                }
            }
            lastDeployOk = ok || ready
            return lastDeployOk
        } finally {
            isDeploying = false
        }
    }

    suspend fun switchSchema(schemaId: String) = withContext(rimeDispatcher) {
        if (!isStarted || isDeploying) return@withContext
        val actual = runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
        if (actual == schemaId) {
            currentSchemaId = schemaId
            return@withContext
        }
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
            Rime.setRimeOption("super_tips", false)
        }
    }

    suspend fun processKey(keycode: Int, mask: Int = 0): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted || isDeploying) return@withContext EMPTY_SNAPSHOT
        val handled = Rime.processRimeKey(keycode, mask)
        readSnapshot(handled)
    }

    suspend fun selectCandidate(index: Int): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted || isDeploying) return@withContext EMPTY_SNAPSHOT
        val handled = Rime.selectRimeCandidate(index, true)
        readSnapshot(handled)
    }

    suspend fun deleteCandidate(index: Int): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted || isDeploying) return@withContext EMPTY_SNAPSHOT
        val handled = Rime.deleteRimeCandidate(index, true)
        readSnapshot(handled)
    }

    suspend fun commitComposition(): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted || isDeploying) return@withContext EMPTY_SNAPSHOT
        val handled = Rime.commitRimeComposition()
        readSnapshot(handled)
    }

    suspend fun clearComposition(): EngineSnapshot = withContext(rimeDispatcher) {
        if (!isStarted || isDeploying) return@withContext EMPTY_SNAPSHOT
        Rime.clearRimeComposition()
        readSnapshot(true)
    }

    suspend fun syncUserData(): Boolean = lifecycleMutex.withLock {
        if (!isStarted) return false
        val deferred = CompletableDeferred<Boolean>()
        pendingDeploy.set(deferred)
        val started = withContext(rimeDispatcher) { Rime.syncRimeUserData() }
        if (!started) {
            pendingDeploy.set(null)
            return false
        }
        val ok = withTimeoutOrNull(60_000L) { deferred.await() } ?: true
        pendingDeploy.set(null)
        ok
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
        val cleanPreedit = (resp.composition.preedit.orEmpty())
            .replace(TIPS_REGEX, "")
            .trim()
        return EngineSnapshot(
            handled = handled,
            commitText = resp.commit.text,
            preedit = cleanPreedit,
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
        private val TIPS_REGEX = Regex("〔[^〕]*〕")
        val EMPTY_SNAPSHOT = EngineSnapshot(false, null, "", "", emptyList(), false)
    }
}
