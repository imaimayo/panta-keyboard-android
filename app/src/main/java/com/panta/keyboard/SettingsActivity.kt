package com.panta.keyboard

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {
    private lateinit var engine: PantaEngine
    private lateinit var wordContainer: LinearLayout
    private lateinit var tiltLabel: TextView
    private lateinit var scaleLabel: TextView
    private lateinit var tiltBar: SeekBar
    private lateinit var scaleBar: SeekBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = PantaEngine(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F4F6F9"))
            setPadding(dp(16), dp(20), dp(16), dp(32))
        }

        root.addView(TextView(this).apply {
            text = "Panta Keyboard 設定"
            textSize = 22f
            setTextColor(Color.parseColor("#18202C"))
            setPadding(0, 0, 0, dp(4))
        })

        root.addView(TextView(this).apply {
            text = "完全オフライン動作（INTERNET 権限なし）"
            textSize = 12.5f
            setTextColor(Color.parseColor("#5F6C7B"))
            setPadding(0, 0, 0, dp(14))
        })

        // Card 1: Setup
        val setupCard = makeCard("初期設定・デフォルト切替")
        setupCard.addView(TextView(this).apply {
            text = "※ キーボードを有効にする際、Android 標準の警告（「入力したすべてのテキストを収集できる可能性があります」）が出ますが、すべてのサードパーティ製キーボード共通の OS 仕様です。本アプリはインターネット権限を持たず外部送信を行いません。"
            textSize = 12f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, 0, 0, dp(10))
        })
        setupCard.addView(Button(this).apply {
            text = "1. キーボードを有効にする（システム設定）"
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        setupCard.addView(Button(this).apply {
            text = "2. デフォルトキーボードに切り替える"
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        })
        root.addView(setupCard, cardParams())

        // Card 2: Japanese Input
        val jpCard = makeCard("日本語入力")
        jpCard.addView(CheckBox(this).apply {
            text = "打ちかけの語の続きを表示（ゴースト補完）"
            isChecked = engine.isGhostEnabled()
            setOnCheckedChangeListener { _, checked -> engine.setGhostEnabled(checked) }
        })
        jpCard.addView(CheckBox(this).apply {
            text = "打ち間違いを自動で直す（ローマ字・実験的）"
            isChecked = engine.isTypoAutoFixEnabled()
            setOnCheckedChangeListener { _, checked -> engine.setTypoAutoFixEnabled(checked) }
        })
        root.addView(jpCard, cardParams())

        // Card 3: 12-key Shape
        val shapeCard = makeCard("12キーの形")
        shapeCard.addView(CheckBox(this).apply {
            text = "12キーの形を指に合わせる"
            isChecked = engine.isShapeEnabled()
            setOnCheckedChangeListener { _, checked -> engine.setShapeEnabled(checked) }
        })

        tiltLabel = TextView(this).apply {
            text = "傾き: ${engine.getTilt().toInt()}°"
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
        }
        shapeCard.addView(tiltLabel)
        tiltBar = SeekBar(this).apply {
            max = 28 // -14..+14
            progress = (engine.getTilt().toInt() + 14).coerceIn(0, 28)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p - 14
                    tiltLabel.text = "傾き: ${v}°"
                    if (fromUser) engine.setTilt(v.toFloat())
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        shapeCard.addView(tiltBar)

        scaleLabel = TextView(this).apply {
            text = "キーの大きさ: ${(engine.getScale() * 100).toInt()}%"
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
        }
        shapeCard.addView(scaleLabel)
        scaleBar = SeekBar(this).apply {
            max = 35 // 80..115
            progress = ((engine.getScale() * 100).toInt() - 80).coerceIn(0, 35)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + 80
                    scaleLabel.text = "キーの大きさ: ${v}%"
                    if (fromUser) engine.setScale(v / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        shapeCard.addView(scaleBar)

        KeyShapePreset.values().forEach { preset ->
            shapeCard.addView(Button(this).apply {
                text = "${preset.label}（傾き ${preset.tilt.toInt()}° / ${(preset.scale * 100).toInt()}%）"
                setOnClickListener {
                    engine.setPreset(preset)
                    engine.setTilt(preset.tilt)
                    engine.setScale(preset.scale)
                    tiltBar.progress = (preset.tilt.toInt() + 14).coerceIn(0, 28)
                    scaleBar.progress = ((preset.scale * 100).toInt() - 80).coerceIn(0, 35)
                }
            })
        }
        root.addView(shapeCard, cardParams())

        // Card 4: Registered Words
        val dictCard = makeCard("単語の登録")
        wordContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dictCard.addView(wordContainer)
        root.addView(dictCard, cardParams())

        renderWords()
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        renderWords()
    }

    private fun renderWords() {
        wordContainer.removeAllViews()
        if (engine.userWords.isEmpty()) {
            wordContainer.addView(TextView(this).apply {
                text = "登録された単語はありません。入力中に文節を選んで右の「登録」ボタンを押すと、その場で登録できます。"
                textSize = 12.5f
                setTextColor(Color.parseColor("#64748B"))
            })
            return
        }
        engine.userWords.forEachIndexed { idx, w ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(TextView(this).apply {
                text = "${w.word}（${w.reading}）"
                textSize = 14f
                setTextColor(Color.parseColor("#18202C"))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Button(this).apply {
                text = "削除"
                setOnClickListener {
                    engine.removeUserWord(idx)
                    renderWords()
                }
            })
            wordContainer.addView(row)
        }
    }

    private fun makeCard(title: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.parseColor("#D8E0EB"))
        }
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(TextView(this@SettingsActivity).apply {
            text = title
            textSize = 15f
            setTextColor(Color.parseColor("#18202C"))
            setPadding(0, 0, 0, dp(8))
        })
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(12) }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
