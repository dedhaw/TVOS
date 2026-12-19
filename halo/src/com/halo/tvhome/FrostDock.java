package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewParent;

/**
 * The dock's Liquid Glass surface: renders the baked {@code bilalgursen/liquid-glass}
 * refraction bitmap cleanly at rest (with only live focus-tracking catchlight / pointer bloom
 * and press glow layered on top), or falls back to the screen-space frost shader with full
 * optical layers while scrolling, before baking finishes, or in lighter mode.
 * Corners are concentric with the icons: dock radius = icon radius + padding.
 */
final class FrostDock extends View implements Choreographer.FrameCallback {
    private static final float GLOW_HOLD_SEC = 0.16f;
    private static final float LIGHT_EPS = 0.002f;
    private static final long DEFAULT_REFRACT_FADE_MS = 280L;
    private static final long LIVE_REFRACT_FADE_MS = 220L;
    private static final int[] LIVE_DOCK_TINT = {
            0x66121620, 0x5A121620, 0x4E121620, 0x42121620, 0x36121620
    };

    private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint refracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint prevRefracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meniscus = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint caustic = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint prismRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topCatchlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusPoolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Matrix m = new Matrix();
    private final Matrix lightMatrix = new Matrix();
    private final Matrix glowMatrix = new Matrix();
    private final RectF r = new RectF();
    private final int[] loc = new int[2];

    private final GlassSpring.State focusX = new GlassSpring.State();
    private final GlassSpring.State focusLight = new GlassSpring.State();
    private final GlassSpring.State glow = new GlassSpring.State();

    private BitmapShader shader;
    private Bitmap frostBmp;
    private float frostScaleX = 1f, frostScaleY = 1f;
    private boolean scaledLiveFrost;
    private BitmapShader refractedShader;
    private Bitmap refractedBmp;
    private BitmapShader prevRefractedShader;
    private Bitmap prevRefractedBmp;
    private long refractBlendStartMs;
    private long refractBlendDurMs;
    private boolean refractFadePosted;
    private int bakedW, bakedH;
    private float bakedRadius;
    private boolean liveBakeInFlight;
    private boolean liveBakePending;
    private int liveBakeGen;
    private int liveScreenW, liveScreenH;
    private RadialGradient focusPoolShader;
    private RadialGradient focusRimShader;
    private RadialGradient glowShader;

    private float rimHalf;
    private float innerShadowIn;
    private float prismIn;
    private float topCatchHalf;
    private float outlineHalf;
    private float focusRimHalf;

    private float focusTargetX;
    private boolean focusActive;
    private float glowX;
    private float glowY;
    private float glowHold;
    private boolean frameScheduled;
    private long lastFrameNanos;

    float radius;
    /** When true, scroll state is active — use the screen-space shader instead of refraction. */
    private boolean scrolling;
    /** When true, live TV preview renders behind the dock instead of static wallpaper bitmaps. */
    private boolean liveVideo;

    private final Runnable refractFadeTick = new Runnable() {
        @Override
        public void run() {
            refractFadePosted = false;
            if (prevRefractedBmp == null) return;
            long elapsed = SystemClock.uptimeMillis() - refractBlendStartMs;
            if (refractBlendDurMs <= 0L || elapsed >= refractBlendDurMs
                    || prevRefractedBmp.isRecycled() || !isAttachedToWindow()) {
                final Bitmap old = prevRefractedBmp;
                prevRefractedBmp = null;
                prevRefractedShader = null;
                prevRefracted.setShader(null);
                refractBlendStartMs = 0L;
                refractBlendDurMs = 0L;
                if (old != null && old != refractedBmp && !old.isRecycled()) {
                    old.recycle();
                }
                invalidate();
            } else {
                invalidate();
                scheduleRefractFade();
            }
        }
    };

    FrostDock(Context c) {
        super(c);
        innerShadow.setStyle(Paint.Style.STROKE);
        prismRim.setStyle(Paint.Style.STROKE);
        rim.setStyle(Paint.Style.STROKE);
        topCatchlight.setStyle(Paint.Style.STROKE);
        outline.setStyle(Paint.Style.STROKE);
        focusRimPaint.setStyle(Paint.Style.STROKE);
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        setElevation(Ui.dp(10));
    }

    void setFrost(Bitmap b) {
        applyStaticFrost(b);
    }

    /** Updates the fallback frost bitmap while preserving the baked refraction surface. */
    void setFrostKeepingRefracted(Bitmap b) {
        applyStaticFrost(b);
    }

    private void applyStaticFrost(Bitmap b) {
        liveBakeGen++;
        liveBakePending = false;
        frostScaleX = 1f;
        frostScaleY = 1f;
        scaledLiveFrost = false;
        frostBmp = b;
        shader = (b == null || b.isRecycled())
                ? null
                : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        frost.setShader(shader);
        invalidate();
    }

    /** Sets a scaled live-sampled frost bitmap covering {@code screenW x screenH}. */
    void setLiveFrost(Bitmap b, int screenW, int screenH) {
        frostBmp = b;
        liveScreenW = screenW;
        liveScreenH = screenH;
        if (b == null || b.isRecycled() || screenW <= 0 || screenH <= 0
                || b.getWidth() <= 0 || b.getHeight() <= 0) {
            scaledLiveFrost = false;
            frostScaleX = 1f;
            frostScaleY = 1f;
            shader = null;
            frost.setShader(null);
            liveBakeGen++;
            liveBakePending = false;
            invalidate();
            return;
        }
        frostScaleX = screenW / (float) b.getWidth();
        frostScaleY = screenH / (float) b.getHeight();
        scaledLiveFrost = true;
        shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        frost.setShader(shader);

        if (liveVideo || scrolling || !GlassConfig.refract() || GlassConfig.lighterMode()) {
            invalidate();
            return;
        }
        if (liveBakeInFlight) {
            liveBakePending = true;
            return;
        }
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) {
            invalidate();
            return;
        }
        int rx = 0, ry = 0;
        View cur = this;
        while (cur != null) {
            rx += cur.getLeft() - cur.getScrollX();
            ry += cur.getTop() - cur.getScrollY();
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        final int left = rx;
        final int top = ry;

        final Bitmap workSnap;
        try {
            workSnap = b.copy(Bitmap.Config.ARGB_8888, false);
        } catch (RuntimeException e) {
            return;
        }
        if (workSnap == null) return;

        liveBakeInFlight = true;
        liveBakePending = false;
        final int gen = ++liveBakeGen;
        final float rad = radius;
        final GlassOptics dockOptics = GlassOptics.dock(
                GlassConfig.clarity(), GlassConfig.dispersion(), GlassConfig.rimMirror());
        try {
            LiquidGlass.EXECUTOR.execute(() -> {
                Bitmap baked = null;
                try {
                    if (gen == liveBakeGen && !workSnap.isRecycled()) {
                        baked = LiquidGlass.bakeFromSnapshot(
                                workSnap, screenW, screenH, left, top, w, h, rad, dockOptics);
                    }
                } finally {
                    if (!workSnap.isRecycled()) workSnap.recycle();
                }
                final Bitmap result = baked;
                post(() -> {
                    liveBakeInFlight = false;
                    boolean active = gen == liveBakeGen && isAttachedToWindow()
                            && !liveVideo && !scrolling && getWidth() == w && getHeight() == h;
                    if (active && result != null) {
                        setRefracted(result, w, h, rad, LIVE_REFRACT_FADE_MS);
                    } else if (result != null && !result.isRecycled()) {
                        result.recycle();
                    }
                    if (liveBakePending && isAttachedToWindow() && scaledLiveFrost
                            && frostBmp != null && !frostBmp.isRecycled()) {
                        liveBakePending = false;
                        setLiveFrost(frostBmp, liveScreenW, liveScreenH);
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            liveBakeInFlight = false;
            if (!workSnap.isRecycled()) workSnap.recycle();
        }
    }

    /** Baked optical-lens refraction bitmap for the dock region, or null to use the shader. */
    void setRefracted(Bitmap b) {
        setRefracted(b, getWidth(), getHeight(), radius);
    }

    void setRefracted(Bitmap b, int w, int h, float radiusPx) {
        long fade = (b != null && refractedBmp != null && refractedBmp != b
                && !refractedBmp.isRecycled() && w == bakedW && h == bakedH)
                ? DEFAULT_REFRACT_FADE_MS : 0L;
        setRefracted(b, w, h, radiusPx, fade);
    }

    void setRefracted(Bitmap b, int w, int h, float radiusPx, long fadeMs) {
        final Bitmap next = (b != null && !b.isRecycled()) ? b : null;
        boolean doFade = fadeMs > 0 && next != null && refractedBmp != null && refractedBmp != next
                && !refractedBmp.isRecycled() && w == bakedW && h == bakedH
                && Math.abs(radiusPx - bakedRadius) <= 0.75f && isAttachedToWindow();
        if (doFade) {
            final Bitmap older = prevRefractedBmp;
            prevRefractedBmp = refractedBmp;
            prevRefractedShader = refractedShader;
            prevRefracted.setShader(prevRefractedShader);

            refractedBmp = next;
            bakedW = w;
            bakedH = h;
            bakedRadius = radiusPx;
            refractedShader = new BitmapShader(next, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            refracted.setShader(refractedShader);
            refracted.setAlpha(255);

            refractBlendStartMs = SystemClock.uptimeMillis();
            refractBlendDurMs = fadeMs;
            scheduleRefractFade();
            invalidate();

            if (older != null && older != refractedBmp && older != prevRefractedBmp && !older.isRecycled()) {
                recycleSafely(older);
            }
        } else {
            clearPrevRefracted(next);
            final Bitmap prev = refractedBmp;
            refractedBmp = next;
            bakedW = w;
            bakedH = h;
            bakedRadius = radiusPx;
            refractedShader = next == null
                    ? null
                    : new BitmapShader(next, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            refracted.setShader(refractedShader);
            refracted.setAlpha(255);
            invalidate();
            if (prev != null && prev != next && !prev.isRecycled()) {
                recycleSafely(prev);
            }
        }
    }

    private void scheduleRefractFade() {
        if (!refractFadePosted && isAttachedToWindow()) {
            refractFadePosted = true;
            postOnAnimation(refractFadeTick);
        }
    }

    private void clearPrevRefracted(Bitmap keep) {
        removeCallbacks(refractFadeTick);
        refractFadePosted = false;
        refractBlendStartMs = 0L;
        refractBlendDurMs = 0L;
        final Bitmap old = prevRefractedBmp;
        prevRefractedBmp = null;
        prevRefractedShader = null;
        prevRefracted.setShader(null);
        if (old != null && old != keep && old != refractedBmp && !old.isRecycled()) {
            recycleSafely(old);
        }
    }

    private void recycleSafely(final Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        if (isAttachedToWindow()) {
            post(() -> {
                if (!bmp.isRecycled()) bmp.recycle();
            });
        } else {
            bmp.recycle();
        }
    }

    /** Clears the baked refraction bitmap and falls back to the screen-space frost shader. */
    void clearRefracted() {
        liveBakeGen++;
        liveBakePending = false;
        setRefracted(null, 0, 0, 0f, 0L);
    }

    void setScrolling(boolean s) {
        if (scrolling == s) return;
        scrolling = s;
        invalidate();
    }

    /** Switches between static wallpaper frost/refraction and translucent glass over live video. */
    void setLiveVideo(boolean live) {
        if (liveVideo == live) return;
        liveVideo = live;
        tint.setColor(dockTintColor(GlassConfig.clarity()));
        invalidate();
    }

    private static int liveDockTint(int cl) {
        if (GlassConfig.lighterMode()) return 0xA8121620;
        return LIVE_DOCK_TINT[Math.max(0, Math.min(4, cl - 1))];
    }

    private int dockTintColor(int cl) {
        if (liveVideo) return liveDockTint(cl);
        return GlassConfig.lighterMode() ? GlassConfig.dockTintLighter(cl) : GlassConfig.dockTint(cl);
    }

    /** Re-applies paints after a GlassConfig change (clarity, lighter mode, refraction). */
    void refreshGlass() {
        if (GlassConfig.lighterMode()) {
            snapDynamicOff();
        }
        onSizeChanged(getWidth(), getHeight(), getWidth(), getHeight());
        invalidate();
    }

    /**
     * Tracks the focused dock tile in screen coordinates, sliding {@code focusX} with
     * {@link GlassSpring#SLIDE} and rising {@code focusLight} with {@link GlassSpring#LIGHT_RISE}.
     */
    void setFocusLight(float screenX, float screenY) {
        getLocationOnScreen(loc);
        float lx = screenX - loc[0];
        int w = getWidth();
        if (w > 0) lx = GlassSpring.clamp(lx, 0f, w);

        if (GlassConfig.lighterMode()) {
            focusTargetX = lx;
            focusX.snap(lx);
            snapDynamicOff();
            invalidate();
            return;
        }
        if (!GlassConfig.springPhysics()) {
            focusTargetX = lx;
            focusX.snap(lx);
            focusActive = true;
            focusLight.snap(1f);
            stopChoreographer();
            invalidate();
            return;
        }
        if (!focusActive && focusLight.x <= LIGHT_EPS) {
            focusX.snap(lx);
        }
        focusTargetX = lx;
        focusActive = true;
        ensureRunning();
    }

    /** Fades the dock focus rim catchlight and pointer bloom back to 0 using {@link GlassSpring#LIGHT_FADE}. */
    void clearFocusLight() {
        focusActive = false;
        if (GlassConfig.lighterMode() || !GlassConfig.springPhysics()) {
            focusLight.snap(0f);
            if (!hasActiveSprings()) stopChoreographer();
            invalidate();
            return;
        }
        if (focusLight.x != 0f || focusLight.v != 0f) {
            ensureRunning();
        }
    }

    /**
     * Triggers a press {@code GLOW} radial bloom at the pressed tile's screen position
     * using {@link GlassSpring#GLOW_RISE}, a 0.16s hold, and {@link GlassSpring#GLOW_FADE}.
     */
    void pulsePress(float screenX, float screenY) {
        if (GlassConfig.lighterMode() || !GlassConfig.springPhysics()) {
            glow.snap(0f);
            glowHold = 0f;
            if (!hasActiveSprings()) stopChoreographer();
            invalidate();
            return;
        }
        getLocationOnScreen(loc);
        glowX = screenX - loc[0];
        glowY = screenY - loc[1];
        glowHold = GLOW_HOLD_SEC;
        ensureRunning();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!GlassConfig.lighterMode() && GlassConfig.springPhysics() && hasActiveSprings()) {
            ensureRunning();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopChoreographer();
        removeCallbacks(refractFadeTick);
        refractFadePosted = false;
        refractBlendStartMs = 0L;
        refractBlendDurMs = 0L;
        final Bitmap old = prevRefractedBmp;
        prevRefractedBmp = null;
        prevRefractedShader = null;
        prevRefracted.setShader(null);
        if (old != null && old != refractedBmp && !old.isRecycled()) {
            old.recycle();
        }
        super.onDetachedFromWindow();
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        frameScheduled = false;
        if (!isAttachedToWindow()) {
            lastFrameNanos = 0L;
            return;
        }
        if (GlassConfig.lighterMode()) {
            snapDynamicOff();
            invalidate();
            return;
        }
        float dt = lastFrameNanos == 0L ? (1f / 60f) : (frameTimeNanos - lastFrameNanos) * 1e-9f;
        lastFrameNanos = frameTimeNanos;
        dt = GlassSpring.clamp(dt, 0f, 0.05f);

        boolean moving = false;
        if (focusX.x != focusTargetX || focusX.v != 0f) {
            moving |= GlassSpring.step(focusX, focusTargetX, GlassSpring.SLIDE, dt);
        }
        float lightTarget = focusActive ? 1f : 0f;
        if (focusLight.x != lightTarget || focusLight.v != 0f) {
            moving |= GlassSpring.step(focusLight, lightTarget,
                    focusActive ? GlassSpring.LIGHT_RISE : GlassSpring.LIGHT_FADE, dt);
        }
        boolean glowHolding = glowHold > 0f;
        if (glowHolding) glowHold = Math.max(0f, glowHold - dt);
        if (glowHolding || glow.x != 0f || glow.v != 0f) {
            moving |= GlassSpring.step(glow, glowHolding ? 1f : 0f,
                    glowHolding ? GlassSpring.GLOW_RISE : GlassSpring.GLOW_FADE, dt);
            moving |= glowHolding;
        }

        invalidate();

        if (moving && isAttachedToWindow()) {
            frameScheduled = true;
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            lastFrameNanos = 0L;
        }
    }

    private boolean hasActiveSprings() {
        float lightTarget = focusActive ? 1f : 0f;
        return focusX.x != focusTargetX || focusX.v != 0f
                || focusLight.x != lightTarget || focusLight.v != 0f
                || glow.x != 0f || glow.v != 0f || glowHold > 0f;
    }

    private void snapDynamicOff() {
        stopChoreographer();
        focusActive = false;
        focusLight.snap(0f);
        glow.snap(0f);
        glowHold = 0f;
    }

    private void ensureRunning() {
        if (!isAttachedToWindow() || frameScheduled) return;
        frameScheduled = true;
        lastFrameNanos = 0L;
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void stopChoreographer() {
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(this);
            frameScheduled = false;
        }
        lastFrameNanos = 0L;
    }

    private static int clampByte(float v) {
        int a = Math.round(v * 255f);
        return a < 0 ? 0 : (a > 255 ? 255 : a);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w <= 0 || h <= 0) return;
        int cl = GlassConfig.clarity();

        float outlineW = Math.max(1f, 0.5f * Ui.density);
        outline.setStrokeWidth(outlineW);
        outline.setColor(0x2B000000);
        outlineHalf = outlineW * 0.5f;

        float rimW = Math.max(1f, Ui.density * 1.1f);
        rim.setStrokeWidth(rimW);
        rimHalf = outlineW + rimW * 0.5f;

        innerShadow.setStrokeWidth(Math.max(1f, Ui.density * 1.25f));
        innerShadow.setColor(GlassConfig.rimInnerShadow(cl));
        innerShadowIn = outlineW + rimW + Ui.density * 0.75f;

        prismRim.setStrokeWidth(Math.max(1f, Ui.density * 1.25f));
        prismIn = outlineW + Ui.density * 0.9f;

        float topW = Math.max(1f, Ui.density);
        topCatchlight.setStrokeWidth(topW);
        topCatchHalf = outlineW + topW * 0.5f;

        float focusRimW = Math.max(1.5f, Ui.density * 1.5f);
        focusRimPaint.setStrokeWidth(focusRimW);
        focusRimHalf = focusRimW * 0.5f;

        tint.setColor(dockTintColor(cl));
        sheen.setShader(new LinearGradient(0, 0, w * 0.40f, h,
                new int[] {GlassConfig.sheenTop(cl), 0x0CFFFFFF, 0x03FFFFFF, GlassConfig.sheenBottom(cl)},
                new float[] {0f, 0.36f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        meniscus.setShader(new LinearGradient(0, 0, 0, Math.max(1f, h * 0.34f),
                new int[] {0x3CFFFBF4, 0x10FFFBF4, 0x00FFFBF4},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        caustic.setShader(new LinearGradient(0, Math.max(0f, h * 0.68f), 0, h,
                new int[] {0x00FFEBD8, 0x14FFEBD8, 0x2EFFEBD8},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        prismRim.setShader(new LinearGradient(0, 0, w * 0.65f, h,
                new int[] {GlassConfig.prismCool(cl), 0x00FFFFFF, 0x00FFFFFF, GlassConfig.prismWarm(cl)},
                new float[] {0f, 0.35f, 0.68f, 1f}, Shader.TileMode.CLAMP));
        rim.setShader(new LinearGradient(0, 0, w * 0.55f, h,
                new int[] {GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl)},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        topCatchlight.setShader(new LinearGradient(0, 0, 0, Math.max(1f, h * 0.24f),
                new int[] {0xC0FFFFFF, 0x24FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.4f, 1f}, Shader.TileMode.CLAMP));

        float poolRad = Math.max(h * 1.15f, w * 0.16f);
        focusPoolShader = new RadialGradient(0f, 0f, poolRad,
                new int[] {0x42FFFDF8, 0x1CFFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        focusPoolPaint.setShader(focusPoolShader);

        float focusRimRad = Math.max(h * 1.10f, w * 0.15f);
        focusRimShader = new RadialGradient(0f, 0f, focusRimRad,
                new int[] {0xE6FFFFFF, 0x66FFFBF4, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        focusRimPaint.setShader(focusRimShader);

        float glowRad = Math.max(h * 1.45f, w * 0.18f);
        glowShader = new RadialGradient(0f, 0f, glowRad,
                new int[] {0x8CFFFFFF, 0x48FFFDF6, 0x16FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.28f, 0.62f, 1f}, Shader.TileMode.CLAMP);
        glowPaint.setShader(glowShader);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        r.set(0, 0, w, h);
        // Refracted backdrop: drawn at rest, not scrolling, when refraction is enabled and the
        // baked lens still matches this view's current geometry.
        boolean useRefracted = !liveVideo
                && refractedShader != null && refractedBmp != null
                && !refractedBmp.isRecycled() && !scrolling && GlassConfig.refract()
                && !GlassConfig.lighterMode() && bakedW > 0 && bakedH > 0
                && w == bakedW && h == bakedH && Math.abs(radius - bakedRadius) <= 0.75f;
        if (useRefracted) {
            if (prevRefractedShader != null && prevRefractedBmp != null
                    && !prevRefractedBmp.isRecycled() && refractBlendDurMs > 0) {
                float t = GlassSpring.clamp(
                        (SystemClock.uptimeMillis() - refractBlendStartMs) / (float) refractBlendDurMs,
                        0f, 1f);
                float inv = 1f - t;
                float eased = 1f - inv * inv * inv;

                m.reset();
                m.setScale(w / (float) prevRefractedBmp.getWidth(), h / (float) prevRefractedBmp.getHeight());
                prevRefractedShader.setLocalMatrix(m);
                prevRefracted.setAlpha(255);
                c.drawRoundRect(r, radius, radius, prevRefracted);

                m.reset();
                m.setScale(w / (float) refractedBmp.getWidth(), h / (float) refractedBmp.getHeight());
                refractedShader.setLocalMatrix(m);
                refracted.setAlpha(Math.round(255f * eased));
                c.drawRoundRect(r, radius, radius, refracted);
                refracted.setAlpha(255);

                if (t < 1f || !refractFadePosted) {
                    scheduleRefractFade();
                }
            } else {
                m.reset();
                m.setScale(w / (float) refractedBmp.getWidth(), h / (float) refractedBmp.getHeight());
                refractedShader.setLocalMatrix(m);
                refracted.setAlpha(255);
                c.drawRoundRect(r, radius, radius, refracted);
            }
            drawDynamicLights(c, w, h);
            return;
        }

        if ((!liveVideo || scaledLiveFrost) && shader != null && frostBmp != null && !frostBmp.isRecycled()) {
            getLocationOnScreen(loc);
            if (scaledLiveFrost) {
                m.setScale(frostScaleX, frostScaleY);
                m.postTranslate(-loc[0], -loc[1]);
            } else {
                m.setTranslate(-loc[0], -loc[1]);
            }
            shader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, frost);
        }
        c.drawRoundRect(r, radius, radius, tint);
        c.drawRoundRect(r, radius, radius, sheen);
        c.drawRoundRect(r, radius, radius, meniscus);
        c.drawRoundRect(r, radius, radius, caustic);

        r.set(0, 0, w, h);
        r.inset(innerShadowIn, innerShadowIn);
        float innerR = Math.max(0f, radius - innerShadowIn);
        c.drawRoundRect(r, innerR, innerR, innerShadow);

        if (GlassConfig.dispersion() && !GlassConfig.lighterMode()) {
            r.set(0, 0, w, h);
            r.inset(prismIn, prismIn);
            float prismR = Math.max(0f, radius - prismIn);
            c.drawRoundRect(r, prismR, prismR, prismRim);
        }

        r.set(0, 0, w, h);
        r.inset(rimHalf, rimHalf);
        float rimR = Math.max(0f, radius - rimHalf);
        c.drawRoundRect(r, rimR, rimR, rim);

        r.set(0, 0, w, h);
        r.inset(topCatchHalf, topCatchHalf);
        float catchR = Math.max(0f, radius - topCatchHalf);
        c.drawRoundRect(r, catchR, catchR, topCatchlight);

        r.set(0, 0, w, h);
        r.inset(outlineHalf, outlineHalf);
        float outlineR = Math.max(0f, radius - outlineHalf);
        c.drawRoundRect(r, outlineR, outlineR, outline);

        drawDynamicLights(c, w, h);
    }

    private void drawDynamicLights(Canvas c, int w, int h) {
        if (GlassConfig.lighterMode()) return;
        if (focusLight.x > LIGHT_EPS) {
            int lightAlpha = clampByte(focusLight.x);
            if (focusPoolShader != null) {
                lightMatrix.setScale(1.35f, 0.85f);
                lightMatrix.postTranslate(focusX.x, h * 0.18f);
                focusPoolShader.setLocalMatrix(lightMatrix);
                focusPoolPaint.setAlpha(lightAlpha);
                r.set(0, 0, w, h);
                c.drawRoundRect(r, radius, radius, focusPoolPaint);
            }
            if (focusRimShader != null) {
                lightMatrix.setTranslate(focusX.x, 0f);
                focusRimShader.setLocalMatrix(lightMatrix);
                focusRimPaint.setAlpha(lightAlpha);
                r.set(0, 0, w, h);
                r.inset(focusRimHalf, focusRimHalf);
                float rimR = Math.max(0f, radius - focusRimHalf);
                c.drawRoundRect(r, rimR, rimR, focusRimPaint);
            }
        }
        if (glow.x > LIGHT_EPS && glowShader != null) {
            glowMatrix.setTranslate(glowX, glowY);
            glowShader.setLocalMatrix(glowMatrix);
            glowPaint.setAlpha(clampByte(glow.x));
            r.set(0, 0, w, h);
            c.drawRoundRect(r, radius, radius, glowPaint);
        }
    }
}
