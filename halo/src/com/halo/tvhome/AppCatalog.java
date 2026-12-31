package com.halo.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-catalog TV App Store backend combining curated TV essentials with
 * parallel federated search across Aptoide TV, Aptoide, F-Droid, and GitHub Releases.
 */
final class AppCatalog {
    static final String SRC_CURATED = "Curated";
    static final String SRC_APTOIDE_TV = "Aptoide TV";
    static final String SRC_APTOIDE = "Aptoide";
    static final String SRC_FDROID = "F-Droid";
    static final String SRC_GITHUB = "GitHub";
    static final String SRC_AMAZON = "Amazon";
    static final String AMAZON_PKG = "com.amazon.venezia";

    static final int CAT_FEATURED = 0;
    static final int CAT_MEDIA = 1;
    static final int CAT_UTILITIES = 2;

    static final int RES_DIRECT = 0;
    static final int RES_GITHUB = 1;
    static final int RES_FDROID = 2;
    static final int RES_STREMIO = 3;

    private static final int TIMEOUT_CONNECT_MS = 4_000;
    private static final int TIMEOUT_READ_MS = 5_000;
    private static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ICON_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ICON_DIM = 160;
    private static final int SEARCH_CACHE_MAX = 16;
    private static final long SEARCH_CACHE_TTL_NS = TimeUnit.MINUTES.toNanos(5);
    private static final String USER_AGENT = "HaloHome";

    private static final ExecutorService SEARCH_POOL = Executors.newFixedThreadPool(
            4, new ThreadFactory() {
                private final AtomicInteger nextId = new AtomicInteger(1);

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "AppCatalog-Search-" + nextId.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
            });

    private static final class SearchCacheEntry {
        final List<Item> items;
        final long createdNs;

        SearchCacheEntry(List<Item> items, long createdNs) {
            this.items = items;
            this.createdNs = createdNs;
        }
    }

    private static final Map<String, SearchCacheEntry> SEARCH_CACHE =
            new LinkedHashMap<String, SearchCacheEntry>(SEARCH_CACHE_MAX + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SearchCacheEntry> eldest) {
                    return size() > SEARCH_CACHE_MAX;
                }
            };

    private static final Pattern STREMIO_APK_PATTERN = Pattern.compile(
            "https?://[^\"'\\s<>]+stremio[^\"'\\s<>]*\\.apk", Pattern.CASE_INSENSITIVE);

    static final class Item {
        static final int RES_DIRECT = AppCatalog.RES_DIRECT;
        static final int RES_GITHUB = AppCatalog.RES_GITHUB;
        static final int RES_FDROID = AppCatalog.RES_FDROID;
        static final int RES_STREMIO = AppCatalog.RES_STREMIO;

        final String id;
        final String name;
        final String pkg;
        final String summary;
        final String source;
        final String iconUrl;
        final String version;
        final String sizeLabel;
        final boolean trusted;
        final String directApkUrl;
        final int resolverType;
        final String resolverTarget;
        final int category;
        final String keywords;

        Item(String id, String name, String pkg, String summary, String source,
             String iconUrl, String version, String sizeLabel, boolean trusted,
             String directApkUrl, int resolverType, String resolverTarget) {
            this(id, name, pkg, summary, source, iconUrl, version, sizeLabel,
                    trusted, directApkUrl, resolverType, resolverTarget, CAT_FEATURED, "");
        }

        Item(String id, String name, String pkg, String summary, String source,
             String iconUrl, String version, String sizeLabel, boolean trusted,
             String directApkUrl, int resolverType, String resolverTarget,
             int category, String keywords) {
            this.id = nonNull(id);
            this.name = nonNull(name);
            this.pkg = nonNull(pkg);
            this.summary = nonNull(summary);
            this.source = nonNull(source);
            this.iconUrl = nonNull(iconUrl);
            this.version = nonNull(version);
            this.sizeLabel = nonNull(sizeLabel);
            this.trusted = trusted;
            this.directApkUrl = nonNull(directApkUrl);
            this.resolverType = resolverType;
            this.resolverTarget = nonNull(resolverTarget);
            this.category = category;
            this.keywords = nonNull(keywords);
        }
    }

    private static final List<Item> CURATED_MEDIA = buildCuratedMedia();
    private static final List<Item> CURATED_UTILITIES = buildCuratedUtilities();

    private AppCatalog() {}

    private static List<Item> buildCuratedMedia() {
        List<Item> list = new ArrayList<>();
        list.add(curatedItem("smarttube", "SmartTube", "org.smarttube.stable",
                "Ad-free YouTube client built for Android TV",
                "https://raw.githubusercontent.com/yuliskov/SmartTube/master/smarttubetv/src/ststable/res/mipmap-nodpi/app_icon.png",
                RES_GITHUB, "yuliskov/SmartTube", CAT_MEDIA,
                "youtube yt video sponsorblock 4k"));
        list.add(curatedItem("jellyfin", "Jellyfin TV", "org.jellyfin.androidtv",
                "Stream movies, shows & music from your Jellyfin server",
                "https://github.com/jellyfin.png?size=160",
                RES_GITHUB, "jellyfin/jellyfin-androidtv", CAT_MEDIA,
                "media server movies plex emby dlna"));
        list.add(curatedItem("nova", "Nova Video Player", "org.courville.nova",
                "Open-source local & network video player (SMB/UPnP)",
                "https://github.com/nova-video-player.png?size=160",
                RES_GITHUB, "nova-video-player/aos-AVP", CAT_MEDIA,
                "smb upnp ftp webdav nas mkv subtitles"));
        list.add(curatedItem("vlc", "VLC", "org.videolan.vlc",
                "Universal media player for local & network streams",
                "https://f-droid.org/repo/org.videolan.vlc/en-US/icon.png",
                RES_FDROID, "org.videolan.vlc", CAT_MEDIA,
                "video audio player iptv mkv mp4 smb"));
        list.add(curatedItem("stremio", "Stremio", "com.stremio.one",
                "Modern media center & streaming hub for Android TV",
                "https://www.stremio.com/website/stremio-logo-small.png",
                RES_STREMIO, "https://www.stremio.com/downloads", CAT_MEDIA,
                "streaming addons movies series cinema"));
        list.add(curatedItem("kodi", "Kodi", "org.xbmc.kodi",
                "Open-source home theater & media center",
                "https://github.com/xbmc.png?size=160",
                RES_FDROID, "org.xbmc.kodi", CAT_MEDIA,
                "xbmc media center home theater addons"));
        return Collections.unmodifiableList(list);
    }

    private static List<Item> buildCuratedUtilities() {
        List<Item> list = new ArrayList<>();
        list.add(curatedItem("tvbro", "TV Bro", "com.phlox.tvwebbrowser",
                "Fast open-source web browser designed for TV remotes",
                "https://raw.githubusercontent.com/truefedex/tv-bro/master/app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp",
                RES_GITHUB, "truefedex/tv-bro", CAT_UTILITIES,
                "web browser internet surf remote"));
        list.add(curatedItem("moonlight", "Moonlight", "com.limelight",
                "Low-latency PC game streaming over LAN",
                "https://github.com/moonlight-stream.png?size=160",
                RES_GITHUB, "moonlight-stream/moonlight-android", CAT_UTILITIES,
                "gaming pc gamestream sunshine nvidia stream"));
        list.add(curatedItem("localsend", "LocalSend", "org.localsend.localsend_app",
                "AirDrop-style wireless file sharing over local Wi-Fi",
                "https://raw.githubusercontent.com/localsend/localsend/main/app/assets/img/logo-512.png",
                RES_GITHUB, "localsend/localsend", CAT_UTILITIES,
                "airdrop transfer files wifi share lan"));
        list.add(curatedItem("aurora", "Aurora Store", "com.aurora.store",
                "Open-source Google Play client (no Google account required)",
                "https://f-droid.org/repo/com.aurora.store/en-US/icon.png",
                RES_FDROID, "com.aurora.store", CAT_UTILITIES,
                "google play store apps market"));
        list.add(curatedItem("droidify", "Droid-ify", "com.looker.droidify",
                "Lightweight open-source F-Droid repository client",
                "https://github.com/Droid-ify.png?size=160",
                RES_GITHUB, "Droid-ify/client", CAT_UTILITIES,
                "fdroid repo foss store client"));
        return Collections.unmodifiableList(list);
    }

    private static Item curatedItem(String id, String name, String pkg, String summary,
                                    String iconUrl, int resolverType, String resolverTarget,
                                    int category, String keywords) {
        return new Item(id, name, pkg, summary, SRC_CURATED, iconUrl,
                "", "", true, "", resolverType, resolverTarget, category, keywords);
    }

    /** Returns curated TV essentials for the requested category. */
    static List<Item> curated(int category) {
        if (category == CAT_MEDIA) return new ArrayList<>(CURATED_MEDIA);
        if (category == CAT_UTILITIES) return new ArrayList<>(CURATED_UTILITIES);

        // CAT_FEATURED: interleave top media and utility essentials so both appear at the top.
        List<Item> featured = new ArrayList<>();
        int max = Math.max(CURATED_MEDIA.size(), CURATED_UTILITIES.size());
        for (int i = 0; i < max; i++) {
            if (i < CURATED_MEDIA.size()) featured.add(CURATED_MEDIA.get(i));
            if (i < CURATED_UTILITIES.size()) featured.add(CURATED_UTILITIES.get(i));
        }
        return featured;
    }

    /**
     * Fans out search concurrently across Curated, Aptoide TV/Aptoide, F-Droid, and GitHub,
     * deduplicating by package name with priority: Curated > Aptoide TV > F-Droid > Aptoide > GitHub.
     */
    static List<Item> searchAll(String query, String sourceFilter) {
        String q = query == null ? "" : query.trim();
        String filter = sourceFilter == null ? "" : sourceFilter.trim();
        boolean all = filter.isEmpty() || "All".equalsIgnoreCase(filter);

        if (q.isEmpty()) {
            if (all || SRC_CURATED.equalsIgnoreCase(filter)) return curated(CAT_FEATURED);
            return new ArrayList<>();
        }

        boolean wantCurated = all || SRC_CURATED.equalsIgnoreCase(filter);
        boolean wantAptoide = all || SRC_APTOIDE_TV.equalsIgnoreCase(filter)
                || SRC_APTOIDE.equalsIgnoreCase(filter);
        boolean wantFdroid = all || SRC_FDROID.equalsIgnoreCase(filter);
        boolean wantGithub = all || SRC_GITHUB.equalsIgnoreCase(filter);
        if (!wantCurated && !wantAptoide && !wantFdroid && !wantGithub) {
            return new ArrayList<>();
        }

        String cacheKey = (all ? "" : filter.toLowerCase(Locale.US))
                + "\0" + q.toLowerCase(Locale.US);
        long now = System.nanoTime();
        synchronized (SEARCH_CACHE) {
            SearchCacheEntry cached = SEARCH_CACHE.get(cacheKey);
            if (cached != null) {
                if ((now - cached.createdNs) < SEARCH_CACHE_TTL_NS) {
                    return new ArrayList<>(cached.items);
                }
                SEARCH_CACHE.remove(cacheKey);
            }
        }

        Future<List<Item>> fCurated = wantCurated ? SEARCH_POOL.submit(new Callable<List<Item>>() {
            @Override public List<Item> call() { return searchCurated(q); }
        }) : null;
        Future<List<Item>> fAptoide = wantAptoide ? SEARCH_POOL.submit(new Callable<List<Item>>() {
            @Override public List<Item> call() { return searchAptoide(q); }
        }) : null;
        Future<List<Item>> fFdroid = wantFdroid ? SEARCH_POOL.submit(new Callable<List<Item>>() {
            @Override public List<Item> call() { return searchFdroid(q); }
        }) : null;
        Future<List<Item>> fGithub = wantGithub ? SEARCH_POOL.submit(new Callable<List<Item>>() {
            @Override public List<Item> call() { return searchGithub(q); }
        }) : null;

        List<Item> curatedList = await(fCurated);
        List<Item> aptoideCombined = await(fAptoide);
        List<Item> fdroidList = await(fFdroid);
        List<Item> githubList = await(fGithub);

        List<Item> aptoideTvList = new ArrayList<>();
        List<Item> aptoideRegularList = new ArrayList<>();
        for (Item it : aptoideCombined) {
            if (SRC_APTOIDE_TV.equals(it.source)) aptoideTvList.add(it);
            else aptoideRegularList.add(it);
        }

        // Merge in strict priority order: Curated -> Aptoide TV -> F-Droid -> Aptoide -> GitHub.
        List<Item> out = new ArrayList<>();
        Set<String> seenPkg = new HashSet<>();
        Set<String> seenId = new HashSet<>();
        appendUnique(out, curatedList, seenPkg, seenId);
        appendUnique(out, aptoideTvList, seenPkg, seenId);
        appendUnique(out, fdroidList, seenPkg, seenId);
        appendUnique(out, aptoideRegularList, seenPkg, seenId);
        appendUnique(out, githubList, seenPkg, seenId);

        if (!out.isEmpty()) {
            synchronized (SEARCH_CACHE) {
                SEARCH_CACHE.put(cacheKey, new SearchCacheEntry(
                        Collections.unmodifiableList(new ArrayList<>(out)), System.nanoTime()));
            }
        }
        return out;
    }

    private static List<Item> await(Future<List<Item>> f) {
        if (f == null) return Collections.emptyList();
        try {
            List<Item> res = f.get(7, TimeUnit.SECONDS);
            return res != null ? res : Collections.emptyList();
        } catch (Exception ignored) {
            f.cancel(true);
            return Collections.emptyList();
        }
    }

    private static void appendUnique(List<Item> out, List<Item> src,
                                     Set<String> seenPkg, Set<String> seenId) {
        for (Item item : src) {
            if (!item.pkg.isEmpty() && !seenPkg.add(item.pkg)) continue;
            if (!item.id.isEmpty() && !seenId.add(item.id)) continue;
            out.add(item);
        }
    }

    private static List<Item> searchCurated(String q) {
        String ql = q.toLowerCase(Locale.US);
        List<Item> out = new ArrayList<>();
        for (Item item : curated(CAT_FEATURED)) {
            if (item.name.toLowerCase(Locale.US).contains(ql)
                    || item.summary.toLowerCase(Locale.US).contains(ql)
                    || item.pkg.toLowerCase(Locale.US).contains(ql)
                    || item.keywords.toLowerCase(Locale.US).contains(ql)) {
                out.add(item);
            }
        }
        return out;
    }

    private static List<Item> searchAptoide(String q) {
        List<Item> out = new ArrayList<>();
        String enc = urlEncode(q);
        String tvUrl = "https://ws75.aptoide.com/api/7/apps/search?query="
                + enc + "&store_name=appstv&limit=10&trusted=true";
        parseAptoideSearch(fetchJson(tvUrl, false), SRC_APTOIDE_TV, out);

        if (out.size() < 6) {
            String allUrl = "https://ws75.aptoide.com/api/7/apps/search?query="
                    + enc + "&limit=10&trusted=true";
            parseAptoideSearch(fetchJson(allUrl, false), SRC_APTOIDE, out);
        }
        return out;
    }

    private static void parseAptoideSearch(String json, String source, List<Item> out) {
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(json);
            JSONObject datalist = root.optJSONObject("datalist");
            if (datalist == null) return;
            JSONArray list = datalist.optJSONArray("list");
            if (list == null) return;

            for (int i = 0; i < list.length(); i++) {
                JSONObject app = list.optJSONObject(i);
                if (app == null) continue;
                String name = app.optString("name", "").trim();
                String pkg = app.optString("package", "").trim();
                if (name.isEmpty() || pkg.isEmpty()) continue;

                JSONObject file = app.optJSONObject("file");
                if (file == null) continue;
                String path = file.optString("path", "").trim();
                if (!isDirectApkPath(path)) continue;

                String ver = file.optString("vername", "").trim();
                long bytes = file.optLong("filesize", 0L);
                String sizeLabel = bytes > 0 ? formatBytes(bytes) : "";
                JSONObject malware = file.optJSONObject("malware");
                String rank = malware != null ? malware.optString("rank", "") : "";
                boolean trusted = "TRUSTED".equalsIgnoreCase(rank);
                String icon = app.optString("icon", "").trim();
                String summary = SRC_APTOIDE_TV.equals(source)
                        ? "Android TV release via Aptoide TV"
                        : "Android APK via Aptoide";

                out.add(new Item(source + ":" + pkg, name, pkg, summary, source, icon,
                        ver, sizeLabel, trusted, path, RES_DIRECT, path));
            }
        } catch (Exception ignored) {
        }
    }

    private static List<Item> searchFdroid(String q) {
        List<Item> out = new ArrayList<>();
        String json = fetchJson("https://search.f-droid.org/api/search_apps?q=" + urlEncode(q), false);
        if (json == null || json.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray apps = root.optJSONArray("apps");
            if (apps == null) return out;
            int limit = Math.min(8, apps.length());
            for (int i = 0; i < limit; i++) {
                JSONObject app = apps.optJSONObject(i);
                if (app == null) continue;
                String name = app.optString("name", "").trim();
                String summary = app.optString("summary", "").trim();
                String icon = app.optString("icon", "").trim();
                String url = app.optString("url", "").trim();
                String pkg = extractFdroidPkg(url);
                if (name.isEmpty() || pkg.isEmpty()) continue;

                out.add(new Item("fdroid:" + pkg, name, pkg, summary, SRC_FDROID, icon,
                        "", "", true, "", RES_FDROID, pkg));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<Item> searchGithub(String q) {
        List<Item> out = new ArrayList<>();
        String url = "https://api.github.com/search/repositories?q="
                + urlEncode(q) + "+android&sort=stars&per_page=5";
        String json = fetchJson(url, true);
        if (json == null || json.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray items = root.optJSONArray("items");
            if (items == null) return out;
            for (int i = 0; i < items.length(); i++) {
                JSONObject repo = items.optJSONObject(i);
                if (repo == null) continue;
                String name = repo.optString("name", "").trim();
                String fullName = repo.optString("full_name", "").trim();
                String desc = repo.optString("description", "").trim();
                if ("null".equals(desc)) desc = "";
                int stars = repo.optInt("stargazers_count", 0);
                JSONObject owner = repo.optJSONObject("owner");
                String avatar = owner != null ? owner.optString("avatar_url", "").trim() : "";
                if (fullName.isEmpty()) continue;
                if (name.isEmpty()) name = fullName;

                String summary = stars > 0
                        ? formatStars(stars) + (desc.isEmpty() ? "" : " · " + desc)
                        : desc;
                out.add(new Item("gh:" + fullName, name, "", summary, SRC_GITHUB, avatar,
                        "", "", true, "", RES_GITHUB, fullName));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Dynamically resolves the best APK download URL for the device's supported ABIs. */
    static String resolveApkUrl(Item item) {
        if (item == null) return null;
        switch (item.resolverType) {
            case RES_DIRECT:
                if (!item.directApkUrl.isEmpty()) return item.directApkUrl;
                return item.resolverTarget.isEmpty() ? null : item.resolverTarget;

            case RES_FDROID: {
                String pkg = !item.resolverTarget.isEmpty() ? item.resolverTarget : item.pkg;
                String url = resolveFdroid(pkg);
                if (url != null) return url;
                return resolveAptoideByPkg(pkg);
            }

            case RES_GITHUB:
                return resolveGithubRelease(item.resolverTarget);

            case RES_STREMIO: {
                String url = resolveStremio(item.resolverTarget);
                if (url != null) return url;
                return resolveAptoideByPkg(!item.pkg.isEmpty() ? item.pkg : "com.stremio.one");
            }

            default:
                return null;
        }
    }

    private static String resolveFdroid(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        String json = fetchJson("https://f-droid.org/api/v1/packages/" + urlEncode(pkg), false);
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(json);
            long ver = root.optLong("suggestedVersionCode", -1L);
            if (ver <= 0L) {
                JSONArray packages = root.optJSONArray("packages");
                if (packages != null && packages.length() > 0) {
                    for (int i = 0; i < packages.length(); i++) {
                        JSONObject p = packages.optJSONObject(i);
                        if (p != null) ver = Math.max(ver, p.optLong("versionCode", -1L));
                    }
                }
            }
            if (ver > 0L) return "https://f-droid.org/repo/" + pkg + "_" + ver + ".apk";
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String resolveAptoideByPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        String json = fetchJson("https://ws75.aptoide.com/api/7/app/get?package_name=" + urlEncode(pkg), false);
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(json);
            JSONObject nodes = root.optJSONObject("nodes");
            if (nodes == null) return null;
            JSONObject meta = nodes.optJSONObject("meta");
            if (meta == null) return null;
            JSONObject data = meta.optJSONObject("data");
            if (data == null) return null;
            JSONObject file = data.optJSONObject("file");
            if (file == null) return null;
            String path = file.optString("path", "").trim();
            return isDirectApkPath(path) ? path : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String resolveGithubRelease(String ownerRepo) {
        if (ownerRepo == null || ownerRepo.isEmpty()) return null;
        String latestJson = fetchJson("https://api.github.com/repos/" + ownerRepo + "/releases/latest", true);
        String best = pickBestApkFromReleaseJson(latestJson);
        if (best != null) return best;

        // Some repos tag pre-releases or skip /releases/latest; inspect top 3 releases as fallback.
        String listJson = fetchJson("https://api.github.com/repos/" + ownerRepo + "/releases?per_page=3", true);
        if (listJson == null || listJson.isEmpty()) return null;
        try {
            JSONArray releases = new JSONArray(listJson);
            for (int i = 0; i < releases.length(); i++) {
                JSONObject rel = releases.optJSONObject(i);
                if (rel == null) continue;
                String candidate = pickBestApkFromAssets(rel.optJSONArray("assets"));
                if (candidate != null) return candidate;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String pickBestApkFromReleaseJson(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject release = new JSONObject(json);
            return pickBestApkFromAssets(release.optJSONArray("assets"));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String pickBestApkFromAssets(JSONArray assets) {
        if (assets == null || assets.length() == 0) return null;
        Map<String, String> candidates = new LinkedHashMap<>();
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) continue;
            String dl = asset.optString("browser_download_url", "").trim();
            String name = asset.optString("name", "").trim();
            String check = name.isEmpty() ? dl : name;
            if (!dl.isEmpty() && check.toLowerCase(Locale.US).endsWith(".apk")) {
                candidates.put(dl, check);
            }
        }
        return selectBestApkCandidate(candidates);
    }

    private static String resolveStremio(String downloadsUrl) {
        String url = (downloadsUrl == null || downloadsUrl.isEmpty())
                ? "https://www.stremio.com/downloads" : downloadsUrl;
        String html = fetchText(url, false);
        if (html == null || html.isEmpty()) return null;
        Matcher m = STREMIO_APK_PATTERN.matcher(html);
        Map<String, String> candidates = new LinkedHashMap<>();
        while (m.find()) {
            String found = m.group();
            int slash = found.lastIndexOf('/');
            String label = slash >= 0 ? found.substring(slash + 1) : found;
            candidates.put(found, label);
        }
        return selectBestApkCandidate(candidates);
    }

    private static String selectBestApkCandidate(Map<String, String> urlToLabel) {
        if (urlToLabel.isEmpty()) return null;
        String[] abis = Build.SUPPORTED_ABIS;
        boolean hasArm64 = false;
        boolean hasArm32 = false;
        boolean hasX86_64 = false;
        boolean hasX86 = false;
        String primaryAbi = (abis != null && abis.length > 0)
                ? abis[0].toLowerCase(Locale.US) : "armeabi-v7a";
        if (abis != null) {
            for (String abi : abis) {
                String a = abi.toLowerCase(Locale.US);
                if (a.contains("arm64")) hasArm64 = true;
                else if (a.contains("armeabi")) hasArm32 = true;
                else if (a.contains("x86_64")) hasX86_64 = true;
                else if (a.contains("x86")) hasX86 = true;
            }
        }

        String bestUrl = null;
        int bestScore = Integer.MIN_VALUE;

        for (Map.Entry<String, String> e : urlToLabel.entrySet()) {
            String lower = (e.getValue() + " " + e.getKey()).toLowerCase(Locale.US);
            int score = 0;

            boolean isArm64 = lower.contains("arm64") || lower.contains("aarch64") || lower.contains("v8a");
            boolean isArm32 = lower.contains("armeabi") || lower.contains("armv7") || lower.contains("arm-v7")
                    || lower.contains("arm32") || lower.contains("v7a");
            boolean isX86_64 = lower.contains("x86_64") || lower.contains("x86-64") || lower.contains("amd64");
            boolean isX86 = !isX86_64 && lower.contains("x86");

            if (isArm64) {
                score += hasArm64 ? (primaryAbi.contains("arm64") ? 120 : 95) : -500;
            } else if (isArm32) {
                score += hasArm32 ? (primaryAbi.contains("armeabi") ? 120 : 90) : -300;
            } else if (isX86_64) {
                score += hasX86_64 ? 100 : -500;
            } else if (isX86) {
                score += hasX86 ? 95 : -500;
            } else if (lower.contains("universal") || lower.contains("fat") || lower.contains("all")) {
                score += 65;
            } else {
                // No explicit ABI tag usually indicates a universal/single APK build.
                score += 55;
            }

            if (lower.contains("android-tv") || lower.contains("androidtv")
                    || lower.contains("-tv") || lower.contains("_tv") || lower.contains("leanback")) {
                score += 25;
            }
            if (lower.contains("release") || lower.contains("stable")) score += 15;
            if (lower.contains("debug") || lower.contains("unsigned")) score -= 200;
            if (lower.contains("beta") || lower.contains("alpha")
                    || lower.contains("nightly") || lower.contains("-rc")) {
                score -= 40;
            }
            if (lower.contains("wear") || lower.contains("watch")) score -= 250;

            if (score > bestScore) {
                bestScore = score;
                bestUrl = e.getKey();
            }
        }
        return bestScore > -200 ? bestUrl : null;
    }

    static boolean isInstalled(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return false;
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    static Intent launchIntent(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return null;
        PackageManager pm = ctx.getPackageManager();
        Intent leanback = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (leanback != null) return leanback;
        return pm.getLaunchIntentForPackage(pkg);
    }

    static boolean hasAmazonAppstore(Context c) {
        return isInstalled(c, AMAZON_PKG);
    }

    static Intent amazonSearchIntent(String query) {
        String q = query == null ? "" : query.trim();
        Uri uri = q.isEmpty()
                ? Uri.parse("amzn://apps/android")
                : Uri.parse("amzn://apps/android?s=" + Uri.encode(q));
        return new Intent(Intent.ACTION_VIEW, uri)
                .setPackage(AMAZON_PKG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static Intent amazonSearchIntent(Context c, String query) {
        Intent intent = amazonSearchIntent(query);
        if (c != null) {
            PackageManager pm = c.getPackageManager();
            if (intent.resolveActivity(pm) != null) return intent;
            Intent fallback = launchIntent(c, AMAZON_PKG);
            if (fallback != null) return fallback;
        }
        return intent;
    }

    static Intent amazonPackageIntent(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return null;
        return new Intent(Intent.ACTION_VIEW,
                Uri.parse("amzn://apps/android?p=" + Uri.encode(pkg.trim())))
                .setPackage(AMAZON_PKG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Downloads and decodes an icon URL bounded to <= 160x160; returns null on failure. */
    static Bitmap fetchIcon(String url) {
        if (url == null || url.isEmpty()) return null;
        byte[] data = fetchBytes(url, false, MAX_ICON_BYTES);
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            int sample = 1;
            while ((opts.outWidth / sample) > MAX_ICON_DIM * 2
                    || (opts.outHeight / sample) > MAX_ICON_DIM * 2) {
                sample <<= 1;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sample;
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length, decodeOpts);
            if (raw == null) return null;

            if (raw.getWidth() > MAX_ICON_DIM || raw.getHeight() > MAX_ICON_DIM) {
                float scale = Math.min((float) MAX_ICON_DIM / raw.getWidth(),
                        (float) MAX_ICON_DIM / raw.getHeight());
                int w = Math.max(1, Math.round(raw.getWidth() * scale));
                int h = Math.max(1, Math.round(raw.getHeight() * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(raw, w, h, true);
                if (scaled != raw) raw.recycle();
                return scaled;
            }
            return raw;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String fetchJson(String url, boolean githubHeaders) {
        return fetchText(url, githubHeaders);
    }

    private static String fetchText(String url, boolean githubHeaders) {
        byte[] bytes = fetchBytes(url, githubHeaders, MAX_JSON_BYTES);
        return bytes != null ? new String(bytes, StandardCharsets.UTF_8) : null;
    }

    private static byte[] fetchBytes(String startUrl, boolean githubHeaders, int maxBytes) {
        String current = startUrl;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection conn = null;
            InputStream in = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setConnectTimeout(TIMEOUT_CONNECT_MS);
                conn.setReadTimeout(TIMEOUT_READ_MS);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                if (githubHeaders) {
                    conn.setRequestProperty("Accept", "application/vnd.github+json");
                }
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) return null;
                    current = new URL(new URL(current), loc).toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) return null;

                long len = conn.getContentLengthLong();
                if (len > maxBytes) return null;

                in = conn.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream(
                        len > 0 ? (int) len : 8192);
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > maxBytes) return null;
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } catch (IOException ignored) {
                return null;
            } finally {
                closeQuietly(in);
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private static boolean isDirectApkPath(String path) {
        if (path == null || path.isEmpty()) return false;
        String lower = path.toLowerCase(Locale.US);
        return !lower.endsWith(".aab") && !lower.endsWith(".xapk") && !lower.endsWith(".apks");
    }

    private static String extractFdroidPkg(String url) {
        if (url == null || url.isEmpty()) return "";
        int idx = url.indexOf("/packages/");
        if (idx < 0) return "";
        String tail = url.substring(idx + "/packages/".length());
        while (tail.endsWith("/")) tail = tail.substring(0, tail.length() - 1);
        int slash = tail.indexOf('/');
        return slash >= 0 ? tail.substring(0, slash) : tail;
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L * 1024L) {
            return Math.max(1L, bytes / 1024L) + " KB";
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String formatStars(int stars) {
        if (stars >= 1000) {
            return String.format(Locale.US, "\u2605 %.1fk", stars / 1000.0);
        }
        return "\u2605 " + stars;
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception ignored) {
            return s;
        }
    }

    private static String nonNull(String s) {
        return s != null ? s : "";
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try { in.close(); } catch (IOException ignored) {}
        }
    }
}
