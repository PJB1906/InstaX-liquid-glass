/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;

/** Canvases without hardware acceleration and devices that reject the shader: a translucent fill. */
class FlatGlassRenderer implements GlassRenderer {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();

    FlatGlassRenderer() {
        shadow.setStyle(Paint.Style.STROKE);
    }

    @Override
    public boolean prepare(View bar, GlassGeometry geometry, boolean geometryChanged) {
        return geometryChanged;
    }

    @Override
    public void draw(Canvas canvas, GlassGeometry g) {
        drawShape(canvas, g.pill, g.pillDark, g.density, 0.90f);
        drawCapsule(canvas, g.capsule, g.capsuleAlpha, g.pillDark);
    }

    @Override
    public void prepareLens(ViewGroup tabs, GlassGeometry geometry) {
    }

    @Override
    public void drawLens(Canvas canvas) {
    }

    @Override
    public int contentScroll() {
        return 0;
    }

    final void drawShape(Canvas canvas, RectF r, float dark, float dp, float opacity) {
        if (r.isEmpty()) return;
        drawShadow(canvas, r, dp);
        float radius = r.height() / 2f;
        int grey = Math.round(mix(250, 28, dark));
        fill.setColor(argb(opacity, grey, grey, Math.min(255, grey + 3)));
        canvas.drawRoundRect(r, radius, radius, fill);
    }

    /** Widening transparent strokes: a soft shadow without a blur, on every version and canvas. */
    final void drawShadow(Canvas canvas, RectF r, float dp) {
        for (int i = 1; i <= 6; i++) {
            tmp.set(r);
            tmp.inset(-i * dp, -i * dp);
            tmp.offset(0, 1.5f * dp);
            shadow.setStrokeWidth(2f * dp);
            shadow.setColor(argb(0.045f * (1f - i / 7f), 0, 0, 0));
            canvas.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, shadow);
        }
    }

    final void drawCapsule(Canvas canvas, RectF r, float alpha, float dark) {
        if (alpha <= 0f || r.isEmpty()) return;
        int grey = dark > 0.5f ? 255 : 0;
        fill.setColor(argb(alpha * mix(0.10f, 0.18f, dark), grey, grey, grey));
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, fill);
    }

    static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    static int argb(float alpha, int r, int g, int b) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    @Override
    public boolean contentChanged() {
        return false;
    }

    @Override
    public void release() {
    }
}
