package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Local wallpapers copied into Android/data/com.halo.tvhome/files/wallpapers/. */
final class Scenery {
    static final String DEFAULT_WALLPAPER = "";
    private static final int W = 1920, H = 1080;

    static List<String> all(Context c) {
        List<String> out = new ArrayList<>();
        if (c == null) return out;
        for (File f : photos(c)) out.add("Photo: " + f.getName());
        for (File f : videos(c)) out.add("Video: " + f.getName());
        return out;
    }

    static String resolveName(Context c, String name) {
        List<String> available = all(c);
        if (name != null && available.contains(name)) return name;
        return available.isEmpty() ? DEFAULT_WALLPAPER : available.get(0);
    }

    static File[] videos(Context c) {
        File dir = c != null ? c.getExternalFilesDir("wallpapers") : null;
        if (dir == null) return new File[0];
        File[] fs = dir.listFiles(f -> f.isFile()
                && f.getName().toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mov)$"));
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
        File dir = c != null ? c.getExternalFilesDir("wallpapers") : null;
        if (dir == null) return new File[0];
        File[] fs = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT)
                .matches(".*\\.(jpe?g|png|webp)$"));
        if (fs == null) return new File[0];
        Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        return fs;
    }

    static Bitmap load(Context c, String name) {
        String resolved = resolveName(c, name);
        if (resolved.startsWith("Video: ")) {
            Bitmap b = videoFrame(c, resolved);
            return b != null ? b : defaultWallpaper();
        }
        if (resolved.startsWith("Photo: ")) {
            Bitmap b = photo(c, resolved.substring(7));
            if (b != null) return b;
        }
        // Empty names and selections whose files were deleted use the minimal fallback.
        return defaultWallpaper();
    }

    static Bitmap defaultWallpaper() {
        Bitmap fallback = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        fallback.eraseColor(0xFF0A0C14);
        return fallback;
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

    /**
     * A picker thumbnail at least {@code w}x{@code h}, decoded near that size instead of at full
     * resolution and kept on disk so reopening the picker is quick. Null if it can't be read.
     */
    static Bitmap thumb(Context c, String name, int w, int h) {
        boolean video = name.startsWith("Video: ");
        if (!video && !name.startsWith("Photo: ")) return null;
        File dir = c.getExternalFilesDir("wallpapers");
        File src = video ? videoFile(c, name) : dir == null ? null : new File(dir, name.substring(7));
        if (src == null || !src.isFile()) return null;

        File cacheDir = new File(c.getCacheDir(), "wallpaper-thumbs");
        File cached = new File(cacheDir, Integer.toHexString(src.getPath().hashCode()) + "-"
                + src.length() + "-" + src.lastModified() + "-" + w + "x" + h + ".jpg");
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap b = cached.isFile() ? BitmapFactory.decodeFile(cached.getPath(), o) : null;
        if (b != null) return b;

        b = video ? videoThumb(src, w, h) : photoThumb(src, w, h);
        if (b == null) return null;
        File tmp = new File(cacheDir, cached.getName() + ".tmp");
        boolean ok = false;
        if (cacheDir.isDirectory() || cacheDir.mkdirs()) {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                ok = b.compress(Bitmap.CompressFormat.JPEG, 88, out);
            } catch (java.io.IOException ignored) {
            }
            if (!ok || !tmp.renameTo(cached)) tmp.delete();
        }
        return b;
    }

    private static Bitmap photoThumb(File f, int w, int h) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    private static Bitmap videoThumb(File f, int w, int h) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getPath());
            Bitmap b = mmr.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h);
            return b != null ? b : mmr.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h);
        } catch (RuntimeException e) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static Bitmap photo(Context c, String file) {
        if (c == null || file == null || file.isEmpty()) return null;
        File dir = c.getExternalFilesDir("wallpapers");
        if (dir == null) return null;
        File f = new File(dir, file);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= W && o.outHeight / (sample * 2) >= H) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    private Scenery() {}
}
