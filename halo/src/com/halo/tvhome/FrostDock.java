package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * The dock's glass: draws the refracted/frosted wallpaper behind the dock, then a deep
 * translucent tint, a 160° diagonal specular sheen, an upper curved meniscus reflection,
 * an optical thickness inner shadow, an optional chromatic prism bevel, a directional Fresnel
 * rim, and a top-edge catchlight. Corners are concentric with the icons: dock radius = icon radius + padding.
 */
final class FrostDock extends View {
    private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint refracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meniscus = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint prismRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topCatchlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final RectF r = new RectF();
    private final int[] loc = new int[2];
    private BitmapShader shader;
    private Bitmap frostBmp;
    private BitmapShader refractedShader;
    private Bitmap refractedBmp;
    private float rimHalf;
    private float innerShadowIn;
    private float prismIn;
    private float topCatchHalf;
    float radius;
    /** When true, scroll state is active — use the screen-space shader instead of refraction. */
    private boolean scrolling;

    FrostDock(Context c) {
        super(c);
        innerShadow.setStyle(Paint.Style.STROKE);
        prismRim.setStyle(Paint.Style.STROKE);
        rim.setStyle(Paint.Style.STROKE);
        topCatchlight.setStyle(Paint.Style.STROKE);
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        setElevation(Ui.dp(10));
    }

    void setFrost(Bitmap b) {
        frostBmp = b;
        shader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        frost.setShader(shader);
        invalidate();
    }

    /** Baked optical-lens refraction bitmap for the dock region, or null to use the shader. */
    void setRefracted(Bitmap b) {
        final Bitmap prev = refractedBmp;
        refractedBmp = b;
        refractedShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        refracted.setShader(refractedShader);
        invalidate();
        if (prev != null && prev != b && !prev.isRecycled()) {
            if (isAttachedToWindow()) {
                post(() -> {
                    if (!prev.isRecycled()) prev.recycle();
                });
            } else {
                prev.recycle();
            }
        }
    }

    /** Clears the baked refraction bitmap and falls back to the screen-space frost shader. */
    void clearRefracted() {
        setRefracted(null);
    }

    void setScrolling(boolean s) {
        if (scrolling == s) return;
        scrolling = s;
        invalidate();
    }

    /** Re-applies paints after a GlassConfig change (clarity, lighter mode, refraction). */
    void refreshGlass() {
        onSizeChanged(getWidth(), getHeight(), getWidth(), getHeight());
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w <= 0 || h <= 0) return;
        int cl = GlassConfig.clarity();
        float rimW = Math.max(1f, Ui.density * 1.1f);
        rim.setStrokeWidth(rimW);
        rimHalf = rimW * 0.5f;

        innerShadow.setStrokeWidth(Math.max(1f, Ui.density * 1.25f));
        innerShadow.setColor(GlassConfig.rimInnerShadow(cl));
        innerShadowIn = rimW + Ui.density * 0.75f;

        prismRim.setStrokeWidth(Math.max(1f, Ui.density * 1.25f));
        prismIn = Ui.density * 0.9f;

        float topW = Math.max(1f, Ui.density);
        topCatchlight.setStrokeWidth(topW);
        topCatchHalf = topW * 0.5f;

        tint.setColor(GlassConfig.lighterMode() ? GlassConfig.dockTintLighter(cl) : GlassConfig.dockTint(cl));
        sheen.setShader(new LinearGradient(0, 0, w * 0.40f, h,
                new int[] {GlassConfig.sheenTop(cl), 0x0CFFFFFF, 0x03FFFFFF, GlassConfig.sheenBottom(cl)},
                new float[] {0f, 0.36f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        meniscus.setShader(new LinearGradient(0, 0, 0, Math.max(1f, h * 0.32f),
                new int[] {0x36FFFFFF, 0x0CFFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        prismRim.setShader(new LinearGradient(0, 0, w * 0.65f, h,
                new int[] {GlassConfig.prismCool(cl), 0x00FFFFFF, 0x00FFFFFF, GlassConfig.prismWarm(cl)},
                new float[] {0f, 0.35f, 0.68f, 1f}, Shader.TileMode.CLAMP));
        rim.setShader(new LinearGradient(0, 0, w * 0.55f, h,
                new int[] {GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl)},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        topCatchlight.setShader(new LinearGradient(0, 0, 0, Math.max(1f, h * 0.24f),
                new int[] {0xC0FFFFFF, 0x24FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        r.set(0, 0, w, h);
        // Refracted backdrop: drawn at rest, not scrolling, when refraction is enabled.
        boolean useRefracted = refractedShader != null && refractedBmp != null && !refractedBmp.isRecycled()
                && !scrolling && GlassConfig.refract() && !GlassConfig.lighterMode();
        if (useRefracted) {
            m.reset();
            m.setScale(w / (float) refractedBmp.getWidth(), h / (float) refractedBmp.getHeight());
            refractedShader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, refracted);
        } else if (shader != null && frostBmp != null && !frostBmp.isRecycled()) {
            getLocationOnScreen(loc);
            m.setTranslate(-loc[0], -loc[1]);
            shader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, frost);
        }
        c.drawRoundRect(r, radius, radius, tint);
        c.drawRoundRect(r, radius, radius, sheen);
        c.drawRoundRect(r, radius, radius, meniscus);

        // Optical thickness inner shadow groove inside the rim (skip when baked refraction already includes it).
        if (!useRefracted) {
            r.set(0, 0, w, h);
            r.inset(innerShadowIn, innerShadowIn);
            c.drawRoundRect(r, Math.max(0f, radius - innerShadowIn), Math.max(0f, radius - innerShadowIn), innerShadow);
        }

        if (GlassConfig.dispersion() && !GlassConfig.lighterMode()) {
            r.set(0, 0, w, h);
            r.inset(prismIn, prismIn);
            c.drawRoundRect(r, Math.max(0f, radius - prismIn), Math.max(0f, radius - prismIn), prismRim);
        }

        r.set(0, 0, w, h);
        r.inset(rimHalf, rimHalf);
        c.drawRoundRect(r, Math.max(0f, radius - rimHalf), Math.max(0f, radius - rimHalf), rim);

        r.set(0, 0, w, h);
        r.inset(topCatchHalf, topCatchHalf);
        c.drawRoundRect(r, Math.max(0f, radius - topCatchHalf), Math.max(0f, radius - topCatchHalf), topCatchlight);
    }
}
