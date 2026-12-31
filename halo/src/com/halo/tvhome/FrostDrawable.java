package com.halo.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;

/**
 * Glass material for panels and top-bar pills: draws a baked {@code bilalgursen/liquid-glass}
 * optical surface when available (with zero redundant double-shading), falling back to a
 * screen-space blurred snapshot with ivory meniscus reflection, warm bottom caustic, optical
 * thickness groove, optional chromatic prism bevel, directional Fresnel rim, and hairline outline.
 * Supports dynamic focus-aimed rim light and spring-animated selection/press {@code GLOW}.
 */
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

final class FrostDrawable extends Drawable implements Choreographer.FrameCallback {
    private static final float GLOW_SELECT = 0.45f;
    private static final float GLOW_HOLD_SEC = 0.16f;
    private static final long DEFAULT_REFRACT_FADE_MS = 280L;
    private static final long LIVE_REFRACT_FADE_MS = 220L;

    private static final Object CACHE_LOCK = new Object();
    private static final int CACHE_CAPACITY = 10;
    private static final LinkedHashMap<BakeKey, Bitmap> BAKED_CACHE =
            new LinkedHashMap<>(16, 0.75f, true);

    private static final class BakeKey {
        final long snapHash;
        final int screenW, screenH, left, top, w, h;
        final int radiusBits;
        final long opticsSig;

        BakeKey(long snapHash, int screenW, int screenH, int left, int top,
                int w, int h, float radiusPx, GlassOptics optics) {
            this.snapHash = snapHash;
            this.screenW = screenW;
            this.screenH = screenH;
            this.left = left;
            this.top = top;
            this.w = w;
            this.h = h;
            this.radiusBits = Float.floatToIntBits(radiusPx);
            this.opticsSig = optics != null ? optics.signature() : 0L;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof BakeKey)) return false;
            BakeKey k = (BakeKey) o;
            return snapHash == k.snapHash && screenW == k.screenW && screenH == k.screenH
                    && left == k.left && top == k.top && w == k.w && h == k.h
                    && radiusBits == k.radiusBits && opticsSig == k.opticsSig;
        }

        @Override
        public int hashCode() {
            long r = snapHash;
            r = r * 31 + screenW;
            r = r * 31 + screenH;
            r = r * 31 + left;
            r = r * 31 + top;
            r = r * 31 + w;
            r = r * 31 + h;
            r = r * 31 + radiusBits;
            r = r * 31 + opticsSig;
            return (int) (r ^ (r >>> 32));
        }
    }

    /** Cheap content fingerprint (sampled grid) so cached bakes are reused across snapshot copies. */
    private static long snapshotFingerprint(Bitmap b) {
        if (b == null || b.isRecycled()) return 0L;
        final int w = b.getWidth(), h = b.getHeight();
        if (w <= 0 || h <= 0) return 0L;
        long hash = 0x9E3779B97F4A7C15L ^ (w * 0x100000001B3L) ^ (h * 0x9E3779B1L);
        final int nx = Math.min(16, w), ny = Math.min(16, h);
        final int[] pxs = new int[nx];
        int minPx = w - 1, maxPx = 0;
        for (int x = 0; x < nx; x++) {
            int px = Math.max(0, Math.min(w - 1, (int) ((x + 0.5f) * w / nx)));
            pxs[x] = px;
            if (px < minPx) minPx = px;
            if (px > maxPx) maxPx = px;
        }
        final int spanW = maxPx - minPx + 1;
        final int[] rowBuf = new int[spanW];
        int prevPy = -1;
        try {
            for (int y = 0; y < ny; y++) {
                int py = Math.max(0, Math.min(h - 1, (int) ((y + 0.5f) * h / ny)));
                if (py != prevPy) {
                    b.getPixels(rowBuf, 0, spanW, minPx, py, spanW, 1);
                    prevPy = py;
                }
                for (int x = 0; x < nx; x++) {
                    hash = (hash ^ (rowBuf[pxs[x] - minPx] & 0xFFFFFFFFL)) * 0x100000001B3L;
                }
            }
        } catch (RuntimeException ignored) {
            return 0L;
        }
        return hash;
    }

    /** Returns an owned copy of a cached baked lens, or null. */
    private static Bitmap cacheTake(BakeKey key) {
        synchronized (CACHE_LOCK) {
            Bitmap b = BAKED_CACHE.get(key);
            if (b == null) return null;
            if (b.isRecycled()) {
                BAKED_CACHE.remove(key);
                return null;
            }
            try {
                return b.copy(Bitmap.Config.ARGB_8888, false);
            } catch (RuntimeException e) {
                BAKED_CACHE.remove(key);
                if (!b.isRecycled()) b.recycle();
                return null;
            }
        }
    }

    private static void cachePut(BakeKey key, Bitmap baked) {
        if (key == null || baked == null || baked.isRecycled()) return;
        final Bitmap stored;
        try {
            stored = baked.copy(Bitmap.Config.ARGB_8888, false);
        } catch (RuntimeException e) {
            return;
        }
        if (stored == null) return;
        Bitmap evicted = null;
        synchronized (CACHE_LOCK) {
            Bitmap prev = BAKED_CACHE.put(key, stored);
            if (prev != null && prev != stored) {
                evicted = prev;
            }
            while (BAKED_CACHE.size() > CACHE_CAPACITY) {
                Iterator<Map.Entry<BakeKey, Bitmap>> it = BAKED_CACHE.entrySet().iterator();
                if (!it.hasNext()) break;
                Map.Entry<BakeKey, Bitmap> eldest = it.next();
                it.remove();
                if (evicted == null) evicted = eldest.getValue();
                else if (eldest.getValue() != null && !eldest.getValue().isRecycled()) {
                    eldest.getValue().recycle();
                }
            }
        }
        if (evicted != null && !evicted.isRecycled()) evicted.recycle();
    }

    /** Drops all cached baked lens bitmaps (called when the home activity is destroyed). */
    static void clearBakedCache() {
        Bitmap[] vals;
        synchronized (CACHE_LOCK) {
            int n = BAKED_CACHE.size();
            if (n == 0) return;
            vals = BAKED_CACHE.values().toArray(new Bitmap[0]);
            BAKED_CACHE.clear();
        }
        for (Bitmap b : vals) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private static final float[] MENISCUS_STOPS = {0f, 0.45f, 1f};
    private static final int[] MENISCUS_COLORS_PILL = {0x38FFFDF8, 0x10FFFDF8, 0x00FFFDF8};
    private static final int[] MENISCUS_COLORS_PANEL = {0x24FFFDF8, 0x0AFFFDF8, 0x00FFFDF8};

    private static final float[] CAUSTIC_STOPS = {0f, 0.55f, 1f};
    private static final int[] CAUSTIC_COLORS_PILL = {0x00FFEBDB, 0x12FFEBDB, 0x2AFFEBDB};
    private static final int[] CAUSTIC_COLORS_PANEL = {0x00FFEBDB, 0x0BFFEBDB, 0x1CFFEBDB};

    private static final float[] PRISM_STOPS = {0f, 0.35f, 0.68f, 1f};
    private static final float[] RIM_STOPS = {0f, 0.52f, 1f};
    private static final float[] CATCHLIGHT_STOPS = {0f, 0.42f, 1f};
    private static final int[] CATCHLIGHT_COLORS_PILL = {0xCCFFFFFF, 0x28FFFFFF, 0x00FFFFFF};
    private static final int[] CATCHLIGHT_COLORS_PANEL = {0x88FFFFFF, 0x18FFFFFF, 0x00FFFFFF};

    private static final float[] AIMED_STOPS = {
            0.00f, 0.16f, 0.30f, 0.40f, 0.50f, 0.60f, 0.70f, 0.84f, 1.00f
    };
    private static final int[] AIMED_COLORS_PILL = {
            0xB8FFFFFF, 0x30FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x48FFFFFF,
            0x00FFFFFF, 0x00FFFFFF, 0x30FFFFFF, 0xB8FFFFFF
    };
    private static final int[] AIMED_COLORS_PANEL = {
            0x96FFFFFF, 0x26FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x38FFFFFF,
            0x00FFFFFF, 0x00FFFFFF, 0x26FFFFFF, 0x96FFFFFF
    };

    private static final float[] GLOW_STOPS = {0f, 0.25f, 0.55f, 0.80f, 1.0f};
    private static final int[] GLOW_COLORS = {
            0xCCFFFFFF, 0x99FFFFFF, 0x4DFFFFFF, 0x14FFFFFF, 0x00FFFFFF
    };

    private final View host;
    private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint refracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint prevRefracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint wash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meniscus = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint caustic = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint prismRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topCatchlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint aimedRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private BitmapShader shader;
    private Bitmap frostBmp;
    /**
     * Second shader slot: HomeActivity's live glass loop double-buffers two bitmaps, so caching
     * one shader per buffer identity lets every 10 Hz tick re-bind without allocating. A
     * {@link BitmapShader} samples the bitmap's live pixels, so reuse never serves stale content.
     */
    private BitmapShader frostAltShader;
    private Bitmap frostAltBmp;

    /*
     * Reusable live-bake input. Written on the main thread only while no live bake is reading it
     * (liveWorkBusy == false, which liveBakeInFlight also implies); recycled either by
     * releaseRefracted() when idle or by the bake thread when it finishes after a release.
     */
    private final Object liveWorkLock = new Object();
    private Bitmap liveWorkBmp;          // guarded by liveWorkLock
    private Canvas liveWorkCanvas;       // guarded by liveWorkLock
    private boolean liveWorkBusy;        // guarded by liveWorkLock
    private boolean liveWorkReleased;    // guarded by liveWorkLock
    private final Rect liveWorkDst = new Rect();
    private final Paint liveCopyPaint = new Paint();

    /*
     * Parameters of the single in-flight live bake (one per drawable, gated by liveBakeInFlight).
     * Written on the main thread before EXECUTOR.execute() (happens-before the task) and read
     * back on the main thread in liveBakeDone (host.post gives happens-before for the result).
     */
    private Bitmap liveJobSrc;
    private boolean liveJobOwnsSrc;
    private GlassOptics liveJobOptics;
    private int liveJobGen, liveJobW, liveJobH, liveJobLeft, liveJobTop, liveJobSw, liveJobSh;
    private float liveJobRad;
    private Bitmap liveJobResult;
    private Bitmap refractedBmp;
    private Bitmap prevRefractedBmp;
    private float bakedAspect;
    private int bakedW, bakedH, bakedLeft, bakedTop;
    private float bakedRadius;
    private int bakeGen;
    private Bitmap pendingSnap;
    private GlassOptics pendingOptics;
    private long pendingSnapHash;
    private int pendingW, pendingH;
    private final View.OnLayoutChangeListener layoutListener;
    private BitmapShader refractedShader;
    private BitmapShader prevRefractedShader;
    private long refractBlendStartMs;
    private long refractBlendDurMs;
    private boolean refractFadePosted;
    private Shader aimedRimShader;
    private RadialGradient glowShader;

    private float scale;
    private final float radius;
    private final int washTop, washBottom;
    private int rimColor;
    private int rimTopLeft = 0x40FFFFFF;
    private int rimMid = 0x20FFFFFF;
    private int rimBottomRight = 0x30FFFFFF;
    private int innerShadowColor;
    private int outlineColor;
    private boolean clearPill;
    private boolean prismatic;
    private boolean released;
    private boolean liveBakeInFlight;
    private boolean liveBakePending;
    private GlassOptics optics;

    private float lightDirX = -0.60f;
    private float lightDirY = -0.80f;
    private float lightMix;

    private final GlassSpring.State glowState = new GlassSpring.State();
    private float glowHold;
    private float glowNormX = 0.5f;
    private float glowNormY = 0.5f;
    private long glowLastNanos;
    private boolean glowRunning;

    private final Matrix m = new Matrix();
    private final Matrix rimMatrix = new Matrix();
    private final Matrix glowMatrix = new Matrix();
    private final RectF r = new RectF();
    private final int[] loc = new int[2];
    private final int[] washColors = new int[2];
    private final int[] prismColors = new int[4];
    private final int[] rimColors = new int[3];

    private int alpha = 255;

    private final Runnable refractFadeTick = new Runnable() {
        @Override
        public void run() {
            refractFadePosted = false;
            if (released || prevRefractedBmp == null) return;
            long elapsed = SystemClock.uptimeMillis() - refractBlendStartMs;
            if (elapsed >= refractBlendDurMs) {
                finishRefractBlend();
                invalidateSelf();
            } else {
                invalidateSelf();
                scheduleRefractFade();
            }
        }
    };

    /** Off-thread live re-bake; reused every tick (no per-tick lambda allocation). */
    private final Runnable liveBakeTask = new Runnable() {
        @Override
        public void run() {
            final Bitmap src = liveJobSrc;
            final boolean owns = liveJobOwnsSrc;
            final int gen = liveJobGen;
            Bitmap baked = null;
            try {
                if (!released && gen == bakeGen && src != null && !src.isRecycled()) {
                    baked = LiquidGlass.bakeFromSnapshot(src, liveJobSw, liveJobSh, liveJobLeft,
                            liveJobTop, liveJobW, liveJobH, liveJobRad, liveJobOptics);
                }
            } catch (RuntimeException ignored) {
                baked = null;
            } finally {
                // bakeFromSnapshot has finished reading src; hand the work buffer back (or
                // recycle it if the drawable was released meanwhile).
                finishLiveWork(src, owns);
            }
            liveJobResult = baked;
            host.post(liveBakeDone);
        }
    };

    /** Main-thread completion of {@link #liveBakeTask}; reused every tick. */
    private final Runnable liveBakeDone = new Runnable() {
        @Override
        public void run() {
            final Bitmap result = liveJobResult;
            liveJobResult = null;
            final int gen = liveJobGen;
            final int w = liveJobW, h = liveJobH, left = liveJobLeft, top = liveJobTop;
            final float rad = liveJobRad;
            final GlassOptics o = liveJobOptics;
            liveJobSrc = null;
            liveJobOptics = null;
            liveBakeInFlight = false;
            boolean active = !released && gen == bakeGen && host.isAttachedToWindow()
                    && host.getWidth() == w && host.getHeight() == h;
            if (active && result != null) {
                setRefracted(result, w, h, left, top, rad, o, LIVE_REFRACT_FADE_MS);
                host.invalidate();
            } else if (result != null && !result.isRecycled()) {
                result.recycle();
            }
            if (liveBakePending && !released && host.isAttachedToWindow()
                    && frostBmp != null && !frostBmp.isRecycled()) {
                liveBakePending = false;
                updateLiveSnapshot(frostBmp);
            }
        }
    };

    FrostDrawable(View host, Bitmap snapshot, float radius, int washTop, int washBottom, int rimColor) {
        this(host, snapshot, radius, washTop, washBottom, rimColor, rimColor, rimColor, false);
    }

    /**
     * Liquid Glass variant: directional beveled rim (bright top-left -> soft mid -> bottom-right
     * caustic catchlight) and calibrated glass profile. {@code clearPill} gives crisp crystal
     * glass for top-bar pills; panels keep deep legible frost.
     */
    FrostDrawable(View host, Bitmap snapshot, float radius, int washTop, int washBottom,
                  int rimTopLeft, int rimMid, int rimBottomRight, boolean clearPill) {
        this(host, snapshot, radius, washTop, washBottom, rimTopLeft, rimMid, rimBottomRight,
                clearPill
                        ? GlassOptics.clearPill(GlassConfig.clarity(), GlassConfig.dispersion(), GlassConfig.rimMirror())
                        : GlassOptics.popover(GlassConfig.clarity(), GlassConfig.dispersion(), GlassConfig.rimMirror()));
    }

    /**
     * Full {@link GlassOptics}-backed Liquid Glass surface constructor.
     */
    FrostDrawable(View host, Bitmap snapshot, float radius, int washTop, int washBottom,
                  int rimTopLeft, int rimMid, int rimBottomRight, GlassOptics optics) {
        this.host = host;
        this.radius = radius;
        this.washTop = washTop;
        this.washBottom = washBottom;
        this.frostBmp = snapshot;
        this.shader = snapshot == null ? null
                : new BitmapShader(snapshot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        this.scale = snapshot == null ? 1f
                : host.getResources().getDisplayMetrics().widthPixels / (float) snapshot.getWidth();
        this.frost.setShader(shader);
        this.rimTopLeft = rimTopLeft;
        this.rimMid = rimMid;
        this.rimBottomRight = rimBottomRight;
        this.rimColor = rimTopLeft;
        this.optics = optics != null ? optics
                : GlassOptics.popover(GlassConfig.clarity(), GlassConfig.dispersion(), GlassConfig.rimMirror());
        this.clearPill = this.optics.clearPill;
        this.prismatic = optics != null ? this.optics.dispersion > 0f : GlassConfig.dispersion();

        liveCopyPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
        wash.setStyle(Paint.Style.FILL);
        meniscus.setStyle(Paint.Style.FILL);
        caustic.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);
        innerShadow.setStyle(Paint.Style.STROKE);
        innerShadow.setStrokeWidth(Math.max(1f, Ui.density * 1.2f));
        prismRim.setStyle(Paint.Style.STROKE);
        prismRim.setStrokeWidth(Math.max(1f, Ui.density * 1.15f));
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, Ui.density * (clearPill ? 1.1f : 1.0f)));
        topCatchlight.setStyle(Paint.Style.STROKE);
        topCatchlight.setStrokeWidth(Math.max(1f, Ui.density));
        outline.setStyle(Paint.Style.STROKE);
        aimedRim.setStyle(Paint.Style.STROKE);
        aimedRim.setStrokeWidth(Math.max(1f, Ui.density * (clearPill ? 1.15f : 1.05f)));
        this.layoutListener = (v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            if (released || pendingSnap == null || pendingSnap.isRecycled()) return;
            int w = right - left, h = bottom - top;
            if (w <= 0 || h <= 0) return;
            if (w == pendingW && h == pendingH) return;
            bakeRefractionAsync(pendingSnap, pendingOptics);
        };
        host.addOnLayoutChangeListener(layoutListener);
    }

    /** Updates the optical profile for this drawable and refreshes bounds-dependent shaders. */
    void setOptics(GlassOptics optics) {
        if (optics == null) return;
        this.optics = optics;
        this.clearPill = optics.clearPill;
        this.prismatic = optics.dispersion > 0f;
        rim.setStrokeWidth(Math.max(1f, Ui.density * (clearPill ? 1.1f : 1.0f)));
        aimedRim.setStrokeWidth(Math.max(1f, Ui.density * (clearPill ? 1.15f : 1.05f) * Math.max(0.5f, optics.rimWidth)));
        if (!getBounds().isEmpty()) {
            onBoundsChange(getBounds());
        }
        invalidateSelf();
    }

    /** Sets a baked optical-lens refraction bitmap for this surface, or null to fall back to blur. */
    void setRefracted(Bitmap b) {
        restingPosition(host, loc);
        setRefracted(b, host.getWidth(), host.getHeight(), loc[0], loc[1], radius, optics);
    }

    void setRefracted(Bitmap b, int w, int h, int left, int top, float radiusPx, GlassOptics o) {
        long fade = (b != null && refractedBmp != null && refractedBmp != b
                && !refractedBmp.isRecycled() && w == bakedW && h == bakedH)
                ? DEFAULT_REFRACT_FADE_MS : 0L;
        setRefracted(b, w, h, left, top, radiusPx, o, fade);
    }

    void setRefracted(Bitmap b, int w, int h, int left, int top, float radiusPx, GlassOptics o, long fadeMs) {
        if (released) {
            if (b != null && !b.isRecycled()) b.recycle();
            return;
        }
        bakeGen++;
        boolean doFade = fadeMs > 0 && b != null && !b.isRecycled()
                && refractedBmp != null && refractedBmp != b && !refractedBmp.isRecycled()
                && w == bakedW && h == bakedH && Math.abs(radiusPx - bakedRadius) <= 0.75f
                && host.isAttachedToWindow();
        if (doFade) {
            final Bitmap oldPrev = prevRefractedBmp;
            if (oldPrev != null && oldPrev != refractedBmp && oldPrev != b) {
                recycleSafely(oldPrev);
            }
            prevRefractedBmp = refractedBmp;
            prevRefractedShader = refractedShader;
            prevRefracted.setShader(prevRefractedShader);
            prevRefracted.setAlpha(alpha);

            refractedBmp = b;
            bakedAspect = b.getHeight() > 0 ? b.getWidth() / (float) b.getHeight() : 0f;
            bakedW = w;
            bakedH = h;
            bakedLeft = left;
            bakedTop = top;
            bakedRadius = radiusPx;
            if (o != null) optics = o;
            refractedShader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            refracted.setShader(refractedShader);
            refracted.setAlpha(alpha);

            refractBlendStartMs = SystemClock.uptimeMillis();
            refractBlendDurMs = fadeMs;
            scheduleRefractFade();
            invalidateSelf();
        } else {
            final Bitmap prev = refractedBmp;
            clearPrevRefracted(b);
            refractedBmp = b;
            bakedAspect = (b != null && b.getHeight() > 0) ? b.getWidth() / (float) b.getHeight() : 0f;
            bakedW = w;
            bakedH = h;
            bakedLeft = left;
            bakedTop = top;
            bakedRadius = radiusPx;
            if (o != null) optics = o;
            refractedShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            refracted.setShader(refractedShader);
            refracted.setAlpha(alpha);
            invalidateSelf();
            if (prev != b) recycleSafely(prev);
        }
    }

    private void scheduleRefractFade() {
        if (refractFadePosted || released || !host.isAttachedToWindow()) return;
        refractFadePosted = true;
        host.postOnAnimation(refractFadeTick);
    }

    private void finishRefractBlend() {
        clearPrevRefracted(null);
    }

    private void clearPrevRefracted(Bitmap keep) {
        if (refractFadePosted) {
            host.removeCallbacks(refractFadeTick);
            refractFadePosted = false;
        }
        final Bitmap oldPrev = prevRefractedBmp;
        prevRefractedBmp = null;
        prevRefractedShader = null;
        prevRefracted.setShader(null);
        refractBlendStartMs = 0L;
        refractBlendDurMs = 0L;
        if (oldPrev != null && oldPrev != keep && oldPrev != refractedBmp) {
            recycleSafely(oldPrev);
        }
    }

    boolean matchesWash(int top, int bottom) {
        return washTop == top && washBottom == bottom;
    }

    void updateBackdropAndRefracted(Bitmap sharp, Bitmap newRefracted, int w, int h,
                                    int left, int top, float radiusPx, GlassOptics o, long fadeMs) {
        if (released) {
            if (newRefracted != null && !newRefracted.isRecycled()) newRefracted.recycle();
            return;
        }
        if (sharp != null && !sharp.isRecycled()) {
            bindFrostShader(sharp);
            int sw = host.getResources().getDisplayMetrics().widthPixels;
            this.scale = sw > 0 && sharp.getWidth() > 0 ? sw / (float) sharp.getWidth() : 1f;
        }
        if (o != null) setOptics(o);
        if (newRefracted != null) {
            setRefracted(newRefracted, w, h, left, top, radiusPx, o, fadeMs);
        } else {
            invalidateSelf();
        }
    }

    /**
     * Updates the live-sampled backdrop snapshot. When optical refraction is enabled, keeps the
     * current GPU-baked Liquid Glass surface visible and coalesces an async GPU re-bake so
     * surfaces like the Sidebar never degrade to the flat unbaked wash.
     */
    void updateLiveSnapshot(Bitmap snapshot) {
        if (released || snapshot == null || snapshot.isRecycled()) return;
        bindFrostShader(snapshot);
        int sw = host.getResources().getDisplayMetrics().widthPixels;
        int sh = host.getResources().getDisplayMetrics().heightPixels;
        this.scale = sw > 0 && snapshot.getWidth() > 0 ? sw / (float) snapshot.getWidth() : 1f;

        if (!GlassConfig.refract() || GlassConfig.lighterMode() || optics == null) {
            invalidateSelf();
            return;
        }
        if (liveBakeInFlight) {
            liveBakePending = true;
            return;
        }
        liveBakePending = false;
        final int w = host.getWidth();
        final int h = host.getHeight();
        if (w <= 0 || h <= 0 || sw <= 0 || sh <= 0) {
            invalidateSelf();
            return;
        }
        // The live buffers are rewritten by HomeActivity on the next tick, so the bake needs its
        // own stable copy; reuse a per-drawable work bitmap instead of allocating one per tick.
        Bitmap workSnap = copyIntoLiveWork(snapshot);
        boolean ownsWork = false;
        if (workSnap == null) {
            try {
                workSnap = snapshot.copy(Bitmap.Config.ARGB_8888, false);
            } catch (RuntimeException e) {
                return;
            }
            if (workSnap == null) return;
            ownsWork = true;
        }

        liveBakeInFlight = true;
        restingPosition(host, loc);
        liveJobSrc = workSnap;
        liveJobOwnsSrc = ownsWork;
        liveJobGen = ++bakeGen;
        liveJobW = w;
        liveJobH = h;
        liveJobLeft = loc[0];
        liveJobTop = loc[1];
        liveJobSw = sw;
        liveJobSh = sh;
        liveJobRad = radius;
        liveJobOptics = optics;
        liveJobResult = null;
        try {
            LiquidGlass.EXECUTOR.execute(liveBakeTask);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            liveBakeInFlight = false;
            liveJobSrc = null;
            liveJobOptics = null;
            finishLiveWork(workSnap, ownsWork);
        }
    }

    /**
     * Binds {@code b} as the frost backdrop, reusing a cached {@link BitmapShader} when the same
     * bitmap was bound on one of the last two ticks (HomeActivity's double-buffered live frames).
     */
    private void bindFrostShader(Bitmap b) {
        if (b == frostBmp && shader != null) {
            frost.setShader(shader);
            return;
        }
        if (b == frostAltBmp && frostAltShader != null) {
            final Bitmap ob = frostBmp;
            final BitmapShader os = shader;
            frostBmp = b;
            shader = frostAltShader;
            frostAltBmp = ob;
            frostAltShader = os;
        } else {
            frostAltBmp = frostBmp;
            frostAltShader = shader;
            frostBmp = b;
            shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
        frost.setShader(shader);
    }

    /**
     * Copies {@code src} into the reusable live-bake work bitmap (main thread only) and marks it
     * busy. Returns null when the fast path does not apply (non-ARGB_8888 / hardware / unpremultiplied
     * source, released, allocation failure) so the caller falls back to an owned copy.
     */
    private Bitmap copyIntoLiveWork(Bitmap src) {
        if (src.getConfig() != Bitmap.Config.ARGB_8888 || !src.isPremultiplied()) return null;
        final int bw = src.getWidth(), bh = src.getHeight();
        if (bw <= 0 || bh <= 0) return null;
        synchronized (liveWorkLock) {
            if (liveWorkReleased || liveWorkBusy) return null;
            Bitmap wb = liveWorkBmp;
            if (wb == null || wb.isRecycled() || wb.getWidth() != bw || wb.getHeight() != bh
                    || wb.getConfig() != Bitmap.Config.ARGB_8888) {
                if (wb != null && !wb.isRecycled()) wb.recycle();
                liveWorkBmp = null;
                try {
                    wb = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                } catch (RuntimeException | OutOfMemoryError e) {
                    liveWorkCanvas = null;
                    return null;
                }
                liveWorkBmp = wb;
                if (liveWorkCanvas == null) liveWorkCanvas = new Canvas(wb);
                else liveWorkCanvas.setBitmap(wb);
            }
            wb.setHasAlpha(src.hasAlpha());
            liveWorkDst.set(0, 0, bw, bh);
            // SRC + explicit dst rect: exact 1:1 pixel copy regardless of bitmap densities.
            liveWorkCanvas.drawBitmap(src, null, liveWorkDst, liveCopyPaint);
            liveWorkBusy = true;
            return wb;
        }
    }

    /** Called once the bake no longer reads {@code work} (any thread). */
    private void finishLiveWork(Bitmap work, boolean owned) {
        if (work == null) return;
        if (owned) {
            if (!work.isRecycled()) work.recycle();
            return;
        }
        synchronized (liveWorkLock) {
            liveWorkBusy = false;
            if (liveWorkReleased && work == liveWorkBmp) {
                liveWorkBmp = null;
                liveWorkCanvas = null;
                if (!work.isRecycled()) work.recycle();
            }
        }
    }

    /** Marks this drawable released, cancels any active glow animation, and recycles held bitmaps. */
    void releaseRefracted() {
        released = true;
        liveBakePending = false;
        bakeGen++;
        cancelGlow();
        host.removeCallbacks(refractFadeTick);
        refractFadePosted = false;
        pendingSnap = null;
        pendingOptics = null;
        pendingSnapHash = 0L;
        pendingW = pendingH = 0;
        host.removeOnLayoutChangeListener(layoutListener);
        final Bitmap prevOld = prevRefractedBmp;
        prevRefractedBmp = null;
        prevRefractedShader = null;
        prevRefracted.setShader(null);
        refractBlendStartMs = 0L;
        refractBlendDurMs = 0L;
        final Bitmap prev = refractedBmp;
        refractedBmp = null;
        bakedAspect = 0f;
        bakedW = bakedH = 0;
        bakedRadius = 0f;
        refractedShader = null;
        refracted.setShader(null);
        recycleSafely(prev);
        if (prevOld != prev) recycleSafely(prevOld);
        // Frost backdrops are non-owning (HomeActivity / overlays own them): just drop the alt slot.
        frostAltBmp = null;
        frostAltShader = null;
        // Live-bake work buffer: recycle now if idle, else the bake thread recycles it on finish.
        synchronized (liveWorkLock) {
            liveWorkReleased = true;
            if (!liveWorkBusy) {
                final Bitmap wb = liveWorkBmp;
                liveWorkBmp = null;
                liveWorkCanvas = null;
                if (wb != null && !wb.isRecycled()) wb.recycle();
            }
        }
    }

    private void recycleSafely(final Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        if (host.isAttachedToWindow()) host.post(() -> { if (!bmp.isRecycled()) bmp.recycle(); });
        else bmp.recycle();
    }

    /** Enables or disables the chromatic dispersion prism rim. */
    void setPrismatic(boolean on) {
        prismatic = on;
        invalidateSelf();
    }

    /**
     * Updates the dynamic studio Fresnel rim catchlight direction {@code (dx, dy)} and blend
     * {@code mix} in {@code [0..1]}, leaning subtly toward the focused TV item.
     */
    void setLightDirection(float dx, float dy, float mix) {
        float len = (float) Math.hypot(dx, dy);
        float clampedMix;
        if (len > 1e-4f) {
            dx /= len;
            dy /= len;
            clampedMix = GlassSpring.clamp(mix, 0f, 1f);
        } else {
            dx = -0.60f;
            dy = -0.80f;
            clampedMix = 0f;
        }
        if (Math.abs(dx - lightDirX) < 1e-3f
                && Math.abs(dy - lightDirY) < 1e-3f
                && Math.abs(clampedMix - lightMix) < 1e-3f) {
            return;
        }
        lightDirX = dx;
        lightDirY = dy;
        lightMix = clampedMix;
        invalidateSelf();
    }

    /**
     * Triggers a {@code bilalgursen/liquid-glass} {@code GLOW} radiance flash at normalized
     * coordinates {@code (normX, normY)} in {@code [0..1]}, animated via an idle-free
     * Choreographer callback using {@link GlassSpring#GLOW_RISE} -> 0.16s hold ->
     * {@link GlassSpring#GLOW_FADE}.
     */
    void triggerGlow(float normX, float normY) {
        if (released) return;
        glowNormX = GlassSpring.clamp(normX, 0f, 1f);
        glowNormY = GlassSpring.clamp(normY, 0f, 1f);
        if (GlassConfig.lighterMode() || !host.isAttachedToWindow()) {
            cancelGlow();
            invalidateSelf();
            return;
        }
        glowHold = GLOW_HOLD_SEC;
        if (!glowRunning) {
            glowRunning = true;
            glowLastNanos = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
        invalidateSelf();
    }

    private void cancelGlow() {
        if (glowRunning) {
            Choreographer.getInstance().removeFrameCallback(this);
            glowRunning = false;
        }
        glowLastNanos = 0L;
        glowHold = 0f;
        glowState.snap(0f);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        glowRunning = false;
        if (released || !host.isAttachedToWindow() || GlassConfig.lighterMode()) {
            glowLastNanos = 0L;
            glowHold = 0f;
            glowState.snap(0f);
            invalidateSelf();
            return;
        }
        float dt = glowLastNanos == 0L ? (1f / 60f) : (frameTimeNanos - glowLastNanos) * 1e-9f;
        glowLastNanos = frameTimeNanos;
        dt = GlassSpring.clamp(dt, 0f, 0.05f);

        boolean holding = glowHold > 0f;
        if (holding) glowHold = Math.max(0f, glowHold - dt);
        boolean moving = GlassSpring.step(glowState, holding ? 1f : 0f,
                holding ? GlassSpring.GLOW_RISE : GlassSpring.GLOW_FADE, dt);
        moving |= holding;

        invalidateSelf();

        if (moving && !released && host.isAttachedToWindow()) {
            glowRunning = true;
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            glowLastNanos = 0L;
            if (!moving) {
                glowState.snap(0f);
            }
        }
    }

    /**
     * Computes the resting screen position of {@code host} by summing layout offsets up to the
     * window root, ignoring active scale/translation animations (e.g. Dropdown spring-open).
     */
    private boolean geometryMatches(float w, float h) {
        if (bakedW <= 0 || bakedH <= 0) return false;
        if (Math.abs(w - bakedW) > 1.5f || Math.abs(h - bakedH) > 1.5f) return false;
        if (Math.abs(radius - bakedRadius) > 0.75f) return false;
        restingPosition(host, loc);
        return Math.abs(loc[0] - bakedLeft) <= 2 && Math.abs(loc[1] - bakedTop) <= 2;
    }

    private static void restingPosition(View v, int[] out) {
        int x = 0, y = 0;
        View cur = v;
        while (cur != null) {
            x += cur.getLeft() - cur.getScrollX();
            y += cur.getTop() - cur.getScrollY();
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        out[0] = x;
        out[1] = y;
    }

    /** Asynchronously bakes an optical refraction bitmap from the given screen snapshot. */
    void bakeRefractionAsync(final Bitmap snapshot, final int clarity, final boolean dispersion) {
        GlassOptics o = clearPill
                ? GlassOptics.clearPill(clarity, dispersion, GlassConfig.rimMirror())
                : GlassOptics.popover(clarity, dispersion, GlassConfig.rimMirror());
        bakeRefractionAsync(snapshot, o);
    }

    /** Asynchronously bakes a {@link GlassOptics} surface bitmap from the given screen snapshot. */
    void bakeRefractionAsync(final Bitmap snapshot, final GlassOptics optics) {
        if (released) return;
        final int gen = ++bakeGen;
        if (optics == null) return;
        this.optics = optics;
        if (snapshot == null || snapshot.isRecycled()
                || !GlassConfig.refract() || GlassConfig.lighterMode()) {
            pendingSnap = null;
            pendingOptics = null;
            pendingSnapHash = 0L;
            pendingW = pendingH = 0;
            return;
        }
        pendingSnap = snapshot;
        pendingOptics = optics;
        pendingSnapHash = snapshotFingerprint(snapshot);
        final Runnable run = () -> {
            if (released || gen != bakeGen || snapshot.isRecycled()) return;
            final int w = host.getWidth();
            final int h = host.getHeight();
            if (w <= 0 || h <= 0) return;
            pendingW = w;
            pendingH = h;
            restingPosition(host, loc);
            final int left = loc[0];
            final int top = loc[1];
            final float rad = radius;
            final int sw = host.getResources().getDisplayMetrics().widthPixels;
            final int sh = host.getResources().getDisplayMetrics().heightPixels;
            final long snapHash = pendingSnapHash;
            final BakeKey key = new BakeKey(snapHash, sw, sh, left, top,
                    w, h, rad, optics);
            Bitmap cached = cacheTake(key);
            if (cached != null) {
                setRefracted(cached, w, h, left, top, rad, optics);
                return;
            }
            final Bitmap workSnap;
            try {
                workSnap = snapshot.copy(Bitmap.Config.ARGB_8888, false);
            } catch (RuntimeException e) {
                return;
            }
            if (workSnap == null) return;
            LiquidGlass.EXECUTOR.execute(() -> {
                try {
                    if (released || gen != bakeGen || workSnap.isRecycled()) return;
                    final Bitmap baked = LiquidGlass.bakeFromSnapshot(
                            workSnap, sw, sh, left, top, w, h, rad, optics);
                    if (baked == null) return;
                    cachePut(key, baked);
                    host.post(() -> {
                        Drawable bg = host.getBackground();
                        boolean active = !released && gen == bakeGen && host.isAttachedToWindow()
                                && (bg == FrostDrawable.this || !(bg instanceof FrostDrawable))
                                && host.getWidth() == w && host.getHeight() == h;
                        if (active) setRefracted(baked, w, h, left, top, rad, optics);
                        else if (!baked.isRecycled()) baked.recycle();
                    });
                } finally {
                    if (!workSnap.isRecycled()) workSnap.recycle();
                }
            });
        };
        if (host.getWidth() > 0 && host.getHeight() > 0) run.run();
        else host.post(run);
    }

    /** Applies a cached baked surface synchronously if one matches the current geometry. */
    private boolean tryCachedRefraction(int w, int h) {
        if (pendingSnap == null || pendingSnap.isRecycled() || pendingOptics == null) return false;
        if (pendingSnapHash == 0L) pendingSnapHash = snapshotFingerprint(pendingSnap);
        restingPosition(host, loc);
        int sw = host.getResources().getDisplayMetrics().widthPixels;
        int sh = host.getResources().getDisplayMetrics().heightPixels;
        BakeKey key = new BakeKey(pendingSnapHash, sw, sh, loc[0], loc[1], w, h, radius, pendingOptics);
        Bitmap cached = cacheTake(key);
        if (cached == null) return false;
        setRefracted(cached, w, h, loc[0], loc[1], radius, pendingOptics);
        return true;
    }

    private void applyInnerShadowAlpha() {
        int baseA = Color.alpha(innerShadowColor);
        int scaledA = (baseA * alpha + 127) / 255;
        innerShadow.setColor((innerShadowColor & 0x00FFFFFF) | (scaledA << 24));
    }

    private void applyOutlineAlpha() {
        int baseA = Color.alpha(outlineColor);
        int scaledA = (baseA * alpha + 127) / 255;
        outline.setColor((outlineColor & 0x00FFFFFF) | (scaledA << 24));
    }

    @Override
    protected void onBoundsChange(Rect b) {
        float w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        int cl = GlassConfig.clarity();

        washColors[0] = washTop;
        washColors[1] = washBottom;
        wash.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                washColors, null, Shader.TileMode.CLAMP));

        // Subtle bilalgursen/liquid-glass ivory top reflection.
        meniscus.setShader(new LinearGradient(
                b.left, b.top, b.left, b.top + Math.max(1f, h * (clearPill ? 0.42f : 0.28f)),
                clearPill ? MENISCUS_COLORS_PILL : MENISCUS_COLORS_PANEL,
                MENISCUS_STOPS, Shader.TileMode.CLAMP));

        // Warm bottom caustic (1.0, 0.92, 0.86).
        caustic.setShader(new LinearGradient(
                b.left, b.bottom - Math.max(1f, h * 0.26f), b.left, b.bottom,
                clearPill ? CAUSTIC_COLORS_PILL : CAUSTIC_COLORS_PANEL,
                CAUSTIC_STOPS, Shader.TileMode.CLAMP));

        innerShadowColor = GlassConfig.rimInnerShadow(cl);
        applyInnerShadowAlpha();

        prismColors[0] = GlassConfig.prismCool(cl);
        prismColors[1] = 0x00FFFFFF;
        prismColors[2] = 0x00FFFFFF;
        prismColors[3] = GlassConfig.prismWarm(cl);
        prismRim.setShader(new LinearGradient(b.left, b.top, b.left + w * 0.65f, b.bottom,
                prismColors, PRISM_STOPS, Shader.TileMode.CLAMP));

        rimColors[0] = rimTopLeft;
        rimColors[1] = rimMid;
        rimColors[2] = rimBottomRight;
        rim.setShader(new LinearGradient(b.left, b.top, b.left + w * 0.50f, b.bottom,
                rimColors, RIM_STOPS, Shader.TileMode.CLAMP));

        topCatchlight.setShader(new LinearGradient(
                b.left, b.top, b.left, b.top + Math.max(1f, h * 0.30f),
                clearPill ? CATCHLIGHT_COLORS_PILL : CATCHLIGHT_COLORS_PANEL,
                CATCHLIGHT_STOPS, Shader.TileMode.CLAMP));

        float outW = optics != null ? optics.outlineWidthPx : (0.5f * Ui.density);
        float outA = optics != null ? optics.outlineAlpha : 0.17f;
        int outRgb = (optics != null ? optics.outlineColor : 0x000000) & 0x00FFFFFF;
        outline.setStrokeWidth(Math.max(0.5f, outW));
        outlineColor = (Math.round(GlassSpring.clamp(outA, 0f, 1f) * 255f) << 24) | outRgb;
        applyOutlineAlpha();

        float rimWMult = optics != null ? Math.max(0.5f, optics.rimWidth) : 1f;
        aimedRim.setStrokeWidth(Math.max(1f, Ui.density * (clearPill ? 1.15f : 1.05f) * rimWMult));
        aimedRimShader = new SweepGradient(b.centerX(), b.centerY(),
                clearPill ? AIMED_COLORS_PILL : AIMED_COLORS_PANEL, AIMED_STOPS);
        aimedRim.setShader(aimedRimShader);

        float glowRad = Math.max(Ui.dp(60), Math.max(w, h) * 0.50f);
        glowShader = new RadialGradient(0f, 0f, glowRad,
                GLOW_COLORS, GLOW_STOPS, Shader.TileMode.CLAMP);
        glowPaint.setShader(glowShader);
    }

    @Override
    public void draw(Canvas c) {
        r.set(getBounds());
        if (r.width() <= 0 || r.height() <= 0) return;

        if (refractedShader == null && pendingSnap != null) {
            tryCachedRefraction(Math.round(r.width()), Math.round(r.height()));
        }
        boolean useRefracted = refractedShader != null && refractedBmp != null && !refractedBmp.isRecycled()
                && GlassConfig.refract() && !GlassConfig.lighterMode()
                && geometryMatches(r.width(), r.height());

        boolean rounded = radius > Ui.dp(4);
        boolean hasRim = (rimColor != 0 || rimTopLeft != 0)
                && (optics == null || optics.rim > 0f || optics.fresnel > 0f);

        if (useRefracted) {
            // Baked bilalgursen/liquid-glass surface already includes refraction, frost, tint,
            // top reflection, 3-band inner shading, MIRROR rim, Fresnel, caustic, border, outline.
            if (prevRefractedShader != null && prevRefractedBmp != null
                    && !prevRefractedBmp.isRecycled() && refractBlendDurMs > 0) {
                float rawT = (SystemClock.uptimeMillis() - refractBlendStartMs) / (float) refractBlendDurMs;
                float t = GlassSpring.clamp(rawT, 0f, 1f);
                float eased = 1f - (1f - t) * (1f - t) * (1f - t);

                m.setScale(r.width() / prevRefractedBmp.getWidth(), r.height() / prevRefractedBmp.getHeight());
                m.postTranslate(r.left, r.top);
                prevRefractedShader.setLocalMatrix(m);
                prevRefracted.setAlpha(alpha);
                c.drawRoundRect(r, radius, radius, prevRefracted);

                m.setScale(r.width() / refractedBmp.getWidth(), r.height() / refractedBmp.getHeight());
                m.postTranslate(r.left, r.top);
                refractedShader.setLocalMatrix(m);
                refracted.setAlpha(Math.round(alpha * eased));
                c.drawRoundRect(r, radius, radius, refracted);
                refracted.setAlpha(alpha);

                if (t < 1f || !refractFadePosted) {
                    scheduleRefractFade();
                }
            } else {
                m.setScale(r.width() / refractedBmp.getWidth(), r.height() / refractedBmp.getHeight());
                m.postTranslate(r.left, r.top);
                refractedShader.setLocalMatrix(m);
                c.drawRoundRect(r, radius, radius, refracted);
            }
            // Baked surface already contains rim, Fresnel, caustic, reflection and outline.
        } else {
            if (shader != null && frostBmp != null && !frostBmp.isRecycled()) {
                host.getLocationOnScreen(loc);
                float x = loc[0] - host.getTranslationX(), y = loc[1] - host.getTranslationY();
                m.setScale(scale, scale);
                m.postTranslate(-x, -y);
                shader.setLocalMatrix(m);
                c.drawRoundRect(r, radius, radius, frost);
            }
            c.drawRoundRect(r, radius, radius, wash);

            if (optics == null || optics.reflection > 0f) {
                c.drawRoundRect(r, radius, radius, meniscus);
            }
            if (rounded && hasRim && (optics == null || optics.caustic > 0f)) {
                c.drawRoundRect(r, radius, radius, caustic);
            }

            if (hasRim) {
                if (rounded) {
                    float inShadow = Ui.dp(1.6f);
                    r.set(getBounds());
                    r.inset(inShadow, inShadow);
                    c.drawRoundRect(r, Math.max(0f, radius - inShadow), Math.max(0f, radius - inShadow), innerShadow);

                    if (prismatic && !GlassConfig.lighterMode()) {
                        float inPrism = Ui.dp(0.85f);
                        r.set(getBounds());
                        r.inset(inPrism, inPrism);
                        c.drawRoundRect(r, Math.max(0f, radius - inPrism), Math.max(0f, radius - inPrism), prismRim);
                    }
                }

                float inRim = rim.getStrokeWidth() * 0.5f;
                r.set(getBounds());
                r.inset(inRim, inRim);
                c.drawRoundRect(r, Math.max(0f, radius - inRim), Math.max(0f, radius - inRim), rim);

                if (rounded && lightMix > 0.01f && aimedRimShader != null) {
                    drawAimedRim(c);
                }

                if (rounded) {
                    float inTop = topCatchlight.getStrokeWidth() * 0.5f;
                    r.set(getBounds());
                    r.inset(inTop, inTop);
                    c.drawRoundRect(r, Math.max(0f, radius - inTop), Math.max(0f, radius - inTop), topCatchlight);
                }

                if (Color.alpha(outlineColor) > 0 && (optics == null || optics.outlineAlpha > 0f)) {
                    float inOut = outline.getStrokeWidth() * 0.5f;
                    r.set(getBounds());
                    r.inset(inOut, inOut);
                    c.drawRoundRect(r, Math.max(0f, radius - inOut), Math.max(0f, radius - inOut), outline);
                }
            }
        }

        float glowLevel = glowState.x * GLOW_SELECT;
        if (glowLevel > 0.002f && glowShader != null && !GlassConfig.lighterMode()) {
            r.set(getBounds());
            float gx = r.left + r.width() * glowNormX;
            float gy = r.top + r.height() * glowNormY;
            glowMatrix.setTranslate(gx, gy);
            glowShader.setLocalMatrix(glowMatrix);
            glowPaint.setAlpha(Math.round(GlassSpring.clamp(glowLevel, 0f, 1f) * alpha));
            c.drawRoundRect(r, radius, radius, glowPaint);
        }
    }

    private void drawAimedRim(Canvas c) {
        r.set(getBounds());
        float angleDeg = (float) Math.toDegrees(Math.atan2(lightDirY, lightDirX));
        rimMatrix.setRotate(angleDeg, r.centerX(), r.centerY());
        aimedRimShader.setLocalMatrix(rimMatrix);
        aimedRim.setAlpha(Math.round(alpha * lightMix));
        float inAim = aimedRim.getStrokeWidth() * 0.5f;
        r.inset(inAim, inAim);
        c.drawRoundRect(r, Math.max(0f, radius - inAim), Math.max(0f, radius - inAim), aimedRim);
    }

    /** Fades the whole material (used when the top bar dissolves into separate buttons). */
    @Override
    public void setAlpha(int a) {
        alpha = a;
        frost.setAlpha(a);
        refracted.setAlpha(a);
        prevRefracted.setAlpha(a);
        wash.setAlpha(a);
        meniscus.setAlpha(a);
        caustic.setAlpha(a);
        applyInnerShadowAlpha();
        prismRim.setAlpha(a);
        rim.setAlpha(a);
        topCatchlight.setAlpha(a);
        applyOutlineAlpha();
        invalidateSelf();
    }

    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter f) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
