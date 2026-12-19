package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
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
import android.widget.FrameLayout;

/**
 * macOS-style Liquid Glass volume HUD, shown over every app by {@link Guard}.
 *
 * Fire OS draws its flat gray volume bar from SystemUI before any app sees the key, so Halo
 * cannot intercept it. Instead `make deploy` turns SystemUI's volume controller off
 * ({@code settings put global systemui_volume_controller 0}, a stock Android switch that
 * SystemUI's VolumeUI watches) and this HUD reacts to the volume-changed broadcast that
 * AudioService still sends. It only shows while that switch is 0, so there are never two bars;
 * `make volume-ui-stock` or `make restore` puts the stock bar back.
 *
 * The glass is the menus' engine: a {@link FrostDrawable} with popover {@link GlassOptics},
 * panel washes and rims, plus the {@link LiquidGlass} refraction bake, fed the same 1/5-scale
 * blurred snapshot the menus use: Halo's home snapshot when Halo is in front, otherwise a
 * {@link ScreenGrab} of the app underneath. Text and glyphs flip to dark ink over bright
 * backdrops like the menus do.
 */
final class VolumeHud {
    static final String STOCK_UI_SETTING = "systemui_volume_controller";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION";
    private static final String EXTRA_STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE";
    private static final long HOLD_MS = 1700L;
    private static final long SHOW_MS = 280L;
    private static final long HIDE_MS = 280L;
    static final float CAP_W = 456f, CAP_H = 56f, TOP = 60f; // dp
    private static final float WINDOW_H = 160f; // dp: capsule + room for the overshoot

    private final Context context;
    private final AudioManager audio;
    private final PowerManager power;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final FrameLayout root;
    private final HudView view;
    private final Runnable hide = this::hide;
    private boolean attached, visible, grabbing, registered, darkInk, liveInput;
    private Bitmap backdrop;
    /** The HUD Guard is running, for HomeActivity's live glass loop. Main thread only. */
    private static VolumeHud active;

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
        GlassConfig.init(c.getSharedPreferences("halo", Context.MODE_PRIVATE));
        this.context = c;
        this.wm = wm;
        this.audio = c.getSystemService(AudioManager.class);
        this.power = c.getSystemService(PowerManager.class);
        this.root = new FrameLayout(c);
        root.setClipChildren(false);
        this.view = new HudView(c);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Ui.dp(CAP_W), Ui.dp(CAP_H), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Ui.dp(TOP);
        root.addView(view, lp);
    }

    void start() {
        if (registered) return;
        IntentFilter f = new IntentFilter(VOLUME_CHANGED);
        f.addAction(MUTE_CHANGED);
        context.registerReceiver(changes, f, null, handler);
        registered = true;
        active = this;
    }

    /**
     * From HomeActivity's live glass loop (video wallpaper): the menus' live snapshot, non-owning.
     * Keeps the visible HUD's glass moving with the video, exactly like the open menus.
     */
    static void dispatchLiveBackdrop(Bitmap live) {
        VolumeHud h = active;
        if (h != null) h.updateLiveBackdrop(live);
    }

    private void updateLiveBackdrop(Bitmap live) {
        if (!visible || liveInput || live == null || live.isRecycled()) return;
        if (!(view.getBackground() instanceof FrostDrawable)) return;
        ((FrostDrawable) view.getBackground()).updateLiveSnapshot(live);
        updateInk(live);
        view.invalidate();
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
        boolean live = HomeActivity.liveInputBehindOverlay();
        if (visible) {
            handler.removeCallbacks(hide);
            handler.postDelayed(hide, HOLD_MS);
            // Keep the glass in step with what's behind it on every press of a burst.
            if (live != liveInput) {
                applyGlass(live ? null : HomeActivity.overlayBackdrop(), live);
            } else if (!live) {
                Bitmap home = HomeActivity.overlayBackdrop();
                if (home != null) {
                    backdrop = home;
                    updateLiveBackdrop(home);
                }
            }
            return;
        }
        if (grabbing) return; // appears when the backdrop capture lands
        if (live) {
            applyGlass(null, true);
            appear();
            return;
        }
        Bitmap home = HomeActivity.overlayBackdrop();
        if (home != null || !ScreenGrab.ready()) {
            applyGlass(home, false);
            appear();
            return;
        }
        // Capture what is under the HUD before it is visible, so the HUD never sees itself.
        grabbing = true;
        ScreenGrab.grab(context, frost -> {
            grabbing = false;
            if (!attached) return;
            applyGlass(frost, false);
            appear();
        });
    }

    /**
     * Builds the menus' Liquid Glass surface from {@code snap} (screen snapshot at 1/5 scale).
     * Over live HDMI ({@code liveInput}) there is nothing to sample, so it uses the same
     * translucent live glass as InputsController's pills.
     */
    private void applyGlass(Bitmap snap, boolean liveInput) {
        this.liveInput = liveInput;
        int cl = GlassConfig.clarity();
        boolean lighter = GlassConfig.lighterMode();
        Bitmap s = (lighter || liveInput) ? null : snap;
        int washTop, washBottom;
        if (liveInput) {
            washTop = lighter ? 0xC80C1018 : 0x52121620;
            washBottom = lighter ? 0xD80A0E16 : 0x620E121C;
        } else {
            washTop = GlassConfig.panelWashTop(cl);
            washBottom = GlassConfig.panelWashBottom(cl);
        }
        GlassOptics optics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        FrostDrawable fd = new FrostDrawable(view, s, Ui.dp(CAP_H) / 2f, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), optics);
        if (s != null) fd.bakeRefractionAsync(s, optics);
        Drawable old = view.getBackground();
        view.setBackground(fd);
        if (old instanceof FrostDrawable) ((FrostDrawable) old).releaseRefracted();
        backdrop = s;
        darkInk = false;
        updateInk(s);
    }

    /** Menus' adaptive ink: dark text only over a bright sampled backdrop (never over live HDMI). */
    private void updateInk(Bitmap s) {
        boolean dark = false;
        if (s != null && !s.isRecycled() && !liveInput) {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int w = Ui.dp(CAP_W), h = Ui.dp(CAP_H);
            float luma = Glass.regionLuma(s, (dm.widthPixels - w) / 2, Ui.dp(TOP), w, h,
                    dm.widthPixels, dm.heightPixels);
            dark = Glass.isLightBackdrop(luma, darkInk);
        }
        darkInk = dark;
        view.setInk(dark);
    }

    private void appear() {
        visible = true;
        view.animate().cancel();
        view.setVisibility(View.VISIBLE);
        view.setAlpha(0f);
        view.setScaleX(0.86f);
        view.setScaleY(0.86f);
        view.setTranslationY(-Ui.dp(16));
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(SHOW_MS).setInterpolator(new OvershootInterpolator(1.3f))
                .withEndAction(null).start();
        handler.removeCallbacks(hide);
        handler.postDelayed(hide, HOLD_MS);
    }

    private void hide() {
        if (!visible) return;
        visible = false;
        view.animate().cancel();
        view.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).translationY(-Ui.dp(8))
                .setDuration(HIDE_MS).setInterpolator(new DecelerateInterpolator(1.6f))
                .withEndAction(() -> {
                    if (visible) return;
                    view.setVisibility(View.INVISIBLE);
                    // Drop the glass between bursts: the next one re-samples what's underneath.
                    Drawable bg = view.getBackground();
                    view.setBackground(null);
                    if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();
                    backdrop = null;
                })
                .start();
    }

    private boolean attach() {
        if (attached) return true;
        if (wm == null) return false;
        // Full-width window anchored at the screen origin: FrostDrawable samples the snapshot at
        // the view's position inside its window, so window origin must equal screen origin.
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, Ui.dp(WINDOW_H),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = 0;
        lp.y = 0;
        lp.windowAnimations = 0;
        lp.setTitle("HaloVolumeHud");
        try {
            view.setVisibility(View.INVISIBLE);
            wm.addView(root, lp);
            attached = true;
        } catch (RuntimeException ex) {
            attached = false;
        }
        return attached;
    }

    void release() {
        if (active == this) active = null;
        if (registered) {
            try {
                context.unregisterReceiver(changes);
            } catch (IllegalArgumentException ignored) {
            }
            registered = false;
        }
        handler.removeCallbacks(hide);
        view.stop();
        Drawable bg = view.getBackground();
        view.setBackground(null);
        if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();
        backdrop = null;
        if (attached && wm != null) {
            try {
                wm.removeViewImmediate(root);
            } catch (RuntimeException ignored) {
            }
        }
        attached = false;
        visible = false;
        grabbing = false;
    }

    /** Capsule content over the glass: speaker glyph, liquid track, level. Allocation-free onDraw. */
    static final class HudView extends View {
        private static final int LIGHT = 0xFFFFFFFF, DARK = 0xE6141418;

        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        private int ink = LIGHT;
        private ValueAnimator anim;

        HudView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_HARDWARE, null);
            trackRim.setStyle(Paint.Style.STROKE);
            trackRim.setStrokeWidth(Math.max(1, Ui.dp(0.75f)));
            wave.setStyle(Paint.Style.STROKE);
            wave.setStrokeCap(Paint.Cap.ROUND);
            wave.setStrokeWidth(Ui.dp(2.6f));
            text.setTypeface(Ui.font(600));
            text.setTextSize(Ui.dp(22));
            text.setTextAlign(Paint.Align.RIGHT);
            text.setFontFeatureSettings("tnum");
            setInk(false);
        }

        /** Menus' adaptive ink: near-black over bright glass, white otherwise. */
        void setInk(boolean dark) {
            ink = dark ? DARK : LIGHT;
            track.setColor(dark ? 0x26000000 : 0x38FFFFFF);
            trackRim.setColor(dark ? 0x1F141418 : 0x2EFFFFFF);
            fill.setColor(ink);
            glyph.setColor(ink);
            wave.setColor(ink);
            text.setColor(ink);
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            float cy = h / 2f;
            float th = Ui.dp(8);
            trackR.set(Ui.dp(74), cy - th / 2f, w - Ui.dp(74), cy + th / 2f);
            // Speaker body: a small box plus a flared cone, centred at (sx, cy).
            float sx = Ui.dp(30), u = Ui.dp(1);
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
            float tr = trackR.height() / 2f;
            c.drawRoundRect(trackR, tr, tr, track);
            c.drawRoundRect(trackR, tr, tr, trackRim);
            if (shown > 0.001f) {
                float right = trackR.left + Math.max(trackR.height(), trackR.width() * shown);
                fillR.set(trackR.left, trackR.top, right, trackR.bottom);
                fill.setAlpha(muted ? 0x66 : Color.alpha(ink));
                c.drawRoundRect(fillR, tr, tr, fill);
            }

            float cy = getHeight() / 2f, sx = Ui.dp(30), u = Ui.dp(1);
            glyph.setAlpha(muted ? 0x99 : Color.alpha(ink));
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
                    wave.setAlpha(i < waves ? Color.alpha(ink) : 0x40);
                    c.drawArc(arc, -48, 96, false, wave);
                }
            }

            float baseline = cy - (text.descent() + text.ascent()) / 2f;
            c.drawText(digits, 0, digitCount, getWidth() - Ui.dp(26), baseline, text);
        }
    }
}
