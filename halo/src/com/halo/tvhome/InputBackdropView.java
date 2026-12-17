package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Renders the Halo Home wallpaper full-screen with an EVEN_ODD rounded-rect cutout
 * over the live {@link android.media.tv.TvView} preview, framed by a Liquid Glass bevel.
 * Keeps {@link #onDraw(Canvas)} completely allocation-free for SDK 28 SurfaceView compositing.
 */
final class InputBackdropView extends View {
    private static final int FALLBACK_BG = 0xFF0E111A;
    private static final int DIM_OVERLAY = 0x38080A12;
    private static final int SHADOW_RING = 0x44000000;

    private final Paint wallpaperPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint prismPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint catchlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path cutoutPath = new Path();
    private final RectF cutout = new RectF();
    private final RectF tmpRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();

    private Bitmap wallpaper;
    private BitmapShader wallpaperShader;
    private float cutoutRadius;
    private float shadowOut;
    private float prismOut;
    private float catchIn;

    InputBackdropView(Context c) {
        super(c);
        fallbackPaint.setStyle(Paint.Style.FILL);
        fallbackPaint.setColor(FALLBACK_BG);

        dimPaint.setStyle(Paint.Style.FILL);
        dimPaint.setColor(DIM_OVERLAY);

        shadowPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setColor(SHADOW_RING);

        prismPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStyle(Paint.Style.STROKE);
        catchlightPaint.setStyle(Paint.Style.STROKE);

        cutoutPath.setFillType(Path.FillType.EVEN_ODD);
    }

    /** Sets the backdrop wallpaper without recycling the caller's bitmap. */
    void setWallpaper(Bitmap b) {
        wallpaper = b;
        wallpaperShader = (b != null && !b.isRecycled())
                ? new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                : null;
        wallpaperPaint.setShader(wallpaperShader);
        rebuildGeometry(getWidth(), getHeight());
        invalidate();
    }

    /** Sets the transparent rounded-rectangle cutout where the live preview sits underneath. */
    void setCutout(float left, float top, float right, float bottom, float radiusPx) {
        cutout.set(left, top, right, bottom);
        cutoutRadius = Math.max(0f, radiusPx);
        rebuildGeometry(getWidth(), getHeight());
        invalidate();
    }

    /** Refreshes Liquid Glass frame paints from {@link GlassConfig}. */
    void refreshGlass() {
        rebuildGeometry(getWidth(), getHeight());
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        rebuildGeometry(w, h);
    }

    private void rebuildGeometry(int w, int h) {
        if (w <= 0 || h <= 0) return;

        cutoutPath.reset();
        cutoutPath.setFillType(Path.FillType.EVEN_ODD);
        cutoutPath.addRect(0f, 0f, w, h, Path.Direction.CW);
        boolean hasCutout = cutout.width() > 0f && cutout.height() > 0f;
        if (hasCutout) {
            cutoutPath.addRoundRect(cutout, cutoutRadius, cutoutRadius, Path.Direction.CW);
        }

        if (wallpaper != null && !wallpaper.isRecycled() && wallpaperShader != null) {
            float bw = wallpaper.getWidth();
            float bh = wallpaper.getHeight();
            if (bw > 0f && bh > 0f) {
                float scale = Math.max(w / bw, h / bh);
                float dx = (w - bw * scale) * 0.5f;
                float dy = (h - bh * scale) * 0.5f;
                shaderMatrix.reset();
                shaderMatrix.setScale(scale, scale);
                shaderMatrix.postTranslate(dx, dy);
                wallpaperShader.setLocalMatrix(shaderMatrix);
            }
        }

        dimPaint.setColor(DIM_OVERLAY);

        if (!hasCutout) return;

        int cl = GlassConfig.clarity();
        float d = Ui.density;

        float shadowW = Math.max(1f, d * 3f);
        shadowPaint.setStrokeWidth(shadowW);
        shadowPaint.setColor(SHADOW_RING);
        shadowOut = shadowW * 0.5f;

        float prismW = Math.max(1f, d * 1.25f);
        prismPaint.setStrokeWidth(prismW);
        prismOut = d * 0.9f;

        float rimW = Math.max(1f, d * 1.1f);
        rimPaint.setStrokeWidth(rimW);

        float catchW = Math.max(1f, d);
        catchlightPaint.setStrokeWidth(catchW);
        catchIn = catchW * 0.5f;

        prismPaint.setShader(new LinearGradient(
                cutout.left, cutout.top,
                cutout.left + cutout.width() * 0.65f, cutout.bottom,
                new int[] {GlassConfig.prismCool(cl), 0x00FFFFFF, 0x00FFFFFF, GlassConfig.prismWarm(cl)},
                new float[] {0f, 0.35f, 0.68f, 1f}, Shader.TileMode.CLAMP));

        rimPaint.setShader(new LinearGradient(
                cutout.left, cutout.top,
                cutout.left + cutout.width() * 0.55f, cutout.bottom,
                new int[] {GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl)},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));

        catchlightPaint.setShader(new LinearGradient(
                cutout.left, cutout.top,
                cutout.left, cutout.top + Math.max(1f, cutout.height() * 0.24f),
                new int[] {0xB8FFFFFF, 0x22FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (wallpaper != null && !wallpaper.isRecycled() && wallpaperShader != null) {
            c.drawPath(cutoutPath, wallpaperPaint);
        } else {
            c.drawPath(cutoutPath, fallbackPaint);
        }
        c.drawPath(cutoutPath, dimPaint);

        if (cutout.width() > 0f && cutout.height() > 0f) {
            tmpRect.set(cutout);
            tmpRect.inset(-shadowOut, -shadowOut);
            c.drawRoundRect(tmpRect, cutoutRadius + shadowOut, cutoutRadius + shadowOut, shadowPaint);

            if (GlassConfig.dispersion() && !GlassConfig.lighterMode()) {
                tmpRect.set(cutout);
                tmpRect.inset(-prismOut, -prismOut);
                c.drawRoundRect(tmpRect, cutoutRadius + prismOut, cutoutRadius + prismOut, prismPaint);
            }

            tmpRect.set(cutout);
            c.drawRoundRect(tmpRect, cutoutRadius, cutoutRadius, rimPaint);

            tmpRect.set(cutout);
            tmpRect.inset(catchIn, catchIn);
            float cr = Math.max(0f, cutoutRadius - catchIn);
            c.drawRoundRect(tmpRect, cr, cr, catchlightPaint);
        }
    }
}
