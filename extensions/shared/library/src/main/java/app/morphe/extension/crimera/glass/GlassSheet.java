/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.crimera.glass;

import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;

import androidx.annotation.RequiresApi;

/**
 * One capsule of liquid glass. The content behind it is recorded as drawing commands, blurred at a reduced
 * size, and bent at the rounded edge by a shader. The edge is made by refraction alone: there is no
 * outline and no highlight around the glass.
 * <p>
 * All coordinates are those of the owner, for example the tab bar. Only the area around the glass is
 * rendered, which is what the cost on the GPU depends on.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
public final class GlassSheet {
    /** The content is blurred anyway, so a third of the resolution is enough for a ninth of the work. */
    private static final float SCALE = 1f / 3f;
    private static final float BLUR_DP = 4f;

    private static final String SHADER = """
            uniform shader backdrop;
            uniform float2 size;
            uniform float dp;
            uniform float4 glass;
            uniform float4 capsule;
            uniform float capsuleAlpha;
            uniform float darkness;
            uniform float lift;
            uniform float clear;
            uniform float shadowAmount;
            uniform float3 touch;

            // A capsule is a line segment with a radius. xy = unit vector to the outside, z = distance
            // to the edge (negative inside).
            float3 shape(float2 p, float4 r) {
                float radius = max((r.w - r.y) * 0.5, 0.001);
                float2 nearest = float2(clamp(p.x, r.x + radius, max(r.z - radius, r.x + radius)), (r.y + r.w) * 0.5);
                float2 v = p - nearest;
                float len = max(length(v), 0.0001);
                return float3(v / len, len - radius);
            }

            float luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }

            half4 main(float2 p) {
                float3 s = shape(p, glass);

                // Soft shadow, slightly below the glass.
                float fall = clamp(1.0 - (shape(p - float2(0.0, 3.0 * dp), glass).z + 4.0 * dp) / (16.0 * dp), 0.0, 1.0);
                float shadow = shadowAmount * fall * fall;
                float cover = clamp(0.5 - s.z, 0.0, 1.0);
                if (cover <= 0.0) return half4(0.0, 0.0, 0.0, half(shadow));

                // The thick rounded edge shows content from further inside, the flat middle is untouched.
                float height = glass.w - glass.y;
                float t = clamp(-s.z / (height * 0.36), 0.0, 1.0);
                float bend = 1.0 - sqrt(max(1.0 - (1.0 - t) * (1.0 - t), 0.0));
                float2 middle = (glass.xy + glass.zw) * 0.5;
                float2 at = middle + (p - middle) / (1.0 + 0.16 * clear);
                float2 shift = -s.xy * bend * height * 0.40;
                float2 hi = size - 1.0;
                float4 behind = backdrop.eval(clamp(at + shift, float2(1.0), hi));
                float3 c = behind.rgb;
                if (bend > 0.05) {
                    c.r = backdrop.eval(clamp(at + shift * 0.96, float2(1.0), hi)).r;
                    c.b = backdrop.eval(clamp(at + shift * 1.04, float2(1.0), hi)).b;
                }

                // Video in a SurfaceView lies below the window, the window only has a hole there.
                float3 darkTint = float3(0.19, 0.19, 0.205);
                c += (1.0 - behind.a) * mix(float3(1.0), darkTint, darkness);

                float l = luma(c);
                c = clamp(mix(float3(l), c, 1.35), 0.0, 1.0);

                // Tint. The minimum amount keeps the content inside a brightness range in which the icons
                // stay readable, whatever is behind the glass.
                l = luma(c);
                float3 k = shape(p, capsule);
                float inCapsule = clamp(0.5 - k.z, 0.0, 1.0) * capsuleAlpha;
                float free = max(clear, inCapsule * clamp(lift, 0.0, 1.0));
                float lightAmount = max(mix(0.30, 0.10, free), (mix(0.62, 0.54, free) - l) / max(1.0 - l, 0.001));
                float darkAmount = max(mix(0.44, 0.24, free), (l - mix(0.33, 0.40, free)) / max(l - 0.19, 0.001));
                c = mix(mix(c, float3(1.0), lightAmount), mix(c, darkTint, darkAmount), darkness);

                // The selected tab: a quiet field without an outline.
                c = mix(c, mix(c * 0.89, c + 0.11, darkness), inCapsule * (1.0 - free));

                // Thickness: light glass is a touch deeper where it curves away.
                c *= 1.0 - 0.05 * (1.0 - t) * (1.0 - t) * (1.0 - darkness);

                // The glass lights up under the finger.
                float2 away = (p - touch.xy) / (34.0 * dp);
                c += (float3(1.0) - c) * touch.z * mix(0.22, 0.10, darkness) * exp(-dot(away, away));

                c = clamp(c, 0.0, 1.0);
                float solid = mix(0.70, 1.0, behind.a);
                return half4(half3(c * cover * solid), half(cover * solid + shadow * (1.0 - cover)));
            }
            """;

    /** What the glass looks like in one frame. */
    public static final class Look {
        public float density = 1f;
        public final RectF glass = new RectF();
        /** The field behind the selected tab, and how visible it is. */
        public final RectF capsule = new RectF();
        public float capsuleAlpha;
        /** 1 while the capsule is lifted off the glass. */
        public float lift;
        /** 0 = tinted glass of a bar, 1 = clear glass of a lens. */
        public float clear;
        /** 0 = light glass for dark icons, 1 = dark glass for light icons. */
        public float darkness;
        public float shadow;
        public float touchX;
        public float touchY;
        public float touchGlow;
    }

    private final RenderNode backdrop;
    private final RenderNode sheet = new RenderNode("piko-glass");
    private final RuntimeShader shader = new RuntimeShader(SHADER);
    private final Rect area = new Rect();
    private final Rect backdropArea;
    private float blurDensity;

    public GlassSheet() {
        backdrop = new RenderNode("piko-glass-backdrop");
        backdropArea = area;
    }

    /** A second piece of glass over the same content, which is recorded only once. */
    public GlassSheet(GlassSheet sameContent) {
        backdrop = sameContent.backdrop;
        backdropArea = sameContent.area;
    }

    /** The area that is rendered: the glass and the room for its shadow. */
    public void setArea(int left, int top, int right, int bottom) {
        area.set(left, top, right, bottom);
    }

    public Rect area() {
        return area;
    }

    public boolean hasBackdrop() {
        return backdrop.hasDisplayList();
    }

    /** Starts to record the content. Draw it in the coordinates of the owner, then call endBackdrop. */
    public RecordingCanvas beginBackdrop(float density) {
        int width = Math.max(1, Math.round(area.width() * SCALE));
        int height = Math.max(1, Math.round(area.height() * SCALE));
        backdrop.setPosition(0, 0, width, height);
        backdrop.setClipToBounds(true);
        if (blurDensity != density) {
            blurDensity = density;
            float radius = BLUR_DP * density * SCALE;
            backdrop.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
        }
        RecordingCanvas canvas = backdrop.beginRecording(width, height);
        canvas.save();
        canvas.scale(SCALE, SCALE);
        canvas.translate(-area.left, -area.top);
        return canvas;
    }

    public void endBackdrop(Canvas canvas) {
        canvas.restore();
        backdrop.endRecording();
    }

    public void setLook(Look look) {
        sheet.setPosition(area);
        shader.setFloatUniform("size", area.width(), area.height());
        shader.setFloatUniform("dp", look.density);
        setRect("glass", look.glass);
        setRect("capsule", look.capsule);
        shader.setFloatUniform("capsuleAlpha", look.capsuleAlpha);
        shader.setFloatUniform("darkness", look.darkness);
        shader.setFloatUniform("lift", look.lift);
        shader.setFloatUniform("clear", look.clear);
        shader.setFloatUniform("shadowAmount", look.shadow);
        shader.setFloatUniform("touch", look.touchX - area.left, look.touchY - area.top, look.touchGlow);
        sheet.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "backdrop"));
        refresh();
    }

    /** Must follow every new recording of the content, otherwise Android keeps showing the old one. */
    public void refresh() {
        RecordingCanvas canvas = sheet.beginRecording(area.width(), area.height());
        try {
            // Android replays these commands on the window while a SurfaceView is behind it. A change that
            // is not undone here would then apply to everything that follows.
            canvas.save();
            canvas.translate(backdropArea.left - area.left, backdropArea.top - area.top);
            canvas.scale(1f / SCALE, 1f / SCALE);
            canvas.drawRenderNode(backdrop);
            canvas.restore();
        } finally {
            sheet.endRecording();
        }
    }

    public void setAlpha(float alpha) {
        sheet.setAlpha(alpha);
    }

    public void draw(RecordingCanvas canvas) {
        canvas.drawRenderNode(sheet);
    }

    public void release() {
        sheet.discardDisplayList();
        backdrop.discardDisplayList();
    }

    private void setRect(String name, RectF r) {
        shader.setFloatUniform(name, r.left - area.left, r.top - area.top, r.right - area.left, r.bottom - area.top);
    }
}
