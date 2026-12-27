/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

import android.graphics.RectF;

/**
 * Everything a renderer needs to draw one frame of the bar, in pixels of the bar's own coordinates.
 * All shapes are capsules: rectangles whose corner radius is half of their height.
 */
final class GlassGeometry {
    int width;
    int height;
    float density = 1f;
    /** Scale of the bar view on screen. The backdrop is recorded with its inverse, so it stays in place. */
    float scale = 1f;

    /** The pill that holds the tabs. Empty when it is not on screen. */
    final RectF pill = new RectF();
    /** The shared capsule behind the selected tab. */
    final RectF capsule = new RectF();
    /** 0 = no tab selected, 1 = fully visible. */
    float capsuleAlpha;

    /** 0 = resting, 1 = the capsule is lifted off the glass and magnifies what is under it. */
    float lift;
    /** Where the finger is, and how strongly the glass lights up there. */
    float touchX;
    float touchY;
    float touchGlow;

    /** 0 = light glass with dark labels, 1 = dark glass with light labels. */
    float pillDark;

    void set(GlassGeometry o) {
        width = o.width;
        height = o.height;
        density = o.density;
        scale = o.scale;
        pill.set(o.pill);
        capsule.set(o.capsule);
        capsuleAlpha = o.capsuleAlpha;
        lift = o.lift;
        touchX = o.touchX;
        touchY = o.touchY;
        touchGlow = o.touchGlow;
        pillDark = o.pillDark;
    }

    boolean sameAs(GlassGeometry o) {
        return width == o.width && height == o.height && density == o.density
                && pill.equals(o.pill) && capsule.equals(o.capsule)
                && capsuleAlpha == o.capsuleAlpha
                && lift == o.lift && touchX == o.touchX && touchY == o.touchY && touchGlow == o.touchGlow
                && pillDark == o.pillDark && scale == o.scale;
    }
}
