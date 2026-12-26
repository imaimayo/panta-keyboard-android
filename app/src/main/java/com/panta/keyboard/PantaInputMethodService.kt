package com.panta.keyboard

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Standalone Android IME matching Panta-Morphe's visual design & core architecture:
 * - Material 3 Expressive dynamic Palette + Lucide icons (zero emojis)
 * - Liquid Glass background & per-key refraction (AGSL on Android 13+)
 * - Real 20-key Voronoi-grown FitBoardView connected via FitBridge to FitActivity
 * - SKK-JISYO.ML (~45k entries) + Viterbi DP Japanese clause segmentation
 * - Gemini AI (3.5 Flash-Lite) typo correction & context-aware conversion (opt-in, Keystore key)
 * - Modes: 12キー (kana), ローマ字 (QWERTY -> kana), ABC (direct English alphabet + Shift/Caps),
 *          数字/記号 (NUM), 記号 (EMOJI)
 */
class PantaInputMethodService : InputMethodService(), FitBoardView.KeyListener {
    private enum class KbMode { KANA_12, EN_12, ROMAJI, EN, NUM, SYM_QWERTY, EMOJI }
    private enum class ShiftState { OFF, ONCE, CAPS }

    private data class UndoSnapshot(
        val rawKana: String,
        val romajiBuf: String,
        val rawEnglish: String,
        val segments: List<Segment>
    )

    private lateinit var engine: PantaEngine
    private lateinit var c: Palette
    private lateinit var rootFrame: GlassRootLayout
    private lateinit var stripCard: LinearLayout
    private lateinit var bunsetsuRow: LinearLayout
    private lateinit var candidateBar: LinearLayout
    private lateinit var candidateWrap: HorizontalScrollView
    private lateinit var candidateRow: LinearLayout
    private lateinit var expandCandBtn: FrameLayout
    private lateinit var expandCandIcon: ImageView
    private lateinit var candDrawer: android.widget.ScrollView
    private lateinit var candGrid: LinearLayout
    private lateinit var shrinkBtn: ImageView
    private lateinit var extendBtn: ImageView
    private lateinit var splitBtn: ImageView
    private lateinit var aiBtn: FrameLayout
    private lateinit var aiIcon: ImageView
    private lateinit var actionBtn: FrameLayout
    private lateinit var actionIcon: ImageView
    private lateinit var regPanel: LinearLayout
    private lateinit var regWordInput: EditText
    private lateinit var regReadInput: EditText
    private lateinit var typoBar: LinearLayout
    private lateinit var typoText: TextView
    private lateinit var typoActionBtn: TextView
    private lateinit var boardHost: FrameLayout
    private lateinit var fitBoard: FitBoardView
    private lateinit var altBoard: LinearLayout

    private var flickPopup: PopupWindow? = null
    private var flickView: FlickBubbleView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var mode = KbMode.KANA_12
    private var lastNormalMode = KbMode.KANA_12
    private var lastQwertyMode = KbMode.EN
    private var shiftState = ShiftState.OFF
    private var lastShiftTapMs = 0L
    private var isPasswordField = false
    private var isDirectEnglishField = false

    private var rawKana = ""
    private var romajiBuf = ""
    private var rawEnglish = ""
    private var segments = mutableListOf<Segment>()
    private var selectedIdx: Int? = null
    private var ghostHits = emptyList<GhostSuggestion>()
    private var showGhostList = false
    private var candExpanded = false
    private var lastCommitted = ""
    private var lastCommittedLen = 0
    private var lastCommittedSegRead = ""
    private var lastCandRead = ""

    private var undoSnap: UndoSnapshot? = null
    private var pendingTypoPair: Pair<String, String>? = null
    private var lastAutoFixedSource = ""
    private var typoBarShowsSettings = false
    private var aiLoading = false
    private var aiGen = 0L

    private val fitListener = object : FitBridge.Listener {
        override fun onFitSettingsChanged() {
            if (::fitBoard.isInitialized) fitBoard.reload(true)
        }

        override fun onFitHostChanged(host: FitBridge.Host?, trial: Boolean) {
            if (!::boardHost.isInitialized) return
            if (host != null) {
                candExpanded = false
                mode = KbMode.KANA_12
                showBoardMode()
                stripCard.visibility = View.INVISIBLE
                candidateBar.visibility = View.GONE
                candDrawer.visibility = View.GONE
                fitBoard.reload(false)
                host.ready(fitBoard.width > 0)
            } else {
                stripCard.visibility = View.VISIBLE
                renderBars()
                fitBoard.reload(true)
            }
        }
    }

    private val ghostRunnable = Runnable {
        if (engine.isGhostEnabled() && selectedIdx == null && rawKana.isNotEmpty() && rawEnglish.isEmpty()) {
            ghostHits = engine.findGhosts(rawKana)
            showGhostList = false
            renderBars()
        }
    }

    private val typoRunnable = Runnable {
        if (!isPasswordField && engine.isTypoAutoFixEnabled()) checkOfflineTypoCorrection()
    }

    private val geminiAutoRunnable = Runnable {
        if (!isPasswordField && GeminiStore.isReady(this) && GeminiStore.isAutoConvertEnabled(this)) {
            triggerGemini(manual = false)
        }
    }

    private val dictLoadedListener: () -> Unit = {
        handler.post {
            if (::rootFrame.isInitialized && rawKana.isNotEmpty() && rawEnglish.isEmpty()) {
                updateSegments(scheduleAi = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = PantaEngine(this)
        c = Palette(this)
        JapaneseLexicon.addOnLoadedListener(dictLoadedListener)
        FitBridge.registerListener(fitListener)
        GlassStore.registerListener {
            handler.post {
                if (::rootFrame.isInitialized) {
                    applyThemeColors()
                    rootFrame.invalidate()
                    fitBoard.invalidate()
                }
            }
        }
    }

    override fun onDestroy() {
        cancelTimersAndAi()
        dismissFlickPopup()
        JapaneseLexicon.removeOnLoadedListener(dictLoadedListener)
        FitBridge.unregisterListener(fitListener)
        GlassStore.registerListener(null)
        super.onDestroy()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val inputType = info?.inputType ?: 0
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        isPasswordField = when (cls) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
        isDirectEnglishField = isPasswordField || (cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI
            ))

        if (!restarting) {
            clearComposingState()
            lastCommittedSegRead = ""
            lastCandRead = ""
            shiftState = ShiftState.OFF
            mode = when {
                cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE -> KbMode.NUM
                isDirectEnglishField -> KbMode.EN_12
                else -> lastNormalMode
            }
        }
        if (::rootFrame.isInitialized) {
            showBoardMode()
            renderBars()
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        c = Palette(this)
        if (::rootFrame.isInitialized) {
            applyThemeColors()
            fitBoard.setPalette(c)
            fitBoard.reload(false)
            showBoardMode()
            renderBars()
        }
    }

    override fun onWindowHidden() {
        candExpanded = false
        cancelTimersAndAi()
        dismissFlickPopup()
        super.onWindowHidden()
    }

    private fun dp(v: Float) = M3Views.dp(this, v)

    override fun onCreateInputView(): View {
        c = Palette(this)
        rootFrame = GlassRootLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(10f))
        }

        // Typo auto-fix / Gemini correction / notice bar
        typoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(c.primaryContainer, 12f)
            setPadding(dp(12f), dp(5f), dp(8f), dp(5f))
            visibility = View.GONE
        }
        typoText = M3Views.text(this, "", 12f, c.onPrimaryContainer)
        typoBar.addView(typoText, LinearLayout.LayoutParams(0, -2, 1f))
        typoActionBtn = M3Views.text(this, "戻す", 12f, c.primary).apply {
            background = roundBg(c.surface, 10f)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            setOnClickListener {
                if (typoBarShowsSettings) {
                    typoBar.visibility = View.GONE
                    openSettings()
                } else {
                    restoreUndoSnapshot()
                }
            }
        }
        typoBar.addView(typoActionBtn)
        rootFrame.addView(typoBar, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4f), 0, dp(4f), dp(4f))
        })

        // Detached rounded SegmentStrip card matching Panta-Morphe
        stripCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46f)
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        }
        val stripScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        bunsetsuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stripScroll.addView(bunsetsuRow)
        stripCard.addView(stripScroll, LinearLayout.LayoutParams(0, -2, 1f))

        shrinkBtn = stripToolIcon(LucideIcon.CHEVRON_LEFT, "文節を短く") { resizeSelectedSegment(-1) }
        stripCard.addView(shrinkBtn, LinearLayout.LayoutParams(dp(32f), dp(34f)).apply { marginStart = dp(3f) })

        extendBtn = stripToolIcon(LucideIcon.CHEVRON_RIGHT, "文節を長く") { resizeSelectedSegment(1) }
        stripCard.addView(extendBtn, LinearLayout.LayoutParams(dp(32f), dp(34f)).apply { marginStart = dp(3f) })

        splitBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_lucide_split)
            setColorFilter(c.onSurface)
            background = roundBg(c.surfaceHighest, 10f)
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            contentDescription = "文節を分割"
            visibility = View.GONE
            setOnClickListener { splitSelectedSegment() }
        }
        stripCard.addView(splitBtn, LinearLayout.LayoutParams(dp(32f), dp(34f)).apply { marginStart = dp(3f) })

        aiBtn = FrameLayout(this).apply {
            contentDescription = "Gemini AI で訂正・変換"
            background = roundBg(c.surfaceHighest, 12f)
            setOnClickListener { triggerGemini(manual = true) }
        }
        aiIcon = ImageView(this).apply {
            setImageDrawable(LucideIcon(LucideIcon.SPARKLES, c.primary))
        }
        aiBtn.addView(aiIcon, FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        stripCard.addView(aiBtn, LinearLayout.LayoutParams(dp(34f), dp(36f)).apply { marginStart = dp(4f) })

        actionBtn = FrameLayout(this).apply {
            setOnClickListener {
                if (selectedIdx != null) openWordRegPanel() else commitAll()
            }
        }
        actionIcon = ImageView(this).apply {
            setImageDrawable(LucideIcon(LucideIcon.CHECK, c.onPrimary))
        }
        actionBtn.addView(actionIcon, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
        stripCard.addView(actionBtn, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginStart = dp(5f) })

        rootFrame.addView(stripCard, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4f), 0, dp(4f), dp(4f))
        })

        // Inline Word Registration Panel
        regPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(c.surface, 16f, c.primary, dp(1f))
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            visibility = View.GONE
        }
        val fields = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        regWordInput = EditText(this).apply {
            hint = "単語"
            textSize = 13.5f
            setSingleLine(true)
            setTextColor(c.onSurface)
            setHintTextColor(c.onSurfaceVariant)
            background = roundBg(c.surfaceHigh, 10f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        }
        regReadInput = EditText(this).apply {
            hint = "読み"
            textSize = 13.5f
            setSingleLine(true)
            setTextColor(c.onSurface)
            setHintTextColor(c.onSurfaceVariant)
            background = roundBg(c.surfaceHigh, 10f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        }
        fields.addView(regWordInput, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6f) })
        fields.addView(regReadInput, LinearLayout.LayoutParams(0, -2, 1f))
        regPanel.addView(fields)

        val regBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(8f), 0, 0)
        }
        val cancelBtn = FrameLayout(this).apply {
            background = roundBg(c.surfaceHighest, 16f)
            addView(ImageView(this@PantaInputMethodService).apply {
                setImageDrawable(LucideIcon(LucideIcon.X, c.onSurface))
            }, FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
            setOnClickListener { regPanel.visibility = View.GONE }
        }
        regBtns.addView(cancelBtn, LinearLayout.LayoutParams(dp(42f), dp(34f)).apply { marginEnd = dp(8f) })
        regBtns.addView(M3Views.pillButton(this, c, "登録", true) { saveRegisteredWord() },
            LinearLayout.LayoutParams(dp(84f), dp(34f)))
        regPanel.addView(regBtns)
        rootFrame.addView(regPanel, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4f), 0, dp(4f), dp(4f))
        })

        // Candidate row + fixed right-edge expand button (Gboard-style drawer toggle)
        candidateBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        candidateWrap = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(4f), dp(4f), dp(6f))
        }
        candidateWrap.addView(candidateRow)
        candidateBar.addView(candidateWrap, LinearLayout.LayoutParams(0, -1, 1f))

        expandCandBtn = FrameLayout(this).apply {
            contentDescription = "候補一覧を展開"
            visibility = View.INVISIBLE
            setOnClickListener {
                candExpanded = !candExpanded
                renderBars()
            }
        }
        expandCandIcon = ImageView(this).apply {
            setImageDrawable(LucideIcon(LucideIcon.CHEVRON_DOWN, c.onSurfaceVariant))
        }
        expandCandBtn.addView(expandCandIcon, FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        candidateBar.addView(expandCandBtn, LinearLayout.LayoutParams(dp(34f), dp(36f)).apply {
            marginEnd = dp(4f)
            bottomMargin = dp(2f)
        })
        rootFrame.addView(candidateBar, LinearLayout.LayoutParams(-1, dp(40f)))

        // Expanded multi-row candidate grid drawer (replaces keyboard area, Zero-CLS for editor)
        candDrawer = android.widget.ScrollView(this).apply {
            visibility = View.GONE
            setPadding(dp(6f), dp(4f), dp(6f), dp(8f))
        }
        candGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        candDrawer.addView(candGrid, FrameLayout.LayoutParams(-1, -2))
        rootFrame.addView(candDrawer, LinearLayout.LayoutParams(-1, dp(236f)))

        // Keyboard host: FitBoardView (12-key Voronoi) + altBoard (ROMAJI / EN / NUM / EMOJI)
        boardHost = FrameLayout(this)
        fitBoard = FitBoardView(this).apply { setKeyListener(this@PantaInputMethodService) }
        altBoard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        boardHost.addView(fitBoard, FrameLayout.LayoutParams(-1, dp(236f)))
        boardHost.addView(altBoard, FrameLayout.LayoutParams(-1, dp(236f)))
        rootFrame.addView(boardHost, LinearLayout.LayoutParams(-1, dp(236f)))

        applyThemeColors()
        showBoardMode()
        renderBars()
        return rootFrame
    }

    private fun stripToolIcon(icon: Int, desc: String, onTap: () -> Unit): ImageView = ImageView(this).apply {
        setImageDrawable(LucideIcon(icon, c.onSurface))
        background = roundBg(c.surfaceHighest, 10f)
        setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
        contentDescription = desc
        visibility = View.GONE
        setOnClickListener { onTap() }
    }

    private fun applyThemeColors() {
        val glassOn = GlassStore.isEnabled(this)
        if (glassOn) {
            val lightInk = GlassStore.isLightInk(this)
            stripCard.background = roundBg(
                if (lightInk) 0x52161B26 else 0x80FFFFFF.toInt(),
                18f,
                if (lightInk) 0x66FFFFFF else 0xAAFFFFFF.toInt(),
                dp(1f)
            )
            rootFrame.setBackgroundColor(Color.TRANSPARENT)
        } else {
            stripCard.background = roundBg(c.surface, 18f)
            rootFrame.setBackgroundColor(c.background)
        }
        rootFrame.invalidate()
    }

    private fun shiftLevel(): Int = when (shiftState) {
        ShiftState.OFF -> 0
        ShiftState.ONCE -> 1
        ShiftState.CAPS -> 2
    }

    private fun showBoardMode() {
        if (!::fitBoard.isInitialized) return
        if (mode == KbMode.KANA_12 || mode == KbMode.EN_12) {
            fitBoard.visibility = View.VISIBLE
            altBoard.visibility = View.GONE
            fitBoard.setEnglishMode(mode == KbMode.EN_12, shiftLevel())
        } else {
            fitBoard.visibility = View.GONE
            altBoard.visibility = View.VISIBLE
            renderAltBoard()
        }
    }

    private fun switchMode(target: KbMode) {
        if (target == mode) return
        val targetEn = target == KbMode.EN_12 || target == KbMode.EN
        val curEn = mode == KbMode.EN_12 || mode == KbMode.EN
        if (rawEnglish.isNotEmpty() && !targetEn) commitAll()
        if ((rawKana.isNotEmpty() || romajiBuf.isNotEmpty()) && (targetEn || target == KbMode.NUM || target == KbMode.SYM_QWERTY)) commitAll()
        candExpanded = false
        mode = target
        if (target == KbMode.ROMAJI || target == KbMode.EN) lastQwertyMode = target
        if (!isDirectEnglishField && (target == KbMode.KANA_12 || target == KbMode.EN_12 || target == KbMode.ROMAJI || target == KbMode.EN)) {
            lastNormalMode = target
        }
        if (curEn && !targetEn) shiftState = ShiftState.OFF
        showBoardMode()
        renderBars()
    }

    private fun openSettings() {
        runCatching {
            val i = Intent(this, SettingsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
        }
    }

    // ---------- FitBoardView.KeyListener ----------

    override fun onKanaText(ch: String) {
        hideTypoBar()
        if (rawEnglish.isNotEmpty()) commitAll()
        rawKana += ch
        updateSegments(scheduleAi = true)
    }

    override fun onEnglishFlickText(ch: String) {
        appendEnglish(ch)
    }

    override fun onSpecialKey(keyIndex: Int) {
        when (keyIndex) {
            -100 -> applyKanaMod(engine.dakutenMap)
            -101 -> toggleEnglishLastCharOrShift()
            -102 -> handleShiftTap()
            -103 -> applyKanaMod(engine.dakutenOnlyMap)
            -104 -> applyKanaMod(engine.smallOnlyMap)
            -105 -> applyKanaMod(engine.handakutenOnlyMap)
            12 -> performUndo()
            13 -> moveCursorOrFocus(-1)
            14 -> switchMode(KbMode.EMOJI)
            15 -> {
                // "あa1" cycles かな (12-key) -> 英フリ (12-key English) -> 数字 (NUM)
                if (mode == KbMode.KANA_12) switchMode(KbMode.EN_12)
                else switchMode(KbMode.NUM)
            }
            17 -> moveCursorOrFocus(1)
            18 -> handleConvertOrSpace()
            19 -> handleEnter()
        }
    }

    override fun onBackspaceTick() {
        backspace()
    }

    override fun onBackspaceEnd() {}

    override fun onFlickPreview(show: Boolean, screenX: Float, screenY: Float, keyIndex: Int, activeDir: Int) {
        if (!show || keyIndex < 0 || keyIndex >= FitShape.KANA) {
            dismissFlickPopup()
            return
        }
        val bv = flickView ?: FlickBubbleView(this).also { flickView = it }
        bv.update(keyIndex, activeDir, c, GlassStore.isEnabled(this), mode == KbMode.EN_12, shiftState != ShiftState.OFF)
        val size = dp(124f)
        val px = (screenX - size / 2f).roundToInt()
        val py = (screenY - size * 0.72f).roundToInt()
        val pw = flickPopup ?: PopupWindow(bv, size, size, false).apply {
            isTouchable = false
            isClippingEnabled = false
            flickPopup = this
        }
        if (!pw.isShowing) {
            runCatching { pw.showAtLocation(rootFrame, Gravity.NO_GRAVITY, px, py) }
        } else {
            pw.update(px, py, size, size)
        }
    }

    private fun dismissFlickPopup() {
        flickPopup?.let { runCatching { if (it.isShowing) it.dismiss() } }
    }

    // ---------- Input logic ----------

    private fun applyKanaMod(map: Map<String, String>) {
        if (rawKana.isEmpty()) return
        val last = rawKana.takeLast(1)
        val replaced = map[last] ?: return
        rawKana = rawKana.dropLast(1) + replaced
        updateSegments(scheduleAi = true)
    }

    private fun performUndo() {
        HabitLearner.discardPending()
        if (typoBar.visibility == View.VISIBLE && !typoBarShowsSettings) {
            restoreUndoSnapshot()
            return
        }
        if (rawKana.isEmpty() && rawEnglish.isEmpty() && lastCommitted.isNotEmpty()) {
            val delLen = if (lastCommittedLen > 0) lastCommittedLen else lastCommitted.length
            currentInputConnection?.deleteSurroundingText(delLen, 0)
            rawKana = lastCommitted
            lastCommitted = ""
            lastCommittedLen = 0
            updateSegments(scheduleAi = false)
            return
        }
        if (selectedIdx != null) {
            selectedIdx = null
            renderBars()
            return
        }
        backspace()
    }

    private fun saveUndoSnapshot() {
        undoSnap = UndoSnapshot(
            rawKana = rawKana,
            romajiBuf = romajiBuf,
            rawEnglish = rawEnglish,
            segments = segments.map { it.copy() }
        )
    }

    private fun restoreUndoSnapshot() {
        val snap = undoSnap ?: return
        cancelTimersAndAi()
        val orig = snap.rawKana + snap.romajiBuf + snap.rawEnglish
        if (!isPasswordField && orig.isNotEmpty()) {
            HabitLearner.suppressTypo(this, orig)
        }
        pendingTypoPair = null
        lastAutoFixedSource = orig
        rawKana = snap.rawKana
        romajiBuf = snap.romajiBuf
        rawEnglish = snap.rawEnglish
        segments = snap.segments.map { it.copy() }.toMutableList()
        selectedIdx = null
        typoBar.visibility = View.GONE
        updateComposing()
        renderBars()
    }

    private fun showTypoMessage(msg: String, showSettings: Boolean = false) {
        typoBarShowsSettings = showSettings
        typoText.text = msg
        typoActionBtn.text = if (showSettings) "設定" else "戻す"
        typoBar.visibility = View.VISIBLE
    }

    private fun hideTypoBar() {
        if (typoBar.visibility == View.VISIBLE) typoBar.visibility = View.GONE
    }

    private fun moveCursorOrFocus(delta: Int) {
        if (segments.isNotEmpty()) {
            val cur = selectedIdx ?: if (delta < 0) segments.lastIndex else 0
            selectedIdx = (cur + delta).coerceIn(0, segments.lastIndex)
            renderBars()
        } else {
            val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }

    private fun handleConvertOrSpace() {
        if (rawEnglish.isNotEmpty()) {
            val fixed = if (!isPasswordField) engine.canonicalizeEnglish(rawEnglish) else rawEnglish
            if (!isPasswordField) {
                HabitLearner.confirmPending(this)
                pendingTypoPair?.let { (w, r) -> HabitLearner.recordTypoFix(this, engine.learningEnabled, w, r) }
                HabitLearner.flush(this)
            }
            currentInputConnection?.commitText("$fixed ", 1)
            clearComposingState()
            renderBars()
            return
        }
        if (segments.isEmpty() && romajiBuf.isEmpty()) {
            currentInputConnection?.commitText(if (mode == KbMode.KANA_12) "　" else " ", 1)
            return
        }
        val idx = selectedIdx ?: 0
        if (idx in segments.indices) {
            selectedIdx = idx
            val seg = segments[idx]
            val cands = engine.getCandidates(seg.read, seg.alts)
            val next = (cands.indexOf(seg.text) + 1) % cands.size
            seg.text = cands[next]
            updateComposing()
            renderBars()
        }
    }

    private fun handleEnter() {
        if (segments.isNotEmpty() || romajiBuf.isNotEmpty() || rawEnglish.isNotEmpty()) {
            commitAll()
        } else {
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun refreshShiftUi() {
        if (mode == KbMode.EN_12 && ::fitBoard.isInitialized) {
            fitBoard.setEnglishMode(true, shiftLevel())
        } else {
            renderAltBoard()
        }
    }

    private fun toggleEnglishLastCharOrShift() {
        if (rawEnglish.isNotEmpty()) {
            val last = rawEnglish.last()
            if (last in 'a'..'z' || last in 'A'..'Z') {
                val flipped = if (last.isLowerCase()) last.uppercaseChar() else last.lowercaseChar()
                rawEnglish = rawEnglish.dropLast(1) + flipped
                updateComposing()
                renderBars()
                return
            }
        }
        handleShiftTap()
    }

    private fun appendEnglish(rawKey: String) {
        hideTypoBar()
        val ch = if (shiftState == ShiftState.OFF) rawKey else rawKey.uppercase()
        if (shiftState == ShiftState.ONCE) {
            shiftState = ShiftState.OFF
            refreshShiftUi()
        }
        val isWordChar = rawKey.length == 1 && (rawKey[0].lowercaseChar() in 'a'..'z' || rawKey[0] == '\'')
        if (isDirectEnglishField || !isWordChar) {
            if (rawEnglish.isNotEmpty()) {
                val fixed = if (!isPasswordField) engine.canonicalizeEnglish(rawEnglish) else rawEnglish
                currentInputConnection?.commitText(fixed + ch, 1)
                clearComposingState()
            } else {
                currentInputConnection?.commitText(ch, 1)
            }
            renderBars()
            return
        }
        rawEnglish += ch
        updateComposing()
        scheduleTypoAndGemini()
        renderBars()
    }

    private fun appendRomaji(ch: String) {
        hideTypoBar()
        if (rawEnglish.isNotEmpty()) commitAll()
        if (shiftState != ShiftState.OFF) {
            val out = ch.uppercase()
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                refreshShiftUi()
            }
            currentInputConnection?.commitText(out, 1)
            return
        }
        romajiBuf += ch
        if (ch in listOf(",", ".", "!", "?")) {
            if (!isPasswordField && engine.isTypoAutoFixEnabled()) checkOfflineTypoCorrection()
        }
        val (produced, rest) = engine.consumeRomaji(romajiBuf)
        if (produced.isNotEmpty()) {
            rawKana += produced
            romajiBuf = rest
        }
        updateSegments(scheduleAi = true)
    }

    private fun handleShiftTap() {
        val now = System.currentTimeMillis()
        shiftState = when (shiftState) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> if (now - lastShiftTapMs < 420L) ShiftState.CAPS else ShiftState.OFF
            ShiftState.CAPS -> ShiftState.OFF
        }
        lastShiftTapMs = now
        refreshShiftUi()
    }

    private fun cancelTimersAndAi() {
        handler.removeCallbacks(ghostRunnable)
        handler.removeCallbacks(typoRunnable)
        handler.removeCallbacks(geminiAutoRunnable)
        aiGen++
        if (aiLoading) aiLoading = false
        GeminiClient.cancelPending()
    }

    private fun scheduleTypoAndGemini() {
        handler.removeCallbacks(typoRunnable)
        handler.removeCallbacks(geminiAutoRunnable)
        if (isPasswordField) return
        if (engine.isTypoAutoFixEnabled()) {
            handler.postDelayed(typoRunnable, 480)
        }
        if (GeminiStore.isReady(this) && GeminiStore.isAutoConvertEnabled(this)) {
            handler.postDelayed(geminiAutoRunnable, 350)
        }
    }

    private fun checkOfflineTypoCorrection() {
        if (rawEnglish.isNotEmpty()) {
            if (rawEnglish == lastAutoFixedSource) return
            if (engine.learningEnabled && HabitLearner.isSuppressed(this, rawEnglish)) return
            val learned = if (engine.learningEnabled) HabitLearner.lookupTypo(this, rawEnglish) else null
            val fixed = learned ?: engine.suggestEnglishFix(rawEnglish) ?: return
            if (fixed != rawEnglish) {
                saveUndoSnapshot()
                val before = rawEnglish
                rawEnglish = fixed
                lastAutoFixedSource = fixed
                pendingTypoPair = before to fixed
                showTypoMessage(if (learned != null) "学習補正: $before → $fixed" else "自動補正: $before → $fixed")
                updateComposing()
                renderBars()
            }
            return
        }

        val combined = (rawKana + romajiBuf)
        if (combined.isEmpty() || combined == lastAutoFixedSource) return
        if (engine.learningEnabled && HabitLearner.isSuppressed(this, combined)) return

        // 0. Learned personal typo corrections (0 ms offline reuse)
        if (engine.learningEnabled) {
            val learned = HabitLearner.lookupTypo(this, combined)
            if (learned != null && learned != combined) {
                saveUndoSnapshot()
                rawKana = learned
                romajiBuf = ""
                lastAutoFixedSource = learned
                pendingTypoPair = combined to learned
                showTypoMessage("学習補正: $combined → $learned")
                updateSegments(scheduleAi = false)
                return
            }
        }

        // 1. QWERTY romaji typo map
        if (mode == KbMode.ROMAJI) {
            val lower = combined.lowercase()
            val romLower = romajiBuf.lowercase()
            for ((wrong, right) in engine.romajiTypoMap) {
                if (engine.learningEnabled && HabitLearner.isSuppressed(this, wrong)) continue
                if (lower.endsWith(wrong) || romLower.endsWith(wrong)) {
                    saveUndoSnapshot()
                    rawKana = if (romLower.endsWith(wrong)) rawKana + right else right
                    romajiBuf = ""
                    lastAutoFixedSource = rawKana
                    pendingTypoPair = wrong to right
                    showTypoMessage("自動補正: $wrong → $right")
                    updateSegments(scheduleAi = false)
                    return
                }
            }
        }

        // 2. 12-key kana flick / dakuten / small-kana typo fix (only when no exact word matched)
        if (romajiBuf.isEmpty() && rawKana.length >= 3) {
            val suggested = engine.suggestKanaTypo(rawKana)
            if (suggested != null && suggested != rawKana) {
                saveUndoSnapshot()
                val before = rawKana
                rawKana = suggested
                lastAutoFixedSource = suggested
                pendingTypoPair = before to suggested
                showTypoMessage("自動補正: $before → $suggested")
                updateSegments(scheduleAi = false)
            }
        }
    }

    private fun triggerGemini(manual: Boolean) {
        if (isPasswordField) {
            if (manual) showTypoMessage("パスワード欄では AI 送信しません", showSettings = false)
            return
        }
        if (!GeminiStore.hasApiKey(this)) {
            if (manual) showTypoMessage("Gemini API キーが未設定です", showSettings = true)
            return
        }
        if (!GeminiStore.isEnabled(this)) {
            if (manual) showTypoMessage("Gemini AI がオフです", showSettings = true)
            return
        }

        // English correction mode
        if (rawEnglish.length >= 2) {
            val targetEn = rawEnglish
            val gen = ++aiGen
            aiLoading = true
            renderBars()
            GeminiClient.correctEnglish(this, targetEn, onResult = { res ->
                if (gen != aiGen || rawEnglish != targetEn) return@correctEnglish
                aiLoading = false
                if (res != null && res.corrected && res.text != targetEn) {
                    saveUndoSnapshot()
                    rawEnglish = res.text
                    lastAutoFixedSource = res.text
                    pendingTypoPair = targetEn to res.text
                    showTypoMessage("Gemini 訂正: $targetEn → ${res.text}")
                    updateComposing()
                } else if (manual && res != null) {
                    showTypoMessage("Gemini 確認済み（修正なし）", showSettings = false)
                }
                renderBars()
            }, onError = { err ->
                if (gen != aiGen) return@correctEnglish
                aiLoading = false
                if (manual) showTypoMessage("Gemini: $err", showSettings = true)
                renderBars()
            })
            return
        }

        // Japanese typo correction + bunsetsu segmentation + kanji conversion
        val fullInput = rawKana + romajiBuf
        val minLen = if (manual) 1 else 2
        if (fullInput.length < minLen) return
        if (!manual && fullInput == lastAutoFixedSource) return

        val snapKana = rawKana
        val snapRom = romajiBuf
        val beforeCursor = currentInputConnection?.getTextBeforeCursor(32, 0)?.toString().orEmpty()
        val gen = ++aiGen
        aiLoading = true
        renderBars()

        GeminiClient.convertJapanese(this, fullInput, beforeCursor, onResult = { res ->
            if (gen != aiGen || rawKana != snapKana || romajiBuf != snapRom) return@convertJapanese
            aiLoading = false
            if (res == null || res.segments.isEmpty()) {
                renderBars()
                return@convertJapanese
            }
            val prevDisplay = segments.joinToString("") { it.text } + romajiBuf
            val nextDisplay = res.segments.joinToString("") { it.text }
            val changedRead = res.correctedInput != fullInput
            val changedSurface = nextDisplay != prevDisplay || res.segments.size != segments.size

            if (changedRead || changedSurface) {
                saveUndoSnapshot()
                rawKana = res.correctedInput
                romajiBuf = ""
                segments = res.segments.toMutableList()
                selectedIdx = null
                ghostHits = emptyList()
                showGhostList = false
                lastAutoFixedSource = rawKana
                if (res.corrected && changedRead) {
                    pendingTypoPair = fullInput to res.correctedInput
                    showTypoMessage("Gemini 訂正: $fullInput → ${res.correctedInput}")
                }
                updateComposing()
            } else if (manual) {
                showTypoMessage("Gemini 確認済み（最適な変換です）", showSettings = false)
            }
            renderBars()
        }, onError = { err ->
            if (gen != aiGen) return@convertJapanese
            aiLoading = false
            if (manual) showTypoMessage("Gemini: $err", showSettings = true)
            renderBars()
        })
    }

    private fun backspace() {
        cancelTimersAndAi()
        when {
            rawEnglish.isNotEmpty() -> {
                rawEnglish = rawEnglish.dropLast(1)
                updateComposing()
                renderBars()
            }
            romajiBuf.isNotEmpty() -> {
                romajiBuf = romajiBuf.dropLast(1)
                updateSegments(scheduleAi = false)
            }
            rawKana.isNotEmpty() -> {
                rawKana = rawKana.dropLast(1)
                updateSegments(scheduleAi = false)
            }
            else -> currentInputConnection?.deleteSurroundingText(1, 0)
        }
    }

    private fun updateComposing() {
        val text = if (rawEnglish.isNotEmpty()) rawEnglish else segments.joinToString("") { it.text } + romajiBuf
        currentInputConnection?.setComposingText(text, 1)
    }

    private fun updateSegments(scheduleAi: Boolean) {
        segments = engine.segment(rawKana)
        if (selectedIdx != null && (selectedIdx ?: 0) >= segments.size) {
            selectedIdx = null
            regPanel.visibility = View.GONE
        }
        updateComposing()
        handler.removeCallbacks(ghostRunnable)
        ghostHits = emptyList()
        showGhostList = false
        if (rawKana.isNotEmpty() && selectedIdx == null && engine.isGhostEnabled()) {
            handler.postDelayed(ghostRunnable, 300)
        }
        if (scheduleAi) {
            scheduleTypoAndGemini()
        } else {
            aiGen++
            aiLoading = false
            GeminiClient.cancelPending()
        }
        renderBars()
    }

    private fun clearComposingState() {
        cancelTimersAndAi()
        rawKana = ""
        romajiBuf = ""
        rawEnglish = ""
        segments.clear()
        selectedIdx = null
        ghostHits = emptyList()
        showGhostList = false
        candExpanded = false
        undoSnap = null
        pendingTypoPair = null
        if (::regPanel.isInitialized) regPanel.visibility = View.GONE
        if (::typoBar.isInitialized) typoBar.visibility = View.GONE
    }

    private fun commitAll() {
        val text = if (rawEnglish.isNotEmpty()) {
            if (!isPasswordField) engine.canonicalizeEnglish(rawEnglish) else rawEnglish
        } else {
            segments.joinToString("") { it.text } + romajiBuf
        }
        if (text.isNotEmpty()) {
            if (!isPasswordField) {
                HabitLearner.confirmPending(this)
                pendingTypoPair?.let { (w, r) ->
                    HabitLearner.recordTypoFix(this, engine.learningEnabled, w, r)
                }
                if (rawEnglish.isEmpty()) {
                    segments.forEach { engine.recordChoice(it.read, it.text) }
                    if (lastCommittedSegRead.isNotEmpty() && segments.isNotEmpty()) {
                        HabitLearner.recordPhrase(this, engine.learningEnabled, lastCommittedSegRead, segments.first().read)
                    }
                    for (i in 0 until segments.size - 1) {
                        HabitLearner.recordPhrase(this, engine.learningEnabled, segments[i].read, segments[i + 1].read)
                    }
                    lastCommitted = rawKana
                    lastCommittedLen = text.length
                    lastCommittedSegRead = segments.lastOrNull()?.read.orEmpty()
                } else {
                    lastCommitted = ""
                    lastCommittedLen = 0
                    lastCommittedSegRead = ""
                }
                HabitLearner.flush(this)
            } else {
                lastCommitted = ""
                lastCommittedLen = 0
                lastCommittedSegRead = ""
            }
            currentInputConnection?.commitText(text, 1)
        }
        clearComposingState()
        renderBars()
    }

    /** Commits the front segment (or prefix prediction) immediately and advances to the next clause. */
    private fun commitFrontSegment(chosen: String, targetRead: String = "", isPrefix: Boolean = false) {
        if (segments.isEmpty()) return
        val firstSeg = segments[0]
        val consumedFull = isPrefix && targetRead.isNotEmpty() && rawKana.startsWith(targetRead)
        val effectiveRead = when {
            consumedFull -> targetRead
            isPrefix && targetRead.isNotEmpty() -> targetRead
            else -> firstSeg.read
        }
        cancelTimersAndAi()
        if (!isPasswordField) {
            HabitLearner.confirmPending(this)
            engine.recordChoice(effectiveRead, chosen)
            if (lastCommittedSegRead.isNotEmpty()) {
                HabitLearner.recordPhrase(this, engine.learningEnabled, lastCommittedSegRead, effectiveRead)
            }
            lastCommittedSegRead = effectiveRead
            lastCommitted = if (isPrefix) firstSeg.read else effectiveRead
            lastCommittedLen = chosen.length
            HabitLearner.flush(this)
        } else {
            lastCommittedSegRead = ""
            lastCommitted = ""
            lastCommittedLen = 0
        }
        if (consumedFull) {
            rawKana = rawKana.substring(targetRead.length)
            segments = engine.segment(rawKana)
        } else {
            segments.removeAt(0)
            rawKana = if (rawKana.startsWith(firstSeg.read)) {
                rawKana.substring(firstSeg.read.length)
            } else {
                segments.joinToString("") { it.read }
            }
        }
        currentInputConnection?.commitText(chosen, 1)
        ghostHits = emptyList()
        showGhostList = false
        candExpanded = false
        undoSnap = null
        pendingTypoPair = null
        if (::regPanel.isInitialized) regPanel.visibility = View.GONE
        if (::typoBar.isInitialized) typoBar.visibility = View.GONE
        if (segments.isEmpty() && romajiBuf.isEmpty()) {
            clearComposingState()
        } else {
            selectedIdx = if (selectedIdx != null && segments.isNotEmpty()) 0 else null
            updateComposing()
        }
        renderBars()
    }

    private fun openWordRegPanel() {
        val idx = selectedIdx ?: return
        if (idx !in segments.indices) return
        val seg = segments[idx]
        val (word, read, _) = engine.stripTrailingParticle(seg.text, seg.read)
        regWordInput.setText(word)
        regReadInput.setText(read)
        regPanel.visibility = View.VISIBLE
    }

    private fun saveRegisteredWord() {
        val word = regWordInput.text.toString().trim()
        val read = regReadInput.text.toString().trim()
        if (word.isEmpty() || read.isEmpty()) return
        engine.addUserWord(word, read)
        val idx = selectedIdx
        if (idx != null && idx in segments.indices) {
            val (_, _, particle) = engine.stripTrailingParticle(segments[idx].text, segments[idx].read)
            segments[idx] = Segment(read + particle, word + particle)
            updateComposing()
        }
        regPanel.visibility = View.GONE
        renderBars()
    }

    private fun splitSelectedSegment() {
        val idx = selectedIdx ?: return
        if (idx !in segments.indices) return
        val seg = segments[idx]
        if (seg.read.length <= 1) return
        val mid = (seg.read.length + 1) / 2
        val r1 = seg.read.substring(0, mid)
        val r2 = seg.read.substring(mid)
        segments.removeAt(idx)
        segments.add(idx, Segment(r1, engine.getCandidates(r1).first()))
        segments.add(idx + 1, Segment(r2, engine.getCandidates(r2).first()))
        updateComposing()
        renderBars()
    }

    /** Shrinks (-1) or extends (+1) the selected segment's right boundary by 1 character. */
    private fun resizeSelectedSegment(delta: Int) {
        val idx = selectedIdx ?: return
        if (idx !in segments.indices) return
        val cur = segments[idx]
        if (delta < 0) {
            if (cur.read.length <= 1) return
            val keep = cur.read.dropLast(1)
            val move = cur.read.takeLast(1)
            segments[idx] = Segment(keep, engine.getCandidates(keep).first())
            if (idx < segments.lastIndex) {
                val nextRead = move + segments[idx + 1].read
                segments[idx + 1] = Segment(nextRead, engine.getCandidates(nextRead).first())
            } else {
                segments.add(idx + 1, Segment(move, engine.getCandidates(move).first()))
            }
        } else {
            if (idx >= segments.lastIndex) return
            val next = segments[idx + 1]
            if (next.read.isEmpty()) return
            val pull = next.read.take(1)
            val newCur = cur.read + pull
            segments[idx] = Segment(newCur, engine.getCandidates(newCur).first())
            val rem = next.read.drop(1)
            if (rem.isEmpty()) {
                segments.removeAt(idx + 1)
            } else {
                segments[idx + 1] = Segment(rem, engine.getCandidates(rem).first())
            }
        }
        updateComposing()
        renderBars()
    }

    private fun acceptGhost(item: GhostSuggestion, useFull: Boolean) {
        val base = rawKana.dropLast(item.trigger.length)
        val chosenText = if (useFull) item.full else engine.shortenSubtitle(item.full)
        rawKana = base + item.reading
        segments = engine.segment(base)
        segments.add(Segment(item.reading, chosenText))
        ghostHits = emptyList()
        showGhostList = false
        updateComposing()
        renderBars()
    }

    private fun renderBars() {
        val glassOn = GlassStore.isEnabled(this)
        val textInk = if (glassOn) GlassStore.inkColor(this) else c.onSurface
        val mutedInk = if (glassOn) Palette.mix(textInk, Color.TRANSPARENT, 0.45f) else c.onSurfaceVariant
        val accent = if (glassOn) GlassStore.readLook(this).accent else c.primaryContainer

        val composing = segments.isNotEmpty() || romajiBuf.isNotEmpty() || rawEnglish.isNotEmpty()

        bunsetsuRow.removeAllViews()
        if (!composing) {
            // Sleek idle mode switcher: かな | 英フリ | ABC | ロマ字
            val tabs = listOf(
                KbMode.KANA_12 to "かな",
                KbMode.EN_12 to "英フリ",
                KbMode.EN to "ABC",
                KbMode.ROMAJI to "ロマ字"
            )
            tabs.forEach { (m, label) ->
                val active = mode == m
                val pill = M3Views.text(
                    this, label, 12.5f,
                    if (active) (if (glassOn) Color.WHITE else c.onPrimaryContainer) else mutedInk
                ).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(11f), dp(5f), dp(11f), dp(5f))
                    if (active) background = roundBg(accent, 14f)
                    setOnClickListener { switchMode(m) }
                }
                bunsetsuRow.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4f) })
            }
        } else if (rawEnglish.isNotEmpty()) {
            val chip = M3Views.text(this, rawEnglish, 15.5f, textInk).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
            }
            bunsetsuRow.addView(chip)
        } else {
            segments.forEachIndexed { idx, seg ->
                val isSel = selectedIdx == idx
                val isFrontFocus = selectedIdx == null && idx == 0 && !showGhostList
                val chip = M3Views.text(
                    this, seg.text, 15.5f,
                    if (isSel) (if (glassOn) Color.WHITE else c.onPrimaryContainer) else textInk
                ).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                    if (isSel) {
                        background = roundBg(accent, 12f)
                    } else if (isFrontFocus) {
                        val softAccent = Color.argb(60, Color.red(accent), Color.green(accent), Color.blue(accent))
                        background = roundBg(softAccent, 12f)
                    }
                    setOnClickListener {
                        selectedIdx = if (isSel) null else idx
                        showGhostList = false
                        if (selectedIdx == null) regPanel.visibility = View.GONE
                        renderBars()
                    }
                }
                bunsetsuRow.addView(chip)
                if (idx < segments.lastIndex) {
                    bunsetsuRow.addView(View(this).apply {
                        setBackgroundColor(Palette.mix(mutedInk, Color.TRANSPARENT, 0.35f))
                        setOnClickListener {
                            val merged = segments[idx].read + segments[idx + 1].read
                            segments[idx] = Segment(merged, engine.getCandidates(merged).first())
                            segments.removeAt(idx + 1)
                            selectedIdx = idx
                            updateComposing()
                            renderBars()
                        }
                    }, LinearLayout.LayoutParams(dp(2f), dp(18f)).apply {
                        setMargins(dp(5f), 0, dp(5f), 0)
                    })
                }
            }

            if (romajiBuf.isNotEmpty()) {
                bunsetsuRow.addView(M3Views.text(this, romajiBuf, 14.5f, mutedInk).apply {
                    setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                })
            }

            if (ghostHits.isNotEmpty() && selectedIdx == null) {
                val first = ghostHits.first()
                val shortForm = engine.shortenSubtitle(first.full)
                val suffix = if (shortForm.startsWith(first.trigger)) shortForm.removePrefix(first.trigger) else shortForm
                val span = SpannableString(suffix).apply {
                    setSpan(UnderlineSpan(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(mutedInk), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val gView = TextView(this).apply {
                    text = span
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                    setOnClickListener { acceptGhost(first, false) }
                    setOnLongClickListener {
                        showGhostList = true
                        renderBars()
                        true
                    }
                }
                bunsetsuRow.addView(gView)
            }
        }

        val sel = selectedIdx
        val hasSel = sel != null && sel in segments.indices
        val canShrink = hasSel && segments[sel!!].read.length > 1
        val canExtend = hasSel && sel!! < segments.lastIndex
        val canSplit = hasSel && segments[sel!!].read.length > 1

        // Keep arrow & split buttons at fixed pixel coordinates while composing (Zero-CLS)
        val slotVis = if (!composing) View.GONE else if (hasSel) View.VISIBLE else View.INVISIBLE
        shrinkBtn.visibility = slotVis
        shrinkBtn.isEnabled = canShrink
        shrinkBtn.alpha = if (canShrink) 1f else 0.28f

        extendBtn.visibility = slotVis
        extendBtn.isEnabled = canExtend
        extendBtn.alpha = if (canExtend) 1f else 0.28f

        splitBtn.visibility = slotVis
        splitBtn.isEnabled = canSplit
        splitBtn.alpha = if (canSplit) 1f else 0.28f

        val geminiReady = !isPasswordField && GeminiStore.isReady(this)
        aiBtn.visibility = if (composing) (if (isPasswordField) View.INVISIBLE else View.VISIBLE) else View.GONE
        aiBtn.isEnabled = composing && !isPasswordField
        aiBtn.background = roundBg(
            if (aiLoading) c.primaryContainer else if (geminiReady) c.surfaceHighest else Color.TRANSPARENT,
            12f
        )
        aiIcon.setImageDrawable(
            LucideIcon(
                LucideIcon.SPARKLES,
                if (aiLoading) c.onPrimaryContainer else if (geminiReady) c.primary else mutedInk
            )
        )
        aiBtn.alpha = if (aiLoading) 0.65f else 1f

        actionBtn.visibility = if (composing) View.VISIBLE else View.GONE
        actionBtn.background = roundBg(
            if (hasSel) accent else c.primary,
            12f
        )
        actionIcon.setImageDrawable(
            LucideIcon(
                if (hasSel) LucideIcon.BOOK_PLUS else LucideIcon.CHECK,
                if (hasSel) (if (glassOn) Color.WHITE else c.onPrimaryContainer) else c.onPrimary
            )
        )

        // Candidate bar visibility obeys hideCandidatesUntilFocus setting (always shown for English fix / ghost list)
        val enFix = if (rawEnglish.isNotEmpty()) engine.suggestEnglishFix(rawEnglish) else null
        val showCandBar = showGhostList || hasSel || enFix != null || !engine.hideCandidatesUntilFocus
        val inCalib = FitBridge.host() != null
        candidateBar.visibility = if (showCandBar && !inCalib) View.VISIBLE else View.GONE
        candidateRow.removeAllViews()

        val drawerItems = ArrayList<Triple<String, Boolean, () -> Unit>>()

        if (rawEnglish.isNotEmpty()) {
            if (enFix != null && enFix != rawEnglish) {
                val tap: () -> Unit = {
                    currentInputConnection?.commitText("$enFix ", 1)
                    clearComposingState()
                    renderBars()
                }
                addCandChip(enFix, true, tap)
                drawerItems.add(Triple(enFix, true, tap))
            }
            val tapRaw: () -> Unit = {
                currentInputConnection?.commitText("$rawEnglish ", 1)
                clearComposingState()
                renderBars()
            }
            addCandChip(rawEnglish, false, tapRaw)
            drawerItems.add(Triple(rawEnglish, false, tapRaw))
        } else if (showGhostList && ghostHits.isNotEmpty()) {
            ghostHits.forEach { item ->
                val tap: () -> Unit = { acceptGhost(item, true) }
                addCandChip(item.full, false, tap)
                drawerItems.add(Triple(item.full, false, tap))
            }
        } else if (segments.isNotEmpty()) {
            val targetIdx = if (sel != null && sel in segments.indices) sel else 0
            val target = segments[targetIdx]
            if (lastCandRead != target.read) {
                lastCandRead = target.read
                candidateWrap.scrollTo(0, 0)
            }
            val allowPrefix = (targetIdx == 0 || targetIdx == segments.lastIndex)
            val entries = engine.getRichCandidates(
                reading = target.read,
                extraAlts = target.alts,
                includePrefix = allowPrefix,
                maxExact = 24,
                maxPrefix = 18
            )
            for (entry in entries) {
                val hi = !entry.isPrefix && (engine.isUserWord(target.read, entry.text) || entry.text == target.text)
                val tap: () -> Unit = {
                    if (targetIdx == 0) {
                        commitFrontSegment(entry.text, entry.read, entry.isPrefix)
                    } else {
                        target.text = entry.text
                        engine.recordChoice(target.read, entry.text)
                        candExpanded = false
                        updateComposing()
                        renderBars()
                    }
                }
                addCandChip(entry.text, hi, tap)
                drawerItems.add(Triple(entry.text, hi, tap))
            }
        } else {
            lastCandRead = ""
        }

        val canExpand = !inCalib && drawerItems.size > 3
        if (!canExpand) candExpanded = false
        expandCandBtn.visibility = if (canExpand) View.VISIBLE else View.INVISIBLE
        expandCandBtn.isEnabled = canExpand
        expandCandIcon.setImageDrawable(
            LucideIcon(if (candExpanded) LucideIcon.CHEVRON_UP else LucideIcon.CHEVRON_DOWN, c.onSurfaceVariant)
        )
        expandCandBtn.background = roundBg(if (candExpanded) c.surfaceHighest else Color.TRANSPARENT, 10f)

        if (candExpanded && !inCalib && showCandBar) {
            populateCandDrawer(drawerItems)
            candDrawer.visibility = View.VISIBLE
            boardHost.visibility = View.GONE
        } else {
            candDrawer.visibility = View.GONE
            boardHost.visibility = View.VISIBLE
        }
    }

    private fun addCandChip(label: String, highlight: Boolean, onTap: () -> Unit) {
        val chip = M3Views.text(this, label, 13.5f, if (highlight) c.onPrimaryContainer else c.onSurface).apply {
            background = roundBg(if (highlight) c.primaryContainer else c.surface, 16f)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            setOnClickListener { onTap() }
        }
        candidateRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f) })
    }

    private fun populateCandDrawer(items: List<Triple<String, Boolean, () -> Unit>>) {
        candGrid.removeAllViews()
        val maxW = (resources.displayMetrics.widthPixels - dp(24f)).coerceAtLeast(dp(200f))
        val gap = dp(6f)
        val padH = dp(24f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        }
        var row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var rowW = 0
        for ((label, hi, onTap) in items) {
            val estW = (paint.measureText(label) + padH).roundToInt().coerceAtLeast(dp(44f))
            if (rowW > 0 && rowW + gap + estW > maxW) {
                candGrid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6f) })
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rowW = 0
            }
            val chip = M3Views.text(this, label, 14f, if (hi) c.onPrimaryContainer else c.onSurface).apply {
                gravity = Gravity.CENTER
                background = roundBg(if (hi) c.primaryContainer else c.surface, 12f)
                setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
                setOnClickListener { onTap() }
            }
            row.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = gap })
            rowW += estW + gap
        }
        if (row.childCount > 0) {
            candGrid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6f) })
        }
        candDrawer.scrollTo(0, 0)
    }

    // ---------- Alt boards: ROMAJI / EN (Alphabet) / Numbers / Emoji ----------

    private fun renderAltBoard() {
        altBoard.removeAllViews()
        when (mode) {
            KbMode.ROMAJI -> buildQwertyRows(isEnglish = false)
            KbMode.EN -> buildQwertyRows(isEnglish = true)
            KbMode.NUM -> buildNumRows()
            KbMode.SYM_QWERTY -> buildSymQwertyRows()
            KbMode.EMOJI -> buildEmojiRows()
            KbMode.KANA_12, KbMode.EN_12 -> {}
        }
    }

    private fun backspaceKeyView(iconDp: Float = 20f): View = FrameLayout(this).apply {
        background = roundBg(c.surfaceHighest, 10f)
        addView(ImageView(this@PantaInputMethodService).apply {
            setImageResource(R.drawable.ic_lucide_backspace)
            setColorFilter(c.onSurface)
        }, FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER))
        setOnClickListener { backspace() }
    }

    private fun buildQwertyRows(isEnglish: Boolean) {
        // Exact Gboard 10-unit grid:
        // Row 0: q..p (10x1.0)
        // Row 1: 0.5 spacer + a..l (9x1.0) + 0.5 spacer
        // Row 2: Shift (1.5) + z..m (7x1.0) + BS (1.5)
        // Row 3: ?123 (1.5) + ,/、(1.0) + Lang (1.0) + Space (4.0) + ./。(1.0) + Enter (1.5)
        val rows = listOf(
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("_SP", "a", "s", "d", "f", "g", "h", "j", "k", "l", "_SP"),
            listOf("SHIFT", "z", "x", "c", "v", "b", "n", "m", "BS"),
            listOf("SYM", "COMMA", "LANG", "SPACE", "DOT", "RET")
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                if (k == "_SP") {
                    r.addView(View(this), LinearLayout.LayoutParams(0, -1, 0.5f))
                    return@forEach
                }
                val fn = k in listOf("SHIFT", "BS", "SYM", "LANG", "SPACE", "RET")
                val weight = when (k) {
                    "SPACE" -> 4.0f
                    "SHIFT", "BS", "SYM", "RET" -> 1.5f
                    else -> 1.0f
                }
                val view: View = when (k) {
                    "SHIFT" -> {
                        val active = shiftState != ShiftState.OFF
                        FrameLayout(this).apply {
                            background = roundBg(
                                if (shiftState == ShiftState.CAPS) c.primary else if (active) c.primaryContainer else c.surfaceHighest,
                                10f
                            )
                            addView(ImageView(this@PantaInputMethodService).apply {
                                setImageDrawable(
                                    LucideIcon(
                                        LucideIcon.ARROW_BIG_UP,
                                        if (shiftState == ShiftState.CAPS) c.onPrimary else if (active) c.onPrimaryContainer else c.onSurface
                                    )
                                )
                            }, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
                            if (shiftState == ShiftState.CAPS) {
                                addView(View(this@PantaInputMethodService).apply {
                                    background = roundBg(c.onPrimary, 2f)
                                }, FrameLayout.LayoutParams(dp(12f), dp(2.5f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                                    bottomMargin = dp(6f)
                                })
                            }
                            setOnClickListener { handleShiftTap() }
                        }
                    }
                    "BS" -> backspaceKeyView(20f)
                    else -> {
                        val label = when (k) {
                            "SYM" -> "?123"
                            "COMMA" -> if (isEnglish) "," else "、"
                            "DOT" -> if (isEnglish) "." else "。"
                            "LANG" -> if (isEnglish) "あ" else "英"
                            "SPACE" -> if (isEnglish) "English" else "日本語"
                            "RET" -> "改行"
                            else -> if (shiftState != ShiftState.OFF) k.uppercase() else k
                        }
                        M3Views.text(
                            this, label, if (fn) 13f else 17.5f,
                            if (k == "RET") c.onPrimaryContainer else c.onSurface
                        ).apply {
                            gravity = Gravity.CENTER
                            background = roundBg(
                                if (k == "RET") c.primaryContainer else if (fn) c.surfaceHighest else c.surface,
                                if (k == "RET" || k == "SPACE") 20f else 8f
                            )
                            setOnClickListener {
                                when (k) {
                                    "SYM" -> switchMode(KbMode.SYM_QWERTY)
                                    "LANG" -> switchMode(if (isEnglish) KbMode.KANA_12 else KbMode.EN_12)
                                    "COMMA" -> if (isEnglish) appendEnglish(",") else appendRomaji(",")
                                    "DOT" -> if (isEnglish) appendEnglish(".") else appendRomaji(".")
                                    "SPACE" -> handleConvertOrSpace()
                                    "RET" -> handleEnter()
                                    else -> if (isEnglish) appendEnglish(k) else appendRomaji(k)
                                }
                            }
                        }
                    }
                }
                r.addView(view, LinearLayout.LayoutParams(0, -1, weight).apply {
                    setMargins(dp(2.5f), dp(3f), dp(2.5f), dp(3f))
                })
            }
            altBoard.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildSymQwertyRows() {
        // Exact Gboard QWERTY ?123 layout (10-unit grid)
        val rows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/"),
            listOf("TILDE", "*", "\"", "'", ":", ";", "!", "?", "BS"),
            listOf("BACK", ",", "NUMPAD", "SPACE", ".", "RET")
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val fn = k in listOf("BS", "BACK", "NUMPAD", "SPACE", "RET", "TILDE")
                val weight = when (k) {
                    "SPACE" -> 4.0f
                    "BS", "BACK", "RET", "TILDE" -> 1.5f
                    else -> 1.0f
                }
                val view: View = if (k == "BS") {
                    backspaceKeyView(20f)
                } else {
                    val label = when (k) {
                        "TILDE" -> "~"
                        "BACK" -> if (lastQwertyMode == KbMode.EN) "ABC" else "あ"
                        "NUMPAD" -> "123"
                        "SPACE" -> "空白"
                        "RET" -> "改行"
                        else -> k
                    }
                    M3Views.text(
                        this, label, if (fn) 13f else 16.5f,
                        if (k == "RET") c.onPrimaryContainer else c.onSurface
                    ).apply {
                        gravity = Gravity.CENTER
                        background = roundBg(
                            if (k == "RET") c.primaryContainer else if (fn) c.surfaceHighest else c.surface,
                            if (k == "RET" || k == "SPACE") 20f else 8f
                        )
                        setOnClickListener {
                            when (k) {
                                "TILDE" -> currentInputConnection?.commitText("~", 1)
                                "BACK" -> switchMode(lastQwertyMode)
                                "NUMPAD" -> switchMode(KbMode.NUM)
                                "SPACE" -> handleConvertOrSpace()
                                "RET" -> handleEnter()
                                else -> currentInputConnection?.commitText(k, 1)
                            }
                        }
                    }
                }
                r.addView(view, LinearLayout.LayoutParams(0, -1, weight).apply {
                    setMargins(dp(2.5f), dp(3f), dp(2.5f), dp(3f))
                })
            }
            altBoard.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildNumRows() {
        // Exact Gboard JP 12-key numpad proportions (0.9, 1.2, 1.2, 1.2, 0.9) matching FitBoardView
        val rows = listOf(
            listOf("UNDO", "1", "2", "3", "BS"),
            listOf("LEFT", "4", "5", "6", "RIGHT"),
            listOf("SYM", "7", "8", "9", "SPACE"),
            listOf("MODE", "-", "0", ".", "RET")
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { colIdx, k ->
                val weight = if (colIdx == 0 || colIdx == 4) 0.9f else 1.2f
                val fn = colIdx == 0 || colIdx == 4
                val view: View = when (k) {
                    "UNDO" -> FrameLayout(this).apply {
                        background = roundBg(c.surfaceHighest, 8f)
                        addView(ImageView(this@PantaInputMethodService).apply {
                            setImageDrawable(LucideIcon(LucideIcon.UNDO, c.onSurface))
                        }, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
                        setOnClickListener { performUndo() }
                    }
                    "BS" -> backspaceKeyView(20f)
                    else -> {
                        val label = when (k) {
                            "LEFT" -> "◀"
                            "RIGHT" -> "▶"
                            "SYM" -> "記号"
                            "SPACE" -> "空白"
                            "MODE" -> "1あa"
                            "RET" -> "改行"
                            else -> k
                        }
                        M3Views.text(
                            this, label, if (fn) (if (label.length <= 2) 14f else 12.5f) else 20f,
                            if (k == "RET") c.onPrimaryContainer else c.onSurface
                        ).apply {
                            gravity = Gravity.CENTER
                            background = roundBg(
                                if (k == "RET") c.primaryContainer else if (fn) c.surfaceHighest else c.surface,
                                if (k == "RET" || k == "MODE") 13f else 8f
                            )
                            setOnClickListener {
                                when (k) {
                                    "LEFT" -> moveCursorOrFocus(-1)
                                    "RIGHT" -> moveCursorOrFocus(1)
                                    "SYM" -> switchMode(KbMode.EMOJI)
                                    "SPACE" -> handleConvertOrSpace()
                                    "MODE" -> switchMode(KbMode.KANA_12)
                                    "RET" -> handleEnter()
                                    else -> currentInputConnection?.commitText(k, 1)
                                }
                            }
                        }
                    }
                }
                r.addView(view, LinearLayout.LayoutParams(0, -1, weight).apply {
                    setMargins(dp(2.5f), dp(2.5f), dp(2.5f), dp(2.5f))
                })
            }
            altBoard.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildEmojiRows() {
        val rows = listOf(
            listOf("「", "」", "（", "）", "【", "】", "〜", "…"),
            listOf("、", "。", "！", "？", "・", "：", "；", "ー"),
            listOf("※", "★", "☆", "○", "●", "◎", "→", "←"),
            listOf("あ", "英", "ABC", "123", "BS")
        )
        rows.forEachIndexed { rIdx, row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val weight = if (rIdx == 3 && k == "BS") 1.3f else 1f
                val view: View = if (k == "BS") {
                    backspaceKeyView(19f)
                } else {
                    M3Views.text(this, k, 14.5f, c.onSurface).apply {
                        gravity = Gravity.CENTER
                        background = roundBg(if (rIdx == 3) c.surfaceHighest else c.surface, 10f)
                        setOnClickListener {
                            when (k) {
                                "あ" -> switchMode(KbMode.KANA_12)
                                "英" -> switchMode(KbMode.EN_12)
                                "ABC" -> switchMode(KbMode.EN)
                                "123" -> switchMode(KbMode.NUM)
                                else -> onKanaText(k)
                            }
                        }
                    }
                }
                r.addView(view, LinearLayout.LayoutParams(0, -1, weight).apply {
                    setMargins(dp(2.5f), dp(3f), dp(2.5f), dp(3f))
                })
            }
            altBoard.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun roundBg(color: Int, radiusDp: Float, strokeColor: Int? = null, strokePx: Int = 0) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null && strokePx > 0) setStroke(strokePx, strokeColor)
        }

    /** Root container that draws the full Liquid Glass wallpaper behind strip + keyboard. */
    private inner class GlassRootLayout(ctx: Context) : LinearLayout(ctx) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        init {
            setWillNotDraw(false)
        }

        override fun onDraw(canvas: Canvas) {
            if (GlassStore.isEnabled(context) && width > 0 && height > 0) {
                GlassStore.ensurePrepared(context, width, height)?.let { (sharp, _) ->
                    canvas.drawBitmap(sharp, 0f, 0f, paint)
                }
            }
            super.onDraw(canvas)
        }
    }

    /** Floating 5-character flick cross-popup bubble matching Gboard / Panta-Morphe. */
    private class FlickBubbleView(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var keyIndex = 0
        private var activeDir = -1
        private var palette = Palette(ctx)
        private var glassMode = false
        private var englishMode = false
        private var upperCase = false

        fun update(k: Int, dir: Int, pal: Palette, glass: Boolean, english: Boolean, upper: Boolean) {
            keyIndex = k
            activeDir = dir
            palette = pal
            glassMode = glass
            englishMode = english
            upperCase = upper
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val r = w * 0.44f

            p.style = Paint.Style.FILL
            p.color = if (glassMode) 0xE6222630.toInt() else palette.surface
            p.setShadowLayer(w * 0.05f, 0f, w * 0.02f, 0x3A000000)
            canvas.drawCircle(cx, cy, r, p)
            p.clearShadowLayer()

            val off = r * 0.60f
            val tx = if (activeDir == FitShape.LEFT) -off else if (activeDir == FitShape.RIGHT) off else 0f
            val ty = if (activeDir == FitShape.UP) -off else if (activeDir == FitShape.DOWN) off else 0f
            p.color = palette.primary
            canvas.drawCircle(cx + tx, cy + ty, r * 0.30f, p)

            val rows = if (englishMode) FitShape.EN_ROWS else FitShape.ROWS
            p.textAlign = Paint.Align.CENTER
            for (d in -1..3) {
                if (d + 1 >= rows[keyIndex].length) continue
                val label = when {
                    englishMode && keyIndex == FitShape.SMALL && d < 0 -> "a/A"
                    englishMode && keyIndex == FitShape.SMALL && d == FitShape.UP -> "Shift"
                    englishMode && keyIndex == FitShape.SMALL -> continue
                    englishMode -> FitShape.enLetter(keyIndex, d, upperCase)
                    keyIndex == FitShape.SMALL && d < 0 -> "大小"
                    else -> FitShape.letter(keyIndex, d)
                }
                val x = cx + if (d == FitShape.LEFT) -off else if (d == FitShape.RIGHT) off else 0f
                val y = cy + if (d == FitShape.UP) -off else if (d == FitShape.DOWN) off else 0f
                p.textSize = if (label.length > 1) r * 0.21f else if (d == activeDir) r * 0.40f else r * 0.30f
                p.color = if (d == activeDir) palette.onPrimary else if (glassMode) Color.WHITE else palette.onSurface
                canvas.drawText(label, x, y - (p.ascent() + p.descent()) / 2f, p)
            }
        }
    }
}
