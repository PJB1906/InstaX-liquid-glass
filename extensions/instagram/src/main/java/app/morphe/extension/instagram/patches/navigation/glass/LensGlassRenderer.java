/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.RequiresApi;

import app.morphe.extension.crimera.glass.GlassSheet;

/** Android 13 and newer: a sheet of glass for the bar, and a lens that also magnifies the icons under it. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
final class LensGlassRenderer implements GlassRenderer {
    /** Room around the pill for the shadow, and around the lens for its shadow and its growth. */
    private static final float PILL_MARGIN_DP = 14f;
    private static final float LENS_MARGIN_DP = 12f;
    private static final float SHADOW = 0.17f;

    /**
     * The lifted capsule. Its input is the finished bar including icons, so everything under it is
     * magnified. With lift = 0 it is an exact copy of its input, which is why it can appear and disappear
     * without a visible step.
     */
    private static final String LENS_SHADER = """
            uniform shader scene;
            uniform float2 size;
            uniform float dp;
            uniform float4 lens;
            uniform float lift;
            uniform float darkness;

            half4 main(float2 p) {
                float radius = max((lens.w - lens.y) * 0.5, 0.001);
                float2 middle = (lens.xy + lens.zw) * 0.5;
                float2 nearest = float2(clamp(p.x, lens.x + radius, max(lens.z - radius, lens.x + radius)), middle.y);
                float2 v = p - nearest;
                float len = max(length(v), 0.0001);
                float2 n = v / len;
                float d = len - radius;

                float fall = clamp(1.0 - (length(v - float2(0.0, 2.5 * dp)) - radius + 3.0 * dp) / (13.0 * dp), 0.0, 1.0);
                float shadow = 0.20 * lift * fall * fall;
                float cover = clamp(0.5 - d, 0.0, 1.0);
                if (cover <= 0.0) return half4(0.0, 0.0, 0.0, shadow);

                // Magnified middle; towards the rim the image is squeezed until it meets the outside.
                float t = clamp(-d / (13.0 * dp), 0.0, 1.0);
                float bend = 1.0 - sqrt(max(1.0 - (1.0 - t) * (1.0 - t), 0.0));
                float2 zoomed = middle + (p - middle) / (1.0 + 0.36 * lift);
                float2 squeeze = n * bend * 3.5 * dp * lift;
                float2 lo = float2(1.0);
                float2 hi = size - 1.0;
                half4 c = scene.eval(clamp(zoomed + squeeze, lo, hi));
                if (bend * lift > 0.02) {
                    half4 red = scene.eval(clamp(zoomed + squeeze * 0.70, lo, hi));
                    half4 blue = scene.eval(clamp(zoomed + squeeze * 1.30, lo, hi));
                    // No fringe where a sample lies outside the bar, it would draw a coloured line.
                    half solid = half(smoothstep(0.97, 1.0, float(min(c.a, min(red.a, blue.a)))));
                    c.r = mix(c.r, red.r, solid);
                    c.b = mix(c.b, blue.b, solid);
                }

                // Over a video the glass is translucent. The capsule must still hide the labels under it.
                half fill = smoothstep(half(0.55), half(0.64), c.a) * (1.0 - c.a);
                c.rgb += fill * half(mix(1.0, 0.07, darkness));
                c.a += fill;

                float facing = dot(n, float2(-0.6, -0.8));
                float lit = 0.22 + 0.78 * pow(max(facing, 0.0), 1.6) + 0.45 * pow(max(-facing, 0.0), 2.0);
                float rim = smoothstep(-2.6 * dp, -0.4 * dp, d) * lit * 0.10;
                float glow = pow(1.0 - t, 3.0) * (0.03 + 0.10 * max(facing, 0.0));
                half light = half(clamp((rim + glow) * lift, 0.0, 1.0));
                c = c * (1.0 - light) + half4(light);

                c *= half(cover);
                c.a += half(shadow * (1.0 - cover));
                return c;
            }
            """;

    private final GlassSheet sheet = new GlassSheet();
    private final GlassSheet.Look look = new GlassSheet.Look();
    private final BackdropRecorder recorder = new BackdropRecorder();
    private final RenderNode lens = new RenderNode("piko-glass-lens");
    private final RuntimeShader lensShader = new RuntimeShader(LENS_SHADER);
    private final Rect lensArea = new Rect();
    private final FlatGlassRenderer softwareFallback = new FlatGlassRenderer();
    private boolean contentChanged;
    private boolean ready;

    @Override
    public boolean prepare(View bar, GlassGeometry g, boolean geometryChanged) {
        int margin = Math.round(PILL_MARGIN_DP * g.density);
        Rect area = sheet.area();
        int left = Math.max(0, (int) g.pill.left - margin);
        int top = Math.max(0, (int) g.pill.top - margin);
        int right = Math.min(g.width, (int) Math.ceil(g.pill.right) + margin);
        int bottom = Math.min(g.height, (int) Math.ceil(g.pill.bottom) + margin);
        if (area.left != left || area.top != top || area.right != right || area.bottom != bottom) {
            sheet.setArea(left, top, right, bottom);
            geometryChanged = true;
        }

        int result = recorder.update(bar, g, area, new BackdropRecorder.Target() {
            @Override
            public Canvas begin() {
                return sheet.beginBackdrop();
            }

            @Override
            public void end(Canvas canvas) {
                sheet.endBackdrop(canvas);
                sheet.showBackdrop();
            }
        });
        contentChanged = result != BackdropRecorder.UNCHANGED;
        // The change may have been the last one, so make sure that there is a next frame.
        if (result == BackdropRecorder.POSTPONED) bar.postInvalidateOnAnimation();

        if (geometryChanged || !ready) {
            look.density = g.density;
            look.glass.set(g.pill);
            look.capsule.set(g.capsule);
            look.capsuleAlpha = g.capsuleAlpha;
            look.lift = g.lift;
            look.darkness = g.pillDark;
            look.shadow = SHADOW;
            look.touchX = g.touchX;
            look.touchY = g.touchY;
            look.touchGlow = g.touchGlow;
            sheet.setLook(look);
            ready = true;
        } else if (result == BackdropRecorder.RECORDED) {
            sheet.refresh();
        }
        return false;
    }

    @Override
    public void prepareLens(ViewGroup tabs, GlassGeometry g) {
        // A layer of constant size: the stretching capsule must not make Android allocate a new one.
        float dp = g.density;
        int step = Math.round(24 * dp);
        int width = roundUp(g.capsule.width() + 2 * LENS_MARGIN_DP * dp, step);
        width = lensArea.width() >= width && lensArea.width() <= width + 2 * step ? lensArea.width() : width;
        int left = Math.round(g.capsule.centerX() - width / 2f);
        lensArea.set(left, 0, left + width, g.height);

        lens.setPosition(lensArea);
        lensShader.setFloatUniform("size", width, g.height);
        lensShader.setFloatUniform("dp", dp);
        lensShader.setFloatUniform("lens", g.capsule.left - left, g.capsule.top, g.capsule.right - left, g.capsule.bottom);
        lensShader.setFloatUniform("lift", Math.max(0f, g.lift));
        lensShader.setFloatUniform("darkness", g.pillDark);
        lens.setRenderEffect(RenderEffect.createRuntimeShaderEffect(lensShader, "scene"));
        RecordingCanvas canvas = lens.beginRecording(width, g.height);
        try {
            canvas.save();
            canvas.translate(-left, 0);
            sheet.draw(canvas);
            // Only the buttons: the bar itself would draw its glass and this lens again.
            for (int i = 0, n = tabs.getChildCount(); i < n; i++) {
                View tab = tabs.getChildAt(i);
                if (tab.getVisibility() != View.VISIBLE || tab.getRight() <= lensArea.left
                        || tab.getLeft() >= lensArea.right) continue;
                canvas.save();
                canvas.translate(tab.getLeft(), tab.getTop());
                canvas.concat(tab.getMatrix());
                tab.draw(canvas);
                canvas.restore();
            }
            canvas.restore();
        } finally {
            lens.endRecording();
        }
    }

    private static int roundUp(float value, int step) {
        return (int) Math.ceil(value / step) * step;
    }

    @Override
    public void drawLens(Canvas canvas) {
        if (canvas instanceof RecordingCanvas && canvas.isHardwareAccelerated()) {
            ((RecordingCanvas) canvas).drawRenderNode(lens);
        }
    }

    @Override
    public int contentScroll() {
        return contentChanged ? recorder.scrollDelta() : 0;
    }

    @Override
    public void draw(Canvas canvas, GlassGeometry g) {
        if (canvas instanceof RecordingCanvas && canvas.isHardwareAccelerated()) {
            sheet.draw((RecordingCanvas) canvas);
        } else {
            softwareFallback.draw(canvas, g);
        }
    }

    @Override
    public boolean contentChanged() {
        return contentChanged;
    }

    @Override
    public void release() {
        ready = false;
        lens.discardDisplayList();
        sheet.release();
        recorder.release();
    }
}
