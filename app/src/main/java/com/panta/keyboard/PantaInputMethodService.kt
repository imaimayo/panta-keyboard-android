package com.panta.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
 * - Material 3 Expressive dynamic Palette + Lucide icons
 * - Liquid Glass background & per-key refraction (AGSL on Android 13+)
 * - Real 20-key Voronoi-grown FitBoardView connected via FitBridge to FitActivity
 * - Floating Gboard-style 5-character flick cross-popup bubble
 * - Detached rounded SegmentStrip with hairline merge dividers, ghost completion,
 *   BOOK_PLUS word registration morph, inline editor, split button, and candidate learning
 * - Modes: 12キー (kana) -> QWERTY (romaji + typo fix + canonical English) -> 数字, plus ☺記 emoji/symbols
 */
class PantaInputMethodService : InputMethodService(), FitBoardView.KeyListener {
    private enum class KbMode { KANA_12, QWERTY, NUM, EMOJI }

    private lateinit var engine: PantaEngine
    private lateinit var c: Palette
    private lateinit var rootFrame: GlassRootLayout
    private lateinit var stripCard: LinearLayout
    private lateinit var bunsetsuRow: LinearLayout
    private lateinit var candidateWrap: HorizontalScrollView
    private lateinit var candidateRow: LinearLayout
    private lateinit var splitBtn: ImageView
    private lateinit var actionBtn: FrameLayout
    private lateinit var actionIcon: ImageView
    private lateinit var regPanel: LinearLayout
    private lateinit var regWordInput: EditText
    private lateinit var regReadInput: EditText
    private lateinit var typoBar: LinearLayout
    private lateinit var typoText: TextView
    private lateinit var boardHost: FrameLayout
    private lateinit var fitBoard: FitBoardView
    private lateinit var altBoard: LinearLayout

    private var flickPopup: PopupWindow? = null
    private var flickView: FlickBubbleView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var mode = KbMode.KANA_12
    private var rawKana = ""
    private var romajiBuf = ""
    private var segments = mutableListOf<Segment>()
    private var selectedIdx: Int? = null
    private var ghostHits = emptyList<GhostSuggestion>()
    private var showGhostList = false
    private var lastCommitted = ""
    private var lastTypoPrevKana = ""
    private var lastTypoPrevRom = ""
    private var qwertyShifted = false

    private val fitListener = object : FitBridge.Listener {
        override fun onFitSettingsChanged() {
            if (::fitBoard.isInitialized) fitBoard.reload(true)
        }

        override fun onFitHostChanged(host: FitBridge.Host?, trial: Boolean) {
            if (!::boardHost.isInitialized) return
            if (host != null) {
                mode = KbMode.KANA_12
                showBoardMode()
                stripCard.visibility = View.INVISIBLE
                candidateWrap.visibility = View.GONE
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
        if (engine.isGhostEnabled() && selectedIdx == null && rawKana.isNotEmpty()) {
            ghostHits = engine.findGhosts(rawKana)
            showGhostList = false
            renderBars()
        }
    }

    private val typoRunnable = Runnable {
        if (engine.isTypoAutoFixEnabled()) checkTypoCorrection()
    }

    override fun onCreate() {
        super.onCreate()
        engine = PantaEngine(this)
        c = Palette(this)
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
        dismissFlickPopup()
        FitBridge.unregisterListener(fitListener)
        GlassStore.registerListener(null)
        super.onDestroy()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        c = Palette(this)
        if (::rootFrame.isInitialized) {
            applyThemeColors()
            fitBoard.setPalette(c)
            fitBoard.reload(false)
            renderBars()
        }
    }

    override fun onWindowHidden() {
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

        // Typo auto-fix toast bar
        typoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(c.primaryContainer, 12f)
            setPadding(dp(12f), dp(5f), dp(8f), dp(5f))
            visibility = View.GONE
        }
        typoText = M3Views.text(this, "", 12f, c.onPrimaryContainer)
        typoBar.addView(typoText, LinearLayout.LayoutParams(0, -2, 1f))
        typoBar.addView(M3Views.text(this, "戻す", 12f, c.primary).apply {
            background = roundBg(c.surface, 10f)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            setOnClickListener {
                rawKana = lastTypoPrevKana
                romajiBuf = lastTypoPrevRom
                typoBar.visibility = View.GONE
                updateSegments()
            }
        })
        rootFrame.addView(typoBar, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4f), 0, dp(4f), dp(4f))
        })

        // Detached rounded SegmentStrip card matching Panta-Morphe
        stripCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46f)
            setPadding(dp(8f), dp(4f), dp(6f), dp(4f))
        }
        val stripScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        bunsetsuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stripScroll.addView(bunsetsuRow)
        stripCard.addView(stripScroll, LinearLayout.LayoutParams(0, -2, 1f))

        splitBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_lucide_split)
            setColorFilter(c.onSurface)
            background = roundBg(c.surfaceHighest, 10f)
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            visibility = View.GONE
            setOnClickListener { splitSelectedSegment() }
        }
        stripCard.addView(splitBtn, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginStart = dp(4f) })

        actionBtn = FrameLayout(this).apply {
            setOnClickListener {
                if (selectedIdx != null) openWordRegPanel() else commitAll()
            }
        }
        actionIcon = ImageView(this).apply {
            setImageDrawable(LucideIcon(LucideIcon.CHECK, c.onPrimary))
        }
        actionBtn.addView(actionIcon, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
        stripCard.addView(actionBtn, LinearLayout.LayoutParams(dp(38f), dp(36f)).apply { marginStart = dp(6f) })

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

        // Candidate row
        candidateWrap = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(4f), dp(6f), dp(6f))
        }
        candidateWrap.addView(candidateRow)
        rootFrame.addView(candidateWrap, LinearLayout.LayoutParams(-1, dp(40f)))

        // Keyboard host: FitBoardView (12-key Voronoi) + altBoard (QWERTY / NUM / EMOJI)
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

    private fun applyThemeColors() {
        val glassOn = GlassStore.isEnabled(this)
        if (glassOn) {
            val lightInk = GlassStore.isLightInk(this)
            stripCard.background = roundBg(if (lightInk) 0x52161B26 else 0x80FFFFFF.toInt(), 18f,
                if (lightInk) 0x66FFFFFF else 0xAAFFFFFF.toInt(), dp(1f))
            rootFrame.setBackgroundColor(Color.TRANSPARENT)
        } else {
            stripCard.background = roundBg(c.surface, 18f)
            rootFrame.setBackgroundColor(c.background)
        }
        actionBtn.background = roundBg(if (selectedIdx != null) c.primaryContainer else c.primary, 12f)
        actionIcon.setImageDrawable(
            LucideIcon(if (selectedIdx != null) LucideIcon.BOOK_PLUS else LucideIcon.CHECK,
                if (selectedIdx != null) c.onPrimaryContainer else c.onPrimary)
        )
        rootFrame.invalidate()
    }

    private fun showBoardMode() {
        if (mode == KbMode.KANA_12) {
            fitBoard.visibility = View.VISIBLE
            altBoard.visibility = View.GONE
        } else {
            fitBoard.visibility = View.GONE
            altBoard.visibility = View.VISIBLE
            renderAltBoard()
        }
    }

    // ---------- FitBoardView.KeyListener ----------

    override fun onKanaText(ch: String) {
        typoBar.visibility = View.GONE
        rawKana += ch
        updateSegments()
    }

    override fun onSpecialKey(keyIndex: Int) {
        when (keyIndex) {
            -100 -> applyDakuten()
            12 -> performUndo()
            13 -> moveCursorOrFocus(-1)
            14 -> { mode = KbMode.EMOJI; showBoardMode() }
            15 -> { mode = KbMode.QWERTY; showBoardMode() }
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
        bv.update(keyIndex, activeDir, c, GlassStore.isEnabled(this))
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

    private fun applyDakuten() {
        if (rawKana.isEmpty()) return
        val last = rawKana.takeLast(1)
        val replaced = engine.dakutenMap[last] ?: return
        rawKana = rawKana.dropLast(1) + replaced
        updateSegments()
    }

    private fun performUndo() {
        if (typoBar.visibility == View.VISIBLE) {
            rawKana = lastTypoPrevKana
            romajiBuf = lastTypoPrevRom
            typoBar.visibility = View.GONE
            updateSegments()
            return
        }
        if (rawKana.isEmpty() && lastCommitted.isNotEmpty()) {
            currentInputConnection?.deleteSurroundingText(lastCommitted.length, 0)
            rawKana = lastCommitted
            lastCommitted = ""
            updateSegments()
            return
        }
        if (selectedIdx != null) {
            selectedIdx = null
            renderBars()
            return
        }
        backspace()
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
        if (segments.isEmpty() && romajiBuf.isEmpty()) {
            currentInputConnection?.commitText(if (mode == KbMode.KANA_12) "　" else " ", 1)
            return
        }
        val idx = selectedIdx ?: 0
        if (idx in segments.indices) {
            selectedIdx = idx
            val cands = engine.getCandidates(segments[idx].read)
            val next = (cands.indexOf(segments[idx].text) + 1) % cands.size
            segments[idx].text = cands[next]
            updateComposing()
            renderBars()
        }
    }

    private fun handleEnter() {
        if (segments.isNotEmpty() || romajiBuf.isNotEmpty()) {
            commitAll()
        } else {
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            currentInputConnection?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun appendRomaji(ch: String) {
        typoBar.visibility = View.GONE
        if (qwertyShifted) {
            currentInputConnection?.commitText(ch.uppercase(), 1)
            qwertyShifted = false
            renderAltBoard()
            return
        }
        romajiBuf += ch
        if (ch in listOf(",", ".", "!", "?")) {
            if (engine.isTypoAutoFixEnabled()) checkTypoCorrection()
        }
        val (produced, rest) = engine.consumeRomaji(romajiBuf)
        if (produced.isNotEmpty()) {
            rawKana += produced
            romajiBuf = rest
        }
        updateSegments()
        handler.removeCallbacks(typoRunnable)
        handler.postDelayed(typoRunnable, 500)
    }

    private fun checkTypoCorrection() {
        if (mode != KbMode.QWERTY) return
        val combined = (rawKana + romajiBuf).lowercase()
        for ((wrong, right) in engine.romajiTypoMap) {
            if (combined.endsWith(wrong) || romajiBuf.lowercase().endsWith(wrong)) {
                lastTypoPrevKana = rawKana
                lastTypoPrevRom = romajiBuf
                rawKana = if (romajiBuf.lowercase().endsWith(wrong)) rawKana + right else right
                romajiBuf = ""
                typoText.text = "自動補正: $wrong → $right"
                typoBar.visibility = View.VISIBLE
                updateSegments()
                return
            }
        }
    }

    private fun backspace() {
        when {
            romajiBuf.isNotEmpty() -> {
                romajiBuf = romajiBuf.dropLast(1)
                updateSegments()
            }
            rawKana.isNotEmpty() -> {
                rawKana = rawKana.dropLast(1)
                updateSegments()
            }
            else -> currentInputConnection?.deleteSurroundingText(1, 0)
        }
    }

    private fun updateComposing() {
        currentInputConnection?.setComposingText(segments.joinToString("") { it.text } + romajiBuf, 1)
    }

    private fun updateSegments() {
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
        renderBars()
    }

    private fun commitAll() {
        val text = segments.joinToString("") { it.text } + romajiBuf
        if (text.isNotEmpty()) {
            segments.forEach { engine.recordChoice(it.read, it.text) }
            lastCommitted = rawKana
            currentInputConnection?.commitText(text, 1)
        }
        rawKana = ""
        romajiBuf = ""
        segments.clear()
        selectedIdx = null
        ghostHits = emptyList()
        showGhostList = false
        regPanel.visibility = View.GONE
        typoBar.visibility = View.GONE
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

        bunsetsuRow.removeAllViews()
        if (segments.isEmpty() && romajiBuf.isEmpty()) {
            bunsetsuRow.addView(M3Views.text(this, "Panta", 13.5f, mutedInk).apply {
                setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            })
        } else {
            segments.forEachIndexed { idx, seg ->
                val isSel = selectedIdx == idx
                val chip = M3Views.text(
                    this, seg.text, 15.5f,
                    if (isSel) (if (glassOn) Color.WHITE else c.onPrimaryContainer) else textInk
                ).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                    if (isSel) {
                        val acc = if (glassOn) GlassStore.readLook(this@PantaInputMethodService).accent else c.primaryContainer
                        background = roundBg(acc, 12f)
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
                        setPadding(dp(4f), 0, dp(4f), 0)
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
        actionBtn.background = roundBg(
            if (hasSel) (if (glassOn) GlassStore.readLook(this).accent else c.primaryContainer) else c.primary,
            12f
        )
        actionIcon.setImageDrawable(
            LucideIcon(
                if (hasSel) LucideIcon.BOOK_PLUS else LucideIcon.CHECK,
                if (hasSel) (if (glassOn) Color.WHITE else c.onPrimaryContainer) else c.onPrimary
            )
        )
        splitBtn.visibility = if (hasSel && segments[sel!!].read.length > 1) View.VISIBLE else View.GONE

        // Candidate bar visibility obeys hideCandidatesUntilFocus setting
        val showCandBar = showGhostList || hasSel || !engine.hideCandidatesUntilFocus
        candidateWrap.visibility = if (showCandBar && FitBridge.host() == null) View.VISIBLE else View.GONE
        candidateRow.removeAllViews()

        if (showGhostList && ghostHits.isNotEmpty()) {
            ghostHits.forEach { item ->
                addCandChip(item.full, false) { acceptGhost(item, true) }
            }
        } else if (sel != null && sel in segments.indices) {
            val read = segments[sel].read
            engine.getCandidates(read).forEach { cand ->
                addCandChip(cand, engine.isUserWord(read, cand)) {
                    segments[sel].text = cand
                    engine.recordChoice(read, cand)
                    updateComposing()
                    renderBars()
                }
            }
        } else if (segments.isNotEmpty()) {
            val last = segments.last()
            engine.getCandidates(last.read).forEach { cand ->
                addCandChip(cand, engine.isUserWord(last.read, cand)) {
                    last.text = cand
                    engine.recordChoice(last.read, cand)
                    updateComposing()
                    renderBars()
                }
            }
        }
    }

    private fun addCandChip(label: String, isUser: Boolean, onTap: () -> Unit) {
        val chip = M3Views.text(this, label, 13.5f, if (isUser) c.onPrimaryContainer else c.onSurface).apply {
            background = roundBg(if (isUser) c.primaryContainer else c.surface, 16f)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            setOnClickListener { onTap() }
        }
        candidateRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f) })
    }

    // ---------- Alt boards: QWERTY / Numbers / Emoji ----------

    private fun renderAltBoard() {
        altBoard.removeAllViews()
        when (mode) {
            KbMode.QWERTY -> buildQwertyRows()
            KbMode.NUM -> buildNumRows()
            KbMode.EMOJI -> buildEmojiRows()
            KbMode.KANA_12 -> {}
        }
    }

    private fun buildQwertyRows() {
        val rows = listOf(
            listOf("q","w","e","r","t","y","u","i","o","p"),
            listOf("a","s","d","f","g","h","j","k","l","-"),
            listOf("SHIFT","z","x","c","v","b","n","m","BS"),
            listOf("KANA","NUM",",","SPACE",".","RET")
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val fn = k in listOf("SHIFT","BS","KANA","NUM","SPACE","RET")
                val label = when (k) {
                    "SHIFT" -> if (qwertyShifted) "⬆" else "⇧"
                    "BS" -> "⌫"
                    "KANA" -> "あ"
                    "NUM" -> "?123"
                    "SPACE" -> "空白"
                    "RET" -> "改行"
                    else -> if (qwertyShifted) k.uppercase() else k
                }
                val weight = when (k) {
                    "SPACE" -> 3.6f
                    "SHIFT", "BS", "KANA", "NUM", "RET" -> 1.35f
                    else -> 1f
                }
                val b = M3Views.text(this, label, if (fn) 13f else 17f,
                    if (k == "RET") c.onPrimaryContainer else c.onSurface).apply {
                    gravity = Gravity.CENTER
                    background = roundBg(
                        if (k == "RET") c.primaryContainer else if (fn) c.surfaceHighest else c.surface,
                        if (k == "RET" || k == "SPACE") 20f else 8f
                    )
                    setOnClickListener {
                        when (k) {
                            "SHIFT" -> { qwertyShifted = !qwertyShifted; renderAltBoard() }
                            "BS" -> backspace()
                            "KANA" -> { mode = KbMode.KANA_12; showBoardMode() }
                            "NUM" -> { mode = KbMode.NUM; showBoardMode() }
                            "SPACE" -> handleConvertOrSpace()
                            "RET" -> handleEnter()
                            else -> appendRomaji(k)
                        }
                    }
                }
                r.addView(b, LinearLayout.LayoutParams(0, -1, weight).apply {
                    setMargins(dp(2.5f), dp(3f), dp(2.5f), dp(3f))
                })
            }
            altBoard.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildNumRows() {
        val rows = listOf(
            listOf("1","2","3","-","BS"),
            listOf("4","5","6","/","@"),
            listOf("7","8","9","(",")"),
            listOf("あ","0",".","!","改行")
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val fn = k in listOf("BS","あ","改行")
                val b = M3Views.text(this, if (k == "BS") "⌫" else k, if (fn) 14f else 18f,
                    if (k == "改行") c.onPrimaryContainer else c.onSurface).apply {
                    gravity = Gravity.CENTER
                    background = roundBg(if (k == "改行") c.primaryContainer else if (fn) c.surfaceHighest else c.surface, 10f)
                    setOnClickListener {
                        when (k) {
                            "BS" -> backspace()
                            "あ" -> { mode = KbMode.KANA_12; showBoardMode() }
                            "改行" -> handleEnter()
                            else -> currentInputConnection?.commitText(k, 1)
                        }
                    }
                }
                r.addView(b, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
                })
            }
            altBoard.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildEmojiRows() {
        val rows = listOf(
            listOf("「","」","（","）","【","】","〜","…"),
            listOf("、","。","！","？","・","：","；","ー"),
            listOf("※","★","☆","○","●","◎","→","←"),
            listOf("あ","ABC","123","⌫")
        )
        rows.forEachIndexed { rIdx, row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val b = M3Views.text(this, k, 15f, c.onSurface).apply {
                    gravity = Gravity.CENTER
                    background = roundBg(if (rIdx == 3) c.surfaceHighest else c.surface, 10f)
                    setOnClickListener {
                        when (k) {
                            "あ" -> { mode = KbMode.KANA_12; showBoardMode() }
                            "ABC" -> { mode = KbMode.QWERTY; showBoardMode() }
                            "123" -> { mode = KbMode.NUM; showBoardMode() }
                            "⌫" -> backspace()
                            else -> onKanaText(k)
                        }
                    }
                }
                r.addView(b, LinearLayout.LayoutParams(0, -1, 1f).apply {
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
        private val rect = RectF()
        private var keyIndex = 0
        private var activeDir = -1
        private var palette = Palette(ctx)
        private var glassMode = false

        fun update(k: Int, dir: Int, pal: Palette, glass: Boolean) {
            keyIndex = k
            activeDir = dir
            palette = pal
            glassMode = glass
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

            p.textAlign = Paint.Align.CENTER
            for (d in -1..3) {
                if (d + 1 >= FitShape.ROWS[keyIndex].length) continue
                val label = if (keyIndex == FitShape.SMALL && d < 0) "大小" else FitShape.letter(keyIndex, d)
                val x = cx + if (d == FitShape.LEFT) -off else if (d == FitShape.RIGHT) off else 0f
                val y = cy + if (d == FitShape.UP) -off else if (d == FitShape.DOWN) off else 0f
                p.textSize = if (label.length > 1) r * 0.23f else if (d == activeDir) r * 0.40f else r * 0.30f
                p.color = if (d == activeDir) palette.onPrimary else if (glassMode) Color.WHITE else palette.onSurface
                canvas.drawText(label, x, y - (p.ascent() + p.descent()) / 2f, p)
            }
        }
    }
}
