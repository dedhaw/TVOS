package com.halo.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/**
 * The light layers of an {@link AppTile}, baked once and shared by every tile of the same size.
 *
 * <p>Squircles are not round rects, so the GPU renderer rasterizes each one on the CPU and uploads
 * a new mask for every distinct scale. Drawn live, a focus spring did that for up to six paths per
 * tile per frame. As bitmaps these layers only scale and fade, which costs the GPU next to nothing.
 */
final class TileLight {
    private static TileLight shared;

    /** Resting rim, baked at 1:1 because it is only fully visible at scale 1. */
    final Bitmap rest;
    /** Gloss, warm caustic, bright rim and prism, baked at the focused scale so they stay crisp. */
    final Bitmap focus;
    /** Press radiance. */
    final Bitmap press;

    private final int w, h;
    private final float radius;
    private final boolean prism;

    static TileLight get(int w, int h, float radius, boolean prism) {
        TileLight s = shared;
        if (s == null || !s.matches(w, h, radius, prism)) {
            s = new TileLight(w, h, radius, prism);
            shared = s;
        }
        return s;
    }

    boolean matches(int w, int h, float radius, boolean prism) {
        return this.w == w && this.h == h && this.radius == radius && this.prism == prism;
    }

    private TileLight(int w, int h, float radius, boolean prism) {
        this.w = w;
        this.h = h;
        this.radius = radius;
        this.prism = prism;

        float edgeW = Math.max(1, Ui.dp(0.75f));
        float prismW = Math.max(1, Ui.dp(1f));
        float in = edgeW * 0.5f;
        float in2 = in + prismW * 0.5f;
        Path face = Squircle.build(0, 0, w, h, radius);
        Path edge = Squircle.build(in, in, w - in, h - in, Math.max(0f, radius - in));

        rest = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Paint p = paint(new LinearGradient(0, 0, w * 0.45f, h,
                new int[] {0x73FFFFFF, 0x26FFFFFF, 0x33000000}, new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP), edgeW);
        new Canvas(rest).drawPath(edge, p);

        focus = scaled();
        Canvas c = canvas(focus);
        // A soft round glow above the top edge.
        RadialGradient gloss = new RadialGradient(0, 0, w * 0.85f,
                new int[] {0x6BFFFFFF, 0x26FFFFFF, 0x00FFFFFF}, new float[] {0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setTranslate(w * 0.5f, -h * 0.18f);
        gloss.setLocalMatrix(m);
        c.drawPath(face, paint(gloss, 0f));
        c.drawPath(face, paint(new LinearGradient(0f, h - Math.max(1f, h * 0.28f), 0f, h,
                new int[] {0x00FFFFFF, 0x28FFEBD8}, new float[] {0f, 1f}, Shader.TileMode.CLAMP), 0f));
        c.drawPath(edge, paint(new LinearGradient(0, 0, w * 0.45f, h,
                new int[] {0xF2FFFFFF, 0x55FFFFFF, 0x99FFFFFF}, new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP), edgeW));
        if (prism) {
            c.drawPath(Squircle.build(in2, in2, w - in2, h - in2, Math.max(0f, radius - in2)),
                    paint(new LinearGradient(0, 0, w * 0.65f, h,
                            new int[] {0x55A8E8FF, 0x00FFFFFF, 0x44FFD8B0}, new float[] {0f, 0.5f, 1f},
                            Shader.TileMode.CLAMP), prismW));
        }

        press = scaled();
        RadialGradient glow = new RadialGradient(0f, 0f, 1f,
                new int[] {0x88FFFFFF, 0x38FFFFFF, 0x00FFFFFF}, new float[] {0f, 0.52f, 1f},
                Shader.TileMode.CLAMP);
        m.setScale(Math.max(1f, w * 0.58f), Math.max(1f, h * 0.72f));
        m.postTranslate(w * 0.5f, h * 0.5f);
        glow.setLocalMatrix(m);
        canvas(press).drawPath(face, paint(glow, 0f));

        rest.prepareToDraw();
        focus.prepareToDraw();
        press.prepareToDraw();
    }

    private Bitmap scaled() {
        return Bitmap.createBitmap(Math.round(w * GridPanel.FOCUS_SCALE),
                Math.round(h * GridPanel.FOCUS_SCALE), Bitmap.Config.ARGB_8888);
    }

    private Canvas canvas(Bitmap b) {
        Canvas c = new Canvas(b);
        c.scale(b.getWidth() / (float) w, b.getHeight() / (float) h);
        return c;
    }

    private static Paint paint(Shader s, float strokeW) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(s);
        if (strokeW > 0f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(strokeW);
        }
        return p;
    }
}
