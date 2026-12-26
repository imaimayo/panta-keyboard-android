package com.panta.keyboard

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

class PantaInputMethodService : InputMethodService() {
    private lateinit var engine: PantaEngine
    private lateinit var root: LinearLayout
    private lateinit var bunsetsuRow: LinearLayout
    private lateinit var candidateRow: LinearLayout
    private lateinit var splitBtn: TextView
    private lateinit var actionBtn: TextView
    private lateinit var regPanel: LinearLayout
    private lateinit var regWordInput: EditText
    private lateinit var regReadInput: EditText
    private lateinit var typoBar: LinearLayout
    private lateinit var typoText: TextView
    private lateinit var flickBanner: TextView
    private lateinit var keysContainer: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var rawKana = ""
    private var romajiBuf = ""
    private var segments = mutableListOf<Segment>()
    private var selectedIdx: Int? = null
    private var ghostHits = emptyList<GhostSuggestion>()
    private var showGhostList = false
    private var isQwerty = false

    private var lastTypoPrevKana = ""
    private var lastTypoPrevRom = ""

    private val ghostRunnable = Runnable {
        if (engine.isGhostEnabled() && selectedIdx == null && rawKana.isNotEmpty()) {
            ghostHits = engine.findGhosts(rawKana)
            showGhostList = false
            renderBars()
        }
    }

    private val typoRunnable = Runnable {
        if (engine.isTypoAutoFixEnabled()) {
            checkTypoCorrection()
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = PantaEngine(this)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (::keysContainer.isInitialized) renderKeys()
    }

    override fun onCreateInputView(): View {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#DFE5EE"))
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }

        // Typo undo toast bar
        typoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#EFF6FF", 8f, strokeHex = "#BFDBFE")
            setPadding(dp(10), dp(4), dp(8), dp(4))
            visibility = View.GONE
        }
        typoText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#1E3A8A"))
        }
        typoBar.addView(typoText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        typoBar.addView(TextView(this).apply {
            text = "戻す"
            textSize = 12f
            setTextColor(Color.parseColor("#2563EB"))
            background = roundedBg("#FFFFFF", 6f, strokeHex = "#BFDBFE")
            setPadding(dp(8), dp(3), dp(8), dp(3))
            setOnClickListener {
                rawKana = lastTypoPrevKana
                romajiBuf = lastTypoPrevRom
                typoBar.visibility = View.GONE
                updateSegments()
            }
        })
        root.addView(typoBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(4)
        })

        // Bunsetsu edit bar
        val barWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#FFFFFF", 8f)
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        bunsetsuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scroll.addView(bunsetsuRow)
        barWrap.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        splitBtn = TextView(this).apply {
            text = "分割"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#334155"))
            background = roundedBg("#EDF1F7", 7f)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = View.GONE
            setOnClickListener { splitSelectedSegment() }
        }
        barWrap.addView(splitBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4)
        })

        actionBtn = TextView(this).apply {
            text = "✓"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#2563EB", 7f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                if (selectedIdx != null) openWordRegPanel()
                else commitAll()
            }
        }
        barWrap.addView(actionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4)
        })
        root.addView(barWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Inline word registration panel
        regPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFBEB", 8f, strokeHex = "#FCD34D")
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = View.GONE
        }
        val fieldsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        regWordInput = EditText(this).apply {
            hint = "単語"
            textSize = 13f
            setSingleLine(true)
            background = roundedBg("#FFFFFF", 6f, strokeHex = "#FCD34D")
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        regReadInput = EditText(this).apply {
            hint = "読み"
            textSize = 13f
            setSingleLine(true)
            background = roundedBg("#FFFFFF", 6f, strokeHex = "#FCD34D")
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        fieldsRow.addView(regWordInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        fieldsRow.addView(regReadInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        regPanel.addView(fieldsRow)

        val regActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        regActions.addView(TextView(this).apply {
            text = "キャンセル"
            textSize = 12f
            setTextColor(Color.parseColor("#78350F"))
            background = roundedBg("#FFFFFF", 6f, strokeHex = "#FCD34D")
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { regPanel.visibility = View.GONE }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        regActions.addView(TextView(this).apply {
            text = "登録"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = roundedBg("#2563EB", 6f)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { saveRegisteredWord() }
        })
        regPanel.addView(regActions)
        root.addView(regPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })

        // Candidate bar
        val candScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        candScroll.addView(candidateRow)
        root.addView(candScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)).apply {
            topMargin = dp(3)
        })

        // Mode & flick preview row
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(2))
        }
        val toggleModeBtn = TextView(this).apply {
            text = if (isQwerty) "12キーへ切替" else "QWERTY ローマ字へ切替"
            textSize = 11f
            setTextColor(Color.parseColor("#334155"))
            background = roundedBg("#FFFFFF", 6f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                isQwerty = !isQwerty
                text = if (isQwerty) "12キーへ切替" else "QWERTY ローマ字へ切替"
                renderKeys()
            }
        }
        modeBar.addView(toggleModeBtn)

        flickBanner = TextView(this).apply {
            text = ""
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#1E293B", 6f)
            setPadding(dp(12), dp(2), dp(12), dp(2))
            visibility = View.INVISIBLE
        }
        modeBar.addView(flickBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(10)
        })
        root.addView(modeBar)

        keysContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(keysContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        renderBars()
        renderKeys()
        return root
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
            currentInputConnection?.setComposingText(segments.joinToString("") { it.text } + romajiBuf, 1)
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

    private fun checkTypoCorrection() {
        if (!isQwerty || rawKana.isEmpty() && romajiBuf.isEmpty()) return
        for ((wrong, right) in engine.romajiTypoMap) {
            if (romajiBuf.lowercase().endsWith(wrong)) {
                lastTypoPrevKana = rawKana
                lastTypoPrevRom = romajiBuf
                rawKana = right
                romajiBuf = ""
                typoText.text = "自動補正: $wrong → $right"
                typoBar.visibility = View.VISIBLE
                updateSegments()
                break
            }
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
        if (rawKana.isNotEmpty() && selectedIdx == null) {
            handler.postDelayed(ghostRunnable, 300)
        }
        renderBars()
    }

    private fun commitAll() {
        val text = segments.joinToString("") { it.text } + romajiBuf
        if (text.isNotEmpty()) {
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

    private fun appendKana(ch: String) {
        typoBar.visibility = View.GONE
        rawKana += ch
        updateSegments()
    }

    private fun applyDakuten() {
        if (rawKana.isEmpty()) return
        val last = rawKana.takeLast(1)
        val replaced = engine.dakutenMap[last] ?: return
        rawKana = rawKana.dropLast(1) + replaced
        updateSegments()
    }

    private fun appendRomaji(ch: String) {
        typoBar.visibility = View.GONE
        romajiBuf += ch
        if (ch in listOf(",", ".", "!", "?")) {
            checkTypoCorrection()
        }
        val lower = romajiBuf.lowercase()
        for (len in listOf(3, 2, 1)) {
            if (lower.length >= len) {
                val suf = lower.takeLast(len)
                val kana = engine.romajiTable[suf]
                if (kana != null) {
                    rawKana += kana
                    romajiBuf = romajiBuf.dropLast(len)
                    break
                }
            }
        }
        updateSegments()
        handler.removeCallbacks(typoRunnable)
        handler.postDelayed(typoRunnable, 500)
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

    private fun acceptGhost(item: GhostSuggestion, useFull: Boolean = false) {
        val base = rawKana.dropLast(item.trigger.length)
        val text = if (useFull) item.full else engine.shortenSubtitle(item.full)
        rawKana = base + item.reading
        segments = engine.segment(base)
        segments.add(Segment(item.reading, text))
        ghostHits = emptyList()
        showGhostList = false
        updateComposing()
        renderBars()
    }

    private fun renderBars() {
        bunsetsuRow.removeAllViews()
        if (segments.isEmpty() && romajiBuf.isEmpty()) {
            bunsetsuRow.addView(TextView(this).apply {
                text = "文節編集バー（区切りタップで結合・文節タップで候補＆登録）"
                textSize = 11.5f
                setTextColor(Color.parseColor("#8A97A8"))
                setPadding(dp(4), dp(4), dp(4), dp(4))
            })
        } else {
            segments.forEachIndexed { idx, seg ->
                val isSel = selectedIdx == idx
                val chip = TextView(this).apply {
                    text = seg.text
                    textSize = 15f
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    setTextColor(Color.parseColor(if (isSel) "#2563EB" else "#18202C"))
                    background = roundedBg(if (isSel) "#E8F0FE" else "#FFFFFF", 7f, strokeHex = if (isSel) "#2563EB" else null)
                    setOnClickListener {
                        selectedIdx = if (isSel) null else idx
                        showGhostList = false
                        if (selectedIdx == null) regPanel.visibility = View.GONE
                        renderBars()
                    }
                }
                bunsetsuRow.addView(chip)
                if (idx < segments.lastIndex) {
                    val div = TextView(this).apply {
                        text = "|"
                        textSize = 15f
                        setPadding(dp(6), dp(4), dp(6), dp(4))
                        setTextColor(Color.parseColor("#94A3B8"))
                        setOnClickListener {
                            val merged = segments[idx].read + segments[idx + 1].read
                            segments[idx] = Segment(merged, engine.getCandidates(merged).first())
                            segments.removeAt(idx + 1)
                            selectedIdx = idx
                            updateComposing()
                            renderBars()
                        }
                    }
                    bunsetsuRow.addView(div)
                }
            }

            if (romajiBuf.isNotEmpty()) {
                bunsetsuRow.addView(TextView(this).apply {
                    text = romajiBuf
                    textSize = 14f
                    setTextColor(Color.parseColor("#64748B"))
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                })
            }

            if (ghostHits.isNotEmpty() && selectedIdx == null) {
                val first = ghostHits.first()
                val shortForm = engine.shortenSubtitle(first.full)
                val suffix = if (shortForm.startsWith(first.trigger)) shortForm.removePrefix(first.trigger) else shortForm
                val gView = TextView(this).apply {
                    text = suffix
                    textSize = 14f
                    setTextColor(Color.parseColor("#8290A3"))
                    background = roundedBg("#F1F5F9", 5f)
                    setPadding(dp(6), dp(3), dp(6), dp(3))
                    setOnClickListener { acceptGhost(first, useFull = false) }
                    setOnLongClickListener {
                        showGhostList = true
                        renderBars()
                        true
                    }
                }
                bunsetsuRow.addView(gView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(4)
                })
            }
        }

        val sel = selectedIdx
        if (sel != null && sel in segments.indices) {
            actionBtn.text = "登録"
            actionBtn.setTextColor(Color.parseColor("#92400E"))
            actionBtn.background = roundedBg("#FEF3C7", 7f, strokeHex = "#F59E0B")
            splitBtn.visibility = if (segments[sel].read.length > 1) View.VISIBLE else View.GONE
        } else {
            actionBtn.text = "✓"
            actionBtn.setTextColor(Color.WHITE)
            actionBtn.background = roundedBg("#2563EB", 7f)
            splitBtn.visibility = View.GONE
        }

        candidateRow.removeAllViews()
        if (showGhostList && ghostHits.isNotEmpty()) {
            ghostHits.forEach { item ->
                val c = TextView(this).apply {
                    text = item.full
                    textSize = 13f
                    setTextColor(Color.parseColor("#18202C"))
                    background = roundedBg("#FFFFFF", 14f, strokeHex = "#CBD5E1")
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    setOnClickListener { acceptGhost(item, useFull = true) }
                }
                candidateRow.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                })
            }
        } else if (sel != null && sel in segments.indices) {
            val read = segments[sel].read
            engine.getCandidates(read).forEach { cand ->
                val isUser = engine.isUserWord(read, cand)
                val c = TextView(this).apply {
                    text = cand
                    textSize = 13.5f
                    setTextColor(Color.parseColor(if (isUser) "#92400E" else "#18202C"))
                    background = roundedBg(if (isUser) "#FFFBEB" else "#FFFFFF", 14f, strokeHex = if (isUser) "#F59E0B" else "#CBD5E1")
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    setOnClickListener {
                        segments[sel].text = cand
                        updateComposing()
                        renderBars()
                    }
                }
                candidateRow.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                })
            }
        }
    }

    private fun renderKeys() {
        keysContainer.removeAllViews()
        if (isQwerty) renderQwerty() else render12Keys()
    }

    private fun render12Keys() {
        val enabled = engine.isShapeEnabled()
        val preset = engine.getPreset()
        val tilt = if (enabled) engine.getTilt() else 0f
        val scale = if (enabled) engine.getScale() else 1f

        val rows = listOf(
            listOf(
                KeyDef("あ", "いうえお", listOf("あ", "い", "う", "え", "お")),
                KeyDef("か", "きくけこ", listOf("か", "き", "く", "け", "こ")),
                KeyDef("さ", "しすせそ", listOf("さ", "し", "す", "せ", "そ")),
                KeyDef("⌫", "消す", fn = true)
            ),
            listOf(
                KeyDef("た", "ちつてと", listOf("た", "ち", "つ", "て", "と")),
                KeyDef("な", "にぬねの", listOf("な", "に", "ぬ", "ね", "の")),
                KeyDef("は", "ひふへほ", listOf("は", "ひ", "ふ", "へ", "ほ")),
                KeyDef("゛゜", "小/濁", fn = true)
            ),
            listOf(
                KeyDef("ま", "みむめも", listOf("ま", "み", "む", "め", "も")),
                KeyDef("や", "ゆ よ", listOf("や", "「", "ゆ", "」", "よ")),
                KeyDef("ら", "りるれろ", listOf("ら", "り", "る", "れ", "ろ")),
                KeyDef("空白", "変換", fn = true)
            ),
            listOf(
                KeyDef("ー", "、。！", listOf("ー", "、", "。", "！", "？")),
                KeyDef("わ", "を ん", listOf("わ", "を", "ん", "ー", "〜")),
                KeyDef("、。", "句読点", listOf("、", "。", "？", "！", "…")),
                KeyDef("確定", "改行", fn = true)
            )
        )

        rows.forEachIndexed { rowIdx, row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { colIdx, k ->
                val (dxDp, dyDp) = if (enabled) preset.offsetDp(colIdx, rowIdx) else (0f to 0f)
                val b = TextView(this).apply {
                    gravity = Gravity.CENTER
                    val full = if (k.sub.isNotEmpty()) "${k.label}\n${k.sub}" else k.label
                    val span = SpannableString(full)
                    if (k.sub.isNotEmpty()) {
                        span.setSpan(
                            ForegroundColorSpan(Color.parseColor("#64748B")),
                            k.label.length + 1,
                            full.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                    text = span
                    textSize = if (k.fn) 12.5f else 17f
                    setTextColor(Color.parseColor("#18202C"))
                    background = roundedBg(if (k.fn) "#E3E8F0" else "#FFFFFF", 9f)
                    rotation = tilt
                    scaleX = scale
                    scaleY = scale
                    translationX = dp(dxDp.toInt()).toFloat()
                    translationY = dp(dyDp.toInt()).toFloat()

                    var sx = 0f
                    var sy = 0f
                    var activeCh = k.flick?.firstOrNull() ?: ""
                    setOnTouchListener { v, ev ->
                        when (ev.action) {
                            MotionEvent.ACTION_DOWN -> {
                                sx = ev.rawX; sy = ev.rawY
                                if (k.flick != null) {
                                    activeCh = k.flick[0]
                                    flickBanner.text = activeCh
                                    flickBanner.visibility = View.VISIBLE
                                }
                                v.alpha = 0.78f
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (k.flick != null) {
                                    val dx = ev.rawX - sx
                                    val dy = ev.rawY - sy
                                    activeCh = when {
                                        hypot(dx, dy) < 28f -> k.flick[0]
                                        abs(dx) > abs(dy) -> if (dx < 0) k.flick[1] else k.flick[3]
                                        else -> if (dy < 0) k.flick[2] else k.flick[4]
                                    }
                                    flickBanner.text = activeCh
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                v.alpha = 1f
                                flickBanner.visibility = View.INVISIBLE
                                if (ev.action == MotionEvent.ACTION_UP) {
                                    v.performClick()
                                    if (k.flick != null) {
                                        appendKana(activeCh)
                                    } else when (k.label) {
                                        "⌫" -> backspace()
                                        "゛゜" -> applyDakuten()
                                        "空白" -> appendKana(" ")
                                        "確定" -> commitAll()
                                    }
                                }
                                true
                            }
                            else -> true
                        }
                    }
                }
                val lp = LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                r.addView(b, lp)
            }
            keysContainer.addView(r)
        }
    }

    private fun renderQwerty() {
        val rows = listOf(
            listOf("q","w","e","r","t","y","u","i","o","p"),
            listOf("a","s","d","f","g","h","j","k","l","-"),
            listOf("z","x","c","v","b","n","m",",",".","⌫"),
            listOf("空白", "確定")
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val b = Button(this).apply {
                    text = k
                    textSize = if (k.length > 1) 12f else 15f
                    setPadding(0, 0, 0, 0)
                    background = roundedBg(if (k in listOf("⌫", "空白", "確定")) "#E3E8F0" else "#FFFFFF", 7f)
                    setOnClickListener {
                        when (k) {
                            "⌫" -> backspace()
                            "空白" -> appendKana(" ")
                            "確定" -> commitAll()
                            else -> appendRomaji(k)
                        }
                    }
                }
                val weight = if (k == "空白") 3f else 1f
                val lp = LinearLayout.LayoutParams(0, dp(46), weight).apply {
                    setMargins(dp(2), dp(3), dp(2), dp(3))
                }
                r.addView(b, lp)
            }
            keysContainer.addView(r)
        }
    }

    private data class KeyDef(
        val label: String,
        val sub: String = "",
        val flick: List<String>? = null,
        val fn: Boolean = false
    )

    private fun roundedBg(hex: String, radiusDp: Float, strokeHex: String? = null) = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = dp(radiusDp.toInt()).toFloat()
        if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
