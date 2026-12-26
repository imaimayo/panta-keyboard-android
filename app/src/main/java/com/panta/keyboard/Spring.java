package com.panta.keyboard;

/**
 * Spatial spring interpolator from Panta-Morphe's LongPress.spring (M3 Expressive feel).
 */
final class Spring {
    private Spring() {}

    static float spring(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        return (float) (1.0 - Math.exp(-6.5 * t) * Math.cos(8.5 * t));
    }
}
