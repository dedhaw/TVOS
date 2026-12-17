package com.halo.tvhome;

import android.graphics.Path;

/**
 * Generates Apple macOS continuous-curvature rounded rectangles (~60% corner smoothing,
 * G2-smooth cubic Bézier corners) that remain strictly convex for {@code Outline.setConvexPath()}.
 */
final class Squircle {
    private static final float K = 1.528665f;
    private static final float A1 = 1.088493f;
    private static final float A2 = 0.868407f;
    private static final float A3 = 0.631494f;
    private static final float B3 = 0.074911f;
    private static final float A4 = 0.372824f;
    private static final float B4 = 0.169060f;

    static Path build(float l, float t, float r, float b, float radius) {
        Path p = new Path();
        set(p, l, t, r, b, radius);
        return p;
    }

    static void set(Path out, float l, float t, float r, float b, float radius) {
        out.rewind();
        float w = r - l, h = b - t;
        if (w <= 0f || h <= 0f) return;
        if (radius <= 0.01f) {
            out.addRect(l, t, r, b, Path.Direction.CW);
            return;
        }
        float halfMin = Math.min(w, h) * 0.5f;
        float effR = Math.min(radius, halfMin / K);
        float lead = effR * K;
        boolean hasHoriz = (w - 2f * lead) > 0.001f;
        boolean hasVert = (h - 2f * lead) > 0.001f;

        out.moveTo(l + lead, t);
        if (hasHoriz) out.lineTo(r - lead, t);

        // Top-right corner
        out.cubicTo(r - A1 * effR, t,
                r - A2 * effR, t,
                r - A3 * effR, t + B3 * effR);
        out.cubicTo(r - A4 * effR, t + B4 * effR,
                r - B4 * effR, t + A4 * effR,
                r - B3 * effR, t + A3 * effR);
        out.cubicTo(r, t + A2 * effR,
                r, t + A1 * effR,
                r, t + lead);
        if (hasVert) out.lineTo(r, b - lead);

        // Bottom-right corner
        out.cubicTo(r, b - A1 * effR,
                r, b - A2 * effR,
                r - B3 * effR, b - A3 * effR);
        out.cubicTo(r - B4 * effR, b - A4 * effR,
                r - A4 * effR, b - B4 * effR,
                r - A3 * effR, b - B3 * effR);
        out.cubicTo(r - A2 * effR, b,
                r - A1 * effR, b,
                r - lead, b);
        if (hasHoriz) out.lineTo(l + lead, b);

        // Bottom-left corner
        out.cubicTo(l + A1 * effR, b,
                l + A2 * effR, b,
                l + A3 * effR, b - B3 * effR);
        out.cubicTo(l + A4 * effR, b - B4 * effR,
                l + B4 * effR, b - A4 * effR,
                l + B3 * effR, b - A3 * effR);
        out.cubicTo(l, b - A2 * effR,
                l, b - A1 * effR,
                l, b - lead);
        if (hasVert) out.lineTo(l, t + lead);

        // Top-left corner
        out.cubicTo(l, t + A1 * effR,
                l, t + A2 * effR,
                l + B3 * effR, t + A3 * effR);
        out.cubicTo(l + B4 * effR, t + A4 * effR,
                l + A4 * effR, t + B4 * effR,
                l + A3 * effR, t + B3 * effR);
        out.cubicTo(l + A2 * effR, t,
                l + A1 * effR, t,
                l + lead, t);

        out.close();
    }

    private Squircle() {}
}
