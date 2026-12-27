/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.crimera;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import app.morphe.extension.shared.Logger;

/**
 * Haptics of the bottom bars. One-shot effects at a fixed strength, because the predefined clicks of the
 * system feel weak on some phones and cannot be made stronger. The touch vibration setting of the device
 * still decides whether they are played at all.
 */
public final class TabHaptics {
    private static final int CLICK_MS = 40;
    private static final int CLICK_AMPLITUDE = 255;
    private static final int SLIDE_MS = 20;
    private static final int SLIDE_AMPLITUDE = 210;

    private TabHaptics() {}

    /** A tab was tapped, or chosen by releasing the finger on it. */
    public static void click(Context context) {
        play(context, CLICK_MS, CLICK_AMPLITUDE, VibrationEffect.EFFECT_CLICK);
    }

    /** The finger slid onto another tab without releasing it. */
    public static void slide(Context context) {
        play(context, SLIDE_MS, SLIDE_AMPLITUDE, VibrationEffect.EFFECT_TICK);
    }

    @SuppressWarnings("deprecation")
    private static void play(Context context, int milliseconds, int amplitude, int predefined) {
        try {
            if (context == null || Settings.System.getInt(context.getContentResolver(),
                    Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return;
            Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) return;

            VibrationEffect effect = vibrator.hasAmplitudeControl() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                    ? VibrationEffect.createOneShot(milliseconds, vibrator.hasAmplitudeControl()
                            ? amplitude : VibrationEffect.DEFAULT_AMPLITUDE)
                    : VibrationEffect.createPredefined(predefined);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH));
            } else {
                vibrator.vibrate(effect, new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build());
            }
        } catch (Throwable t) {
            Logger.printException(() -> "Tab haptics: could not vibrate", t);
        }
    }
}
