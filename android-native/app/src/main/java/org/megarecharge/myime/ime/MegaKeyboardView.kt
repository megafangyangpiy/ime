package org.megarecharge.myime.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.megarecharge.myime.data.KeyboardLayoutMode
import org.megarecharge.myime.data.MegaClipboardManager
import org.megarecharge.myime.data.MegaPrefs
import org.megarecharge.myime.habit.MegaHabitEngine
import kotlin.math.abs
import kotlin.math.hypot

/**
 * megaMyIME 微信输入法风格原生键盘视图：
 * - 26 键全键盘上滑快输：上排数字 1-0，中下排常用标点与成对引号/括号（自动光标居中），，/。上滑秒出 ！/？；
 * - 九宫格 T9：左侧常驻高频标点滑动列、1 键顶栏标点快选、123 键直达 3×3 数字小键盘；
 * - 分类符号面板（常用 / 数字小键盘 / 中文 / 英文 / 序号数学）+ 剪贴板 + Emoji。
 */
class MegaKeyboardView(
    context: Context,
    private val prefs: MegaPrefs,
    private val clipboard: MegaClipboardManager,
    private val listener: KeyboardActionListener,
) : LinearLayout(context) {

    interface KeyboardActionListener {
        fun onLetterKey(char: Char, normDx: Float, normDy: Float)
        fun onT9Digit(digit: Char)
        fun onT9SyllableLocked(syllable: String)
        fun onCommitDirect(text: String)
        fun onBackspace()
        fun onBackspaceSwipeWord()
        fun onSpace()
        fun onEnter()
        fun onMoveCursor(delta: Int)
        fun onCandidateClick(candidate: CandidateReranker.RankedCandidate)
        fun onCandidateLongPress(candidate: CandidateReranker.RankedCandidate)
        fun onClearComposition()
        fun onToggleLayout(newMode: KeyboardLayoutMode)
        fun onToggleEnglish(englishMode: Boolean)
        fun onOpenAppSettings()
        fun onHideKeyboard()
    }

    private enum class PanelMode { KEYBOARD, EXPANDED_CANDIDATES, SYMBOLS, NUMPAD, CLIPBOARD, EMOJI }
    private enum class SymCategory(val label: String) {
        COMMON("常用"),
        CHINESE("中文"),
        ENGLISH("英文"),
        MATH("序号"),
    }

    private var palette = KeyboardTheme.resolve(context, prefs.themeId)
    private var layoutMode = prefs.layoutMode
    private var panelMode = PanelMode.KEYBOARD
    private var symCategory = SymCategory.COMMON
    private var isEnglishMode = false
    private var isShiftUpper = false
    private var candidates: List<CandidateReranker.RankedCandidate> = emptyList()
    private var t9Syllables: List<String> = emptyList()
    private var touchOffsets: Map<Char, MegaHabitEngine.TouchOffset> = emptyMap()
    private var isComposingNow = false
    private var currentRawInput = ""

    private val setupBanner: TextView
    private val preeditBar: LinearLayout
    private val preeditText: TextView
    private val preeditClearBtn: TextView
    private val topDivider: View
    private val topStrip: FrameLayout
    private val toolbarRow: LinearLayout
    private val candidateRow: LinearLayout
    private val candidateScroll: HorizontalScrollView
    private val candidateList: LinearLayout
    private val expandBtn: TextView
    private val bodyContainer: FrameLayout
    private val qwertyCanvas: QwertyCanvasView
    private val t9Root: LinearLayout
    private val t9SyllableList: LinearLayout
    private val expandedGridScroll: ScrollView
    private val expandedGrid: LinearLayout
    private val symbolPanel: LinearLayout
    private val numpadPanel: LinearLayout
    private val clipPanel: LinearLayout
    private val emojiPanel: LinearLayout
    private val bottomLiftSpacer: View
    private val modeSwitchChip: TextView

    private val candidatePool = ArrayList<TextView>(24)
    private var firstCandBg: GradientDrawable? = null
    private val t9Handler = Handler(Looper.getMainLooper())

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    private fun roundedBg(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(radiusDp)
        setColor(color)
    }

    private fun keyCapDrawable(normalColor: Int, pressedColor: Int, radiusDp: Float = 6.5f): StateListDrawable {
        fun makeLayer(fill: Int): LayerDrawable {
            val shadow = roundedBg(palette.shadow, radiusDp)
            val face = roundedBg(fill, radiusDp)
            return LayerDrawable(arrayOf(shadow, face)).apply {
                setLayerInset(0, 0, dp(1), 0, 0)
                setLayerInset(1, 0, 0, 0, dp(1))
            }
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), makeLayer(pressedColor))
            addState(intArrayOf(), makeLayer(normalColor))
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.bg)

        setupBanner = TextView(context).apply {
            text = "正在编译词库..."
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(palette.accentText)
            setBackgroundColor(palette.accentBg)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            visibility = View.GONE
            setOnClickListener { listener.onOpenAppSettings() }
        }
        addView(setupBanner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 顶部固定 50dp 高度条（待选拼音与候选词内嵌在同一固定高度条内，打字时键盘绝不上下跳动，杜绝误触！）
        topStrip = FrameLayout(context).apply {
            setBackgroundColor(palette.toolbarBg)
        }
        addView(topStrip, LayoutParams(LayoutParams.MATCH_PARENT, dp(50)))

        toolbarRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        modeSwitchChip = makeToolbarChip(if (layoutMode == KeyboardLayoutMode.QWERTY_26) "九键" else "26键") {
            haptic()
            val next = if (layoutMode == KeyboardLayoutMode.QWERTY_26) KeyboardLayoutMode.T9_9 else KeyboardLayoutMode.QWERTY_26
            isEnglishMode = false
            setLayoutMode(next)
            listener.onToggleLayout(next)
        }
        toolbarRow.addView(modeSwitchChip)
        toolbarRow.addView(makeToolbarChip("符号") {
            haptic()
            toggleSubPanel(PanelMode.SYMBOLS)
        })
        toolbarRow.addView(makeToolbarChip("表情") {
            haptic()
            toggleSubPanel(PanelMode.EMOJI)
        })
        toolbarRow.addView(makeToolbarChip("剪贴板") {
            haptic()
            toggleSubPanel(PanelMode.CLIPBOARD)
        })
        toolbarRow.addView(View(context), LayoutParams(0, 1, 1f))
        toolbarRow.addView(makeToolbarChip("设置") {
            haptic()
            listener.onOpenAppSettings()
        })
        toolbarRow.addView(makeToolbarChip("⌄") {
            haptic()
            listener.onHideKeyboard()
        })
        topStrip.addView(toolbarRow, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // preeditBar 内嵌在候选容器顶部的 15dp 紧凑行内，绝不撑开键盘高度
        preeditBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(1), dp(6), 0)
            visibility = View.INVISIBLE
        }
        preeditText = TextView(context).apply {
            textSize = 11.5f
            maxLines = 1
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.START
        }
        preeditClearBtn = TextView(context).apply {
            text = "✕"
            textSize = 11f
            includeFontPadding = false
            setPadding(dp(8), 0, dp(4), 0)
            setOnClickListener {
                haptic()
                listener.onClearComposition()
            }
        }
        preeditBar.addView(preeditText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        preeditBar.addView(preeditClearBtn)

        candidateRow = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
        }
        candidateRow.addView(preeditBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(16)))

        val candMainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        candidateList = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        // 预分配 24 个可复用候选词 TextView，按键时零对象创建、零 GC 卡顿
        repeat(24) {
            val tv = TextView(context).apply {
                textSize = 16.5f
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
                setPadding(dp(11), dp(2), dp(11), dp(2))
                visibility = View.GONE
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply {
                    marginEnd = dp(4)
                }
            }
            candidatePool += tv
            candidateList.addView(tv)
        }
        candidateScroll.addView(candidateList)
        expandBtn = TextView(context).apply {
            text = "▾"
            textSize = 17f
            gravity = Gravity.CENTER
            setOnClickListener {
                haptic()
                if (candidates.firstOrNull()?.rimeIndex == CandidateReranker.PUNCT_CANDIDATE_INDEX) {
                    updateComposing("", emptyList(), "")
                } else {
                    toggleSubPanel(PanelMode.EXPANDED_CANDIDATES)
                }
            }
        }
        candMainRow.addView(candidateScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        candMainRow.addView(expandBtn, LayoutParams(dp(40), LayoutParams.MATCH_PARENT))
        candidateRow.addView(candMainRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        topStrip.addView(candidateRow, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        topDivider = View(context).apply { setBackgroundColor(palette.divider) }
        addView(topDivider, LayoutParams(LayoutParams.MATCH_PARENT, 1))

        bodyContainer = FrameLayout(context)
        addView(bodyContainer, LayoutParams(LayoutParams.MATCH_PARENT, computeBodyHeight()))

        qwertyCanvas = QwertyCanvasView(context)
        t9Root = LinearLayout(context).apply { orientation = HORIZONTAL }
        t9SyllableList = LinearLayout(context).apply { orientation = VERTICAL }
        buildT9Keyboard()

        expandedGridScroll = ScrollView(context)
        expandedGrid = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        expandedGridScroll.addView(expandedGrid)

        symbolPanel = LinearLayout(context).apply { orientation = VERTICAL }
        buildSymbolPanel()

        numpadPanel = LinearLayout(context).apply { orientation = HORIZONTAL }
        buildNumpadPanel()

        clipPanel = LinearLayout(context).apply { orientation = VERTICAL }
        emojiPanel = LinearLayout(context).apply { orientation = VERTICAL }
        buildEmojiPanel()

        bodyContainer.addView(qwertyCanvas, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(t9Root, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(expandedGridScroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(symbolPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(numpadPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(clipPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(emojiPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 底部防误触抬高留白区（吸收边缘误触，避免与全面屏底部上滑手势冲突）
        bottomLiftSpacer = View(context).apply {
            setBackgroundColor(palette.bg)
            isClickable = true
        }
        addView(bottomLiftSpacer, LayoutParams(LayoutParams.MATCH_PARENT, dp(prefs.bottomLiftDp)))

        applyThemeAndSize()
        syncVisiblePanel()
    }

    private fun computeBodyHeight(): Int {
        val base = dp(234)
        val hFactor = prefs.keyboardHeightPercent / 100f
        val kFactor = 0.65f + 0.35f * (prefs.keySizePercent / 100f)
        return (base * hFactor * kFactor).toInt()
    }

    private fun makeToolbarChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER
        setTextColor(palette.funcText)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(2)
        }
        setOnClickListener { onClick() }
    }

    fun setEnglishMode(english: Boolean) {
        isEnglishMode = english
        syncVisiblePanel()
        qwertyCanvas.invalidate()
    }

    fun updateStatusBanner(
        offsets: Map<Char, MegaHabitEngine.TouchOffset>,
        dictReady: Boolean,
        isDeploying: Boolean,
    ) {
        touchOffsets = offsets
        when {
            isDeploying -> {
                setupBanner.text = "正在编译词库..."
                setupBanner.visibility = View.VISIBLE
            }
            !dictReady -> {
                setupBanner.text = "点击打开设置"
                setupBanner.visibility = View.VISIBLE
            }
            else -> setupBanner.visibility = View.GONE
        }
    }

    fun refreshPreferences(
        offsets: Map<Char, MegaHabitEngine.TouchOffset>,
        dictReady: Boolean,
        isDeploying: Boolean = false,
    ) {
        layoutMode = prefs.layoutMode
        updateStatusBanner(offsets, dictReady, isDeploying)
        modeSwitchChip.text = if (layoutMode == KeyboardLayoutMode.QWERTY_26) "九键" else "26键"
        applyThemeAndSize()
        syncVisiblePanel()
    }

    fun setLayoutMode(mode: KeyboardLayoutMode) {
        layoutMode = mode
        modeSwitchChip.text = if (mode == KeyboardLayoutMode.QWERTY_26) "九键" else "26键"
        panelMode = PanelMode.KEYBOARD
        syncVisiblePanel()
    }

    /** 九键 1 键：直接在候选栏弹出常用标点快选条，不打断九键输入。 */
    private fun showQuickPunctCandidates() {
        val quick = listOf("，", "。", "？", "！", "、", "：", "；", "“”", "（）", "《》", "…", "～", "—", "@", ".")
            .map { CandidateReranker.RankedCandidate(it, CandidateReranker.PUNCT_CANDIDATE_INDEX) }
        updateComposing("", quick, "")
    }

    fun updateComposing(
        preedit: String,
        ranked: List<CandidateReranker.RankedCandidate>,
        t9Digits: String,
        rawInput: String = "",
    ) {
        candidates = ranked
        val isPunctStrip = ranked.firstOrNull()?.rimeIndex == CandidateReranker.PUNCT_CANDIDATE_INDEX
        val composing = preedit.isNotEmpty() || ranked.isNotEmpty()
        isComposingNow = composing && !isPunctStrip
        currentRawInput = if (isComposingNow) rawInput else ""
        preeditBar.visibility = if (preedit.isNotEmpty()) View.VISIBLE else View.INVISIBLE
        preeditText.text = preedit
        preeditText.setTextColor(palette.candidateFirstText)
        preeditClearBtn.setTextColor(palette.hintText)
        expandBtn.text = if (isPunctStrip) "✕" else "▾"

        toolbarRow.visibility = if (composing) View.GONE else View.VISIBLE
        candidateRow.visibility = if (composing) View.VISIBLE else View.GONE

        if (!composing && panelMode == PanelMode.EXPANDED_CANDIDATES) {
            panelMode = PanelMode.KEYBOARD
            syncVisiblePanel()
        }

        renderCandidates()
        if (layoutMode == KeyboardLayoutMode.T9_9 && !isEnglishMode) {
            t9Syllables = CandidateReranker.extractT9Syllables(t9Digits)
            renderT9Syllables()
        }
        if (panelMode == PanelMode.EXPANDED_CANDIDATES) {
            renderExpandedCandidates()
        }
    }

    private fun applyThemeAndSize() {
        palette = KeyboardTheme.resolve(context, prefs.themeId)
        setBackgroundColor(palette.bg)
        setupBanner.setBackgroundColor(palette.accentBg)
        setupBanner.setTextColor(palette.accentText)
        preeditBar.setBackgroundColor(palette.toolbarBg)
        topStrip.setBackgroundColor(palette.toolbarBg)
        topDivider.setBackgroundColor(palette.divider)
        for (i in 0 until toolbarRow.childCount) {
            (toolbarRow.getChildAt(i) as? TextView)?.setTextColor(palette.funcText)
        }
        expandBtn.setTextColor(palette.funcText)
        bodyContainer.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, computeBodyHeight())
        bottomLiftSpacer.setBackgroundColor(palette.bg)
        bottomLiftSpacer.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(prefs.bottomLiftDp))
        qwertyCanvas.rebuildLayout()
        t9Root.removeAllViews()
        buildT9Keyboard()
        renderT9Syllables()
        symbolPanel.removeAllViews()
        buildSymbolPanel()
        numpadPanel.removeAllViews()
        buildNumpadPanel()
        emojiPanel.removeAllViews()
        buildEmojiPanel()
    }

    private fun toggleSubPanel(target: PanelMode) {
        panelMode = if (panelMode == target) PanelMode.KEYBOARD else target
        if (panelMode == PanelMode.CLIPBOARD) renderClipboardPanel()
        if (panelMode == PanelMode.EXPANDED_CANDIDATES) renderExpandedCandidates()
        if (panelMode == PanelMode.SYMBOLS) {
            symbolPanel.removeAllViews()
            buildSymbolPanel()
        }
        syncVisiblePanel()
    }

    private fun syncVisiblePanel() {
        val showQwerty = panelMode == PanelMode.KEYBOARD &&
            (layoutMode == KeyboardLayoutMode.QWERTY_26 || isEnglishMode)
        val showT9 = panelMode == PanelMode.KEYBOARD &&
            layoutMode == KeyboardLayoutMode.T9_9 && !isEnglishMode

        qwertyCanvas.visibility = if (showQwerty) View.VISIBLE else View.GONE
        t9Root.visibility = if (showT9) View.VISIBLE else View.GONE
        expandedGridScroll.visibility = if (panelMode == PanelMode.EXPANDED_CANDIDATES) View.VISIBLE else View.GONE
        symbolPanel.visibility = if (panelMode == PanelMode.SYMBOLS) View.VISIBLE else View.GONE
        numpadPanel.visibility = if (panelMode == PanelMode.NUMPAD) View.VISIBLE else View.GONE
        clipPanel.visibility = if (panelMode == PanelMode.CLIPBOARD) View.VISIBLE else View.GONE
        emojiPanel.visibility = if (panelMode == PanelMode.EMOJI) View.VISIBLE else View.GONE
    }

    private fun renderCandidates() {
        val bgFirst = firstCandBg ?: roundedBg(palette.candidateFirstBg, 7f).also { firstCandBg = it }
        bgFirst.setColor(palette.candidateFirstBg)
        val count = minOf(candidates.size, candidatePool.size)
        for (i in 0 until candidatePool.size) {
            val tv = candidatePool[i]
            if (i < count) {
                val cand = candidates[i]
                tv.visibility = View.VISIBLE
                if (tv.text != cand.text) tv.text = cand.text
                if (i == 0) {
                    tv.typeface = Typeface.DEFAULT_BOLD
                    tv.setTextColor(palette.candidateFirstText)
                    if (tv.background !== bgFirst) tv.background = bgFirst
                } else {
                    tv.typeface = Typeface.DEFAULT
                    tv.setTextColor(palette.candidateText)
                    if (tv.background != null) tv.background = null
                }
                tv.setOnClickListener {
                    haptic()
                    listener.onCandidateClick(cand)
                }
                tv.setOnLongClickListener {
                    haptic()
                    listener.onCandidateLongPress(cand)
                    true
                }
            } else {
                if (tv.visibility != View.GONE) tv.visibility = View.GONE
            }
        }
        if (candidateScroll.scrollX != 0) candidateScroll.scrollTo(0, 0)
    }

    private fun renderExpandedCandidates() {
        expandedGrid.removeAllViews()
        val cols = 4
        var row: LinearLayout? = null
        candidates.forEachIndexed { idx, cand ->
            if (idx % cols == 0) {
                row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(6)
                    }
                }
                expandedGrid.addView(row)
            }
            val btn = TextView(context).apply {
                text = cand.text
                textSize = 16.5f
                gravity = Gravity.CENTER
                typeface = if (idx == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (idx == 0) palette.candidateFirstText else palette.keyText)
                background = roundedBg(if (idx == 0) palette.candidateFirstBg else palette.keyBg, 7f)
                setPadding(dp(6), dp(11), dp(6), dp(11))
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    haptic()
                    panelMode = PanelMode.KEYBOARD
                    syncVisiblePanel()
                    listener.onCandidateClick(cand)
                }
                setOnLongClickListener {
                    haptic()
                    listener.onCandidateLongPress(cand)
                    true
                }
            }
            row?.addView(btn)
        }
    }

    // ===== 微信输入法风格九宫格 T9 =====
    private fun buildT9Keyboard() {
        t9Root.setPadding(dp(5), dp(6), dp(5), dp(6))

        val leftCol = LinearLayout(context).apply { orientation = VERTICAL }
        val sylBox = FrameLayout(context).apply {
            background = keyCapDrawable(palette.funcKeyBg, palette.funcKeyBg, 6.5f)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        val sylScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        (t9SyllableList.parent as? ViewGroup)?.removeView(t9SyllableList)
        t9SyllableList.removeAllViews()
        sylScroll.addView(t9SyllableList)
        sylBox.addView(sylScroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        leftCol.addView(sylBox, LayoutParams(LayoutParams.MATCH_PARENT, 0, 3f).apply { bottomMargin = dp(5) })

        val symBtn = makeT9Key("符号", "", isFunc = true) {
            haptic()
            toggleSubPanel(PanelMode.SYMBOLS)
        }
        leftCol.addView(symBtn, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        t9Root.addView(leftCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.05f).apply { marginEnd = dp(5) })

        val centerCol = LinearLayout(context).apply { orientation = VERTICAL }
        val rows = listOf(
            listOf("1" to "，。？！", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
        )
        for (r in rows) {
            val rowView = LinearLayout(context).apply { orientation = HORIZONTAL }
            for ((digit, sub) in r) {
                val cell = makeT9Key(sub, digit, isFunc = false) {
                    haptic()
                    if (digit == "1") {
                        // 微信九键 1 键交互：若在拼写先上屏首选，并在顶栏展开高频标点快选条
                        if (isComposingNow) {
                            val top = candidates.firstOrNull()
                            if (top != null) listener.onCandidateClick(top)
                        }
                        showQuickPunctCandidates()
                    } else {
                        listener.onT9Digit(digit[0])
                    }
                }
                rowView.addView(cell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(5)
                })
            }
            centerCol.addView(rowView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        }

        val bottomRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        bottomRow.addView(makeT9Key("123", "", isFunc = true) {
            haptic()
            toggleSubPanel(PanelMode.NUMPAD)
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) })
        bottomRow.addView(makeT9Key("空格", "", isFunc = false) {
            haptic()
            listener.onSpace()
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.55f).apply { marginEnd = dp(5) })
        bottomRow.addView(makeT9Key("中/英", "", isFunc = true) {
            haptic()
            isEnglishMode = true
            listener.onToggleEnglish(true)
            syncVisiblePanel()
            qwertyCanvas.invalidate()
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) })
        centerCol.addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        t9Root.addView(centerCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 3.65f))

        val rightCol = LinearLayout(context).apply { orientation = VERTICAL }
        val backKey = makeT9Key("⌫", "", isFunc = true) {}
        bindRepeatBackspace(backKey)
        rightCol.addView(backKey, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })

        rightCol.addView(makeT9Key("重输", "，", isFunc = true) {
            haptic()
            if (isComposingNow) listener.onClearComposition() else listener.onCommitDirect("，")
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })

        val periodKey = makeT9Key("。", "？", isFunc = true) {}
        periodKey.setOnTouchListener(object : OnTouchListener {
            var dy0 = 0f
            override fun onTouch(v: View, ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        dy0 = ev.y
                        haptic()
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.isPressed = false
                        if (ev.y - dy0 < -dpF(24f)) listener.onCommitDirect("？") else listener.onCommitDirect("。")
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        return true
                    }
                }
                return false
            }
        })
        rightCol.addView(periodKey, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })

        rightCol.addView(makeT9Key("发送", "", isAccent = true) {
            haptic()
            listener.onEnter()
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        t9Root.addView(rightCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.1f))
    }

    private fun bindRepeatBackspace(target: View) {
        val repeatTask = object : Runnable {
            override fun run() {
                haptic()
                listener.onBackspace()
                t9Handler.postDelayed(this, 65)
            }
        }
        target.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    haptic()
                    listener.onBackspace()
                    t9Handler.postDelayed(repeatTask, 360)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    t9Handler.removeCallbacks(repeatTask)
                    true
                }
                else -> false
            }
        }
    }

    private fun makeT9Key(
        mainLabel: String,
        subLabel: String,
        isFunc: Boolean = false,
        isAccent: Boolean = false,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        val fontScale = 0.86f + 0.14f * (prefs.keySizePercent / 100f)
        val (bg, pressed) = when {
            isAccent -> palette.accentBg to palette.accentPressedBg
            isFunc -> palette.funcKeyBg to palette.funcKeyPressedBg
            else -> palette.keyBg to palette.keyPressedBg
        }
        background = keyCapDrawable(bg, pressed, 6.5f)
        if (subLabel.isNotEmpty()) {
            addView(TextView(context).apply {
                text = subLabel
                textSize = 10f * fontScale
                gravity = Gravity.CENTER
                setTextColor(if (isAccent) palette.accentText else palette.hintText)
            })
        }
        addView(TextView(context).apply {
            text = mainLabel
            textSize = (when {
                mainLabel == "⌫" -> 18f
                mainLabel.length <= 2 -> 15.5f
                else -> 14f
            }) * fontScale
            typeface = when {
                isAccent -> Typeface.DEFAULT_BOLD
                !isFunc && subLabel.isNotEmpty() -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.DEFAULT
            }
            gravity = Gravity.CENTER
            setTextColor(
                when {
                    isAccent -> palette.accentText
                    isFunc -> palette.funcText
                    else -> palette.keyText
                },
            )
        })
        // 实体微缩放回弹动画（按下立刻缩至 0.93x，松手 110ms 弹性回弹）
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(40L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                }
            }
            false
        }
        setOnClickListener { onClick() }
    }

    private fun renderT9Syllables() {
        t9SyllableList.removeAllViews()
        val list = if (t9Syllables.isEmpty()) {
            listOf("，", "。", "？", "！", "、", "：", "“”", "（）", "《》", "…", "～", "@")
        } else {
            t9Syllables
        }
        list.forEachIndexed { idx, item ->
            val tv = TextView(context).apply {
                text = item
                textSize = if (t9Syllables.isEmpty()) 15f else 13.8f
                typeface = Typeface.DEFAULT
                gravity = Gravity.CENTER
                setTextColor(if (t9Syllables.isEmpty()) palette.keyText else palette.funcText)
                setPadding(dp(2), dp(9), dp(2), dp(9))
                setOnClickListener {
                    haptic()
                    if (t9Syllables.isEmpty()) {
                        listener.onCommitDirect(item)
                    } else {
                        listener.onT9SyllableLocked(item)
                    }
                }
            }
            t9SyllableList.addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            if (idx < list.lastIndex) {
                t9SyllableList.addView(
                    View(context).apply { setBackgroundColor(palette.divider) },
                    LayoutParams(LayoutParams.MATCH_PARENT, 1).apply {
                        marginStart = dp(8)
                        marginEnd = dp(8)
                    },
                )
            }
        }
    }

    // ===== 微信输入法风格 3×3 独立数字小键盘（输手机号/金额/验证码神器） =====
    private fun buildNumpadPanel() {
        numpadPanel.setPadding(dp(5), dp(6), dp(5), dp(6))

        // 左侧常用运算/时间符号列
        val leftCol = LinearLayout(context).apply { orientation = VERTICAL }
        for (sym in listOf("+", "-", ":", "/")) {
            leftCol.addView(makeT9Key(sym, "", isFunc = true) {
                haptic()
                listener.onCommitDirect(sym)
            }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = if (sym != "/") dp(5) else 0 })
        }
        numpadPanel.addView(leftCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.0f).apply { marginEnd = dp(5) })

        // 中间 3×4 标准数字盘
        val centerCol = LinearLayout(context).apply { orientation = VERTICAL }
        val numRows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("符号", "0", "."),
        )
        numRows.forEachIndexed { rIdx, r ->
            val rowView = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (item in r) {
                val isSym = item == "符号"
                val cell = makeT9Key(item, "", isFunc = isSym) {
                    haptic()
                    if (isSym) {
                        panelMode = PanelMode.SYMBOLS
                        syncVisiblePanel()
                    } else {
                        listener.onCommitDirect(item)
                    }
                }
                rowView.addView(cell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(5)
                })
            }
            centerCol.addView(rowView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                if (rIdx < 3) bottomMargin = dp(5)
            })
        }
        numpadPanel.addView(centerCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 3.65f))

        // 右侧操作列：⌫、空格、@、返回
        val rightCol = LinearLayout(context).apply { orientation = VERTICAL }
        val backKey = makeT9Key("⌫", "", isFunc = true) {}
        bindRepeatBackspace(backKey)
        rightCol.addView(backKey, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        rightCol.addView(makeT9Key("空格", "", isFunc = true) {
            haptic()
            listener.onSpace()
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        rightCol.addView(makeT9Key("@", "", isFunc = true) {
            haptic()
            listener.onCommitDirect("@")
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        rightCol.addView(makeT9Key("返回", "", isAccent = true) {
            haptic()
            panelMode = PanelMode.KEYBOARD
            syncVisiblePanel()
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        numpadPanel.addView(rightCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.1f))
    }

    // ===== 分类符号面板（常用 / 中文 / 英文 / 序号 + 一键切 123 小键盘） =====
    private fun buildSymbolPanel() {
        symbolPanel.setPadding(dp(6), dp(6), dp(6), dp(6))
        val items = when (symCategory) {
            SymCategory.COMMON -> listOf(
                "，", "。", "？", "！", "、", "：", "；", "“”", "（）", "《》",
                "【】", "…", "—", "～", "·", "@", "#", "%", "&", "*",
                "+", "-", "=", "/", ".", ",", "?", "!", "\"\"", "()",
            )
            SymCategory.CHINESE -> listOf(
                "，", "。", "？", "！", "、", "：", "；", "“”", "‘’", "（）",
                "【】", "《》", "〈〉", "「」", "『』", "…", "—", "～", "·", "￥",
                "℃", "‰", "§", "※", "★", "☆", "✓", "✕", "→", "←",
            )
            SymCategory.ENGLISH -> listOf(
                ",", ".", "?", "!", ":", ";", "\"\"", "''", "()", "[]",
                "{}", "<>", "/", "\\", "|", "_", "-", "+", "=", "*",
                "@", "#", "$", "%", "^", "&", "~", "`", "€", "£",
            )
            SymCategory.MATH -> listOf(
                "1.", "2.", "3.", "4.", "①", "②", "③", "④", "⑤", "⑥",
                "⑦", "⑧", "⑨", "⑩", "±", "×", "÷", "≈", "≠", "≤",
                "≥", "∞", "√", "°", "²", "³", "↑", "↓", "↔", "•",
            )
        }

        // 上部 3 行 × 10 列符号网格
        for (rIdx in 0 until 3) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (cIdx in 0 until 10) {
                val sym = items.getOrElse(rIdx * 10 + cIdx) { "" }
                val btn = TextView(context).apply {
                    text = sym
                    textSize = if (sym.length >= 2) 13.5f else 16f
                    gravity = Gravity.CENTER
                    setTextColor(palette.keyText)
                    background = keyCapDrawable(palette.keyBg, palette.keyPressedBg, 6f)
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (cIdx < 9) marginEnd = dp(4)
                    }
                    setOnClickListener {
                        haptic()
                        listener.onCommitDirect(sym)
                    }
                }
                row.addView(btn)
            }
            symbolPanel.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        }

        // 底部分类栏：[常用] [中文] [英文] [序号] [123] [⌫] [返回]
        val bottomBar = LinearLayout(context).apply { orientation = HORIZONTAL }
        for (cat in SymCategory.entries) {
            val active = symCategory == cat
            val tab = TextView(context).apply {
                text = cat.label
                textSize = 13f
                typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                gravity = Gravity.CENTER
                setTextColor(if (active) palette.candidateFirstText else palette.funcText)
                background = keyCapDrawable(
                    if (active) palette.candidateFirstBg else palette.funcKeyBg,
                    palette.funcKeyPressedBg,
                    6f,
                )
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) }
                setOnClickListener {
                    haptic()
                    symCategory = cat
                    symbolPanel.removeAllViews()
                    buildSymbolPanel()
                }
            }
            bottomBar.addView(tab)
        }
        bottomBar.addView(TextView(context).apply {
            text = "123"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.funcText)
            background = keyCapDrawable(palette.funcKeyBg, palette.funcKeyPressedBg, 6f)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) }
            setOnClickListener {
                haptic()
                panelMode = PanelMode.NUMPAD
                syncVisiblePanel()
            }
        })
        val delBtn = TextView(context).apply {
            text = "⌫"
            textSize = 16.5f
            gravity = Gravity.CENTER
            setTextColor(palette.funcText)
            background = keyCapDrawable(palette.funcKeyBg, palette.funcKeyPressedBg, 6f)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) }
        }
        bindRepeatBackspace(delBtn)
        bottomBar.addView(delBtn)

        bottomBar.addView(TextView(context).apply {
            text = "返回"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(palette.accentText)
            background = keyCapDrawable(palette.accentBg, palette.accentPressedBg, 6f)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.2f)
            setOnClickListener {
                haptic()
                panelMode = PanelMode.KEYBOARD
                syncVisiblePanel()
            }
        })
        symbolPanel.addView(bottomBar, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    // ===== 剪贴板面板 =====
    private fun renderClipboardPanel() {
        clipPanel.removeAllViews()
        clipPanel.setPadding(dp(10), dp(8), dp(10), dp(8))
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "剪贴板"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.funcText)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "清空"
            textSize = 13f
            setTextColor(palette.accentBg)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                clipboard.clearUnpinned()
                renderClipboardPanel()
            }
        })
        header.addView(TextView(context).apply {
            text = "返回"
            textSize = 13f
            setTextColor(palette.funcText)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener {
                panelMode = PanelMode.KEYBOARD
                syncVisiblePanel()
            }
        })
        clipPanel.addView(header)

        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val items = clipboard.getAll()
        if (items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "暂无记录"
                gravity = Gravity.CENTER
                setTextColor(palette.hintText)
                setPadding(0, dp(42), 0, 0)
            })
        } else {
            for (clip in items) {
                list.addView(TextView(context).apply {
                    text = (if (clip.pinned) "📌 " else "") + clip.text.replace('\n', ' ')
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    textSize = 14f
                    setTextColor(palette.keyText)
                    background = keyCapDrawable(palette.keyBg, palette.keyPressedBg, 8f)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(6)
                    }
                    setOnClickListener {
                        haptic()
                        listener.onCommitDirect(clip.text)
                        panelMode = PanelMode.KEYBOARD
                        syncVisiblePanel()
                    }
                    setOnLongClickListener {
                        haptic()
                        clipboard.togglePin(clip.text)
                        renderClipboardPanel()
                        true
                    }
                })
            }
        }
        scroll.addView(list)
        clipPanel.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    // ===== Emoji 面板 =====
    private fun buildEmojiPanel() {
        emojiPanel.setPadding(dp(8), dp(6), dp(8), dp(8))
        val emojis = listOf(
            "😂", "🤣", "😊", "😍", "🤔", "😅", "😭", "👍",
            "🙏", "🔥", "🎉", "❤️", "👌", "👏", "😎", "🤝",
            "💪", "✨", "🌟", "💯", "📌", "⚡", "🚀", "☕",
        )
        val grid = GridLayout(context).apply { columnCount = 8 }
        for (em in emojis) {
            grid.addView(TextView(context).apply {
                text = em
                textSize = 22f
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    haptic()
                    listener.onCommitDirect(em)
                }
            }, GridLayout.LayoutParams().apply {
                width = 0
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            })
        }
        emojiPanel.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        emojiPanel.addView(TextView(context).apply {
            text = "返回"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(palette.accentText)
            background = keyCapDrawable(palette.accentBg, palette.accentPressedBg, 8f)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnClickListener {
                panelMode = PanelMode.KEYBOARD
                syncVisiblePanel()
            }
        })
    }

    private fun haptic() {
        val ms = prefs.vibrationMs
        val vib = vibrator ?: return
        if (ms <= 0) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amp = when {
                    ms <= 10 -> 130
                    ms <= 18 -> 195
                    else -> 255
                }
                vib.vibrate(VibrationEffect.createOneShot(ms.toLong(), amp))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(ms.toLong())
            }
        }
    }

    private data class KeyRect(
        val code: String,
        val label: String,
        val hint: String,
        val swipeValue: String = hint,
        val rect: RectF,
        val isFunc: Boolean = false,
        val isAccent: Boolean = false,
    )

    // ===== 微信输入法风格原生 Canvas 26 键（全键盘上滑数字与标点快输） =====
    private inner class QwertyCanvasView(ctx: Context) : View(ctx) {

        private data class KeyPulse(
            val key: KeyRect,
            val startMs: Long,
            val isSwipeUp: Boolean,
            val previewText: String,
        )

        private val keys = ArrayList<KeyRect>(36)
        private val pulses = ArrayList<KeyPulse>(8)
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

        private var activeKey: KeyRect? = null
        private var downX = 0f
        private var downY = 0f
        private var downTimeMs = 0L
        private var isSwipingUpSymbol = false
        private var lastSpaceStepX = 0f
        private var isSwipingSpace = false
        private var isSwipingBackspace = false
        private val handler = Handler(Looper.getMainLooper())
        private val repeatBackspace = object : Runnable {
            override fun run() {
                if (activeKey?.code == "BACK" && !isSwipingBackspace) {
                    haptic()
                    listener.onBackspace()
                    handler.postDelayed(this, 65)
                }
            }
        }

        fun rebuildLayout() {
            if (width > 0 && height > 0) {
                buildKeyRects(width.toFloat(), height.toFloat())
            }
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            buildKeyRects(w.toFloat(), h.toFloat())
        }

        private fun buildKeyRects(w: Float, h: Float) {
            keys.clear()
            if (w <= 0f || h <= 0f) return
            // 根据用户「按键大小 (85%~120%)」动态调节键帽间距与边缘留白，放大时键帽更饱满宽大
            val sizeRatio = ((prefs.keySizePercent - 85f) / 35f).coerceIn(0f, 1f)
            val padX = dpF(6.5f - sizeRatio * 5.0f)   // 85%->6.5dp, 100%->4.3dp, 120%->1.5dp
            val padY = dpF(8.0f - sizeRatio * 4.0f)   // 85%->8.0dp, 100%->6.3dp, 120%->4.0dp
            val gapX = dpF(5.2f - sizeRatio * 3.4f)   // 85%->5.2dp, 100%->3.7dp, 120%->1.8dp
            val gapY = dpF(9.0f - sizeRatio * 4.5f)   // 85%->9.0dp, 100%->7.0dp, 120%->4.5dp
            val rowH = (h - padY * 2 - gapY * 3) / 4f

            data class Spec(val code: String, val label: String, val hint: String = "", val swipe: String = hint)

            fun addRow(
                rowIdx: Int,
                items: List<Spec>,
                leftInset: Float = 0f,
                weights: List<Float>? = null,
                funcs: Set<String> = emptySet(),
                accents: Set<String> = emptySet(),
            ) {
                val top = padY + rowIdx * (rowH + gapY)
                val usableW = w - padX * 2 - leftInset * 2
                val totalWeight = weights?.sum() ?: items.size.toFloat()
                val totalGaps = gapX * (items.size - 1)
                var x = padX + leftInset
                items.forEachIndexed { i, sp ->
                    val kw = (usableW - totalGaps) * ((weights?.get(i) ?: 1f) / totalWeight)
                    keys += KeyRect(
                        code = sp.code,
                        label = sp.label,
                        hint = sp.hint,
                        swipeValue = sp.swipe,
                        rect = RectF(x, top, x + kw, top + rowH),
                        isFunc = sp.code in funcs,
                        isAccent = sp.code in accents,
                    )
                    x += kw + gapX
                }
            }

            // 上排：上滑输数字 1~0
            val r1 = "qwertyuiop".mapIndexed { i, c ->
                val d = ((i + 1) % 10).toString()
                Spec(c.toString(), c.toString(), d, d)
            }
            // 中排：上滑快输高频中文标点与成对引号/括号
            val midHints = listOf(
                'a' to ("~" to "～"),
                's' to ("、" to "、"),
                'd' to (":" to "："),
                'f' to (";" to "；"),
                'g' to ("()" to "（）"),
                'h' to ("[]" to "【】"),
                'j' to ("“”" to "“”"),
                'k' to ("《》" to "《》"),
                'l' to ("—" to "—"),
            )
            val r2 = midHints.map { (c, pair) -> Spec(c.toString(), c.toString(), pair.first, pair.second) }

            // 下排：上滑快输 @ _ - / ？ ！ …
            val botHints = listOf(
                'z' to ("@" to "@"),
                'x' to ("_" to "_"),
                'c' to ("-" to "-"),
                'v' to ("/" to "/"),
                'b' to ("?" to "？"),
                'n' to ("!" to "！"),
                'm' to ("…" to "…"),
            )
            val r3 = buildList {
                add(Spec("SHIFT", "⇧"))
                botHints.forEach { (c, pair) -> add(Spec(c.toString(), c.toString(), pair.first, pair.second)) }
                add(Spec("BACK", "⌫"))
            }
            // 底栏：，上滑出 ！，。上滑出 ？，123 直达数字小键盘
            val r4 = listOf(
                Spec("NUM", "123"),
                Spec("COMMA", "，", "!", "！"),
                Spec("SPACE", "空格"),
                Spec("PERIOD", "。", "?", "？"),
                Spec("LANG", "中"),
                Spec("ENTER", "发送"),
            )

            addRow(0, r1)
            val keyW = (w - padX * 2 - gapX * 9) / 10f
            addRow(1, r2, leftInset = keyW * 0.5f)
            addRow(2, r3, weights = listOf(1.45f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1.45f), funcs = setOf("SHIFT", "BACK"))
            addRow(3, r4, weights = listOf(1.3f, 0.9f, 3.6f, 0.9f, 1.1f, 1.6f), funcs = setOf("NUM", "LANG"), accents = setOf("ENTER"))
        }

        private fun resolvePreviewLabel(k: KeyRect, swipedUp: Boolean): String = when {
            swipedUp && k.swipeValue.isNotEmpty() -> resolveSwipeOutput(k)
            isShiftUpper && k.code.length == 1 -> k.label.uppercase()
            k.code == "COMMA" -> if (isEnglishMode) "," else "，"
            k.code == "PERIOD" -> if (isEnglishMode) "." else "。"
            else -> k.label
        }

        private fun drawPopupBubble(canvas: Canvas, ak: KeyRect, previewStr: String, swipedUp: Boolean, alphaFraction: Float, popScale: Float) {
            val a = (alphaFraction.coerceIn(0f, 1f) * 255).toInt()
            if (a <= 2) return
            val popW = ak.rect.width() * 1.42f
            val popH = ak.rect.height() * 1.22f
            val cx = ak.rect.centerX().coerceIn(popW / 2f + dpF(4f), width - popW / 2f - dpF(4f))
            val bottom = (ak.rect.top - dpF(6f)).coerceAtLeast(popH + dpF(2f))
            val popRect = RectF(cx - popW / 2f, bottom - popH, cx + popW / 2f, bottom)

            canvas.save()
            canvas.scale(popScale, popScale, popRect.centerX(), popRect.bottom)

            // 悬浮阴影
            shadowPaint.color = palette.shadow
            shadowPaint.alpha = (a * 0.55f).toInt()
            canvas.drawRoundRect(
                popRect.left, popRect.top + dpF(2.5f), popRect.right, popRect.bottom + dpF(2.5f),
                dpF(9f), dpF(9f), shadowPaint,
            )
            bgPaint.color = palette.popupBg
            bgPaint.alpha = a
            canvas.drawRoundRect(popRect, dpF(9f), dpF(9f), bgPaint)

            borderPaint.color = if (swipedUp) palette.accentBg else palette.popupBorder
            borderPaint.alpha = a
            borderPaint.strokeWidth = dpF(if (swipedUp) 1.4f else 0.9f)
            canvas.drawRoundRect(popRect, dpF(9f), dpF(9f), borderPaint)

            textPaint.color = if (swipedUp) palette.accentBg else palette.popupText
            textPaint.alpha = a
            textPaint.textSize = if (previewStr.length >= 2) dpF(20f) else dpF(25f)
            textPaint.typeface = Typeface.DEFAULT_BOLD
            val fm = textPaint.fontMetrics
            canvas.drawText(
                previewStr,
                popRect.centerX(),
                popRect.centerY() - (fm.ascent + fm.descent) / 2f,
                textPaint,
            )
            textPaint.alpha = 255
            bgPaint.alpha = 255
            borderPaint.alpha = 255
            shadowPaint.alpha = 255
            canvas.restore()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = SystemClock.uptimeMillis()
            val r = dpF(6.5f)
            val shadowOff = dpF(1.2f)
            val fontScale = 0.86f + 0.14f * (prefs.keySizePercent / 100f)

            // 清理已播放完的余晖动画（总时长 140ms）
            val pulseIter = pulses.iterator()
            while (pulseIter.hasNext()) {
                if (now - pulseIter.next().startMs >= 140L) pulseIter.remove()
            }

            for (k in keys) {
                val pressed = k == activeKey
                val pulse = if (!pressed) pulses.lastOrNull { it.key.code == k.code } else null
                val pulseProgress = if (pulse != null) ((now - pulse.startMs) / 140f).coerceIn(0f, 1f) else 1f
                // ease-out 回弹曲线
                val easeOut = 1f - (1f - pulseProgress) * (1f - pulseProgress)
                val keyScale = when {
                    pressed -> 0.94f
                    pulse != null -> 0.94f + 0.06f * easeOut
                    else -> 1f
                }
                val pressDropY = when {
                    pressed -> dpF(1.4f)
                    pulse != null -> dpF(1.4f) * (1f - easeOut)
                    else -> 0f
                }

                canvas.save()
                if (keyScale != 1f || pressDropY != 0f) {
                    canvas.translate(0f, pressDropY)
                    canvas.scale(keyScale, keyScale, k.rect.centerX(), k.rect.centerY())
                }

                bgPaint.color = when {
                    k.isAccent -> if (pressed) palette.accentPressedBg else palette.accentBg
                    k.isFunc -> if (pressed) palette.funcKeyPressedBg else palette.funcKeyBg
                    else -> if (pressed) palette.keyPressedBg else palette.keyBg
                }
                if (!pressed) {
                    shadowPaint.color = palette.shadow
                    canvas.drawRoundRect(
                        k.rect.left, k.rect.top + shadowOff, k.rect.right, k.rect.bottom + shadowOff, r, r, shadowPaint,
                    )
                }
                canvas.drawRoundRect(k.rect, r, r, bgPaint)

                // 按下与松手 140ms 触发反馈光晕（微信绿轻柔高光，显著增强按键确认感）
                val glowAlpha = when {
                    pressed && !k.isAccent -> 55
                    pulse != null && !k.isAccent -> ((1f - easeOut) * 65f).toInt().coerceIn(0, 65)
                    else -> 0
                }
                if (glowAlpha > 0) {
                    glowPaint.color = palette.accentBg
                    glowPaint.alpha = glowAlpha
                    canvas.drawRoundRect(k.rect, r, r, glowPaint)
                    if (pressed) {
                        borderPaint.color = palette.accentBg
                        borderPaint.alpha = 140
                        borderPaint.strokeWidth = dpF(1.1f)
                        canvas.drawRoundRect(k.rect, r, r, borderPaint)
                        borderPaint.alpha = 255
                    }
                }

                if (k.hint.isNotEmpty()) {
                    hintPaint.color = palette.hintText
                    hintPaint.textSize = dpF(8.8f) * fontScale
                    canvas.drawText(k.hint, k.rect.right - dpF(7.2f), k.rect.top + dpF(10.5f), hintPaint)
                }

                val displayLabel = when {
                    k.code == "SPACE" -> if (isEnglishMode) "English" else "空格"
                    k.code == "LANG" -> if (isEnglishMode) "英/中" else "中/英"
                    k.code == "COMMA" -> if (isEnglishMode) "," else "，"
                    k.code == "PERIOD" -> if (isEnglishMode) "." else "。"
                    k.code.length == 1 && isShiftUpper -> k.label.uppercase()
                    else -> k.label
                }
                textPaint.color = when {
                    k.isAccent -> palette.accentText
                    k.code == "SPACE" -> palette.hintText
                    k.code == "LANG" && !isEnglishMode -> palette.candidateFirstText
                    k.isFunc -> palette.funcText
                    else -> palette.keyText
                }
                textPaint.textSize = (when {
                    k.code.length == 1 -> dpF(20.5f)
                    k.code == "BACK" || k.code == "SHIFT" -> dpF(17.5f)
                    k.code == "LANG" -> dpF(13.5f)
                    else -> dpF(14.5f)
                }) * fontScale
                textPaint.typeface = if (k.isAccent || k.code == "LANG" || pressed) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                val fm = textPaint.fontMetrics
                val cy = k.rect.centerY() + (if (k.hint.isNotEmpty() && k.code.length == 1) dpF(2f) else 0f) - (fm.ascent + fm.descent) / 2f
                canvas.drawText(displayLabel, k.rect.centerX(), cy, textPaint)
                canvas.restore()
            }

            // 按键悬浮预览气泡：按下时立刻弹出，松手后保留 70ms 渐隐，连打时每键确认感极强
            if (prefs.keyPopupPreview) {
                val ak = activeKey
                if (ak != null && (ak.code.length == 1 || ak.swipeValue.isNotEmpty()) && !isSwipingSpace && !ak.isFunc && !ak.isAccent) {
                    val holdProg = ((now - downTimeMs) / 55f).coerceIn(0f, 1f)
                    val popScale = 0.88f + 0.12f * holdProg
                    drawPopupBubble(canvas, ak, resolvePreviewLabel(ak, isSwipingUpSymbol), isSwipingUpSymbol, 1f, popScale)
                } else {
                    val lastPulse = pulses.lastOrNull()
                    if (lastPulse != null && !lastPulse.key.isFunc && !lastPulse.key.isAccent &&
                        (lastPulse.key.code.length == 1 || lastPulse.key.swipeValue.isNotEmpty())
                    ) {
                        val elapsed = now - lastPulse.startMs
                        if (elapsed < 75L) {
                            val fade = 1f - (elapsed / 75f)
                            drawPopupBubble(canvas, lastPulse.key, lastPulse.previewText, lastPulse.isSwipeUp, fade, 0.96f + 0.04f * fade)
                        }
                    }
                }
            }

            // 动画未结束时继续按屏幕刷新率驱动下一帧
            if (pulses.isNotEmpty() || (activeKey != null && now - downTimeMs < 60L)) {
                postInvalidateOnAnimation()
            }
        }

        private fun resolveSwipeOutput(k: KeyRect): String {
            if (!isEnglishMode) return k.swipeValue
            return when (k.swipeValue) {
                "！" -> "!"
                "？" -> "?"
                "：" -> ":"
                "；" -> ";"
                "（）" -> "()"
                "【】" -> "[]"
                "“”" -> "\"\""
                "《》" -> "<>"
                "～" -> "~"
                "、" -> "\\"
                else -> k.swipeValue
            }
        }

        /** 点到矩形的距离（在矩形内为 0），用于按键间隙/边缘的就近判定。 */
        private fun rectDist(r: RectF, x: Float, y: Float): Float {
            val dx = if (x < r.left) r.left - x else if (x > r.right) x - r.right else 0f
            val dy = if (y < r.top) r.top - y else if (y > r.bottom) y - r.bottom else 0f
            return hypot(dx, dy)
        }

        private fun findBestKey(x: Float, y: Float): KeyRect? {
            if (keys.isEmpty()) return null
            // 1) 几何命中：先找直接命中的键帽，若落在间隙则就近吸附（拼写时底栏非字母键略微退让）
            var directHit: KeyRect? = null
            for (k in keys) {
                if (k.rect.contains(x, y)) {
                    directHit = k
                    break
                }
            }
            if (directHit == null) {
                var nearestScore = Float.MAX_VALUE
                val bottomPenalty = if (isComposingNow) dpF(4f) else 0f
                for (k in keys) {
                    val rawD = rectDist(k.rect, x, y)
                    val sc = rawD + (if (k.code.length != 1) bottomPenalty else 0f)
                    if (sc < nearestScore) {
                        nearestScore = sc
                        directHit = k
                    }
                }
                if (directHit == null || rectDist(directHit.rect, x, y) > dpF(36f)) return null
            }

            // 2) 动态拼音智能热区（中文 26 键拼写时生效）：
            //    根据已输入拼音前缀自动扩大高频合法字母（如 i）的隐形热区、收缩不可能韵母（如 n+o/j+o/w+i/g+i）的热区，
            //    解决想打 i 却按偏到左右 u/o 的核心痛点；键帽正中心点按有效字母时始终尊重原键。
            if (!isEnglishMode && !isShiftUpper && directHit.code.length == 1 && currentRawInput.isNotEmpty()) {
                val kw = directHit.rect.width().coerceAtLeast(1f)
                val kh = directHit.rect.height().coerceAtLeast(1f)
                val directBias = PinyinHitboxPredictor.hitBiasRatio(currentRawInput, directHit.code[0])
                val distToDirectCenter = hypot(x - directHit.rect.centerX(), (y - directHit.rect.centerY()) * 0.9f)

                // 若直接命中的是不可能韵母（directBias < -0.2），或触点落在键帽边缘区，则启用邻键拼音引力判定
                if (directBias < -0.2f || distToDirectCenter > kw * 0.22f) {
                    var best = directHit
                    var bestEff = distToDirectCenter - directBias * kw
                    for (k in keys) {
                        if (k === directHit || k.code.length != 1) continue
                        if (abs(k.rect.centerX() - directHit.rect.centerX()) > kw * 1.15f) continue
                        if (abs(k.rect.centerY() - directHit.rect.centerY()) > kh * 1.15f) continue
                        val d = hypot(x - k.rect.centerX(), (y - k.rect.centerY()) * 0.9f)
                        if (d > kw * 0.95f) continue
                        val b = PinyinHitboxPredictor.hitBiasRatio(currentRawInput, k.code[0])
                        val eff = d - b * kw
                        if (eff < bestEff) {
                            bestEff = eff
                            best = k
                        }
                    }
                    return best
                }
            }
            return directHit
        }

        // ===== 多指连打（rollover）：快速双拇指输入时，第二指按下即提交第一指，避免漏字 =====
        private var activePointerId = MotionEvent.INVALID_POINTER_ID

        private fun startKey(pointerId: Int, x: Float, y: Float) {
            activePointerId = pointerId
            downX = x
            downY = y
            downTimeMs = SystemClock.uptimeMillis()
            lastSpaceStepX = x
            isSwipingUpSymbol = false
            isSwipingSpace = false
            isSwipingBackspace = false
            activeKey = findBestKey(x, y)
            if (activeKey != null) {
                haptic()
                if (activeKey?.code == "BACK") handler.postDelayed(repeatBackspace, 380)
            }
            invalidate()
        }

        private fun finishKey() {
            handler.removeCallbacks(repeatBackspace)
            val ak = activeKey
            val swipedUp = isSwipingUpSymbol && (SystemClock.uptimeMillis() - downTimeMs >= 55L)
            if (ak != null && !isSwipingSpace && !isSwipingBackspace) {
                pulses.add(
                    KeyPulse(
                        key = ak,
                        startMs = SystemClock.uptimeMillis(),
                        isSwipeUp = swipedUp,
                        previewText = resolvePreviewLabel(ak, swipedUp),
                    ),
                )
                if (pulses.size > 6) pulses.removeAt(0)
            }
            activeKey = null
            isSwipingUpSymbol = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            postInvalidateOnAnimation()
            if (ak == null) return
            when {
                ak.code == "SPACE" && isSwipingSpace -> Unit
                ak.code == "BACK" && isSwipingBackspace -> {
                    haptic()
                    listener.onBackspaceSwipeWord()
                }
                swipedUp && ak.swipeValue.isNotEmpty() -> listener.onCommitDirect(resolveSwipeOutput(ak))
                ak.code == "BACK" -> listener.onBackspace()
                ak.code == "SPACE" -> listener.onSpace()
                ak.code == "ENTER" -> listener.onEnter()
                ak.code == "NUM" -> toggleSubPanel(PanelMode.NUMPAD)
                ak.code == "COMMA" -> listener.onCommitDirect(if (isEnglishMode) "," else "，")
                ak.code == "PERIOD" -> listener.onCommitDirect(if (isEnglishMode) "." else "。")
                ak.code == "SHIFT" -> {
                    isShiftUpper = !isShiftUpper
                    invalidate()
                }
                ak.code == "LANG" -> {
                    isEnglishMode = !isEnglishMode
                    listener.onToggleEnglish(isEnglishMode)
                    syncVisiblePanel()
                    invalidate()
                }
                ak.code.length == 1 -> {
                    val normDx = (downX - ak.rect.centerX()) / ak.rect.width().coerceAtLeast(1f)
                    val normDy = (downY - ak.rect.centerY()) / ak.rect.height().coerceAtLeast(1f)
                    val ch = if (isShiftUpper) ak.code[0].uppercaseChar() else ak.code[0]
                    if (isShiftUpper) {
                        isShiftUpper = false
                        invalidate()
                    }
                    // 乐观更新本地拼音前缀，确保双拇指高速连打下一键时动态拼音热区 0ms 立即生效
                    if (!isEnglishMode && ch in 'a'..'z') {
                        currentRawInput += ch
                    }
                    listener.onLetterKey(ch, normDx, normDy)
                }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startKey(event.getPointerId(0), event.x, event.y)
                    return true
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    // 前一指还未抬起：立即提交它（滑动空格/删除除外），再开始新按键
                    if (activeKey != null && !isSwipingSpace && !isSwipingBackspace) finishKey()
                    else if (activeKey != null) return true
                    val idx = event.actionIndex
                    startKey(event.getPointerId(idx), event.getX(idx), event.getY(idx))
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val ak = activeKey ?: return true
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx < 0) return true
                    val ex = event.getX(idx)
                    val ey = event.getY(idx)
                    val dx = ex - downX
                    val dy = ey - downY

                    // 上滑输标点/数字：需明显垂直上滑 (>=44dp 且纵横比 >=2.2) 且按住 >=55ms，彻底杜绝快打时误出符号
                    val heldLongEnough = SystemClock.uptimeMillis() - downTimeMs >= 55L
                    val nowSwipeUp = heldLongEnough && ak.swipeValue.isNotEmpty() && dy < -dpF(44f) && abs(dy) > abs(dx) * 2.2f
                    if (nowSwipeUp != isSwipingUpSymbol) {
                        isSwipingUpSymbol = nowSwipeUp
                        invalidate()
                    }

                    // 字母键微滑纠偏：若手指按下落在边缘并横向滑入正确字母键帽内（未触发上滑符号），实时跟随修正目标键
                    if (!isSwipingUpSymbol && !isSwipingSpace && !isSwipingBackspace && ak.code.length == 1) {
                        if (!ak.rect.contains(ex, ey) && abs(dx) > dpF(10f) && abs(dy) < dpF(28f)) {
                            val movedKey = keys.firstOrNull { it.code.length == 1 && it.rect.contains(ex, ey) }
                            if (movedKey != null && movedKey != ak) {
                                activeKey = movedKey
                                downX = ex
                                downY = ey
                                invalidate()
                            }
                        }
                    }

                    if (ak.code == "SPACE" && prefs.swipeSpaceCursor && (isSwipingSpace || abs(dx) > dpF(20f))) {
                        if (!isSwipingSpace) {
                            isSwipingSpace = true
                            lastSpaceStepX = downX + (if (dx > 0) dpF(20f) else -dpF(20f))
                        }
                        val step = dpF(14f)
                        while (ex - lastSpaceStepX >= step) {
                            listener.onMoveCursor(1)
                            lastSpaceStepX += step
                        }
                        while (lastSpaceStepX - ex >= step) {
                            listener.onMoveCursor(-1)
                            lastSpaceStepX -= step
                        }
                    }
                    if (ak.code == "BACK" && prefs.swipeBackspaceDelete && dx < -dpF(34f) && abs(dy) < dpF(36f)) {
                        isSwipingBackspace = true
                        handler.removeCallbacks(repeatBackspace)
                    }
                    return true
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    // 只有当前活跃指抬起才提交；已被 rollover 提交过的旧指抬起直接忽略
                    if (event.getPointerId(event.actionIndex) == activePointerId) finishKey()
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointerId) finishKey()
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeatBackspace)
                    activeKey = null
                    isSwipingUpSymbol = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
