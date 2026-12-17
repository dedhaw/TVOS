package com.halo.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Searches Apple's App Store / tvOS directory and downloads high-resolution app artwork. */
final class IconFetcher {
    private static final int SEARCH_TIMEOUT_MS = 7000;
    private static final int DOWNLOAD_TIMEOUT_MS = 8000;
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_DIM_PX = 512;
    private static final int MAX_RESULTS = 8;
    private static final String USER_AGENT = "HaloHome/1.0";

    private static final Map<String, String> KNOWN_PACKAGES;
    static {
        Map<String, String> m = new HashMap<>();
        m.put("org.smarttube.stable", "YouTube");
        m.put("com.teamsmart.videomanager.tv", "YouTube");
        m.put("com.liskovsoft.smarttubetv", "YouTube");
        m.put("cm.aptoidetv.pt", "App Store");
        m.put("com.halo.tvhome.store", "App Store");
        m.put("com.netflix.ninja", "Netflix");
        m.put("com.spotify.tv.android", "Spotify");
        m.put("com.disney.disneyplus", "Disney+");
        m.put("com.amazon.amazonvideo.livingroom", "Prime Video");
        m.put("com.amazon.firebat", "Prime Video");
        m.put("com.wbd.stream", "Max");
        m.put("org.jellyfin.androidtv", "Jellyfin");
        m.put("org.videolan.vlc", "VLC");
        m.put("com.stremio.one", "Stremio");
        m.put("com.limelight", "Moonlight Game Streaming");
        KNOWN_PACKAGES = Collections.unmodifiableMap(m);
    }

    static final class Result {
        final String name, developer, artUrl;
        final boolean tv;

        Result(String name, String developer, String artUrl, boolean tv) {
            this.name = name;
            this.developer = developer;
            this.artUrl = artUrl;
            this.tv = tv;
        }
    }

    static String normalizeQuery(String pkg, String label) {
        if (pkg != null) {
            String mapped = KNOWN_PACKAGES.get(pkg);
            if (mapped != null) return mapped;
        }
        String q = label == null ? "" : label.trim();
        if (q.isEmpty()) return "";
        String lower = q.toLowerCase(Locale.US);
        String[] longSuffixes = {" for android tv", " for fire tv"};
        for (String suf : longSuffixes) {
            if (lower.endsWith(suf)) {
                String stripped = q.substring(0, q.length() - suf.length()).trim();
                if (stripped.length() >= 2) return stripped;
            }
        }
        if (lower.endsWith(" tv")) {
            String stripped = q.substring(0, q.length() - 3).trim();
            if (stripped.length() > 4) return stripped;
        }
        return q;
    }

    static List<Result> search(String query) {
        if (query == null) return Collections.emptyList();
        String trimmed = query.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();

        try {
            String encoded = URLEncoder.encode(trimmed, "UTF-8");
            List<Result> results = queryItunes(
                    "https://itunes.apple.com/search?term=" + encoded + "&entity=tvSoftware,software&limit=10");
            if (results.isEmpty()) {
                results = queryItunes(
                        "https://itunes.apple.com/search?term=" + encoded + "&entity=software&limit=10");
            }
            return results;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<Result> queryItunes(String urlStr) {
        byte[] body = fetchBytes(urlStr, SEARCH_TIMEOUT_MS, 2 * 1024 * 1024);
        if (body == null || body.length == 0) return Collections.emptyList();

        try {
            JSONObject root = new JSONObject(new String(body, "UTF-8"));
            JSONArray arr = root.optJSONArray("results");
            if (arr == null || arr.length() == 0) return Collections.emptyList();

            Set<String> seenUrls = new LinkedHashSet<>();
            List<Result> tvFirst = new ArrayList<>();
            List<Result> mobileRest = new ArrayList<>();

            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String artUrl = o.optString("artworkUrl512", "").trim();
                if (artUrl.isEmpty()) {
                    String art100 = o.optString("artworkUrl100", "").trim();
                    if (!art100.isEmpty()) {
                        artUrl = art100.replace("100x100bb", "512x512bb");
                    }
                }
                if (artUrl.isEmpty() || !seenUrls.add(artUrl)) continue;

                String name = o.optString("trackName", "").trim();
                String dev = o.optString("artistName", "").trim();
                String kind = o.optString("kind", "");
                boolean tv = "tv-software".equals(kind);

                Result r = new Result(name, dev, artUrl, tv);
                if (tv) tvFirst.add(r);
                else mobileRest.add(r);
            }

            List<Result> out = new ArrayList<>(Math.min(MAX_RESULTS, tvFirst.size() + mobileRest.size()));
            for (Result r : tvFirst) {
                if (out.size() >= MAX_RESULTS) break;
                out.add(r);
            }
            for (Result r : mobileRest) {
                if (out.size() >= MAX_RESULTS) break;
                out.add(r);
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    static Bitmap download(String urlStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) return null;
        byte[] data = fetchBytes(urlStr.trim(), DOWNLOAD_TIMEOUT_MS, MAX_IMAGE_BYTES);
        if (data == null || data.length == 0) return null;

        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while ((bounds.outWidth / sample) > MAX_DIM_PX || (bounds.outHeight / sample) > MAX_DIM_PX) {
                sample *= 2;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bmp == null) return null;

            int w = bmp.getWidth();
            int h = bmp.getHeight();
            if (w > MAX_DIM_PX || h > MAX_DIM_PX) {
                float scale = Math.min(MAX_DIM_PX / (float) w, MAX_DIM_PX / (float) h);
                int nw = Math.max(1, Math.round(w * scale));
                int nh = Math.max(1, Math.round(h * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] fetchBytes(String urlStr, int timeoutMs, int maxBytes) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return null;

            in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) return null;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
            if (conn != null) conn.disconnect();
        }
    }

    private IconFetcher() {}
}
