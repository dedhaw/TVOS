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
 * The dock's glass: draws the frosted wallpaper exactly where the dock sits on screen (so it
 * reads as a blur of what is behind it), then a deep translucent tint, a 160° diagonal
 * specular sheen and a directional beveled rim. Corners are concentric with the icons:
 * dock radius = icon radius + padding.
 */
final class FrostDock extends View {
    private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint refracted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final RectF r = new RectF();
    private final int[] loc = new int[2];
    private BitmapShader shader;
    private BitmapShader refractedShader;
    private Bitmap refractedBmp;
    float radius;
    /** When true, scroll state is active — use the screen-space shader instead of refraction. */
    private boolean scrolling;

    FrostDock(Context c) {
        super(c);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1, Ui.dp(0.75f)));
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        setElevation(Ui.dp(10));
    }

    void setFrost(Bitmap b) {
        shader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        frost.setShader(shader);
        invalidate();
    }

    /** Baked optical-lens refraction bitmap for the dock region, or null to use the shader. */
    void setRefracted(Bitmap b) {
        refractedBmp = b;
        refractedShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        refracted.setShader(refractedShader);
        invalidate();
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
        int cl = GlassConfig.clarity();
        tint.setColor(GlassConfig.lighterMode() ? GlassConfig.dockTintLighter(cl) : GlassConfig.dockTint(cl));
        sheen.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                new int[] {GlassConfig.sheenTop(cl), 0x0AFFFFFF, 0x04FFFFFF, GlassConfig.sheenBottom(cl)},
                new float[] {0f, 0.38f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        rim.setShader(new LinearGradient(0, 0, w * 0.45f, h,
                new int[] {GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl)},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        r.set(0, 0, getWidth(), getHeight());
        // Refracted backdrop: drawn at rest, not scrolling, when refraction is enabled.
        boolean useRefracted = refractedShader != null && !scrolling && GlassConfig.refract()
                && !GlassConfig.lighterMode();
        if (useRefracted) {
            // The baked bitmap is half-resolution; scale it up to the dock's size.
            m.reset();
            m.setScale(getWidth() / (float) refractedBmp.getWidth(), getHeight() / (float) refractedBmp.getHeight());
            refractedShader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, refracted);
        } else if (shader != null) {
            getLocationOnScreen(loc);
            m.setTranslate(-loc[0], -loc[1]);
            shader.setLocalMatrix(m);
            c.drawRoundRect(r, radius, radius, frost);
        }
        c.drawRoundRect(r, radius, radius, tint);
        c.drawRoundRect(r, radius, radius, sheen);
        float in = rim.getStrokeWidth() / 2;
        r.inset(in, in);
        c.drawRoundRect(r, radius - in, radius - in, rim);
        // Subtle upper specular lip highlight along the top edge.
        lip.setStyle(Paint.Style.STROKE);
        lip.setStrokeWidth(Math.max(1, Ui.dp(0.75f)));
        lip.setColor(0x4DFFFFFF);
        r.set(0, 0, getWidth(), getHeight());
        r.inset(lip.getStrokeWidth() / 2, lip.getStrokeWidth() / 2 + Ui.dp(1f));
        c.drawRoundRect(r, radius - lip.getStrokeWidth() / 2, radius - lip.getStrokeWidth() / 2, lip);
    }
}
