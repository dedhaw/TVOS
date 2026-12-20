package com.halo.tvhome;

import java.util.Arrays;

/**
 * Finds where the sky ends behind the big clock, so the land in front of it can be drawn over the
 * digits (iOS-style depth). Pure Java on packed ARGB arrays — no Android types — so the exact same
 * code can be exercised on a desktop JVM against real wallpapers.
 *
 * How it works, on a 1/4-size copy of the screen:
 *  - Every pixel gets a "skyness": close to the sky colour seen at the top of the frame (which
 *    adapts slowly down each column, so gradients and sunsets stay sky), or a smooth pale patch
 *    (a cloud). Textured or differently coloured pixels are land.
 *  - One connected horizon is traced across the whole width (a seam, by dynamic programming): in
 *    each column it splits sky above from land below, it prefers real edges, and it pays for every
 *    step up or down. So there are no holes where a single column was misread, and steep ridges
 *    and cliffs still follow the picture.
 *  - Depth is skipped when the split is not convincing (no clear sky over land behind the clock),
 *    or when there is nothing in front of the digits.
 *
 * The top of the digits always stays readable: {@link #ramp} fades anything in front of the clock
 * out towards the top of the glyphs instead of cutting it flat.
 */
final class DepthMask {
    private DepthMask() {}

    /** Colour distance (|dr|+|dg|+|db|) beyond which a pixel breaks from the sky. */
    static final int BREAK = 48;
    /** Share of the glyph height, from the top, that nothing may cover. */
    static final float CLEAR = 0.30f;
    /** Share of the glyph height by which anything in front is fully opaque again. */
    static final float OPAQUE = 0.50f;

    /** Diagnostics for the desktop harness: the raw per-column horizon and why depth was off. */
    static volatile int[] lastCoarse;
    static volatile String lastReason = "";

    /**
     * Opacity allowed for something in front of the clock at screen row {@code y}: 0 over the top
     * {@link #CLEAR} of the glyphs, easing to 1 by {@link #OPAQUE}.
     */
    static float ramp(int y, int glyphTop, int glyphBottom) {
        float gh = glyphBottom - glyphTop;
        float t = (y - (glyphTop + gh * CLEAR)) / (gh * (OPAQUE - CLEAR));
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        return t * t * (3f - 2f * t);
    }

    /**
     * @param half    the screen image at 1/{@code hscale} size (about half), packed ARGB
     * @param hscale  screen px per half px
     * @param band    full-res screen rows [bandTop, bandTop + bh), packed ARGB
     * @return per band column, the first band row that is in front of the clock (bh = none),
     *         or null when depth should be off for this picture
     */
    static int[] line(int[] half, int hw, int hh, int hscale,
                      int[] band, int bw, int bh, int bandTop, int glyphTop, int glyphBottom,
                      int clockLeft, int clockRight) {
        lastReason = "";
        lastCoarse = null;
        // Work on a quarter-size grid; texture is measured on the finer half-size image, where
        // trees and rock are still busy but sky and clouds are smooth.
        int sw = hw / 2, sh = hh / 2, scale = hscale * 2;
        if (sw < 8 || sh < 8) return null;
        int[] small = new int[sw * sh];
        float[] fine = new float[sw * sh];
        fineTexture(half, hw, hh, small, fine, sw, sh);
        // Sky is smooth: a busy top of frame (forest from the air, a city, a painting's
        // brushwork, a nebula) has no sky to put the clock in front of.
        int topRows = Math.max(2, sh / 10);
        float topTex = 0;
        for (int y = 0; y < topRows; y++) for (int x = 0; x < sw; x++) topTex += fine[y * sw + x];
        topTex /= topRows * sw;
        if (topTex > SMOOTH + 0.5f) {
            lastReason = String.format(java.util.Locale.US, "textured top (%.1f): no sky", topTex);
            return null;
        }

        float[] sky = skyness(small, fine, sw, sh);
        if (sky == null) return null;

        // 1. The horizon: for column x and split row y (sh = all sky), the score is
        //    sum(sky - 1/2) over the rows above minus the same over the rows below, plus a bonus
        //    for a real edge at y. A seam through all columns maximises the total, paying for
        //    every row it steps (and a fixed price for a long jump, e.g. at a cliff or a tree).
        int states = sh + 1;
        float[] prev = new float[states], cur = new float[states];
        int[][] from = new int[sw][states];
        final int reach = 6;              // rows a step may move cheaply (24px on screen)
        final float step = 0.35f, jump = 9f, edgeW = 4f;
        float[] pre = new float[states];
        for (int x = 0; x < sw; x++) {
            columnScore(small, sky, sw, sh, x, edgeW, pre);
            if (x == 0) {
                System.arraycopy(pre, 0, cur, 0, states);
            } else {
                int bestAny = 0;
                for (int y = 1; y < states; y++) if (prev[y] > prev[bestAny]) bestAny = y;
                for (int y = 0; y < states; y++) {
                    float best = prev[bestAny] - jump;
                    int arg = bestAny;
                    int lo = Math.max(0, y - reach), hi = Math.min(states - 1, y + reach);
                    for (int k = lo; k <= hi; k++) {
                        float v = prev[k] - step * Math.abs(k - y);
                        if (v > best) { best = v; arg = k; }
                    }
                    cur[y] = best + pre[y];
                    from[x][y] = arg;
                }
            }
            float[] t = prev; prev = cur; cur = t;
        }
        int[] coarse = new int[sw];
        int end = 0;
        for (int y = 1; y < states; y++) if (prev[y] > prev[end]) end = y;
        for (int x = sw - 1; x >= 0; x--) {
            coarse[x] = end;
            if (x > 0) end = from[x][end];
        }
        lastCoarse = coarse;

        // 2. Is it convincing behind the clock? Sky above the line must be sky, the land below
        //    it must not be: judged in a window either side of the line, per clock column.
        int gh = glyphBottom - glyphTop;
        int cl = clamp(clockLeft / scale, 0, sw - 1), cr = clamp(clockRight / scale, cl, sw - 1);
        int cols = cr - cl + 1;
        int win = Math.max(4, 40 / scale);
        int inFront = 0, judged = 0;
        float contrast = 0f;
        for (int x = cl; x <= cr; x++) {
            int h = coarse[x];
            if (h >= sh) continue;
            if (h * scale < glyphBottom - gh * 0.08f) inFront++;
            if (h * scale > glyphBottom + gh * 0.5f) continue; // far below: irrelevant here
            float a = 0, b = 0;
            int na = 0, nb = 0;
            for (int y = Math.max(0, h - win); y < h; y++, na++) a += sky[y * sw + x];
            for (int y = h; y < Math.min(sh, h + win); y++, nb++) b += sky[y * sw + x];
            if (na == 0 || nb == 0) continue;
            contrast += a / na - b / nb;
            judged++;
        }
        float conf = judged > 0 ? contrast / judged : 0f;
        lastReason = String.format(java.util.Locale.US, "inFront=%d of %d, contrast=%.2f",
                inFront, cols, conf);
        if (inFront < cols * 0.06f) return null;   // nothing (or a sliver) in front
        if (conf < 0.62f) {                        // no clean sky over land here
            lastReason += " (weak)";
            return null;
        }
        // The sky must show behind the top of the digits across most of the clock: when the land
        // stands taller than that, the clock would look buried, not tucked behind a ridge.
        int[] hs = new int[cols];
        for (int x = cl; x <= cr; x++) hs[x - cl] = coarse[x] * scale;
        Arrays.sort(hs);
        if (hs[cols / 2] < glyphTop + gh * 0.35f) {
            lastReason += " (land over the clock)";
            return null;
        }

        // 3. Full resolution: move each column to the strongest edge near the seam, then smooth.
        int[] line = new int[bw];
        int search = scale + scale / 2;
        for (int x = 0; x < bw; x++) {
            int c = coarse[clamp(x / scale, 0, sw - 1)];
            if (c >= sh) {
                line[x] = bh;
                continue;
            }
            int est = c * scale - bandTop;
            if (est >= bh) {
                line[x] = bh;
                continue;
            }
            int best = est, bestE = -1;
            for (int y = Math.max(1, est - search); y <= Math.min(bh - 2, est + search); y++) {
                if (y < 1) continue;
                int e = lumaDiff(band[(y - 1) * bw + x], band[(y + 1) * bw + x]);
                if (e > bestE) { bestE = e; best = y; }
            }
            line[x] = clamp(best, 0, bh);
        }
        return median(line, 3);
    }

    /** Most of the glyph box that may end up behind something before depth is dropped. */
    static final float MAX_COVER = 0.56f;

    /**
     * Opacity (0..255) per band pixel of what stands in front of the clock: land below
     * {@code line} (2px feathered) and/or the precomputed subject mask, whichever is more opaque,
     * faded out towards the top of the digits by {@link #ramp}. Null when there is nothing in
     * front, or when so much would be hidden that the time is hard to read.
     *
     * @param line    from {@link #line}, or null
     * @param subject per band pixel 0..255 (unsigned bytes), or null
     */
    static byte[] compose(int[] line, byte[] subject, int bw, int bh, int bandTop,
                          int glyphTop, int glyphBottom, int clockLeft, int clockRight) {
        if (line == null && subject == null) return null;
        byte[] a = new byte[bw * bh];
        long covered = 0, area = 0;
        int l0 = Math.max(0, clockLeft), r0 = Math.min(bw - 1, clockRight);
        boolean any = false;
        for (int y = 0; y < bh; y++) {
            int sy = y + bandTop;
            float fade = ramp(sy, glyphTop, glyphBottom);
            boolean inGlyphs = sy >= glyphTop && sy < glyphBottom;
            for (int x = 0; x < bw; x++) {
                int i = y * bw + x;
                float v = 0f;
                if (line != null) v = Math.max(0f, Math.min(1f, (y - line[x] + 1) / 2f));
                if (subject != null) v = Math.max(v, (subject[i] & 0xFF) / 255f);
                v *= fade;
                int b = Math.round(v * 255);
                a[i] = (byte) b;
                if (b > 0) any = true;
                if (inGlyphs && x >= l0 && x <= r0) {
                    area++;
                    if (b > 127) covered++;
                }
            }
        }
        if (!any) return null;
        // Buried: whatever is in front reaches up into the top of the digits across most of the
        // clock (a portrait, a statue filling the frame) — the time would be hard to read.
        int probe = Math.round(glyphTop + (glyphBottom - glyphTop) * 0.40f) - bandTop;
        if (probe >= 0 && probe < bh && r0 >= l0) {
            int reach = 0;
            for (int x = l0; x <= r0; x++) {
                int i = probe * bw + x;
                float v = 0f;
                if (line != null && probe >= line[x]) v = 1f;
                if (subject != null) v = Math.max(v, (subject[i] & 0xFF) / 255f);
                if (v > 0.5f) reach++;
            }
            if (reach > (r0 - l0 + 1) * 0.5f) {
                lastReason += " (buries the clock)";
                return null;
            }
        }
        float cover = area > 0 ? covered / (float) area : 0f;
        lastReason += String.format(java.util.Locale.US, ", cover=%.2f", cover);
        if (cover > MAX_COVER) {
            lastReason += " (hides too much)";
            return null;
        }
        if (cover < 0.01f) {
            lastReason += " (nothing in front)";
            return null;
        }
        return a;
    }

    /** Fine texture (mean |Laplacian| of luma at half size) at or below which a surface is sky. */
    static final float SMOOTH = 2f;
    /** Fine texture at or above which a surface is land. */
    static final float BUSY = 6f;

    /**
     * Per pixel 0..1: how much it looks like sky. Mostly texture — sky and clouds are smooth,
     * rock and trees are busy — so a misread errs towards "sky" and puts less in front of the
     * clock, never a cloud. The sky's own colour (seen at the top of the frame) nudges it up.
     * Null when no sky is visible at the top of the frame.
     */
    private static float[] skyness(int[] small, float[] fine, int sw, int sh) {
        // Sky colour per column, from the top down, following the sky's slow gradient and
        // freezing at the first thing unlike it.
        float[] s = new float[sw * sh];
        int open = 0;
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
            if (fine[x] <= SMOOTH * 2) open++;
            for (int y = 0; y < sh; y++) {
                int i = y * sw + x;
                int p = small[i];
                float t = fine[i];
                float v = t <= SMOOTH ? 1f : t >= BUSY ? 0f : (BUSY - t) / (BUSY - SMOOTH);
                if (dist(p, r, g, b) <= BREAK) {
                    v = Math.max(v, 0.7f);
                    r += (((p >> 16) & 255) - r) * 0.25f;
                    g += (((p >> 8) & 255) - g) * 0.25f;
                    b += ((p & 255) - b) * 0.25f;
                }
                s[i] = v;
            }
        }
        if (open < sw / 4) {
            lastReason = "no sky at the top";
            return null;
        }
        return s;
    }

    /**
     * Averages {@code half} 2x2 into {@code small} and measures its fine texture per small pixel
     * (mean |Laplacian| over the 2x2 block, then a 3x3 box blur).
     */
    private static void fineTexture(int[] half, int hw, int hh, int[] small, float[] fine,
                                    int sw, int sh) {
        int[] l = new int[hw * hh];
        for (int i = 0; i < l.length; i++) l[i] = luma(half[i]);
        float[] raw = new float[sw * sh];
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                int r = 0, g = 0, b = 0;
                float t = 0;
                for (int dy = 0; dy < 2; dy++) {
                    for (int dx = 0; dx < 2; dx++) {
                        int hx = x * 2 + dx, hy = y * 2 + dy;
                        int p = half[hy * hw + hx];
                        r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255;
                        int c = l[hy * hw + hx];
                        t += Math.abs(4 * c - l[hy * hw + clamp(hx - 1, 0, hw - 1)]
                                - l[hy * hw + clamp(hx + 1, 0, hw - 1)]
                                - l[clamp(hy - 1, 0, hh - 1) * hw + hx]
                                - l[clamp(hy + 1, 0, hh - 1) * hw + hx]) / 4f;
                    }
                }
                small[y * sw + x] = 0xFF000000 | ((r / 4) << 16) | ((g / 4) << 8) | (b / 4);
                raw[y * sw + x] = t / 4f;
            }
        }
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                float t = 0;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++)
                        t += raw[clamp(y + dy, 0, sh - 1) * sw + clamp(x + dx, 0, sw - 1)];
                fine[y * sw + x] = t / 9f;
            }
        }
    }

    /** Score of splitting column x at each row (sh = no land), into {@code out}. */
    private static void columnScore(int[] small, float[] sky, int sw, int sh, int x, float edgeW,
                                    float[] out) {
        // above(y) = sum over rows < y of (sky - 1/2); below(y) = same over rows >= y.
        float total = 0;
        for (int y = 0; y < sh; y++) total += sky[y * sw + x] - 0.5f;
        float above = 0;
        for (int y = 0; y <= sh; y++) {
            float edge = 0;
            if (y >= 1 && y < sh) {
                int a = small[(y - 1) * sw + x], b = small[y * sw + x];
                edge = Math.min(1f, dist2(a, b) / 120f);
            }
            out[y] = above - (total - above) + edgeW * edge;
            if (y < sh) above += sky[y * sw + x] - 0.5f;
        }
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
