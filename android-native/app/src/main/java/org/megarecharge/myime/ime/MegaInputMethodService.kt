package org.megarecharge.myime.ime

import android.app.AlertDialog
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.megarecharge.myime.MegaApp
import org.megarecharge.myime.data.KeyboardLayoutMode
import org.megarecharge.myime.data.MegaSyncManager
import org.megarecharge.myime.engine.MegaRimeEngine
import org.megarecharge.myime.ui.MainActivity
import java.util.concurrent.atomic.AtomicLong

/**
 * megaMyIME 原生 Android 输入法服务：
 * - 内置 11 万简体词库兜底 + 完整万象词库无缝升级，确保 26 键与九键开机即出中文，九键绝不漏出纯数字；
 * - 成对标点（“”、（）、《》、【】）自动将光标移入括号/引号中间；
 * - 拼写中途直接点标点自动先上屏首选词再跟标点；
 * - 跨词上下文重排 + 四层个人习惯自学习（密码框自动停学）。
 */
class MegaInputMethodService : InputMethodService(), MegaKeyboardView.KeyboardActionListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var keyboardView: MegaKeyboardView

    private val app get() = MegaApp.instance
    private val prefs get() = app.prefs
    private val engine get() = app.rimeEngine
    private val habit get() = app.habitEngine

    private var isPasswordField = false
    private var isEnglishMode = false
    private var currentRawInput = ""
    private var currentT9Digits = ""
    private var t9LockedPrefix = ""
    private var latestRankedCandidates: List<CandidateReranker.RankedCandidate> = emptyList()
    private var hadBackspaceInTurn = false
    private var abandonedWrongCode: String? = null
    private val pendingTouchSamples = mutableListOf<Triple<Char, Float, Float>>()

    private var lastCommittedWord: String? = null
    private var lastCommittedCode: String? = null
    private var lastCommitTsMs: Long = 0L

    /** 跨输入框/跨聊天气泡的近期上屏前文缓冲（2 分钟有效；切入密码框即清空）。 */
    private var initialEditorBefore: String = ""
    private var recentSessionTail: String = ""
    private var recentSessionTsMs: Long = 0L

    /** 单次拼写周期内缓存光标前文本，避免连打每个字母都发起跨进程 Binder IPC。 */
    private var cachedTurnBeforeCursor: String? = null
    private val renderGen = AtomicLong(0L)
    private var typoDebounceJob: Job? = null

    private fun wantT9(): Boolean = prefs.layoutMode == KeyboardLayoutMode.T9_9

    override fun onCreateInputView(): View {
        keyboardView = MegaKeyboardView(this, prefs, app.clipboard, this)
        ensureEngineReady()
        return keyboardView
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        isPasswordField = isPasswordInput(info)
        resetTurnState()
        if (isPasswordField) {
            initialEditorBefore = ""
            recentSessionTail = ""
            recentSessionTsMs = 0L
            isEnglishMode = true
            keyboardView.setEnglishMode(true)
        } else {
            initialEditorBefore = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { info?.getInitialTextBeforeCursor(24, 0)?.toString().orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            if (isEnglishMode && wantT9()) {
                // 新输入框若是九键默认回到中文九键
                isEnglishMode = false
                keyboardView.setEnglishMode(false)
            }
        }
        ensureEngineReady(clearComp = true)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (newSelStart <= 0) {
            initialEditorBefore = ""
        }
    }

    private fun ensureEngineReady(clearComp: Boolean = false) {
        refreshKeyboardUi()
        scope.launch {
            if (!app.collocations.isReady) {
                withContext(Dispatchers.IO) { app.collocations.ensureLoaded() }
            }
            runCatching {
                engine.ensureStarted(isT9 = wantT9(), prefs = prefs)
                if (clearComp) engine.clearComposition()
            }
            refreshKeyboardUi()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        scope.launch {
            if (engine.isStarted && !engine.isDeploying) runCatching { engine.clearComposition() }
            resetTurnState()
        }
        // 收起键盘时按需静默触发云端自动备份（仅在开启同步且满 5 分钟有改动时执行）
        if (prefs.syncEnabled && prefs.syncToken.isNotBlank() && habit.dirtyForSync) {
            scope.launch(Dispatchers.IO) {
                MegaSyncManager(prefs, engine, habit).syncIfDue()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshKeyboardUi() {
        if (!::keyboardView.isInitialized) return
        keyboardView.refreshPreferences(
            offsets = emptyMap(),
            dictReady = engine.hasDictReady(),
            isDeploying = engine.isDeploying,
        )
        keyboardView.updateComposing("", emptyList(), "")
    }

    private fun isPasswordInput(info: EditorInfo?): Boolean {
        val type = info?.inputType ?: return false
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    /**
     * 多路稳健读取当前前文上下文：
     * 1. 标准 InputConnection.getTextBeforeCursor（读取输入框内已有/刚上屏/粘贴/光标前文字）；
     * 2. ExtractedText 兜底（兼容 WebView/游戏/特殊自定义输入框）；
     * 3. Android 11+ EditorInfo 初始上下文兜底；
     * 4. 跨聊天气泡兜底（当上一句已点「发送」导致当前输入框为空时，自动沿用 2 分钟内刚发出的语句尾部继续纠歧）。
     */
    private fun readEffectiveBeforeCursor(): String {
        val ic = currentInputConnection
        val direct = runCatching { ic?.getTextBeforeCursor(24, 0)?.toString().orEmpty() }.getOrDefault("")
        if (direct.isNotEmpty()) return direct

        val extracted = runCatching {
            val et = ic?.getExtractedText(ExtractedTextRequest(), 0)
            val full = et?.text?.toString().orEmpty()
            val sel = et?.selectionStart ?: -1
            if (full.isNotEmpty() && sel > 0) {
                val end = sel.coerceAtMost(full.length)
                val start = (end - 24).coerceAtLeast(0)
                full.substring(start, end)
            } else {
                ""
            }
        }.getOrDefault("")
        if (extracted.isNotEmpty()) return extracted

        if (initialEditorBefore.isNotEmpty()) return initialEditorBefore

        val now = System.currentTimeMillis()
        if (recentSessionTail.isNotEmpty() && now - recentSessionTsMs <= 120_000L) {
            return recentSessionTail
        }
        return ""
    }

    private fun resetTurnState() {
        typoDebounceJob?.cancel()
        typoDebounceJob = null
        currentRawInput = ""
        currentT9Digits = ""
        t9LockedPrefix = ""
        hadBackspaceInTurn = false
        abandonedWrongCode = null
        pendingTouchSamples.clear()
        cachedTurnBeforeCursor = null
    }

    private fun applySnapshot(snap: MegaRimeEngine.EngineSnapshot, codeBeforeAction: String) {
        if (!snap.commitText.isNullOrEmpty()) {
            commitAndLearn(snap.commitText, codeBeforeAction)
        }
        currentRawInput = snap.rawInput
        if (!snap.isComposing) {
            currentT9Digits = ""
            t9LockedPrefix = ""
            cachedTurnBeforeCursor = null
            latestRankedCandidates = emptyList()
            renderGen.incrementAndGet()
            keyboardView.updateComposing("", emptyList(), "")
            return
        } else if (snap.unconsumedT9Digits.isNotEmpty() || t9LockedPrefix.isNotEmpty()) {
            currentT9Digits = snap.unconsumedT9Digits
        }

        // 每词只在首个字母读取一次光标前文，连打后续字母直接复用缓存，消除跨进程 Binder 卡顿
        val before = cachedTurnBeforeCursor ?: readEffectiveBeforeCursor().also { cachedTurnBeforeCursor = it }
        val gen = renderGen.incrementAndGet()
        val t9Snapshot = currentT9Digits
        val enableHabit = prefs.habitLearningEnabled && !isPasswordField
        val enableContext = prefs.contextRerankEnabled && !isPasswordField

        // 将 SQLite 习惯查询与 50 万搭配重排放到后台线程，主线程仅做极轻量 UI 更新（绝不掉帧）
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                CandidateReranker.mergeWithPreedit(
                    rawInput = snap.rawInput,
                    basePreedit = snap.preedit,
                    beforeCursor = before,
                    rimeCandidates = snap.candidates,
                    typoSuggestions = snap.typoSuggestions,
                    habitEngine = habit,
                    collocations = app.collocations,
                    enableHabit = enableHabit,
                    enableContext = enableContext,
                )
            }
            if (renderGen.get() == gen) {
                latestRankedCandidates = outcome.candidates
                keyboardView.updateComposing(outcome.displayPreedit, outcome.candidates, t9Snapshot, snap.rawInput)
            }
        }
    }

    private fun commitAndLearn(text: String, code: String) {
        val before = readEffectiveBeforeCursor()
        currentInputConnection?.commitText(text, 1)
        initialEditorBefore = ""
        if (!isPasswordField && text.isNotEmpty()) {
            recentSessionTail = (recentSessionTail + text).takeLast(18)
            recentSessionTsMs = System.currentTimeMillis()
        }

        if (prefs.habitLearningEnabled && !isPasswordField && code.isNotBlank()) {
            val now = System.currentTimeMillis()
            val prevWord = if (now - lastCommitTsMs <= 8_000L) lastCommittedWord else null
            val prevCode = if (now - lastCommitTsMs <= 8_000L) lastCommittedCode else null
            val wrong = abandonedWrongCode

            val samplesToSave = if (!hadBackspaceInTurn && prefs.adaptiveTouchEnabled) {
                pendingTouchSamples.toList()
            } else {
                emptyList()
            }

            scope.launch(Dispatchers.IO) {
                habit.recordCommit(
                    rawCode = code,
                    committedWord = text,
                    beforeCursor = before,
                    isAbbrevCandidate = code.length <= text.length,
                    previousCommitWord = prevWord,
                    previousCommitCode = prevCode,
                )
                if (!wrong.isNullOrBlank() && wrong != code) {
                    habit.recordTypoCorrection(wrong, text)
                }
                for ((ch, dx, dy) in samplesToSave) {
                    habit.recordTouchOffset(ch, dx, dy)
                }
            }
            lastCommittedWord = text
            lastCommittedCode = code
            lastCommitTsMs = now
        }
        resetTurnState()
    }

    /** 输出符号；若为成对括号/引号（如 “”、（）），自动把光标移入中间。 */
    private fun commitSymbolSmart(symbol: String) {
        val ic = currentInputConnection ?: return
        ic.commitText(symbol, 1)
        if (symbol in PAIRED_SYMBOLS) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT)
        }
    }

    // ===== KeyboardActionListener =====

    override fun onLetterKey(char: Char, normDx: Float, normDy: Float) {
        if (isEnglishMode || isPasswordField || char.isUpperCase()) {
            currentInputConnection?.commitText(char.toString(), 1)
            return
        }
        pendingTouchSamples += Triple(char, normDx, normDy)
        val touchSnapshot = pendingTouchSamples.toList()
        val prevCode = currentRawInput
        typoDebounceJob?.cancel()
        scope.launch {
            if (!app.collocations.isReady) {
                withContext(Dispatchers.IO) { app.collocations.ensureLoaded() }
            }
            if (!engine.isCurrentSchemaMatching(isT9 = false)) {
                engine.ensureStarted(isT9 = false, prefs = prefs)
                refreshBannerOnly()
            }
            val snap = engine.processLetterWithTypo(char.code, touchSnapshot)
            if (!snap.handled && !snap.isComposing && snap.commitText.isNullOrEmpty()) {
                currentInputConnection?.commitText(char.toString(), 1)
            } else {
                applySnapshot(snap, prevCode + char)
                // 若主输入本身合法（如误把 i 打成 u 变成 nuhao / quanlu），停顿 38ms 后异步预测邻键正确词（零卡顿）
                if (snap.isComposing && snap.typoSuggestions.isEmpty() && snap.rawInput.length in 3..12) {
                    val targetOrig = snap.rawInput
                    typoDebounceJob?.cancel()
                    typoDebounceJob = scope.launch {
                        delay(38)
                        if (currentRawInput != targetOrig) return@launch
                        val enriched = engine.probeValidNeighborTypos(targetOrig, touchSnapshot)
                        if (enriched != null && currentRawInput == targetOrig) {
                            applySnapshot(enriched, targetOrig)
                        }
                    }
                }
            }
        }
    }

    override fun onT9Digit(digit: Char) {
        if (isPasswordField) {
            currentInputConnection?.commitText(digit.toString(), 1)
            return
        }
        currentT9Digits += digit
        val prevCode = currentRawInput
        scope.launch {
            if (!app.collocations.isReady) {
                withContext(Dispatchers.IO) { app.collocations.ensureLoaded() }
            }
            // 确保九键方案（wanxiang_t9 或内置 mega_t9）已就绪，绝不把九键按键当纯数字直接打上屏
            if (!engine.isCurrentSchemaMatching(isT9 = true)) {
                engine.ensureStarted(isT9 = true, prefs = prefs)
                refreshBannerOnly()
            }
            val snap = engine.processKey(digit.code)
            if (!snap.handled && !snap.isComposing && snap.commitText.isNullOrEmpty()) {
                // 若此时恰好后台在切换词库，回退本次数字计数并温和提示，绝不乱输纯数字
                currentT9Digits = currentT9Digits.dropLast(1)
                refreshBannerOnly()
            } else {
                applySnapshot(snap, prevCode + digit)
            }
        }
    }

    private fun refreshBannerOnly() {
        if (!::keyboardView.isInitialized) return
        keyboardView.updateStatusBanner(emptyMap(), engine.hasDictReady(), engine.isDeploying)
    }

    override fun onT9SyllableLocked(syllable: String) {
        scope.launch {
            if (!engine.isCurrentSchemaMatching(isT9 = true)) {
                engine.ensureStarted(isT9 = true, prefs = prefs)
            }
            val restDigits = currentT9Digits.drop(syllable.length)
            t9LockedPrefix += syllable
            currentT9Digits = restDigits
            engine.clearComposition()
            var lastSnap: MegaRimeEngine.EngineSnapshot? = null
            val fullSeq = t9LockedPrefix + restDigits
            for (ch in fullSeq) {
                lastSnap = engine.processKey(ch.code)
            }
            if (lastSnap != null) applySnapshot(lastSnap, fullSeq)
        }
    }

    override fun onCommitDirect(text: String) {
        // 拼写中文中途直接点/滑标点：先将当前首选词自动上屏，再紧跟输出该标点（微信输入法流畅逻辑）
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
            val codeSnapshot = currentRawInput
            val topCand = latestRankedCandidates.firstOrNull()
            scope.launch {
                if (topCand != null) {
                    engine.clearComposition()
                    commitAndLearn(topCand.text, codeSnapshot)
                } else {
                    val snap = engine.commitComposition()
                    if (!snap.commitText.isNullOrEmpty()) {
                        commitAndLearn(snap.commitText, codeSnapshot)
                    }
                }
                commitSymbolSmart(text)
                keyboardView.updateComposing("", emptyList(), "")
            }
        } else {
            commitSymbolSmart(text)
        }
    }

    override fun onBackspace() {
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
            if (!hadBackspaceInTurn && currentRawInput.length >= 2) {
                abandonedWrongCode = currentRawInput
            }
            hadBackspaceInTurn = true
            pendingTouchSamples.clear()
            if (currentT9Digits.isNotEmpty()) {
                currentT9Digits = currentT9Digits.dropLast(1)
            } else if (t9LockedPrefix.isNotEmpty()) {
                t9LockedPrefix = t9LockedPrefix.dropLast(1)
            }
            scope.launch {
                val snap = engine.processKey(MegaRimeEngine.KEY_BACKSPACE)
                applySnapshot(snap, currentRawInput)
            }
        } else {
            currentInputConnection?.deleteSurroundingText(1, 0)
            initialEditorBefore = ""
            if (recentSessionTail.isNotEmpty()) recentSessionTail = recentSessionTail.dropLast(1)
        }
    }

    override fun onBackspaceSwipeWord() {
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
            onClearComposition()
        } else {
            currentInputConnection?.deleteSurroundingText(4, 0)
            initialEditorBefore = ""
            if (recentSessionTail.isNotEmpty()) recentSessionTail = recentSessionTail.dropLast(4)
        }
    }

    override fun onSpace() {
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
            val first = latestRankedCandidates.firstOrNull()
            if (first != null) {
                onCandidateClick(first)
            } else {
                val codeSnapshot = currentRawInput
                scope.launch {
                    val snap = engine.processKey(MegaRimeEngine.KEY_SPACE)
                    applySnapshot(snap, codeSnapshot)
                }
            }
        } else {
            currentInputConnection?.commitText(" ", 1)
        }
    }

    override fun onEnter() {
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
            val raw = currentRawInput
            scope.launch {
                engine.clearComposition()
                currentInputConnection?.commitText(raw, 1)
                resetTurnState()
                keyboardView.updateComposing("", emptyList(), "")
            }
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    override fun onMoveCursor(delta: Int) {
        val code = if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        sendDownUpKeyEvents(code)
    }

    override fun onCandidateClick(candidate: CandidateReranker.RankedCandidate) {
        val codeSnapshot = currentRawInput
        scope.launch {
            if (candidate.rimeIndex >= 0) {
                val snap = engine.selectCandidate(candidate.rimeIndex)
                applySnapshot(snap, codeSnapshot)
            } else if (candidate.rimeIndex == CandidateReranker.PUNCT_CANDIDATE_INDEX) {
                // 九键 1 键弹出的快捷标点候选条
                commitSymbolSmart(candidate.text)
                keyboardView.updateComposing("", emptyList(), "")
            } else {
                engine.clearComposition()
                commitAndLearn(candidate.text, codeSnapshot)
                keyboardView.updateComposing("", emptyList(), "")
            }
        }
    }

    override fun onCandidateLongPress(candidate: CandidateReranker.RankedCandidate) {
        if (candidate.rimeIndex == CandidateReranker.PUNCT_CANDIDATE_INDEX) return
        val codeSnapshot = currentRawInput
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(candidate.text)
            .setItems(arrayOf("置顶为首选", "遗忘此词")) { _, which ->
                if (which == 0) {
                    habit.pinWord(codeSnapshot, candidate.text)
                    Toast.makeText(this, "已置顶", Toast.LENGTH_SHORT).show()
                } else {
                    habit.forgetWord(candidate.text)
                    if (candidate.rimeIndex >= 0) {
                        scope.launch { runCatching { engine.deleteCandidate(candidate.rimeIndex) } }
                    }
                    Toast.makeText(this, "已遗忘", Toast.LENGTH_SHORT).show()
                }
            }
            .create()
        dlg.window?.apply {
            attributes = attributes.apply {
                token = keyboardView.windowToken
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
        runCatching { dlg.show() }
    }

    override fun onClearComposition() {
        scope.launch {
            if (engine.isStarted && !engine.isDeploying) {
                engine.clearComposition()
            }
            resetTurnState()
            keyboardView.updateComposing("", emptyList(), "")
        }
    }

    override fun onToggleLayout(newMode: KeyboardLayoutMode) {
        prefs.layoutMode = newMode
        isEnglishMode = false
        val isT9 = newMode == KeyboardLayoutMode.T9_9
        scope.launch {
            runCatching { engine.switchMode(isT9 = isT9, prefs = prefs) }
            resetTurnState()
            keyboardView.updateComposing("", emptyList(), "")
        }
    }

    override fun onToggleEnglish(englishMode: Boolean) {
        isEnglishMode = englishMode
        if (currentRawInput.isNotEmpty()) onClearComposition()
    }

    override fun onOpenAppSettings() {
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun onHideKeyboard() {
        requestHideSelf(0)
    }

    companion object {
        private val PAIRED_SYMBOLS = setOf("“”", "‘’", "（）", "【】", "《》", "\"\"", "''", "()", "[]", "{}")
    }
}
