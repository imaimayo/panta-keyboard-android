package com.panta.keyboard

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 「液体ガラス」 theme engine adapted from Panta-Morphe's Glass.java / GlassThemes.java.
 * Uses the 5 bundled Panta-Morphe wallpapers (citrus, waves, night, petals, dusk) plus custom
 * user photos, and runs the real AGSL refraction + chromatic fringe + specular rim shader on
 * Android 13+ (graceful translucent frosted glass fallback on Android 8–12).
 */
object GlassStore {
    val PICTURES = arrayOf("citrus", "waves", "night", "petals", "dusk")
    val PICTURE_NAMES = arrayOf("柑橘", "青海波", "夜の街", "花", "夕焼け")
    val KINDS = arrayOf("clear", "hybrid", "frosted")
    val KIND_NAMES = arrayOf("クリア", "ハイブリッド", "すりガラス")
    val INKS = arrayOf("auto", "dark", "light")
    val INK_NAMES = arrayOf("自動", "黒", "白")
    val ACCENTS = intArrayOf(
        0xFFFF7A1F.toInt(), // オレンジ
        0xFFF0443E.toInt(), // 赤
        0xFFEE4C93.toInt(), // ピンク
        0xFF9A5CF5.toInt(), // 紫
        0xFF2F7BFF.toInt(), // 青
        0xFF18A8E8.toInt(), // 水色
        0xFF12A594.toInt(), // 青緑
        0xFF3DAA4B.toInt()  // 緑
    )

    private const val KEY_ON = "glass.on"
    private const val KEY_PIC = "glass.picture"
    private const val KEY_OWNS = "glass.owns"
    private const val KEY_KIND = "glass.kind"
    private const val KEY_INK = "glass.ink"
    private const val KEY_ACCENT = "glass.accent"
    private const val KEY_DIM = "glass.dim"
    private const val KEY_BEND = "glass.bend"
    private const val KEY_BLUR = "glass.blur"
    private const val KEY_MILK = "glass.milk"
    private const val KEY_FRINGE = "glass.fringe"
    private const val KEY_LIGHT = "glass.light"
    private const val KEY_GLOW = "glass.glow"

    data class Look(
        val enabled: Boolean,
        val picture: String,
        val kind: Int,
        val inkMode: String,
        val accent: Int,
        val dim: Float,     // 0..0.8
        val bend: Float,    // 0..2
        val blur: Float,    // 0..1
        val milk: Float,    // 0..0.8
        val fringe: Float,  // 0..1
        val light: Float,   // 0..2
        val glow: Float     // 0..2
    )

    private val defaultBend = floatArrayOf(1.0f, 0.7f, 0.45f)
    private val defaultBlur = floatArrayOf(0.06f, 0.30f, 0.70f)
    private val defaultMilk = floatArrayOf(0.06f, 0.24f, 0.42f)
    private val defaultFringe = floatArrayOf(0.25f, 0.12f, 0.0f)

    private var cachedKey = ""
    private var cachedSharp: Bitmap? = null
    private var cachedSoft: Bitmap? = null
    private var cachedInkLight = false
    private var lastW = 0
    private var lastH = 0
    private val thumbCache = mutableMapOf<String, Bitmap>()

    @Volatile
    private var onChanged: (() -> Unit)? = null

    fun registerListener(l: (() -> Unit)?) {
        onChanged = l
    }

    private fun notifyChanged() {
        cachedKey = ""
        onChanged?.invoke()
    }

    fun isEnabled(ctx: Context): Boolean = FitLayouts.prefs(ctx).getBoolean(KEY_ON, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        FitLayouts.prefs(ctx).edit().putBoolean(KEY_ON, on).apply()
        notifyChanged()
    }

    fun currentPicture(ctx: Context): String =
        FitLayouts.prefs(ctx).getString(KEY_PIC, PICTURES[0]) ?: PICTURES[0]

    fun setPicture(ctx: Context, pic: String) {
        FitLayouts.prefs(ctx).edit().putString(KEY_PIC, pic).putBoolean(KEY_ON, true).apply()
        notifyChanged()
    }

    fun setKind(ctx: Context, kind: Int) {
        val k = kind.coerceIn(0, 2)
        FitLayouts.prefs(ctx).edit()
            .putInt(KEY_KIND, k)
            .putInt(KEY_BEND, (defaultBend[k] * 100).roundToInt())
            .putInt(KEY_BLUR, (defaultBlur[k] * 100).roundToInt())
            .putInt(KEY_MILK, (defaultMilk[k] * 100).roundToInt())
            .putInt(KEY_FRINGE, (defaultFringe[k] * 100).roundToInt())
            .apply()
        notifyChanged()
    }

    fun setInkMode(ctx: Context, mode: String) {
        FitLayouts.prefs(ctx).edit().putString(KEY_INK, mode).apply()
        notifyChanged()
    }

    fun setAccent(ctx: Context, color: Int) {
        FitLayouts.prefs(ctx).edit().putInt(KEY_ACCENT, color).apply()
        notifyChanged()
    }

    fun setInt(ctx: Context, key: String, value: Int) {
        FitLayouts.prefs(ctx).edit().putInt(key, value).apply()
        notifyChanged()
    }

    fun getInt(ctx: Context, key: String, def: Int): Int = FitLayouts.prefs(ctx).getInt(key, def)

    fun readLook(ctx: Context): Look {
        val p = FitLayouts.prefs(ctx)
        val kind = p.getInt(KEY_KIND, 1).coerceIn(0, 2)
        return Look(
            enabled = p.getBoolean(KEY_ON, false),
            picture = p.getString(KEY_PIC, PICTURES[0]) ?: PICTURES[0],
            kind = kind,
            inkMode = p.getString(KEY_INK, "auto") ?: "auto",
            accent = p.getInt(KEY_ACCENT, ACCENTS[4]),
            dim = p.getInt(KEY_DIM, 10) / 100f,
            bend = p.getInt(KEY_BEND, (defaultBend[kind] * 100).roundToInt()) / 100f,
            blur = p.getInt(KEY_BLUR, (defaultBlur[kind] * 100).roundToInt()) / 100f,
            milk = p.getInt(KEY_MILK, (defaultMilk[kind] * 100).roundToInt()) / 100f,
            fringe = p.getInt(KEY_FRINGE, (defaultFringe[kind] * 100).roundToInt()) / 100f,
            light = p.getInt(KEY_LIGHT, 100) / 100f,
            glow = p.getInt(KEY_GLOW, 100) / 100f
        )
    }

    fun knobDim() = KEY_DIM
    fun knobBend() = KEY_BEND
    fun knobBlur() = KEY_BLUR
    fun knobMilk() = KEY_MILK
    fun knobFringe() = KEY_FRINGE
    fun knobLight() = KEY_LIGHT
    fun knobGlow() = KEY_GLOW

    fun owns(ctx: Context): List<String> {
        val raw = FitLayouts.prefs(ctx).getString(KEY_OWNS, "") ?: ""
        return raw.split(",").filter { it.isNotEmpty() && ownFile(ctx, it).isFile }
    }

    fun allPictures(ctx: Context): List<String> = PICTURES.toList() + owns(ctx)

    fun pictureName(ctx: Context, pic: String): String {
        val idx = PICTURES.indexOf(pic)
        if (idx >= 0) return PICTURE_NAMES[idx]
        val oIdx = owns(ctx).indexOf(pic)
        return "自分の画像 ${if (oIdx >= 0) oIdx + 1 else 1}"
    }

    fun ownFile(ctx: Context, name: String): File = File(ctx.filesDir, "glass_$name.jpg")

    fun addOwnImage(ctx: Context, uri: Uri): String? {
        return try {
            val id = "own_${System.currentTimeMillis()}"
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
            val maxSide = 1280
            val scale = min(1f, maxSide.toFloat() / max(bmp.width, bmp.height))
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(bmp, (bmp.width * scale).roundToInt(), (bmp.height * scale).roundToInt(), true)
            } else bmp
            FileOutputStream(ownFile(ctx, id)).use {
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, it)
            }
            val list = owns(ctx).toMutableList()
            list.add(id)
            FitLayouts.prefs(ctx).edit().putString(KEY_OWNS, list.joinToString(",")).apply()
            setPicture(ctx, id)
            id
        } catch (_: Throwable) {
            null
        }
    }

    fun removeOwn(ctx: Context, id: String) {
        val list = owns(ctx).toMutableList()
        list.remove(id)
        FitLayouts.prefs(ctx).edit().putString(KEY_OWNS, list.joinToString(",")).apply()
        ownFile(ctx, id).delete()
        thumbCache.remove(id)
        if (currentPicture(ctx) == id) setPicture(ctx, PICTURES[0])
    }

    fun loadBitmap(ctx: Context, name: String, maxSide: Int): Bitmap? {
        if (maxSide <= 400) {
            thumbCache[name]?.let { return it }
        }
        val b = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            decodeStream(ctx, name, bounds)
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            decodeStream(ctx, name, opts)
        } catch (_: Throwable) {
            null
        }
        if (b != null && maxSide <= 400) thumbCache[name] = b
        return b
    }

    private fun decodeStream(ctx: Context, name: String, opts: BitmapFactory.Options): Bitmap? {
        return if (name.startsWith("own_")) {
            BitmapFactory.decodeFile(ownFile(ctx, name).path, opts)
        } else {
            ctx.assets.open("glass/$name.webp").use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }

    fun ensurePrepared(ctx: Context, w: Int, h: Int): Pair<Bitmap, Bitmap>? {
        if (w <= 0 || h <= 0) return null
        val look = readLook(ctx)
        val key = "${look.picture}|${look.dim}|${look.blur}|$w|$h"
        val curSharp = cachedSharp
        val curSoft = cachedSoft
        if (key == cachedKey && curSharp != null && curSoft != null) {
            return curSharp to curSoft
        }
        val src = loadBitmap(ctx, look.picture, 1080) ?: return null
        val sharp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(sharp)
        val s = max(w.toFloat() / src.width, h.toFloat() / src.height)
        val m = Matrix().apply {
            setScale(s, s)
            postTranslate((w - src.width * s) / 2f, (h - src.height * s) / 2f)
        }
        c.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        if (look.dim > 0f) {
            c.drawColor(Color.argb((look.dim * 255).roundToInt(), 0, 0, 0))
        }

        // Fast multi-pass downscale/upscale blur scaled by look.blur
        val factor = (2 + (look.blur * 14).roundToInt()).coerceIn(2, 18)
        val sw = max(8, w / factor)
        val sh = max(8, h / factor)
        val tiny = Bitmap.createScaledBitmap(sharp, sw, sh, true)
        val soft = Bitmap.createScaledBitmap(tiny, w, h, true)

        // Compute average luminance for automatic text ink
        var sum = 0.0
        val px = IntArray(sw * sh)
        tiny.getPixels(px, 0, sw, 0, 0, sw, sh)
        for (p in px) {
            sum += 0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)
        }
        val avg = sum / max(1, px.size)
        cachedInkLight = avg < 145.0

        cachedSharp = sharp
        cachedSoft = soft
        cachedKey = key
        lastW = w
        lastH = h
        return sharp to soft
    }

    fun isLightInk(ctx: Context): Boolean {
        val look = readLook(ctx)
        return when (look.inkMode) {
            "light" -> true
            "dark" -> false
            else -> cachedInkLight
        }
    }

    fun inkColor(ctx: Context): Int = if (isLightInk(ctx)) 0xFFFFFFFF.toInt() else 0xFF14130F.toInt()

    // Android 13+ AGSL refraction shader adapted from Panta-Morphe's Glass.java
    private const val GLASS_AGSL = """
        uniform shader pic;
        uniform float2 boxMin, boxMax;
        uniform float px, bezel, bend, fringe, shine, glow;
        uniform float4 milk, touch;
        half4 main(float2 p) {
          float2 h = (boxMax - boxMin) * .5;
          float2 q = p - (boxMin + boxMax) * .5;
          float r = min(bezel * 1.15, min(h.x, h.y));
          float2 s = float2(q.x < 0. ? -1. : 1., q.y < 0. ? -1. : 1.);
          float2 w = abs(q) - h + r;
          float d = min(max(w.x, w.y), 0.) + length(max(w, 0.)) - r;
          float t = clamp(1. + d / max(bezel, 1.), 0., 1.);
          float2 v = max(abs(q) - h + min(max(r, bezel), min(h.x, h.y)), 0.);
          float2 n = v * s / max(length(v), .001);
          float2 at = p - q * .045;
          float2 go = n * bend * (1. - sqrt(max(0., 1. - t * t * .985)));
          half3 c;
          c.g = pic.eval(at - go).g;
          c.r = pic.eval(at - go * (1. + fringe)).r;
          c.b = pic.eval(at - go * (1. - fringe)).b;
          half l = dot(c, half3(.299, .587, .114));
          c = clamp(mix(half3(l), c, 1.12), 0., 1.);
          c = mix(c, milk.rgb, milk.a);
          float lit = dot(n, float2(-.51, -.86));
          float line = smoothstep(-2.2 * px, -.4 * px, d);
          float rim = lit > 0. ? .20 + .60 * lit * lit : .10 + .32 * lit * lit;
          c += shine * line * rim + shine * .10 * t * t * t * lit;
          float near = touch.z * exp(-dot(p - touch.xy, p - touch.xy) / max(touch.w * touch.w, 1.));
          c += near * (glow + (.88 - glow) * t * t * t) * 0.55;
          return half4(clamp(c, 0., 1.), 1.);
        }
    """

    private var shaderHelper: Any? = null

    fun drawGlassKey(
        ctx: Context,
        canvas: Canvas,
        path: Path,
        bounds: RectF,
        soft: Bitmap,
        look: Look,
        pressed: Boolean,
        touchX: Float,
        touchY: Float,
        dp: Float
    ) {
        val lightInk = isLightInk(ctx)
        val milkColor = if (lightInk) 0xFF141821.toInt() else 0xFFFFFFFF.toInt()
        val milkAlpha = (look.milk + if (pressed) 0.16f else 0f).coerceIn(0f, 0.85f)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated) {
            drawWithAgsl(canvas, path, bounds, soft, look, milkColor, milkAlpha, pressed, touchX, touchY, dp)
            return
        }

        // Android 8–12 fallback: clipped blurred wallpaper + translucent milk fill + rim highlight
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawBitmap(soft, 0f, 0f, p)
        p.color = Color.argb((milkAlpha * 255).roundToInt(), Color.red(milkColor), Color.green(milkColor), Color.blue(milkColor))
        canvas.drawPath(path, p)
        if (pressed) {
            p.color = Color.argb((look.glow.coerceIn(0f, 1.5f) * 90).roundToInt(), 255, 255, 255)
            canvas.drawCircle(touchX, touchY, max(bounds.width(), bounds.height()) * 0.65f, p)
        }
        canvas.restore()

        p.style = Paint.Style.STROKE
        p.strokeWidth = max(1f, dp * 1.1f)
        p.color = Color.argb((look.light.coerceIn(0f, 1.5f) * 145).roundToInt(), 255, 255, 255)
        canvas.drawPath(path, p)
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawWithAgsl(
        canvas: Canvas,
        path: Path,
        bounds: RectF,
        soft: Bitmap,
        look: Look,
        milkColor: Int,
        milkAlpha: Float,
        pressed: Boolean,
        touchX: Float,
        touchY: Float,
        dp: Float
    ) {
        val shader = (shaderHelper as? RuntimeShader) ?: RuntimeShader(GLASS_AGSL).also { shaderHelper = it }
        val picShader = BitmapShader(soft, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
        picShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        shader.setInputShader("pic", picShader)
        shader.setFloatUniform("boxMin", bounds.left, bounds.top)
        shader.setFloatUniform("boxMax", bounds.right, bounds.bottom)
        shader.setFloatUniform("px", dp)
        shader.setFloatUniform("bezel", max(dp * 10f, min(bounds.width(), bounds.height()) * 0.34f))
        shader.setFloatUniform("bend", dp * 10f * look.bend)
        shader.setFloatUniform("fringe", look.fringe * 0.35f)
        shader.setFloatUniform("shine", 0.72f * look.light)
        shader.setFloatUniform("glow", 0.55f * look.glow)
        shader.setFloatUniform(
            "milk",
            Color.red(milkColor) / 255f,
            Color.green(milkColor) / 255f,
            Color.blue(milkColor) / 255f,
            milkAlpha
        )
        shader.setFloatUniform(
            "touch",
            touchX,
            touchY,
            if (pressed) 1f else 0f,
            max(bounds.width(), bounds.height()) * 0.6f
        )

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = shader
        canvas.drawPath(path, paint)
    }
}
