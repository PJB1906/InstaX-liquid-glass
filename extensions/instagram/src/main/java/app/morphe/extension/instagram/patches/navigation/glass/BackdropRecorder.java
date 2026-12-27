/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.RequiresApi;

/**
 * Watches and records what lies behind the bar: live drawing commands, not a bitmap. Scrolling photos,
 * hardware bitmaps and TextureView video are therefore replayed by the GPU without a copy.
 * <p>
 * Only views that are painted before the bar are visited, so the bar can never appear in its own glass.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
final class BackdropRecorder {
    static final int UNCHANGED = 0;
    static final int RECORDED = 1;
    /** Something changed, but the last recording is so recent that the next frame is early enough. */
    static final int POSTPONED = 2;

    /** Where the recorded commands go. */
    interface Target {
        /** @return a canvas in the coordinates of the unscaled bar. */
        Canvas begin();

        void end(Canvas canvas);
    }

    private static final int MAX_DEPTH = 40;
    /** Blurred content does not need more than 60 pictures per second, even on a display with 120. */
    private static final long MIN_INTERVAL_NANOS = 11_000_000L;

    private final View[] path = new View[MAX_DEPTH];
    private final int[] barPosition = new int[2];
    private final int[] viewPosition = new int[2];
    /** The watched part of the window. */
    private final Rect region = new Rect();
    private int rootWidth;
    private int rootHeight;
    private long recordedState;
    private long recordedAt;
    private long state;
    private boolean dirty;
    /** A change that is not in the recording yet. Android forgets that a view was redrawn after one frame. */
    private boolean pending;
    private boolean hasRecording;

    /** Views behind the bar and their height on screen, now and in the previous frame. */
    private static final int MAX_TRACKED = 24;
    private View[] tracked = new View[MAX_TRACKED];
    private View[] previous = new View[MAX_TRACKED];
    private int[] trackedY = new int[MAX_TRACKED];
    private int[] previousY = new int[MAX_TRACKED];
    private int trackedCount;
    private int previousCount;
    private int scrollDelta;

    /**
     * Records the backdrop if anything behind the glass has changed since the last call. An unconditional
     * recording would keep the GPU busy whenever anything else in the window animates.
     */
    int update(View bar, GlassGeometry g, Rect area, Target target) {
        bar.getLocationInWindow(barPosition);
        region.set((int) (barPosition[0] + area.left * g.scale), (int) (barPosition[1] + area.top * g.scale),
                (int) Math.ceil(barPosition[0] + area.right * g.scale),
                (int) Math.ceil(barPosition[1] + area.bottom * g.scale));
        rootWidth = bar.getRootView().getWidth();
        rootHeight = bar.getRootView().getHeight();
        state = 31L * area.hashCode() + Float.floatToIntBits(g.scale);
        dirty = false;
        startTracking();
        visitBehind(null, bar);
        scrollDelta = measureScroll();
        state = 31 * (31 * state + barPosition[0]) + barPosition[1];
        pending |= dirty || state != recordedState || !hasRecording;
        if (!pending) return UNCHANGED;

        long time = System.nanoTime();
        if (hasRecording && time - recordedAt < MIN_INTERVAL_NANOS) return POSTPONED;
        pending = false;
        recordedAt = time;
        recordedState = state;
        hasRecording = true;
        Canvas canvas = target.begin();
        int save = canvas.save();
        try {
            canvas.scale(1f / g.scale, 1f / g.scale);
            canvas.translate(-barPosition[0], -barPosition[1]);
            visitBehind(canvas, bar);
        } finally {
            canvas.restoreToCount(save);
            target.end(canvas);
        }
        return RECORDED;
    }

    /** How far the content behind the bar moved vertically since the previous frame. */
    int scrollDelta() {
        return scrollDelta;
    }

    private void startTracking() {
        View[] views = previous;
        previous = tracked;
        tracked = views;
        int[] positions = previousY;
        previousY = trackedY;
        trackedY = positions;
        previousCount = trackedCount;
        trackedCount = 0;
    }

    /**
     * The movement shared by most views that moved. Works for any scrolling view, without asking the
     * list for an offset, which is only an estimate and jumps when rows have different heights.
     */
    private int measureScroll() {
        int best = 0;
        int bestVotes = 0;
        for (int i = 0; i < trackedCount; i++) {
            int delta = movement(i);
            if (delta == 0) continue;
            int votes = 0;
            for (int j = 0; j < trackedCount; j++) if (movement(j) == delta) votes++;
            if (votes > bestVotes) {
                best = delta;
                bestVotes = votes;
            }
        }
        // Forget views that are gone, so that a closed page is not kept in memory.
        for (int i = trackedCount; i < MAX_TRACKED; i++) tracked[i] = null;
        return bestVotes >= 2 ? best : 0;
    }

    private int movement(int index) {
        for (int k = 0; k < previousCount; k++) {
            if (previous[k] == tracked[index]) return trackedY[index] - previousY[k];
        }
        return 0;
    }

    /** Draws the views behind the bar, or only looks for changes in them if canvas is null. */
    private void visitBehind(Canvas canvas, View bar) {
        int depth = 0;
        View v = bar;
        while (depth < MAX_DEPTH) {
            path[depth++] = v;
            ViewParent parent = v.getParent();
            if (!(parent instanceof View)) break;
            v = (View) parent;
        }
        try {
            // From the window root down to the bar, in the order in which Android paints them.
            for (int i = depth - 1; i > 0; i--) {
                ViewGroup group = (ViewGroup) path[i];
                View next = path[i - 1];
                if (canvas != null) drawBackground(canvas, group);
                for (int c = 0, n = group.getChildCount(); c < n; c++) {
                    View child = group.getChildAt(c);
                    if (child == next) break;
                    if (child == null || child.getVisibility() != View.VISIBLE) continue;
                    if (child.getZ() > next.getZ() || child.getAlpha() <= 0f) continue;
                    if (canvas != null) {
                        drawView(canvas, child);
                    } else {
                        child.getLocationInWindow(viewPosition);
                        inspect(child, viewPosition[0], viewPosition[1]);
                    }
                }
            }
        } finally {
            for (int i = 0; i < depth; i++) path[i] = null;
        }
    }

    /**
     * Collects the position of every view behind the glass and whether one of them is about to be redrawn.
     * Views elsewhere on the screen, such as a playing video at the top, do not count. This runs in every
     * frame, so positions are added up on the way down instead of being looked up for each view.
     *
     * @return true if this view or something in it will be redrawn by the coming frame. Hidden and
     * off-screen views stay marked forever without being drawn, so they do not count.
     */
    private boolean inspect(View view, int x, int y) {
        if (view.getVisibility() != View.VISIBLE) return false;
        int width = view.getWidth();
        int height = view.getHeight();
        boolean plain = isPlain(view);
        if (plain && (x >= region.right || y >= region.bottom || x + width <= region.left || y + height <= region.top)) {
            // Nothing of it is behind the glass. Children outside of their parent are rare enough to ignore.
            return view.isDirty() && x < rootWidth && y < rootHeight && x + width > 0 && y + height > 0;
        }
        state = 31 * (31 * (31 * state + System.identityHashCode(view)) + x) + y;
        state = 31 * (31 * (31 * state + width) + height) + Float.floatToIntBits(view.getAlpha());
        if (trackedCount < MAX_TRACKED) {
            tracked[trackedCount] = view;
            trackedY[trackedCount++] = y;
        }

        boolean dirtyChild = false;
        if (!plain) {
            state = 31 * state + view.getMatrix().hashCode();
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int left = x - group.getScrollX();
            int top = y - group.getScrollY();
            state = 31 * (31 * state + left) + top;
            for (int i = 0, n = group.getChildCount(); i < n; i++) {
                View child = group.getChildAt(i);
                if (child != null) dirtyChild |= inspect(child, left + (int) child.getX(), top + (int) child.getY());
            }
        }
        // Android also marks the parents of an invalidated view. If no child explains the mark, the view
        // itself has to be redrawn.
        boolean marked = view.isDirty();
        if (marked && !dirtyChild) dirty = true;
        return marked;
    }

    /** Moved at most, but not scaled or rotated. */
    private static boolean isPlain(View view) {
        return view.getScaleX() == 1f && view.getScaleY() == 1f && view.getRotation() == 0f
                && view.getRotationX() == 0f && view.getRotationY() == 0f;
    }

    private void drawBackground(Canvas canvas, View view) {
        Drawable background = view.getBackground();
        if (background == null || view.getWidth() == 0) return;
        view.getLocationInWindow(viewPosition);
        int save = canvas.save();
        canvas.translate(viewPosition[0], viewPosition[1]);
        background.draw(canvas);
        canvas.restoreToCount(save);
    }

    private void drawView(Canvas canvas, View view) {
        int w = view.getWidth();
        int h = view.getHeight();
        if (w == 0 || h == 0) return;
        view.getLocationInWindow(viewPosition);
        Matrix matrix = view.getMatrix();
        boolean plain = matrix.isIdentity();
        if (plain && (viewPosition[0] >= region.right || viewPosition[1] >= region.bottom
                || viewPosition[0] + w <= region.left || viewPosition[1] + h <= region.top)) return;

        int save = canvas.save();
        if (plain) {
            canvas.translate(viewPosition[0], viewPosition[1]);
        } else {
            View parent = (View) view.getParent();
            parent.getLocationInWindow(viewPosition);
            canvas.translate(viewPosition[0] + view.getLeft() - parent.getScrollX(),
                    viewPosition[1] + view.getTop() - parent.getScrollY());
            canvas.concat(matrix);
        }
        canvas.clipRect(0, 0, w, h);
        if (view.getAlpha() < 1f) {
            canvas.saveLayerAlpha(0, 0, w, h, Math.round(view.getAlpha() * 255f));
        }
        if (canvas instanceof RecordingCanvas && (view.canScrollVertically(1) || view.canScrollVertically(-1))) {
            // At the end of a list Android stretches the render node that is being recorded, and never
            // relaxes it again if that is not the list's own. So such a view gets one for this recording.
            RenderNode node = new RenderNode("piko-glass-list");
            node.setPosition(0, 0, w, h);
            drawContent(node.beginRecording(w, h), view);
            node.endRecording();
            ((RecordingCanvas) canvas).drawRenderNode(node);
        } else {
            drawContent(canvas, view);
        }
        canvas.restoreToCount(save);
    }

    private static void drawContent(Canvas canvas, View view) {
        // Normally the parent applies the scroll offset of a view before it calls draw().
        canvas.translate(-view.getScrollX(), -view.getScrollY());
        // draw() replays the children through their own render nodes, which the window shares.
        view.draw(canvas);
    }

    void release() {
        for (int i = 0; i < MAX_TRACKED; i++) tracked[i] = previous[i] = null;
        trackedCount = previousCount = 0;
        hasRecording = false;
        pending = false;
    }
}
