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
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * Glass material for panels and top-bar pills: draws an optical refracted lens or blurred
 * snapshot of what sits behind it, then a tint wash, 160° diagonal specular sheen, upper
 * curved meniscus reflection, optical thickness groove, optional chromatic prism bevel,
 * directional Fresnel rim, and top-edge catchlight.
 */
final class FrostDrawable extends Drawable {
    private final View host;
    private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint refracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint wash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meniscus = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint prismRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topCatchlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final BitmapShader shader;
    private final Bitmap frostBmp;
    private Bitmap refractedBmp;
    private float bakedAspect;
    private BitmapShader refractedShader;
    private final float scale;
    private final float radius;
    private final int washTop, washBottom;
    private int rimColor;
    private int rimTopLeft = 0x40FFFFFF;
    private int rimMid = 0x20FFFFFF;
    private int rimBottomRight = 0x30FFFFFF;
    private int innerShadowColor;
    private boolean clearPill;
    private boolean prismatic;
    private boolean released;
    private final Matrix m = new Matrix();
    private final RectF r = new RectF();
    private final int[] loc = new int[2];

    FrostDrawable(View host, Bitmap snapshot, float radius, int washTop, int washBottom, int rimColor) {
        this(host, snapshot, radius, washTop, washBottom, rimColor, rimColor, rimColor, false);
    }

    /**
     * Liquid Glass variant: directional beveled rim (bright top-left → soft mid → bottom-right
     * caustic catchlight) and a 160° diagonal specular sheen. clearPill gives crisp crystal
     * glass for top-bar pills; panels keep deep legible frost.
     */
    FrostDrawable(View host, Bitmap snapshot, float radius, int washTop, int washBottom,
                  int rimTopLeft, int rimMid, int rimBottomRight, boolean clearPill) {
        this.host = host;
        this.radius = radius;
        this.washTop = washTop;
        this.washBottom = washBottom;
        frostBmp = snapshot;
        shader = snapshot == null ? null
                : new BitmapShader(snapshot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        scale = snapshot == null ? 1f
                : host.getResources().getDisplayMetrics().widthPixels / (float) snapshot.getWidth();
        frost.setShader(shader);
        this.rimTopLeft = rimTopLeft;
        this.rimMid = rimMid;
        this.rimBottomRight = rimBottomRight;
        this.rimColor = rimTopLeft;  // legacy path compatibility
        this.clearPill = clearPill;
        this.prismatic = GlassConfig.dispersion();
        sheen.setStyle(Paint.Style.FILL);
        meniscus.setStyle(Paint.Style.FILL);
        innerShadow.setStyle(Paint.Style.STROKE);
        innerShadow.setStrokeWidth(Math.max(1f, Ui.density * 1.2f));
        prismRim.setStyle(Paint.Style.STROKE);
        prismRim.setStrokeWidth(Math.max(1f, Ui.density * 1.15f));
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, Ui.density * (clearPill ? 1.1f : 1.0f)));
        topCatchlight.setStyle(Paint.Style.STROKE);
        topCatchlight.setStrokeWidth(Math.max(1f, Ui.density));
    }

    /** Sets a baked optical-lens refraction bitmap for this surface, or null to fall back to blur. */
    void setRefracted(Bitmap b) {
        if (released) {
            if (b != null && !b.isRecycled()) b.recycle();
            return;
        }
        final Bitmap prev = refractedBmp;
        refractedBmp = b;
        bakedAspect = (b != null && b.getHeight() > 0) ? b.getWidth() / (float) b.getHeight() : 0f;
        refractedShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        refracted.setShader(refractedShader);
        refracted.setAlpha(alpha);
        invalidateSelf();
        if (prev != b) recycleSafely(prev);
    }

    /** Marks this drawable released and recycles any held refraction bitmap. */
    void releaseRefracted() {
        released = true;
        final Bitmap prev = refractedBmp;
        refractedBmp = null;
        bakedAspect = 0f;
        refractedShader = null;
        refracted.setShader(null);
        recycleSafely(prev);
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
     * Computes the resting screen position of {@code host} by summing layout offsets up to the
     * window root, ignoring active scale/translation animations (e.g. Dropdown spring-open).
     */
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
        if (snapshot == null || snapshot.isRecycled() || !GlassConfig.refract() || GlassConfig.lighterMode()) return;
        final Runnable run = () -> {
            final int w = host.getWidth();
            final int h = host.getHeight();
            if (w <= 0 || h <= 0) return;
            restingPosition(host, loc);
            final int left = loc[0];
            final int top = loc[1];
            final int sw = host.getResources().getDisplayMetrics().widthPixels;
            final int sh = host.getResources().getDisplayMetrics().heightPixels;
            LiquidGlass.EXECUTOR.execute(() -> {
                if (snapshot.isRecycled()) return;
                final Bitmap baked = LiquidGlass.bakeFromSnapshot(
                        snapshot, sw, sh, left, top, w, h, radius, clarity, clearPill, dispersion);
                if (baked != null) {
                    host.post(() -> {
                        android.graphics.drawable.Drawable bg = host.getBackground();
                        boolean active = !released && host.isAttachedToWindow()
                                && (bg == FrostDrawable.this || !(bg instanceof FrostDrawable));
                        if (active) setRefracted(baked);
                        else if (!baked.isRecycled()) baked.recycle();
                    });
                }
            });
        };
        if (host.getWidth() > 0 && host.getHeight() > 0) run.run();
        else host.post(run);
    }

    private void applyInnerShadowAlpha() {
        int baseA = Color.alpha(innerShadowColor);
        int scaledA = (baseA * alpha + 127) / 255;
        innerShadow.setColor((innerShadowColor & 0x00FFFFFF) | (scaledA << 24));
    }

    @Override
    protected void onBoundsChange(Rect b) {
        float w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        int cl = GlassConfig.clarity();
        wash.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                washTop, washBottom, Shader.TileMode.CLAMP));
        // 160° diagonal specular sheen: top-left catchlight, clear center, subtle bottom-right bounce.
        sheen.setShader(new LinearGradient(b.left, b.top, b.left + w * 0.36f, b.bottom,
                new int[] {clearPill ? 0x48FFFFFF : 0x36FFFFFF, 0x0EFFFFFF, 0x04FFFFFF, clearPill ? 0x26FFFFFF : 0x1AFFFFFF},
                new float[] {0f, 0.38f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        // Soft upper-curve glossy dome meniscus reflection.
        meniscus.setShader(new LinearGradient(b.left, b.top, b.left, b.top + Math.max(1f, h * (clearPill ? 0.45f : 0.28f)),
                new int[] {clearPill ? 0x4CFFFFFF : 0x30FFFFFF, 0x0EFFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        innerShadowColor = GlassConfig.rimInnerShadow(cl);
        applyInnerShadowAlpha();
        prismRim.setShader(new LinearGradient(b.left, b.top, b.left + w * 0.65f, b.bottom,
                new int[] {GlassConfig.prismCool(cl), 0x00FFFFFF, 0x00FFFFFF, GlassConfig.prismWarm(cl)},
                new float[] {0f, 0.35f, 0.68f, 1f}, Shader.TileMode.CLAMP));
        // Directional beveled rim: bright top-left → soft sides → bottom-right caustic catchlight.
        rim.setShader(new LinearGradient(b.left, b.top, b.left + w * 0.50f, b.bottom,
                new int[] {rimTopLeft, rimMid, rimBottomRight},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        // Crisp top-edge Fresnel specular crescent.
        topCatchlight.setShader(new LinearGradient(b.left, b.top, b.left, b.top + Math.max(1f, h * 0.30f),
                new int[] {clearPill ? 0xCCFFFFFF : 0x88FFFFFF, clearPill ? 0x28FFFFFF : 0x18FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas c) {
        r.set(getBounds());
        if (r.width() <= 0 || r.height() <= 0) return;
        float curAspect = r.width() / r.height();
        boolean useRefracted = refractedShader != null && refractedBmp != null && !refractedBmp.isRecycled()
                && GlassConfig.refract() && !GlassConfig.lighterMode()
                && Math.abs(curAspect - bakedAspect) <= 0.12f;
        if (useRefracted) {
            m.setScale(r.width() / refractedBmp.getWidth(), r.height() / refractedBmp.getHeight());
            m.postTranslate(r.left, r.top);
            refractedShader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, refracted);
        } else if (shader != null && frostBmp != null && !frostBmp.isRecycled()) {
            // Resting position on screen (ignoring slide-in translation), so the glass
            // shows what will be behind it once it settles.
            host.getLocationOnScreen(loc);
            float x = loc[0] - host.getTranslationX(), y = loc[1] - host.getTranslationY();
            m.setScale(scale, scale);
            m.postTranslate(-x, -y);
            shader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, frost);
        }
        c.drawRoundRect(r, radius, radius, wash);
        c.drawRoundRect(r, radius, radius, sheen);
        c.drawRoundRect(r, radius, radius, meniscus);
        if (rimColor != 0 || rimTopLeft != 0) {
            boolean rounded = radius > Ui.dp(4);
            if (rounded) {
                if (!useRefracted) {
                    float inShadow = Ui.dp(1.6f);
                    r.set(getBounds());
                    r.inset(inShadow, inShadow);
                    c.drawRoundRect(r, Math.max(0f, radius - inShadow), Math.max(0f, radius - inShadow), innerShadow);
                }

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

            if (rounded) {
                float inTop = topCatchlight.getStrokeWidth() * 0.5f;
                r.set(getBounds());
                r.inset(inTop, inTop);
                c.drawRoundRect(r, Math.max(0f, radius - inTop), Math.max(0f, radius - inTop), topCatchlight);
            }
        }
    }

    private int alpha = 255;

    /** Fades the whole material (used when the top bar dissolves into separate buttons). */
    @Override public void setAlpha(int a) {
        alpha = a;
        frost.setAlpha(a);
        refracted.setAlpha(a);
        wash.setAlpha(a);
        sheen.setAlpha(a);
        meniscus.setAlpha(a);
        applyInnerShadowAlpha();
        prismRim.setAlpha(a);
        rim.setAlpha(a);
        topCatchlight.setAlpha(a);
        invalidateSelf();
    }

    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter f) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
