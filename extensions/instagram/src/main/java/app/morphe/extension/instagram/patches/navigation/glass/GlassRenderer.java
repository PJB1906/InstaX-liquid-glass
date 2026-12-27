/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;

/** Draws the glass. One implementation per level of graphics support. */
interface GlassRenderer {
    /**
     * Called before every frame of the window.
     *
     * @return true if the bar itself must be redrawn. A renderer that updates its own render nodes
     * returns false, because asking for a redraw here would schedule frames forever.
     */
    boolean prepare(View bar, GlassGeometry geometry, boolean geometryChanged);

    void draw(Canvas canvas, GlassGeometry geometry);

    /**
     * Prepares the magnifying capsule that lies on top of the labels while it is lifted.
     *
     * @param tabs the bar, whose tab buttons are magnified too.
     */
    void prepareLens(ViewGroup tabs, GlassGeometry geometry);

    /** Draws the magnifying capsule over the labels. */
    void drawLens(Canvas canvas);

    /** Vertical movement in pixels of the content behind the bar in the last frame, negative = up. */
    int contentScroll();

    /** Whether the last {@link #prepare} found something new behind the bar. */
    boolean contentChanged();

    void release();
}
