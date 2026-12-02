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
 * megaMyIME 原生 Android 输入法服务。
 *
 * 保障：
 * - 26 键与九宫格（T9）无缝切换；九键切英文自动切为 26 键英文键盘，切中文回到九键；
 * - 每次按键/选词读取光标前文（getTextBeforeCursor），驱动跨词上下文重排；
 * - 密码框自动停学并直通英文；
 * - 引擎未就绪或部署中不吞键。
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

    private fun targetSchema(): String =
        if (prefs.layoutMode == KeyboardLayoutMode.T9_9) "wanxiang_t9" else "wanxiang"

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
            isEnglishMode = true
            keyboardView.setEnglishMode(true)
        }
        ensureEngineReady(clearComp = true)
    }

    private fun ensureEngineReady(clearComp: Boolean = false) {
        refreshKeyboardUi()
        scope.launch {
            if (engine.hasDictReady()) {
                runCatching {
                    engine.ensureStarted(targetSchema(), prefs)
                    if (clearComp) engine.clearComposition()
                }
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
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshKeyboardUi() {
        if (!::keyboardView.isInitialized) return
        val offsets = if (prefs.adaptiveTouchEnabled) habit.loadAllTouchOffsets() else emptyMap()
        keyboardView.refreshPreferences(
            offsets = offsets,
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

    private fun readBeforeCursor(): String =
        runCatching { currentInputConnection?.getTextBeforeCursor(10, 0)?.toString().orEmpty() }.getOrDefault("")

    private fun resetTurnState() {
        currentRawInput = ""
        currentT9Digits = ""
        t9LockedPrefix = ""
        hadBackspaceInTurn = false
        abandonedWrongCode = null
        pendingTouchSamples.clear()
    }

    private fun applySnapshot(snap: MegaRimeEngine.EngineSnapshot, codeBeforeAction: String) {
        if (!snap.commitText.isNullOrEmpty()) {
            commitAndLearn(snap.commitText, codeBeforeAction)
        }
        currentRawInput = snap.rawInput
        if (!snap.isComposing) {
            currentT9Digits = ""
            t9LockedPrefix = ""
        }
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
        if (isEnglishMode || isPasswordField || !engine.hasDictReady() || engine.isDeploying) {
            currentInputConnection?.commitText(char.toString(), 1)
            return
        }
        pendingTouchSamples += Triple(char, normDx, normDy)
        val prevCode = currentRawInput
        scope.launch {
            if (!engine.isStarted || engine.currentSchemaId != "wanxiang") {
                engine.ensureStarted("wanxiang", prefs)
            }
            val snap = engine.processKey(char.code)
            if (!snap.handled && !snap.isComposing && snap.commitText.isNullOrEmpty()) {
                // 永不吞键：若引擎未能消费，直接直出字母
                currentInputConnection?.commitText(char.toString(), 1)
            } else {
                applySnapshot(snap, prevCode + char)
            }
        }
    }

    override fun onT9Digit(digit: Char) {
        if (isPasswordField || !engine.hasDictReady() || engine.isDeploying) {
            currentInputConnection?.commitText(digit.toString(), 1)
            return
        }
        currentT9Digits += digit
        val prevCode = currentRawInput
        scope.launch {
            if (!engine.isStarted || engine.currentSchemaId != "wanxiang_t9") {
                engine.ensureStarted("wanxiang_t9", prefs)
            }
            val snap = engine.processKey(digit.code)
            if (!snap.handled && !snap.isComposing && snap.commitText.isNullOrEmpty()) {
                currentT9Digits = currentT9Digits.dropLast(1)
                currentInputConnection?.commitText(digit.toString(), 1)
            } else {
                applySnapshot(snap, prevCode + digit)
            }
        }
    }

    override fun onT9SyllableLocked(syllable: String) {
        // wanxiang_t9 原生支持小写拼音字母 + 剩余 T9 数字混输，无需切换 schema！
        scope.launch {
            if (!engine.hasDictReady() || engine.isDeploying) return@launch
            if (!engine.isStarted || engine.currentSchemaId != "wanxiang_t9") {
                engine.ensureStarted("wanxiang_t9", prefs)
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
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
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
        }
    }

    override fun onBackspaceSwipeWord() {
        if (currentRawInput.isNotEmpty() && engine.isStarted && !engine.isDeploying) {
            onClearComposition()
        } else {
            currentInputConnection?.deleteSurroundingText(4, 0)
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
            } else {
                engine.clearComposition()
                commitAndLearn(candidate.text, codeSnapshot)
                keyboardView.updateComposing("", emptyList(), "")
            }
        }
    }

    override fun onCandidateLongPress(candidate: CandidateReranker.RankedCandidate) {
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
        val schema = if (newMode == KeyboardLayoutMode.T9_9) "wanxiang_t9" else "wanxiang"
        scope.launch {
            if (engine.hasDictReady() && !engine.isDeploying) {
                runCatching { engine.ensureStarted(schema, prefs) }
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
