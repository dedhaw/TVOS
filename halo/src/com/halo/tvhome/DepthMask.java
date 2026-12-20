package com.halo.tvhome;

import java.util.Arrays;

/**
 * Finds where the sky ends behind the big clock, so the land in front of it can be drawn over the
 * digits (iOS-style depth). Pure Java on packed ARGB arrays — no Android types — so the exact same
 * code can be exercised on a desktop JVM against real wallpapers.
 *
 * Heuristic, tuned for landscape photos and painted scenery:
 *  - Sky is whatever matches the colour seen higher up in the same column; that reference adapts
 *    slowly, so gradients and sunsets stay sky.
 *  - The horizon in a column is found climbing *up* from the bottom of the picture through the
 *    land until a real stretch of sky: clouds floating higher up are never reached.
 *  - Depth is skipped entirely when there is nothing in front of the clock, or when there is no
 *    sky behind it (forests, cities, portraits) — the clock must stay readable.
 */
final class DepthMask {
    private DepthMask() {}

    /** Colour distance (|dr|+|dg|+|db|) beyond which a pixel breaks from the sky. */
    static final int BREAK = 48;
    /** Mean local luma change at which a surface counts as textured (rock, trees), not cloud. */
    static final int TEXTURED = 5;

    /** Diagnostics for the desktop harness: the raw per-column horizon and why depth was off. */
    static volatile int[] lastCoarse;
    static volatile String lastReason;

    /**
     * @param small   the screen image at 1/{@code scale} size, packed ARGB
     * @param scale   screen px per small px
     * @param band    full-res screen rows [bandTop, bandTop + bh), packed ARGB
     * @return per band column, the first band row that is in front of the clock (bh = none),
     *         or null when depth should be off for this picture
     */
    static int[] line(int[] small, int sw, int sh, int scale,
                      int[] band, int bw, int bh, int bandTop, int glyphTop, int glyphBottom,
                      int clockLeft, int clockRight) {
        lastReason = "";
        int[] coarse = new int[sw];
        int[] tex = texture(small, sw, sh);
        // Sky is smooth: a textured top of frame (forest from the air, a city) has no sky to put
        // the clock in front of.
        int topRows = Math.max(2, sh / 10);
        long topTex = 0;
        for (int y = 0; y < topRows; y++) for (int x = 0; x < sw; x++) topTex += tex[y * sw + x];
        if (topTex > (long) topRows * sw * TEXTURED) {
            lastReason = "textured top: no sky";
            return null;
        }
        int skyRun = Math.max(3, 12 / scale);     // rows of sky that end the climb
        int landRun = Math.max(3, 24 / scale);    // land needed before sky can end it
        int smoothStop = Math.max(3, 16 / scale); // smooth rows atop land that mean "cloud"
        // 1. Sky colour per row, from every column where sky is plainly visible: walking down
        //    from the top, a column stays sky while it matches its own (slowly adapting) sky
        //    colour. Rows a cloud hides in one column are still seen in others, so the haze
        //    under a cloud gets the right reference.
        float[] sr = new float[sh], sg = new float[sh], sb = new float[sh];
        int[] cnt = new int[sh];
        for (int x = 0; x < sw; x++) {
            float r = 0, g = 0, b = 0;
            int n = 0;
            for (int y = 0; y < Math.min(3, sh); y++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int p = small[y * sw + clamp(x + dx, 0, sw - 1)];
                    r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255;
                    n++;
                }
            }
            r /= n; g /= n; b /= n;
            for (int y = 0; y < sh; y++) {
                int p = small[y * sw + x];
                if (dist(p, r, g, b) > BREAK) break;
                sr[y] += (p >> 16) & 255; sg[y] += (p >> 8) & 255; sb[y] += p & 255;
                cnt[y]++;
                r += (((p >> 16) & 255) - r) * 0.25f;
                g += (((p >> 8) & 255) - g) * 0.25f;
                b += ((p & 255) - b) * 0.25f;
            }
        }
        int minCols = Math.max(2, sw / 25);
        int last = -1;
        for (int y = 0; y < sh; y++) {
            if (cnt[y] >= minCols) {
                sr[y] /= cnt[y]; sg[y] /= cnt[y]; sb[y] /= cnt[y];
                last = y;
            } else if (last >= 0) {        // below the visible sky: carry the last estimate
                sr[y] = sr[last]; sg[y] = sg[last]; sb[y] = sb[last];
            } else {
                lastReason = "no sky at the top";
                return null;
            }
        }

        float[] rr = new float[sh], rg = new float[sh], rb = new float[sh];
        for (int x = 0; x < sw; x++) {
            // This column's own sky colour per row: follows its smooth gradient, freezes at the
            // first thing unlike it.
            float r = 0, g = 0, b = 0;
            int n = 0;
            for (int y = 0; y < Math.min(3, sh); y++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int p = small[y * sw + clamp(x + dx, 0, sw - 1)];
                    r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255;
                    n++;
                }
            }
            r /= n; g /= n; b /= n;
            for (int y = 0; y < sh; y++) {
                rr[y] = r; rg[y] = g; rb[y] = b;
                int p = small[y * sw + x];
                if (dist(p, r, g, b) <= BREAK) {
                    r += (((p >> 16) & 255) - r) * 0.25f;
                    g += (((p >> 8) & 255) - g) * 0.25f;
                    b += ((p & 255) - b) * 0.25f;
                }
            }
            // 2. Bottom-up: climb through the land until a real stretch of sky. Clouds floating
            //    in the sky above are never reached, so they never count as land.
            //    Land is textured (rock, trees); a long smooth stretch on top of it is a cloud
            //    resting on the ridge, so the climb stops at the last textured row.
            int horizon = sh, top = sh, land = 0, sky = 0, smooth = 0, rough = sh;
            boolean found = false;
            for (int y = sh - 1; y >= 0; y--) {
                int p = small[y * sw + x];
                if (dist(p, sr[y], sg[y], sb[y]) > BREAK && dist(p, rr[y], rg[y], rb[y]) > BREAK) {
                    land++;
                    sky = 0;
                    top = y;
                    int t = (tex[y * sw + clamp(x - 1, 0, sw - 1)] + tex[y * sw + x]
                            + tex[y * sw + clamp(x + 1, 0, sw - 1)]) / 3;
                    if (t >= TEXTURED) {
                        smooth = 0;
                        rough = y;
                    } else if (rough < sh && land >= landRun && ++smooth >= smoothStop) {
                        horizon = rough;
                        found = true;
                        break;
                    }
                } else if (land >= landRun && ++sky >= skyRun) {
                    horizon = top;
                    found = true;
                    break;
                }
            }
            if (!found && land >= landRun) horizon = top; // land all the way up: no sky here
            // Real land has a crisp top edge and texture just below it; a cloud resting on the
            // land has a soft top and is smooth. Columns that fail put nothing in front.
            if (found && !crispLand(small, tex, sw, sh, x, horizon)) horizon = sh;
            coarse[x] = horizon;
        }
        coarse = median(coarse, 4);
        lastCoarse = coarse;

        // Is depth worth it for this picture? Judge only the columns under the digits, and only
        // accept one clean ridge: a wrong cut looks broken, a missing one just looks normal.
        int gh = glyphBottom - glyphTop;
        int minLine = glyphTop + Math.round(gh * 0.34f) - bandTop;
        int cl = clamp(clockLeft / scale, 0, sw - 1), cr = clamp(clockRight / scale, cl, sw - 1);
        int cols = cr - cl + 1;
        // Drop slivers: land in front must come in runs at least ~3% of the clock wide.
        int minRun = Math.max(3, cols / 30);
        for (int x = cl; x <= cr; ) {
            if (coarse[x] * scale >= glyphBottom) { x++; continue; }
            int e = x;
            while (e <= cr && coarse[e] * scale < glyphBottom) e++;
            if (e - x < minRun) for (int k = x; k < e; k++) coarse[k] = sh;
            x = e;
        }
        int inFront = 0, tooTall = 0, jumps = 0;
        for (int x = cl; x <= cr; x++) {
            int hy = coarse[x] * scale;
            if (hy < glyphBottom - gh * 0.08f) inFront++;
            if (hy < glyphTop + gh * 0.30f) tooTall++;
            if (x > cl && hy < glyphBottom && coarse[x - 1] * scale < glyphBottom
                    && Math.abs(coarse[x] - coarse[x - 1]) > 2) jumps++;
        }
        lastReason = "inFront=" + inFront + " tooTall=" + tooTall + " jumps=" + jumps + " of " + cols;
        if (inFront < cols * 0.06f) return null;          // nothing (or a sliver) in front
        if (tooTall > cols * 0.18f) return null;          // land covers the digits: no sky
        if (jumps > Math.max(2, inFront * 0.12f)) return null; // ragged: clouds, not a ridge

        // Refine each full-res column to the strongest edge near the coarse line, and always keep
        // the top third of the digits clear.
        int[] line = new int[bw];
        int search = scale * 2;
        for (int x = 0; x < bw; x++) {
            int est = coarse[clamp(x / scale, 0, sw - 1)] * scale - bandTop;
            if (est >= bh) {
                line[x] = bh;
                continue;
            }
            int best = est, bestE = -1;
            for (int y = Math.max(1, est - search); y <= Math.min(bh - 2, est + search); y++) {
                int e = lumaDiff(band[(y - 1) * bw + x], band[(y + 1) * bw + x]);
                if (e > bestE) { bestE = e; best = y; }
            }
            line[x] = Math.max(minLine, Math.max(0, best));
        }
        return median(line, 3);
    }

    /** Sharp step at {@code h} and textured rows beneath it. */
    private static boolean crispLand(int[] s, int[] tex, int sw, int sh, int x, int h) {
        if (h < 2 || h >= sh - 1) return false;
        int above = s[(h - 2) * sw + x];
        int edge = 0;
        for (int y = h; y < Math.min(sh, h + 2); y++) edge = Math.max(edge, (int) dist2(s[y * sw + x], above));
        if (edge < BREAK) return false;
        int sum = 0, n = 0;
        for (int y = h + 1; y < Math.min(sh, h + 6); y++, n++) {
            for (int dx = -1; dx <= 1; dx++) sum += tex[y * sw + clamp(x + dx, 0, sw - 1)];
        }
        return n > 0 && sum >= n * 3 * TEXTURED;
    }

    /** Mean |Δluma| to the 4 neighbours, per pixel. */
    private static int[] texture(int[] s, int w, int h) {
        int[] l = new int[w * h];
        for (int i = 0; i < l.length; i++) l[i] = luma(s[i]);
        int[] t = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = l[y * w + x];
                t[y * w + x] = (Math.abs(c - l[y * w + clamp(x - 1, 0, w - 1)])
                        + Math.abs(c - l[y * w + clamp(x + 1, 0, w - 1)])
                        + Math.abs(c - l[clamp(y - 1, 0, h - 1) * w + x])
                        + Math.abs(c - l[clamp(y + 1, 0, h - 1) * w + x])) / 4;
            }
        }
        return t;
    }

    static int luma(int p) {
        return (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
    }

    private static int lumaDiff(int a, int b) {
        return Math.abs(luma(a) - luma(b));
    }

    private static float dist2(int p, int q) {
        return dist(p, (q >> 16) & 255, (q >> 8) & 255, q & 255);
    }

    private static float dist(int p, float r, float g, float b) {
        return Math.abs(((p >> 16) & 255) - r) + Math.abs(((p >> 8) & 255) - g) + Math.abs((p & 255) - b);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    static int[] median(int[] v, int radius) {
        int n = v.length;
        int[] out = new int[n];
        int[] win = new int[radius * 2 + 1];
        for (int i = 0; i < n; i++) {
            int k = 0;
            for (int d = -radius; d <= radius; d++) win[k++] = v[clamp(i + d, 0, n - 1)];
            Arrays.sort(win);
            out[i] = win[radius];
        }
        return out;
    }
}
