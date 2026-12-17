package com.halo.tvhome;

import android.view.Choreographer;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * Analytical damped-spring physics and idle-free Choreographer animation controller
 * ported from bilalgursen/liquid-glass.
 */
final class GlassSpring {
    private static final float PULSE_HOLD_SEC = 0.16f;
    private static final float PRESS_SCALE_BUMP = 0.04f;
    private static final float NUDGE_KICK_OMEGA_SCALE = 1.45f;

    /** Spring state (position and velocity). */
    static final class State {
        float x;
        float v;

        State() {}

        State(float x) {
            this.x = x;
        }

        void snap(float target) {
            x = target;
            v = 0f;
        }
    }

    /** Spring specification: natural frequency omega (rad/s) and damping ratio zeta. */
    static final class Spec {
        final float omega;
        final float zeta;

        Spec(float omega, float zeta) {
            this.omega = omega;
            this.zeta = zeta;
        }

        static Spec fromDurationBounce(float durationSec, float bounce) {
            float z = clamp(1f - bounce, 0.05f, 1f);
            float w = (float) (2.0 * Math.PI / Math.max(durationSec, 0.01f));
            return new Spec(w, z);
        }
    }

    static final Spec PRESS = new Spec(16f, 0.60f);
    static final Spec HOVER_X = new Spec(17f, 0.42f);
    static final Spec HOVER_Y = new Spec(12f, 0.34f);
    static final Spec SLIDE = new Spec(14f, 0.75f);
    static final Spec DROPLET_OUT = new Spec(5f, 0.72f);
    static final Spec DROPLET_IN = new Spec(13f, 0.70f);
    static final Spec BUD_BODY = new Spec(9f, 0.60f);
    static final Spec PULL_RELEASE = Spec.fromDurationBounce(0.50f, 0.42f);
    static final Spec LIGHT_RISE = Spec.fromDurationBounce(0.24f, 0.20f);
    static final Spec LIGHT_FADE = Spec.fromDurationBounce(0.42f, 0.0f);
    static final Spec MENU_OPEN = Spec.fromDurationBounce(0.94f, 0.18f);
    static final Spec MENU_CLOSE = Spec.fromDurationBounce(0.56f, 0.10f);

    static final Spec GLOW_RISE = new Spec(60f, 1.0f);
    static final Spec GLOW_FADE = new Spec(5.5f, 1.0f);

    /**
     * Advances a damped spring by {@code dt} seconds toward {@code target}.
     * Returns {@code true} while still moving, {@code false} once settled.
     */
    static boolean step(State s, float target, Spec spec, float dt) {
        dt = clamp(dt, 0f, 0.05f);
        double d = s.x - target;
        double omega = Math.max(1e-4, spec.omega);
        double zeta = Math.max(0.0, spec.zeta);
        if (zeta > 0.9995) {
            double b = s.v + omega * d;
            double e = Math.exp(-omega * dt);
            s.x = (float) (target + (d + b * dt) * e);
            s.v = (float) ((s.v - omega * b * dt) * e);
        } else {
            double wd = omega * Math.sqrt(1.0 - zeta * zeta);
            double b = (s.v + zeta * omega * d) / wd;
            double e = Math.exp(-zeta * omega * dt);
            double cos = Math.cos(wd * dt);
            double sin = Math.sin(wd * dt);
            double x = (d * cos + b * sin) * e;
            s.x = (float) (target + x);
            s.v = (float) (e * wd * (b * cos - d * sin) - zeta * omega * x);
        }
        float scale = Math.max(1f, Math.abs(target));
        boolean settled = Math.abs(s.x - target) < 5e-4f * scale && Math.abs(s.v) < 0.005f * scale;
        if (settled) {
            s.x = target;
            s.v = 0f;
        }
        return !settled;
    }

    /** Rubber-band curve: near 1:1 for short pulls, asymptotically bounded by {@code limit}. */
    static float rubberBand(float offset, float limit, float resistance) {
        if (!(limit > 0f) || offset == 0f) return 0f;
        return Math.signum(offset) * limit * (1f - 1f / ((Math.abs(offset) * resistance) / limit + 1f));
    }

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** Hermite smoothstep between {@code a} and {@code b}. */
    static float smooth(float a, float b, float v) {
        if (b == a) return v >= b ? 1f : 0f;
        float t = clamp((v - a) / (b - a), 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    /** Per-frame callback receiving current spring-driven scale, press, glow, and focus light. */
    interface FrameListener {
        void onFrame(float scaleX, float scaleY, float press, float glow, float light);
    }

    /**
     * Drives out-of-phase liquid wobble, press pulse, glow flash, focus light, and directional
     * rubber-band nudges/tugs on a {@link View}, stopping Choreographer immediately once settled.
     */
    static final class WobbleController implements Choreographer.FrameCallback, View.OnAttachStateChangeListener {
        private static final WeakHashMap<View, WobbleController> CONTROLLERS = new WeakHashMap<>();

        private final WeakReference<View> viewRef;
        private final float hoverScale;
        private final float liftPx;
        private final FrameListener listener;

        private final State growX = new State();
        private final State growY = new State();
        private final State press = new State();
        private final State glow = new State();
        private final State light = new State();
        private final State tx = new State();
        private final State ty = new State();

        private boolean focused;
        private float pressHold;
        private float glowHold;
        private boolean nudgeActive;
        private boolean attached;
        private boolean running;
        private boolean detached;
        private long lastFrameNanos;

        private WobbleController(View v, float hoverScale, float liftDp, FrameListener listener) {
            this.viewRef = new WeakReference<>(v);
            this.hoverScale = hoverScale;
            this.liftPx = liftDp * v.getResources().getDisplayMetrics().density;
            this.listener = listener;
            this.attached = v.isAttachedToWindow();
            v.addOnAttachStateChangeListener(this);
        }

        static WobbleController attach(View v, float hoverScale, float liftDp, FrameListener listener) {
            if (v == null) return null;
            WobbleController prev = CONTROLLERS.get(v);
            if (prev != null) {
                prev.detach();
            }
            WobbleController next = new WobbleController(v, hoverScale, liftDp, listener);
            CONTROLLERS.put(v, next);
            return next;
        }

        static WobbleController get(View v) {
            return v != null ? CONTROLLERS.get(v) : null;
        }

        private static boolean reducedMotion() {
            return GlassConfig.lighterMode() || !GlassConfig.springPhysics();
        }

        void setFocused(boolean focused) {
            if (detached) return;
            this.focused = focused;
            if (reducedMotion()) {
                snapAll();
                return;
            }
            ensureRunning();
        }

        void pulsePress() {
            if (detached) return;
            if (reducedMotion()) {
                snapAll();
                return;
            }
            pressHold = PULSE_HOLD_SEC;
            glowHold = PULSE_HOLD_SEC;
            if (focused) {
                growX.v += 3.5f;
                growY.v += 2.8f;
            }
            ensureRunning();
        }

        void kickNudge(float dxPx, float dyPx) {
            if (detached) return;
            if (reducedMotion()) {
                tx.snap(0f);
                ty.snap(0f);
                nudgeActive = false;
                View v = viewRef.get();
                if (v != null) {
                    v.setTranslationX(0f);
                    v.setTranslationY(0f);
                }
                return;
            }
            float kick = PULL_RELEASE.omega * NUDGE_KICK_OMEGA_SCALE;
            tx.v += dxPx * kick;
            ty.v += dyPx * kick;
            nudgeActive = true;
            ensureRunning();
        }

        void setTug(float dxPx, float dyPx) {
            if (detached) return;
            if (reducedMotion()) {
                tx.snap(0f);
                ty.snap(0f);
                nudgeActive = false;
                View v = viewRef.get();
                if (v != null) {
                    v.setTranslationX(0f);
                    v.setTranslationY(0f);
                }
                return;
            }
            tx.x = dxPx;
            ty.x = dyPx;
            nudgeActive = true;
            ensureRunning();
        }

        void detach() {
            if (detached) return;
            detached = true;
            stopChoreographer();
            View v = viewRef.get();
            if (v != null) {
                v.removeOnAttachStateChangeListener(this);
                if (CONTROLLERS.get(v) == this) {
                    CONTROLLERS.remove(v);
                }
            }
        }

        private void stopChoreographer() {
            if (running) {
                Choreographer.getInstance().removeFrameCallback(this);
                running = false;
            }
            lastFrameNanos = 0L;
        }

        private void ensureRunning() {
            if (detached || !attached || running) return;
            running = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }

        private boolean hasActiveWork() {
            float target = focused ? 1f : 0f;
            return growX.x != target || growX.v != 0f
                    || growY.x != target || growY.v != 0f
                    || light.x != target || light.v != 0f
                    || press.x != 0f || press.v != 0f || pressHold > 0f
                    || glow.x != 0f || glow.v != 0f || glowHold > 0f
                    || tx.x != 0f || tx.v != 0f
                    || ty.x != 0f || ty.v != 0f
                    || nudgeActive;
        }

        private void snapAll() {
            stopChoreographer();
            float target = focused ? 1f : 0f;
            growX.snap(target);
            growY.snap(target);
            light.snap(target);
            press.snap(0f);
            glow.snap(0f);
            tx.snap(0f);
            ty.snap(0f);
            pressHold = 0f;
            glowHold = 0f;
            View v = viewRef.get();
            if (v != null) {
                applyToView(v);
            }
            nudgeActive = false;
        }

        private void applyToView(View v) {
            float hoverDelta = hoverScale - 1f;
            float sx = 1f + hoverDelta * growX.x + PRESS_SCALE_BUMP * press.x;
            float sy = 1f + hoverDelta * growY.x + PRESS_SCALE_BUMP * press.x;
            v.setScaleX(sx);
            v.setScaleY(sy);
            if (liftPx != 0f) {
                v.setTranslationZ(liftPx * light.x);
            }
            if (nudgeActive) {
                v.setTranslationX(tx.x);
                v.setTranslationY(ty.x);
            }
            if (listener != null) {
                listener.onFrame(sx, sy, press.x, glow.x, light.x);
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            running = false;
            View v = viewRef.get();
            if (detached || v == null) {
                lastFrameNanos = 0L;
                return;
            }
            if (reducedMotion()) {
                snapAll();
                return;
            }
            float dt = lastFrameNanos == 0L ? (1f / 60f) : (frameTimeNanos - lastFrameNanos) * 1e-9f;
            lastFrameNanos = frameTimeNanos;
            dt = clamp(dt, 0f, 0.05f);

            float hoverTarget = focused ? 1f : 0f;
            boolean moving = step(growX, hoverTarget, HOVER_X, dt);
            moving |= step(growY, hoverTarget, HOVER_Y, dt);
            moving |= step(light, hoverTarget, focused ? LIGHT_RISE : LIGHT_FADE, dt);

            boolean pressHolding = pressHold > 0f;
            if (pressHolding) pressHold = Math.max(0f, pressHold - dt);
            moving |= step(press, pressHolding ? 1f : 0f, PRESS, dt);
            moving |= pressHolding;

            boolean glowHolding = glowHold > 0f;
            if (glowHolding) glowHold = Math.max(0f, glowHold - dt);
            moving |= step(glow, glowHolding ? 1f : 0f, glowHolding ? GLOW_RISE : GLOW_FADE, dt);
            moving |= glowHolding;

            boolean txMoving = step(tx, 0f, PULL_RELEASE, dt);
            boolean tyMoving = step(ty, 0f, PULL_RELEASE, dt);
            moving |= txMoving || tyMoving;

            applyToView(v);
            if (!txMoving && !tyMoving && nudgeActive) {
                nudgeActive = false;
            }

            if (moving && attached && !detached) {
                running = true;
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                lastFrameNanos = 0L;
            }
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            attached = true;
            if (detached) return;
            if (reducedMotion()) {
                snapAll();
            } else if (hasActiveWork()) {
                ensureRunning();
            }
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            attached = false;
            stopChoreographer();
        }
    }

    private GlassSpring() {}
}
