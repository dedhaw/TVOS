package com.halo.tvhome;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * Lightweight, allocation-free Liquid Glass drawable porting the resting, focused, and pressed
 * visual language of bilalgursen/liquid-glass for interactive controls without heavy snapshots.
 */
final class LiquidGlassDrawable extends Drawable {
    private static final float EPSILON = 0.002f;
    private static final int GROOVE_COLOR = 0x1C040610;
    private static final int OUTLINE_COLOR = 0x2B000000;

    private final float radiusPx;
    private final int fillTop;
    private final int fillBottom;
    private final int rimTopLeft;
    private final int rimMid;
    private final int rimBottomRight;
    private final boolean warmCaustic;
    private final boolean outerOutline;
    private final boolean hasFill;
    private final boolean hasRim;
    private final boolean solidWhiteFocus;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reflectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint causticPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF rect = new RectF();
    private final Matrix shaderMatrix = new Matrix();

    private int alpha = 255;
    private float light;
    private float glow;

    LiquidGlassDrawable(float radiusPx, int fillTop, int fillBottom,
                        int rimTopLeft, int rimMid, int rimBottomRight,
                        boolean warmCaustic, boolean outerOutline) {
        this.radiusPx = Math.max(0f, radiusPx);
        this.fillTop = fillTop;
        this.fillBottom = fillBottom;
        this.rimTopLeft = rimTopLeft;
        this.rimMid = rimMid;
        this.rimBottomRight = rimBottomRight;
        this.warmCaustic = warmCaustic;
        this.outerOutline = outerOutline;
        this.hasFill = Color.alpha(fillTop) != 0 || Color.alpha(fillBottom) != 0;
        this.hasRim = Color.alpha(rimTopLeft) != 0
                || Color.alpha(rimMid) != 0
                || Color.alpha(rimBottomRight) != 0;
        this.solidWhiteFocus = isBrightWhite(fillTop) && isBrightWhite(fillBottom);

        fillPaint.setStyle(Paint.Style.FILL);
        reflectionPaint.setStyle(Paint.Style.FILL);
        causticPaint.setStyle(Paint.Style.FILL);
        lightPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);

        groovePaint.setStyle(Paint.Style.STROKE);
        groovePaint.setStrokeWidth(Math.max(1f, Ui.density * 1.0f));

        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(Math.max(1f, Ui.density * 1.0f));

        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(Math.max(1f, Ui.density * 0.5f));

        applyAlphas();
    }

    private static boolean isBrightWhite(int color) {
        return Color.alpha(color) >= 210
                && Color.red(color) >= 230
                && Color.green(color) >= 230
                && Color.blue(color) >= 230;
    }

    void setLight(float amount) {
        float clamped = amount < 0f ? 0f : (amount > 1f ? 1f : amount);
        if (Math.abs(clamped - light) <= EPSILON) return;
        light = clamped;
        lightPaint.setAlpha(Math.round(alpha * light));
        invalidateSelf();
    }

    void setGlow(float amount) {
        float clamped = amount < 0f ? 0f : (amount > 1f ? 1f : amount);
        if (Math.abs(clamped - glow) <= EPSILON) return;
        glow = clamped;
        glowPaint.setAlpha(Math.round(alpha * glow));
        invalidateSelf();
    }

    /** Unwraps StateListDrawable / LayerDrawable / DrawableWrapper to find any active LiquidGlassDrawable. */
    static LiquidGlassDrawable findIn(Drawable d) {
        if (d == null) return null;
        if (d instanceof LiquidGlassDrawable) return (LiquidGlassDrawable) d;
        if (d instanceof StateListDrawable) {
            Drawable current = d.getCurrent();
            return current != d ? findIn(current) : null;
        }
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            for (int i = ld.getNumberOfLayers() - 1; i >= 0; i--) {
                LiquidGlassDrawable found = findIn(ld.getDrawable(i));
                if (found != null) return found;
            }
            return null;
        }
        if (d instanceof DrawableWrapper) {
            Drawable inner = ((DrawableWrapper) d).getDrawable();
            return inner != d ? findIn(inner) : null;
        }
        return null;
    }

    private void applyAlphas() {
        fillPaint.setAlpha(alpha);
        reflectionPaint.setAlpha(alpha);
        causticPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
        groovePaint.setColor(scaleColorAlpha(GROOVE_COLOR, alpha));
        outlinePaint.setColor(scaleColorAlpha(OUTLINE_COLOR, alpha));
        lightPaint.setAlpha(Math.round(alpha * light));
        glowPaint.setAlpha(Math.round(alpha * glow));
    }

    private static int scaleColorAlpha(int color, int alphaScale) {
        int scaled = (Color.alpha(color) * alphaScale + 127) / 255;
        return (color & 0x00FFFFFF) | (scaled << 24);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        float w = b.width();
        float h = b.height();
        if (w <= 0f || h <= 0f) return;

        if (hasFill) {
            fillPaint.setShader(new LinearGradient(
                    b.left, b.top, b.left, b.bottom,
                    fillTop, fillBottom, Shader.TileMode.CLAMP));
        } else {
            fillPaint.setShader(null);
        }

        // Warm-ivory top reflection wash across top 45%.
        reflectionPaint.setShader(new LinearGradient(
                b.left, b.top, b.left, b.top + Math.max(1f, h * 0.45f),
                new int[] {0x36FFFDF6, 0x0AFFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

        if (warmCaustic) {
            causticPaint.setShader(new LinearGradient(
                    b.left, b.bottom - Math.max(1f, h * 0.28f), b.left, b.bottom,
                    new int[] {0x00FFFFFF, 0x22FFEBD8},
                    new float[] {0f, 1f}, Shader.TileMode.CLAMP));
        } else {
            causticPaint.setShader(null);
        }

        if (hasRim) {
            rimPaint.setShader(new LinearGradient(
                    b.left, b.top, b.left + w * 0.50f, b.bottom,
                    new int[] {rimTopLeft, rimMid, rimBottomRight},
                    new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        } else {
            rimPaint.setShader(null);
        }

        // Live focus LIGHT radial glow across top-center.
        RadialGradient lightShader = new RadialGradient(
                0f, 0f, 1f,
                new int[] {0x3DFFFFFF, 0x18FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        float lightRx = Math.max(1f, w * 0.65f);
        float lightRy = Math.max(1f, Math.max(h * 0.62f, Math.min(w * 0.45f, h * 0.90f)));
        shaderMatrix.reset();
        shaderMatrix.setScale(lightRx, lightRy);
        shaderMatrix.postTranslate(b.left + w * 0.5f, b.top + h * 0.10f);
        lightShader.setLocalMatrix(shaderMatrix);
        lightPaint.setShader(lightShader);

        // Live press GLOW radial radiance centered in the surface.
        RadialGradient glowShader = new RadialGradient(
                0f, 0f, 1f,
                new int[] {0x88FFFFFF, 0x38FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
        float glowRx = Math.max(1f, w * 0.58f);
        float glowRy = Math.max(1f, h * 0.72f);
        shaderMatrix.reset();
        shaderMatrix.setScale(glowRx, glowRy);
        shaderMatrix.postTranslate(b.centerX(), b.centerY());
        glowShader.setLocalMatrix(shaderMatrix);
        glowPaint.setShader(glowShader);
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float w = b.width();
        float h = b.height();
        if (w <= 0f || h <= 0f) return;

        float effRadius = Math.min(radiusPx, Math.min(w, h) * 0.5f);

        // 1. Base vertical tinted fill
        if (hasFill) {
            rect.set(b);
            c.drawRoundRect(rect, effRadius, effRadius, fillPaint);
        }

        // 2. Warm-ivory top reflection wash
        rect.set(b);
        c.drawRoundRect(rect, effRadius, effRadius, reflectionPaint);

        // 3. Subtle inner bevel contrast groove when rounded & not solid white focus
        if (!solidWhiteFocus && effRadius > Ui.density * 3f) {
            float inGroove = Ui.density * 1.4f;
            if (w > inGroove * 2f && h > inGroove * 2f) {
                rect.set(b);
                rect.inset(inGroove, inGroove);
                float rGroove = Math.max(0f, effRadius - inGroove);
                c.drawRoundRect(rect, rGroove, rGroove, groovePaint);
            }
        }

        // 4. Warm bottom caustic crescent
        if (warmCaustic) {
            rect.set(b);
            c.drawRoundRect(rect, effRadius, effRadius, causticPaint);
        }

        // 5. Crisp studio Fresnel bevel rim (1dp)
        if (hasRim) {
            float inRim = rimPaint.getStrokeWidth() * 0.5f;
            rect.set(b);
            rect.inset(inRim, inRim);
            float rRim = Math.max(0f, effRadius - inRim);
            c.drawRoundRect(rect, rRim, rRim, rimPaint);
        }

        // 6. Subtle dark outer hairline outline (0.5dp) when not solid focus
        if (outerOutline && !solidWhiteFocus) {
            float inOutline = outlinePaint.getStrokeWidth() * 0.5f;
            rect.set(b);
            rect.inset(inOutline, inOutline);
            float rOutline = Math.max(0f, effRadius - inOutline);
            c.drawRoundRect(rect, rOutline, rOutline, outlinePaint);
        }

        // 7. Live Focus LIGHT overlay
        if (light > EPSILON) {
            rect.set(b);
            c.drawRoundRect(rect, effRadius, effRadius, lightPaint);
        }

        // 8. Live Press GLOW overlay
        if (glow > EPSILON) {
            rect.set(b);
            c.drawRoundRect(rect, effRadius, effRadius, glowPaint);
        }
    }

    @Override
    public void getOutline(Outline outline) {
        Rect b = getBounds();
        if (b.isEmpty()) {
            outline.setEmpty();
            return;
        }
        float effRadius = Math.min(radiusPx, Math.min(b.width(), b.height()) * 0.5f);
        if (effRadius > 0f) {
            outline.setRoundRect(b, effRadius);
        } else {
            outline.setRect(b);
        }
        int maxFillA = Math.max(Color.alpha(fillTop), Color.alpha(fillBottom));
        outline.setAlpha((alpha / 255f) * (maxFillA / 255f));
    }

    @Override
    public void setAlpha(int a) {
        int clamped = a < 0 ? 0 : (a > 255 ? 255 : a);
        if (clamped == alpha) return;
        alpha = clamped;
        applyAlphas();
        invalidateSelf();
    }

    @Override
    public int getAlpha() {
        return alpha;
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        fillPaint.setColorFilter(cf);
        reflectionPaint.setColorFilter(cf);
        groovePaint.setColorFilter(cf);
        causticPaint.setColorFilter(cf);
        rimPaint.setColorFilter(cf);
        outlinePaint.setColorFilter(cf);
        lightPaint.setColorFilter(cf);
        glowPaint.setColorFilter(cf);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
