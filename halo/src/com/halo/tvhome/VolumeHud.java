package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * macOS-style Liquid Glass volume HUD, shown over every app by {@link Guard}.
 *
 * Fire OS draws its flat gray volume bar from SystemUI before any app sees the key, so Halo
 * cannot intercept it. Instead `make deploy` turns SystemUI's volume controller off
 * ({@code settings put global systemui_volume_controller 0}, a stock Android switch that
 * SystemUI's VolumeUI watches) and this HUD reacts to the volume-changed broadcast that
 * AudioService still sends. It only shows while that switch is 0, so there are never two bars;
 * `make restore` (or {@code make volume-ui-stock}) puts the stock bar back.
 *
 * The capsule lives in a TYPE_ACCESSIBILITY_OVERLAY window, so it draws over every app with no
 * extra permission. Everything is drawn by one view with preallocated paints and paths.
 */
final class VolumeHud {
    static final String STOCK_UI_SETTING = "systemui_volume_controller";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION";
    private static final String EXTRA_STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE";
    private static final long HOLD_MS = 1700L;
    private static final long SHOW_MS = 260L;
    private static final long HIDE_MS = 280L;

    private final Context context;
    private final AudioManager audio;
    private final PowerManager power;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HudView view;
    private final Runnable hide = this::hide;
    private boolean attached, visible, registered;

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int stream = i.getIntExtra(EXTRA_STREAM, -1);
            if (stream != AudioManager.STREAM_MUSIC) return;
            if (!stockUiOff()) return;
            if (power != null && !power.isInteractive()) return;
            show();
        }
    };

    VolumeHud(Context c, WindowManager wm) {
        Ui.init(c);
        this.context = c;
        this.wm = wm;
        this.audio = c.getSystemService(AudioManager.class);
        this.power = c.getSystemService(PowerManager.class);
        this.view = new HudView(c);
    }

    void start() {
        if (registered) return;
        IntentFilter f = new IntentFilter(VOLUME_CHANGED);
        f.addAction(MUTE_CHANGED);
        context.registerReceiver(changes, f, null, handler);
        registered = true;
    }

    /** True when SystemUI's own volume bar is switched off, i.e. Halo should draw one. */
    private boolean stockUiOff() {
        return Settings.Global.getInt(context.getContentResolver(), STOCK_UI_SETTING, 1) == 0;
    }

    private void show() {
        int max = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        boolean muted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
        if (!attach()) return;
        view.setLevel(cur, max, muted, visible);
        handler.removeCallbacks(hide);
        if (!visible) {
            visible = true;
            view.animate().cancel();
            view.setVisibility(View.VISIBLE);
            view.setAlpha(0f);
            view.setScaleX(0.88f);
            view.setScaleY(0.88f);
            view.setTranslationY(-Ui.dp(14));
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setDuration(SHOW_MS).setInterpolator(new OvershootInterpolator(1.4f))
                    .withEndAction(null).start();
        }
        handler.postDelayed(hide, HOLD_MS);
    }

    private void hide() {
        if (!visible) return;
        visible = false;
        view.animate().cancel();
        view.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).translationY(-Ui.dp(8))
                .setDuration(HIDE_MS).setInterpolator(new DecelerateInterpolator(1.6f))
                .withEndAction(() -> { if (!visible) view.setVisibility(View.INVISIBLE); })
                .start();
    }

    private boolean attach() {
        if (attached) return true;
        if (wm == null) return false;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                HudView.W, HudView.H,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = Ui.dp(40);
        lp.windowAnimations = 0;
        lp.setTitle("HaloVolumeHud");
        try {
            view.setVisibility(View.INVISIBLE);
            wm.addView(view, lp);
            attached = true;
        } catch (RuntimeException ex) {
            attached = false;
        }
        return attached;
    }

    void release() {
        if (registered) {
            try {
                context.unregisterReceiver(changes);
            } catch (IllegalArgumentException ignored) {
            }
            registered = false;
        }
        handler.removeCallbacks(hide);
        view.stop();
        if (attached && wm != null) {
            try {
                wm.removeViewImmediate(view);
            } catch (RuntimeException ignored) {
            }
        }
        attached = false;
        visible = false;
    }

    /** Glass capsule: speaker glyph, liquid track, level. Allocation-free onDraw. */
    static final class HudView extends View {
        static final int W = Ui.dp(500), H = Ui.dp(96);
        private static final float PAD = 22f; // dp of transparent margin so overshoot never clips

        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillSheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final LiquidGlassDrawable glass;
        private final RectF capsule = new RectF();
        private final RectF trackR = new RectF();
        private final RectF fillR = new RectF();
        private final RectF arc = new RectF();
        private final Path speaker = new Path();
        private final Path slash = new Path();
        private final char[] digits = new char[4];
        private int digitCount;
        private float shown; // animated 0..1 level
        private float target;
        private boolean muted;
        private ValueAnimator anim;

        HudView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_HARDWARE, null);
            glass = new LiquidGlassDrawable(Ui.dp(26),
                    0xB4262A30, 0x9C16181C,          // smoky glass body, a touch lighter on top
                    0xC8FFFFFF, 0x30FFFFFF, 0x78FFFFFF, // bright top-left rim, soft bottom-right
                    true, true);
            track.setColor(0x33FFFFFF);
            trackRim.setStyle(Paint.Style.STROKE);
            trackRim.setStrokeWidth(Math.max(1, Ui.dp(0.75f)));
            trackRim.setColor(0x2EFFFFFF);
            fill.setColor(0xFFFFFFFF);
            fillSheen.setColor(0x00FFFFFF);
            glyph.setColor(0xFFFFFFFF);
            wave.setColor(0xFFFFFFFF);
            wave.setStyle(Paint.Style.STROKE);
            wave.setStrokeCap(Paint.Cap.ROUND);
            wave.setStrokeWidth(Ui.dp(2.6f));
            text.setColor(0xF2FFFFFF);
            text.setTypeface(Ui.font(600));
            text.setTextSize(Ui.dp(22));
            text.setTextAlign(Paint.Align.RIGHT);
            text.setFontFeatureSettings("tnum");
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            float pad = Ui.dp(PAD);
            capsule.set(pad, pad, w - pad, h - pad);
            glass.setBounds((int) capsule.left, (int) capsule.top,
                    (int) capsule.right, (int) capsule.bottom);
            float cy = capsule.centerY();
            float th = Ui.dp(9);
            trackR.set(capsule.left + Ui.dp(78), cy - th / 2f,
                    capsule.right - Ui.dp(76), cy + th / 2f);
            fillSheen.setShader(new LinearGradient(0, trackR.top, 0, trackR.bottom,
                    0x00FFFFFF, 0x40000000, Shader.TileMode.CLAMP));
            // Speaker body: a small box plus a flared cone, centred at (sx, cy).
            float sx = capsule.left + Ui.dp(30), u = Ui.dp(1);
            speaker.reset();
            speaker.moveTo(sx - 9 * u, cy - 5 * u);
            speaker.lineTo(sx - 4 * u, cy - 5 * u);
            speaker.lineTo(sx + 3 * u, cy - 11 * u);
            speaker.lineTo(sx + 3 * u, cy + 11 * u);
            speaker.lineTo(sx - 4 * u, cy + 5 * u);
            speaker.lineTo(sx - 9 * u, cy + 5 * u);
            speaker.close();
            slash.reset();
            slash.moveTo(sx + 9 * u, cy - 6 * u);
            slash.lineTo(sx + 21 * u, cy + 6 * u);
            slash.moveTo(sx + 21 * u, cy - 6 * u);
            slash.lineTo(sx + 9 * u, cy + 6 * u);
        }

        void setLevel(int cur, int max, boolean mute, boolean animate) {
            muted = mute || cur == 0;
            target = mute ? 0f : cur / (float) max;
            int v = mute ? 0 : Math.round(100f * cur / max);
            digitCount = 0;
            if (v >= 100) digits[digitCount++] = '1';
            if (v >= 10) digits[digitCount++] = (char) ('0' + (v / 10) % 10);
            digits[digitCount++] = (char) ('0' + v % 10);
            if (anim != null) anim.cancel();
            if (!animate) {
                shown = target;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(shown, target);
            anim.setDuration(170L);
            anim.setInterpolator(new DecelerateInterpolator(1.8f));
            anim.addUpdateListener(a -> {
                shown = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        void stop() {
            if (anim != null) anim.cancel();
            animate().cancel();
        }

        @Override
        protected void onDraw(Canvas c) {
            glass.draw(c);

            float tr = trackR.height() / 2f;
            c.drawRoundRect(trackR, tr, tr, track);
            c.drawRoundRect(trackR, tr, tr, trackRim);
            if (shown > 0.001f) {
                float right = trackR.left + Math.max(trackR.height(), trackR.width() * shown);
                fillR.set(trackR.left, trackR.top, right, trackR.bottom);
                fill.setAlpha(muted ? 0x66 : 0xFF);
                c.drawRoundRect(fillR, tr, tr, fill);
                c.drawRoundRect(fillR, tr, tr, fillSheen);
            }

            float cy = capsule.centerY(), sx = capsule.left + Ui.dp(30), u = Ui.dp(1);
            glyph.setAlpha(muted ? 0x99 : 0xFF);
            c.drawPath(speaker, glyph);
            if (muted) {
                wave.setAlpha(0x99);
                c.drawPath(slash, wave);
            } else {
                // One to three sound waves, filling in as the level rises.
                int waves = shown < 0.34f ? 1 : shown < 0.67f ? 2 : 3;
                for (int i = 0; i < 3; i++) {
                    float rad = (8 + i * 6) * u;
                    arc.set(sx + 3 * u - rad, cy - rad, sx + 3 * u + rad, cy + rad);
                    wave.setAlpha(i < waves ? 0xFF : 0x40);
                    c.drawArc(arc, -48, 96, false, wave);
                }
            }

            float baseline = cy - (text.descent() + text.ascent()) / 2f;
            c.drawText(digits, 0, digitCount, capsule.right - Ui.dp(26), baseline, text);
        }
    }
}
