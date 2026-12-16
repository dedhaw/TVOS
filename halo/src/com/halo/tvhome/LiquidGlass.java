package com.halo.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Physically-inspired Liquid Glass refraction, chromatic dispersion, and Fresnel shading engine.
 * Combines a convex squircle surface profile with Snell's Law RGB dispersion, two-layer
 * clarity-blended sampling (frosted core + crisp refracted bezel), Schlick Fresnel highlights,
 * opposing refractive caustics, and an inner contrast groove.
 */
final class LiquidGlass {
    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LiquidGlass");
        t.setDaemon(true);
        return t;
    });

    private static final int LUT_SIZE = 256;
    private static final float[] DISP_R = new float[LUT_SIZE];
    private static final float[] DISP_G = new float[LUT_SIZE];
    private static final float[] DISP_B = new float[LUT_SIZE];
    private static final float[] SIN_A = new float[LUT_SIZE];
    private static final float[] COS_A = new float[LUT_SIZE];
    private static final float[] FRESNEL = new float[LUT_SIZE];

    // Normalized top-left key light L1 = normalize(-0.55, -0.78, 0.30)
    private static final float L1X = -0.54975f;
    private static final float L1Y = -0.77965f;
    private static final float L1Z = 0.29987f;

    // Normalized bottom-right opposing caustic light L2 = normalize(0.55, 0.78, 0.22)
    private static final float L2X = 0.56155f;
    private static final float L2Y = 0.79637f;
    private static final float L2Z = 0.22462f;

    static {
        final double iorR = 1.44;
        final double iorG = 1.52;
        final double iorB = 1.62;
        for (int i = 0; i < LUT_SIZE; i++) {
            double u = i / (double) (LUT_SIZE - 1);
            double slope;
            if (u >= 1.0) {
                slope = 0.0;
            } else {
                double uEff = Math.max(0.018, u);
                double oneMinusU = 1.0 - uEff;
                double oneMinusU4 = oneMinusU * oneMinusU * oneMinusU * oneMinusU;
                double denom = Math.pow(Math.max(1e-6, 1.0 - oneMinusU4), 0.75);
                slope = (oneMinusU * oneMinusU * oneMinusU) / denom;
                if (slope > 3.2) slope = 3.2;
            }

            double alpha = Math.atan(slope);
            double sinA = Math.sin(alpha);
            double cosA = Math.cos(alpha);
            SIN_A[i] = (float) sinA;
            COS_A[i] = (float) cosA;

            DISP_R[i] = (float) snellDeflect(alpha, sinA, iorR);
            DISP_G[i] = (float) snellDeflect(alpha, sinA, iorG);
            DISP_B[i] = (float) snellDeflect(alpha, sinA, iorB);

            double oneMinusCos = 1.0 - cosA;
            double p5 = oneMinusCos * oneMinusCos * oneMinusCos * oneMinusCos * oneMinusCos;
            FRESNEL[i] = (float) (0.04 + 0.96 * p5);
        }
    }

    private static double snellDeflect(double alpha, double sinA, double ior) {
        double sinT = sinA / ior;
        if (sinT < 0.0) sinT = 0.0;
        else if (sinT > 0.999) sinT = 0.999;
        double thetaT = Math.asin(sinT);
        return Math.tan(alpha - thetaT);
    }

    /**
     * Bakes a Liquid Glass surface bitmap for the screen region {@code (left, top, width, height)}.
     *
     * @param sharpScreen   full-resolution sharp backdrop (may be null if frostedScreen is provided)
     * @param frostedScreen blurred/vibrant backdrop (may be null to fall back to sharpScreen)
     * @param clearPill     true for crisp crystal top-bar pills, false for frosted dock/panels
     * @param dispersion    true to enable RGB chromatic dispersion and cool/warm prism highlights
     */
    static Bitmap bakeSurface(Bitmap sharpScreen, Bitmap frostedScreen,
                              int left, int top, int width, int height,
                              float radiusPx, int clarity, boolean clearPill, boolean dispersion) {
        if (width <= 0 || height <= 0) return null;
        if (sharpScreen != null && sharpScreen.isRecycled()) sharpScreen = null;
        if (frostedScreen != null && frostedScreen.isRecycled()) frostedScreen = null;
        if (frostedScreen == null) frostedScreen = sharpScreen;
        if (sharpScreen == null) sharpScreen = frostedScreen;
        if (sharpScreen == null) return null;

        int refW = sharpScreen.getWidth();
        int refH = sharpScreen.getHeight();
        return bakeInternal(sharpScreen, frostedScreen, refW, refH,
                left, top, width, height, radiusPx, clarity, clearPill, dispersion);
    }

    /**
     * Bakes a Liquid Glass surface from a scaled screen snapshot (whose dimensions represent
     * {@code screenW x screenH}) for the widget bounds {@code (left, top, width, height)}.
     */
    static Bitmap bakeFromSnapshot(Bitmap snapshot, int screenW, int screenH,
                                   int left, int top, int width, int height,
                                   float radiusPx, int clarity, boolean clearPill, boolean dispersion) {
        if (snapshot == null || snapshot.isRecycled()
                || screenW <= 0 || screenH <= 0 || width <= 0 || height <= 0) {
            return null;
        }
        return bakeInternal(snapshot, snapshot, screenW, screenH,
                left, top, width, height, radiusPx, clarity, clearPill, dispersion);
    }

    private static Bitmap bakeInternal(Bitmap sharp, Bitmap frost, int refW, int refH,
                                       int left, int top, int width, int height,
                                       float radiusPx, int clarity, boolean clearPill, boolean dispersion) {
        if (refW <= 0 || refH <= 0) return null;

        int outW = Math.max(4, width / 2);
        int outH = Math.max(4, height / 2);
        int maxDim = Math.max(outW, outH);
        if (maxDim > 480) {
            float down = 480f / maxDim;
            outW = Math.max(4, Math.round(outW * down));
            outH = Math.max(4, Math.round(outH * down));
        }

        float outScaleX = outW / (float) width;
        float outScaleY = outH / (float) height;
        float scale = Math.min(outScaleX, outScaleY);

        int padRef = Math.max(1, Ui.dp(28));
        int refCropL = clampInt(left - padRef, 0, refW);
        int refCropT = clampInt(top - padRef, 0, refH);
        int refCropR = clampInt(left + width + padRef, 0, refW);
        int refCropB = clampInt(top + height + padRef, 0, refH);
        if (refCropR <= refCropL || refCropB <= refCropT) return null;

        CropBuffer sharpCrop = extractCrop(sharp, refW, refH, refCropL, refCropT, refCropR, refCropB, outW, outH);
        if (sharpCrop == null) return null;
        CropBuffer frostCrop = (frost == sharp)
                ? sharpCrop
                : extractCrop(frost, refW, refH, refCropL, refCropT, refCropR, refCropB, outW, outH);
        if (frostCrop == null) frostCrop = sharpCrop;

        int step = Math.max(1, Math.min(5, clarity));
        float clarityFactor = 0.60f + 0.40f * (step / 5f);
        float mag = (clearPill ? 0.028f : 0.018f) * clarityFactor;

        float hw = outW * 0.5f;
        float hh = outH * 0.5f;
        float cxCenter = (outW - 1) * 0.5f;
        float cyCenter = (outH - 1) * 0.5f;
        float rad = Math.min(Math.min(hw, hh), Math.max(0f, radiusPx * scale));
        float band = Math.max(2f, Math.min(Math.min(outW, outH) * 0.42f,
                Math.max(rad * 0.85f, Ui.dp(clearPill ? 14f : 26f) * scale)));
        float strength = band * (clearPill ? 0.95f : 0.85f) * clarityFactor;
        float baseSharpWeight = clearPill ? 0.85f : 0f;
        float rimSharpGain = clearPill ? 0.15f : 0.92f;
        float grooveStrength = clearPill ? 0.10f : 0.13f;

        boolean singleLayer = (sharpCrop == frostCrop);
        int[] sharpPx = sharpCrop.pixels;
        int sharpW = sharpCrop.w, sharpH = sharpCrop.h;
        float sCropL = sharpCrop.cropRefL, sCropT = sharpCrop.cropRefT;
        float sToBufX = sharpCrop.toBufX, sToBufY = sharpCrop.toBufY;

        int[] frostPx = frostCrop.pixels;
        int frostW = frostCrop.w, frostH = frostCrop.h;
        float fCropL = frostCrop.cropRefL, fCropT = frostCrop.cropRefT;
        float fToBufX = frostCrop.toBufX, fToBufY = frostCrop.toBufY;

        int[] outPx = new int[outW * outH];

        for (int y = 0; y < outH; y++) {
            float py = y - cyCenter;
            int rowOff = y * outW;
            for (int x = 0; x < outW; x++) {
                float px = x - cxCenter;
                float d = sdRoundRect(px, py, hw, hh, rad);
                float depth = d < 0f ? -d : 0f;

                float rxBase = left + (x + 0.5f - px * mag) / outScaleX;
                float ryBase = top + (y + 0.5f - py * mag) / outScaleY;

                float u;
                int idx;
                float nx = 0f, ny = 0f;
                float dR = 0f, dG = 0f, dB = 0f;

                if (depth < band) {
                    u = depth / band;
                    idx = clampInt((int) (u * 255f + 0.5f), 0, 255);
                    float dx = sdRoundRect(px + 0.5f, py, hw, hh, rad)
                             - sdRoundRect(px - 0.5f, py, hw, hh, rad);
                    float dy = sdRoundRect(px, py + 0.5f, hw, hh, rad)
                             - sdRoundRect(px, py - 0.5f, hw, hh, rad);
                    float nLen = (float) Math.sqrt(dx * dx + dy * dy);
                    if (nLen > 1e-4f) {
                        nx = dx / nLen;
                        ny = dy / nLen;
                    }
                    dG = DISP_G[idx] * strength;
                    if (dispersion) {
                        dR = DISP_R[idx] * strength;
                        dB = DISP_B[idx] * strength;
                    }
                } else {
                    u = 1f;
                    idx = 255;
                }

                float sharpWeight;
                if (u >= 1f) {
                    sharpWeight = baseSharpWeight;
                } else {
                    float rimSharp = (float) Math.pow(1f - u, 1.6);
                    sharpWeight = baseSharpWeight + rimSharpGain * rimSharp;
                }

                float rVal, gVal, bVal;
                float rxG = rxBase - (nx * dG) / outScaleX;
                float ryG = ryBase - (ny * dG) / outScaleY;

                if (dispersion && dR != dB) {
                    float rxR = rxBase - (nx * dR) / outScaleX;
                    float ryR = ryBase - (ny * dR) / outScaleY;
                    float rxB = rxBase - (nx * dB) / outScaleX;
                    float ryB = ryBase - (ny * dB) / outScaleY;

                    if (singleLayer || sharpWeight >= 0.999f) {
                        int pR = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxR - sCropL) * sToBufX - 0.5f, (ryR - sCropT) * sToBufY - 0.5f);
                        int pG = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxG - sCropL) * sToBufX - 0.5f, (ryG - sCropT) * sToBufY - 0.5f);
                        int pB = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxB - sCropL) * sToBufX - 0.5f, (ryB - sCropT) * sToBufY - 0.5f);
                        rVal = (pR >> 16) & 0xFF;
                        gVal = (pG >> 8) & 0xFF;
                        bVal = pB & 0xFF;
                    } else if (sharpWeight <= 0.001f) {
                        int pR = sampleBilinear(frostPx, frostW, frostH,
                                (rxR - fCropL) * fToBufX - 0.5f, (ryR - fCropT) * fToBufY - 0.5f);
                        int pG = sampleBilinear(frostPx, frostW, frostH,
                                (rxG - fCropL) * fToBufX - 0.5f, (ryG - fCropT) * fToBufY - 0.5f);
                        int pB = sampleBilinear(frostPx, frostW, frostH,
                                (rxB - fCropL) * fToBufX - 0.5f, (ryB - fCropT) * fToBufY - 0.5f);
                        rVal = (pR >> 16) & 0xFF;
                        gVal = (pG >> 8) & 0xFF;
                        bVal = pB & 0xFF;
                    } else {
                        int spR = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxR - sCropL) * sToBufX - 0.5f, (ryR - sCropT) * sToBufY - 0.5f);
                        int spG = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxG - sCropL) * sToBufX - 0.5f, (ryG - sCropT) * sToBufY - 0.5f);
                        int spB = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxB - sCropL) * sToBufX - 0.5f, (ryB - sCropT) * sToBufY - 0.5f);
                        int fpR = sampleBilinear(frostPx, frostW, frostH,
                                (rxR - fCropL) * fToBufX - 0.5f, (ryR - fCropT) * fToBufY - 0.5f);
                        int fpG = sampleBilinear(frostPx, frostW, frostH,
                                (rxG - fCropL) * fToBufX - 0.5f, (ryG - fCropT) * fToBufY - 0.5f);
                        int fpB = sampleBilinear(frostPx, frostW, frostH,
                                (rxB - fCropL) * fToBufX - 0.5f, (ryB - fCropT) * fToBufY - 0.5f);
                        float fw = 1f - sharpWeight;
                        rVal = ((fpR >> 16) & 0xFF) * fw + ((spR >> 16) & 0xFF) * sharpWeight;
                        gVal = ((fpG >> 8) & 0xFF) * fw + ((spG >> 8) & 0xFF) * sharpWeight;
                        bVal = (fpB & 0xFF) * fw + (spB & 0xFF) * sharpWeight;
                    }
                } else {
                    if (singleLayer || sharpWeight >= 0.999f) {
                        int p = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxG - sCropL) * sToBufX - 0.5f, (ryG - sCropT) * sToBufY - 0.5f);
                        rVal = (p >> 16) & 0xFF;
                        gVal = (p >> 8) & 0xFF;
                        bVal = p & 0xFF;
                    } else if (sharpWeight <= 0.001f) {
                        int p = sampleBilinear(frostPx, frostW, frostH,
                                (rxG - fCropL) * fToBufX - 0.5f, (ryG - fCropT) * fToBufY - 0.5f);
                        rVal = (p >> 16) & 0xFF;
                        gVal = (p >> 8) & 0xFF;
                        bVal = p & 0xFF;
                    } else {
                        int sp = sampleBilinear(sharpPx, sharpW, sharpH,
                                (rxG - sCropL) * sToBufX - 0.5f, (ryG - sCropT) * sToBufY - 0.5f);
                        int fp = sampleBilinear(frostPx, frostW, frostH,
                                (rxG - fCropL) * fToBufX - 0.5f, (ryG - fCropT) * fToBufY - 0.5f);
                        float fw = 1f - sharpWeight;
                        rVal = ((fp >> 16) & 0xFF) * fw + ((sp >> 16) & 0xFF) * sharpWeight;
                        gVal = ((fp >> 8) & 0xFF) * fw + ((sp >> 8) & 0xFF) * sharpWeight;
                        bVal = (fp & 0xFF) * fw + (sp & 0xFF) * sharpWeight;
                    }
                }

                // Physical lighting along curved bezel: inner contrast groove + Fresnel + dual-angle specular
                if (u < 1f) {
                    if (u > 0.22f && u < 0.68f) {
                        float t = (u <= 0.42f) ? (u - 0.22f) / 0.20f : (0.68f - u) / 0.26f;
                        float bell = t * t * (3f - 2f * t);
                        float dark = 1f - grooveStrength * bell;
                        rVal *= dark;
                        gVal *= dark;
                        bVal *= dark;
                    }

                    float sinA = SIN_A[idx];
                    float cosA = COS_A[idx];
                    float f = FRESNEL[idx];

                    float s1 = Math.max(0f, nx * sinA * L1X + ny * sinA * L1Y + cosA * L1Z);
                    float spec1 = s1 * s1 * s1 + s1 * 0.22f;

                    float s2 = Math.max(0f, nx * sinA * L2X + ny * sinA * L2Y + cosA * L2Z);
                    float spec2 = s2 * s2 * s2;

                    float fresnelBoost = Math.max(0f, f - 0.04f) * 1.8f;
                    float bezelEnv = 1f - u;
                    float hi1 = bezelEnv * (spec1 * (0.28f + fresnelBoost * 1.4f) + fresnelBoost * 0.38f);
                    float hi2 = bezelEnv * (spec2 * (0.22f + fresnelBoost * 1.1f));

                    float hiR, hiG, hiB;
                    if (dispersion) {
                        hiR = hi1 * 0.90f + hi2 * 1.06f;
                        hiG = hi1 * 0.97f + hi2 * 0.98f;
                        hiB = hi1 * 1.05f + hi2 * 0.90f;
                    } else {
                        float hi = hi1 + hi2;
                        hiR = hi;
                        hiG = hi;
                        hiB = hi;
                    }

                    if (hiR > 1f) hiR = 1f;
                    if (hiG > 1f) hiG = 1f;
                    if (hiB > 1f) hiB = 1f;

                    rVal += hiR * (255f - rVal) * 0.85f;
                    gVal += hiG * (255f - gVal) * 0.85f;
                    bVal += hiB * (255f - bVal) * 0.85f;
                }

                int ri = clampInt((int) (rVal + 0.5f), 0, 255);
                int gi = clampInt((int) (gVal + 0.5f), 0, 255);
                int bi = clampInt((int) (bVal + 0.5f), 0, 255);
                outPx[rowOff + x] = 0xFF000000 | (ri << 16) | (gi << 8) | bi;
            }
        }

        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        out.setPixels(outPx, 0, outW, 0, 0, outW, outH);
        return out;
    }

    private static CropBuffer extractCrop(Bitmap src, int refW, int refH,
                                          int refCropL, int refCropT, int refCropR, int refCropB,
                                          int outW, int outH) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        if (srcW <= 0 || srcH <= 0) return null;

        float mapX = srcW / (float) refW;
        float mapY = srcH / (float) refH;

        int sL = clampInt((int) Math.floor(refCropL * mapX), 0, srcW - 1);
        int sT = clampInt((int) Math.floor(refCropT * mapY), 0, srcH - 1);
        int sR = clampInt((int) Math.ceil(refCropR * mapX), sL + 1, srcW);
        int sB = clampInt((int) Math.ceil(refCropB * mapY), sT + 1, srcH);

        int cropW = sR - sL;
        int cropH = sB - sT;
        if (cropW <= 0 || cropH <= 0) return null;

        int bufW = cropW;
        int bufH = cropH;
        int[] pixels;

        // Avoid copying huge pixel buffers on 1080p full-screen panels; downscale via Canvas directly.
        if (cropW * cropH > 640 * 480) {
            int maxTargetW = Math.min(cropW, Math.max(outW + 96, 640));
            int maxTargetH = Math.min(cropH, Math.max(outH + 96, 480));
            float down = Math.min(maxTargetW / (float) cropW, maxTargetH / (float) cropH);
            if (down < 0.95f) {
                bufW = Math.max(4, Math.round(cropW * down));
                bufH = Math.max(4, Math.round(cropH * down));
                Bitmap tmp = Bitmap.createBitmap(bufW, bufH, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(tmp);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                c.drawBitmap(src, new Rect(sL, sT, sR, sB), new Rect(0, 0, bufW, bufH), p);
                pixels = new int[bufW * bufH];
                tmp.getPixels(pixels, 0, bufW, 0, 0, bufW, bufH);
                tmp.recycle();
            } else {
                pixels = new int[cropW * cropH];
                src.getPixels(pixels, 0, cropW, sL, sT, cropW, cropH);
            }
        } else {
            pixels = new int[cropW * cropH];
            src.getPixels(pixels, 0, cropW, sL, sT, cropW, cropH);
        }

        float cropRefL = sL / mapX;
        float cropRefT = sT / mapY;
        float cropRefW = cropW / mapX;
        float cropRefH = cropH / mapY;
        return new CropBuffer(pixels, bufW, bufH, cropRefL, cropRefT,
                bufW / cropRefW, bufH / cropRefH);
    }

    private static int sampleBilinear(int[] buf, int w, int h, float fx, float fy) {
        if (fx < 0f) fx = 0f;
        else if (fx > w - 1) fx = w - 1;
        if (fy < 0f) fy = 0f;
        else if (fy > h - 1) fy = h - 1;

        int x0 = (int) fx;
        int y0 = (int) fy;
        int x1 = x0 + 1 < w ? x0 + 1 : x0;
        int y1 = y0 + 1 < h ? y0 + 1 : y0;
        float tx = fx - x0;
        float ty = fy - y0;
        float itx = 1f - tx;
        float ity = 1f - ty;

        float w00 = itx * ity;
        float w10 = tx * ity;
        float w01 = itx * ty;
        float w11 = tx * ty;

        int row0 = y0 * w;
        int row1 = y1 * w;
        int p00 = buf[row0 + x0];
        int p10 = buf[row0 + x1];
        int p01 = buf[row1 + x0];
        int p11 = buf[row1 + x1];

        int r = (int) (((p00 >> 16) & 0xFF) * w00 + ((p10 >> 16) & 0xFF) * w10
                + ((p01 >> 16) & 0xFF) * w01 + ((p11 >> 16) & 0xFF) * w11 + 0.5f);
        int g = (int) (((p00 >> 8) & 0xFF) * w00 + ((p10 >> 8) & 0xFF) * w10
                + ((p01 >> 8) & 0xFF) * w01 + ((p11 >> 8) & 0xFF) * w11 + 0.5f);
        int b = (int) ((p00 & 0xFF) * w00 + (p10 & 0xFF) * w10
                + (p01 & 0xFF) * w01 + (p11 & 0xFF) * w11 + 0.5f);

        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static float sdRoundRect(float px, float py, float hw, float hh, float r) {
        float qx = Math.abs(px) - (hw - r);
        float qy = Math.abs(py) - (hh - r);
        float ax = qx > 0f ? qx : 0f;
        float ay = qy > 0f ? qy : 0f;
        float maxQ = qx > qy ? qx : qy;
        return (float) (Math.sqrt(ax * ax + ay * ay) + (maxQ < 0f ? maxQ : 0f) - r);
    }

    private static int clampInt(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static final class CropBuffer {
        final int[] pixels;
        final int w;
        final int h;
        final float cropRefL;
        final float cropRefT;
        final float toBufX;
        final float toBufY;

        CropBuffer(int[] pixels, int w, int h,
                   float cropRefL, float cropRefT, float toBufX, float toBufY) {
            this.pixels = pixels;
            this.w = w;
            this.h = h;
            this.cropRefL = cropRefL;
            this.cropRefT = cropRefT;
            this.toBufX = toBufX;
            this.toBufY = toBufY;
        }
    }

    private LiquidGlass() {}
}
