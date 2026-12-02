package org.megarecharge.myime.ime

import android.app.AlertDialog
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.megarecharge.myime.MegaApp
import org.megarecharge.myime.data.KeyboardLayoutMode
import org.megarecharge.myime.engine.MegaRimeEngine
import org.megarecharge.myime.ui.MainActivity

/**
 * megaMyIME 纯净原生 Android 输入法服务。
 *
 * 核心交互与习惯联动：
 * 1. 每次按键/选词主动读取 InputConnection.getTextBeforeCursor(10, 0)，驱动 L2 跨词上下文重排；
 * 2. 自动识别密码输入框并冻结所有习惯学习；
 * 3. 连续上屏 8 秒内自动学习组合短语；退格修正后自动学习手滑误拼对；干净上屏后自动校准手指触控热区偏移。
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
    private var latestRankedCandidates: List<CandidateReranker.RankedCandidate> = emptyList()
    private var hadBackspaceInTurn = false
    private var abandonedWrongCode: String? = null
    private val pendingTouchSamples = mutableListOf<Triple<Char, Float, Float>>()

    // 连续上屏短语记忆窗口
    private var lastCommittedWord: String? = null
    private var lastCommittedCode: String? = null
    private var lastCommitTsMs: Long = 0L

    override fun onCreateInputView(): View {
        keyboardView = MegaKeyboardView(this, prefs, app.clipboard, this)
        scope.launch {
            if (engine.hasDictReady()) {
                val targetSchema = if (prefs.layoutMode == KeyboardLayoutMode.T9_9) "wanxiang_t9" else "wanxiang"
                runCatching {
                    engine.ensureStarted(false)
                    engine.switchSchema(targetSchema)
                }
            }
            refreshKeyboardUi()
        }
        return keyboardView
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        isPasswordField = isPasswordInput(info)
        resetTurnState()
        scope.launch {
            if (engine.hasDictReady()) {
                val targetSchema = if (prefs.layoutMode == KeyboardLayoutMode.T9_9) "wanxiang_t9" else "wanxiang"
                runCatching {
                    engine.ensureStarted(false)
                    engine.switchSchema(targetSchema)
                    engine.clearComposition()
                }
            }
            refreshKeyboardUi()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        scope.launch {
            if (engine.isStarted) runCatching { engine.clearComposition() }
            resetTurnState()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshKeyboardUi() {
        if (!::keyboardView.isInitialized) return
        val offsets = if (prefs.adaptiveTouchEnabled) habit.loadAllTouchOffsets() else emptyMap()
        keyboardView.refreshPreferences(offsets, engine.hasDictReady())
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

    private fun readBeforeCursor(): String =
        runCatching { currentInputConnection?.getTextBeforeCursor(10, 0)?.toString().orEmpty() }.getOrDefault("")

    private fun resetTurnState() {
        currentRawInput = ""
        currentT9Digits = ""
        hadBackspaceInTurn = false
        abandonedWrongCode = null
        pendingTouchSamples.clear()
    }

    private fun applySnapshot(snap: MegaRimeEngine.EngineSnapshot, codeBeforeAction: String) {
        if (!snap.commitText.isNullOrEmpty()) {
            commitAndLearn(snap.commitText, codeBeforeAction)
        }
        currentRawInput = snap.rawInput
        if (!snap.isComposing) currentT9Digits = ""
        val before = readBeforeCursor()
        val ranked = CandidateReranker.merge(
            rawInput = snap.rawInput,
            beforeCursor = before,
            rimeCandidates = snap.candidates,
            habitEngine = habit,
            enableHabit = prefs.habitLearningEnabled && !isPasswordField,
            enableContext = prefs.contextRerankEnabled,
        )
        latestRankedCandidates = ranked
        keyboardView.updateComposing(snap.preedit, ranked, currentT9Digits)
    }

    private fun commitAndLearn(text: String, code: String) {
        val before = readBeforeCursor()
        currentInputConnection?.commitText(text, 1)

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

    // ===== KeyboardActionListener =====

    override fun onLetterKey(char: Char, normDx: Float, normDy: Float) {
        if (isEnglishMode || isPasswordField || !engine.hasDictReady()) {
            currentInputConnection?.commitText(char.toString(), 1)
            return
        }
        pendingTouchSamples += Triple(char, normDx, normDy)
        val prevCode = currentRawInput
        scope.launch {
            val snap = engine.processKey(char.code)
            applySnapshot(snap, prevCode + char)
        }
    }

    override fun onT9Digit(digit: Char) {
        if (isEnglishMode || isPasswordField || !engine.hasDictReady()) {
            currentInputConnection?.commitText(digit.toString(), 1)
            return
        }
        currentT9Digits += digit
        val prevCode = currentRawInput
        scope.launch {
            val snap = engine.processKey(digit.code)
            applySnapshot(snap, prevCode + digit)
        }
    }

    override fun onT9SyllableLocked(syllable: String) {
        // 锁定左侧音节：直接向 26 键或 T9 引擎注入该音节以精准过滤
        scope.launch {
            if (!engine.hasDictReady()) return@launch
            engine.switchSchema("wanxiang")
            engine.clearComposition()
            var lastSnap: MegaRimeEngine.EngineSnapshot? = null
            for (ch in syllable) {
                lastSnap = engine.processKey(ch.code)
            }
            // 保留剩余未消费的 T9 数字
            val rest = currentT9Digits.drop(syllable.length)
            currentT9Digits = rest
            if (lastSnap != null) applySnapshot(lastSnap, syllable)
        }
    }

    override fun onCommitDirect(text: String) {
        if (currentRawInput.isNotEmpty() && engine.isStarted) {
            val codeSnapshot = currentRawInput
            scope.launch {
                val snap = engine.commitComposition()
                if (!snap.commitText.isNullOrEmpty()) {
                    commitAndLearn(snap.commitText, codeSnapshot)
                }
                currentInputConnection?.commitText(text, 1)
                keyboardView.updateComposing("", emptyList(), "")
            }
        } else {
            currentInputConnection?.commitText(text, 1)
        }
    }

    override fun onBackspace() {
        if (currentRawInput.isNotEmpty() && engine.isStarted) {
            if (!hadBackspaceInTurn && currentRawInput.length >= 2) {
                abandonedWrongCode = currentRawInput
            }
            hadBackspaceInTurn = true
            pendingTouchSamples.clear()
            if (currentT9Digits.isNotEmpty()) currentT9Digits = currentT9Digits.dropLast(1)
            scope.launch {
                val snap = engine.processKey(MegaRimeEngine.KEY_BACKSPACE)
                applySnapshot(snap, currentRawInput)
            }
        } else {
            currentInputConnection?.deleteSurroundingText(1, 0)
        }
    }

    override fun onBackspaceSwipeWord() {
        if (currentRawInput.isNotEmpty() && engine.isStarted) {
            onClearComposition()
        } else {
            // 退格左滑删除光标前 4 个字（快速整词删除）
            currentInputConnection?.deleteSurroundingText(4, 0)
        }
    }

    override fun onSpace() {
        if (currentRawInput.isNotEmpty() && engine.isStarted) {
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
        if (currentRawInput.isNotEmpty() && engine.isStarted) {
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
            } else {
                // 来自习惯大脑的直达词（上下文/简拼/纠错）：直接上屏并清空 Rime 缓冲
                engine.clearComposition()
                commitAndLearn(candidate.text, codeSnapshot)
                keyboardView.updateComposing("", emptyList(), "")
            }
        }
    }

    override fun onCandidateLongPress(candidate: CandidateReranker.RankedCandidate) {
        val codeSnapshot = currentRawInput
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("管理词条：「${candidate.text}」")
            .setItems(arrayOf("置顶为当前编码首选", "遗忘此词（不再优先推荐）")) { _, which ->
                if (which == 0) {
                    habit.pinWord(codeSnapshot, candidate.text)
                    Toast.makeText(this, "已置顶「${candidate.text}」", Toast.LENGTH_SHORT).show()
                } else {
                    habit.forgetWord(candidate.text)
                    if (candidate.rimeIndex >= 0) {
                        scope.launch { runCatching { engine.deleteCandidate(candidate.rimeIndex) } }
                    }
                    Toast.makeText(this, "已遗忘「${candidate.text}」", Toast.LENGTH_SHORT).show()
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
            if (engine.isStarted) {
                engine.clearComposition()
            }
            resetTurnState()
            keyboardView.updateComposing("", emptyList(), "")
        }
    }

    override fun onToggleLayout(newMode: KeyboardLayoutMode) {
        prefs.layoutMode = newMode
        val schema = if (newMode == KeyboardLayoutMode.T9_9) "wanxiang_t9" else "wanxiang"
        scope.launch {
            if (engine.hasDictReady()) {
                runCatching { engine.switchSchema(schema) }
            }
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
}
