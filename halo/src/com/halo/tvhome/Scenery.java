package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Local wallpapers and artwork copied into Android/data/com.halo.tvhome/files/wallpapers/.
 * Files live in per-category subfolders (e.g. files/wallpapers/space/Earthrise.jpg) so the
 * picker can group them; a flat file (no subfolder) is treated as "other".
 */
final class Scenery {
    static final String DEFAULT_WALLPAPER = "";
    private static final int W = 1920, H = 1080;

    /** Display order for the picker; anything not in this list is grouped under "Other". */
    static final String[] CATEGORY_ORDER = {"modern", "aerial", "art", "nature", "space", "other"};

    static String categoryOf(File f) {
        File parent = f.getParentFile();
        if (parent == null) return "other";
        String dirName = parent.getName();
        if ("wallpapers".equals(dirName)) return "other";
        if ("art".equals(dirName)) return "art";
        for (String c : CATEGORY_ORDER) if (c.equalsIgnoreCase(dirName)) return c;
        return "other";
    }

    static String categoryLabel(String category) {
        switch (category) {
            case "modern": return "Modern";
            case "aerial": return "Aerial";
            case "art": return "Art";
            case "nature": return "Nature";
            case "space": return "Space";
            default: return "Other";
        }
    }

    static List<String> all(Context c) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : grouped(c).entrySet()) {
            for (String n : e.getValue()) out.add(n);
        }
        return out;
    }

    /** Category -> names, grouped in CATEGORY_ORDER with "other" last. */
    static Map<String, List<String>> grouped(Context c) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (c == null) return out;
        for (String cat : CATEGORY_ORDER) out.put(cat, new ArrayList<>());
        for (File f : files(c, "jpg", "jpeg", "png", "webp")) {
            out.get(categoryOf(f)).add("Photo: " + f.getName());
        }
        for (File f : files(c, "mp4", "mov")) {
            out.get(categoryOf(f)).add("Video: " + f.getName());
        }
        // Keep only non-empty categories, in display order.
        Map<String, List<String>> filtered = new LinkedHashMap<>();
        for (String cat : CATEGORY_ORDER) {
            List<String> names = out.get(cat);
            if (names != null && !names.isEmpty()) filtered.put(cat, names);
        }
        return filtered;
    }

    static String resolveName(Context c, String name) {
        List<String> available = all(c);
        if (name != null && available.contains(name)) return name;
        return available.isEmpty() ? DEFAULT_WALLPAPER : available.get(0);
    }

    static File[] videos(Context c) {
        return files(c, "mp4", "mov");
    }

    static File videoFile(Context c, String name) {
        if (c == null || name == null || !name.startsWith("Video: ")) return null;
        String fileName = name.substring(7);
        if (fileName.isEmpty()) return null;
        return resolve(c, fileName);
    }

    static File[] photos(Context c) {
        return files(c, "jpg", "jpeg", "png", "webp");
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
        File src = video ? videoFile(c, name) : resolve(c, name.substring(7));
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

    /**
     * The depth mask pushed next to a still wallpaper by add-wallpaper.sh / fit-wallpapers.sh:
     * {@code <file>.depth}, a grey PNG, white where something stands in front of the clock.
     * Never listed as a wallpaper itself (the extension is not an image one).
     */
    static File depthFile(Context c, String name) {
        if (name == null || !name.startsWith("Photo: ")) return null;
        File f = resolve(c, name.substring(7));
        if (f == null) return null;
        File d = new File(f.getPath() + ".depth");
        return d.isFile() && d.canRead() ? d : null;
    }

    /** Resolves a filename from files/wallpapers/ (or files/art/ for legacy files). */
    private static File resolve(Context c, String fileName) {
        if (c == null || fileName == null || fileName.isEmpty()) return null;
        File wallpapers = c.getExternalFilesDir("wallpapers");
        if (wallpapers != null && wallpapers.isDirectory()) {
            File f = new File(wallpapers, fileName);
            if (f.isFile() && f.canRead()) return f;
            File[] subdirs = wallpapers.listFiles(File::isDirectory);
            if (subdirs != null) {
                for (File sub : subdirs) {
                    f = new File(sub, fileName);
                    if (f.isFile() && f.canRead()) return f;
                }
            }
        }
        File art = c.getExternalFilesDir("art");
        if (art != null) {
            File f = new File(art, fileName);
            if (f.isFile() && f.canRead()) return f;
        }
        return null;
    }

    /** Lists files from files/wallpapers/ and its category subfolders (and files/art/). */
    private static File[] files(Context c, String... exts) {
        if (c == null) return new File[0];
        List<File> out = new ArrayList<>();
        File wallpapers = c.getExternalFilesDir("wallpapers");
        if (wallpapers != null && wallpapers.isDirectory()) {
            collect(wallpapers, exts, out);
            File[] subdirs = wallpapers.listFiles(File::isDirectory);
            if (subdirs != null) {
                for (File sub : subdirs) collect(sub, exts, out);
            }
        }
        File art = c.getExternalFilesDir("art");
        if (art != null && art.isDirectory()) {
            collect(art, exts, out);
        }
        Collections.sort(out, (a, b) -> a.getName().compareTo(b.getName()));
        return out.toArray(new File[0]);
    }

    private static void collect(File dir, String[] exts, List<File> out) {
        File[] fs = dir.listFiles(f -> {
            if (!f.isFile()) return false;
            String n = f.getName().toLowerCase(Locale.ROOT);
            for (String ext : exts) if (n.endsWith("." + ext)) return true;
            return false;
        });
        if (fs == null) return;
        Collections.addAll(out, fs);
    }

    private static Bitmap photo(Context c, String file) {
        if (c == null || file == null || file.isEmpty()) return null;
        File f = resolve(c, file);
        if (f == null) return null;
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
