package com.panta.keyboard;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/**
 * Material 3 Expressive dynamic colour palette ported from Panta-Morphe's SettingsActivity.Palette.
 */
final class Palette {
    final boolean dark;
    final int background, surface, surfaceHigh, surfaceHighest;
    final int primary, onPrimary, primaryContainer, onPrimaryContainer;
    final int onSurface, onSurfaceVariant, outline, pressed, error;

    Palette(Context ctx) {
        dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        String m = dark ? "_dark" : "_light";
        background = sys(ctx, "system_surface_container" + m, dark ? 0xFF1E1F25 : 0xFFEEEDF4);
        surface = sys(ctx, (dark ? "system_surface_bright" : "system_surface_container_lowest") + m,
            dark ? 0xFF383940 : 0xFFFFFFFF);
        surfaceHigh = sys(ctx, "system_surface_container_high" + m, dark ? 0xFF292A2F : 0xFFE8E7EF);
        surfaceHighest = sys(ctx, "system_surface_container_highest" + m, dark ? 0xFF34343A : 0xFFE2E2E9);
        primary = sys(ctx, "system_primary" + m, dark ? 0xFFADC6FF : 0xFF415F91);
        onPrimary = sys(ctx, "system_on_primary" + m, dark ? 0xFF102F60 : 0xFFFFFFFF);
        primaryContainer = sys(ctx, "system_primary_container" + m, dark ? 0xFF284777 : 0xFFD6E3FF);
        onPrimaryContainer = sys(ctx, "system_on_primary_container" + m, dark ? 0xFFD6E3FF : 0xFF001B3E);
        onSurface = sys(ctx, "system_on_surface" + m, dark ? 0xFFE2E2E9 : 0xFF1A1B20);
        onSurfaceVariant = sys(ctx, "system_on_surface_variant" + m, dark ? 0xFFC4C6D0 : 0xFF44474F);
        outline = sys(ctx, "system_outline" + m, dark ? 0xFF8E9099 : 0xFF74777F);
        error = sys(ctx, "system_error" + m, dark ? 0xFFFFB4AB : 0xFFBA1A1A);
        pressed = (onSurface & 0x00FFFFFF) | 0x1F000000;
    }

    static int sys(Context ctx, String name, int fallback) {
        try {
            int id = ctx.getResources().getIdentifier(name, "color", "android");
            return id != 0 ? ctx.getColor(id) : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    static int mix(int a, int b, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        int aa = Color.alpha(a), ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        return Color.argb(
            Math.round(aa + (Color.alpha(b) - aa) * k),
            Math.round(ar + (Color.red(b) - ar) * k),
            Math.round(ag + (Color.green(b) - ag) * k),
            Math.round(ab + (Color.blue(b) - ab) * k)
        );
    }
}
