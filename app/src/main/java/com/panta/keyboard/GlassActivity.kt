package com.panta.keyboard

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.LocaleList
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * 「液体ガラス」 customization screen styled after Panta-Morphe's GlassActivity.java.
 */
class GlassActivity : Activity() {
    companion object {
        const val EXTRA_PIC = "picture"
    }

    private lateinit var c: Palette
    private lateinit var picture: String
    private lateinit var preview: GlassPreviewView
    private val kindButtons = mutableListOf<TextView>()
    private val inkButtons = mutableListOf<TextView>()
    private val accentDots = mutableListOf<View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_DayNight)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        c = Palette(this)
        picture = intent.getStringExtra(EXTRA_PIC) ?: GlassStore.currentPicture(this)
        GlassStore.setPicture(this, picture)
        window.setBackgroundDrawable(ColorDrawable(c.background))
        setContentView(build())
        Edge.toEdge(window, c.dark)
    }

    private fun dp(v: Float) = M3Views.dp(this, v)

    private fun build(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val r = Edge.room(insets, true)
            v.setPadding(r.left, r.top, r.right, r.bottom)
            Edge.consumed(insets)
        }

        // Top bar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(8f), dp(12f), dp(6f))
        }
        bar.addView(M3Views.roundIcon(this, c, LucideIcon.ARROW_LEFT, "戻る") { finish() },
            LinearLayout.LayoutParams(dp(48f), dp(48f)))
        bar.addView(M3Views.text(this, "液体ガラス・${GlassStore.pictureName(this, picture)}", 20f, c.onSurface).apply {
            setPadding(dp(12f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (picture.startsWith("own_")) {
            bar.addView(M3Views.roundIcon(this, c, LucideIcon.TRASH, "画像を削除") {
                GlassStore.removeOwn(this, picture)
                finish()
            }, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        }
        root.addView(bar)

        val scroll = ScrollView(this).apply { clipToPadding = false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(24f))
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // Live preview card
        preview = GlassPreviewView(this)
        body.addView(preview, LinearLayout.LayoutParams(-1, dp(168f)).apply { bottomMargin = dp(14f) })

        // Try-out input box
        val field = EditText(this).apply {
            hint = "ここで試し書き"
            textSize = 16f
            setTextColor(c.onSurface)
            setHintTextColor(c.onSurfaceVariant)
            inputType = InputType.TYPE_CLASS_TEXT
            imeHintLocales = LocaleList(Locale.JAPANESE)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = GradientDrawable().apply {
                setColor(c.surface)
                cornerRadius = dp(18f).toFloat()
            }
        }
        body.addView(field, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) })

        // Glass kind chips
        body.addView(label("ガラスの種類"))
        val kindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        GlassStore.KIND_NAMES.forEachIndexed { idx, name ->
            val btn = chip(name) {
                GlassStore.setKind(this, idx)
                refreshControls()
            }
            kindButtons.add(btn)
            kindRow.addView(btn, LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                if (idx > 0) marginStart = dp(8f)
            })
        }
        body.addView(kindRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) })

        // Ink color chips
        body.addView(label("文字とガラスの色"))
        val inkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        GlassStore.INK_NAMES.forEachIndexed { idx, name ->
            val btn = chip(name) {
                GlassStore.setInkMode(this, GlassStore.INKS[idx])
                refreshControls()
            }
            inkButtons.add(btn)
            inkRow.addView(btn, LinearLayout.LayoutParams(0, dp(40f), 1f).apply {
                if (idx > 0) marginStart = dp(8f)
            })
        }
        body.addView(inkRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) })

        // Accent colors
        body.addView(label("アクセントカラー"))
        val accentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        GlassStore.ACCENTS.forEach { col ->
            val dot = FrameLayout(this).apply {
                setOnClickListener {
                    GlassStore.setAccent(this@GlassActivity, col)
                    refreshControls()
                }
            }
            accentDots.add(dot)
            accentRow.addView(dot, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(8f) })
        }
        body.addView(accentRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) })

        // Sliders card
        body.addView(label("詳細調整"))
        val sliderCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Views.groupBg(this@GlassActivity, c, true, true)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        }
        sliderCard.addView(makeSlider("絵の暗さ", 0f, 80f, "%", GlassStore.knobDim(), 10))
        sliderCard.addView(makeSlider("屈折の強さ", 0f, 200f, "%", GlassStore.knobBend(), 70))
        sliderCard.addView(makeSlider("ぼかし", 0f, 100f, "%", GlassStore.knobBlur(), 30))
        sliderCard.addView(makeSlider("にごり", 0f, 80f, "%", GlassStore.knobMilk(), 24))
        sliderCard.addView(makeSlider("色のにじみ", 0f, 100f, "%", GlassStore.knobFringe(), 12))
        sliderCard.addView(makeSlider("縁の光", 0f, 200f, "%", GlassStore.knobLight(), 100))
        sliderCard.addView(makeSlider("押したときの光", 0f, 200f, "%", GlassStore.knobGlow(), 100))
        body.addView(sliderCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20f) })

        // Leave glass button
        body.addView(M3Views.pillButton(this, c, "液体ガラスをやめる", false) {
            GlassStore.setEnabled(this, false)
            finish()
        }, LinearLayout.LayoutParams(-1, dp(52f)))

        refreshControls()
        return root
    }

    private fun label(text: String) = M3Views.text(this, text, 13.5f, c.primary).apply {
        setPadding(dp(8f), 0, 0, dp(8f))
    }

    private fun chip(text: String, tap: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setOnClickListener { tap() }
    }

    private fun makeSlider(name: String, lo: Float, hi: Float, unit: String, key: String, def: Int): View {
        val s = M3Views.Slider(this, c, name, lo, hi, unit)
        s.set(GlassStore.getInt(this, key, def).toFloat(), true, object : M3Views.Slider.OnSlide {
            override fun onChange(value: Float) {
                GlassStore.setInt(this@GlassActivity, key, value.toInt())
                preview.invalidate()
            }
            override fun onDone(value: Float) {
                GlassStore.setInt(this@GlassActivity, key, value.toInt())
                preview.invalidate()
            }
        })
        return s.apply { layoutParams = LinearLayout.LayoutParams(-1, dp(48f)) }
    }

    private fun refreshControls() {
        val look = GlassStore.readLook(this)
        kindButtons.forEachIndexed { idx, tv ->
            val sel = look.kind == idx
            tv.setTextColor(if (sel) c.onPrimary else c.onSurface)
            tv.background = GradientDrawable().apply {
                setColor(if (sel) c.primary else c.surfaceHighest)
                cornerRadius = dp(20f).toFloat()
            }
        }
        inkButtons.forEachIndexed { idx, tv ->
            val sel = look.inkMode == GlassStore.INKS[idx]
            tv.setTextColor(if (sel) c.onPrimary else c.onSurface)
            tv.background = GradientDrawable().apply {
                setColor(if (sel) c.primary else c.surfaceHighest)
                cornerRadius = dp(20f).toFloat()
            }
        }
        accentDots.forEachIndexed { idx, view ->
            val col = GlassStore.ACCENTS[idx]
            val sel = look.accent == col
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(col)
                if (sel) setStroke(dp(3f), c.onSurface)
            }
        }
        preview.invalidate()
    }

    private inner class GlassPreviewView(ctx: android.content.Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val rect = RectF()
        private val roundRect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0 || h <= 0) return
            val look = GlassStore.readLook(context)
            val prepared = GlassStore.ensurePrepared(context, width, height) ?: return
            roundRect.set(0f, 0f, w, h)
            val clip = Path().apply { addRoundRect(roundRect, dp(22f).toFloat(), dp(22f).toFloat(), Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(prepared.first, 0f, 0f, p)

            // Draw mini glass keys matching Panta-Morphe's GlassThemes.Card preview
            val gap = dp(6f).toFloat()
            val pad = dp(12f).toFloat()
            val keyH = (h - pad * 2 - gap * 2) / 3f
            val u = (w - pad * 2 - gap * 4) / 5.4f
            val sampleLabels = arrayOf(
                arrayOf("↺", "あ", "か", "さ", "⌫"),
                arrayOf("◀", "た", "な", "は", "▶"),
                arrayOf("あa1", "ま", "や", "ら", "改行")
            )
            p.textAlign = Paint.Align.CENTER
            p.textSize = dp(14f).toFloat()
            val ink = GlassStore.inkColor(context)
            for (r in 0..2) {
                var x = pad
                for (col in 0..4) {
                    val kw = if (col == 0 || col == 4) u * 0.9f else u * 1.2f
                    val y = pad + r * (keyH + gap)
                    rect.set(x, y, x + kw, y + keyH)
                    val kr = if (r == 2 && (col == 0 || col == 4)) keyH / 2f else dp(10f).toFloat()
                    path.reset()
                    path.addRoundRect(rect, kr, kr, Path.Direction.CW)
                    if (r == 2 && col == 4) {
                        val acc = look.accent
                        p.style = Paint.Style.FILL
                        p.color = Color.argb(228, Color.red(acc), Color.green(acc), Color.blue(acc))
                        canvas.drawPath(path, p)
                        p.color = Color.WHITE
                    } else {
                        GlassStore.drawGlassKey(
                            context, canvas, path, rect, prepared.second,
                            look, r == 1 && col == 2, rect.centerX(), rect.centerY(), dp(1f).toFloat()
                        )
                        p.color = ink
                    }
                    p.style = Paint.Style.FILL
                    canvas.drawText(sampleLabels[r][col], rect.centerX(), rect.centerY() - (p.ascent() + p.descent()) / 2f, p)
                    x += kw + gap
                }
            }
            canvas.restore()
        }
    }
}
