package com.panta.keyboard

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Material 3 Expressive settings home screen modeled faithfully after Panta-Morphe's
 * SettingsActivity.java: collapsing large title, grouped morphing rows, Lucide icons,
 * 12-key shape entry, Liquid Glass gallery with real bundled wallpapers, segment strip
 * settings, word registration manager, typo/English correction, and learning controls.
 */
class SettingsActivity : Activity() {
    companion object {
        private const val REQ_ADD_GLASS = 4201
    }

    private lateinit var c: Palette
    private lateinit var engine: PantaEngine
    private lateinit var fitSummary: TextView
    private lateinit var wordSummary: TextView
    private lateinit var learningSummary: TextView
    private lateinit var geminiKeySummary: TextView
    private lateinit var geminiModelSummary: TextView
    private lateinit var glassGallery: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_DayNight)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        c = Palette(this)
        engine = PantaEngine(this)
        window.setBackgroundDrawable(ColorDrawable(c.background))
        setContentView(build())
        Edge.toEdge(window, c.dark)
    }

    override fun onResume() {
        super.onResume()
        refreshSummaries()
        fillGlassGallery()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ADD_GLASS && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val id = GlassStore.addOwnImage(this, uri) ?: return
            startActivity(Intent(this, GlassActivity::class.java).putExtra(GlassActivity.EXTRA_PIC, id))
        }
    }

    private fun dp(v: Float) = M3Views.dp(this, v)

    private fun build(): View {
        val root = FrameLayout(this)
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(c.background)
        }
        val iconBadge = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c.surfaceHighest)
            }
            addView(ImageView(this@SettingsActivity).apply {
                setImageDrawable(LucideIcon(LucideIcon.KEYBOARD, c.onSurface))
            }, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
        }
        bar.addView(iconBadge, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        val small = M3Views.text(this, "Panta Keyboard", 21f, c.onSurface).apply {
            setPadding(dp(12f), 0, 0, 0)
            alpha = 0f
        }
        bar.addView(small, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val large = M3Views.text(this, "日本語入力", 36f, c.onSurface).apply {
            setPadding(dp(24f), dp(26f), dp(24f), dp(6f))
        }
        list.addView(large)
        list.addView(M3Views.text(this, "Panta Keyboard・基本オフライン（Gemini 有効時のみ変換中テキストを送信）", 12.5f, c.onSurfaceVariant).apply {
            setPadding(dp(24f), 0, dp(24f), dp(18f))
        })

        root.setOnApplyWindowInsetsListener { _, insets ->
            val r = Edge.room(insets, false)
            bar.setPadding(dp(16f) + r.left, r.top + dp(8f), dp(16f) + r.right, dp(8f))
            scroll.setPadding(r.left, r.top + dp(56f), r.right, r.bottom + dp(28f))
            Edge.consumed(insets)
        }
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            val f = ((y - dp(16f)) / dp(40f).toFloat()).coerceIn(0f, 1f)
            small.alpha = f
            large.alpha = 1f - f
            bar.setBackgroundColor(Palette.mix(c.background, c.surfaceHigh, (y / dp(56f).toFloat()).coerceIn(0f, 1f)))
        }

        // Section: Setup
        list.addView(M3Views.groupRow(
            this, c,
            "1. キーボードを有効にする",
            "システム設定で Panta Keyboard をオンにします（パスワード欄は送信・学習されません）",
            true, false, chevron()
        ) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }, M3Views.rowParams(this, true))

        list.addView(M3Views.groupRow(
            this, c,
            "2. デフォルトキーボードに切り替える",
            "入力方式の選択ダイアログを開きます",
            false, true, chevron()
        ) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }, M3Views.rowParams(this, false))

        // Section: Gemini AI (typo correction & context-aware conversion)
        list.addView(M3Views.sectionHeader(this, c, "Gemini AI（打ち間違い訂正・文脈変換）"))
        val geminiSw = M3Views.M3Switch(this, c, GeminiStore.isEnabled(this)).apply {
            setOnChange { GeminiStore.setEnabled(this@SettingsActivity, it) }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "Gemini AI を使う",
            "変換バーの星アイコンや自動停止時に、打ち間違い訂正と文節変換を行います",
            true, false, geminiSw
        ) { geminiSw.toggle() }, M3Views.rowParams(this, true))

        val geminiKeyRow = M3Views.groupRow(
            this, c,
            "Gemini API キー",
            "",
            false, false, chevron()
        ) { showGeminiKeyDialog() }
        geminiKeySummary = geminiKeyRow.tag as TextView
        list.addView(geminiKeyRow, M3Views.rowParams(this, false))

        val geminiModelRow = M3Views.groupRow(
            this, c,
            "使用モデル",
            "",
            false, false, chevron()
        ) { showGeminiModelDialog() }
        geminiModelSummary = geminiModelRow.tag as TextView
        list.addView(geminiModelRow, M3Views.rowParams(this, false))

        val geminiAutoSw = M3Views.M3Switch(this, c, GeminiStore.isAutoConvertEnabled(this)).apply {
            setOnChange { GeminiStore.setAutoConvertEnabled(this@SettingsActivity, it) }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "入力が一息ついたら自動で訂正・変換",
            "オフにすると変換バーの AI ボタンをタップしたときだけ通信します（パスワード欄は常に除外）",
            false, true, geminiAutoSw
        ) { geminiAutoSw.toggle() }, M3Views.rowParams(this, false))

        // Section: 12-key Shape (MAIN Panta-Morphe feature!)
        list.addView(M3Views.sectionHeader(this, c, "12キーの形"))
        val fitRow = M3Views.groupRow(
            this, c,
            "12キーの形を指に合わせる",
            "",
            true, true, chevron()
        ) { startActivity(Intent(this, FitSettingsActivity::class.java)) }
        fitSummary = fitRow.tag as TextView
        list.addView(fitRow, M3Views.rowParams(this, true))

        // Section: Liquid Glass Theme gallery
        list.addView(M3Views.sectionHeader(this, c, "テーマ・液体ガラス"))
        val hScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(16f), 0, dp(16f), dp(4f))
            clipToPadding = false
        }
        glassGallery = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hScroll.addView(glassGallery)
        list.addView(hScroll)

        // Section: Segment Strip
        list.addView(M3Views.sectionHeader(this, c, "上段（文節の欄）"))
        val hideCandSw = M3Views.M3Switch(this, c, engine.hideCandidatesUntilFocus).apply {
            setOnChange { engine.hideCandidatesUntilFocus = it }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "文節を選ぶまで下の候補欄を隠す",
            "オフにすると、下の候補欄を常に表示します",
            true, false, hideCandSw
        ) { hideCandSw.toggle() }, M3Views.rowParams(this, true))

        val ghostSw = M3Views.M3Switch(this, c, engine.isGhostEnabled()).apply {
            setOnChange { engine.setGhostEnabled(it) }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "打ちかけの語の続きを表示",
            "予測した語の続きを文節の欄の末尾に薄く出します。タップで入力・長押しで一覧",
            false, true, ghostSw
        ) { ghostSw.toggle() }, M3Views.rowParams(this, false))

        // Section: Word Registration
        list.addView(M3Views.sectionHeader(this, c, "単語の登録"))
        val wordRow = M3Views.groupRow(
            this, c,
            "登録した単語",
            "",
            true, true, chevron()
        ) { showWordsDialog() }
        wordSummary = wordRow.tag as TextView
        list.addView(wordRow, M3Views.rowParams(this, true))

        // Section: Auto-fix & English/Japanese
        list.addView(M3Views.sectionHeader(this, c, "日英自動判別・自動修正"))
        val typoSw = M3Views.M3Switch(this, c, engine.isTypoAutoFixEnabled()).apply {
            setOnChange { engine.setTypoAutoFixEnabled(it) }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "打ち間違いを自動で直す",
            "12キーのフリック誤り・QWERTY ローマ字・英単語を自動で整えます（Gemini 設定時は文脈も考慮）",
            true, false, typoSw
        ) { typoSw.toggle() }, M3Views.rowParams(this, true))

        val capSw = M3Views.M3Switch(this, c, engine.autoCanonicalEnabled).apply {
            setOnChange { engine.autoCanonicalEnabled = it }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "固有名詞の大文字・小文字を自動補正",
            "iphone → iPhone、github → GitHub のように整えます",
            false, true, capSw
        ) { capSw.toggle() }, M3Views.rowParams(this, false))

        // Section: Learning
        list.addView(M3Views.sectionHeader(this, c, "学習"))
        val learnSw = M3Views.M3Switch(this, c, engine.learningEnabled).apply {
            setOnChange {
                engine.learningEnabled = it
                refreshSummaries()
            }
        }
        list.addView(M3Views.groupRow(
            this, c,
            "使っている間の自動学習",
            "押し位置・フリック角度・打ち間違い・変換候補・よく使う続きを端末内で学習します（パスワード欄は除外）",
            true, false, learnSw
        ) { learnSw.toggle() }, M3Views.rowParams(this, true))

        val statsRow = M3Views.groupRow(
            this, c,
            "学習の進み具合",
            "",
            false, false, null, null
        )
        learningSummary = statsRow.tag as TextView
        list.addView(statsRow, M3Views.rowParams(this, false))

        list.addView(M3Views.groupRow(
            this, c,
            "学習データをリセット",
            "登録した単語と手動で測った12キーの形は消えません",
            false, true, chevron()
        ) {
            AlertDialog.Builder(this)
                .setMessage("押し位置・フリック癖・打ち間違い・変換候補の学習データをリセットしますか？")
                .setNegativeButton("キャンセル", null)
                .setPositiveButton("リセット") { _, _ ->
                    engine.clearLearning()
                    refreshSummaries()
                }
                .show()
        }, M3Views.rowParams(this, false))

        list.addView(M3Views.text(
            this,
            "本アプリは Panta-Morphe の「12キーの形」「液体ガラス」「Material 3 Expressive UI」「Lucide アイコン」を単独 Android IME として移植し、Google Mozc OSS 辞書（BSD-3-Clause / IPAdic・約8.5万語）＋ コスト駆動 Viterbi DP 文節分割・英語フリック＆直接入力・使用中の自動学習・Gemini AI 訂正＆文脈変換を追加したものです。\n※ 学習データと API キー（Android Keystore AES-GCM 暗号化）は端末内にのみ保存され、パスワード欄・PIN 欄の入力内容は外部送信・学習されません。",
            11.5f,
            c.onSurfaceVariant
        ).apply {
            setPadding(dp(24f), dp(20f), dp(24f), dp(12f))
        })

        refreshSummaries()
        return root
    }

    private fun chevron(): View = ImageView(this).apply {
        setImageDrawable(LucideIcon(LucideIcon.CHEVRON_RIGHT, c.onSurfaceVariant))
        layoutParams = ViewGroup.LayoutParams(dp(20f), dp(20f))
    }

    private fun refreshSummaries() {
        val fitOn = FitLayouts.on(this)
        val cur = FitLayouts.load(this).current()
        fitSummary.text = if (fitOn) "オン・${cur.name}（タップして計測・調整）" else "オフ・${cur.name}（タップして計測・調整）"

        val hasKey = GeminiStore.hasApiKey(this)
        geminiKeySummary.text = if (hasKey) {
            "設定済み（${GeminiStore.maskedKeyHint(this)}）・タップして編集／テスト"
        } else {
            "未設定（タップして Google AI Studio の API キーを入力）"
        }
        val m = GeminiStore.model(this)
        val presetLabel = GeminiStore.PRESET_MODELS.firstOrNull { it.first == m }?.second
        geminiModelSummary.text = presetLabel ?: m

        val hs = HabitLearner.stats(this)
        val lc = engine.learnedCount()
        learningSummary.text = if (!hs.hasAny && lc == 0) {
            "まだデータがありません。普段どおり入力すると少しずつ最適化されます"
        } else {
            "タップ ${hs.totalTaps}回・フリック ${hs.totalFlicks}回・誤字 ${hs.typoCount}件・変換 ${lc}語・続き ${hs.phraseCount}組"
        }

        val n = engine.userWords.size
        wordSummary.text = if (n == 0) {
            "登録した単語はまだありません。文節を選んで右の本ボタンから登録できます"
        } else {
            "$n 語（タップして確認・追加・削除）"
        }
    }

    private fun showGeminiKeyDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(4f))
        }
        val desc = M3Views.text(
            this,
            "Google AI Studio の Gemini API キーを入力してください。Android Keystore（AES-GCM）で端末内に暗号化保存します。",
            12.5f,
            c.onSurfaceVariant
        )
        box.addView(desc)
        val input = EditText(this).apply {
            hint = if (GeminiStore.hasApiKey(this@SettingsActivity)) "新しいキーで上書き（空欄なら変更なし）" else "AIza..."
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        box.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })
        val statusText = M3Views.text(this, "", 12f, c.primary).apply {
            setPadding(0, dp(8f), 0, 0)
        }
        box.addView(statusText)

        val dlg = AlertDialog.Builder(this)
            .setTitle("Gemini API キー")
            .setView(box)
            .setNegativeButton("キャンセル", null)
            .setNeutralButton("接続テスト", null)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isNotEmpty()) {
                    GeminiStore.saveApiKey(this, raw)
                }
                refreshSummaries()
            }
            .create()

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val candidate = input.text.toString().trim().ifEmpty { GeminiStore.getApiKey(this) }
                statusText.setTextColor(c.onSurfaceVariant)
                statusText.text = "接続確認中..."
                GeminiClient.testConnection(candidate, GeminiStore.model(this)) { ok, msg ->
                    statusText.setTextColor(if (ok) c.primary else 0xFFD93025.toInt())
                    statusText.text = msg
                }
            }
            if (GeminiStore.hasApiKey(this)) {
                val clearBtn = M3Views.text(this, "保存済みキーを削除", 12.5f, 0xFFD93025.toInt()).apply {
                    setPadding(0, dp(10f), 0, dp(4f))
                    setOnClickListener {
                        GeminiStore.saveApiKey(this@SettingsActivity, "")
                        refreshSummaries()
                        dlg.dismiss()
                    }
                }
                box.addView(clearBtn)
            }
        }
        dlg.show()
    }

    private fun showGeminiModelDialog() {
        val items = GeminiStore.PRESET_MODELS.map { it.second }.toMutableList().apply {
            add("カスタムモデル ID を入力...")
        }.toTypedArray()
        val curModel = GeminiStore.model(this)
        val checked = GeminiStore.PRESET_MODELS.indexOfFirst { it.first == curModel }
        AlertDialog.Builder(this)
            .setTitle("Gemini モデルを選択")
            .setSingleChoiceItems(items, checked) { dlg, which ->
                if (which in GeminiStore.PRESET_MODELS.indices) {
                    GeminiStore.setModel(this, GeminiStore.PRESET_MODELS[which].first)
                    refreshSummaries()
                    dlg.dismiss()
                } else {
                    dlg.dismiss()
                    val input = EditText(this).apply {
                        setText(curModel)
                        hint = "例: gemini-3.5-flash-lite"
                        setSingleLine(true)
                    }
                    val pad = FrameLayout(this).apply {
                        setPadding(dp(20f), dp(10f), dp(20f), 0)
                        addView(input)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("カスタムモデル ID")
                        .setView(pad)
                        .setNegativeButton("キャンセル", null)
                        .setPositiveButton("保存") { _, _ ->
                            GeminiStore.setModel(this, input.text.toString())
                            refreshSummaries()
                        }
                        .show()
                }
            }
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun fillGlassGallery() {
        glassGallery.removeAllViews()
        val enabled = GlassStore.isEnabled(this)
        val activePic = GlassStore.currentPicture(this)

        GlassStore.allPictures(this).forEach { pic ->
            val card = GlassCardView(this, pic, GlassStore.pictureName(this, pic), enabled && activePic == pic) {
                startActivity(Intent(this, GlassActivity::class.java).putExtra(GlassActivity.EXTRA_PIC, pic))
            }
            glassGallery.addView(card, LinearLayout.LayoutParams(dp(106f), dp(86f)).apply { marginEnd = dp(10f) })
        }

        // Add own photo card
        val add = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(c.surfaceHighest)
                cornerRadius = dp(16f).toFloat()
            }
            val inner = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            inner.addView(ImageView(this@SettingsActivity).apply {
                setImageDrawable(LucideIcon(LucideIcon.PLUS, c.onSurface))
            }, LinearLayout.LayoutParams(dp(24f), dp(24f)))
            inner.addView(M3Views.text(this@SettingsActivity, "画像を追加", 11f, c.onSurface).apply {
                setPadding(0, dp(4f), 0, 0)
            })
            addView(inner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                startActivityForResult(i, REQ_ADD_GLASS)
            }
        }
        glassGallery.addView(add, LinearLayout.LayoutParams(dp(92f), dp(86f)).apply { marginEnd = dp(10f) })
    }

    private fun showWordsDialog() {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(8f))
        }

        val addWord = EditText(this).apply { hint = "単語（例: 木漏れ日珈琲）" }
        val addRead = EditText(this).apply { hint = "読み（例: こもれびこーひー）" }
        list.addView(addWord)
        list.addView(addRead)

        val rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dlg = AlertDialog.Builder(this)
            .setTitle("登録した単語")
            .setView(ScrollView(this).apply { addView(list) })
            .setNegativeButton("閉じる", null)
            .setPositiveButton("追加") { _, _ ->
                val w = addWord.text.toString().trim()
                val r = addRead.text.toString().trim()
                if (w.isNotEmpty() && r.isNotEmpty()) {
                    engine.addUserWord(w, r)
                    refreshSummaries()
                }
            }
            .create()

        fun renderRows() {
            rowsBox.removeAllViews()
            if (engine.userWords.isEmpty()) {
                rowsBox.addView(M3Views.text(this, "まだ登録されていません。", 13f, c.onSurfaceVariant).apply {
                    setPadding(0, dp(10f), 0, dp(4f))
                })
                return
            }
            engine.userWords.forEachIndexed { idx, uw ->
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6f), 0, dp(6f))
                }
                r.addView(M3Views.text(this, "${uw.word}（${uw.reading}）", 14f, c.onSurface),
                    LinearLayout.LayoutParams(0, -2, 1f))
                val del = M3Views.roundIcon(this, c, LucideIcon.TRASH, "削除") {
                    engine.removeUserWord(idx)
                    renderRows()
                    refreshSummaries()
                }
                r.addView(del, LinearLayout.LayoutParams(dp(38f), dp(38f)))
                rowsBox.addView(r)
            }
        }
        renderRows()
        list.addView(rowsBox)
        dlg.show()
    }

    /** Thumbnail card matching Panta-Morphe's GlassThemes.Card. */
    private class GlassCardView(
        ctx: Context,
        pic: String,
        private val label: String,
        private val chosen: Boolean,
        tap: () -> Unit
    ) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val path = Path()
        private val bmp = GlassStore.loadBitmap(ctx, pic, 320)
        private val dp = ctx.resources.displayMetrics.density

        init {
            setOnClickListener { tap() }
        }

        override fun onDraw(canvas: Canvas) {
            val r = RectF(0f, 0f, width.toFloat(), height.toFloat())
            val round = 14f * dp
            if (chosen) r.inset(3f * dp, 3f * dp)

            p.style = Paint.Style.FILL
            if (bmp != null) {
                val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val k = max(r.width() / bmp.width, r.height() / bmp.height)
                shader.setLocalMatrix(Matrix().apply {
                    setScale(k, k)
                    postTranslate(r.centerX() - bmp.width * k / 2f, r.centerY() - bmp.height * k / 2f)
                })
                p.shader = shader
            } else {
                p.color = 0xFF606880.toInt()
            }
            canvas.drawRoundRect(r, round, round, p)
            p.shader = null

            canvas.save()
            path.reset()
            path.addRoundRect(r, round, round, Path.Direction.CW)
            canvas.clipPath(path)

            val gap = 3f * dp
            val foot = 20f * dp
            val w = r.width() - 12f * dp
            val x0 = r.left + 6f * dp
            val y0 = r.top + 6f * dp
            val h = (r.height() - foot - 6f * dp - 2f * gap) / 3f
            val u = (w - 4f * gap) / 5.4f
            for (row in 0..2) {
                var x = x0
                for (i in 0..4) {
                    val kw = if (i == 0 || i == 4) u * 0.9f else u * 1.2f
                    val k = RectF(x, y0 + row * (h + gap), x + kw, y0 + row * (h + gap) + h)
                    val kr = min(h, kw) * 0.32f
                    p.style = Paint.Style.FILL
                    p.color = 0x47FFFFFF
                    canvas.drawRoundRect(k, kr, kr, p)
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = dp
                    p.color = 0xA6FFFFFF.toInt()
                    k.inset(dp / 2f, dp / 2f)
                    canvas.drawRoundRect(k, kr, kr, p)
                    x += kw + gap
                }
            }
            p.style = Paint.Style.FILL
            p.color = 0x99000000.toInt()
            canvas.drawRect(r.left, r.bottom - 18f * dp, r.right, r.bottom, p)
            canvas.restore()

            p.color = Color.WHITE
            p.textSize = 11f * dp
            p.textAlign = Paint.Align.CENTER
            canvas.drawText(label, r.centerX(), r.bottom - 5.2f * dp, p)

            if (chosen) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2.5f * dp
                p.color = 0xFF3D7BFF.toInt()
                val o = RectF(0f, 0f, width.toFloat(), height.toFloat())
                o.inset(1.25f * dp, 1.25f * dp)
                canvas.drawRoundRect(o, round + dp, round + dp, p)
            }
        }
    }
}
