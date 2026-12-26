package com.panta.keyboard;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Making or adjusting a shape for the 12-key keyboard — ported faithfully from Panta-Morphe's
 * FitActivity.java. The finger taps & flicks right on the live keyboard below (59 steps with flicks,
 * or 12 taps), or drags/tilts/sizes Voronoi-grown keys with live collision avoidance.
 */
public final class FitActivity extends Activity implements FitBridge.Host {
    private static final String ADJUST = "adjust", FLICKS = "flicks";
    private static final int MEASURING = 0, DONE = 1, ADJUSTING = 2;
    private static final String[] OTHERS = {"元に戻す", "◀", "☺記", "あa1", "削除", "▶", "変換", "改行"};

    static Intent measuring(Context ctx, boolean flicks) {
        return new Intent(ctx, FitActivity.class).putExtra(FLICKS, flicks);
    }

    static void adjust(Context ctx, String id) {
        ctx.startActivity(new Intent(ctx, FitActivity.class).putExtra(ADJUST, id));
    }

    private Palette c;
    private int mode;
    private EditText field;
    private TextView title, big, small;
    private Guide guide;
    private Bar bar;
    private M3Views.Slider turn, size;
    private LinearLayout buttons, sliders;
    private View trash, switchImeBtn;
    private boolean ready, resumed;
    private long opened;

    // measuring
    private List<FitShape.Step> steps;
    private final List<FitShape.Touch> done = new ArrayList<>();
    private final List<float[]> path = new ArrayList<>();
    private boolean names = true, lines;
    private String bad;
    private long badAt;
    private String made;

    // adjusting
    private String id;
    private int sel = -1;
    private float grabX, grabY;
    private boolean moved;
    private final List<FitShape.Key[]> undo = new ArrayList<>();
    private float[] sizes;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path();
    private final RectF box = new RectF();
    private final DashPathEffect dashes = new DashPathEffect(new float[] {4.5f, 4f}, 0f);

    private final Runnable late = new Runnable() {
        @Override
        public void run() {
            if (ready || !resumed) return;
            if (mode == MEASURING) step();
            else if (mode == ADJUSTING) chosen();
            field.removeCallbacks(this);
            field.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        setTheme(android.R.style.Theme_DeviceDefault_DayNight);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(state);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        c = new Palette(this);
        id = getIntent().getStringExtra(ADJUST);
        mode = id != null ? ADJUSTING : MEASURING;
        steps = FitShape.steps(getIntent().getBooleanExtra(FLICKS, true));
        lines = FitLayouts.prefs(this).getBoolean(FitLayouts.LINES, true);
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(c.background));
        setContentView(build());
        Edge.toEdge(w, c.dark);
        field.requestFocus();
        show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        opened = SystemClock.uptimeMillis();
        show();
        connect();
        field.postDelayed(this::keyboard, 180);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ready = false;
        sel = -1;
        field.removeCallbacks(late);
        FitBridge.setHost(null, false);
        super.onPause();
    }

    private void connect() {
        if (!resumed) return;
        if (mode == DONE) {
            FitBridge.setHost(null, true);
            return;
        }
        FitBridge.setHost(this, false);
        if (FitBridge.board() != null && FitBridge.board().getWidth() > 0) {
            ready(true);
        }
    }

    private int dp(float v) {
        return M3Views.dp(this, v);
    }

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Rect r = Edge.room(insets, true);
            v.setPadding(dp(16) + r.left, r.top + dp(8), dp(16) + r.right, r.bottom + dp(12));
            return Edge.consumed(insets);
        });
        root.setOnClickListener(v -> keyboard());

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(M3Views.roundIcon(this, c, LucideIcon.ARROW_LEFT, "戻る", v -> finish()),
            new LinearLayout.LayoutParams(dp(48), dp(48)));
        title = M3Views.text(this, "", 22, c.onSurface);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.setMarginStart(dp(12));
        top.addView(title, tl);
        trash = M3Views.roundIcon(this, c, LucideIcon.TRASH, "この形を削除", v -> askDelete());
        top.addView(trash, new LinearLayout.LayoutParams(dp(48), dp(48)));
        root.addView(top);

        bar = new Bar(this);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(8));
        bl.topMargin = dp(14);
        root.addView(bar, bl);

        guide = new Guide(this);
        root.addView(guide, new LinearLayout.LayoutParams(-1, 0, 1f));

        big = M3Views.text(this, "", 23, c.onSurface);
        big.setGravity(Gravity.CENTER);
        root.addView(big, new LinearLayout.LayoutParams(-1, -2));

        small = M3Views.text(this, "", 13.5f, c.onSurfaceVariant);
        small.setGravity(Gravity.CENTER);
        small.setMinLines(2);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = dp(6);
        root.addView(small, sl);

        switchImeBtn = M3Views.pillButton(this, c, "Panta Keyboard を選択", false, () -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        });
        LinearLayout.LayoutParams swl = new LinearLayout.LayoutParams(-2, dp(42));
        swl.gravity = Gravity.CENTER_HORIZONTAL;
        swl.topMargin = dp(10);
        switchImeBtn.setVisibility(View.GONE);
        root.addView(switchImeBtn, swl);

        sliders = new LinearLayout(this);
        sliders.setOrientation(LinearLayout.VERTICAL);
        turn = new M3Views.Slider(this, c, "傾き", -45, 45, "°");
        size = new M3Views.Slider(this, c, "大きさ", 40, 220, "%");
        sliders.addView(turn, new LinearLayout.LayoutParams(-1, dp(56)));
        sliders.addView(size, new LinearLayout.LayoutParams(-1, dp(56)));
        root.addView(sliders);

        field = new EditText(this);
        field.setHint("ここで試し書き");
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        field.setTextColor(c.onSurface);
        field.setHintTextColor(c.onSurfaceVariant);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setImeHintLocales(new LocaleList(Locale.JAPANESE));
        field.setPadding(dp(16), dp(14), dp(16), dp(14));
        field.setMaxLines(4);
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(c.surface);
        boxBg.setCornerRadius(dp(20));
        field.setBackground(boxBg);
        root.addView(field, new LinearLayout.LayoutParams(-1, -2));

        buttons = new LinearLayout(this);
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(-1, dp(54));
        ul.topMargin = dp(12);
        root.addView(buttons, ul);
        return root;
    }

    private void keyboard() {
        field.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
    }

    private void buttons(TextView... b) {
        buttons.removeAllViews();
        for (int i = 0; i < b.length; i++) {
            if (b.length > 2) {
                b[i].setPadding(dp(8), 0, dp(8), 0);
                b[i].setMaxLines(1);
                b[i].setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
            }
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) l.setMarginStart(dp(8));
            buttons.addView(b[i], l);
        }
    }

    private void show() {
        boolean measure = mode == MEASURING, adjust = mode == ADJUSTING;
        guide.setVisibility(View.VISIBLE);
        title.setText(adjust || made != null ? layout().name : measuring());
        trash.setVisibility(adjust && layout().mine ? View.VISIBLE : View.GONE);
        bar.setVisibility(measure ? View.VISIBLE : View.GONE);
        sliders.setVisibility(adjust ? View.VISIBLE : View.GONE);
        field.setAlpha(mode == DONE ? 1f : 0f);
        field.getLayoutParams().height = mode == DONE ? -2 : 1;
        field.requestLayout();
        if (measure) {
            TextView back = M3Views.pillButton(this, c, "ひとつ戻る", false, this::back);
            back.setAlpha(done.isEmpty() ? 0.4f : 1f);
            buttons(
                back,
                M3Views.pillButton(this, c, names ? "文字を隠す" : "文字を出す", false, () -> {
                    names = !names;
                    show();
                }),
                M3Views.pillButton(this, c, lines ? "点線を消す" : "点線を出す", false, () -> {
                    lines = !lines;
                    FitLayouts.prefs(this).edit().putBoolean(FitLayouts.LINES, lines).apply();
                    show();
                })
            );
            step();
        } else if (adjust) {
            TextView back = M3Views.pillButton(this, c, "元に戻す", false, this::back);
            back.setAlpha(undo.isEmpty() ? 0.4f : 1f);
            buttons(back, M3Views.pillButton(this, c, "完了", true, this::finish));
            chosen();
        } else {
            switchImeBtn.setVisibility(View.GONE);
            big.setText("できました");
            small.setText("下のキーボードで試し書きができます。");
            buttons(
                M3Views.pillButton(this, c, "測り直す", false, this::again),
                M3Views.pillButton(this, c, "この形を使う", true, () -> {
                    FitLayouts.turnOn(this);
                    finish();
                })
            );
        }
        redraw();
    }

    private void redraw() {
        FitBridge.invalidate();
        guide.invalidate();
        bar.invalidate();
    }

    private String measuring() {
        return steps.size() > FitShape.KANA ? "自分の指で測る" : "タップだけで測る";
    }

    private void step() {
        if (done.size() >= steps.size()) return;
        FitShape.Step s = steps.get(done.size());
        title.setText(measuring() + "　" + (done.size() + 1) + " / " + steps.size());
        if (!ready) {
            missing("Panta Keyboard の日本語12キーを出してください。出ていない場合は下のボタンで切り替えます。");
            small.setTextColor(c.onSurfaceVariant);
            return;
        }
        switchImeBtn.setVisibility(View.GONE);
        String n = FitShape.name(s.key);
        big.setText(s.dir < 0 ? "「" + n + "」を置く場所をタップ"
            : "「" + n + "」の場所から" + FitShape.SAY[s.dir] + "へフリック");
        small.setText(bad != null ? bad : s.dir < 0 ? "キーボードの上の、指が自然に届く場所で"
            : "いつもの指の動きのままで（「" + FitShape.letter(s.key, s.dir) + "」）");
        small.setTextColor(bad != null ? c.error : c.onSurfaceVariant);
    }

    private void missing(String how) {
        boolean opening = SystemClock.uptimeMillis() - opened < 1100;
        big.setText(opening ? "" : "12キーを出してください");
        small.setText(opening ? "" : how);
        switchImeBtn.setVisibility(opening ? View.GONE : View.VISIBLE);
        if (!opening) guide.setVisibility(View.GONE);
        if (opening) {
            field.removeCallbacks(late);
            field.postDelayed(late, 1150);
        }
    }

    private void back() {
        if (mode == MEASURING && !done.isEmpty()) {
            done.remove(done.size() - 1);
            bad = null;
            guide.step();
            show();
        } else if (mode == ADJUSTING && !undo.isEmpty()) {
            FitBridge.chase(undo.remove(undo.size() - 1), -1);
            store();
            show();
        }
    }

    private void again() {
        if (made != null) {
            FitLayouts l = FitLayouts.load(this);
            l.remove(made);
            l.save(this);
        }
        made = null;
        done.clear();
        bad = null;
        mode = MEASURING;
        ready = false;
        connect();
        show();
    }

    private void measured() {
        FitShape.Key[] k = FitShape.fromTouches(steps, done, FitBridge.height());
        FitLayouts l = FitLayouts.load(this);
        made = l.add(null, k, FitBridge.height()).id;
        l.save(this);
        mode = DONE;
        guide.step();
        connect();
        show();
        field.post(FitBridge::grow);
    }

    @Override
    public void ready(boolean on) {
        field.post(() -> {
            if (ready == on) return;
            ready = on;
            if (on && mode == ADJUSTING) {
                FitLayouts.Layout l = layout();
                FitBridge.show(FitShape.stretch(l.keys, l.h, FitBridge.height()));
                sizes = null;
            }
            show();
        });
    }

    @Override
    public void down(float x, float y) {
        if (mode == ADJUSTING) {
            FitShape.Key[] k = FitBridge.shape();
            sel = FitShape.hit(k, x, y);
            grabX = x - k[sel].x;
            grabY = y - k[sel].y;
            moved = false;
            show();
            return;
        }
        path.clear();
        path.add(new float[] {x, y});
        bad = null;
        redraw();
    }

    @Override
    public void move(float x, float y) {
        if (mode == ADJUSTING) {
            if (sel < 0) return;
            if (!moved) {
                FitShape.Key[] cur = FitBridge.shape();
                if (Math.hypot(x - grabX - cur[sel].x, y - grabY - cur[sel].y) < 3) return;
                moved = true;
                keep();
            }
            change(k -> {
                k.x = FitShape.clamp(x - grabX, 16, FitShape.W - 16);
                k.y = FitShape.clamp(y - grabY, 12, FitBridge.height() - 12);
            });
            return;
        }
        if (path.isEmpty()) return;
        path.add(new float[] {x, y});
        redraw();
    }

    @Override
    public void up(float x, float y, boolean cancelled) {
        if (mode == ADJUSTING) {
            if (moved) store();
            moved = false;
            show();
            return;
        }
        if (path.isEmpty() || cancelled || done.size() >= steps.size()) {
            path.clear();
            redraw();
            return;
        }
        float[] a = path.get(0), m = path.get(path.size() / 2);
        FitShape.Touch t = new FitShape.Touch(a[0], a[1], m[0] - a[0], m[1] - a[1], x - a[0], y - a[1]);
        path.clear();
        bad = FitShape.wrong(steps, done, t);
        if (bad == null) {
            done.add(t);
            guide.step();
        } else {
            badAt = SystemClock.uptimeMillis();
            guide.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }
        if (done.size() == steps.size()) measured();
        else show();
    }

    @Override
    public boolean draw(Canvas g, FitBoardView b, float h) {
        if (mode != MEASURING) return false;
        FitShape.Key[] k = FitShape.measured(steps, done);
        int now = done.size() < steps.size() ? steps.get(done.size()).key : -1;
        paint.setTextAlign(Paint.Align.CENTER);
        if (lines) {
            standard(g, b, now);
        } else {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Palette.mix(c.background, c.onSurface, 0.22f));
            for (float y = 10; y < h; y += 16) {
                for (float x = 11; x < FitShape.W; x += 16) g.drawCircle(x, y, 1.1f, paint);
            }
        }
        for (int i = 0; i < k.length; i++) {
            if (k[i] == null) continue;
            if (i == now) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(c.primary);
                g.drawCircle(k[i].x, k[i].y, 5, paint);
                for (int n = 0; n < done.size(); n++) {
                    if (steps.get(n).key == i && steps.get(n).dir >= 0) arrow(g, done.get(n), c.primary);
                }
                continue;
            }
            g.save();
            g.translate(k[i].x, k[i].y);
            g.rotate(k[i].t);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(b.kanaKeyColor());
            box.set(-19, -12, 19, 12);
            g.drawRoundRect(box, 7, 7, paint);
            if (names) {
                paint.setColor(c.onSurface);
                paint.setTextSize(i == FitShape.SMALL ? 12 : 16);
                g.drawText(i == FitShape.SMALL ? "゛゜" : FitShape.name(i), 0, i == FitShape.SMALL ? 5 : 5.7f, paint);
            }
            g.restore();
        }
        if (path.size() > 1) {
            line.reset();
            line.moveTo(path.get(0)[0], path.get(0)[1]);
            for (float[] q : path) line.lineTo(q[0], q[1]);
            stroke(c.primary, 5);
            g.drawPath(line, paint);
        }
        return true;
    }

    private void standard(Canvas g, FitBoardView b, int now) {
        for (int i = 0; i < FitShape.KEYS; i++) {
            RectF r = b.standardRect(i);
            r.inset(1, 1);
            float round = (i == 15 || i == 19) ? r.height() / 2f : 5f;
            stroke(i == now ? c.primary : Palette.mix(c.background, c.onSurface, i < FitShape.KANA ? 0.42f : 0.24f),
                i == now ? 1.8f : 1.1f);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setPathEffect(dashes);
            g.drawRoundRect(r, round, round, paint);
            paint.setPathEffect(null);
            paint.setStyle(Paint.Style.FILL);
            if (!names || i >= FitShape.KANA) continue;
            paint.setColor(i == now ? c.primary : Palette.mix(c.background, c.onSurface, 0.42f));
            paint.setTextSize(i == FitShape.SMALL ? 12 : 15);
            g.drawText(i == FitShape.SMALL ? "゛゜" : FitShape.name(i), r.centerX(), r.centerY() + 5.4f, paint);
        }
    }

    @Override
    public void over(Canvas g, FitShape.Outline[] o, Path[] paths) {
        if (mode != ADJUSTING || sel < 0 || sel >= paths.length) return;
        stroke(c.primary, 2.6f);
        g.drawPath(paths[sel], paint);
    }

    private void stroke(int color, float w) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(w);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(color);
    }

    private void arrow(Canvas g, FitShape.Touch t, int color) {
        line.reset();
        line.moveTo(t.x, t.y);
        float cx = 2 * t.hx - t.dx / 2f, cy = 2 * t.hy - t.dy / 2f;
        line.quadTo(t.x + cx, t.y + cy, t.x + t.dx, t.y + t.dy);
        double a = Math.atan2(t.dy - cy, t.dx - cx);
        for (int s = -1; s <= 1; s += 2) {
            line.moveTo((float) (t.x + t.dx - 7 * Math.cos(a + s * 0.5)),
                (float) (t.y + t.dy - 7 * Math.sin(a + s * 0.5)));
            line.lineTo(t.x + t.dx, t.y + t.dy);
        }
        stroke(color, 2.4f);
        g.drawPath(line, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private FitLayouts.Layout layout() {
        FitLayouts l = FitLayouts.load(this);
        FitLayouts.Layout a = l.get(made != null ? made : id);
        return a != null ? a : l.current();
    }

    private interface Change {
        void to(FitShape.Key k);
    }

    private void keep() {
        FitShape.Key[] k = FitBridge.shape(), was = new FitShape.Key[k.length];
        for (int i = 0; i < k.length; i++) was[i] = k[i].copy();
        undo.add(was);
        if (undo.size() > 60) undo.remove(0);
    }

    private void change(Change how) {
        FitShape.Key[] was = undo.get(undo.size() - 1);
        FitShape.Key k = FitBridge.shape()[sel].copy();
        k.x = was[sel].x;
        k.y = was[sel].y;
        how.to(k);
        FitBridge.chase(FitShape.settle(was, sel, k, FitBridge.height()), sel);
    }

    private void store() {
        FitLayouts l = FitLayouts.load(this);
        FitLayouts.Layout a = l.get(id);
        if (a == null || !a.mine) {
            a = l.add((a == null ? "" : a.name) + "の調整", FitBridge.shape(), FitBridge.height());
            id = a.id;
        } else {
            a.keys = FitBridge.shape();
            a.h = FitBridge.height();
            l.choose(id);
        }
        l.save(this);
    }

    private void chosen() {
        if (!ready) {
            missing("Panta Keyboard の日本語12キーを出してください。");
        } else {
            switchImeBtn.setVisibility(View.GONE);
            if (sel < 0) {
                big.setText("キーをドラッグ");
                small.setText("キーを動かすと、まわりのキーがよけて形も変わります。タップで選ぶと、傾きと大きさを変えられます。");
            } else {
                big.setText("「" + (sel < FitShape.KANA ? FitShape.name(sel) : OTHERS[sel - FitShape.KANA]) + "」");
                small.setText("ドラッグで動かせます。");
            }
        }
        FitShape.Key[] k = ready ? FitBridge.shape() : null;
        boolean on = k != null && sel >= 0;
        if (on && sizes == null) {
            sizes = new float[k.length * 2];
            for (int i = 0; i < k.length; i++) {
                sizes[2 * i] = k[i].w;
                sizes[2 * i + 1] = k[i].h;
            }
        }
        final boolean[] slidOnce = {false};
        turn.set(on ? k[sel].t : 0f, on, new M3Views.Slider.OnSlide() {
            @Override
            public void onChange(float v) {
                if (!slidOnce[0]) { keep(); slidOnce[0] = true; }
                float by = v - FitBridge.shape()[sel].t;
                change(q -> {
                    q.t = v;
                    for (int i = 0; i < 4; i++) if (!Float.isNaN(q.a[i])) q.a[i] = FitShape.norm(q.a[i] + by);
                });
            }

            @Override
            public void onDone(float v) {
                slidOnce[0] = false;
                store();
                show();
            }
        });
        size.set(on ? k[sel].w / sizes[2 * sel] * 100f : 100f, on, new M3Views.Slider.OnSlide() {
            @Override
            public void onChange(float v) {
                if (!slidOnce[0]) { keep(); slidOnce[0] = true; }
                change(q -> {
                    q.w = sizes[2 * sel] * v / 100f;
                    q.h = sizes[2 * sel + 1] * v / 100f;
                });
            }

            @Override
            public void onDone(float v) {
                slidOnce[0] = false;
                store();
                show();
            }
        });
    }

    private void askDelete() {
        new AlertDialog.Builder(this)
            .setMessage("「" + layout().name + "」を削除しますか？")
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("削除", (d, w) -> {
                FitLayouts l = FitLayouts.load(this);
                l.remove(id);
                l.save(this);
                finish();
            }).show();
    }

    private final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Bar(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onDraw(Canvas g) {
            float gap = dp(4), w = (getWidth() - gap * (FitShape.KANA - 1)) / FitShape.KANA, r = getHeight() / 2f;
            for (int k = 0; k < FitShape.KANA; k++) {
                int all = 0, have = 0;
                for (int i = 0; i < steps.size(); i++) {
                    if (steps.get(i).key != k) continue;
                    all++;
                    if (i < done.size()) have++;
                }
                float x = k * (w + gap);
                p.setColor(c.surfaceHighest);
                g.drawRoundRect(x, 0, x + w, getHeight(), r, r, p);
                if (have == 0 || all == 0) continue;
                p.setColor(c.primary);
                g.drawRoundRect(x, 0, x + Math.max(2 * r, w * have / all), getHeight(), r, r, p);
            }
        }
    }

    private final class Guide extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long since = SystemClock.uptimeMillis();

        Guide(Context ctx) {
            super(ctx);
        }

        void step() {
            since = SystemClock.uptimeMillis();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas g) {
            float r = Math.min(getHeight() / 2f - dp(8), dp(88)), cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (r < dp(28)) return;
            float t = Math.min(1f, (SystemClock.uptimeMillis() - since) / 420f), e = Spring.spring(t);
            if (mode == DONE) {
                finished(g, cx, cy, r * 0.72f * e, t);
                if (t < 1f) postInvalidateOnAnimation();
                return;
            }
            if (mode != MEASURING || !ready || done.size() >= steps.size()) return;
            FitShape.Step s = steps.get(done.size());
            float shake = 0f;
            if (bad != null) {
                float b = (SystemClock.uptimeMillis() - badAt) / 380f;
                if (b < 1f) {
                    shake = (float) Math.sin(b * Math.PI * 6) * (1 - b) * dp(9);
                    postInvalidateOnAnimation();
                }
            }
            cx += shake;
            p.setColor(c.surface);
            p.setShadowLayer(dp(6), 0, dp(2), 0x33000000);
            g.drawCircle(cx, cy, r, p);
            p.clearShadowLayer();
            float off = r * 0.62f, dot = r * 0.30f;
            float tx = s.dir == FitShape.LEFT ? -off : s.dir == FitShape.RIGHT ? off : 0f;
            float ty = s.dir == FitShape.UP ? -off : s.dir == FitShape.DOWN ? off : 0f;
            p.setColor(c.primary);
            g.drawCircle(cx + tx * e, cy + ty * e, s.dir < 0 ? r * 0.36f : dot, p);
            p.setTextAlign(Paint.Align.CENTER);
            for (int d = -1; d < 4; d++) {
                if (d + 1 >= FitShape.ROWS[s.key].length()) continue;
                String l = s.key == FitShape.SMALL && d < 0 ? "大⇔小" : FitShape.letter(s.key, d);
                float x = cx + (d == FitShape.LEFT ? -off : d == FitShape.RIGHT ? off : 0f);
                float y = cy + (d == FitShape.UP ? -off : d == FitShape.DOWN ? off : 0f);
                p.setTextSize(l.length() > 1 ? r * 0.2f : d < 0 ? r * 0.46f : r * 0.32f);
                p.setColor(d == s.dir && t > 0.12f ? c.onPrimary : c.onSurface);
                g.drawText(l, x, y - (p.ascent() + p.descent()) / 2f, p);
            }
            if (t < 1f) postInvalidateOnAnimation();
        }
    }

    private void finished(Canvas g, float x, float y, float r, float t) {
        line.reset();
        for (int i = 0; i <= 180; i++) {
            double a = Math.PI * 2 * i / 180.0 + t * 0.5;
            double far = r * (1 + 0.07 * Math.cos(9 * a));
            float px = (float) (x + far * Math.cos(a)), py = (float) (y + far * Math.sin(a));
            if (i == 0) line.moveTo(px, py);
            else line.lineTo(px, py);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(c.primary);
        g.drawPath(line, paint);
        LucideIcon check = new LucideIcon(LucideIcon.CHECK, c.onPrimary);
        int h = Math.round(r * 0.5f);
        check.setBounds(Math.round(x) - h, Math.round(y) - h, Math.round(x) + h, Math.round(y) + h);
        check.draw(g);
    }
}
