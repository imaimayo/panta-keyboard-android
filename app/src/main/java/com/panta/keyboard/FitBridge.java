package com.panta.keyboard;

import android.graphics.Canvas;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;

/**
 * Connects FitActivity (measuring 59/12 steps & drag-adjusting) directly to the live
 * FitBoardView inside PantaInputMethodService — mirroring Panta-Morphe's FitKeyboard.Host bridge.
 */
final class FitBridge {
    interface Host {
        void down(float x, float y);
        void move(float x, float y);
        void up(float x, float y, boolean cancelled);
        /** Draws while measuring; returns false when adjusting (keys shown). */
        boolean draw(Canvas c, FitBoardView b, float h);
        /** Overlay over shaped keys while adjusting. */
        void over(Canvas c, FitShape.Outline[] o, Path[] paths);
        /** Called when the 12-key board is visible/ready or dismissed. */
        void ready(boolean on);
    }

    interface Listener {
        void onFitSettingsChanged();
        void onFitHostChanged(Host host, boolean trial);
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile Host host;
    private static volatile boolean trial;
    private static volatile FitBoardView board;
    private static volatile Listener listener;

    private FitBridge() {}

    static void registerListener(Listener l) {
        listener = l;
    }

    static void unregisterListener(Listener l) {
        if (listener == l) listener = null;
    }

    static void attachBoard(FitBoardView b) {
        board = b;
        Host h = host;
        if (h != null) h.ready(b != null);
    }

    static void detachBoard(FitBoardView b) {
        if (board == b) {
            board = null;
            Host h = host;
            if (h != null) h.ready(false);
        }
    }

    static FitBoardView board() {
        return board;
    }

    static Host host() {
        return host;
    }

    static boolean isTrial() {
        return trial;
    }

    static float height() {
        FitBoardView b = board;
        return b != null && b.shapeHeight() > 0 ? b.shapeHeight() : FitShape.H;
    }

    static FitShape.Key[] shape() {
        FitBoardView b = board;
        return b != null ? b.currentShape() : null;
    }

    static void setHost(Host h, boolean tryOut) {
        host = h;
        trial = tryOut;
        Listener l = listener;
        if (l != null) {
            main.post(() -> l.onFitHostChanged(h, tryOut));
        }
        FitBoardView b = board;
        if (b != null) b.postInvalidate();
    }

    static void onSettingsChanged() {
        Listener l = listener;
        if (l != null) {
            main.post(l::onFitSettingsChanged);
        }
        FitBoardView b = board;
        if (b != null) b.post(() -> b.reload(true));
    }

    static void show(FitShape.Key[] k) {
        FitBoardView b = board;
        if (b != null) b.showShape(k);
    }

    static void chase(FitShape.Key[] k, int held) {
        FitBoardView b = board;
        if (b != null) b.chaseShape(k, held);
    }

    static void grow() {
        FitBoardView b = board;
        if (b != null) b.startGrow();
    }

    static void invalidate() {
        FitBoardView b = board;
        if (b != null) b.invalidate();
    }
}
