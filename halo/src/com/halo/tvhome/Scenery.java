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
 * Painted 1080p landscape wallpapers rendered directly at full resolution with crisp
 * vector ridges, atmospheric mist gradients, and fine surface detail.
 * Photos copied into Android/data/com.halo.tvhome/files/wallpapers/ are offered too.
 */
final class Scenery {
    static final String[] PAINTED = {"Coast", "Alpine", "Dunes"};
    private static final int W = 1920, H = 1080;
    private static final float S = W / 384f;

    static List<String> all(Context c) {
        List<String> out = new ArrayList<>(Arrays.asList(PAINTED));
        for (File f : videos(c)) out.add("Video: " + f.getName());
        out.addAll(Arrays.asList(Art.WALLPAPERS));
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
            return b != null ? b : Art.wallpaper("Midnight", W, H);
        }
        if (name != null && name.startsWith("Photo: ")) {
            Bitmap b = photo(c, name.substring(7));
            if (b != null) return b;
            name = "Coast";
        }
        if (name == null) return Art.wallpaper("Midnight", W, H);
        switch (name) {
            case "Coast": return coast();
            case "Alpine": return alpine();
            case "Dunes": return dunes();
            default: return Art.wallpaper(name, 1920, 1080);
        }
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

    private static Bitmap coast() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(7);
        float horizon = H * 0.40f;

        vgrad(c, 0, horizon + 2f * S,
                new int[] {0xFF5690CE, 0xFF8ABAE2, 0xFFDCEBF3, 0xFFF2F6F5},
                new float[] {0f, 0.42f, 0.85f, 1f});
        glow(c, W * 0.18f, H * 0.10f, W * 0.26f, 0x99FFFFFF);
        glow(c, W * 0.55f, H * 0.02f, W * 0.30f, 0x77FFFFFF);
        glow(c, W * 0.88f, H * 0.22f, W * 0.20f, 0x88FFFFFF);

        // Far misty headland
        Path farHead = new Path();
        farHead.moveTo(0, horizon - 11f * S);
        farHead.cubicTo(W * 0.15f, horizon - 21f * S, W * 0.30f, horizon - 14f * S, W * 0.48f, horizon + S);
        farHead.lineTo(0, horizon + 2f * S);
        farHead.close();
        Paint hp = paint();
        hp.setShader(new LinearGradient(0, horizon - 22f * S, 0, horizon + 2f * S,
                0xFFA2B7C6, 0xFFC5D5E0, Shader.TileMode.CLAMP));
        c.drawPath(farHead, hp);

        // Closer headland ridge
        Path head = new Path();
        head.moveTo(0, horizon - 6f * S);
        head.cubicTo(W * 0.12f, horizon - 15f * S, W * 0.26f, horizon - 13f * S, W * 0.39f, horizon + S);
        head.lineTo(0, horizon + 2f * S);
        head.close();
        hp.setShader(new LinearGradient(0, horizon - 16f * S, 0, horizon + 2f * S,
                0xFF7D97A9, 0xFF9EB3C2, Shader.TileMode.CLAMP));
        c.drawPath(head, hp);

        // Soft atmospheric mist along the horizon
        vgrad(c, horizon - 20f * S, horizon + 2f * S, 0x00EEF5F8, 0x55EEF5F8);

        // Ocean
        vgrad(c, horizon, H,
                new int[] {0xFF1E6C9A, 0xFF2B89B3, 0xFF3DAAC5},
                new float[] {0f, 0.46f, 1f});
        glow(c, W * 0.72f, H * 0.78f, W * 0.42f, 0xCC79D3CF);
        glow(c, W * 0.22f, H * 0.76f, W * 0.30f, 0x44104666);
        Path seaClip = new Path();
        seaClip.addRect(0, horizon, W, H, Path.Direction.CW);
        ripples(c, seaClip, rnd, horizon + 3f * S, H - 4f * S, 160, 0x1DFFFFFF, 0x15114461);

        // Coastal peninsula
        Path land = new Path();
        land.moveTo(W * 0.36f, H);
        land.cubicTo(W * 0.47f, H * 0.80f, W * 0.56f, H * 0.65f, W * 0.70f, H * 0.55f);
        land.cubicTo(W * 0.80f, H * 0.48f, W * 0.90f, H * 0.40f, W, H * 0.40f);
        land.lineTo(W, H);
        land.close();

        // Layered surf and shallow-water halo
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
                new int[] {0xFFAAB172, 0xFF718B47, 0xFF445F2B},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(land, lp);

        // Base coastal foliage + finer crisp canopy & rock detail
        speckle(c, land, rnd, 460, 1.4f * S, 3.8f * S, W * 0.35f, H * 0.38f, W, H,
                0xFF4E6A32, 0xFF3D5828, 0xFF8E8B55, 0xFFA99B6C, 0xFF6F8A45, 0xFFB7A57A);
        speckle(c, land, rnd, 650, 0.45f * S, 1.35f * S, W * 0.35f, H * 0.38f, W, H,
                0xFF2E471E, 0xFF5D7A39, 0xFFC5B486, 0xFF879A54);

        vgrad(c, 0, H * 0.55f, 0x22FFFFFF, 0x00FFFFFF);
        return b;
    }

    private static Bitmap alpine() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(11);
        vgrad(c, 0, H * 0.60f,
                new int[] {0xFF447EC3, 0xFF8BB8DF, 0xFFD9E9F4},
                new float[] {0f, 0.52f, 1f});
        glow(c, W * 0.75f, H * 0.12f, W * 0.30f, 0x77FFFFFF);
        glow(c, W * 0.25f, H * 0.18f, W * 0.22f, 0x44FFFFFF);

        Paint p = paint();

        // Far mountain range
        Path far = ridge(rnd, H * 0.28f, H * 0.17f, 7);
        p.setShader(new LinearGradient(0, H * 0.10f, 0, H * 0.48f,
                0xFF8399B2, 0xFFAEC0D1, Shader.TileMode.CLAMP));
        c.drawPath(far, p);
        speckle(c, far, rnd, 180, 0.7f * S, 2.5f * S, 0, H * 0.10f, W, H * 0.32f,
                0xEEF4F7FA, 0xCCE3EAF2);
        vgrad(c, H * 0.25f, H * 0.42f, 0x00DCE8F2, 0x66DCE8F2);

        // Mid mountain range
        Path mid = ridge(rnd, H * 0.38f, H * 0.15f, 6);
        p.setShader(new LinearGradient(0, H * 0.22f, 0, H * 0.54f,
                0xFF576C84, 0xFF768DA4, Shader.TileMode.CLAMP));
        c.drawPath(mid, p);
        speckle(c, mid, rnd, 140, 0.6f * S, 2.0f * S, 0, H * 0.22f, W, H * 0.38f,
                0xDCF0F5F9, 0x442A3748);
        vgrad(c, H * 0.34f, H * 0.50f, 0x00D8E6F0, 0x4DD8E6F0);

        // Near mountain range
        Path near = ridge(rnd, H * 0.46f, H * 0.14f, 5);
        p.setShader(new LinearGradient(0, H * 0.30f, 0, H * 0.58f,
                0xFF394A5E, 0xFF55697E, Shader.TileMode.CLAMP));
        c.drawPath(near, p);
        speckle(c, near, rnd, 120, 0.55f * S, 1.8f * S, 0, H * 0.30f, W, H * 0.44f,
                0xDDF0F4F8, 0x44222D3B);

        // Glacial lake
        vgrad(c, H * 0.56f, H,
                new int[] {0xFF2E6F8F, 0xFF22546F, 0xFF173A4E},
                new float[] {0f, 0.48f, 1f});
        glow(c, W * 0.50f, H * 0.62f, W * 0.50f, 0x5596C3DD);
        vgrad(c, H * 0.56f, H * 0.72f, 0x262B4357, 0x002B4357);
        Path lakeClip = new Path();
        lakeClip.addRect(0, H * 0.56f, W, H, Path.Direction.CW);
        ripples(c, lakeClip, rnd, H * 0.57f, H - 3f * S, 130, 0x1AFFFFFF, 0x160E2A3A);

        // Shoreline conifer treeline
        Path treeline = new Path();
        treeline.moveTo(0, H * 0.60f);
        float treeStep = 3.2f * S;
        for (float x = 0; x <= W + treeStep; x += treeStep) {
            float peakY = H * 0.50f + (rnd.nextFloat() - 0.35f) * 8f * S;
            treeline.lineTo(x + treeStep * 0.5f, peakY);
            treeline.lineTo(x + treeStep, H * 0.54f + rnd.nextFloat() * 3f * S);
        }
        treeline.lineTo(W, H * 0.60f);
        treeline.close();
        p.setShader(new LinearGradient(0, H * 0.49f, 0, H * 0.60f,
                0xFF1A3120, 0xFF28462E, Shader.TileMode.CLAMP));
        c.drawPath(treeline, p);
        speckle(c, treeline, rnd, 440, 0.7f * S, 2.2f * S, 0, H * 0.49f, W, H * 0.60f,
                0xFF1F3A26, 0xFF2B4A30, 0xFF365A38, 0xFF162A1B);

        // Foreground grassy/rocky shore
        Path shore = new Path();
        shore.moveTo(0, H * 0.78f);
        shore.cubicTo(W * 0.16f, H * 0.79f, W * 0.32f, H * 0.83f, W * 0.45f, H);
        shore.lineTo(0, H);
        shore.close();
        Paint edge = paint();
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(2.6f * S);
        edge.setColor(0x44CBE4EE);
        c.drawPath(shore, edge);

        p.setShader(new LinearGradient(0, H * 0.78f, W * 0.45f, H,
                0xFF4E6B3E, 0xFF2E4526, Shader.TileMode.CLAMP));
        c.drawPath(shore, p);
        speckle(c, shore, rnd, 240, 0.65f * S, 2.3f * S, 0, H * 0.75f, W * 0.50f, H,
                0xFF2F4A28, 0xFF56703F, 0xFF7C8A55, 0xFF5C6569);
        return b;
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

    private static Bitmap dunes() {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Random rnd = new Random(19);
        vgrad(c, 0, H * 0.55f,
                new int[] {0xFFDE8F55, 0xFFF1BD84, 0xFFFDE8CA},
                new float[] {0f, 0.55f, 1f});
        glow(c, W * 0.70f, H * 0.42f, W * 0.35f, 0xCCFFF3D6);

        int[] cols = {0xFFE5AE78, 0xFFD99860, 0xFFC77F4B, 0xFFB0663B, 0xFF914E2D};
        float[] tops = {0.44f, 0.53f, 0.63f, 0.74f, 0.86f};
        Paint p = paint();
        Paint crest = paint();
        crest.setStyle(Paint.Style.STROKE);
        crest.setStrokeCap(Paint.Cap.ROUND);
        Paint ripple = paint();
        ripple.setStyle(Paint.Style.STROKE);

        for (int i = 0; i < cols.length; i++) {
            if (i > 0 && i < 3) {
                vgrad(c, H * (tops[i] - 0.08f), H * (tops[i] + 0.03f), 0x00FBE2C0, 0x44FBE2C0);
            }
            Path d = new Path();
            float y = H * tops[i];
            float yStart = y + 10f * S;
            float cx1 = W * 0.25f, cy1 = y + (-18f + i * 3.5f) * S;
            float cx2 = W * 0.55f, cy2 = y + (22f - i * 1.5f) * S;
            float yEnd = y + (-6f + i * 3f) * S;

            d.moveTo(0, yStart);
            d.cubicTo(cx1, cy1, cx2, cy2, W, yEnd);
            d.lineTo(W, H);
            d.lineTo(0, H);
            d.close();

            p.setShader(new LinearGradient(0, y - 20f * S, 0, H,
                    cols[i] | 0xFF000000, darken(cols[i]), Shader.TileMode.CLAMP));
            c.drawPath(d, p);

            // Crisp sunlit sand crest
            Path ridgeCurve = new Path();
            ridgeCurve.moveTo(0, yStart);
            ridgeCurve.cubicTo(cx1, cy1, cx2, cy2, W, yEnd);
            crest.setStrokeWidth((1.1f + i * 0.15f) * S);
            crest.setColor(i < 2 ? 0x4DFFF2D9 : 0x66FFF1D4);
            c.drawPath(ridgeCurve, crest);

            // Subtle wind-swept sand ripples & fine grain on mid/foreground dunes
            if (i >= 2) {
                c.save();
                c.clipPath(d);
                ripple.setStrokeWidth(0.55f * S);
                for (int r = 0; r < 24; r++) {
                    float ry = y + (4f + rnd.nextFloat() * 34f) * S;
                    float rx = rnd.nextFloat() * W * 0.85f;
                    float rw = (35f + rnd.nextFloat() * 80f) * S;
                    Path rp = new Path();
                    rp.moveTo(rx, ry);
                    rp.quadTo(rx + rw * 0.5f, ry - 2.2f * S, rx + rw, ry + 1.2f * S);
                    ripple.setColor((r & 1) == 0 ? 0x16FFF0D4 : 0x144A210E);
                    c.drawPath(rp, ripple);
                }
                c.restore();
                speckle(c, d, rnd, 160, 0.35f * S, 0.95f * S, 0, y - 16f * S, W, H,
                        0x1CFFE8C4, 0x185A2B14);
            }
        }
        return b;
    }

    private static int darken(int c) {
        int r = (int) (((c >> 16) & 0xFF) * 0.7f), g = (int) (((c >> 8) & 0xFF) * 0.7f), b = (int) ((c & 0xFF) * 0.7f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private Scenery() {}
}
