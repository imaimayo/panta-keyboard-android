package com.panta.keyboard

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 「12キーの形」 settings screen faithfully mirroring Panta-Morphe's FitSettings:
 * master switch, "自分の指で測る (59回)", "タップだけで測る (12回)", and two-part
 * radio + adjust rows for both "自分の形" and the 5 built-in samples.
 */
class FitSettingsActivity : Activity() {
    private lateinit var c: Palette
    private lateinit var list: LinearLayout
    private lateinit var masterSwitch: M3Views.M3Switch
    private lateinit var mineGroup: LinearLayout
    private lateinit var sampleGroup: LinearLayout
    private val radios = mutableMapOf<String, M3Views.M3Radio>()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault_DayNight)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        c = Palette(this)
        window.setBackgroundDrawable(ColorDrawable(c.background))
        setContentView(build())
        Edge.toEdge(window, c.dark)
    }

    override fun onResume() {
        super.onResume()
        masterSwitch.setChecked(FitLayouts.on(this), false)
        fillLayouts()
    }

    private fun dp(v: Float) = M3Views.dp(this, v)

    private fun build(): View {
        val root = FrameLayout(this)
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(c.background)
        }
        bar.addView(M3Views.roundIcon(this, c, LucideIcon.ARROW_LEFT, "戻る") { finish() },
            LinearLayout.LayoutParams(dp(48f), dp(48f)))
        val small = M3Views.text(this, "12キーの形", 21f, c.onSurface).apply {
            setPadding(dp(12f), 0, 0, 0)
            alpha = 0f
        }
        bar.addView(small, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val large = M3Views.text(this, "12キーの形", 34f, c.onSurface).apply {
            setPadding(dp(24f), dp(24f), dp(24f), dp(18f))
        }
        list.addView(large)

        root.setOnApplyWindowInsetsListener { _, insets ->
            val r = Edge.room(insets, false)
            bar.setPadding(dp(8f) + r.left, r.top + dp(8f), dp(16f) + r.right, dp(8f))
            scroll.setPadding(r.left, r.top + dp(64f), r.right, r.bottom + dp(28f))
            Edge.consumed(insets)
        }
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            val f = ((y - dp(16f)) / dp(40f).toFloat()).coerceIn(0f, 1f)
            small.alpha = f
            large.alpha = 1f - f
            bar.setBackgroundColor(Palette.mix(c.background, c.surfaceHigh, (y / dp(56f).toFloat()).coerceIn(0f, 1f)))
        }

        // Master switch
        masterSwitch = M3Views.M3Switch(this, c, FitLayouts.on(this)).apply {
            setOnChange { FitLayouts.setOn(this@FitSettingsActivity, it) }
        }
        val toggleRow = M3Views.groupRow(
            this, c,
            "12キーの形を指に合わせる",
            "測った位置・傾き・フリックのクセを反映し、普段の入力からも少しずつ微調整します",
            true, true, masterSwitch
        ) { masterSwitch.toggle() }
        list.addView(toggleRow, M3Views.rowParams(this, true))

        // Measure section
        list.addView(M3Views.sectionHeader(this, c, "測る"))
        list.addView(
            M3Views.groupRow(
                this, c,
                "自分の指で測る（59回）",
                "タップとフリックを測り、位置・傾き・フリックの向きをすべて学習します",
                true, false, chevron()
            ) { startActivity(FitActivity.measuring(this, true)) },
            M3Views.rowParams(this, true)
        )
        list.addView(
            M3Views.groupRow(
                this, c,
                "タップだけで測る（12回）",
                "12回のタップで終わります。フリックの向きはキーの並びから自動で決めます",
                false, true, chevron()
            ) { startActivity(FitActivity.measuring(this, false)) },
            M3Views.rowParams(this, false)
        )

        // User's own shapes
        list.addView(M3Views.sectionHeader(this, c, "自分の形"))
        mineGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(mineGroup)

        // Built-in samples
        list.addView(M3Views.sectionHeader(this, c, "見本から選ぶ"))
        sampleGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(sampleGroup)

        list.addView(M3Views.text(
            this,
            "※ 形の名前をタップすると、キーをドラッグして動かしたり傾き・大きさを変えたりできます。右の丸で使う形を選びます。",
            12.5f,
            c.onSurfaceVariant
        ).apply {
            setPadding(dp(24f), dp(16f), dp(24f), dp(12f))
        })

        return root
    }

    private fun chevron(): View = ImageView(this).apply {
        setImageDrawable(LucideIcon(LucideIcon.CHEVRON_RIGHT, c.onSurfaceVariant))
        layoutParams = ViewGroup.LayoutParams(dp(20f), dp(20f))
    }

    private fun fillLayouts() {
        mineGroup.removeAllViews()
        sampleGroup.removeAllViews()
        radios.clear()

        val store = FitLayouts.load(this)
        val cur = store.current().id
        val all = store.all()
        val mine = all.filter { it.mine }
        val samples = all.filter { !it.mine }

        if (mine.isEmpty()) {
            mineGroup.addView(
                M3Views.groupRow(
                    this, c,
                    "まだありません",
                    "「自分の指で測る」か「タップだけで測る」で作成できます",
                    true, true, null, null
                ),
                M3Views.rowParams(this, true)
            )
        } else {
            mine.forEachIndexed { idx, layout ->
                mineGroup.addView(
                    twoPartRow(layout, layout.id == cur, idx == 0, idx == mine.lastIndex),
                    M3Views.rowParams(this, idx == 0)
                )
            }
        }

        samples.forEachIndexed { idx, layout ->
            sampleGroup.addView(
                twoPartRow(layout, layout.id == cur, idx == 0, idx == samples.lastIndex),
                M3Views.rowParams(this, idx == 0)
            )
        }
    }

    private fun twoPartRow(layout: FitLayouts.Layout, checked: Boolean, first: Boolean, last: Boolean): View {
        val radio = M3Views.M3Radio(this, c, checked)
        radios[layout.id] = radio

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60f)
            background = M3Views.groupBg(this@FitSettingsActivity, c, first, last)
            setPadding(dp(20f), dp(8f), dp(8f), dp(8f))
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { FitActivity.adjust(this@FitSettingsActivity, layout.id) }
        }
        left.addView(M3Views.text(this, layout.name, 16f, c.onSurface).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        left.addView(M3Views.text(this, "タップしてキーを微調整", 12f, c.onSurfaceVariant))
        row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))

        // Vertical hairline divider matching Gboard's CustomSelectorWithWidgetPreference
        row.addView(View(this).apply {
            setBackgroundColor(Palette.mix(c.background, c.onSurface, 0.16f))
        }, LinearLayout.LayoutParams(dp(1f), dp(26f)).apply {
            setMargins(dp(8f), 0, dp(4f), 0)
        })

        radio.setOnClickListener {
            val l = FitLayouts.load(this)
            l.choose(layout.id)
            l.save(this)
            radios.forEach { (id, r) -> r.setChecked(id == layout.id) }
        }
        row.addView(radio)
        return row
    }
}
