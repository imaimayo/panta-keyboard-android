package com.panta.keyboard

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {
    private lateinit var engine: PantaEngine
    private lateinit var wordContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = PantaEngine(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        root.addView(TextView(this).apply {
            text = "Panta Keyboard 設定"
            textSize = 22f
            setPadding(0, 0, 0, 12)
        })

        root.addView(TextView(this).apply {
            text = "※ キーボードを有効にする際、Android 標準の警告画面（「入力したすべてのテキストを収集できる可能性があります」）が表示されますが、これはすべてのサードパーティ製キーボードで必ず表示される OS の仕様です。本アプリはインターネット権限（INTERNET）を持たない完全オフライン動作のため、入力内容が外部へ送信されることはありません。"
            textSize = 12.5f
            setPadding(0, 0, 0, 20)
        })

        // Step 1: Enable IME
        root.addView(Button(this).apply {
            text = "1. キーボードを有効にする（システム設定）"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        })

        // Step 2: Select as default IME
        root.addView(Button(this).apply {
            text = "2. デフォルトキーボードに切り替える"
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        })

        root.addView(TextView(this).apply {
            text = "\n12キーの形"
            textSize = 16f
            setPadding(0, 12, 0, 8)
        })

        KeyShapePreset.values().forEach { preset ->
            root.addView(Button(this).apply {
                text = "${preset.label}（傾き ${preset.tilt.toInt()}° / 倍率 ${(preset.scale * 100).toInt()}%）"
                setOnClickListener {
                    engine.setPreset(preset)
                    engine.setTilt(preset.tilt)
                    engine.setScale(preset.scale)
                }
            })
        }

        root.addView(TextView(this).apply {
            text = "\n登録した単語"
            textSize = 16f
            setPadding(0, 16, 0, 8)
        })

        wordContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(wordContainer)
        renderWords()

        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        renderWords()
    }

    private fun renderWords() {
        wordContainer.removeAllViews()
        if (engine.userWords.isEmpty()) {
            wordContainer.addView(TextView(this).apply {
                text = "登録された単語はありません。入力中に文節を選んで「登録」を押すと追加されます。"
            })
            return
        }
        engine.userWords.forEachIndexed { idx, w ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply {
                text = "${w.word}（${w.reading}）"
                textSize = 14f
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
}
