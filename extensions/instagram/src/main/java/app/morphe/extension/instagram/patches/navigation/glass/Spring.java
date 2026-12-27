/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

/**
 * A damped spring. Changing the target keeps the current position and speed, so an interrupted
 * animation simply bends towards its new goal.
 */
final class Spring {
    private static final float MAX_STEP = 0.004f;

    float value;
    float velocity;
    float target;
    private float stiffness;
    private float dampingRatio;
    private final float restDistance;

    Spring(float stiffness, float dampingRatio, float restDistance) {
        tune(stiffness, dampingRatio);
        this.restDistance = restDistance;
    }

    /** A damping ratio of 1 stops without overshoot, lower values swing past the target. */
    void tune(float stiffness, float dampingRatio) {
        this.stiffness = stiffness;
        this.dampingRatio = dampingRatio;
    }

    void snap(float to) {
        value = target = to;
        velocity = 0f;
    }

    /** @return true while the spring is still moving. */
    boolean step(float seconds) {
        if (isResting()) {
            snap(target);
            return false;
        }
        float damping = 2f * dampingRatio * (float) Math.sqrt(stiffness);
        while (seconds > 0f) {
            float dt = Math.min(seconds, MAX_STEP);
            velocity += (stiffness * (target - value) - damping * velocity) * dt;
            value += velocity * dt;
            seconds -= dt;
        }
        return true;
    }

    boolean isResting() {
        return Math.abs(target - value) < restDistance && Math.abs(velocity) < restDistance * 20f;
    }
}
