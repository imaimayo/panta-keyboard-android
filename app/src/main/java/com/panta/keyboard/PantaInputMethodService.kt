package com.panta.keyboard

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
    private lateinit var actionBtn: Button
    private lateinit var keysContainer: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var rawKana = ""
    private var romajiBuf = ""
    private var segments = mutableListOf<Segment>()
    private var selectedIdx: Int? = null
    private var ghost: GhostSuggestion? = null
    private var isQwerty = false

    private val ghostRunnable = Runnable {
        if (selectedIdx == null) {
            ghost = engine.findGhost(rawKana)
            renderBars()
        }
    }

    private val typoRunnable = Runnable {
        if (!isQwerty) return@Runnable
        for ((wrong, right) in engine.romajiTypoMap) {
            if (romajiBuf.lowercase().endsWith(wrong)) {
                rawKana = right
                romajiBuf = ""
                updateSegments()
                break
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = PantaEngine(this)
    }

    override fun onCreateInputView(): View {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#DFE5EE"))
            setPadding(8, 8, 8, 12)
        }

        // Bunsetsu edit bar
        val barWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(8, 6, 8, 6)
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

        actionBtn = Button(this).apply {
            text = "✓"
            textSize = 14f
            setOnClickListener {
                val idx = selectedIdx
                if (idx != null && idx in segments.indices) {
                    val seg = segments[idx]
                    engine.addUserWord(seg.text, seg.read)
                    selectedIdx = null
                    renderBars()
                } else {
                    commitAll()
                }
            }
        }
        barWrap.addView(actionBtn, LinearLayout.LayoutParams(dp(44), dp(36)))
        root.addView(barWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Candidate bar
        val candScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8, 4, 8, 4)
        }
        candScroll.addView(candidateRow)
        root.addView(candScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)))

        // Mode bar
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(4, 6, 4, 4)
        }
        val toggleModeBtn = Button(this).apply {
            text = "12キー / QWERTY"
            textSize = 11f
            setOnClickListener {
                isQwerty = !isQwerty
                renderKeys()
            }
        }
        modeBar.addView(toggleModeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
        root.addView(modeBar)

        keysContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(keysContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        renderBars()
        renderKeys()
        return root
    }

    private fun updateSegments() {
        segments = engine.segment(rawKana)
        val ic = currentInputConnection
        ic?.setComposingText(segments.joinToString("") { it.text } + romajiBuf, 1)
        handler.removeCallbacks(ghostRunnable)
        ghost = null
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
        ghost = null
        renderBars()
    }

    private fun appendKana(ch: String) {
        rawKana += ch
        updateSegments()
    }

    private fun appendRomaji(ch: String) {
        romajiBuf += ch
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

    private fun renderBars() {
        bunsetsuRow.removeAllViews()
        segments.forEachIndexed { idx, seg ->
            val chip = TextView(this).apply {
                text = seg.text
                textSize = 15f
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setTextColor(if (selectedIdx == idx) Color.parseColor("#2563EB") else Color.parseColor("#18202C"))
                background = roundedBg(if (selectedIdx == idx) "#E8F0FE" else "#FFFFFF", 6f)
                setOnClickListener {
                    selectedIdx = if (selectedIdx == idx) null else idx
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
                        updateSegments()
                    }
                }
                bunsetsuRow.addView(div)
            }
        }

        val g = ghost
        if (g != null && selectedIdx == null) {
            val suffix = if (g.full.startsWith(g.trigger)) g.full.removePrefix(g.trigger) else g.full
            val gView = TextView(this).apply {
                text = suffix
                textSize = 14f
                setTextColor(Color.parseColor("#8290A3"))
                setPadding(dp(6), dp(4), dp(6), dp(4))
                setOnClickListener {
                    val base = rawKana.dropLast(g.trigger.length)
                    rawKana = base + g.reading
                    segments = engine.segment(base)
                    segments.add(Segment(g.reading, g.full))
                    ghost = null
                    currentInputConnection?.setComposingText(segments.joinToString("") { it.text }, 1)
                    renderBars()
                }
            }
            bunsetsuRow.addView(gView)
        }

        actionBtn.text = if (selectedIdx != null) "登録" else "✓"

        candidateRow.removeAllViews()
        val idx = selectedIdx
        if (idx != null && idx in segments.indices) {
            engine.getCandidates(segments[idx].read).forEach { cand ->
                val c = TextView(this).apply {
                    text = cand
                    textSize = 13.5f
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    setTextColor(Color.parseColor("#18202C"))
                    background = roundedBg("#FFFFFF", 14f)
                    setOnClickListener {
                        segments[idx].text = cand
                        currentInputConnection?.setComposingText(segments.joinToString("") { it.text }, 1)
                        renderBars()
                    }
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.marginEnd = dp(6)
                candidateRow.addView(c, lp)
            }
        }
    }

    private fun renderKeys() {
        keysContainer.removeAllViews()
        if (isQwerty) renderQwerty() else render12Keys()
    }

    private fun render12Keys() {
        val tilt = engine.getTilt()
        val scale = engine.getScale()
        val rows = listOf(
            listOf(KeyDef("あ", listOf("あ", "い", "う", "え", "お")), KeyDef("か", listOf("か", "き", "く", "け", "こ")), KeyDef("さ", listOf("さ", "し", "す", "せ", "そ")), KeyDef("⌫", fn = true)),
            listOf(KeyDef("た", listOf("た", "ち", "つ", "て", "と")), KeyDef("な", listOf("な", "に", "ぬ", "ね", "の")), KeyDef("は", listOf("は", "ひ", "ふ", "へ", "ほ")), KeyDef("空白", fn = true)),
            listOf(KeyDef("ま", listOf("ま", "み", "む", "め", "も")), KeyDef("や", listOf("や", "「", "ゆ", "」", "よ")), KeyDef("ら", listOf("ら", "り", "る", "れ", "ろ")), KeyDef("変換", fn = true)),
            listOf(KeyDef("ー", listOf("ー", "、", "。", "！", "？")), KeyDef("わ", listOf("わ", "を", "ん", "ー", "〜")), KeyDef("、。", listOf("、", "。", "？", "！", "…")), KeyDef("確定", fn = true))
        )
        rows.forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { k ->
                val b = Button(this).apply {
                    text = k.label
                    textSize = if (k.fn) 12f else 18f
                    setTextColor(Color.parseColor("#18202C"))
                    background = roundedBg(if (k.fn) "#E3E8F0" else "#FFFFFF", 8f)
                    rotation = tilt
                    scaleX = scale
                    scaleY = scale
                    var sx = 0f
                    var sy = 0f
                    setOnTouchListener { v, ev ->
                        when (ev.action) {
                            MotionEvent.ACTION_DOWN -> { sx = ev.rawX; sy = ev.rawY; true }
                            MotionEvent.ACTION_UP -> {
                                v.performClick()
                                if (k.flick != null) {
                                    val dx = ev.rawX - sx
                                    val dy = ev.rawY - sy
                                    val ch = when {
                                        hypot(dx, dy) < 28f -> k.flick[0]
                                        abs(dx) > abs(dy) -> if (dx < 0) k.flick[1] else k.flick[3]
                                        else -> if (dy < 0) k.flick[2] else k.flick[4]
                                    }
                                    appendKana(ch)
                                } else when (k.label) {
                                    "⌫" -> backspace()
                                    "空白", "変換" -> appendKana(" ")
                                    "確定" -> commitAll()
                                }
                                true
                            }
                            else -> true
                        }
                    }
                }
                val lp = LinearLayout.LayoutParams(0, dp(52), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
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
                val lp = LinearLayout.LayoutParams(0, dp(46), weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
                r.addView(b, lp)
            }
            keysContainer.addView(r)
        }
    }

    private data class KeyDef(val label: String, val flick: List<String>? = null, val fn: Boolean = false)

    private fun roundedBg(hex: String, radiusDp: Float) = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = dp(radiusDp.toInt()).toFloat()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
