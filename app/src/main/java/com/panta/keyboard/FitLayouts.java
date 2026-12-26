package com.panta.keyboard;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 12-key layouts store ported from Panta-Morphe's FitLayouts:
 * the 5 built-in samples plus every user-measured/adjusted layout.
 */
final class FitLayouts {
    static final String PREFS = "panta_settings";
    static final String DATA = "strip.fit_layouts";
    static final String ON = "panta_fit_12key";
    static final String LINES = "strip.fit_lines";

    static final class Layout {
        String id, name;
        float h;                // keyboard height it was made on, in FitShape's unit
        FitShape.Key[] keys;
        boolean mine;
    }

    private String cur;
    private int made;
    private final List<Layout> mine = new ArrayList<>();

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static FitLayouts load(Context ctx) {
        FitLayouts l = new FitLayouts();
        l.cur = sampleId(1); // "右手の親指" default sample matching Panta-Morphe
        try {
            String raw = prefs(ctx).getString(DATA, "");
            if (raw == null || raw.isEmpty()) return l;
            JSONObject o = new JSONObject(raw);
            l.cur = o.optString("cur", l.cur);
            l.made = o.optInt("made");
            JSONArray a = o.optJSONArray("mine");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject j = a.getJSONObject(i);
                Layout m = new Layout();
                m.mine = true;
                m.id = j.getString("id");
                m.name = j.getString("name");
                m.h = (float) j.getDouble("h");
                JSONArray k = j.getJSONArray("keys");
                if (k.length() != FitShape.KEYS || m.h <= 0) continue;
                m.keys = new FitShape.Key[FitShape.KEYS];
                for (int n = 0; n < k.length(); n++) m.keys[n] = key(k.getJSONArray(n));
                l.mine.add(m);
            }
        } catch (Throwable ignored) {
        }
        return l;
    }

    private static FitShape.Key key(JSONArray a) throws org.json.JSONException {
        FitShape.Key k = new FitShape.Key();
        k.x = (float) a.getDouble(0);
        k.y = (float) a.getDouble(1);
        k.t = (float) a.getDouble(2);
        k.w = (float) a.getDouble(3);
        k.h = (float) a.getDouble(4);
        for (int i = 0; i < 4; i++) {
            k.a[i] = a.isNull(5 + i) ? Float.NaN : (float) a.getDouble(5 + i);
        }
        return k;
    }

    private static double tenth(float v) {
        return Math.round(v * 10) / 10.0;
    }

    void save(Context ctx) {
        try {
            JSONArray a = new JSONArray();
            for (Layout m : mine) {
                JSONArray keys = new JSONArray();
                for (FitShape.Key k : m.keys) {
                    JSONArray j = new JSONArray()
                        .put(tenth(k.x)).put(tenth(k.y)).put(tenth(k.t))
                        .put(tenth(k.w)).put(tenth(k.h));
                    for (float v : k.a) j.put(Float.isNaN(v) ? JSONObject.NULL : (Object) tenth(v));
                    keys.put(j);
                }
                a.put(new JSONObject().put("id", m.id).put("name", m.name).put("h", m.h).put("keys", keys));
            }
            String s = new JSONObject().put("cur", cur).put("made", made).put("mine", a).toString();
            prefs(ctx).edit().putString(DATA, s).apply();
            FitBridge.onSettingsChanged();
        } catch (Throwable ignored) {
        }
    }

    static String sampleId(int i) {
        return "sample" + i;
    }

    List<Layout> all() {
        List<Layout> l = new ArrayList<>();
        for (int i = 0; i < FitShape.SAMPLES.length; i++) {
            Layout s = new Layout();
            s.id = sampleId(i);
            s.name = FitShape.SAMPLES[i];
            s.h = FitShape.H;
            s.keys = FitShape.sample(i);
            l.add(s);
        }
        l.addAll(mine);
        return l;
    }

    Layout current() {
        List<Layout> all = all();
        for (Layout l : all) if (l.id.equals(cur)) return l;
        return all.get(1);
    }

    Layout get(String id) {
        if (id == null) return null;
        for (Layout l : all()) if (l.id.equals(id)) return l;
        return null;
    }

    void choose(String id) {
        cur = id;
    }

    Layout add(String name, FitShape.Key[] keys, float h) {
        Layout l = new Layout();
        l.mine = true;
        l.id = "mine" + ++made;
        l.name = name != null ? name : "自分の形 " + made;
        l.keys = keys;
        l.h = h;
        mine.add(l);
        cur = l.id;
        return l;
    }

    void remove(String id) {
        mine.removeIf(l -> l.id.equals(id));
        if (id.equals(cur)) cur = mine.isEmpty() ? sampleId(1) : mine.get(mine.size() - 1).id;
    }

    static boolean on(Context ctx) {
        return prefs(ctx).getBoolean(ON, false);
    }

    static void setOn(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(ON, enabled).apply();
        FitBridge.onSettingsChanged();
    }

    static void turnOn(Context ctx) {
        setOn(ctx, true);
    }
}
