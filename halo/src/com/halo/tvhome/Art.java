package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Builds tile artwork, blurred backdrops and the procedural wallpapers. */
final class Art {
    static final String[] WALLPAPERS = {"Midnight", "Aurora", "Ocean", "Ember", "Graphite"};

    /**
     * Android banners are 16:9 but tvOS icons are 5:3, so the banner is fitted to the width and
     * the bars above and below are filled smoothly from the banner's own edge colours.
     */
    static Bitmap fromBanner(Drawable banner, int w, int h) {
        int bh = Math.round(w * 9f / 16f);
        Bitmap probe = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
        Canvas pc = new Canvas(probe);
        pc.drawColor(0xFF2C2C2E);
        banner.setBounds(0, 0, 64, 36);
        banner.draw(pc);
        int top = rowAverage(probe, 0), bottom = rowAverage(probe, 35);
        probe.recycle();

        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        int y = (h - bh) / 2;
        if (y > 1) {
            p.setShader(new LinearGradient(0, 0, 0, y + 1,
                    scaleColor(top, 0.84f), top, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, y + 1, p);
            p.setShader(new LinearGradient(0, y, 0, y + bh,
                    top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, y, w, y + bh, p);
            p.setShader(new LinearGradient(0, y + bh - 1, 0, h,
                    bottom, scaleColor(bottom, 0.72f), Shader.TileMode.CLAMP));
            c.drawRect(0, y + bh - 1, w, h, p);
        } else {
            p.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
        }
        banner.setBounds(0, y, w, y + bh);
        banner.draw(c);
        return b;
    }

    private static int scaleColor(int color, float factor) {
        int r = Math.min(255, Math.round(Color.red(color) * factor));
        int g = Math.min(255, Math.round(Color.green(color) * factor));
        int bl = Math.min(255, Math.round(Color.blue(color) * factor));
        return Color.rgb(r, g, bl);
    }

    private static int rowAverage(Bitmap b, int y) {
        long r = 0, g = 0, bl = 0;
        for (int x = 0; x < b.getWidth(); x++) {
            int px = b.getPixel(x, y);
            r += Color.red(px); g += Color.green(px); bl += Color.blue(px);
        }
        int n = b.getWidth();
        return Color.rgb((int) (r / n), (int) (g / n), (int) (bl / n));
    }

    /** tvOS-style full-bleed tile for apps that only ship a square icon. */
    static Bitmap fromIcon(Drawable icon, int w, int h) {
        int base = dominantColor(icon);
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        hsv[2] = Math.min(hsv[2], 0.64f);
        int top = Color.HSVToColor(new float[] {hsv[0], Math.max(0f, hsv[1] * 0.88f), Math.min(1f, hsv[2] + 0.22f)});
        int mid = Color.HSVToColor(new float[] {hsv[0], hsv[1], hsv[2] * 0.92f});
        int bottom = Color.HSVToColor(new float[] {hsv[0], Math.min(1f, hsv[1] + 0.12f), hsv[2] * 0.48f});

        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {top, mid, bottom}, new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        int glow = Color.HSVToColor(0x44, new float[] {hsv[0], Math.max(0f, hsv[1] * 0.45f), 1f});
        p.setShader(new RadialGradient(w * 0.5f, h * 0.14f, Math.max(w, h) * 0.72f,
                glow, glow & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        int s = Math.round(h * 0.62f);
        int ix = (w - s) / 2, iy = (h - s) / 2;
        Bitmap iconBmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas ic = new Canvas(iconBmp);
        icon.setBounds(0, 0, s, s);
        icon.draw(ic);

        // Soft ambient drop shadow + tight contact shadow so the logo floats off the surface
        Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float blurR = Math.max(2f, h * 0.045f);
        blurPaint.setMaskFilter(new BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL));
        int[] offset = new int[2];
        Bitmap shadow = iconBmp.extractAlpha(blurPaint, offset);
        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        sp.setColor(0x4D000000);
        c.drawBitmap(shadow, ix + offset[0], iy + Math.max(2f, h * 0.032f) + offset[1], sp);
        shadow.recycle();

        Paint contact = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        contact.setColorFilter(new PorterDuffColorFilter(0x24000000, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(iconBmp, ix, iy + Math.max(1f, h * 0.012f), contact);

        c.drawBitmap(iconBmp, ix, iy, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        iconBmp.recycle();
        return b;
    }

    static Bitmap settingsArt(Context ctx, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFFA1A1A6, 0xFF5A5A5F, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        Drawable gear = ctx.getDrawable(R.drawable.ic_gear);
        int s = Math.round(h * 0.6f);
        gear.setTint(0xFF3A3A3C);
        gear.setBounds((w - s) / 2, (h - s) / 2 + 2, (w + s) / 2, (h + s) / 2 + 2);
        gear.draw(c);
        gear.setTint(0xFFF2F2F7);
        gear.setBounds((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2);
        gear.draw(c);
        return b;
    }

    /** Frost for the dock glass: blurred more than the backdrop, less than the scrolled grid. */
    static Bitmap dockBlur(Bitmap src) {
        return dockBlur(src, 3);
    }

    /** Frost for the dock glass, scaled and saturated per the Liquid Glass clarity step. */
    static Bitmap dockBlur(Bitmap src, int clarity) {
        int step = Math.max(1, Math.min(5, clarity));
        int w = new int[] {128, 160, 224, 320, 480}[step - 1];
        int h = new int[] {72, 90, 126, 180, 270}[step - 1];
        int passes = new int[] {4, 3, 2, 2, 1}[step - 1];
        Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
        if (s == src || !s.isMutable()) s = s.copy(Bitmap.Config.ARGB_8888, true);
        blurInPlace(s, 3, passes);
        Bitmap out = saturateAndLift(s, GlassConfig.saturation(step), GlassConfig.brightness(step));
        if (out != s && out != null) s.recycle();
        return out != null ? out : s;
    }

    /** Saturation boost + gentle brightness lift in one ColorMatrix pass. */
    static Bitmap saturateAndLift(Bitmap b, float saturation, float brightness) {
        if (b == null) return null;
        float bAdd = (brightness - 1f) * 255f;
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(saturation);
        cm.postConcat(new ColorMatrix(new float[] {
                1, 0, 0, 0, bAdd,
                0, 1, 0, 0, bAdd,
                0, 0, 1, 0, bAdd,
                0, 0, 0, 1, 0}));
        Bitmap out = b.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(out);
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(b, 0, 0, p);
        return out;
    }

    /**
     * Optical rim lens refraction around the dock's rounded corners: pixels in the rim band
     * sample inward along the outward surface normal with quadratic lens curvature, bending
     * the backdrop realistically around the glass edge. Baked once off the main thread.
     */
    static Bitmap refractDock(Bitmap backdropScreen, int left, int top, int width, int height,
                              float radiusPx, int clarity) {
        if (backdropScreen == null || width <= 0 || height <= 0) return null;
        Bitmap region = Bitmap.createBitmap(backdropScreen, left, top, width, height);
        int w = Math.max(2, width / 2), h = Math.max(2, height / 2);
        Bitmap half = Bitmap.createScaledBitmap(region, w, h, true);
        if (region != half) region.recycle();
        int[] px = new int[w * h];
        half.getPixels(px, 0, w, 0, 0, w, h);
        int[] out = new int[w * h];
        float rad = radiusPx / 2f;
        float band = Ui.dp(22) / 2f;
        float lensScale = Ui.dp(14) / 2f;
        int step = Math.max(1, Math.min(5, clarity));
        float kScale = 0.6f + 0.4f * (step / 5f);
        float hw = w / 2f - 0.5f, hh = h / 2f - 0.5f;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out[y * w + x] = px[y * w + x];
                float pxr = x - hw, pyr = y - hh;
                float d = sdRoundRect(pxr, pyr, hw, hh, rad);
                if (Math.abs(d) < band) {
                    float dx = sdRoundRect(pxr + 1f, pyr, hw, hh, rad) - d;
                    float dy = sdRoundRect(pxr, pyr + 1f, hw, hh, rad) - d;
                    float len = (float) Math.sqrt(dx * dx + dy * dy);
                    if (len > 0.001f) {
                        float nx = dx / len, ny = dy / len;
                        float t = (1f - Math.abs(d) / band) * kScale;
                        float lens = lensScale * t * t;
                        int ix = (int) (x - nx * lens);
                        int iy = (int) (y - ny * lens);
                        if (ix >= 0 && ix < w && iy >= 0 && iy < h) {
                            out[y * w + x] = px[iy * w + ix];
                        }
                    }
                }
            }
        }
        half.setPixels(out, 0, w, 0, 0, w, h);
        return half;
    }

    private static float sdRoundRect(float px, float py, float hw, float hh, float r) {
        float qx = Math.abs(px) - (hw - r);
        float qy = Math.abs(py) - (hh - r);
        float ax = Math.max(qx, 0f), ay = Math.max(qy, 0f);
        return (float) (Math.sqrt(ax * ax + ay * ay) + Math.min(Math.max(qx, qy), 0f) - r);
    }

    /**
     * Clear/monochrome frosted glass tile: grayscale + luminance boost + translucent dark glass
     * wash + diagonal specular sheen + beveled rim, baked once per app icon.
     */
    static Bitmap glassTile(Bitmap src, float radius) {
        if (src == null) return null;
        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        cm.postConcat(new ColorMatrix(new float[] {
                1.12f, 0, 0, 0, 0,
                0, 1.12f, 0, 0, 0,
                0, 0, 1.12f, 0, 0,
                0, 0, 0, 1, 0}));
        Canvas c = new Canvas(out);
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(src, 0, 0, p);
        // Translucent dark glass wash
        p.setColorFilter(null);
        p.setAlpha(110);
        p.setColor(0xFF16161E);
        c.drawRoundRect(0, 0, out.getWidth(), out.getHeight(), radius, radius, p);
        // Diagonal specular sheen (top-left catchlight)
        p.setAlpha(255);
        p.setColor(0xFFFFFFFF);
        p.setShader(new LinearGradient(0, 0, out.getWidth() * 0.55f, out.getHeight(),
                new int[] {0x59FFFFFF, 0x0AFFFFFF, 0x00000000}, new float[] {0f, 0.45f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRoundRect(0, 0, out.getWidth(), out.getHeight(), radius, radius, p);
        // Beveled rim
        p.setShader(new LinearGradient(0, 0, out.getWidth() * 0.45f, out.getHeight(),
                new int[] {0xBFFFFFFF, 0x2EFFFFFF, 0x59FFFFFF}, new float[] {0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1, Ui.dp(1f)));
        c.drawRoundRect(p.getStrokeWidth() / 2f, p.getStrokeWidth() / 2f,
                out.getWidth() - p.getStrokeWidth() / 2f, out.getHeight() - p.getStrokeWidth() / 2f,
                radius, radius, p);
        return out;
    }

    /** Darkens a mutable bitmap in place with a flat overlay. */
    static Bitmap dim(Bitmap b, int overlay) {
        new Canvas(b).drawColor(overlay);
        return b;
    }

    /** Bakes the legibility gradient into the wallpaper instead of drawing it every frame. */
    static Bitmap scrim(Bitmap b) {
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, b.getHeight(),
                new int[] {0x33000000, 0x00000000, 0x1A000000, 0x8C000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, b.getWidth(), b.getHeight(), p);
        return b;
    }

    /** Center-crops and scales to exactly the screen, as ARGB_8888, recycling the source. */
    static Bitmap toScreen(Bitmap src, android.util.DisplayMetrics dm) {
        int w = dm.widthPixels, h = dm.heightPixels;
        float s = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(s, s);
        m.postTranslate((w - src.getWidth() * s) / 2f, (h - src.getHeight() * s) / 2f);
        c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        src.recycle();
        return out;
    }

    /** Bakes rounded corners and tvOS/macOS glass depth into the bitmap so tiles never need a live clip. */
    static Bitmap round(Bitmap src, float radius) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setShader(new android.graphics.BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        c.drawRoundRect(0, 0, src.getWidth(), src.getHeight(), radius, radius, p);
        src.recycle();
        sculpt(out, radius);
        return out;
    }

    /** Adds subtle curved upper glass sheen, bottom grounding shade, and 1.5px specular/bevel rims. */
    private static void sculpt(Bitmap b, float radius) {
        int w = b.getWidth(), h = b.getHeight();
        Canvas c = new Canvas(b);
        PorterDuffXfermode atop = new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP);

        // Soft upper curved specular glass reflection (~top 42%)
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setXfermode(atop);
        Path sheen = new Path();
        sheen.moveTo(0, 0);
        sheen.lineTo(w, 0);
        sheen.lineTo(w, h * 0.36f);
        sheen.quadTo(w * 0.5f, h * 0.46f, 0, h * 0.36f);
        sheen.close();
        p.setShader(new LinearGradient(0, 0, 0, h * 0.42f,
                new int[] {0x22FFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(sheen, p);

        // Subtle bottom-edge depth shading (~bottom 22%)
        p.setShader(new LinearGradient(0, h * 0.78f, 0, h,
                0x00000000, 0x24000000, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.78f, w, h, p);

        // Crisp 1.5px inner rim highlights & bevels clipped cleanly to the rounded rect
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.5f);
        rim.setXfermode(atop);
        RectF inner = new RectF(0.75f, 0.75f, w - 0.75f, h - 0.75f);
        float ir = Math.max(0f, radius - 0.75f);

        rim.setShader(new LinearGradient(0, 0, 0, h * 0.45f,
                new int[] {0x4DFFFFFF, 0x18FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(inner, ir, ir, rim);

        rim.setShader(new LinearGradient(0, h * 0.65f, 0, h,
                new int[] {0x00000000, 0x14000000, 0x33000000},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(inner, ir, ir, rim);
    }

    static int dominantColor(Drawable d) {
        Bitmap b = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, 12, 12);
        d.draw(c);
        float r = 0, g = 0, bl = 0, wsum = 0;
        float[] hsv = new float[3];
        for (int y = 0; y < 12; y++) {
            for (int x = 0; x < 12; x++) {
                int px = b.getPixel(x, y);
                if (Color.alpha(px) < 128) continue;
                Color.colorToHSV(px, hsv);
                float wt = 0.15f + hsv[1] * hsv[2];
                r += Color.red(px) * wt;
                g += Color.green(px) * wt;
                bl += Color.blue(px) * wt;
                wsum += wt;
            }
        }
        b.recycle();
        if (wsum == 0) return 0xFF3A3A3C;
        return Color.rgb((int) (r / wsum), (int) (g / wsum), (int) (bl / wsum));
    }

    /** Cheap, heavy blur: shrink to 48x27, then three box-blur passes. */
    static Bitmap blur(Bitmap src) {
        int w = 48, h = 27;
        Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
        if (!s.isMutable() || s == src) s = s.copy(Bitmap.Config.ARGB_8888, true);
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        s.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            box(px, tmp, w, h, 3, true);
            box(tmp, px, w, h, 3, false);
        }
        s.setPixels(px, 0, w, 0, 0, w, h);
        return s;
    }

    /** Soft, out-of-focus backdrop: still recognisable, like a glass pane in front of the photo. */
    static Bitmap glassBlur(Bitmap src) {
        Bitmap s = Bitmap.createScaledBitmap(src, 480, 270, true);
        if (s == src || !s.isMutable()) s = s.copy(Bitmap.Config.ARGB_8888, true);
        blurInPlace(s, 2, 2);
        return s;
    }

    static void blurInPlace(Bitmap b, int radius, int passes) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < passes; pass++) {
            box(px, tmp, w, h, radius, true);
            box(tmp, px, w, h, radius, false);
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h, lines = horizontal ? h : w;
        int div = r * 2 + 1;
        for (int l = 0; l < lines; l++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[idx(l, clamp(i, len), w, horizontal)];
                sr += (p >> 16) & 0xFF; sg += (p >> 8) & 0xFF; sb += p & 0xFF;
            }
            for (int i = 0; i < len; i++) {
                out[idx(l, i, w, horizontal)] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int add = in[idx(l, clamp(i + r + 1, len), w, horizontal)];
                int sub = in[idx(l, clamp(i - r, len), w, horizontal)];
                sr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                sb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static int clamp(int i, int len) {
        return i < 0 ? 0 : (i >= len ? len - 1 : i);
    }

    private static int idx(int line, int i, int w, boolean horizontal) {
        return horizontal ? line * w + i : i * w + line;
    }

    static Bitmap wallpaper(String name, int w, int h) {
        int bg0, bg1;
        int[][] blobs; // x%, y%, radius%, color
        switch (name) {
            case "Aurora":
                bg0 = 0xFF04121A; bg1 = 0xFF020407;
                blobs = new int[][] {{20, 15, 70, 0x9900B894}, {75, 25, 60, 0x886C5CE7}, {50, 90, 60, 0x55009DB0}};
                break;
            case "Ocean":
                bg0 = 0xFF031B33; bg1 = 0xFF01060E;
                blobs = new int[][] {{25, 20, 70, 0x990A84FF}, {85, 70, 60, 0x6600C7BE}, {50, 110, 70, 0x55203AFF}};
                break;
            case "Ember":
                bg0 = 0xFF1E0905; bg1 = 0xFF070202;
                blobs = new int[][] {{25, 20, 70, 0x99FF6B2C}, {80, 35, 55, 0x77FF2D55}, {55, 100, 70, 0x55FF9F0A}};
                break;
            case "Graphite":
                bg0 = 0xFF26262A; bg1 = 0xFF0B0B0C;
                blobs = new int[][] {{30, 10, 70, 0x33FFFFFF}, {85, 80, 60, 0x228E8E93}};
                break;
            default: // Midnight
                bg0 = 0xFF0B1030; bg1 = 0xFF020208;
                blobs = new int[][] {{20, 10, 70, 0x885E5CE6}, {85, 35, 60, 0x66BF5AF2}, {45, 105, 70, 0x55147EFB}};
        }
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, bg0, bg1, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        for (int[] bl : blobs) {
            float cx = w * bl[0] / 100f, cy = h * bl[1] / 100f, rad = w * bl[2] / 100f;
            p.setShader(new RadialGradient(cx, cy, rad, bl[3], bl[3] & 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, rad, p);
        }
        return b;
    }

    private Art() {}
}
