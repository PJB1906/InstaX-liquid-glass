/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.crimera;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import app.morphe.extension.shared.Logger;

/**
 * Asks Android to run the display at its highest refresh rate while the app is open. Many phones run apps
 * at 60 Hz otherwise. The limit in the display settings and the battery saver still apply.
 */
@SuppressWarnings("unused")
public final class DisplayRefreshRate {
    private static boolean registered;
    /** The mode that the windows of the app ask for, 0 before the first one was opened. */
    private static int fastestMode;

    private DisplayRefreshRate() {}

    /** Called when the app starts. */
    public static synchronized void initialize(Context context) {
        if (registered || !(context instanceof Application)) return;
        registered = true;
        ((Application) context).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle state) {
                apply(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            // Again, in case that the app has replaced the attributes or the display has changed.
            @Override
            public void onActivityResumed(Activity activity) {
                apply(activity);
            }

            @Override
            public void onActivityPaused(Activity activity) {
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle state) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
            }
        });
    }

    /** X resets the preferred mode of its windows. @return the mode to use in place of the wanted one. */
    public static int mode(int wanted) {
        return fastestMode != 0 ? fastestMode : wanted;
    }

    /** Follows {@link #mode}: a preferred rate would compete with the preferred mode. */
    public static float rate(float wanted) {
        return fastestMode != 0 ? 0f : wanted;
    }

    private static void apply(Activity activity) {
        try {
            Window window = activity.getWindow();
            Display display = activity.getWindowManager().getDefaultDisplay();
            if (window == null || display == null) return;

            Display.Mode fastest = display.getMode();
            int width = fastest.getPhysicalWidth();
            int height = fastest.getPhysicalHeight();
            for (Display.Mode mode : display.getSupportedModes()) {
                // Another resolution would make the screen flicker.
                if (mode.getPhysicalWidth() == width && mode.getPhysicalHeight() == height
                        && mode.getRefreshRate() > fastest.getRefreshRate() + 0.5f) fastest = mode;
            }
            fastestMode = fastest.getModeId();
            // Android 15 otherwise lowers the rate for slow movements.
            if (Build.VERSION.SDK_INT >= 35) window.setFrameRatePowerSavingsBalanced(false);

            WindowManager.LayoutParams attributes = window.getAttributes();
            if (attributes.preferredDisplayModeId == fastestMode) return;
            attributes.preferredDisplayModeId = fastestMode;
            window.setAttributes(attributes);
        } catch (Exception e) {
            Logger.printException(() -> "Could not set the refresh rate", e);
        }
    }
}
