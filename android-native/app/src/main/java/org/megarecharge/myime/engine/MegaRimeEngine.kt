package org.megarecharge.myime.engine

import android.content.Context
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Rime
import com.osfans.trime.core.RimeResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.megarecharge.myime.BuildConfig
import org.megarecharge.myime.data.FuzzyRule
import org.megarecharge.myime.data.MegaPrefs
import org.megarecharge.myime.ime.CandidateReranker
import org.megarecharge.myime.ime.QwertyTypoCorrector
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

/**
 * megaMyIME 单线程安全 Rime 引擎封装：
 * - 内置 11 万简体高频词库（mega_26 + mega_t9），安装即用，0.5 秒编译完成；
 * - 下载完整万象词库后无缝升级至 wanxiang + wanxiang_t9，异常时自动兜底回内置方案；
 * - 精准等待 librime 退出 maintenance_mode（status.schemaId 非空且 !isDisabled），彻底消除竞态与 15 秒卡顿。
 */
class MegaRimeEngine(context: Context) {
    private val appCtx = context.applicationContext
    private val rimeDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mega-rime-engine").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val lifecycleMutex = Mutex()
    private val deployInFlight = AtomicBoolean(false)
    private val pendingKeySeq = AtomicLong(0L)
    private val pendingSync = AtomicReference<CompletableDeferred<Boolean>?>(null)

    val sharedDir: File = File(appCtx.filesDir, "rime_shared").apply { mkdirs() }
    val userDir: File = File(appCtx.filesDir, "rime_user").apply { mkdirs() }

    @Volatile
    var isStarted: Boolean = false
        private set

    @Volatile
    var isDeploying: Boolean = false
        private set

    @Volatile
    var currentSchemaId: String = ""
        private set

    @Volatile
    var lastError: String = ""
        private set

    init {
        Rime.onNativeMessage = { type, params ->
            if (type == 3) {
                when (params.firstOrNull()?.toString()) {
                    "start" -> deployInFlight.set(true)
                    "success" -> {
                        deployInFlight.set(false)
                        pendingSync.getAndSet(null)?.complete(true)
                    }
                    "failure" -> {
                        deployInFlight.set(false)
                        lastError = "Rime deploy reported failure"
                        pendingSync.getAndSet(null)?.complete(false)
                    }
                }
            }
        }
    }

    /** 是否已有任意可用中文词库（内置词库释放后恒为 true）。 */
    fun hasDictReady(): Boolean =
        File(userDir, "wanxiang.schema.yaml").isFile || File(userDir, "mega_26.schema.yaml").isFile

    /** 是否已安装完整万象词库（50万+词条 + Lua 扩展）。 */
    fun hasFullDictReady(): Boolean = File(userDir, "wanxiang.schema.yaml").isFile

    /** 是否已安装 373M LTS 长句语法模型。 */
    fun hasGramModelReady(): Boolean {
        val f = File(userDir, "wanxiang-lts-zh-hans.gram")
        return f.isFile && f.length() > 100_000_000L
    }

    fun hasFullCompiledBuild(): Boolean {
        val b = File(userDir, "build")
        return File(b, "wanxiang.table.bin").let { it.isFile && it.length() > 1_000_000L } &&
            File(b, "wanxiang.prism.bin").let { it.isFile && it.length() > 20_000L } &&
            File(b, "wanxiang_t9.prism.bin").let { it.isFile && it.length() > 10_000L }
    }

    fun hasBuiltinCompiledBuild(): Boolean {
        val b = File(userDir, "build")
        return File(b, "mega_core.table.bin").let { it.isFile && it.length() > 500_000L } &&
            File(b, "mega_26.prism.bin").let { it.isFile && it.length() > 5_000L } &&
            File(b, "mega_t9.prism.bin").let { it.isFile && it.length() > 5_000L }
    }

    fun hasCompiledBuild(): Boolean = hasFullCompiledBuild() || hasBuiltinCompiledBuild()

    /** 释放 APK 内置的 50 万词级简体词库（含雾凇 + 萌娘百科 + 腾讯高频专名，版本升级时自动替换并重编）。 */
    fun ensureBuiltinExtracted(deviceId: String = "android-phone") {
        userDir.mkdirs()
        ensureInstallationYaml(deviceId)
        val verFile = File(userDir, ".builtin_version")
        val curVer = if (verFile.isFile) runCatching { verFile.readText(Charsets.UTF_8).trim() }.getOrDefault("") else ""
        val hasBuiltin = curVer == BUILTIN_VERSION &&
            File(userDir, "mega_26.schema.yaml").isFile &&
            File(userDir, "mega_t9.schema.yaml").isFile &&
            File(userDir, "mega_core.dict.yaml").isFile
        if (hasBuiltin) {
            injectMegaCoreIntoWanxiang()
            return
        }

        runCatching {
            appCtx.assets.open("rime_builtin.zip").use { raw ->
                ZipInputStream(BufferedInputStream(raw)).use { zis ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val name = entry.name.trimStart('/')
                        if (entry.isDirectory || name.isBlank()) {
                            zis.closeEntry()
                            continue
                        }
                        if (name == "default.yaml" && hasFullDictReady() && File(userDir, "default.yaml").isFile) {
                            zis.closeEntry()
                            continue
                        }
                        val out = File(userDir, name)
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                        zis.closeEntry()
                    }
                }
            }
            // 删除旧版内置词表编译缓存，触发启动时自动快速重编新词库
            val b = File(userDir, "build")
            listOf("mega_core.table.bin", "mega_core.reverse.bin", "mega_26.prism.bin", "mega_t9.prism.bin", "mega_26.schema.yaml", "mega_t9.schema.yaml")
                .forEach { File(b, it).delete() }
            verFile.writeText(BUILTIN_VERSION, Charsets.UTF_8)
            injectMegaCoreIntoWanxiang()
        }.onFailure {
            lastError = "释放内置词库失败: ${it.message}"
        }
    }

    /** 若已下载完整万象词库，将 mega_core（50 万现代专名/游戏/热词）一并挂载进 wanxiang.dict.yaml。 */
    fun injectMegaCoreIntoWanxiang() {
        val wxDict = File(userDir, "wanxiang.dict.yaml")
        if (!wxDict.isFile || !File(userDir, "mega_core.dict.yaml").isFile) return
        val txt = runCatching { wxDict.readText(Charsets.UTF_8) }.getOrDefault("")
        if ("mega_core" in txt) return
        val idx = txt.indexOf("import_tables:")
        if (idx < 0) return
        val endLine = txt.indexOf('\n', idx)
        if (endLine < 0) return
        val updated = txt.substring(0, endLine + 1) + "  - mega_core\n" + txt.substring(endLine + 1)
        runCatching { wxDict.writeText(updated, Charsets.UTF_8) }
    }

    /**
     * 保持与 rime_jni.cc 中 distribution_code_name = "trime" 及固定 RIME_DIST_VERSION 一致，
     * 彻底避免每次升级 APK 后因版本号变化被 librime 误判而整库重编译。
     */
    fun ensureInstallationYaml(deviceId: String) {
        val inst = File(userDir, "installation.yaml")
        val syncDir = File(userDir, "sync").absolutePath.replace("\\", "/")
        if (inst.isFile) {
            val txt = runCatching { inst.readText(Charsets.UTF_8) }.getOrDefault("")
            if ("distribution_code_name: trime" in txt && "distribution_version: \"$RIME_DIST_VERSION\"" in txt) {
                return
            }
        }
        inst.writeText(
            """
            distribution_code_name: trime
            distribution_name: Trime
            distribution_version: "$RIME_DIST_VERSION"
            installation_id: "$deviceId"
            sync_dir: "$syncDir"
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
    }

    /** 写入模糊音与核心中文配置覆写（同时覆盖内置词库与完整万象词库）。 */
    fun writeLocalOverrides(prefs: MegaPrefs, includeFullWanxiang: Boolean = hasFullDictReady()) {
        ensureBuiltinExtracted(prefs.deviceId)
        val hasFull = includeFullWanxiang && hasFullDictReady()
        val enabledFuzzy = if (prefs.fuzzyPinyinEnabled) prefs.fuzzyRules else emptySet()

        // 1. default.custom.yaml
        val schemasYaml = buildString {
            appendLine("patch:")
            appendLine("  schema_list:")
            if (hasFull) {
                appendLine("    - schema: wanxiang")
                appendLine("    - schema: wanxiang_t9")
            }
            appendLine("    - schema: mega_26")
            appendLine("    - schema: mega_t9")
            appendLine("  menu/page_size: 8")
        }
        File(userDir, "default.custom.yaml").writeText(schemasYaml, Charsets.UTF_8)

        // 2. 内置方案模糊音覆写（mega_26 / mega_t9）
        val plainFuzzyLines = buildPlainFuzzyRules(enabledFuzzy)
        File(userDir, "mega_26.custom.yaml").writeText(
            buildString {
                appendLine("patch:")
                appendLine("  speller/algebra:")
                plainFuzzyLines.forEach { appendLine("    - $it") }
                appendLine("    - abbrev/^([a-z]).+\$/\$1/")
                appendLine("    - abbrev/^([zcs]h).+\$/\$1/")
                appendLine("    - derive/^([nl])ve\$/\$1ue/")
                appendLine("    - derive/^([jqxy])u/\$1v/")
            },
            Charsets.UTF_8,
        )
        File(userDir, "mega_t9.custom.yaml").writeText(
            buildString {
                appendLine("patch:")
                appendLine("  translator/spelling_hints: 30")
                appendLine("  translator/always_show_comments: true")
                appendLine("  speller/algebra:")
                plainFuzzyLines.forEach { appendLine("    - $it") }
                appendLine("    - derive/^([nl])ve\$/\$1ue/")
                appendLine("    - derive/^([jqxy])u/\$1v/")
                appendLine("    - derive/^(.*)\$/\\U\$1/")
                appendLine("    - abbrev/^([A-Z]).+\$/\$1/")
                appendLine("    - xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/22233344455566677778889999/")
            },
            Charsets.UTF_8,
        )

        if (!hasFull) return

        // 3. 完整万象 26 键覆写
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

        // 4. 完整万象九键覆写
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
            plainFuzzyLines.forEach { sbT9.appendLine("    - $it") }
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

    private fun buildPlainFuzzyRules(enabled: Set<String>): List<String> = buildList {
        if (FuzzyRule.Z_ZH.id in enabled) {
            add("derive/^zh/z/")
            add("derive/^z([^h])/zh\$1/")
        }
        if (FuzzyRule.C_CH.id in enabled) {
            add("derive/^ch/c/")
            add("derive/^c([^h])/ch\$1/")
        }
        if (FuzzyRule.S_SH.id in enabled) {
            add("derive/^sh/s/")
            add("derive/^s([^h])/sh\$1/")
        }
        if (FuzzyRule.N_L.id in enabled) {
            add("derive/^n/l/")
            add("derive/^l/n/")
        }
        if (FuzzyRule.F_H.id in enabled) {
            add("derive/^f/h/")
            add("derive/^h/f/")
        }
        if (FuzzyRule.R_L.id in enabled) {
            add("derive/^r/l/")
            add("derive/^l/r/")
        }
        if (FuzzyRule.K_G.id in enabled) {
            add("derive/^k/g/")
            add("derive/^g/k/")
        }
        if (FuzzyRule.IN_ING.id in enabled) {
            add("derive/ing\$/in/")
            add("derive/in\$/ing/")
        }
        if (FuzzyRule.EN_ENG.id in enabled) {
            add("derive/eng\$/en/")
            add("derive/en\$/eng/")
        }
        if (FuzzyRule.AN_ANG.id in enabled) {
            add("derive/ang\$/an/")
            add("derive/an\$/ang/")
        }
    }

    fun isCurrentSchemaMatching(isT9: Boolean): Boolean {
        val valid = if (isT9) setOf("wanxiang_t9", "mega_t9") else setOf("wanxiang", "mega_26")
        return isStarted && !isDeploying && currentSchemaId in valid
    }

    suspend fun ensureStarted(isT9: Boolean, prefs: MegaPrefs? = null) {
        ensureBuiltinExtracted(prefs?.deviceId ?: "android-phone")
        if (isCurrentSchemaMatching(isT9) && hasCompiledBuild()) return

        // 若本地没有任何已编译完成的 .table.bin（包括旧版残留半成品 build/），优先保留已下载词库进行构建
        if (!hasCompiledBuild()) {
            lifecycleMutex.withLock {
                if (!hasCompiledBuild()) {
                    deployInternalLocked(
                        isT9 = isT9,
                        prefs = prefs,
                        includeFullWanxiang = hasFullDictReady(),
                        wipeBuildFirst = false,
                    )
                }
            }
            return
        }

        lifecycleMutex.withLock {
            if (isStarted && !isDeploying) {
                val ok = withContext(rimeDispatcher) { selectBestSchemaOnThread(isT9) }
                if (ok) return
            }

            deployInFlight.set(false)
            withContext(rimeDispatcher) {
                if (isStarted) {
                    runCatching { Rime.exitRime() }
                    isStarted = false
                }
                Rime.startupRime(
                    sharedDir.absolutePath,
                    userDir.absolutePath,
                    RIME_DIST_VERSION,
                    false,
                )
                isStarted = true
            }
            waitUntilRimeReady(maxWaitMs = 30_000L)

            val ok = withContext(rimeDispatcher) { selectBestSchemaOnThread(isT9) }
            if (!ok) {
                // 真机候选词探针未通过：立即清理损坏的 build/ 并 0.5 秒构建内置词库兜底
                deployInternalLocked(isT9 = isT9, prefs = prefs, includeFullWanxiang = false, wipeBuildFirst = true)
            }
        }
    }

    suspend fun deploy(
        isT9: Boolean,
        prefs: MegaPrefs? = null,
        includeFullWanxiang: Boolean = hasFullDictReady(),
        wipeBuildFirst: Boolean = false,
    ): Boolean = lifecycleMutex.withLock {
        deployInternalLocked(isT9, prefs, includeFullWanxiang, wipeBuildFirst)
    }

    private suspend fun deployInternalLocked(
        isT9: Boolean,
        prefs: MegaPrefs?,
        includeFullWanxiang: Boolean,
        wipeBuildFirst: Boolean,
    ): Boolean {
        isDeploying = true
        lastError = ""
        try {
            ensureBuiltinExtracted(prefs?.deviceId ?: "android-phone")
            withContext(rimeDispatcher) {
                if (isStarted) {
                    runCatching { Rime.exitRime() }
                    isStarted = false
                }
            }
            if (wipeBuildFirst) {
                runCatching { File(userDir, "build").deleteRecursively() }
            }
            if (prefs != null) {
                writeLocalOverrides(prefs, includeFullWanxiang = includeFullWanxiang)
            } else if (!includeFullWanxiang) {
                File(userDir, "default.custom.yaml").writeText(
                    "patch:\n  schema_list:\n    - schema: mega_26\n    - schema: mega_t9\n  menu/page_size: 8\n",
                    Charsets.UTF_8,
                )
            }
            deployInFlight.set(true)
            withContext(rimeDispatcher) {
                Rime.startupRime(
                    sharedDir.absolutePath,
                    userDir.absolutePath,
                    RIME_DIST_VERSION,
                    true,
                )
                isStarted = true
            }
            waitUntilRimeReady(maxWaitMs = 240_000L)

            val ok = withContext(rimeDispatcher) {
                selectBestSchemaOnThread(isT9)
            }
            if (!ok && includeFullWanxiang) {
                // 完整万象若编译异常，自动回退快速构建内置词库，确保永远能打中文
                return deployInternalLocked(isT9, prefs, includeFullWanxiang = false, wipeBuildFirst = true)
            }
            return ok
        } catch (t: Throwable) {
            lastError = "${t.javaClass.simpleName}: ${t.message}"
            return false
        } finally {
            deployInFlight.set(false)
            isDeploying = false
        }
    }

    private suspend fun waitUntilRimeReady(maxWaitMs: Long) {
        delay(40)
        var waited = 40L
        while (waited < maxWaitMs) {
            if (!deployInFlight.get()) {
                val ready = withContext(rimeDispatcher) {
                    val st = runCatching { Rime.getRimeStatus() }.getOrNull()
                    st != null && st.schemaId.isNotEmpty() && !st.isDisabled
                }
                if (ready) return
            }
            delay(80)
            waited += 80
        }
    }

    /**
     * 必须在 rimeDispatcher 上调用：
     * 不仅选中方案，而且真实发送一个探测键（26键 'w' / 九键 '6'）确认候选词列表非空！
     * 任何空词表/半成品 build 都会被当场拦截并自动回退到可用的内置方案。
     */
    private fun selectBestSchemaOnThread(isT9: Boolean): Boolean {
        val useFull = hasFullDictReady() && hasFullCompiledBuild()
        val candidates = if (isT9) {
            if (useFull) listOf("wanxiang_t9", "mega_t9") else listOf("mega_t9")
        } else {
            if (useFull) listOf("wanxiang", "mega_26") else listOf("mega_26")
        }
        val probeKey = if (isT9) '6' else 'w'
        for (id in candidates) {
            val selOk = runCatching { Rime.selectRimeSchema(id) }.getOrDefault(false)
            val actual = runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
            if (selOk && actual == id) {
                applyDefaultSimplifiedOptions()
                val hasRealCandidates = runCatching {
                    Rime.clearRimeComposition()
                    Rime.processRimeKey(probeKey.code, 0)
                    val cnt = Rime.getRimeResponse(false).candidates.candidates.size
                    Rime.clearRimeComposition()
                    cnt > 0
                }.getOrDefault(false)
                if (hasRealCandidates) {
                    currentSchemaId = id
                    return true
                }
            }
        }
        lastError = "候选探针为空: ${candidates.joinToString()}"
        return false
    }

    suspend fun switchMode(isT9: Boolean, prefs: MegaPrefs? = null) {
        if (!isStarted || isDeploying) {
            ensureStarted(isT9, prefs)
            return
        }
        val ok = withContext(rimeDispatcher) {
            Rime.clearRimeComposition()
            selectBestSchemaOnThread(isT9)
        }
        if (!ok) {
            ensureStarted(isT9, prefs)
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
        runCatching {
            val handled = Rime.processRimeKey(keycode, mask)
            readSnapshot(handled)
        }.onFailure {
            lastError = "processKey: ${it.message}"
        }.getOrDefault(EMPTY_SNAPSHOT)
    }

    /**
     * 26 键极速按键 + 仅在明显误拼时触发的零卡顿容错探测：
     * - 正常合法拼写（如 nihao / quanli / mingrifangzhou）零额外模拟，< 2ms 直出，丝滑跟手；
     * - 若队列中已有后续新按键等待，立刻跳过耗时纠错探测，保证连打绝不掉帧；
     * - 仅当编码确实拼不通（如 qusnli / nihap / nhiao / shemme）时才探测前 2 个最优纠正编码。
     */
    suspend fun processLetterWithTypo(
        keycode: Int,
        touchSamples: List<Triple<Char, Float, Float>>,
    ): EngineSnapshot {
        val mySeq = pendingKeySeq.incrementAndGet()
        return withContext(rimeDispatcher) {
            if (!isStarted || isDeploying) return@withContext EMPTY_SNAPSHOT
            runCatching {
                val handled = Rime.processRimeKey(keycode, 0)
                val primaryResp = Rime.getRimeResponse(false)
                val primarySnap = buildSnapshotFromResponse(handled, primaryResp, emptyList())
                val orig = primarySnap.rawInput

                // 若后续已有新按键在排队，立刻返回，绝不阻塞连打手感
                if (pendingKeySeq.get() != mySeq) return@runCatching primarySnap

                // 仅在尚未局部选词（selStart == 0）且纯小写编码长度适中时检查是否拼错
                if (primaryResp.composition.selStart != 0 || orig.length !in 3..14 || orig.any { it !in 'a'..'z' }) {
                    return@runCatching primarySnap
                }

                // 正常拼写快速放行：若本身可切分为完整合法音节且 Rime 已给出整词候选，跳过全部纠错探测
                val rawSyls = QwertyTypoCorrector.minCompleteSyllables(orig)
                val primaryTop = primarySnap.candidates.firstOrNull()?.text.orEmpty()
                if (rawSyls > 0 && primaryTop.length >= rawSyls) {
                    return@runCatching primarySnap
                }

                val analysis = QwertyTypoCorrector.analyze(orig, touchSamples)
                if (analysis.alternatives.isEmpty() || pendingKeySeq.get() != mySeq) return@runCatching primarySnap

                val probeList = analysis.alternatives.take(2)
                val suggestions = ArrayList<CandidateReranker.TypoSuggestion>(4)
                for (alt in probeList) {
                    if (pendingKeySeq.get() != mySeq) break
                    Rime.clearRimeComposition()
                    if (Rime.simulateRimeKeySequence(alt.code)) {
                        val altResp = Rime.getRimeResponse(false)
                        val altPre = (altResp.composition.preedit.orEmpty()).replace(TIPS_REGEX, "").trim()
                        val altCands = altResp.candidates.candidates
                        for (c in altCands.take(2)) {
                            if (c.text.length >= alt.syllableCount) {
                                suggestions += CandidateReranker.TypoSuggestion(
                                    word = c.text,
                                    correctedPreedit = altPre,
                                    promoteToTop = true,
                                )
                            }
                        }
                    }
                }

                // 无损恢复用户原始输入状态
                Rime.clearRimeComposition()
                Rime.simulateRimeKeySequence(orig)

                if (suggestions.isEmpty()) primarySnap else primarySnap.copy(typoSuggestions = suggestions)
            }.onFailure {
                lastError = "processLetterWithTypo: ${it.message}"
            }.getOrDefault(EMPTY_SNAPSHOT)
        }
    }

    /**
     * 38ms 防抖异步邻键误触预测（专治合法误触串，如 nuhao->你好、quanlu->全力/权利、mihao->你好）：
     * - 仅在用户打完词短暂停顿且缓冲未变化时运行，连打期间绝不阻塞主按键流；
     * - 探测完毕无损恢复 Rime 状态。
     */
    suspend fun probeValidNeighborTypos(
        expectedOrig: String,
        touchSamples: List<Triple<Char, Float, Float>>,
    ): EngineSnapshot? {
        val snapSeq = pendingKeySeq.get()
        if (expectedOrig.length !in 3..12 || expectedOrig.any { it !in 'a'..'z' }) return null
        return withContext(rimeDispatcher) {
            if (!isStarted || isDeploying || pendingKeySeq.get() != snapSeq) return@withContext null
            runCatching {
                val curRaw = Rime.getRimeRawInput()
                if (curRaw != expectedOrig) return@runCatching null
                val primaryResp = Rime.getRimeResponse(false)
                if (primaryResp.composition.selStart != 0) return@runCatching null

                val analysis = QwertyTypoCorrector.analyze(expectedOrig, touchSamples)
                val probeList = analysis.alternatives.filter { it.score >= 115 }.take(2)
                if (probeList.isEmpty() || pendingKeySeq.get() != snapSeq) return@runCatching null

                val primarySnap = buildSnapshotFromResponse(true, primaryResp, emptyList())
                val suggestions = ArrayList<CandidateReranker.TypoSuggestion>(4)
                for (alt in probeList) {
                    if (pendingKeySeq.get() != snapSeq) break
                    Rime.clearRimeComposition()
                    if (Rime.simulateRimeKeySequence(alt.code)) {
                        val altResp = Rime.getRimeResponse(false)
                        val altPre = (altResp.composition.preedit.orEmpty()).replace(TIPS_REGEX, "").trim()
                        val altCands = altResp.candidates.candidates
                        for (c in altCands.take(2)) {
                            if (c.text.length >= alt.syllableCount) {
                                suggestions += CandidateReranker.TypoSuggestion(
                                    word = c.text,
                                    correctedPreedit = altPre,
                                    promoteToTop = false,
                                )
                            }
                        }
                    }
                }
                Rime.clearRimeComposition()
                Rime.simulateRimeKeySequence(expectedOrig)
                if (suggestions.isEmpty() || pendingKeySeq.get() != snapSeq) null else primarySnap.copy(typoSuggestions = suggestions)
            }.getOrNull()
        }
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
        pendingSync.set(deferred)
        val started = withContext(rimeDispatcher) { Rime.syncRimeUserData() }
        if (!started) {
            pendingSync.set(null)
            return false
        }
        val ok = withTimeoutOrNull(60_000L) { deferred.await() } ?: true
        pendingSync.set(null)
        waitUntilRimeReady(15_000L)
        ok
    }

    /** 一键真实自检：分别在 26 键、九键及前文搭配库中实测候选词输出。 */
    suspend fun runSelfTest(prefs: MegaPrefs): String {
        val app = org.megarecharge.myime.MegaApp.instance
        if (!app.collocations.isReady) {
            withContext(Dispatchers.IO) { app.collocations.ensureLoaded() }
        }
        ensureStarted(isT9 = false, prefs = prefs)
        val (c26, ctxCheck) = withContext(rimeDispatcher) {
            selectBestSchemaOnThread(false)
            Rime.clearRimeComposition()
            for (ch in "nihao") Rime.processRimeKey(ch.code, 0)
            val snap = readSnapshot(true)
            val first = snap.candidates.firstOrNull()?.text ?: "无"
            val sc = currentSchemaId
            Rime.clearRimeComposition()

            // 实测前文搭配纠歧：「使出|」+ quanli -> 全力
            for (ch in "quanli") Rime.processRimeKey(ch.code, 0)
            val qSnap = readSnapshot(true)
            val qMerged = CandidateReranker.mergeWithPreedit(
                rawInput = qSnap.rawInput,
                basePreedit = qSnap.preedit,
                beforeCursor = "使出",
                rimeCandidates = qSnap.candidates,
                typoSuggestions = emptyList(),
                habitEngine = app.habitEngine,
                collocations = app.collocations,
                enableHabit = false,
                enableContext = true,
            )
            val qFirst = qMerged.candidates.firstOrNull()?.text ?: "无"
            Rime.clearRimeComposition()
            "$sc→$first" to "搭配${app.collocations.loadedCount / 10000}万:使出+quanli→$qFirst"
        }
        val cT9 = withContext(rimeDispatcher) {
            selectBestSchemaOnThread(true)
            Rime.clearRimeComposition()
            for (ch in "64426") Rime.processRimeKey(ch.code, 0)
            val snap = readSnapshot(true)
            val first = snap.candidates.firstOrNull()?.text ?: "无"
            val sc = currentSchemaId
            Rime.clearRimeComposition()
            "$sc→$first"
        }
        // 恢复用户当前布局方案
        val wantT9 = prefs.layoutMode == org.megarecharge.myime.data.KeyboardLayoutMode.T9_9
        withContext(rimeDispatcher) { selectBestSchemaOnThread(wantT9) }
        val err = if (lastError.isNotBlank()) " | 错误:$lastError" else ""
        return "26键($c26) · 九键($cT9) · $ctxCheck$err"
    }

    private fun readSnapshot(handled: Boolean): EngineSnapshot {
        val resp: RimeResponse = Rime.getRimeResponse(false)
        return buildSnapshotFromResponse(handled, resp, emptyList())
    }

    private fun buildSnapshotFromResponse(
        handled: Boolean,
        resp: RimeResponse,
        typoSuggestions: List<CandidateReranker.TypoSuggestion>,
    ): EngineSnapshot {
        val rawInput = runCatching { Rime.getRimeRawInput() }.getOrDefault("")
        val extraCandidates: Array<CandidateProto> =
            if (resp.candidates.candidates.size < 24 && rawInput.isNotEmpty()) {
                runCatching { Rime.getRimeCandidates(0, 32) }.getOrDefault(resp.candidates.candidates)
            } else {
                resp.candidates.candidates
            }
        val rawCleanPreedit = (resp.composition.preedit.orEmpty())
            .replace(TIPS_REGEX, "")
            .trim()
        val displayPreedit = if (currentSchemaId.endsWith("_t9")) {
            CandidateReranker.formatT9Preedit(
                rawPreedit = rawCleanPreedit,
                topComment = extraCandidates.firstOrNull()?.comment.orEmpty(),
            )
        } else {
            rawCleanPreedit
        }
        val selStart = resp.composition.selStart.coerceIn(0, rawInput.length)
        val unconsumedDigits = rawInput.drop(selStart).filter { it in '2'..'9' }
        return EngineSnapshot(
            handled = handled,
            commitText = resp.commit.text,
            preedit = displayPreedit,
            rawInput = rawInput,
            unconsumedT9Digits = unconsumedDigits,
            candidates = extraCandidates.toList(),
            typoSuggestions = typoSuggestions,
            isComposing = resp.status.isComposing || rawInput.isNotEmpty(),
        )
    }

    data class EngineSnapshot(
        val handled: Boolean,
        val commitText: String?,
        val preedit: String,
        val rawInput: String,
        val unconsumedT9Digits: String,
        val candidates: List<CandidateProto>,
        val typoSuggestions: List<CandidateReranker.TypoSuggestion> = emptyList(),
        val isComposing: Boolean,
    )

    companion object {
        const val BUILTIN_VERSION = "v2_500k"
        const val RIME_DIST_VERSION = "3.0"
        const val KEY_BACKSPACE = 0xff08
        const val KEY_RETURN = 0xff0d
        const val KEY_ESCAPE = 0xff1b
        const val KEY_SPACE = 0x0020
        private val TIPS_REGEX = Regex("〔[^〕]*〕")
        val EMPTY_SNAPSHOT = EngineSnapshot(false, null, "", "", "", emptyList(), emptyList(), false)
    }
}
