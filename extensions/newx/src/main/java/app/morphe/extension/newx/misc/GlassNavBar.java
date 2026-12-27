/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;

import app.morphe.extension.crimera.TabHaptics;
import app.morphe.extension.crimera.glass.GlassSheet;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * NewX's floating navigation bar as liquid glass, with haptics and magnification.
 * <p>
 * Layout, icons and animations are NewX's own. NewX also already records the content behind the bar. Only
 * the material is replaced: NewX uses a plain translucent fill on most phones and an outline everywhere.
 */
@SuppressWarnings("unused")
public final class GlassNavBar {
    /** Added to the size of the icon under the lens while a finger holds the bar. */
    private static final float ICON_ZOOM = 0.30f;
    /** How much the patch lets the field behind the selected tab grow while it is held. */
    private static final float LENS_GROWTH = 0.14f;

    private static WeakReference<Object> gesture = new WeakReference<>(null);
    private static int lastTab;

    /** True while NewX puts together the look of the bar, not that of other glass in the app. */
    private static boolean buildingBar;
    /** The style object of the bar, by which its drawing is recognised. */
    private static WeakReference<Object> barStyle = new WeakReference<>(null);
    private static boolean styleSeen;
    /** Whether the bar is glass at the moment. NewX itself uses a solid bar on some pages. */
    private static boolean barIsGlass;
    private static float darkness;
    private static boolean failed;
    private static Glass glass;

    private GlassNavBar() {}

    // ---------------------------------------------------------------------------------------------
    // Haptics and zoom
    // ---------------------------------------------------------------------------------------------

    /**
     * Called for every movement of a finger on the bar.
     *
     * @param currentGesture an object that NewX creates once per gesture.
     * @param startTab       index of the tab the finger went down on.
     */
    public static void dragFrom(Object currentGesture, int startTab) {
        if (gesture.get() == currentGesture) return;
        gesture = new WeakReference<>(currentGesture);
        lastTab = startTab;
    }

    /** Follows {@link #dragFrom} with the position of the lens, counted in tabs. */
    public static void dragTo(float position) {
        int tab = Math.round(position);
        if (tab == lastTab) return;
        lastTab = tab;
        TabHaptics.slide(Utils.getContext());
    }

    /** A tab was chosen, by a tap or by releasing the finger on it. */
    public static void tabChosen() {
        TabHaptics.click(Utils.getContext());
    }

    /**
     * How much the icon under the lens grows.
     *
     * @param resting NewX's own value for the selected icon.
     * @param lift    0 while the bar is at rest, 1 while a finger holds it.
     */
    public static float iconZoom(float resting, float lift) {
        return resting + ICON_ZOOM * Math.max(0f, Math.min(1f, lift));
    }

    // ---------------------------------------------------------------------------------------------
    // Building the bar
    // ---------------------------------------------------------------------------------------------

    private static boolean isSupported() {
        return !failed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    }

    /** NewX starts to put together the look of the bar. */
    public static void beginBar() {
        buildingBar = isSupported();
        styleSeen = false;
    }

    public static void endBar() {
        if (buildingBar) barIsGlass = styleSeen;
        buildingBar = false;
    }

    /** NewX turns its glass off on phones that it considers too slow for it. This glass costs less. */
    public static boolean allowGlass(boolean allowed) {
        return allowed || buildingBar;
    }

    /** NewX's reduced glass takes another way through the code, which knows no style. */
    public static boolean useReducedGlass(boolean reduced) {
        return reduced && !buildingBar;
    }

    /** @return true if NewX must not draw its outline around this glass. */
    public static boolean skipOutline() {
        return buildingBar;
    }

    /**
     * @param style  the style object NewX has just created or remembered.
     * @param colour background of the theme. Compose keeps the ARGB value in the upper half.
     */
    public static void markStyle(Object style, long colour) {
        if (!buildingBar) return;
        styleSeen = true;
        if (barStyle.get() != style) barStyle = new WeakReference<>(style);
        darkness = Color.luminance((int) (colour >>> 32)) < 0.5f ? 1f : 0f;
    }

    // ---------------------------------------------------------------------------------------------
    // Drawing
    // ---------------------------------------------------------------------------------------------

    /** @return true if this is the effect of the bar, so NewX must skip its own preparation or finish. */
    public static boolean isBar(Object effect) {
        return isSupported() && barStyle.get() != null && styleOf(effect) == barStyle.get();
    }

    /**
     * Draws the glass of the bar below its content.
     *
     * @return true if it was drawn and NewX must not draw its own.
     */
    public static boolean drawBar(Object scope, Object effect) {
        if (!isBar(effect) || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false;
        try {
            Object holder = canvasHolder(scope);
            Canvas canvas = getCanvas(holder);
            if (!(canvas instanceof RecordingCanvas)) return false;
            if (glass == null) glass = new Glass();
            glass.drawBar((RecordingCanvas) canvas, holder, scope);
            return true;
        } catch (Throwable t) {
            fail(t);
            return false;
        }
    }

    private static float selectionLeft;
    private static float selectionTop;
    private static float selectionWidth;
    private static float selectionHeight;

    /** Position of the field behind the selected tab, always followed by {@link #drawSelection}. */
    public static void placeSelection(float left, float width, float height, float top) {
        selectionLeft = left;
        selectionTop = top;
        selectionWidth = width;
        selectionHeight = height;
    }

    /**
     * Draws the field behind the selected tab. It becomes a clear lens while a finger holds it.
     *
     * @param growth 1 at rest, more while the bar is held.
     * @return true if it was drawn and NewX must not draw its own.
     */
    public static boolean drawSelection(Object scope, float growth) {
        if (!barIsGlass || glass == null || !isSupported()
                || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false;
        try {
            Canvas canvas = getCanvas(canvasHolder(scope));
            if (!(canvas instanceof RecordingCanvas)) return false;
            glass.drawSelection((RecordingCanvas) canvas, heightOf(sizeOf(scope)),
                    selectionLeft, selectionTop, selectionWidth, selectionHeight, growth);
            return true;
        } catch (Throwable t) {
            fail(t);
            return false;
        }
    }

    private static void fail(Throwable cause) {
        failed = true;
        barIsGlass = false;
        glass = null;
        Logger.printException(() -> "Liquid glass: failed, using the look of NewX", cause);
    }

    private static float widthOf(long size) {
        return Float.intBitsToFloat((int) (size >> 32));
    }

    private static float heightOf(long size) {
        return Float.intBitsToFloat((int) size);
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Glass {
        /** Blurred content does not need more than 60 pictures per second, even on a display with 120. */
        private static final long MIN_INTERVAL_NANOS = 11_000_000L;
        /** Longer than two frames at 60 Hz, so it only happens after the last change. */
        private static final long LATE_MS = 40;

        private final GlassSheet bar = new GlassSheet();
        private final GlassSheet lens = new GlassSheet(bar);
        private final GlassSheet.Look barLook = new GlassSheet.Look();
        private final GlassSheet.Look lensLook = new GlassSheet.Look();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF field = new RectF();
        private float density = 1f;
        private float barHeight;
        private boolean lensReady;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable showLate = this::showLate;
        private long shownAt;

        void drawBar(RecordingCanvas canvas, Object holder, Object scope) {
            long size = sizeOf(scope);
            float width = widthOf(size);
            barHeight = heightOf(size);
            density = densityOf(scope);
            // NewX clips the bar to its shape and draws the shadow itself.
            bar.setArea(0, 0, Math.max(1, (int) Math.ceil(width)), Math.max(1, (int) Math.ceil(barHeight)));

            Canvas original = getCanvas(holder);
            long offset = offsetOf(scope);
            RecordingCanvas target = bar.beginBackdrop();
            try {
                target.translate(-widthOf(offset), -heightOf(offset));
                setCanvas(holder, target);
                drawSources(scope);
            } finally {
                setCanvas(holder, original);
                target.translate(widthOf(offset), heightOf(offset));
                bar.endBackdrop(target);
            }

            boolean sameLook = barLook.density == density && barLook.darkness == darkness
                    && barLook.glass.width() == width && barLook.glass.height() == barHeight;
            barLook.density = density;
            barLook.darkness = darkness;
            barLook.glass.set(0f, 0f, width, barHeight);
            handler.removeCallbacks(showLate);
            if (sameLook && bar.hasBackdrop() && System.nanoTime() - shownAt < MIN_INTERVAL_NANOS) {
                // The next frame replaces this one. If there is none, it is shown a little later.
                handler.postDelayed(showLate, LATE_MS);
            } else {
                show();
            }
            bar.draw(canvas);
        }

        private void show() {
            shownAt = System.nanoTime();
            bar.showBackdrop();
            bar.setLook(barLook);
            // The lens shows the same content but is drawn by another part of the bar.
            if (lensReady) lens.refresh();
        }

        private void showLate() {
            try {
                Activity activity = NewXUtils.findUsableActivity(null);
                if (activity == null) return;
                show();
                // The window already contains the glass. It only has to be asked for another frame.
                activity.getWindow().getDecorView().invalidate();
            } catch (Throwable t) {
                fail(t);
            }
        }

        void drawSelection(RecordingCanvas canvas, float boxHeight, float left, float top,
                           float width, float height, float growth) {
            float lift = Math.max(0f, Math.min(1f, (growth - 1f) / LENS_GROWTH));
            field.set(left, top, left + width, top + height);
            field.inset(-width * (growth - 1f) / 2f, -height * (growth - 1f) / 2f);
            float radius = field.height() / 2f;

            fill.setColor(darkness > 0.5f ? Color.WHITE : Color.BLACK);
            fill.setAlpha(Math.round(255f * (darkness > 0.5f ? 0.15f : 0.10f) * (1f - lift)));
            canvas.drawRoundRect(field, radius, radius, fill);
            if (lift <= 0f || !bar.hasBackdrop()) return;

            // The row of tabs lies at the bottom of the bar, an upload in progress is shown above it.
            float above = barHeight - boxHeight;
            field.offset(0f, above);
            int areaWidth = (int) Math.ceil(width * (1f + LENS_GROWTH) + 4f * density);
            int areaLeft = Math.round(field.centerX() - areaWidth / 2f);
            lens.setArea(areaLeft, 0, areaLeft + areaWidth, Math.max(1, (int) Math.ceil(barHeight)));
            lensLook.density = density;
            lensLook.darkness = darkness;
            lensLook.clear = 1f;
            lensLook.glass.set(field);
            lensLook.touchX = field.centerX();
            lensLook.touchY = field.centerY();
            lensLook.touchGlow = 0.5f;
            lens.setLook(lensLook);
            lens.setAlpha(lift);
            lensReady = true;

            canvas.save();
            canvas.translate(0f, -above);
            lens.draw(canvas);
            canvas.restore();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Access to obfuscated classes. The bodies are written by the patch.
    // ---------------------------------------------------------------------------------------------

    /** The object that holds the canvas of a Compose draw scope. */
    private static Object canvasHolder(Object scope) {
        throw new UnsupportedOperationException();
    }

    private static Canvas getCanvas(Object holder) {
        throw new UnsupportedOperationException();
    }

    private static void setCanvas(Object holder, Canvas canvas) {
        throw new UnsupportedOperationException();
    }

    /** Size of a draw scope, two floats in one long. */
    private static long sizeOf(Object scope) {
        throw new UnsupportedOperationException();
    }

    private static float densityOf(Object scope) {
        throw new UnsupportedOperationException();
    }

    /** Draws everything NewX has recorded behind an effect, shifted by {@link #offsetOf}. */
    private static void drawSources(Object scope) {
        throw new UnsupportedOperationException();
    }

    private static long offsetOf(Object scope) {
        throw new UnsupportedOperationException();
    }

    private static Object styleOf(Object effect) {
        throw new UnsupportedOperationException();
    }
}
