package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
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
import android.os.SystemClock;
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
    private static final String EXTRA_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE";
    private static final String EXTRA_PREV_VALUE = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE";
    private static final String EXTRA_MUTED = "android.media.EXTRA_STREAM_VOLUME_MUTED";
    /** A held key fires VOLUME_CHANGED many times a second: run show() at most once per ~2 frames. */
    private static final long COALESCE_MS = 32L;
    /** While visible, refresh the glass from the 10 Hz live feed at most this often. */
    private static final long LIVE_GLASS_MS = 250L;
    /** No refraction re-bake while level changes are still streaming in (held key). */
    private static final long LIVE_QUIET_MS = 150L;
    private static final long LIVE_INK_MS = 500L;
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
    private final Runnable hideEnd = this::onHidden;
    private final Runnable flush = this::flush;
    private final OvershootInterpolator appearCurve = new OvershootInterpolator(1.3f);
    private final DecelerateInterpolator hideCurve = new DecelerateInterpolator(1.6f);
    private final VolumeTick tick;
    private boolean attached, visible, grabbing, registered, darkInk, liveInput;
    private Bitmap backdrop;

    // Coalesced broadcast state (main thread only).
    private boolean flushPosted, stockOff, muted, muteDirty = true;
    private long lastShowAt = -COALESCE_MS, lastVolChangeAt;
    private int pendingLevel = -1, lastLevel = -1, maxVol;

    // Throttled live backdrop (main thread only).
    private long lastLiveAt, lastInkAt;
    private boolean liveDeferred;
    /**
     * HUD-owned copy of the live frame. HomeActivity double-buffers its live feed and overwrites the
     * back buffer with a raw (unblurred) frame every tick; since the HUD skips ticks, it must not keep
     * a reference to the feed's buffers, so it samples from its own stable copy instead.
     */
    private Bitmap liveCopy;
    private int[] livePixels;

    private final ContentObserver stockObserver = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            stockOff = readStockUiOff();
        }
    };
    /** The HUD Guard is running, for HomeActivity's live glass loop. Main thread only. */
    private static VolumeHud active;

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int stream = i.getIntExtra(EXTRA_STREAM, -1);
            if (stream != AudioManager.STREAM_MUSIC) return;
            if (MUTE_CHANGED.equals(i.getAction())) {
                if (i.hasExtra(EXTRA_MUTED)) {
                    muted = i.getBooleanExtra(EXTRA_MUTED, false);
                    muteDirty = false;
                } else {
                    muteDirty = true;
                }
            } else {
                // First change of a new burst: take direction from the broadcast's previous
                // level, since lastLevel may be stale if earlier changes happened while hidden.
                if (!visible && !grabbing && pendingLevel < 0) {
                    int prev = i.getIntExtra(EXTRA_PREV_VALUE, -1);
                    if (prev >= 0) lastLevel = prev;
                }
                pendingLevel = i.getIntExtra(EXTRA_VALUE, -1);
                lastVolChangeAt = SystemClock.uptimeMillis();
            }
            if (flushPosted) return;
            flushPosted = true;
            long wait = lastShowAt + COALESCE_MS - SystemClock.uptimeMillis();
            handler.postDelayed(flush, Math.max(0L, wait));
        }
    };

    VolumeHud(Context c, WindowManager wm) {
        Ui.init(c);
        GlassConfig.init(c.getSharedPreferences("halo", Context.MODE_PRIVATE));
        this.context = c;
        this.wm = wm;
        this.audio = c.getSystemService(AudioManager.class);
        this.power = c.getSystemService(PowerManager.class);
        this.tick = new VolumeTick(c);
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
        stockOff = readStockUiOff();
        try {
            context.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(STOCK_UI_SETTING), false, stockObserver);
        } catch (RuntimeException ignored) {
        }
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

    /**
     * Throttled: the refraction re-bake runs at most every {@link #LIVE_GLASS_MS} and never while a
     * held key is still streaming level changes, so a hold cannot stack bakes on the main thread.
     * The first tick after the hold ends always refreshes the glass.
     */
    private void updateLiveBackdrop(Bitmap live) {
        if (!visible || liveInput || live == null || live.isRecycled()) return;
        if (!(view.getBackground() instanceof FrostDrawable)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastVolChangeAt < LIVE_QUIET_MS) {
            liveDeferred = true;
            return;
        }
        if (!liveDeferred && now - lastLiveAt < LIVE_GLASS_MS) return;
        Bitmap snap = copyLive(live);
        if (snap == null) return;
        ((FrostDrawable) view.getBackground()).updateLiveSnapshot(snap);
        lastLiveAt = now;
        if (liveDeferred || now - lastInkAt >= LIVE_INK_MS) {
            updateInk(snap);
            lastInkAt = now;
        }
        liveDeferred = false;
        view.invalidate();
    }

    /** Copies the live frame into the HUD-owned buffer (reused; reallocated only on size change). */
    private Bitmap copyLive(Bitmap live) {
        int w = live.getWidth(), h = live.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (liveCopy == null || liveCopy.isRecycled() || liveCopy.getWidth() != w || liveCopy.getHeight() != h) {
            // Never recycle the old buffer here: the glass may still be drawing from it. GC frees it.
            try {
                liveCopy = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                livePixels = new int[w * h];
            } catch (RuntimeException | OutOfMemoryError e) {
                liveCopy = null;
                livePixels = null;
                return null;
            }
        }
        try {
            live.getPixels(livePixels, 0, w, 0, 0, w, h);
            liveCopy.setPixels(livePixels, 0, w, 0, 0, w, h);
        } catch (RuntimeException e) {
            return null;
        }
        return liveCopy;
    }

    /** True when SystemUI's own volume bar is switched off, i.e. Halo should draw one. */
    private boolean readStockUiOff() {
        try {
            return Settings.Global.getInt(context.getContentResolver(), STOCK_UI_SETTING, 1) == 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Coalesced broadcast handler: at most one show() per {@link #COALESCE_MS}. */
    private void flush() {
        flushPosted = false;
        lastShowAt = SystemClock.uptimeMillis();
        show();
    }

    private int maxVolume() {
        if (maxVol <= 0) maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return Math.max(1, maxVol);
    }

    private void show() {
        int level = pendingLevel;
        pendingLevel = -1;
        if (!stockOff) return;
        boolean burstStart = !visible && !grabbing;
        // Binder calls only at the start of a burst; mid-burst the broadcast extras carry the state.
        if (burstStart && power != null && !power.isInteractive()) return;
        int max = maxVolume();
        int cur = (burstStart || level < 0) ? audio.getStreamVolume(AudioManager.STREAM_MUSIC) : level;
        if (burstStart || muteDirty) {
            muted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
            muteDirty = false;
        }
        if (!attach()) return;
        if (!muted && cur != lastLevel) tick.play(lastLevel < 0 || cur > lastLevel);
        lastLevel = cur;
        view.setLevel(cur, max, muted, visible);
        boolean live = HomeActivity.liveInputBehindOverlay();
        if (visible) {
            handler.removeCallbacks(hide);
            handler.postDelayed(hide, HOLD_MS);
            // Only re-glass if live HDMI started/stopped mid-burst. Re-sampling a static backdrop
            // on every press re-bakes the refraction and flashes the whole pill; live video is
            // already kept current by HomeActivity's live glass loop (dispatchLiveBackdrop).
            if (live != liveInput) applyGlass(live ? null : HomeActivity.overlayBackdrop(), live);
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
                .setDuration(SHOW_MS).setInterpolator(appearCurve)
                .withLayer().withEndAction(null).start();
        handler.removeCallbacks(hide);
        handler.postDelayed(hide, HOLD_MS);
    }

    private void hide() {
        if (!visible) return;
        visible = false;
        view.animate().cancel();
        view.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).translationY(-Ui.dp(8))
                .setDuration(HIDE_MS).setInterpolator(hideCurve)
                .withLayer().withEndAction(hideEnd)
                .start();
    }

    private void onHidden() {
        if (visible) return;
        view.setVisibility(View.INVISIBLE);
        // Drop the glass between bursts: the next one re-samples what's underneath.
        Drawable bg = view.getBackground();
        view.setBackground(null);
        if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();
        backdrop = null;
        liveDeferred = false;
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
            try {
                context.getContentResolver().unregisterContentObserver(stockObserver);
            } catch (RuntimeException ignored) {
            }
        }
        handler.removeCallbacks(hide);
        handler.removeCallbacks(flush);
        flushPosted = false;
        view.stop();
        tick.release();
        Drawable bg = view.getBackground();
        view.setBackground(null);
        if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();
        backdrop = null;
        if (liveCopy != null && !liveCopy.isRecycled()) liveCopy.recycle();
        liveCopy = null;
        livePixels = null;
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
        /** One reusable level animator: a held key must not allocate an animator per step. */
        private final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);

        HudView(Context c) {
            super(c);
            // No permanent hardware layer: the glass under the content changes on every live tick,
            // so the layer would be re-rendered constantly. appear/hide use animate().withLayer().
            anim.setDuration(170L);
            anim.setInterpolator(new DecelerateInterpolator(1.8f));
            anim.addUpdateListener(a -> {
                shown = (float) a.getAnimatedValue();
                invalidate();
            });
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
            anim.cancel();
            if (!animate) {
                shown = target;
                invalidate();
                return;
            }
            anim.setFloatValues(shown, target);
            anim.start();
        }

        void stop() {
            anim.cancel();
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
