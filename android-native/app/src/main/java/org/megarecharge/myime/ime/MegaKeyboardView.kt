package org.megarecharge.myime.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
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
 * megaMyIME 原生高性能现代键盘视图（零 Trime 代码，纯原生渲染与触摸事件处理）。
 *
 * 特性：
 * - 现代 26 键（圆角卡片、上滑输数字、空格左右滑移光标、退格左滑删词、EMA 动态触控热区校准）
 * - 真·商业级九宫格（T9）：左侧独立可滚动拼音音节锁定列 + 3x3 九键 + 一键无缝切 26 键
 * - 顶部智能工具栏 <-> 丝滑横滑候选流 + 一键下拉展开多行候选 + 长按置顶/遗忘
 * - 原生剪贴板面板 / 符号与数字键盘 / 常用 Emoji 面板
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

    private enum class PanelMode { KEYBOARD, EXPANDED_CANDIDATES, SYMBOLS, CLIPBOARD, EMOJI }

    private var palette = KeyboardTheme.resolve(context, prefs.themeId)
    private var layoutMode = prefs.layoutMode
    private var panelMode = PanelMode.KEYBOARD
    private var isEnglishMode = false
    private var isShiftUpper = false
    private var candidates: List<CandidateReranker.RankedCandidate> = emptyList()
    private var t9Syllables: List<String> = emptyList()
    private var touchOffsets: Map<Char, MegaHabitEngine.TouchOffset> = emptyMap()

    // UI 容器
    private val setupBanner: TextView
    private val preeditBar: LinearLayout
    private val preeditText: TextView
    private val topStrip: FrameLayout
    private val toolbarRow: LinearLayout
    private val candidateRow: LinearLayout
    private val candidateScroll: HorizontalScrollView
    private val candidateList: LinearLayout
    private val bodyContainer: FrameLayout
    private val qwertyCanvas: QwertyCanvasView
    private val t9Root: LinearLayout
    private val t9SyllableList: LinearLayout
    private val expandedGridScroll: ScrollView
    private val expandedGrid: LinearLayout
    private val symbolPanel: LinearLayout
    private val clipPanel: LinearLayout
    private val emojiPanel: LinearLayout
    private val modeSwitchChip: TextView

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    private fun roundedBg(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(radiusDp.toFloat())
        setColor(color)
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.bg)

        // 0. 首次未下载词库提示横幅
        setupBanner = TextView(context).apply {
            text = "首次使用：点击此处打开 megaMyIME 一键下载简体词库与 373M 模型 →"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xFF2563EB.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
            setOnClickListener { listener.onOpenAppSettings() }
        }
        addView(setupBanner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 1. 编码预览细条（仅输入时显示）
        preeditBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(3), dp(10), dp(2))
            visibility = View.GONE
        }
        preeditText = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
        }
        val clearBtn = TextView(context).apply {
            text = "✕"
            textSize = 13f
            setPadding(dp(10), dp(2), dp(4), dp(2))
            setOnClickListener {
                haptic()
                listener.onClearComposition()
            }
        }
        preeditBar.addView(preeditText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        preeditBar.addView(clearBtn)
        addView(preeditBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 2. 顶部 44dp 功能栏 / 候选词栏
        topStrip = FrameLayout(context).apply {
            setBackgroundColor(palette.toolbarBg)
        }
        addView(topStrip, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))

        // 2a. 空闲快捷工具栏
        toolbarRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        modeSwitchChip = makeToolbarChip(if (layoutMode == KeyboardLayoutMode.QWERTY_26) "九键" else "26键") {
            haptic()
            val next = if (layoutMode == KeyboardLayoutMode.QWERTY_26) KeyboardLayoutMode.T9_9 else KeyboardLayoutMode.QWERTY_26
            setLayoutMode(next)
            listener.onToggleLayout(next)
        }
        toolbarRow.addView(modeSwitchChip)
        toolbarRow.addView(makeToolbarChip("剪贴板") {
            haptic()
            toggleSubPanel(PanelMode.CLIPBOARD)
        })
        toolbarRow.addView(makeToolbarChip("符号") {
            haptic()
            toggleSubPanel(PanelMode.SYMBOLS)
        })
        toolbarRow.addView(makeToolbarChip("表情") {
            haptic()
            toggleSubPanel(PanelMode.EMOJI)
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

        // 2b. 候选词横滑栏
        candidateRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        candidateList = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
        }
        candidateScroll.addView(candidateList)
        val expandBtn = TextView(context).apply {
            text = "▾"
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener {
                haptic()
                toggleSubPanel(PanelMode.EXPANDED_CANDIDATES)
            }
        }
        candidateRow.addView(candidateScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        candidateRow.addView(expandBtn, LayoutParams(dp(44), LayoutParams.MATCH_PARENT))
        topStrip.addView(candidateRow, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 3. 主键盘区域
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

        clipPanel = LinearLayout(context).apply { orientation = VERTICAL }
        emojiPanel = LinearLayout(context).apply { orientation = VERTICAL }
        buildEmojiPanel()

        bodyContainer.addView(qwertyCanvas, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(t9Root, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(expandedGridScroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(symbolPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(clipPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bodyContainer.addView(emojiPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        applyThemeAndSize()
        syncVisiblePanel()
    }

    private fun computeBodyHeight(): Int {
        val base = dp(224)
        return (base * prefs.keyboardHeightPercent) / 100
    }

    private fun makeToolbarChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(palette.funcText)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(4)
        }
        setOnClickListener { onClick() }
    }

    fun refreshPreferences(offsets: Map<Char, MegaHabitEngine.TouchOffset>, dictReady: Boolean) {
        touchOffsets = offsets
        layoutMode = prefs.layoutMode
        setupBanner.visibility = if (dictReady) View.GONE else View.VISIBLE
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

    fun updateComposing(preedit: String, ranked: List<CandidateReranker.RankedCandidate>, t9Digits: String) {
        candidates = ranked
        val composing = preedit.isNotEmpty() || ranked.isNotEmpty()
        preeditBar.visibility = if (preedit.isNotEmpty()) View.VISIBLE else View.GONE
        preeditText.text = preedit
        preeditText.setTextColor(palette.candidateFirstText)

        toolbarRow.visibility = if (composing) View.GONE else View.VISIBLE
        candidateRow.visibility = if (composing) View.VISIBLE else View.GONE

        if (!composing && panelMode == PanelMode.EXPANDED_CANDIDATES) {
            panelMode = PanelMode.KEYBOARD
            syncVisiblePanel()
        }

        renderCandidates()
        if (layoutMode == KeyboardLayoutMode.T9_9) {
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
        preeditBar.setBackgroundColor(palette.toolbarBg)
        topStrip.setBackgroundColor(palette.toolbarBg)
        for (i in 0 until toolbarRow.childCount) {
            (toolbarRow.getChildAt(i) as? TextView)?.setTextColor(palette.funcText)
        }
        (candidateRow.getChildAt(1) as? TextView)?.setTextColor(palette.funcText)
        bodyContainer.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, computeBodyHeight())
        qwertyCanvas.invalidate()
        t9Root.removeAllViews()
        buildT9Keyboard()
        renderT9Syllables()
    }

    private fun toggleSubPanel(target: PanelMode) {
        panelMode = if (panelMode == target) PanelMode.KEYBOARD else target
        if (panelMode == PanelMode.CLIPBOARD) renderClipboardPanel()
        if (panelMode == PanelMode.EXPANDED_CANDIDATES) renderExpandedCandidates()
        syncVisiblePanel()
    }

    private fun syncVisiblePanel() {
        qwertyCanvas.visibility = if (panelMode == PanelMode.KEYBOARD && layoutMode == KeyboardLayoutMode.QWERTY_26) View.VISIBLE else View.GONE
        t9Root.visibility = if (panelMode == PanelMode.KEYBOARD && layoutMode == KeyboardLayoutMode.T9_9) View.VISIBLE else View.GONE
        expandedGridScroll.visibility = if (panelMode == PanelMode.EXPANDED_CANDIDATES) View.VISIBLE else View.GONE
        symbolPanel.visibility = if (panelMode == PanelMode.SYMBOLS) View.VISIBLE else View.GONE
        clipPanel.visibility = if (panelMode == PanelMode.CLIPBOARD) View.VISIBLE else View.GONE
        emojiPanel.visibility = if (panelMode == PanelMode.EMOJI) View.VISIBLE else View.GONE
    }

    private fun renderCandidates() {
        candidateList.removeAllViews()
        candidates.take(24).forEachIndexed { idx, cand ->
            val tv = TextView(context).apply {
                text = if (cand.tag.isNotEmpty() && idx == 0) "${cand.text}·" else cand.text
                textSize = 16.5f
                gravity = Gravity.CENTER
                if (idx == 0) {
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.candidateFirstText)
                    background = roundedBg(palette.candidateFirstBg, 10)
                } else {
                    setTextColor(palette.candidateText)
                }
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    haptic()
                    listener.onCandidateClick(cand)
                }
                setOnLongClickListener {
                    haptic()
                    listener.onCandidateLongPress(cand)
                    true
                }
            }
            candidateList.addView(tv)
        }
        candidateScroll.scrollTo(0, 0)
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
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(if (idx == 0) palette.candidateFirstText else palette.keyText)
                background = roundedBg(if (idx == 0) palette.candidateFirstBg else palette.keyBg, 10)
                setPadding(dp(6), dp(10), dp(6), dp(10))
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

    // ===== 真·商业级九宫格（左侧独立拼音切分锁定列 + 中间 3x3 九键 + 右侧功能列） =====
    private fun buildT9Keyboard() {
        t9Root.setPadding(dp(6), dp(6), dp(6), dp(6))

        // 左侧独立拼音音节筛选列（占 18% 宽）
        val leftCol = LinearLayout(context).apply {
            orientation = VERTICAL
            background = roundedBg(palette.funcKeyBg, 10)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        val sylScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        (t9SyllableList.parent as? ViewGroup)?.removeView(t9SyllableList)
        t9SyllableList.removeAllViews()
        sylScroll.addView(t9SyllableList)
        leftCol.addView(sylScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val to26Btn = makeT9Key("26键", "", isFunc = true) {
            haptic()
            setLayoutMode(KeyboardLayoutMode.QWERTY_26)
            listener.onToggleLayout(KeyboardLayoutMode.QWERTY_26)
        }
        leftCol.addView(to26Btn, LayoutParams(LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(4) })
        t9Root.addView(leftCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.15f).apply { marginEnd = dp(6) })

        // 中间 3x3 九宫格 + 底栏（占 62% 宽）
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
                        toggleSubPanel(PanelMode.SYMBOLS)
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
            haptic(); toggleSubPanel(PanelMode.SYMBOLS)
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) })
        bottomRow.addView(makeT9Key("空格", "", isFunc = false) {
            haptic(); listener.onSpace()
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.5f).apply { marginEnd = dp(5) })
        bottomRow.addView(makeT9Key("中/英", "", isFunc = true) {
            haptic()
            isEnglishMode = !isEnglishMode
            listener.onToggleEnglish(isEnglishMode)
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(5) })
        centerCol.addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
        t9Root.addView(centerCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 3.6f))

        // 右侧快捷操作列（占 20% 宽）
        val rightCol = LinearLayout(context).apply { orientation = VERTICAL }
        rightCol.addView(makeT9Key("⌫", "", isFunc = true) {
            haptic(); listener.onBackspace()
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        rightCol.addView(makeT9Key("重输", "", isFunc = true) {
            haptic(); listener.onClearComposition()
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        rightCol.addView(makeT9Key("。", "，", isFunc = true) {
            haptic(); listener.onCommitDirect("。")
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(5) })
        rightCol.addView(makeT9Key("发送", "", isAccent = true) {
            haptic(); listener.onEnter()
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
        t9Root.addView(rightCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.15f))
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
        val bg = when {
            isAccent -> palette.accentBg
            isFunc -> palette.funcKeyBg
            else -> palette.keyBg
        }
        background = roundedBg(bg, 10)
        if (subLabel.isNotEmpty()) {
            addView(TextView(context).apply {
                text = subLabel
                textSize = 10.5f
                gravity = Gravity.CENTER
                setTextColor(if (isAccent) palette.accentText else palette.hintText)
            })
        }
        addView(TextView(context).apply {
            text = mainLabel
            textSize = if (mainLabel.length <= 2) 15.5f else 13.5f
            typeface = if (isAccent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
            setTextColor(when {
                isAccent -> palette.accentText
                isFunc -> palette.funcText
                else -> palette.keyText
            })
        })
        setOnClickListener { onClick() }
    }

    private fun renderT9Syllables() {
        t9SyllableList.removeAllViews()
        val list = if (t9Syllables.isEmpty()) listOf("，", "。", "？", "！", "、") else t9Syllables
        for (item in list) {
            val tv = TextView(context).apply {
                text = item
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(palette.keyText)
                setPadding(dp(2), dp(8), dp(2), dp(8))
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
        }
    }

    // ===== 符号与数字面板 =====
    private fun buildSymbolPanel() {
        symbolPanel.setPadding(dp(8), dp(8), dp(8), dp(8))
        val symRows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("，", "。", "？", "！", "、", "：", "；", "“", "”", "—"),
            listOf("（", "）", "【", "】", "《", "》", "@", "#", "%", "&"),
            listOf("+", "-", "*", "/", "=", "_", "~", ".", "⌫", "返回"),
        )
        for (r in symRows) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (s in r) {
                val isBack = s == "返回"
                val isDel = s == "⌫"
                val btn = TextView(context).apply {
                    text = s
                    textSize = if (isBack) 13f else 16f
                    gravity = Gravity.CENTER
                    setTextColor(if (isBack) palette.accentText else palette.keyText)
                    background = roundedBg(if (isBack) palette.accentBg else palette.keyBg, 8)
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, if (isBack) 1.5f else 1f).apply {
                        marginEnd = dp(4)
                    }
                    setOnClickListener {
                        haptic()
                        when {
                            isBack -> { panelMode = PanelMode.KEYBOARD; syncVisiblePanel() }
                            isDel -> listener.onBackspace()
                            else -> listener.onCommitDirect(s)
                        }
                    }
                }
                row.addView(btn)
            }
            symbolPanel.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(6) })
        }
    }

    // ===== 原生剪贴板面板 =====
    private fun renderClipboardPanel() {
        clipPanel.removeAllViews()
        clipPanel.setPadding(dp(10), dp(8), dp(10), dp(8))
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "剪贴板（长按可置顶）"
            textSize = 13f
            setTextColor(palette.hintText)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "清空未置顶"
            textSize = 12.5f
            setTextColor(palette.accentBg)
            setPadding(dp(8), dp(4), dp(8), dp(4))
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
            setOnClickListener { panelMode = PanelMode.KEYBOARD; syncVisiblePanel() }
        })
        clipPanel.addView(header)

        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val items = clipboard.getAll()
        if (items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "暂无剪贴板记录"
                gravity = Gravity.CENTER
                setTextColor(palette.hintText)
                setPadding(0, dp(36), 0, 0)
            })
        } else {
            for (it in items) {
                list.addView(TextView(context).apply {
                    text = (if (it.pinned) "📌 " else "") + it.text.replace('\n', ' ')
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    textSize = 14f
                    setTextColor(palette.keyText)
                    background = roundedBg(palette.keyBg, 10)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(6)
                    }
                    setOnClickListener {
                        haptic()
                        listener.onCommitDirect(it.text)
                        panelMode = PanelMode.KEYBOARD
                        syncVisiblePanel()
                    }
                    setOnLongClickListener {
                        haptic()
                        clipboard.togglePin(it.text)
                        renderClipboardPanel()
                        true
                    }
                })
            }
        }
        scroll.addView(list)
        clipPanel.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    // ===== 常用 Emoji 面板 =====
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
            text = "返回键盘"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(palette.accentText)
            background = roundedBg(palette.accentBg, 10)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { panelMode = PanelMode.KEYBOARD; syncVisiblePanel() }
        })
    }

    private fun haptic() {
        val ms = prefs.vibrationMs
        if (ms <= 0 || vibrator == null) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(ms.toLong())
            }
        }
    }

    // ===== 高帧率原生 Canvas 26 键视图（支持 EMA 动态热区 + 空格滑移光标 + 退格左滑删词 + 上滑数字） =====
    private inner class QwertyCanvasView(ctx: Context) : View(ctx) {
        private data class KeyRect(
            val code: String,
            val label: String,
            val hint: String,
            val rect: RectF,
            val isFunc: Boolean = false,
            val isAccent: Boolean = false,
        )

        private val keys = ArrayList<KeyRect>(36)
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

        private var activeKey: KeyRect? = null
        private var downX = 0f
        private var downY = 0f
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

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            buildKeyRects(w.toFloat(), h.toFloat())
        }

        private fun buildKeyRects(w: Float, h: Float) {
            keys.clear()
            if (w <= 0f || h <= 0f) return
            val padX = dpF(4f)
            val padY = dpF(5f)
            val gapX = dpF(4.5f)
            val gapY = dpF(6.5f)
            val rowH = (h - padY * 2 - gapY * 3) / 4f

            fun addRow(rowIdx: Int, items: List<Triple<String, String, String>>, leftInset: Float = 0f, weights: List<Float>? = null, funcs: Set<String> = emptySet(), accents: Set<String> = emptySet()) {
                val top = padY + rowIdx * (rowH + gapY)
                val usableW = w - padX * 2 - leftInset * 2
                val totalWeight = weights?.sum() ?: items.size.toFloat()
                val totalGaps = gapX * (items.size - 1)
                var x = padX + leftInset
                items.forEachIndexed { i, (code, label, hint) ->
                    val kw = (usableW - totalGaps) * ((weights?.get(i) ?: 1f) / totalWeight)
                    keys += KeyRect(
                        code = code,
                        label = label,
                        hint = hint,
                        rect = RectF(x, top, x + kw, top + rowH),
                        isFunc = code in funcs,
                        isAccent = code in accents,
                    )
                    x += kw + gapX
                }
            }

            val r1 = "qwertyuiop".mapIndexed { i, c -> Triple(c.toString(), c.toString(), ((i + 1) % 10).toString()) }
            val r2 = "asdfghjkl".map { c -> Triple(c.toString(), c.toString(), "") }
            val r3 = buildList {
                add(Triple("SHIFT", "⇧", ""))
                "zxcvbnm".forEach { c -> add(Triple(c.toString(), c.toString(), "")) }
                add(Triple("BACK", "⌫", ""))
            }
            val r4 = listOf(
                Triple("SYM", "123", ""),
                Triple("COMMA", "，", ""),
                Triple("SPACE", if (isEnglishMode) "English" else "megaMyIME", ""),
                Triple("PERIOD", "。", ""),
                Triple("LANG", if (isEnglishMode) "英" else "中", ""),
                Triple("ENTER", "发送", ""),
            )

            addRow(0, r1)
            val keyW = (w - padX * 2 - gapX * 9) / 10f
            addRow(1, r2, leftInset = keyW * 0.5f)
            addRow(2, r3, weights = listOf(1.45f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1.45f), funcs = setOf("SHIFT", "BACK"))
            addRow(3, r4, weights = listOf(1.3f, 0.9f, 3.6f, 0.9f, 1.1f, 1.6f), funcs = setOf("SYM", "LANG"), accents = setOf("ENTER"))
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = dpF(8f)
            val shadowOff = dpF(1.2f)
            shadowPaint.color = palette.shadow

            for (k in keys) {
                val pressed = k == activeKey
                bgPaint.color = when {
                    k.isAccent -> if (pressed) palette.accentPressedBg else palette.accentBg
                    k.isFunc -> if (pressed) palette.funcKeyPressedBg else palette.funcKeyBg
                    else -> if (pressed) palette.keyPressedBg else palette.keyBg
                }
                canvas.drawRoundRect(
                    k.rect.left, k.rect.top + shadowOff, k.rect.right, k.rect.bottom + shadowOff, r, r, shadowPaint,
                )
                canvas.drawRoundRect(k.rect, r, r, bgPaint)

                // 上排数字角标
                if (k.hint.isNotEmpty()) {
                    hintPaint.color = palette.hintText
                    hintPaint.textSize = dpF(9.5f)
                    canvas.drawText(k.hint, k.rect.right - dpF(7f), k.rect.top + dpF(12f), hintPaint)
                }

                // 主标签
                val displayLabel = when {
                    k.code == "SPACE" -> if (isEnglishMode) "English" else "megaMyIME"
                    k.code == "LANG" -> if (isEnglishMode) "英" else "中"
                    k.code.length == 1 && (isShiftUpper || isEnglishMode && isShiftUpper) -> k.label.uppercase()
                    else -> k.label
                }
                textPaint.color = when {
                    k.isAccent -> palette.accentText
                    k.isFunc -> palette.funcText
                    else -> palette.keyText
                }
                textPaint.textSize = if (k.code.length == 1) dpF(19.5f) else dpF(14f)
                textPaint.typeface = if (k.isAccent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                val fm = textPaint.fontMetrics
                val cy = k.rect.centerY() - (fm.ascent + fm.descent) / 2f
                canvas.drawText(displayLabel, k.rect.centerX(), cy, textPaint)
            }

            // 按键放大悬浮气泡预览
            val ak = activeKey
            if (prefs.keyPopupPreview && ak != null && ak.code.length == 1 && !isSwipingSpace) {
                val popW = ak.rect.width() * 1.32f
                val popH = ak.rect.height() * 1.15f
                val cx = ak.rect.centerX().coerceIn(popW / 2f + dpF(4f), width - popW / 2f - dpF(4f))
                val bottom = (ak.rect.top - dpF(6f)).coerceAtLeast(popH + dpF(2f))
                val popRect = RectF(cx - popW / 2f, bottom - popH, cx + popW / 2f, bottom)
                bgPaint.color = palette.popupBg
                canvas.drawRoundRect(popRect, dpF(10f), dpF(10f), bgPaint)
                textPaint.color = palette.popupText
                textPaint.textSize = dpF(24f)
                textPaint.typeface = Typeface.DEFAULT_BOLD
                val fm = textPaint.fontMetrics
                canvas.drawText(
                    if (isShiftUpper) ak.label.uppercase() else ak.label,
                    popRect.centerX(),
                    popRect.centerY() - (fm.ascent + fm.descent) / 2f,
                    textPaint,
                )
            }
        }

        /** 结合 L4 个人触控偏移画像找最匹配键帽（手指偏一点也能精准命中目标键！） */
        private fun findBestKey(x: Float, y: Float): KeyRect? {
            if (keys.isEmpty()) return null
            // 先查是否直接落在功能键上（功能键不做偏移漂移，避免误触退格/发送）
            val direct = keys.firstOrNull { it.rect.contains(x, y) }
            if (direct != null && direct.code.length != 1) return direct
            if (!prefs.adaptiveTouchEnabled) return direct ?: keys.minByOrNull { hypot(x - it.rect.centerX(), y - it.rect.centerY()) }

            // 对字母键按 EMA 个人落点中心计算最近键
            var best: KeyRect? = null
            var bestDist = Float.MAX_VALUE
            for (k in keys) {
                if (k.code.length != 1) continue
                val off = touchOffsets[k.code[0]]
                val cx = k.rect.centerX() + if (off != null && off.samples >= 5) off.dx * k.rect.width() else 0f
                val cy = k.rect.centerY() + if (off != null && off.samples >= 5) off.dy * k.rect.height() else 0f
                val d = hypot(x - cx, y - cy)
                if (d < bestDist) {
                    bestDist = d
                    best = k
                }
            }
            return if (best != null && bestDist <= dpF(42f)) best else direct
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    lastSpaceStepX = event.x
                    isSwipingSpace = false
                    isSwipingBackspace = false
                    activeKey = findBestKey(event.x, event.y)
                    if (activeKey != null) {
                        haptic()
                        if (activeKey?.code == "BACK") {
                            handler.postDelayed(repeatBackspace, 380)
                        }
                        invalidate()
                    }
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val ak = activeKey ?: return true
                    val dx = event.x - downX
                    val dy = event.y - downY
                    // 空格键左右滑动精细移动光标
                    if (ak.code == "SPACE" && prefs.swipeSpaceCursor && abs(dx) > dpF(16f)) {
                        isSwipingSpace = true
                        val step = dpF(14f)
                        while (event.x - lastSpaceStepX >= step) {
                            listener.onMoveCursor(1)
                            lastSpaceStepX += step
                        }
                        while (lastSpaceStepX - event.x >= step) {
                            listener.onMoveCursor(-1)
                            lastSpaceStepX -= step
                        }
                    }
                    // 退格键左滑标记整词删除
                    if (ak.code == "BACK" && prefs.swipeBackspaceDelete && dx < -dpF(34f) && abs(dy) < dpF(36f)) {
                        isSwipingBackspace = true
                        handler.removeCallbacks(repeatBackspace)
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(repeatBackspace)
                    val ak = activeKey
                    activeKey = null
                    invalidate()
                    if (ak != null) {
                        val dy = event.y - downY
                        when {
                            ak.code == "SPACE" && isSwipingSpace -> Unit
                            ak.code == "BACK" && isSwipingBackspace -> {
                                haptic()
                                listener.onBackspaceSwipeWord()
                            }
                            ak.hint.isNotEmpty() && dy < -dpF(28f) -> {
                                // 上排字母上滑直接输出数字
                                listener.onCommitDirect(ak.hint)
                            }
                            ak.code == "BACK" -> listener.onBackspace()
                            ak.code == "SPACE" -> listener.onSpace()
                            ak.code == "ENTER" -> listener.onEnter()
                            ak.code == "SYM" -> toggleSubPanel(PanelMode.SYMBOLS)
                            ak.code == "COMMA" -> listener.onCommitDirect(if (isEnglishMode) "," else "，")
                            ak.code == "PERIOD" -> listener.onCommitDirect(if (isEnglishMode) "." else "。")
                            ak.code == "SHIFT" -> { isShiftUpper = !isShiftUpper; invalidate() }
                            ak.code == "LANG" -> {
                                isEnglishMode = !isEnglishMode
                                listener.onToggleEnglish(isEnglishMode)
                                invalidate()
                            }
                            ak.code.length == 1 -> {
                                val normDx = (downX - ak.rect.centerX()) / ak.rect.width().coerceAtLeast(1f)
                                val normDy = (downY - ak.rect.centerY()) / ak.rect.height().coerceAtLeast(1f)
                                val ch = if (isEnglishMode && isShiftUpper) ak.code[0].uppercaseChar() else ak.code[0]
                                if (isShiftUpper) { isShiftUpper = false; invalidate() }
                                listener.onLetterKey(ch, normDx, normDy)
                            }
                        }
                    }
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeatBackspace)
                    activeKey = null
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
