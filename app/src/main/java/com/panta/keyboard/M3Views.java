package com.panta.keyboard;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shared Material 3 Expressive components faithfully styled after Panta-Morphe's
 * SettingsActivity / FitActivity / GlassActivity.
 */
final class M3Views {
    private M3Views() {}

    static int dp(Context ctx, float v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()
        ));
    }

    static TextView text(Context ctx, String s, float sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    static View roundIcon(Context ctx, Palette c, int lucideIcon, String desc, View.OnClickListener tap) {
        FrameLayout f = new FrameLayout(ctx);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(c.surfaceHighest);
        f.setBackground(new RippleDrawable(ColorStateList.valueOf(c.pressed), g, null));
        ImageView i = new ImageView(ctx);
        i.setImageDrawable(new LucideIcon(lucideIcon, c.onSurface));
        int sz = dp(ctx, 22);
        f.addView(i, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));
        f.setContentDescription(desc);
        f.setOnClickListener(tap);
        return f;
    }

    @SuppressLint("ClickableViewAccessibility")
    static TextView pillButton(Context ctx, Palette c, String label, boolean filled, Runnable tap) {
        TextView t = text(ctx, label, 15.5f, filled ? c.onPrimary : c.onSurface);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(ctx, 20), 0, dp(ctx, 20), 0);
        GradientDrawable g = new GradientDrawable();
        g.setColor(filled ? c.primary : c.surfaceHighest);
        g.setCornerRadius(dp(ctx, 28));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(filled ? 0x33FFFFFF : c.pressed), g, null));
        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) morphCorner(ctx, g, 12);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) morphCorner(ctx, g, 28);
            return false;
        });
        t.setOnClickListener(v -> tap.run());
        return t;
    }

    static void morphCorner(Context ctx, GradientDrawable g, float toDp) {
        ValueAnimator a = ValueAnimator.ofFloat(g.getCornerRadius(), dp(ctx, toDp));
        a.setDuration(180);
        a.addUpdateListener(v -> g.setCornerRadius((float) v.getAnimatedValue()));
        a.start();
    }

    /** M3 grouped row background: 20dp outer corners, 4dp inner corners. */
    static GradientDrawable groupBg(Context ctx, Palette c, boolean first, boolean last) {
        float big = dp(ctx, 20);
        float small = dp(ctx, 4);
        GradientDrawable g = new GradientDrawable();
        g.setColor(c.surface);
        float top = first ? big : small;
        float bot = last ? big : small;
        g.setCornerRadii(new float[] {top, top, top, top, bot, bot, bot, bot});
        return g;
    }

    static TextView sectionHeader(Context ctx, Palette c, String title) {
        TextView h = text(ctx, title, 14f, c.primary);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        h.setPadding(dp(ctx, 28), dp(ctx, 22), dp(ctx, 24), dp(ctx, 8));
        return h;
    }

    @SuppressLint("ClickableViewAccessibility")
    static LinearLayout groupRow(Context ctx, Palette c, String title, String summary,
                                 boolean first, boolean last, View trailing, Runnable onTap) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 64));
        row.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        GradientDrawable bg = groupBg(ctx, c, first, last);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(c.pressed), bg, null));
        if (onTap != null) {
            row.setOnClickListener(v -> onTap.run());
            row.setOnTouchListener((v, e) -> {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) morphRow(ctx, bg, true, first, last);
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) morphRow(ctx, bg, false, first, last);
                return false;
            });
        }

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = text(ctx, title, 16f, c.onSurface);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(tvTitle);

        TextView tvSum = text(ctx, summary != null ? summary : "", 13.5f, c.onSurfaceVariant);
        tvSum.setPadding(0, dp(ctx, 2), 0, 0);
        if (summary == null || summary.isEmpty()) tvSum.setVisibility(View.GONE);
        texts.addView(tvSum);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) {
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            tp.setMarginStart(dp(ctx, 12));
            row.addView(trailing, tp);
        }
        row.setTag(tvSum);
        return row;
    }

    private static void morphRow(Context ctx, GradientDrawable bg, boolean pressed, boolean first, boolean last) {
        float big = dp(ctx, 20);
        float small = dp(ctx, pressed ? 14 : 4);
        float top = first ? big : small;
        float bot = last ? big : small;
        bg.setCornerRadii(new float[] {top, top, top, top, bot, bot, bot, bot});
    }

    static LinearLayout.LayoutParams rowParams(Context ctx, boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.setMargins(dp(ctx, 16), first ? 0 : dp(ctx, 2), dp(ctx, 16), 0);
        return lp;
    }

    /** Custom Material 3 switch matching Panta-Morphe's SettingsActivity. */
    static final class M3Switch extends View {
        private final Palette c;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private boolean checked;
        private float frac;
        private ValueAnimator anim;
        private OnChange listener;

        interface OnChange { void onChange(boolean checked); }

        M3Switch(Context ctx, Palette palette, boolean initial) {
            super(ctx);
            c = palette;
            checked = initial;
            frac = initial ? 1f : 0f;
            setClickable(false);
        }

        void setOnChange(OnChange l) {
            listener = l;
        }

        boolean isChecked() {
            return checked;
        }

        void setChecked(boolean value, boolean notify) {
            if (checked == value) return;
            checked = value;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(frac, value ? 1f : 0f);
            anim.setDuration(220);
            anim.addUpdateListener(v -> {
                frac = (float) v.getAnimatedValue();
                invalidate();
            });
            anim.start();
            if (notify && listener != null) listener.onChange(checked);
        }

        void toggle() {
            setChecked(!checked, true);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(dp(getContext(), 52), dp(getContext(), 32));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float r = h / 2f;
            track.set(0, 0, w, h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Palette.mix(c.surfaceHighest, c.primary, frac));
            canvas.drawRoundRect(track, r, r, p);
            if (frac < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(getContext(), 2));
                p.setColor(Palette.mix(c.outline, Color.TRANSPARENT, frac));
                float inset = dp(getContext(), 1);
                track.inset(inset, inset);
                canvas.drawRoundRect(track, r, r, p);
            }
            float thumbR = dp(getContext(), 8 + 4 * frac);
            float cx = dp(getContext(), 16 + 20 * frac);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Palette.mix(c.outline, c.onPrimary, frac));
            canvas.drawCircle(cx, r, thumbR, p);
        }
    }

    /** Custom M3 Radio button used in FitSettingsActivity two-part rows. */
    static final class M3Radio extends View {
        private final Palette c;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean checked;

        M3Radio(Context ctx, Palette palette, boolean initial) {
            super(ctx);
            c = palette;
            checked = initial;
        }

        void setChecked(boolean v) {
            if (checked == v) return;
            checked = v;
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int s = dp(getContext(), 44);
            setMeasuredDimension(s, s);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = dp(getContext(), 10);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(getContext(), 2));
            p.setColor(checked ? c.primary : c.outline);
            canvas.drawCircle(cx, cy, r, p);
            if (checked) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(c.primary);
                canvas.drawCircle(cx, cy, dp(getContext(), 5.5f), p);
            }
        }
    }

    /** M3 Expressive thick-track slider with vertical bar handle (from FitActivity). */
    static final class Slider extends View {
        interface OnSlide {
            void onChange(float value);
            void onDone(float value);
        }

        private final Palette c;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String name, unit;
        private final float lo, hi;
        private float v;
        private boolean on = true, dragging;
        private OnSlide listener;

        Slider(Context ctx, Palette palette, String name, float lo, float hi, String unit) {
            super(ctx);
            this.c = palette;
            this.name = name;
            this.lo = lo;
            this.hi = hi;
            this.unit = unit;
        }

        void set(float value, boolean enabled, OnSlide l) {
            if (!dragging) this.v = FitShape.clamp(value, lo, hi);
            this.on = enabled;
            this.listener = l;
            setAlpha(enabled ? 1f : 0.4f);
            invalidate();
        }

        private float left() {
            return dp(getContext(), 84);
        }

        private float right() {
            return getWidth() - dp(getContext(), 56);
        }

        @Override
        protected void onDraw(Canvas g) {
            float cy = getHeight() / 2f;
            float l = left(), r = right();
            if (r <= l) return;
            float x = l + (r - l) * (v - lo) / (hi - lo);
            float h = dp(getContext(), 8), gap = dp(getContext(), 6);
            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13.5f, getResources().getDisplayMetrics()));
            p.setColor(c.onSurface);
            float base = cy - (p.ascent() + p.descent()) / 2f;
            p.setTextAlign(Paint.Align.LEFT);
            g.drawText(name, dp(getContext(), 6), base, p);
            p.setTextAlign(Paint.Align.RIGHT);
            g.drawText(Math.round(v) + unit, getWidth() - dp(getContext(), 4), base, p);
            p.setColor(c.primary);
            if (x - gap > l) g.drawRoundRect(l, cy - h, x - gap, cy + h, h, h, p);
            p.setColor(c.surfaceHighest);
            if (x + gap < r) g.drawRoundRect(x + gap, cy - h, r, cy + h, h, h, p);
            p.setColor(c.primary);
            float half = dp(getContext(), dragging ? 1f : 2f);
            g.drawRoundRect(x - half, cy - dp(getContext(), 20), x + half, cy + dp(getContext(), 20), half, half, p);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!on || listener == null) return false;
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            float l = left(), r = right();
            if (r > l) {
                v = Math.round(FitShape.clamp(lo + (e.getX() - l) / (r - l) * (hi - lo), lo, hi));
                listener.onChange(v);
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                listener.onDone(v);
            }
            invalidate();
            return true;
        }
    }
}
