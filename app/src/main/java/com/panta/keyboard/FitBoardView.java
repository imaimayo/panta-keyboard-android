package com.panta.keyboard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.HashMap;
import java.util.Map;

/**
 * Standalone 12-key board renderer & touch router faithfully ported from Panta-Morphe's
 * FitKeyboard.java. Draws Voronoi-grown tilted organic key cells (FitShape), supports
 * Liquid Glass refraction per cell, live 59/12-step measuring, collision-avoiding drag
 * adjusting with smooth glide, spring layout morphing, grow-out animation, flick wedge
 * triangles, and learned per-key flick direction decoding (FitShape.pick).
 */
final class FitBoardView extends View {
    interface KeyListener {
        void onKanaText(String ch);
        void onEnglishFlickText(String ch);
        void onSpecialKey(int keyIndex);
        void onFlickPreview(boolean show, float screenX, float screenY, int keyIndex, int activeDir);
        void onBackspaceTick();
        void onBackspaceEnd();
    }

    private static final float FLICK_UNITS = 13f;
    private static final String[] OTHERS = {"元に戻す", "◀", "記号", "あa1", "削除", "▶", "変換", "改行"};
    private static final float[] ROUND = new float[FitShape.KEYS];
    static {
        for (int i = 0; i < FitShape.KEYS; i++) ROUND[i] = (i == 15 || i == 19) ? 13f : 4.2f;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wedge = new Path();
    private final Path scratch = new Path();
    private final Path pxPath = new Path();
    private final android.graphics.Matrix pxMatrix = new android.graphics.Matrix();
    private final Typeface keyTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF area = new RectF();
    private final RectF[] flat = new RectF[FitShape.KEYS];
    private final RectF scratchRect = new RectF();
    private final int[] loc = new int[2];

    private KeyListener keyListener;
    private Palette palette;
    private boolean fitOn;
    private boolean englishMode;
    private boolean learningAllowed = true;
    private int shiftLevel; // 0 = off, 1 = once, 2 = caps
    private float unit = 1f;
    private float height = FitShape.H;
    private float ownHeight = 0f;

    private FitShape.Key[] shape;
    private FitShape.Key[] shown;
    private FitShape.Key[] from;
    private FitShape.Outline[] outlines;
    private Path[] paths;
    private long animSince;
    private float grow = 999f;
    private boolean growing;
    private boolean chasing;
    private long chasedAt;

    private final Map<Integer, Finger> held = new HashMap<>();
    private final float[] pressScale = new float[FitShape.KEYS];
    private int lastTouchKey = -1;
    private float lastTouchX, lastTouchY;
    private boolean deleting;
    private final Runnable deleteRepeat = new Runnable() {
        @Override
        public void run() {
            if (!deleting || keyListener == null) return;
            keyListener.onBackspaceTick();
            main.postDelayed(this, 65);
        }
    };

    private static final class Finger {
        int key = -1;
        float x, y;
        int dir = -1;
        boolean mine;
    }

    FitBoardView(Context ctx) {
        super(ctx);
        palette = new Palette(ctx);
        for (int i = 0; i < FitShape.KEYS; i++) {
            flat[i] = new RectF();
            pressScale[i] = 1f;
        }
        textPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTextAlign(Paint.Align.CENTER);
        setWillNotDraw(false);
        reload(false);
    }

    void setKeyListener(KeyListener l) {
        keyListener = l;
    }

    void setPalette(Palette p) {
        palette = p;
        invalidate();
    }

    void setEnglishMode(boolean english, int shift) {
        if (englishMode == english && shiftLevel == shift) return;
        englishMode = english;
        shiftLevel = shift;
        invalidate();
    }

    void setLearningAllowed(boolean allowed) {
        learningAllowed = allowed;
    }

    float shapeHeight() {
        return height;
    }

    FitShape.Key[] currentShape() {
        return shape;
    }

    RectF standardRect(int i) {
        RectF r = flat[i];
        return new RectF(
            (r.left - area.left) / unit,
            (r.top - area.top) / unit,
            (r.right - area.left) / unit,
            (r.bottom - area.top) / unit
        );
    }

    private float dp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private boolean isShapedMode() {
        return fitOn || FitBridge.isTrial() || FitBridge.host() != null;
    }

    void reload(boolean animate) {
        Context ctx = getContext();
        fitOn = FitLayouts.on(ctx);
        ownHeight = 0f;
        if (getWidth() > 0 && getHeight() > 0) {
            updateMetrics(getWidth(), getHeight());
            reshape(animate);
        }
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getWidth() > 0 && getHeight() > 0) {
            updateMetrics(getWidth(), getHeight());
            reshape(false);
        }
        FitBridge.attachBoard(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        stopDeleteRepeat();
        FitBridge.detachBoard(this);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        updateMetrics(w, h);
        reshape(false);
        if (FitBridge.host() != null) {
            FitBridge.host().ready(true);
        }
    }

    private void updateMetrics(int w, int h) {
        float padX = dp(4f);
        float padTop = dp(4f);
        float padBot = dp(6f);
        area.set(padX, padTop, w - padX, h - padBot);
        unit = area.width() / FitShape.W;
        height = area.height() / Math.max(0.01f, unit);

        float gap = dp(4.5f);
        float cellH = (area.height() - gap * 3f) / 4f;
        // Gboard 12-key proportions: outer cols 0.9x, center 3 cols 1.2x
        float uCol = (area.width() - gap * 4f) / 5.4f;
        float[] colX = new float[5];
        float[] colW = new float[5];
        float x = area.left;
        for (int c = 0; c < 5; c++) {
            float cw = (c == 0 || c == 4) ? uCol * 0.9f : uCol * 1.2f;
            colX[c] = x;
            colW[c] = cw;
            x += cw + gap;
        }
        for (int c = 0; c < 5; c++) {
            for (int r = 0; r < 4; r++) {
                int idx = c == 0 ? 12 + r : c == 4 ? 16 + r : r * 3 + (c - 1);
                float top = area.top + r * (cellH + gap);
                flat[idx].set(colX[c], top, colX[c] + colW[c], top + cellH);
            }
        }
    }

    private void reshape(boolean animate) {
        if (height <= 0 || unit <= 0) return;
        if (ownHeight > 0 && shape != null) {
            if (Math.abs(ownHeight - height) > 0.5f) {
                shape = shown = FitShape.stretch(shape, ownHeight, height);
            }
            ownHeight = height;
            cut();
            return;
        }
        FitShape.Key[] to;
        if (isShapedMode()) {
            FitLayouts.Layout l = FitLayouts.load(getContext()).current();
            to = FitShape.stretch(l.keys, l.h, height);
        } else {
            to = standardKeys();
        }
        if (learningAllowed && FitBridge.host() == null) {
            Context ctx = getContext();
            for (int i = 0; i < Math.min(FitShape.KANA, to.length); i++) {
                to[i].x += HabitLearner.INSTANCE.tapOffsetX(ctx, i);
                to[i].y += HabitLearner.INSTANCE.tapOffsetY(ctx, i);
                for (int d = 0; d < 4; d++) {
                    float da = HabitLearner.INSTANCE.flickOffsetDeg(ctx, i, d);
                    if (da != 0f) {
                        float base = Float.isNaN(to[i].a[d]) ? FitShape.BASE[d] + to[i].t : to[i].a[d];
                        to[i].a[d] = FitShape.norm(base + da);
                    }
                }
            }
        }
        if (same(to, shape) && outlines != null && paths != null) {
            cut();
            return;
        }
        from = animate && shown != null ? copyKeys(shown) : null;
        animSince = SystemClock.uptimeMillis();
        chasing = false;
        growing = false;
        grow = 999f;
        shape = to;
        if (from == null) shown = copyKeys(to);
        cut();
        invalidate();
    }

    private FitShape.Key[] standardKeys() {
        FitShape.Key[] k = new FitShape.Key[FitShape.KEYS];
        for (int i = 0; i < FitShape.KEYS; i++) {
            RectF r = standardRect(i);
            FitShape.Key q = new FitShape.Key();
            q.x = r.centerX();
            q.y = r.centerY();
            q.w = Math.max(18f, r.width() - 6f);
            q.h = Math.max(14f, r.height() - 6f);
            q.t = 0f;
            FitShape.straight(q);
            k[i] = q;
        }
        return k;
    }

    private static FitShape.Key[] copyKeys(FitShape.Key[] src) {
        FitShape.Key[] out = new FitShape.Key[src.length];
        for (int i = 0; i < src.length; i++) out[i] = src[i].copy();
        return out;
    }

    private static boolean same(FitShape.Key[] a, FitShape.Key[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i].x != b[i].x || a[i].y != b[i].y || a[i].t != b[i].t
                || a[i].w != b[i].w || a[i].h != b[i].h) return false;
            for (int d = 0; d < 4; d++) {
                if (Float.compare(a[i].a[d], b[i].a[d]) != 0) return false;
            }
        }
        return true;
    }

    void showShape(FitShape.Key[] k) {
        ownHeight = height;
        shape = copyKeys(k);
        shown = copyKeys(k);
        from = null;
        growing = false;
        chasing = false;
        grow = 999f;
        cut();
        invalidate();
    }

    void chaseShape(FitShape.Key[] k, int heldIdx) {
        if (shown == null || shown.length != k.length) {
            showShape(k);
            return;
        }
        FitShape.Key[] now = new FitShape.Key[k.length];
        for (int i = 0; i < k.length; i++) {
            boolean there = i == heldIdx && Math.hypot(k[i].x - shown[i].x, k[i].y - shown[i].y) < 20;
            now[i] = there ? k[i].copy() : shown[i].copy();
        }
        ownHeight = height;
        shape = copyKeys(k);
        shown = now;
        from = null;
        growing = false;
        grow = 999f;
        if (!chasing) chasedAt = SystemClock.uptimeMillis();
        chasing = true;
        cut();
        invalidate();
    }

    void startGrow() {
        growing = true;
        animSince = SystemClock.uptimeMillis();
        from = null;
        chasing = false;
        ownHeight = 0f;
        FitLayouts.Layout l = FitLayouts.load(getContext()).current();
        shape = FitShape.stretch(l.keys, l.h, height);
        shown = copyKeys(shape);
        cut();
        invalidate();
    }

    private void cut() {
        if (shown == null || height <= 0) return;
        outlines = FitShape.outlines(shown, height, ROUND, grow);
        paths = new Path[outlines.length];
        for (int i = 0; i < paths.length; i++) paths[i] = buildSmoothPath(outlines[i]);
    }

    private static Path buildSmoothPath(FitShape.Outline o) {
        Path p = new Path();
        int n = o.p.length / 2;
        for (int i = 0; i < n; i++) {
            int k = (i + 1) % n;
            float x = o.p[2 * i], y = o.p[2 * i + 1];
            float mx = (x + o.p[2 * k]) / 2f, my = (y + o.p[2 * k + 1]) / 2f;
            if (i == 0) p.moveTo((o.p[2 * n - 2] + x) / 2f, (o.p[2 * n - 1] + y) / 2f);
            p.quadTo(x, y, mx, my);
        }
        p.close();
        return p;
    }

    private boolean stepAnim() {
        if (chasing) {
            long t = SystemClock.uptimeMillis();
            float f = 1f - (float) Math.exp(-(t - chasedAt) / 55.0);
            chasedAt = t;
            float most = 0f;
            for (int i = 0; i < shown.length; i++) {
                FitShape.Key a = shown[i], b = shape[i];
                a.x += (b.x - a.x) * f;
                a.y += (b.y - a.y) * f;
                a.t += (b.t - a.t) * f;
                a.w += (b.w - a.w) * f;
                a.h += (b.h - a.h) * f;
                most = Math.max(most, Math.max(Math.abs(b.x - a.x), Math.abs(b.y - a.y)));
                most = Math.max(most, Math.max(Math.abs(b.t - a.t), Math.abs(b.w - a.w)));
            }
            if (most < 0.3f) {
                chasing = false;
                shown = copyKeys(shape);
            }
            cut();
            return true;
        }
        if (from == null && !growing) return false;
        float t = (SystemClock.uptimeMillis() - animSince) / (growing ? 1300f : 480f);
        if (growing) {
            float g = FitShape.clamp((t - 0.25f) / 0.75f, 0f, 1f);
            grow = t >= 1f ? 999f : g * g * (3f - 2f * g) * 110f;
            growing = t < 1f;
            cut();
            return true;
        }
        if (t >= 1f) {
            from = null;
            shown = copyKeys(shape);
        } else {
            float e = Spring.spring(t);
            FitShape.Key[] k = new FitShape.Key[shape.length];
            for (int i = 0; i < k.length; i++) {
                k[i] = shape[i].copy();
                k[i].x += (from[i].x - k[i].x) * (1f - e);
                k[i].y += (from[i].y - k[i].y) * (1f - e);
                k[i].t += (from[i].t - k[i].t) * (1f - e);
                k[i].w += (from[i].w - k[i].w) * (1f - e);
                k[i].h += (from[i].h - k[i].h) * (1f - e);
            }
            shown = k;
        }
        cut();
        return true;
    }

    int kanaKeyColor() {
        if (GlassStore.INSTANCE.isEnabled(getContext())) {
            return GlassStore.INSTANCE.isLightInk(getContext()) ? 0x661C2029 : 0x80FFFFFF;
        }
        return palette.surface;
    }

    private int keyFillColor(int idx, boolean pressed) {
        boolean isAccent = (idx == 19);
        boolean isCapsKey = englishMode && FitBridge.host() == null && idx == FitShape.SMALL && shiftLevel > 0;
        boolean isFn = idx >= FitShape.KANA;
        if (isAccent || (isCapsKey && shiftLevel == 2)) {
            int base = GlassStore.INSTANCE.isEnabled(getContext())
                ? GlassStore.INSTANCE.readLook(getContext()).getAccent()
                : palette.primaryContainer;
            if (isCapsKey && !GlassStore.INSTANCE.isEnabled(getContext())) base = palette.primary;
            return pressed ? Palette.mix(base, palette.onSurface, 0.14f) : base;
        }
        if (isCapsKey) {
            return pressed ? Palette.mix(palette.primaryContainer, palette.primary, 0.2f) : palette.primaryContainer;
        }
        int base = isFn ? palette.surfaceHighest : palette.surface;
        return pressed ? Palette.mix(base, palette.primary, 0.18f) : base;
    }

    private int keyLabelColor(int idx) {
        boolean isCapsKey = englishMode && FitBridge.host() == null && idx == FitShape.SMALL && shiftLevel > 0;
        if (GlassStore.INSTANCE.isEnabled(getContext())) {
            if (idx == 19 || (isCapsKey && shiftLevel == 2)) return 0xFFFFFFFF;
            return GlassStore.INSTANCE.inkColor(getContext());
        }
        if (idx == 19) return palette.onPrimaryContainer;
        if (isCapsKey) return shiftLevel == 2 ? palette.onPrimary : palette.onPrimaryContainer;
        return palette.onSurface;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (shown == null || outlines == null || paths == null) {
            if (getWidth() > 0 && getHeight() > 0) {
                updateMetrics(getWidth(), getHeight());
                reshape(false);
            }
            if (shown == null || outlines == null) return;
        }

        FitBridge.Host h = FitBridge.host();
        if (h != null) {
            canvas.save();
            canvas.translate(area.left, area.top);
            canvas.scale(unit, unit);
            boolean blankMeasure = h.draw(canvas, this, height);
            canvas.restore();
            if (blankMeasure) return;
        }

        boolean more = stepAnim();

        GlassStore.Look glassLook = GlassStore.INSTANCE.readLook(getContext());
        boolean useGlass = glassLook.getEnabled() && h == null;
        PairBitmap glassPics = null;
        if (useGlass) {
            kotlin.Pair<Bitmap, Bitmap> prepared = GlassStore.INSTANCE.ensurePrepared(getContext(), getWidth(), getHeight());
            if (prepared != null) {
                glassPics = new PairBitmap(prepared.getFirst(), prepared.getSecond());
            } else {
                useGlass = false;
            }
        }

        // Background is drawn by parent in Glass mode if present, or solid here
        int accent = useGlass ? glassLook.getAccent() : palette.primary;

        for (int i = 0; i < FitShape.KEYS; i++) {
            boolean pressed = isKeyPressed(i);
            float targetScale = pressed ? 0.94f : 1f;
            pressScale[i] += (targetScale - pressScale[i]) * 0.45f;
            if (Math.abs(targetScale - pressScale[i]) > 0.004f) more = true;
            else pressScale[i] = targetScale;

            FitShape.Outline o = outlines[i];
            float cxPx = area.left + o.mx * unit;
            float cyPx = area.top + o.my * unit;

            canvas.save();
            if (pressScale[i] != 1f) {
                canvas.scale(pressScale[i], pressScale[i], cxPx, cyPx);
            }

            // Reuse cached path & matrix for pixel-space drawing / glass shader
            pxPath.set(paths[i]);
            pxMatrix.setScale(unit, unit);
            pxMatrix.postTranslate(area.left, area.top);
            pxPath.transform(pxMatrix);

            if (useGlass && glassPics != null) {
                scratchRect.set(
                    area.left + o.left * unit,
                    area.top + o.top * unit,
                    area.left + o.right * unit,
                    area.top + o.bottom * unit
                );
                if (i == 19) {
                    fill.setStyle(Paint.Style.FILL);
                    int acc = glassLook.getAccent();
                    fill.setColor(pressed ? Palette.mix(acc, Color.WHITE, 0.2f) : Color.argb(225, Color.red(acc), Color.green(acc), Color.blue(acc)));
                    canvas.drawPath(pxPath, fill);
                } else {
                    GlassStore.INSTANCE.drawGlassKey(
                        getContext(),
                        canvas,
                        pxPath,
                        scratchRect,
                        glassPics.soft,
                        glassLook,
                        pressed,
                        lastTouchKey == i ? lastTouchX : cxPx,
                        lastTouchKey == i ? lastTouchY : cyPx,
                        dp(1f)
                    );
                }
            } else {
                // Standard Material 3 / Gboard style key fill + subtle bottom lip shadow
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(palette.dark ? 0x33000000 : 0x1A000000);
                canvas.save();
                canvas.translate(0, dp(1f));
                canvas.drawPath(pxPath, fill);
                canvas.restore();

                fill.setColor(keyFillColor(i, pressed));
                canvas.drawPath(pxPath, fill);
            }

            // Flick direction wedge triangle clipped to exact Voronoi key outline
            int dir = dirOf(i);
            if (dir >= 0 && pressed && i < FitShape.KANA && h == null) {
                canvas.save();
                canvas.translate(area.left, area.top);
                canvas.scale(unit, unit);
                drawFlickWedge(canvas, i, dir, accent);
                canvas.restore();
            }

            // Key label (center, rotated to key tilt)
            if (grow > 8f) {
                float fade = grow > 900f ? 1f : FitShape.clamp((grow - 8f) / 22f, 0f, 1f);
                drawKeyLabel(canvas, i, cxPx, cyPx, Math.round(fade * 255), useGlass);
            }

            canvas.restore();
        }

        if (h != null) {
            canvas.save();
            canvas.translate(area.left, area.top);
            canvas.scale(unit, unit);
            h.over(canvas, outlines, paths);
            canvas.restore();
        }

        if (more) postInvalidateOnAnimation();
    }

    private void drawFlickWedge(Canvas c, int i, int dir, int accent) {
        FitShape.Outline o = outlines[i];
        FitShape.Key k = shape[i];
        double a = FitShape.rad(Float.isNaN(k.a[dir]) ? FitShape.BASE[dir] + k.t : k.a[dir]);
        float far = 95f, side = 82f;
        double nx = Math.cos(a), ny = Math.sin(a);
        wedge.reset();
        wedge.moveTo(o.mx, o.my);
        wedge.lineTo((float) (o.mx + nx * far - ny * side), (float) (o.my + ny * far + nx * side));
        wedge.lineTo((float) (o.mx + nx * far + ny * side), (float) (o.my + ny * far - nx * side));
        wedge.close();
        scratch.reset();
        if (scratch.op(wedge, paths[i], Path.Op.INTERSECT)) {
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(Color.argb(66, Color.red(accent), Color.green(accent), Color.blue(accent)));
            c.drawPath(scratch, fill);
        }
    }

    private void drawKeyLabel(Canvas canvas, int i, float cxPx, float cyPx, int alpha, boolean useGlass) {
        FitShape.Key k = shown[i];
        int color = (keyLabelColor(i) & 0x00FFFFFF) | (alpha << 24);
        int subColor = (Palette.mix(keyLabelColor(i), useGlass ? Color.TRANSPARENT : palette.surface, 0.42f) & 0x00FFFFFF) | ((alpha * 3 / 4) << 24);

        FitShape.Outline o = outlines[i];
        float availW = (o.right - o.left) * unit;
        float availH = (o.bottom - o.top) * unit;
        float scale = Math.min(1f, Math.min(availW / dp(56f), availH / dp(40f)));
        scale = Math.max(0.62f, scale);

        canvas.save();
        canvas.translate(cxPx, cyPx);
        canvas.rotate(k.t);
        canvas.scale(scale, scale);

        if (i == 12) {
            LucideIcon ic = new LucideIcon(LucideIcon.UNDO, color);
            int s = Math.round(dp(20f));
            ic.setBounds(-s / 2, -s / 2, s / 2, s / 2);
            ic.draw(canvas);
        } else if (i == 16) {
            android.graphics.drawable.Drawable ic = getContext().getDrawable(R.drawable.ic_lucide_backspace);
            if (ic != null) {
                ic = ic.mutate();
                ic.setTint(color);
                int s = Math.round(dp(22f));
                ic.setBounds(-s / 2, -s / 2, s / 2, s / 2);
                ic.draw(canvas);
            }
        } else if (i >= FitShape.KANA) {
            boolean useEn = englishMode && FitBridge.host() == null;
            String label = OTHERS[i - FitShape.KANA];
            if (useEn && i == 15) label = "a1あ";
            else if (useEn && i == 18) label = "空白";
            textPaint.setColor(color);
            textPaint.setTypeface(keyTypeface);
            textPaint.setTextSize(dp(label.length() <= 2 ? 15f : 12.5f));
            canvas.drawText(label, 0f, -(textPaint.ascent() + textPaint.descent()) / 2f, textPaint);
        } else {
            boolean useEn = englishMode && FitBridge.host() == null;
            String row = useEn ? FitShape.EN_ROWS[i] : FitShape.ROWS[i];
            boolean upper = useEn && shiftLevel > 0;
            String mainChar;
            if (i == FitShape.SMALL) {
                mainChar = useEn ? (shiftLevel == 2 ? "CAPS" : shiftLevel == 1 ? "A/a" : "a/A") : "゛゜";
            } else {
                String rawFirst = row.substring(0, 1);
                mainChar = upper ? rawFirst.toUpperCase(java.util.Locale.ROOT) : rawFirst;
            }
            textPaint.setColor(color);
            textPaint.setTypeface(keyTypeface);
            textPaint.setTextSize(dp(i == FitShape.SMALL ? (useEn && shiftLevel == 2 ? 12.5f : 15.5f) : 22f));
            boolean showSub = availH > dp(42f) && i != FitShape.SMALL;
            float dy = showSub ? -dp(3f) : 0f;
            canvas.drawText(mainChar, 0f, dy - (textPaint.ascent() + textPaint.descent()) / 2f, textPaint);
            if (showSub) {
                String subRaw = row.substring(1).replace("　", "");
                String sub = upper ? subRaw.toUpperCase(java.util.Locale.ROOT) : subRaw;
                subPaint.setColor(subColor);
                subPaint.setTextSize(dp(useEn ? 10f : 9f));
                canvas.drawText(sub, 0f, dp(15f), subPaint);
            }
        }
        canvas.restore();
    }

    private boolean isKeyPressed(int idx) {
        for (Finger f : held.values()) if (f.key == idx) return true;
        return false;
    }

    private int dirOf(int idx) {
        for (Finger f : held.values()) if (f.key == idx) return f.dir;
        return -1;
    }

    private void stopDeleteRepeat() {
        deleting = false;
        main.removeCallbacks(deleteRepeat);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int a = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int id = ev.getPointerId(idx);
        float px = ev.getX(idx);
        float py = ev.getY(idx);
        float u = (px - area.left) / Math.max(0.01f, unit);
        float v = (py - area.top) / Math.max(0.01f, unit);

        FitBridge.Host h = FitBridge.host();
        if (h != null) {
            if (a == MotionEvent.ACTION_DOWN) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                h.down(u, v);
            } else if (a == MotionEvent.ACTION_MOVE) {
                for (int q = 0; q < ev.getHistorySize(); q++) {
                    float hu = (ev.getHistoricalX(0, q) - area.left) / Math.max(0.01f, unit);
                    float hv = (ev.getHistoricalY(0, q) - area.top) / Math.max(0.01f, unit);
                    h.move(hu, hv);
                }
                h.move(u, v);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                h.up(u, v, a == MotionEvent.ACTION_CANCEL);
            }
            invalidate();
            return true;
        }

        if (shown == null || keyListener == null) return true;

        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
            int hitKey = FitShape.hit(shown, u, v);
            Finger f = new Finger();
            f.key = hitKey;
            f.x = px;
            f.y = py;
            f.dir = -1;
            held.put(id, f);
            lastTouchKey = hitKey;
            lastTouchX = px;
            lastTouchY = py;
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);

            if (hitKey == 16) {
                HabitLearner.INSTANCE.discardPending();
                keyListener.onBackspaceTick();
                deleting = true;
                main.removeCallbacks(deleteRepeat);
                main.postDelayed(deleteRepeat, 380);
            } else if (hitKey < FitShape.KANA) {
                notifyFlickPreview(true, hitKey, -1);
            }
            invalidate();
            return true;
        }

        if (a == MotionEvent.ACTION_MOVE) {
            for (int p = 0; p < ev.getPointerCount(); p++) {
                Finger f = held.get(ev.getPointerId(p));
                if (f == null || f.key < 0 || f.key >= FitShape.KANA) continue;
                float mx = ev.getX(p), my = ev.getY(p);
                lastTouchKey = f.key;
                lastTouchX = mx;
                lastTouchY = my;
                float dx = mx - f.x, dy = my - f.y;
                float len = (float) Math.hypot(dx, dy);
                FitShape.Key target = shape != null ? shape[f.key] : shown[f.key];
                int nd = len < FLICK_UNITS * unit ? -1 : FitShape.pick(target, FitShape.angle(dx, dy));
                if (nd != f.dir) {
                    f.dir = nd;
                    notifyFlickPreview(true, f.key, f.dir);
                    invalidate();
                }
            }
            return true;
        }

        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_CANCEL) {
            Finger f = held.remove(id);
            if (f != null) {
                if (f.key == 16) {
                    stopDeleteRepeat();
                    keyListener.onBackspaceEnd();
                }
                if (a != MotionEvent.ACTION_CANCEL) {
                    if (f.key < FitShape.KANA) {
                        keyListener.onFlickPreview(false, 0f, 0f, f.key, -1);
                        if (learningAllowed && shape != null && f.key >= 0 && f.key < shape.length) {
                            FitShape.Key bk = shape[f.key];
                            float downU = (f.x - area.left) / Math.max(0.01f, unit);
                            float downV = (f.y - area.top) / Math.max(0.01f, unit);
                            float fdx = px - f.x, fdy = py - f.y;
                            float flen = (float) Math.hypot(fdx, fdy);
                            boolean hasAng = f.dir >= 0 && f.dir < 4 && flen >= 16f * unit;
                            float measAng = hasAng ? FitShape.angle(fdx, fdy) : 0f;
                            float baseAng = hasAng
                                ? (Float.isNaN(bk.a[f.dir]) ? FitShape.BASE[f.dir] + bk.t : bk.a[f.dir])
                                : 0f;
                            HabitLearner.INSTANCE.stageTouch(
                                getContext(), learningAllowed, f.key, f.dir,
                                downU - bk.x, downV - bk.y, measAng, baseAng, hasAng
                            );
                        }
                        if (englishMode) {
                            if (f.key == FitShape.SMALL) {
                                if (f.dir == -1) {
                                    keyListener.onSpecialKey(-101); // toggle last char case, or Shift if empty
                                } else if (f.dir == FitShape.UP) {
                                    keyListener.onSpecialKey(-102); // toggle Shift / Caps Lock
                                }
                            } else if (f.dir + 1 < FitShape.EN_ROWS[f.key].length()) {
                                keyListener.onEnglishFlickText(FitShape.enLetter(f.key, f.dir, shiftLevel > 0));
                            } else {
                                keyListener.onEnglishFlickText(FitShape.enLetter(f.key, -1, shiftLevel > 0));
                            }
                        } else {
                            if (f.key == FitShape.SMALL) {
                                if (f.dir == -1) {
                                    keyListener.onSpecialKey(-100); // dakuten/small/handakuten cycle
                                } else if (f.dir == FitShape.LEFT) {
                                    keyListener.onSpecialKey(-103); // dakuten (゛)
                                } else if (f.dir == FitShape.UP) {
                                    keyListener.onSpecialKey(-104); // small kana (小)
                                } else if (f.dir == FitShape.RIGHT) {
                                    keyListener.onSpecialKey(-105); // handakuten (゜)
                                }
                                // Ignore DOWN so key 9 never inserts literal "小", "゛", "゜", or "　"
                            } else if (f.dir + 1 < FitShape.ROWS[f.key].length()) {
                                keyListener.onKanaText(FitShape.letter(f.key, f.dir));
                            } else {
                                keyListener.onKanaText(FitShape.letter(f.key, -1));
                            }
                        }
                    } else if (f.key != 16) {
                        keyListener.onSpecialKey(f.key);
                    }
                } else {
                    HabitLearner.INSTANCE.discardPending();
                    keyListener.onFlickPreview(false, 0f, 0f, -1, -1);
                }
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                held.clear();
                stopDeleteRepeat();
                keyListener.onFlickPreview(false, 0f, 0f, -1, -1);
            }
            invalidate();
            return true;
        }
        return true;
    }

    private void notifyFlickPreview(boolean show, int keyIdx, int dir) {
        if (keyListener == null || outlines == null || keyIdx < 0 || keyIdx >= outlines.length) return;
        getLocationOnScreen(loc);
        FitShape.Outline o = outlines[keyIdx];
        float sx = loc[0] + area.left + o.mx * unit;
        float sy = loc[1] + area.top + o.top * unit;
        keyListener.onFlickPreview(show, sx, sy, keyIdx, dir);
    }

    private static final class PairBitmap {
        final Bitmap sharp, soft;
        PairBitmap(Bitmap s, Bitmap f) { sharp = s; soft = f; }
    }
}
