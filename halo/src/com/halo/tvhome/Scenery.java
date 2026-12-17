package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * High-resolution 1920x1080 landscape wallpapers rendered directly at full resolution:
 * macOS-style gradient skies, layered vector ridges, atmospheric mist and fine surface
 * detail. Photos and videos copied into Android/data/com.halo.tvhome/files/wallpapers/
 * are offered too.
 */
final class Scenery {
    static final String[] PAINTED = {"Tahoe Sunset", "Aurora Veil", "Mojave Dusk", "Sonoma Drift", "Sequoia Peaks", "Lagoon"};
    static final String DEFAULT_WALLPAPER = PAINTED[0];
    private static final int W = 1920, H = 1080;
    private static final float S = W / 384f;

    static List<String> all(Context c) {
        List<String> out = new ArrayList<>(Arrays.asList(PAINTED));
        for (File f : videos(c)) out.add("Video: " + f.getName());
        for (File f : photos(c)) out.add("Photo: " + f.getName());
        return out;
    }

    static File[] videos(Context c) {
        File dir = c.getExternalFilesDir("wallpapers");
        if (dir == null) return new File[0];
        File[] fs = dir.listFiles(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mov)$"));
        if (fs == null) return new File[0];
        Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        return fs;
    }

    static File videoFile(Context c, String name) {
        if (c == null || name == null || !name.startsWith("Video: ")) return null;
        File dir = c.getExternalFilesDir("wallpapers");
        if (dir == null) return null;
        String fileName = name.substring(7);
        if (fileName.isEmpty()) return null;
        File f = new File(dir, fileName);
        return f.isFile() && f.canRead() ? f : null;
    }

    static File[] photos(Context c) {
        File dir = c.getExternalFilesDir("wallpapers");
        if (dir == null) return new File[0];
        File[] fs = dir.listFiles((d, n) -> n.toLowerCase().matches(".*\\.(jpe?g|png|webp)$"));
        if (fs == null) return new File[0];
        Arrays.sort(fs);
        return fs;
    }

    static Bitmap load(Context c, String name) {
        if (name != null && name.startsWith("Video: ")) {
            Bitmap b = videoFrame(c, name);
            return b != null ? b : defaultWallpaper();
        }
        if (name != null && name.startsWith("Photo: ")) {
            Bitmap b = photo(c, name.substring(7));
            if (b != null) return b;
            name = DEFAULT_WALLPAPER;
        }
        if (name == null) return defaultWallpaper();
        switch (name) {
            case "Tahoe Sunset": return tahoeSunset();
            case "Aurora Veil": return auroraVeil();
            case "Mojave Dusk": return mojaveDusk();
            case "Sonoma Drift": return sonomaDrift();
            case "Sequoia Peaks": return sequoiaPeaks();
            case "Lagoon": return lagoon();
            default: return defaultWallpaper();
        }
    }

    static Bitmap defaultWallpaper() {
        return tahoeSunset();
    }

    private static Bitmap videoFrame(Context c, String name) {
        File f = videoFile(c, name);
        if (f == null) return null;
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getPath());
            Bitmap b = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) b = mmr.getFrameAtTime(0);
            if (b == null) return null;
            int bw = b.getWidth(), bh = b.getHeight();
            if (bw > W && bh > H) {
                float scale = Math.max(W / (float) bw, H / (float) bh);
                int tw = Math.max(1, Math.round(bw * scale));
                int th = Math.max(1, Math.round(bh * scale));
                if (tw != bw || th != bh) {
                    Bitmap scaled = Bitmap.createScaledBitmap(b, tw, th, true);
                    if (scaled != b) {
                        b.recycle();
                        b = scaled;
                    }
                }
            }
            return b;
        } catch (Exception ignored) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static Bitmap photo(Context c, String file) {
        File dir = c.getExternalFilesDir("wallpapers");
        if (dir == null) return null;
        File f = new File(dir, file);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= 1920 && o.outHeight / (sample * 2) >= 1080) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    private static Paint paint() {
        return new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    }

    private static void vgrad(Canvas c, float y0, float y1, int top, int bottom) {
        Paint p = paint();
        p.setShader(new LinearGradient(0, y0, 0, y1, top, bottom, Shader.TileMode.CLAMP));
        c.drawRect(0, y0, W, y1, p);
    }

    private static void vgrad(Canvas c, float y0, float y1, int[] colors, float[] stops) {
        Paint p = paint();
        p.setShader(new LinearGradient(0, y0, 0, y1, colors, stops, Shader.TileMode.CLAMP));
        c.drawRect(0, y0, W, y1, p);
    }

    private static void glow(Canvas c, float x, float y, float r, int color) {
        Paint p = paint();
        p.setShader(new RadialGradient(x, y, r, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, p);
    }

    /** Scatter crisp fine surface details inside a clip path: foliage, snow, pebbles. */
    private static void speckle(Canvas c, Path clip, Random rnd, int count, float minR, float maxR,
                                float x0, float y0, float x1, float y1, int... colors) {
        c.save();
        c.clipPath(clip);
        Paint p = paint();
        for (int i = 0; i < count; i++) {
            p.setColor(colors[rnd.nextInt(colors.length)]);
            float x = x0 + rnd.nextFloat() * (x1 - x0), y = y0 + rnd.nextFloat() * (y1 - y0);
            c.drawCircle(x, y, minR + rnd.nextFloat() * (maxR - minR), p);
        }
        c.restore();
    }

    /** Perspective-scaled horizontal water glints and wave troughs. */
    private static void ripples(Canvas c, Path clip, Random rnd, float yTop, float yBot, int count,
                                int lightColor, int darkColor) {
        c.save();
        c.clipPath(clip);
        Paint p = paint();
        for (int i = 0; i < count; i++) {
            float t = rnd.nextFloat();
            t = t * t; // denser near the horizon, wider in foreground
            float y = yTop + t * (yBot - yTop);
            float rw = (10f + t * 52f) * S * (0.6f + rnd.nextFloat() * 0.8f);
            float rh = (0.35f + t * 0.85f) * S;
            float x = rnd.nextFloat() * (W + rw) - rw * 0.5f;
            p.setColor((i & 1) == 0 ? lightColor : darkColor);
            c.drawOval(x - rw * 0.5f, y - rh * 0.5f, x + rw * 0.5f, y + rh * 0.5f, p);
        }
        c.restore();
    }


    private static Path ridge(Random rnd, float base, float amp, int peaks) {
        Path p = new Path();
        p.moveTo(0, H);
        p.lineTo(0, base);
        float step = W / (float) (peaks * 2);
        float prevX = 0, prevY = base;
        for (int i = 0; i < peaks * 2; i++) {
            float x = step * (i + 1);
            float y = i % 2 == 0
                    ? base - amp * (0.5f + rnd.nextFloat() * 0.6f)
                    : base - amp * rnd.nextFloat() * 0.25f;
            // Subtle mid-slope crag for crisp jagged detail at 1080p
            float midX = (prevX + x) * 0.5f + (rnd.nextFloat() - 0.5f) * step * 0.22f;
            float midY = (prevY + y) * 0.5f + (rnd.nextFloat() - 0.5f) * amp * 0.16f;
            p.lineTo(midX, midY);
            p.lineTo(x, y);
            prevX = x;
            prevY = y;
        }
        p.lineTo(W, H);
        p.close();
        return p;
    }

    private static int darken(int c) {
        int r = (int) (((c >> 16) & 0xFF) * 0.7f), g = (int) (((c >> 8) & 0xFF) * 0.7f), b = (int) ((c & 0xFF) * 0.7f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static void stars(Canvas c, Random rnd, int count, float yMax, float maxR) {
        Paint p = paint();
        for (int i = 0; i < count; i++) {
            p.setColor(0xFFFFFFFF);
            p.setAlpha(60 + rnd.nextInt(140));
            c.drawCircle(rnd.nextFloat() * W, rnd.nextFloat() * yMax, maxR * (0.4f + rnd.nextFloat()), p);
        }
    }

    /** macOS Tahoe-style sunset: warm gradient sky, sun glow, layered ridges, mist, grain. */
    private static Bitmap tahoeSunset() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(31);

        vgrad(c, 0, H * 0.72f,
                new int[] {0xFF1B1440, 0xFF4A2B6B, 0xFFB04A6E, 0xFFE8784F, 0xFFFFC46B},
                new float[] {0f, 0.30f, 0.55f, 0.78f, 1f});
        stars(c, rnd, 110, H * 0.30f, 1.5f * S);
        glow(c, W * 0.50f, H * 0.62f, W * 0.42f, 0xCCFFB25A);
        glow(c, W * 0.50f, H * 0.62f, W * 0.20f, 0x99FFE9B0);

        // Sun disc
        Paint sun = paint();
        sun.setColor(0xFFFFE3B0);
        c.drawCircle(W * 0.50f, H * 0.60f, 52f * S, sun);
        glow(c, W * 0.50f, H * 0.60f, 110f * S, 0x55FFF0C0);

        // Layered ridges with mist
        Path far = ridge(rnd, H * 0.62f, H * 0.16f, 6);
        Paint p = paint();
        p.setShader(new LinearGradient(0, H * 0.42f, 0, H * 0.70f,
                0xFF7A3D6B, 0xFF52284E, Shader.TileMode.CLAMP));
        c.drawPath(far, p);
        vgrad(c, H * 0.52f, H * 0.68f, 0x00FFD98A, 0x33FFD98A);

        Path mid = ridge(rnd, H * 0.70f, H * 0.15f, 7);
        p.setShader(new LinearGradient(0, H * 0.52f, 0, H * 0.80f,
                0xFF4A2340, 0xFF2A1230, Shader.TileMode.CLAMP));
        c.drawPath(mid, p);
        vgrad(c, H * 0.60f, H * 0.76f, 0x00E88A50, 0x2AE88A50);

        Path near = ridge(rnd, H * 0.80f, H * 0.14f, 5);
        p.setShader(new LinearGradient(0, H * 0.62f, 0, H,
                0xFF1D0F26, 0xFF0E0714, Shader.TileMode.CLAMP));
        c.drawPath(near, p);
        speckle(c, near, rnd, 240, 0.5f * S, 1.4f * S, 0, H * 0.66f, W, H,
                0xFF2E1B38, 0xFF43244A, 0xFF552E3A);
        return b;
    }

    /** Aurora Veil: night sky, stars, aurora ribbons, icy reflective lake. */
    private static Bitmap auroraVeil() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(47);

        vgrad(c, 0, H,
                new int[] {0xFF020510, 0xFF071426, 0xFF0B1E33, 0xFF0A1424},
                new float[] {0f, 0.45f, 0.75f, 1f});
        stars(c, rnd, 260, H * 0.70f, 1.6f * S);

        // Aurora ribbons: wide translucent diagonal bands
        Paint band = paint();
        band.setStyle(Paint.Style.FILL);
        band.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < 3; i++) {
            float y0 = H * (0.18f + i * 0.10f);
            Path ribbon = new Path();
            ribbon.moveTo(-50, y0);
            ribbon.cubicTo(W * 0.28f, y0 - 70f * S, W * 0.45f, y0 + 90f * S, W * 0.72f, y0 - 30f * S);
            ribbon.cubicTo(W * 0.88f, y0 - 95f * S, W * 1.05f, y0 + 40f * S, W + 50, y0 - 10f * S);
            ribbon.lineTo(W + 50, y0 + 150f * S);
            ribbon.cubicTo(W * 0.85f, y0 + 190f * S, W * 0.55f, y0 + 40f * S, W * 0.30f, y0 + 130f * S);
            ribbon.cubicTo(W * 0.12f, y0 + 200f * S, W * 0.05f, y0 + 60f * S, -50, y0 + 100f * S);
            ribbon.close();
            int color = i == 0 ? 0x663DFFB2 : i == 1 ? 0x5530C8D8 : 0x4A8A5CFF;
            band.setShader(new LinearGradient(0, y0 - 90f * S, 0, y0 + 200f * S, color, 0x00000000, Shader.TileMode.CLAMP));
            c.drawPath(ribbon, band);
        }
        // Soft glow beneath ribbons
        glow(c, W * 0.45f, H * 0.32f, W * 0.40f, 0x33B9FFC9);

        // Distant ridge silhouette
        Path far = ridge(rnd, H * 0.66f, H * 0.10f, 6);
        Paint p = paint();
        p.setShader(new LinearGradient(0, H * 0.50f, 0, H * 0.72f,
                0xFF0D2033, 0xFF060C18, Shader.TileMode.CLAMP));
        c.drawPath(far, p);

        // Icy lake
        vgrad(c, H * 0.72f, H,
                new int[] {0xFF0B2436, 0xFF081422, 0xFF050B14},
                new float[] {0f, 0.5f, 1f});
        glow(c, W * 0.42f, H * 0.78f, W * 0.45f, 0x2EB8FFCF);
        Path lakeClip = new Path();
        lakeClip.addRect(0, H * 0.72f, W, H, Path.Direction.CW);
        ripples(c, lakeClip, rnd, H * 0.73f, H - 4f * S, 120, 0x1FFFFFFF, 0x100A1A2A);

        // Foreground shore
        Path shore = new Path();
        shore.moveTo(0, H * 0.86f);
        shore.cubicTo(W * 0.30f, H * 0.83f, W * 0.62f, H * 0.92f, W, H * 0.85f);
        shore.lineTo(W, H);
        shore.lineTo(0, H);
        shore.close();
        p.setShader(new LinearGradient(0, H * 0.84f, 0, H, 0xFF0E1B28, 0xFF050A10, Shader.TileMode.CLAMP));
        c.drawPath(shore, p);
        speckle(c, shore, rnd, 160, 0.5f * S, 1.6f * S, 0, H * 0.84f, W, H,
                0xFF1C2C3C, 0xFF2A3E50);
        return b;
    }

    /** Mojave Dusk: violet dusk sky, low sun, layered plum dunes. */
    private static Bitmap mojaveDusk() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(83);

        vgrad(c, 0, H * 0.58f,
                new int[] {0xFF150A2E, 0xFF3B1B54, 0xFF8A3A5C, 0xFFD96B4E, 0xFFFFC46B},
                new float[] {0f, 0.38f, 0.62f, 0.82f, 1f});
        glow(c, W * 0.62f, H * 0.50f, W * 0.38f, 0xBBFF9A55);
        glow(c, W * 0.62f, H * 0.50f, W * 0.16f, 0xCCFFE0A0);

        Paint sun = paint();
        sun.setColor(0xFFFFD9A0);
        c.drawCircle(W * 0.62f, H * 0.50f, 44f * S, sun);

        int[] cols = {0xFF6E2E4E, 0xFF5A2547, 0xFF48203B, 0xFF35172E, 0xFF24111F};
        float[] tops = {0.52f, 0.60f, 0.70f, 0.80f, 0.90f};
        Paint p = paint();
        Paint crest = paint();
        crest.setStyle(Paint.Style.STROKE);
        crest.setStrokeCap(Paint.Cap.ROUND);
        Paint ripple = paint();
        ripple.setStyle(Paint.Style.STROKE);

        for (int i = 0; i < cols.length; i++) {
            if (i > 0 && i < 3) {
                vgrad(c, H * (tops[i] - 0.08f), H * (tops[i] + 0.03f), 0x00FFB98A, 0x3DFFB98A);
            }
            Path d = new Path();
            float y = H * tops[i];
            float yStart = y + 10f * S;
            float cx1 = W * 0.22f, cy1 = y + (-20f + i * 3.5f) * S;
            float cx2 = W * 0.58f, cy2 = y + (24f - i * 1.5f) * S;
            float yEnd = y + (-6f + i * 3f) * S;
            d.moveTo(0, yStart);
            d.cubicTo(cx1, cy1, cx2, cy2, W, yEnd);
            d.lineTo(W, H);
            d.lineTo(0, H);
            d.close();
            p.setShader(new LinearGradient(0, y - 22f * S, 0, H,
                    cols[i] | 0xFF000000, darken(cols[i]), Shader.TileMode.CLAMP));
            c.drawPath(d, p);
            Path ridgeCurve = new Path();
            ridgeCurve.moveTo(0, yStart);
            ridgeCurve.cubicTo(cx1, cy1, cx2, cy2, W, yEnd);
            crest.setStrokeWidth((1.2f + i * 0.15f) * S);
            crest.setColor(i < 2 ? 0x55FFD9A0 : 0x66FFC48A);
            c.drawPath(ridgeCurve, crest);
            if (i >= 2) {
                c.save();
                c.clipPath(d);
                ripple.setStrokeWidth(0.55f * S);
                for (int r = 0; r < 22; r++) {
                    float ry = y + (4f + rnd.nextFloat() * 30f) * S;
                    float rx = rnd.nextFloat() * W * 0.85f;
                    float rw = (35f + rnd.nextFloat() * 75f) * S;
                    Path rp = new Path();
                    rp.moveTo(rx, ry);
                    rp.quadTo(rx + rw * 0.5f, ry - 2.2f * S, rx + rw, ry + 1.2f * S);
                    ripple.setColor((r & 1) == 0 ? 0x16FFD9A0 : 0x144A1A2E);
                    c.drawPath(rp, ripple);
                }
                c.restore();
                speckle(c, d, rnd, 150, 0.35f * S, 0.95f * S, 0, y - 16f * S, W, H,
                        0x1CFFB98A, 0x185A1A2E);
            }
        }
        return b;
    }

    /** Sonoma Drift: soft pastel macOS-style waves of color, minimal and airy. */
    private static Bitmap sonomaDrift() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(97);

        vgrad(c, 0, H * 0.70f,
                new int[] {0xFFFFD9E8, 0xFFFFC4D4, 0xFFFFC9A8, 0xFFFFE9C9},
                new float[] {0f, 0.40f, 0.75f, 1f});
        glow(c, W * 0.68f, H * 0.24f, W * 0.34f, 0xCCFFFFFF);

        // Flowing pastel wave bands
        int[][] bands = {
                {0xFFFF9FB8, 0xFFFF7E9A},
                {0xFFFFB08A, 0xFFFF8A6E},
                {0xFFC9A8FF, 0xFFB48AFF},
                {0xFF8FD8E8, 0xFF5FB8D8},
                {0xFF4A9AC8, 0xFF2A6AA8}
        };
        float[] tops = {0.52f, 0.62f, 0.71f, 0.80f, 0.88f};
        Paint p = paint();
        for (int i = 0; i < bands.length; i++) {
            float y = H * tops[i];
            Path band = new Path();
            band.moveTo(0, y + 14f * S);
            band.cubicTo(W * 0.28f, y - (26f - i * 3f) * S, W * 0.62f, y + (30f - i * 2f) * S, W, y - 8f * S);
            band.lineTo(W, H);
            band.lineTo(0, H);
            band.close();
            p.setShader(new LinearGradient(0, y - 24f * S, 0, H, bands[i][0], bands[i][1], Shader.TileMode.CLAMP));
            c.drawPath(band, p);
            // Soft highlight along the crest
            Path crest = new Path();
            crest.moveTo(0, y + 14f * S);
            crest.cubicTo(W * 0.28f, y - (26f - i * 3f) * S, W * 0.62f, y + (30f - i * 2f) * S, W, y - 8f * S);
            Paint crestPaint = paint();
            crestPaint.setStyle(Paint.Style.STROKE);
            crestPaint.setStrokeCap(Paint.Cap.ROUND);
            crestPaint.setStrokeWidth((1.6f + i * 0.2f) * S);
            crestPaint.setColor(0x55FFFFFF);
            c.drawPath(crest, crestPaint);
        }
        return b;
    }

    /** Sequoia Peaks: crisp alpine snow peaks, glacial lake, treeline. */
    private static Bitmap sequoiaPeaks() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(131);

        vgrad(c, 0, H * 0.62f,
                new int[] {0xFF2E6FA8, 0xFF6FA8CE, 0xFFDCE9F2},
                new float[] {0f, 0.52f, 1f});
        glow(c, W * 0.76f, H * 0.12f, W * 0.30f, 0x77FFFFFF);

        Paint p = paint();
        Path far = ridge(rnd, H * 0.30f, H * 0.18f, 7);
        p.setShader(new LinearGradient(0, H * 0.10f, 0, H * 0.50f,
                0xFF8399B2, 0xFFAEC0D1, Shader.TileMode.CLAMP));
        c.drawPath(far, p);
        speckle(c, far, rnd, 180, 0.7f * S, 2.5f * S, 0, H * 0.10f, W, H * 0.34f,
                0xEEF4F7FA, 0xCCE3EAF2);
        vgrad(c, H * 0.26f, H * 0.44f, 0x00DCE8F2, 0x66DCE8F2);

        Path mid = ridge(rnd, H * 0.40f, H * 0.16f, 6);
        p.setShader(new LinearGradient(0, H * 0.24f, 0, H * 0.56f,
                0xFF54687E, 0xFF7289A0, Shader.TileMode.CLAMP));
        c.drawPath(mid, p);
        speckle(c, mid, rnd, 150, 0.6f * S, 2.1f * S, 0, H * 0.24f, W, H * 0.40f,
                0xDCF0F5F9, 0x442A3748);
        vgrad(c, H * 0.36f, H * 0.52f, 0x00D8E6F0, 0x4DD8E6F0);

        Path near = ridge(rnd, H * 0.48f, H * 0.15f, 5);
        p.setShader(new LinearGradient(0, H * 0.32f, 0, H * 0.60f,
                0xFF2E3D50, 0xFF46566B, Shader.TileMode.CLAMP));
        c.drawPath(near, p);
        speckle(c, near, rnd, 130, 0.55f * S, 1.9f * S, 0, H * 0.32f, W, H * 0.46f,
                0xDDF0F4F8, 0x44222D3B);

        // Glacial lake
        vgrad(c, H * 0.58f, H,
                new int[] {0xFF2E6F8F, 0xFF22546F, 0xFF173A4E},
                new float[] {0f, 0.48f, 1f});
        glow(c, W * 0.50f, H * 0.64f, W * 0.50f, 0x5596C3DD);
        vgrad(c, H * 0.58f, H * 0.74f, 0x262B4357, 0x002B4357);
        Path lakeClip = new Path();
        lakeClip.addRect(0, H * 0.58f, W, H, Path.Direction.CW);
        ripples(c, lakeClip, rnd, H * 0.59f, H - 3f * S, 130, 0x1AFFFFFF, 0x160E2A3A);

        // Shoreline conifer treeline
        Path treeline = new Path();
        treeline.moveTo(0, H * 0.62f);
        float treeStep = 3.2f * S;
        for (float x = 0; x <= W + treeStep; x += treeStep) {
            float peakY = H * 0.52f + (rnd.nextFloat() - 0.35f) * 8f * S;
            treeline.lineTo(x + treeStep * 0.5f, peakY);
            treeline.lineTo(x + treeStep, H * 0.56f + rnd.nextFloat() * 3f * S);
        }
        treeline.lineTo(W, H * 0.62f);
        treeline.close();
        p.setShader(new LinearGradient(0, H * 0.51f, 0, H * 0.62f,
                0xFF1A3120, 0xFF28462E, Shader.TileMode.CLAMP));
        c.drawPath(treeline, p);
        speckle(c, treeline, rnd, 440, 0.7f * S, 2.2f * S, 0, H * 0.51f, W, H * 0.62f,
                0xFF1F3A26, 0xFF2B4A30, 0xFF365A38, 0xFF162A1B);

        // Foreground shore
        Path shore = new Path();
        shore.moveTo(0, H * 0.80f);
        shore.cubicTo(W * 0.16f, H * 0.81f, W * 0.32f, H * 0.85f, W * 0.45f, H);
        shore.lineTo(0, H);
        shore.close();
        Paint edge = paint();
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(2.6f * S);
        edge.setColor(0x44CBE4EE);
        c.drawPath(shore, edge);
        p.setShader(new LinearGradient(0, H * 0.80f, W * 0.45f, H,
                0xFF4E6B3E, 0xFF2E4526, Shader.TileMode.CLAMP));
        c.drawPath(shore, p);
        speckle(c, shore, rnd, 240, 0.65f * S, 2.3f * S, 0, H * 0.77f, W * 0.50f, H,
                0xFF2F4A28, 0xFF56703F, 0xFF7C8A55, 0xFF5C6569);
        return b;
    }

    /** Lagoon: deep teal ocean, sun rays, ripples, coastal silhouette. */
    private static Bitmap lagoon() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(163);
        float horizon = H * 0.38f;

        vgrad(c, 0, horizon + 2f * S,
                new int[] {0xFF0E5A7A, 0xFF2E8FA8, 0xFF7FD0CE, 0xFFE8F4E4},
                new float[] {0f, 0.40f, 0.82f, 1f});
        glow(c, W * 0.20f, H * 0.12f, W * 0.26f, 0x99FFFFFF);
        glow(c, W * 0.72f, H * 0.06f, W * 0.28f, 0x66FFFFFF);

        // Sun rays
        Paint rays = paint();
        rays.setStyle(Paint.Style.STROKE);
        rays.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 7; i++) {
            rays.setStrokeWidth((3f + rnd.nextFloat() * 9f) * S);
            rays.setColor(0x22FFFFFF);
            c.drawLine(W * 0.30f + i * W * 0.06f, H * 0.06f, W * 0.18f + i * W * 0.09f, horizon, rays);
        }

        // Far headland
        Path far = new Path();
        far.moveTo(0, horizon - 12f * S);
        far.cubicTo(W * 0.16f, horizon - 22f * S, W * 0.32f, horizon - 14f * S, W * 0.50f, horizon + S);
        far.lineTo(0, horizon + 2f * S);
        far.close();
        Paint hp = paint();
        hp.setShader(new LinearGradient(0, horizon - 22f * S, 0, horizon + 2f * S,
                0xFF4E8FA0, 0xFF8FC0C4, Shader.TileMode.CLAMP));
        c.drawPath(far, hp);

        // Ocean
        vgrad(c, horizon, H,
                new int[] {0xFF0E5A7A, 0xFF177E9C, 0xFF2FA8A8},
                new float[] {0f, 0.46f, 1f});
        glow(c, W * 0.72f, H * 0.80f, W * 0.42f, 0xCC5FE0C8);
        Path seaClip = new Path();
        seaClip.addRect(0, horizon, W, H, Path.Direction.CW);
        ripples(c, seaClip, rnd, horizon + 3f * S, H - 4f * S, 170, 0x1DFFFFFF, 0x15104050);

        // Coastal peninsula
        Path land = new Path();
        land.moveTo(W * 0.36f, H);
        land.cubicTo(W * 0.47f, H * 0.80f, W * 0.56f, H * 0.64f, W * 0.70f, H * 0.54f);
        land.cubicTo(W * 0.80f, H * 0.47f, W * 0.90f, H * 0.40f, W, H * 0.40f);
        land.lineTo(W, H);
        land.close();
        Paint surf = paint();
        surf.setStyle(Paint.Style.STROKE);
        surf.setStrokeJoin(Paint.Join.ROUND);
        surf.setStrokeWidth(20f * S);
        surf.setColor(0x2E7BE3DD);
        c.drawPath(land, surf);
        surf.setStrokeWidth(11f * S);
        surf.setColor(0x5AE8F7F7);
        c.drawPath(land, surf);
        surf.setStrokeWidth(4.5f * S);
        surf.setColor(0xDDF4FBFC);
        c.drawPath(land, surf);
        surf.setStrokeWidth(1.5f * S);
        surf.setColor(0xFFFFFFFF);
        c.drawPath(land, surf);

        Paint lp = paint();
        lp.setShader(new LinearGradient(W * 0.45f, H * 0.42f, W, H,
                new int[] {0xFF8FA860, 0xFF5A8A4E, 0xFF2E5A3A},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(land, lp);
        speckle(c, land, rnd, 460, 1.4f * S, 3.8f * S, W * 0.35f, H * 0.38f, W, H,
                0xFF3E6A4A, 0xFF2E4A36, 0xFF8E8B55, 0xFFA99B6C, 0xFF6F8A45, 0xFFB7A57A);
        speckle(c, land, rnd, 650, 0.45f * S, 1.35f * S, W * 0.35f, H * 0.38f, W, H,
                0xFF224030, 0xFF4E7A52, 0xFFC5B486, 0xFF879A54);

        vgrad(c, 0, H * 0.55f, 0x22FFFFFF, 0x00FFFFFF);
        return b;
    }

    private Scenery() {}
}
