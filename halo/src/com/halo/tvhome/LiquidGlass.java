package com.halo.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Liquid Glass optical refraction, chromatic dispersion, frost, and Fresnel rim engine,
 * ported faithfully from bilalgursen/liquid-glass.
 *
 * <p>Dispatches GPU rendering via {@link LiquidGlassGl} (EGL14 + GLES30) on {@link #EXECUTOR}
 * and falls back seamlessly to an exact pure-Java CPU implementation backed by a 4+ level
 * box-downsampled {@link MipPyramid} when GLES30 is unavailable.
 */
final class LiquidGlass {
    private static volatile Thread glThread;
    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LiquidGlass");
        t.setDaemon(true);
        glThread = t;
        return t;
    });

    private static final float DESIGN_HEIGHT = 120.0f;
    private static final double LOG2 = Math.log(2.0);
    private static final float GOLDEN_ANGLE = 2.39996323f;
    private static final int CPU_FROST_TAPS = 8;

    /**
     * Bakes a Liquid Glass surface bitmap for {@code (left, top, width, height)} using the
     * supplied {@link GlassOptics} profile.
     */
    static Bitmap bake(Bitmap sharpScreen, Bitmap frostedScreen,
                       int left, int top, int width, int height,
                       float radiusPx, GlassOptics optics) {
        if (width <= 0 || height <= 0 || optics == null) return null;
        if (sharpScreen != null && sharpScreen.isRecycled()) sharpScreen = null;
        if (frostedScreen != null && frostedScreen.isRecycled()) frostedScreen = null;
        Bitmap source = sharpScreen != null ? sharpScreen : frostedScreen;
        if (source == null) return null;

        int refW = source.getWidth();
        int refH = source.getHeight();
        return bakeInternal(source, refW, refH, left, top, width, height, radiusPx, optics);
    }

    /**
     * Bakes a Liquid Glass surface from a scaled screen snapshot (whose dimensions represent
     * {@code screenW x screenH}) for the widget bounds {@code (left, top, width, height)}.
     */
    static Bitmap bakeFromSnapshot(Bitmap snapshot, int screenW, int screenH,
                                   int left, int top, int width, int height,
                                   float radiusPx, GlassOptics optics) {
        if (snapshot == null || snapshot.isRecycled()
                || screenW <= 0 || screenH <= 0 || width <= 0 || height <= 0 || optics == null) {
            return null;
        }
        return bakeInternal(snapshot, screenW, screenH, left, top, width, height, radiusPx, optics);
    }

    /** Backwards-compatible overload delegating to {@link #bake}. */
    static Bitmap bakeSurface(Bitmap sharpScreen, Bitmap frostedScreen,
                              int left, int top, int width, int height,
                              float radiusPx, int clarity, boolean clearPill, boolean dispersion) {
        GlassOptics optics = clearPill
                ? GlassOptics.clearPill(clarity, dispersion, GlassConfig.rimMirror())
                : GlassOptics.dock(clarity, dispersion, GlassConfig.rimMirror());
        return bake(sharpScreen, frostedScreen, left, top, width, height, radiusPx, optics);
    }

    /** Backwards-compatible overload delegating to {@link #bakeFromSnapshot}. */
    static Bitmap bakeFromSnapshot(Bitmap snapshot, int screenW, int screenH,
                                   int left, int top, int width, int height,
                                   float radiusPx, int clarity, boolean clearPill, boolean dispersion) {
        GlassOptics optics = clearPill
                ? GlassOptics.clearPill(clarity, dispersion, GlassConfig.rimMirror())
                : GlassOptics.popover(clarity, dispersion, GlassConfig.rimMirror());
        return bakeFromSnapshot(snapshot, screenW, screenH, left, top, width, height, radiusPx, optics);
    }

    /** Releases shared GLES30 resources on {@link #EXECUTOR}. */
    static void releaseGl() {
        EXECUTOR.execute(LiquidGlassGl::release);
    }

    /** Initializes EGL/GLES30 and compiles the shader off the main thread before first use. */
    static void warmup() {
        try {
            EXECUTOR.execute(LiquidGlassGl::warmup);
        } catch (RuntimeException ignored) {
        }
    }

    private static Bitmap bakeInternal(Bitmap src, int refW, int refH,
                                       int left, int top, int width, int height,
                                       float radiusPx, GlassOptics optics) {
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

        int padRef = Math.max(Ui.dp(48), Math.min(Ui.dp(96), Math.round(height * 0.55f)));
        int refCropL = clampInt(left - padRef, 0, refW);
        int refCropT = clampInt(top - padRef, 0, refH);
        int refCropR = clampInt(left + width + padRef, 0, refW);
        int refCropB = clampInt(top + height + padRef, 0, refH);
        if (refCropR <= refCropL || refCropB <= refCropT) return null;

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

        float actualRefL = sL / mapX;
        float actualRefT = sT / mapY;
        float actualRefW = cropW / mapX;
        float actualRefH = cropH / mapY;

        int targetW = Math.max(4, Math.min(cropW, Math.round(actualRefW * outScaleX)));
        int targetH = Math.max(4, Math.min(cropH, Math.round(actualRefH * outScaleY)));

        Bitmap cropBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        try {
            Canvas c = new Canvas(cropBmp);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(src, new Rect(sL, sT, sR, sB), new Rect(0, 0, targetW, targetH), p);

            float unit = outH / DESIGN_HEIGHT;
            float pxPerDp = Math.max(0.5f, Ui.density * scale);
            float cssPxPerDu = pxPerDp / unit;

            float hx = Math.max(outW * 0.5f / unit, 0.5f);
            float hy = Math.max(outH * 0.5f / unit, 0.5f);
            float maxCornerDu = Math.max(0f, Math.min(hx, hy) - 0.5f * cssPxPerDu);
            float radiusDu = clamp((radiusPx * scale) / unit, 0f, maxCornerDu);

            float bevelBase = DESIGN_HEIGHT * 0.42f;
            float bevelDu = Math.max(2.0f, Math.min(bevelBase, radiusDu * 1.2f) * Math.max(0.05f, optics.bevel));
            float edgeBand = 0.35f * Math.max(0.05f, optics.bendDepth);

            GlassOptics.BendMode mode = optics.bendMode != null ? optics.bendMode : GlassOptics.BendMode.EDGE;
            float refractDu = 0f;
            float radialX = 0f, radialY = 0f;
            float bezelDepthDu = 0f, bezelPullDu = 0f, bezelSplit = 0f, rimShine = 0f;
            float bandDu = 0f;

            if (mode == GlassOptics.BendMode.BEZEL) {
                float minDimOut = Math.min(outW, outH);
                float bezelWidthOut = optics.bendDepth <= 0f
                        ? Math.min(0.3f * minDimOut, 36.0f * pxPerDp)
                        : clamp(optics.bendDepth, 0f, 1f) * minDimOut * 0.5f;
                bezelDepthDu = Math.max(0.5f, bezelWidthOut / unit);
                bezelPullDu = (optics.refraction * 0.5f * bezelWidthOut) / unit;
                bezelSplit = 0.2f * Math.max(0f, optics.dispersion);
                rimShine = clamp(optics.rimShine, 0f, 1f);
                bandDu = bezelDepthDu;
            } else if (mode == GlassOptics.BendMode.RADIAL) {
                float radial = 0.065f * Math.max(0f, optics.refraction);
                radialX = (radial * refW * scale) / unit;
                radialY = (radial * refH * scale) / unit;
            } else {
                refractDu = 44.0f * Math.max(0f, optics.refraction);
                float desiredBand = bevelBase * edgeBand;
                if (radiusDu + 0.25f < desiredBand) {
                    bandDu = desiredBand;
                }
            }
            float fieldRadiusDu = Math.min(Math.max(radiusDu, bandDu), maxCornerDu);

            float cropLeftDu = ((actualRefL - left) * outScaleX) / unit;
            float cropTopDu = ((actualRefT - top) * outScaleY) / unit;
            float cropWidthDu = (actualRefW * outScaleX) / unit;
            float cropHeightDu = (actualRefH * outScaleY) / unit;
            float aroundScale = targetW / Math.max(cropWidthDu, 1e-4f);
            float backSkip = Math.max(0f, (float) (Math.log(Math.max(unit / Math.max(aroundScale, 1e-4f), 1e-3f)) / LOG2));

            float reachedPx = clamp(height * 0.55f, Ui.dp(24), Ui.dp(96));
            float reachedDu = (reachedPx * scale) / unit;

            float frostBlurDu = (Math.max(0f, optics.blurPx) * scale) / unit;
            float outlinedPx = (optics.outlineAlpha > 0f && optics.outlineWidthPx > 0f) ? optics.outlineWidthPx : 0f;
            float outlineWidthDu = (outlinedPx * scale) / unit;
            float borderWidthDu = (optics.borderAlpha > 0f && optics.borderWidthPx > 0f)
                    ? ((optics.borderWidthPx + outlinedPx) * scale) / unit
                    : 0f;

            float ldx = optics.lightDirX;
            float ldy = optics.lightDirY;
            float ldLen = (float) Math.hypot(ldx, ldy);
            if (ldLen > 1e-4f) {
                ldx /= ldLen;
                ldy /= ldLen;
            } else {
                ldx = 0f;
                ldy = -1f;
            }

            float glowXDu = (optics.glowX * scale) / unit;
            float glowYDu = (optics.glowY * scale) / unit;
            float glowRadiusDu = Math.max(1.0f, (optics.glowRadius * scale) / unit);

            GlOutcome gl = renderOnGlThread(
                    cropBmp, outW, outH,
                    cropLeftDu, cropTopDu, cropWidthDu, cropHeightDu,
                    aroundScale, backSkip,
                    cssPxPerDu, radiusDu,
                    bevelDu, bandDu, fieldRadiusDu,
                    refractDu, optics.bendDepth, optics.bendCurve,
                    optics.dispersion, optics.magnify, optics.zoom, rimShine,
                    radialX, radialY,
                    bezelDepthDu, bezelPullDu, bezelSplit,
                    optics.frost, frostBlurDu, optics.frostMix, optics.frostEdge,
                    optics.saturation, optics.clearBlur, optics.clearBlurEdge,
                    optics.lightStrength, optics.rim, optics.rimWidth,
                    optics.fresnel, optics.inner, optics.reflection, optics.caustic,
                    optics.mirror, reachedDu,
                    optics.tintColor, optics.surfaceColor,
                    optics.borderColor, optics.borderAlpha, borderWidthDu,
                    optics.outlineColor, optics.outlineAlpha, outlineWidthDu,
                    ldx, ldy, optics.lightMix,
                    glowXDu, glowYDu, glowRadiusDu, optics.glowAmount);
            if (gl.bitmap != null) {
                return gl.bitmap;
            }
            if (!gl.cropAvailable) {
                // The GL task timed out and now owns cropBmp (it recycles it on completion).
                cropBmp = null;
                return null;
            }

            int[] cropPixels = new int[targetW * targetH];
            cropBmp.getPixels(cropPixels, 0, targetW, 0, 0, targetW, targetH);
            cropBmp.recycle();
            cropBmp = null;

            MipPyramid mip = new MipPyramid(cropPixels, targetW, targetH);
            return renderCpu(
                    mip, outW, outH,
                    cropLeftDu, cropTopDu, cropWidthDu, cropHeightDu,
                    aroundScale, backSkip,
                    cssPxPerDu, radiusDu,
                    bevelDu, bandDu, fieldRadiusDu,
                    refractDu, optics.bendDepth, optics.bendCurve,
                    optics.dispersion, optics.magnify, optics.zoom, rimShine,
                    radialX, radialY,
                    bezelDepthDu, bezelPullDu, bezelSplit,
                    optics.frost, frostBlurDu, optics.frostMix, optics.frostEdge,
                    optics.saturation, optics.clearBlur, optics.clearBlurEdge,
                    optics.lightStrength, optics.rim, optics.rimWidth,
                    optics.fresnel, optics.inner, optics.reflection, optics.caustic,
                    optics.mirror, reachedDu,
                    optics.tintColor, optics.surfaceColor,
                    optics.borderColor, optics.borderAlpha, borderWidthDu,
                    optics.outlineColor, optics.outlineAlpha, outlineWidthDu,
                    ldx, ldy, optics.lightMix,
                    glowXDu, glowYDu, glowRadiusDu, optics.glowAmount);
        } finally {
            if (cropBmp != null && !cropBmp.isRecycled()) {
                cropBmp.recycle();
            }
        }
    }

    private static final class GlOutcome {
        Bitmap bitmap;
        boolean cropAvailable;
    }

    private static final class GlJob {
        Bitmap bitmap;
        boolean finished;
        boolean abandoned;
    }

    private static GlOutcome renderOnGlThread(
            final Bitmap cropBmp, final int outW, final int outH,
            final float cropLeftDu, final float cropTopDu,
            final float cropWidthDu, final float cropHeightDu,
            final float aroundScale, final float backSkip,
            final float cssPxPerDu, final float radiusDu,
            final float bevelDu, final float bandDu, final float fieldRadiusDu,
            final float refractDu, final float bendDepth, final float bendCurve,
            final float dispersion, final float magnify, final float zoom, final float rimShine,
            final float radialX, final float radialY,
            final float bezelDepthDu, final float bezelPullDu, final float bezelSplit,
            final float frost, final float frostBlurDu, final float frostMix, final float frostEdge,
            final float saturation, final float clearBlur, final float clearBlurEdge,
            final float lightStrength, final float rim, final float rimWidth,
            final float fresnel, final float inner, final float reflection, final float caustic,
            final float mirrorGain, final float reachedDu,
            final int tintColor, final int surfaceColor,
            final int borderColor, final float borderAlpha, final float borderWidthDu,
            final int outlineColor, final float outlineAlpha, final float outlineWidthDu,
            final float lightDirX, final float lightDirY, final float lightMix,
            final float glowXDu, final float glowYDu, final float glowRadiusDu, final float glowAmount) {
        Thread cur = Thread.currentThread();
        if (cur == glThread) {
            GlOutcome o = new GlOutcome();
            o.bitmap = LiquidGlassGl.render(
                    cropBmp, outW, outH,
                    cropLeftDu, cropTopDu, cropWidthDu, cropHeightDu,
                    aroundScale, backSkip,
                    cssPxPerDu, radiusDu,
                    bevelDu, bandDu, fieldRadiusDu,
                    refractDu, bendDepth, bendCurve,
                    dispersion, magnify, zoom, rimShine,
                    radialX, radialY,
                    bezelDepthDu, bezelPullDu, bezelSplit,
                    frost, frostBlurDu, frostMix, frostEdge,
                    saturation, clearBlur, clearBlurEdge,
                    lightStrength, rim, rimWidth,
                    fresnel, inner, reflection, caustic,
                    mirrorGain, reachedDu,
                    tintColor, surfaceColor,
                    borderColor, borderAlpha, borderWidthDu,
                    outlineColor, outlineAlpha, outlineWidthDu,
                    lightDirX, lightDirY, lightMix,
                    glowXDu, glowYDu, glowRadiusDu, glowAmount);
            o.cropAvailable = true;
            return o;
        }
        final GlJob job = new GlJob();
        final Bitmap crop = cropBmp;
        try {
            EXECUTOR.execute(() -> {
                Bitmap out = null;
                try {
                    out = LiquidGlassGl.render(
                            crop, outW, outH,
                            cropLeftDu, cropTopDu, cropWidthDu, cropHeightDu,
                            aroundScale, backSkip,
                            cssPxPerDu, radiusDu,
                            bevelDu, bandDu, fieldRadiusDu,
                            refractDu, bendDepth, bendCurve,
                            dispersion, magnify, zoom, rimShine,
                            radialX, radialY,
                            bezelDepthDu, bezelPullDu, bezelSplit,
                            frost, frostBlurDu, frostMix, frostEdge,
                            saturation, clearBlur, clearBlurEdge,
                            lightStrength, rim, rimWidth,
                            fresnel, inner, reflection, caustic,
                            mirrorGain, reachedDu,
                            tintColor, surfaceColor,
                            borderColor, borderAlpha, borderWidthDu,
                            outlineColor, outlineAlpha, outlineWidthDu,
                            lightDirX, lightDirY, lightMix,
                            glowXDu, glowYDu, glowRadiusDu, glowAmount);
                } catch (Throwable ignored) {
                }
                boolean abandoned;
                synchronized (job) {
                    job.finished = true;
                    abandoned = job.abandoned;
                    if (!abandoned) job.bitmap = out;
                    job.notifyAll();
                }
                if (abandoned) {
                    if (out != null && !out.isRecycled()) out.recycle();
                    if (!crop.isRecycled()) crop.recycle();
                }
            });
        } catch (RuntimeException ex) {
            GlOutcome o = new GlOutcome();
            o.cropAvailable = true;
            return o;
        }
        boolean abandoned = false;
        synchronized (job) {
            long deadline = System.nanoTime() + 2_500_000_000L;
            try {
                while (!job.finished) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L) break;
                    long ms = remaining / 1_000_000L;
                    int ns = (int) (remaining - ms * 1_000_000L);
                    job.wait(ms, ns);
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (!job.finished) {
                job.abandoned = true;
                abandoned = true;
            }
        }
        GlOutcome o = new GlOutcome();
        if (abandoned) {
            o.cropAvailable = false;
            return o;
        }
        synchronized (job) {
            o.bitmap = job.bitmap;
        }
        o.cropAvailable = true;
        return o;
    }

    /**
     * Exact pure-Java CPU port of the bilalgursen/liquid-glass fragment shader using
     * {@link MipPyramid} trilinear sampling and an 8-tap golden-angle spiral for frost.
     */
    private static Bitmap renderCpu(
            MipPyramid mip, int outW, int outH,
            float cropLeftDu, float cropTopDu, float cropWidthDu, float cropHeightDu,
            float aroundScale, float backSkip,
            float cssPxPerDu, float radiusDu,
            float bevelDu, float bandDu, float fieldRadiusDu,
            float refractDu, float bendDepth, float bendCurve,
            float dispersion, float magnify, float zoom, float rimShine,
            float radialX, float radialY,
            float bezelDepthDu, float bezelPullDu, float bezelSplit,
            float frost, float frostBlurDu, float frostMix, float frostEdge,
            float saturation, float clearBlur, float clearBlurEdge,
            float lightStrength, float rim, float rimWidth,
            float fresnelMul, float innerMul, float reflectionMul, float causticMul,
            float mirrorGain, float reachedDu,
            int tintColor, int surfaceColor,
            int borderColor, float borderAlpha, float borderWidthDu,
            int outlineColor, float outlineAlpha, float outlineWidthDu,
            float lightDirX, float lightDirY, float lightMix,
            float glowXDu, float glowYDu, float glowRadiusDu, float glowAmount) {

        float unit = outH / DESIGN_HEIGHT;
        float devicePx = 1.0f / unit;
        float cx = outW * 0.5f / unit;
        float cy = outH * 0.5f / unit;
        float hx = Math.max(cx, 0.5f);
        float hy = Math.max(cy, 0.5f);

        float str = clamp(lightStrength, 1e-4f, 3.0f);
        float uRim = 0.55f * str * Math.max(0f, rim);
        float uCaustic = 0.08f * str * Math.max(0f, causticMul);
        float uInner = 0.10f * str * Math.max(0f, innerMul);
        float uTopRefl = 0.30f * str * Math.max(0f, reflectionMul);
        float uTopBase = 0.02f * str * Math.max(0f, reflectionMul);
        float uRimWidth = Math.max(0.05f, rimWidth);
        float uFresnel = 0.02f * Math.max(0f, fresnelMul);
        float uLightMix = clamp(lightMix, 0f, 1f);

        float surfR = ((surfaceColor >> 16) & 0xFF) / 255f;
        float surfG = ((surfaceColor >> 8) & 0xFF) / 255f;
        float surfB = (surfaceColor & 0xFF) / 255f;

        float tintR = ((tintColor >> 16) & 0xFF) / 255f;
        float tintG = ((tintColor >> 8) & 0xFF) / 255f;
        float tintB = (tintColor & 0xFF) / 255f;

        float bdrR = ((borderColor >> 16) & 0xFF) / 255f;
        float bdrG = ((borderColor >> 8) & 0xFF) / 255f;
        float bdrB = (borderColor & 0xFF) / 255f;
        float lineAlpha = borderWidthDu > 1e-4f ? clamp(borderAlpha, 0f, 1f) : 0f;

        float outR = ((outlineColor >> 16) & 0xFF) / 255f;
        float outG = ((outlineColor >> 8) & 0xFF) / 255f;
        float outB = (outlineColor & 0xFF) / 255f;
        float outA = clamp(outlineAlpha, 0f, 1f);

        float uDisp = Math.max(0f, dispersion);
        float uMag = Math.max(0f, magnify);
        float uBlurCenter = Math.max(0f, clearBlur);
        float uBlurEdge = Math.max(0f, clearBlurEdge);
        float uBlurShift = (float) (Math.log(Math.max(unit / 2.27f, 1e-3f)) / LOG2);
        float uFrost = clamp(frost, 0f, 1f);
        float uFrostBlur = Math.max(0f, frostBlurDu);
        float uFrostMix = clamp(frostMix, 0f, 1f);
        float uFrostEdge = Math.max(0.05f, frostEdge);
        float uSat = Math.max(0f, saturation);
        float uBendCurve = Math.max(0.05f, bendCurve);
        float uEdgeBand = 0.35f * Math.max(0.05f, bendDepth);

        float bezelZoom = clamp(zoom, 0.25f, 8.0f);
        float uBezelShine = clamp(rimShine, 0f, 1f);
        boolean useBezel = bezelDepthDu > 0f;
        boolean useRadial = !useBezel && (radialX > 0f || radialY > 0f);
        float radialDenom = Math.max(Math.min(hx, hy) * uEdgeBand / 0.35f, 1e-4f);

        float clear = clamp((1.0f - uFrost) / 0.4f, 0f, 1f);
        float mirrorStr = str * Math.max(0f, mirrorGain) * clear;
        float mirrorBandStr = 0.7f * mirrorStr;
        float mirrorDeep = Math.max(0.01f, 0.58f * Math.max(1.0f, Math.min(hx, Math.min(hy, reachedDu > 0f ? reachedDu : Float.POSITIVE_INFINITY))));
        float mirrorDim = 0.65f;
        float bounceMul = 0.6f;
        float bounceTint = clear;
        float rimW = Math.max(devicePx * 1.1f, 1.0f) * uRimWidth;
        float insideLim = Math.min(hx, hy);
        float aa = Math.max(devicePx, 1e-4f);
        float invCropW = 1.0f / Math.max(cropWidthDu, 1e-4f);
        float invCropH = 1.0f / Math.max(cropHeightDu, 1e-4f);
        float glowRad = Math.max(1.0f, glowRadiusDu);
        float e = 1.25f;

        int[] outPx = new int[outW * outH];
        float[] tmpA = new float[3];
        float[] tmpB = new float[3];
        float[] tmpC = new float[3];
        float[] tmpSeen = new float[3];
        float[] tmpUnder = new float[3];
        final float[] seenWeights = {0.25f, 0.35f, 0.40f};
        final float seenGain = 1.8f;

        for (int y = 0; y < outH; y++) {
            float py = (y + 0.5f) / unit;
            float ly = py - cy;
            float ny = ly / hy;
            int rowOff = y * outW;

            for (int x = 0; x < outW; x++) {
                float px = (x + 0.5f) / unit;
                float lx = px - cx;
                float nx = lx / hx;

                float dist = roundRect(lx, ly, hx, hy, radiusDu);
                float h = height(lx, ly, hx, hy, radiusDu, bevelDu);
                float hxP = height(lx + e, ly, hx, hy, radiusDu, bevelDu);
                float hyP = height(lx, ly + e, hx, hy, radiusDu, bevelDu);
                float gx = (hxP - h) / e;
                float gy = (hyP - h) / e;
                float nLen = (float) Math.sqrt(gx * gx * 1764.0f + gy * gy * 1764.0f + 1.0f);
                float normZ = 1.0f / nLen;
                float depth = clamp(1.0f - h, 0f, 1f);
                float edge = 1.0f - smoothstep(0f, bevelDu * uEdgeBand, -dist);

                float dxS = roundRect(lx + e, ly, hx, hy, radiusDu) - dist;
                float dyS = roundRect(lx, ly + e, hx, hy, radiusDu) - dist;
                float dLen = (float) Math.hypot(dxS + 1e-6f, dyS + 1e-6f);
                float dirX = (dxS + 1e-6f) / dLen;
                float dirY = (dyS + 1e-6f) / dLen;

                float gR, gG, gB;

                if (useBezel) {
                    float fd = roundRect(lx, ly, hx, hy, fieldRadiusDu);
                    float wdx = roundRect(lx + e, ly, hx, hy, fieldRadiusDu) - fd;
                    float wdy = roundRect(lx, ly + e, hx, hy, fieldRadiusDu) - fd;
                    float wLen = (float) Math.hypot(wdx + 1e-6f, wdy + 1e-6f);
                    float wayX = (wdx + 1e-6f) / wLen;
                    float wayY = (wdy + 1e-6f) / wLen;

                    float bx = clamp(-dist / bezelDepthDu, 0f, 1f);
                    float pull = bezelPullDu * (1.0f - (float) Math.sqrt((2.0f - bx) * bx));
                    float baseX = cx + lx / bezelZoom - wayX * pull;
                    float baseY = cy + ly / bezelZoom - wayY * pull;
                    float sprX = wayX * pull * bezelSplit;
                    float sprY = wayY * pull * bezelSplit;
                    boolean split = (sprX * sprX + sprY * sprY) * unit * unit >= 0.04f;

                    if (uFrostBlur > 0f) {
                        if (split) {
                            frostedCpu(mip, baseX + sprX * 0.7778f, baseY + sprY * 0.7778f, uFrostBlur,
                                    unit, cropLeftDu, cropTopDu, invCropW, invCropH, backSkip, tmpA);
                            frostedCpu(mip, baseX, baseY, uFrostBlur,
                                    unit, cropLeftDu, cropTopDu, invCropW, invCropH, backSkip, tmpB);
                            frostedCpu(mip, baseX - sprX * 0.7778f, baseY - sprY * 0.7778f, uFrostBlur,
                                    unit, cropLeftDu, cropTopDu, invCropW, invCropH, backSkip, tmpC);
                            gR = tmpA[0];
                            gG = tmpB[1];
                            gB = tmpC[2];
                        } else {
                            frostedCpu(mip, baseX, baseY, uFrostBlur,
                                    unit, cropLeftDu, cropTopDu, invCropW, invCropH, backSkip, tmpA);
                            gR = tmpA[0];
                            gG = tmpA[1];
                            gB = tmpA[2];
                        }
                    } else if (split) {
                        float spLen = (float) Math.hypot(sprX, sprY);
                        float wide = Math.max((float) (Math.log(Math.max(spLen * unit / 3.0f, 1.0f)) / LOG2), 0f);
                        float lod = Math.max(wide - backSkip, 0f);
                        float rAcc = 0f, gAcc = 0f, bAcc = 0f;

                        sampleBack(mip, baseX + sprX, baseY + sprY, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        rAcc += tmpA[0];
                        sampleBack(mip, baseX + sprX * 0.6667f, baseY + sprY * 0.6667f, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        rAcc += tmpA[0] * 0.6667f;
                        gAcc += tmpA[1] * 0.3333f;
                        sampleBack(mip, baseX + sprX * 0.3333f, baseY + sprY * 0.3333f, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        rAcc += tmpA[0] * 0.3333f;
                        gAcc += tmpA[1] * 0.6667f;
                        sampleBack(mip, baseX, baseY, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        gAcc += tmpA[1];
                        sampleBack(mip, baseX - sprX * 0.3333f, baseY - sprY * 0.3333f, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        gAcc += tmpA[1] * 0.6667f;
                        bAcc += tmpA[2] * 0.3333f;
                        sampleBack(mip, baseX - sprX * 0.6667f, baseY - sprY * 0.6667f, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        gAcc += tmpA[1] * 0.3333f;
                        bAcc += tmpA[2] * 0.6667f;
                        sampleBack(mip, baseX - sprX, baseY - sprY, cropLeftDu, cropTopDu, invCropW, invCropH, lod, tmpA);
                        bAcc += tmpA[2];

                        gR = rAcc * 0.5f;
                        gG = gAcc / 3.0f;
                        gB = bAcc * 0.5f;
                    } else {
                        sampleBack(mip, baseX, baseY, cropLeftDu, cropTopDu, invCropW, invCropH, 0f, tmpA);
                        gR = tmpA[0];
                        gG = tmpA[1];
                        gB = tmpA[2];
                    }
                } else if (useRadial) {
                    float ratio = clamp(1.0f - Math.abs(dist) / radialDenom, 0f, 1f);
                    float sharpLod = Math.max(uBlurShift, 0f);
                    float rk = (float) Math.pow(ratio, uBendCurve) * smoothstep(1.5f * cssPxPerDu, -0.5f * cssPxPerDu, dist);
                    float qLen = Math.max((float) Math.hypot(lx, ly), 1e-4f);
                    float rbX = -(lx / qLen) * rk * radialX;
                    float rbY = -(ly / qLen) * rk * radialY;

                    if (uFrostBlur > 0f) {
                        float sigma = uFrostBlur * mix(1.0f, uFrostEdge, (float) Math.pow(ratio, 1.3f));
                        frostedRadialCpu(mip, lx, ly, dist, hx, hy, radiusDu, radialDenom,
                                uBendCurve, cssPxPerDu, radialX, radialY, cx, cy, sigma,
                                unit, cropLeftDu, cropTopDu, invCropW, invCropH, backSkip, tmpA);
                        if (uFrostMix < 1.0f) {
                            sampleBent(mip, cx + lx, cy + ly, rbX, rbY, uDisp * 0.35f,
                                    Math.max(sharpLod - backSkip, 0f), cropLeftDu, cropTopDu, invCropW, invCropH, tmpB, tmpC);
                            gR = mix(tmpB[0], tmpA[0], uFrostMix);
                            gG = mix(tmpB[1], tmpA[1], uFrostMix);
                            gB = mix(tmpB[2], tmpA[2], uFrostMix);
                        } else {
                            gR = tmpA[0];
                            gG = tmpA[1];
                            gB = tmpA[2];
                        }
                    } else {
                        sampleBent(mip, cx + lx, cy + ly, rbX, rbY, uDisp * 0.35f,
                                Math.max(sharpLod - backSkip, 0f), cropLeftDu, cropTopDu, invCropW, invCropH, tmpA, tmpB);
                        gR = tmpA[0];
                        gG = tmpA[1];
                        gB = tmpA[2];
                    }
                } else {
                    float bendEdge = edge;
                    float bendDirX = dirX;
                    float bendDirY = dirY;
                    if (bandDu > 0f) {
                        float fd = roundRect(lx, ly, hx, hy, fieldRadiusDu);
                        float bdx = roundRect(lx + e, ly, hx, hy, fieldRadiusDu) - fd;
                        float bdy = roundRect(lx, ly + e, hx, hy, fieldRadiusDu) - fd;
                        float bdLen = (float) Math.hypot(bdx + 1e-6f, bdy + 1e-6f);
                        bendDirX = (bdx + 1e-6f) / bdLen;
                        bendDirY = (bdy + 1e-6f) / bdLen;
                        bendEdge = 1.0f - smoothstep(0f, bandDu, -fd);
                    }
                    float magDiv = uMag * h + 1.0f;
                    float atX = cx + lx / magDiv;
                    float atY = cy + ly / magDiv;
                    float bendPow = (float) Math.pow(bendEdge, uBendCurve);
                    float bendX = -bendDirX * refractDu * bendPow;
                    float bendY = -bendDirY * refractDu * bendPow;
                    float splitAmt = uDisp * 0.35f;
                    float edgePow = (float) Math.pow(bendEdge, 1.3f);
                    float lod = Math.max(mix(uBlurCenter, uBlurEdge, edgePow) + uBlurShift, 0f);

                    if (uFrostBlur > 0f) {
                        float sigma = uFrostBlur * mix(1.0f, uFrostEdge, edgePow);
                        frostedCpu(mip, atX + bendX, atY + bendY, sigma,
                                unit, cropLeftDu, cropTopDu, invCropW, invCropH, backSkip, tmpA);
                        if (uFrostMix < 1.0f) {
                            sampleBent(mip, atX, atY, bendX, bendY, splitAmt,
                                    Math.max(lod - backSkip, 0f), cropLeftDu, cropTopDu, invCropW, invCropH, tmpB, tmpC);
                            gR = mix(tmpB[0], tmpA[0], uFrostMix);
                            gG = mix(tmpB[1], tmpA[1], uFrostMix);
                            gB = mix(tmpB[2], tmpA[2], uFrostMix);
                        } else {
                            gR = tmpA[0];
                            gG = tmpA[1];
                            gB = tmpA[2];
                        }
                    } else {
                        sampleBent(mip, atX, atY, bendX, bendY, splitAmt,
                                Math.max(lod - backSkip, 0f), cropLeftDu, cropTopDu, invCropW, invCropH, tmpA, tmpB);
                        gR = tmpA[0];
                        gG = tmpA[1];
                        gB = tmpA[2];
                    }
                }

                if (uSat != 1.0f) {
                    float luma = gR * 0.2126f + gG * 0.7152f + gB * 0.0722f;
                    gR = Math.max(0f, mix(luma, gR, uSat));
                    gG = Math.max(0f, mix(luma, gG, uSat));
                    gB = Math.max(0f, mix(luma, gB, uSat));
                }

                // Top reflection
                float topAmt = (1.0f - smoothstep(-0.05f, 0.75f, ny)) * (1.0f - nx * 0.12f) * uTopRefl * 0.6f + uTopBase;
                gR *= dim(1.0f - topAmt);
                gG *= dim(1.0f - topAmt);
                gB *= dim(1.0f - 0.72f * topAmt);

                // Frosted resting tint mix
                if (uFrost > 0f) {
                    gR = mix(gR, tintR, uFrost);
                    gG = mix(gG, tintG, uFrost);
                    gB = mix(gB, tintB, uFrost);
                }

                // Inner shading
                float up = clamp(-dirY, 0f, 1f);
                float right = clamp(dirX, 0f, 1f);
                float leftDir = clamp(-dirX, 0f, 1f);
                float down = clamp(dirY, 0f, 1f);

                float innerBand = smoothstep(bevelDu * -0.19f, bevelDu * -0.024f, dist);
                float innerDark = dim(1.0f - innerBand * (up + leftDir * 0.6f + right * 0.3f + down * 0.15f) * uInner * 2.2f);
                gR *= innerDark;
                gG *= innerDark;
                gB *= innerDark;

                float deepBand = smoothstep(bevelDu * -0.73f, bevelDu * -0.13f, dist);
                float deepDark = dim(1.0f - deepBand * leftDir * uInner * 2.0f);
                gR *= deepDark;
                gG *= deepDark;
                gB *= deepDark;

                float rhx = (dist + bevelDu * 0.45f) / (bevelDu * 0.26f);
                float ring = (float) Math.exp(-rhx * rhx);
                float ringDark = dim(1.0f - ring * (right * 0.9f + up * 0.5f + leftDir * 0.4f + down * 0.3f) * uInner * 1.5f);
                gR *= ringDark;
                gG *= ringDark;
                gB *= ringDark;

                // Rim light + Fresnel + surrounding mirror
                float fresnel = (float) Math.pow(clamp(1.0f - normZ, 0f, 1f), 6.0f);
                float rimLine = 1.0f - smoothstep(0f, rimW * 1.6f, Math.abs(dist + rimW * 1.8f));
                float lyRatio = ly / 30.0f;
                float fall = (float) Math.exp(-lyRatio * lyRatio);
                float studio = right * right * fall * 0.9f + down * down * 0.2f + leftDir * leftDir * 0.55f;
                float lightCos = dirX * lightDirX + dirY * lightDirY;
                float facing = clamp(lightCos, 0f, 1f);
                float away = clamp(-lightCos, 0f, 1f);
                float aimed = facing * facing * 0.9f + away * away * 0.55f;
                float lean = uLightMix * 0.4f;
                float rimDir = mix(studio, aimed, lean);
                float front = mix(right, facing, lean);
                float back = mix(leftDir, away, lean);

                float into = clamp(-dist / mirrorDeep, 0f, 1f);
                boolean mirrors = (mirrorStr + mirrorBandStr) > 0f && into < 1.0f;
                float seenR = 0f, seenG = 0f, seenB = 0f;
                float underR = surfR, underG = surfG, underB = surfB;

                if (mirrors) {
                    float look = reachedDu * (1.0f - into);
                    float rimAtX = px - dirX * dist;
                    float rimAtY = py - dirY * dist;
                    float acrossX = -dirY * reachedDu * 0.7f;
                    float acrossY = dirX * reachedDu * 0.7f;
                    float aroundLod = (float) (Math.log(Math.max(reachedDu * aroundScale, 1.0f)) / LOG2);
                    underR = 0f;
                    underG = 0f;
                    underB = 0f;
                    for (int i = 0; i < 3; i++) {
                        float ahead = look * (0.4f + 0.3f * i);
                        float wt = seenWeights[i];
                        float atX = rimAtX + dirX * ahead;
                        float atY = rimAtY + dirY * ahead;
                        sampleAroundPatch(mip, atX, atY, acrossX, acrossY, cropLeftDu, cropTopDu, invCropW, invCropH, aroundLod, tmpA, tmpB);
                        seenR += tmpA[0] * wt;
                        seenG += tmpA[1] * wt;
                        seenB += tmpA[2] * wt;

                        float backDist = Math.min(ahead, insideLim);
                        float belX = rimAtX - dirX * backDist;
                        float belY = rimAtY - dirY * backDist;
                        sampleAroundPatch(mip, belX, belY, acrossX, acrossY, cropLeftDu, cropTopDu, invCropW, invCropH, aroundLod, tmpA, tmpB);
                        underR += tmpA[0] * wt;
                        underG += tmpA[1] * wt;
                        underB += tmpA[2] * wt;
                    }
                    float maxLie = Math.max(Math.abs(underR - surfR), Math.max(Math.abs(underG - surfG), Math.abs(underB - surfB)));
                    float underMix = smoothstep(0.08f, 0.24f, maxLie);
                    underR = mix(surfR, underR, underMix);
                    underG = mix(surfG, underG, underMix);
                    underB = mix(surfB, underB, underMix);
                }

                float seenMax = Math.max(seenR, Math.max(seenG, seenB));
                float bMix = smoothstep(0.08f, 0.5f, seenMax) * bounceTint;
                float invSeenMax = 1.0f / Math.max(seenMax, 1e-3f);
                float bounceR = mix(1.0f, seenR * invSeenMax, bMix);
                float bounceG = mix(1.0f, seenG * invSeenMax, bMix);
                float bounceB = mix(1.0f, seenB * invSeenMax, bMix);

                float dMix = down * 0.6f;
                float bkMix = back * 0.85f;
                float rimColR = mix(mix(1.0f, bounceR, dMix), bounceR * bounceMul, bkMix);
                float rimColG = mix(mix(1.0f, bounceG, dMix), bounceG * bounceMul, bkMix);
                float rimColB = mix(mix(1.0f, bounceB, dMix), bounceB * bounceMul, bkMix);

                float rimIntensity = rimLine * rimDir * uRim + (uRim > 0.001f ? fresnel * front * uFresnel : 0f);
                gR += rimColR * rimIntensity;
                gG += rimColG * rimIntensity;
                gB += rimColB * rimIntensity;

                if (mirrors) {
                    float diffR = (seenR - underR) * seenGain;
                    float diffG = (seenG - underG) * seenGain;
                    float diffB = (seenB - underB) * seenGain;
                    float much = Math.max(Math.abs(diffR), Math.max(Math.abs(diffG), Math.abs(diffB)));
                    float invMuch = 1.0f / Math.max(much, 1e-4f);
                    float hueR = diffR * invMuch;
                    float hueG = diffG * invMuch;
                    float hueB = diffB * invMuch;
                    much = Math.min(much, 1.0f);

                    float band = (1.0f - into) * mirrorBandStr * smoothstep(0f, rimW * 1.8f, -dist);
                    float mirror = Math.min(Math.max(rimLine * mirrorStr, band), 1.0f) * much;
                    if (mirror > 0f) {
                        gR *= 1.0f - Math.max(-hueR, 0f) * mirror * mirrorDim;
                        gG *= 1.0f - Math.max(-hueG, 0f) * mirror * mirrorDim;
                        gB *= 1.0f - Math.max(-hueB, 0f) * mirror * mirrorDim;

                        gR += Math.max(clamp(underR + hueR, 0f, 1f) - gR, 0f) * mirror;
                        gG += Math.max(clamp(underG + hueG, 0f, 1f) - gG, 0f) * mirror;
                        gB += Math.max(clamp(underB + hueB, 0f, 1f) - gB, 0f) * mirror;
                    }
                }

                // Press glow luminance lift
                if (glowAmount > 0f) {
                    float gdx = (lx - glowXDu) / glowRad;
                    float gdy = (ly - glowYDu) / glowRad;
                    float glowHere = glowAmount * (float) Math.exp(-(gdx * gdx + gdy * gdy));
                    float glassL = Math.max(gR * 0.2126f + gG * 0.7152f + gB * 0.0722f, 1e-4f);
                    float lift = (float) Math.pow(glassL, 1.0f / (1.0f + glowHere)) / glassL;
                    gR *= lift;
                    gG *= lift;
                    gB *= lift;
                }

                // Warm bottom caustic
                float caus = smoothstep(0.72f, 0.98f, depth) * down * uCaustic;
                gR += caus;
                gG += 0.92f * caus;
                gB += 0.86f * caus;

                // Inner border line
                if (lineAlpha > 0f) {
                    float bMixAmt = smoothstep(-borderWidthDu - aa, -borderWidthDu + aa, dist) * lineAlpha;
                    gR = mix(gR, bdrR, bMixAmt);
                    gG = mix(gG, bdrG, bMixAmt);
                    gB = mix(gB, bdrB, bMixAmt);
                }

                // Outer hairline outline
                if (outlineWidthDu > 0f && outA > 0f) {
                    float oMixAmt = smoothstep(-outlineWidthDu - aa, -outlineWidthDu + aa, dist) * outA;
                    gR = mix(gR, outR, oMixAmt);
                    gG = mix(gG, outG, oMixAmt);
                    gB = mix(gB, outB, oMixAmt);
                }

                // Glisse bezel rim shine
                if (uBezelShine > 0f) {
                    float toLight = Math.abs(dirX + dirY);
                    float along = Math.max(-dist, 0f) / (1.22f * cssPxPerDu * (float) Math.sqrt(Math.max(1.0f, toLight)));
                    if (along < 1.0f) {
                        float shine = uBezelShine * (float) Math.pow(Math.min(1.0f, toLight), 1.5f)
                                * (1.0f - (float) Math.pow(along, 1.5f));
                        gR = mix(gR, 1.0f, shine);
                        gG = mix(gG, 1.0f, shine);
                        gB = mix(gB, 1.0f, shine);
                    }
                }

                int ri = clampInt((int) (clamp(gR, 0f, 1f) * 255f + 0.5f), 0, 255);
                int gi = clampInt((int) (clamp(gG, 0f, 1f) * 255f + 0.5f), 0, 255);
                int bi = clampInt((int) (clamp(gB, 0f, 1f) * 255f + 0.5f), 0, 255);
                outPx[rowOff + x] = 0xFF000000 | (ri << 16) | (gi << 8) | bi;
            }
        }

        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        out.setPixels(outPx, 0, outW, 0, 0, outW, outH);
        return out;
    }

    private static void sampleBack(MipPyramid mip, float dx, float dy,
                                   float cropLeftDu, float cropTopDu,
                                   float invCropW, float invCropH,
                                   float lod, float[] outRgb) {
        float u = clamp((dx - cropLeftDu) * invCropW, 0.0005f, 0.9995f);
        float v = clamp((dy - cropTopDu) * invCropH, 0.0005f, 0.9995f);
        mip.sampleLod(u, v, lod, outRgb);
    }

    private static void sampleBent(MipPyramid mip, float atX, float atY,
                                   float bendX, float bendY, float split, float lod,
                                   float cropLeftDu, float cropTopDu,
                                   float invCropW, float invCropH,
                                   float[] outRgb, float[] scratch) {
        sampleBack(mip, atX + bendX * (1.0f + split), atY + bendY * (1.0f + split),
                cropLeftDu, cropTopDu, invCropW, invCropH, lod, scratch);
        outRgb[0] = scratch[0];
        sampleBack(mip, atX + bendX, atY + bendY,
                cropLeftDu, cropTopDu, invCropW, invCropH, lod, scratch);
        outRgb[1] = scratch[1];
        sampleBack(mip, atX + bendX * (1.0f - split), atY + bendY * (1.0f - split),
                cropLeftDu, cropTopDu, invCropW, invCropH, lod, scratch);
        outRgb[2] = scratch[2];
    }

    private static void frostedCpu(MipPyramid mip, float px, float py, float sigma,
                                   float unit, float cropLeftDu, float cropTopDu,
                                   float invCropW, float invCropH, float backSkip, float[] outRgb) {
        float lod = Math.max((float) (Math.log(Math.max(sigma * 0.8f * unit, 1e-4f)) / LOG2) - 0.5f, 0f);
        float adjLod = Math.max(lod - backSkip, 0f);
        float sumR = 0f, sumG = 0f, sumB = 0f, total = 0f;
        float invTwoSigSq = -0.5f / Math.max(sigma * sigma, 1e-4f);
        for (int i = 0; i < CPU_FROST_TAPS; i++) {
            float f = i + 0.5f;
            float r = (float) Math.sqrt(f / CPU_FROST_TAPS) * 2.5f * sigma;
            float a = f * GOLDEN_ANGLE;
            float w = (float) Math.exp(r * r * invTwoSigSq);
            sampleBack(mip, px + r * (float) Math.cos(a), py + r * (float) Math.sin(a),
                    cropLeftDu, cropTopDu, invCropW, invCropH, adjLod, outRgb);
            sumR += outRgb[0] * w;
            sumG += outRgb[1] * w;
            sumB += outRgb[2] * w;
            total += w;
        }
        float inv = 1.0f / Math.max(total, 1e-4f);
        outRgb[0] = sumR * inv;
        outRgb[1] = sumG * inv;
        outRgb[2] = sumB * inv;
    }

    private static void frostedRadialCpu(MipPyramid mip, float qx, float qy, float dq,
                                         float hx, float hy, float radiusDu,
                                         float radialDenom, float bendCurve, float cssPxPerDu,
                                         float radialX, float radialY, float cx, float cy,
                                         float sigma, float unit,
                                         float cropLeftDu, float cropTopDu,
                                         float invCropW, float invCropH, float backSkip,
                                         float[] outRgb) {
        float lod = Math.max((float) (Math.log(Math.max(sigma * 0.8f * unit, 1e-4f)) / LOG2) - 0.5f, 0f);
        float adjLod = Math.max(lod - backSkip, 0f);
        float sumR = 0f, sumG = 0f, sumB = 0f, total = 0f;
        float invTwoSigSq = -0.5f / Math.max(sigma * sigma, 1e-4f);
        for (int i = 0; i < CPU_FROST_TAPS; i++) {
            float f = i + 0.5f;
            float r = (float) Math.sqrt(f / CPU_FROST_TAPS) * 2.5f * sigma;
            float a = f * GOLDEN_ANGLE;
            float tx = qx + r * (float) Math.cos(a);
            float ty = qy + r * (float) Math.sin(a);
            float dt = roundRect(tx, ty, hx, hy, radiusDu);
            if (dt > 0f) continue;
            float ratio = clamp(1.0f - Math.abs(dt) / radialDenom, 0f, 1f);
            float rk = (float) Math.pow(ratio, bendCurve) * smoothstep(1.5f * cssPxPerDu, -0.5f * cssPxPerDu, dt);
            float tLen = Math.max((float) Math.hypot(tx, ty), 1e-4f);
            float bx = -(tx / tLen) * rk * radialX;
            float by = -(ty / tLen) * rk * radialY;
            float w = (float) Math.exp(r * r * invTwoSigSq);
            sampleBack(mip, cx + tx + bx, cy + ty + by,
                    cropLeftDu, cropTopDu, invCropW, invCropH, adjLod, outRgb);
            sumR += outRgb[0] * w;
            sumG += outRgb[1] * w;
            sumB += outRgb[2] * w;
            total += w;
        }
        if (total > 1e-4f) {
            float inv = 1.0f / total;
            outRgb[0] = sumR * inv;
            outRgb[1] = sumG * inv;
            outRgb[2] = sumB * inv;
        } else {
            float ratio = clamp(1.0f - Math.abs(dq) / radialDenom, 0f, 1f);
            float rk = (float) Math.pow(ratio, bendCurve) * smoothstep(1.5f * cssPxPerDu, -0.5f * cssPxPerDu, dq);
            float qLen = Math.max((float) Math.hypot(qx, qy), 1e-4f);
            sampleBack(mip, cx + qx - (qx / qLen) * rk * radialX, cy + qy - (qy / qLen) * rk * radialY,
                    cropLeftDu, cropTopDu, invCropW, invCropH, adjLod, outRgb);
        }
    }

    private static void sampleAroundPatch(MipPyramid mip, float dx, float dy,
                                          float acrossX, float acrossY,
                                          float cropLeftDu, float cropTopDu,
                                          float invCropW, float invCropH,
                                          float lod, float[] outRgb, float[] scratch) {
        float u0 = clamp((dx - cropLeftDu) * invCropW, 0.002f, 0.998f);
        float v0 = clamp((dy - cropTopDu) * invCropH, 0.002f, 0.998f);
        mip.sampleLod(u0, v0, lod, scratch);
        float rAcc = scratch[0] * 0.4f;
        float gAcc = scratch[1] * 0.4f;
        float bAcc = scratch[2] * 0.4f;

        float u1 = clamp((dx + acrossX - cropLeftDu) * invCropW, 0.002f, 0.998f);
        float v1 = clamp((dy + acrossY - cropTopDu) * invCropH, 0.002f, 0.998f);
        mip.sampleLod(u1, v1, lod, scratch);
        rAcc += scratch[0] * 0.3f;
        gAcc += scratch[1] * 0.3f;
        bAcc += scratch[2] * 0.3f;

        float u2 = clamp((dx - acrossX - cropLeftDu) * invCropW, 0.002f, 0.998f);
        float v2 = clamp((dy - acrossY - cropTopDu) * invCropH, 0.002f, 0.998f);
        mip.sampleLod(u2, v2, lod, scratch);
        outRgb[0] = rAcc + scratch[0] * 0.3f;
        outRgb[1] = gAcc + scratch[1] * 0.3f;
        outRgb[2] = bAcc + scratch[2] * 0.3f;
    }

    private static float roundRect(float px, float py, float hx, float hy, float r) {
        float qx = Math.abs(px) - hx + r;
        float qy = Math.abs(py) - hy + r;
        float ax = qx > 0f ? qx : 0f;
        float ay = qy > 0f ? qy : 0f;
        float maxQ = qx > qy ? qx : qy;
        return (float) Math.sqrt(ax * ax + ay * ay) + (maxQ < 0f ? maxQ : 0f) - r;
    }

    private static float height(float px, float py, float hx, float hy, float r, float bevel) {
        float d = roundRect(px, py, hx, hy, r);
        float u = clamp(-d / bevel, 0f, 1f);
        float t = (float) Math.pow(u, 1.0f / 1.4f);
        float om = 1.0f - t;
        return (float) Math.sqrt(Math.max(0f, 1.0f - om * om));
    }

    private static float dim(float k) {
        return (float) Math.pow(clamp(k, 0f, 1f), 1.0f / 2.2f);
    }

    private static float smoothstep(float e0, float e1, float x) {
        float t = clamp((x - e0) / (e1 - e0), 0f, 1f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** Lightweight box-downsampled mipmap pyramid for fast trilinear CPU backdrop sampling. */
    private static final class MipPyramid {
        private static final int MAX_LEVELS = 6;
        private final int[][] levels;
        private final int[] widths;
        private final int[] heights;
        private final int count;
        private final float[] scratch = new float[3];

        MipPyramid(int[] basePixels, int w, int h) {
            int[][] tmpL = new int[MAX_LEVELS][];
            int[] tmpW = new int[MAX_LEVELS];
            int[] tmpH = new int[MAX_LEVELS];
            tmpL[0] = basePixels;
            tmpW[0] = w;
            tmpH[0] = h;
            int n = 1;
            int cw = w, ch = h;
            int[] prev = basePixels;
            while (n < MAX_LEVELS && (cw > 2 || ch > 2)) {
                int nw = Math.max(1, cw >> 1);
                int nh = Math.max(1, ch >> 1);
                int[] next = new int[nw * nh];
                for (int y = 0; y < nh; y++) {
                    int sy0 = Math.min(ch - 1, y << 1);
                    int sy1 = Math.min(ch - 1, sy0 + 1);
                    int row0 = sy0 * cw;
                    int row1 = sy1 * cw;
                    int dstRow = y * nw;
                    for (int x = 0; x < nw; x++) {
                        int sx0 = Math.min(cw - 1, x << 1);
                        int sx1 = Math.min(cw - 1, sx0 + 1);
                        int p00 = prev[row0 + sx0];
                        int p10 = prev[row0 + sx1];
                        int p01 = prev[row1 + sx0];
                        int p11 = prev[row1 + sx1];
                        int r = (((p00 >> 16) & 0xFF) + ((p10 >> 16) & 0xFF)
                                + ((p01 >> 16) & 0xFF) + ((p11 >> 16) & 0xFF) + 2) >> 2;
                        int g = (((p00 >> 8) & 0xFF) + ((p10 >> 8) & 0xFF)
                                + ((p01 >> 8) & 0xFF) + ((p11 >> 8) & 0xFF) + 2) >> 2;
                        int b = ((p00 & 0xFF) + (p10 & 0xFF) + (p01 & 0xFF) + (p11 & 0xFF) + 2) >> 2;
                        next[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                    }
                }
                tmpL[n] = next;
                tmpW[n] = nw;
                tmpH[n] = nh;
                prev = next;
                cw = nw;
                ch = nh;
                n++;
            }
            levels = tmpL;
            widths = tmpW;
            heights = tmpH;
            count = n;
        }

        void sampleLod(float u, float v, float lod, float[] outRgb) {
            float clamped = lod < 0f ? 0f : (lod > count - 1 ? count - 1 : lod);
            int l0 = (int) clamped;
            int l1 = l0 + 1 < count ? l0 + 1 : l0;
            float frac = clamped - l0;
            sampleBilinear(l0, u, v, outRgb);
            if (frac > 0.02f && l1 != l0) {
                sampleBilinear(l1, u, v, scratch);
                outRgb[0] += (scratch[0] - outRgb[0]) * frac;
                outRgb[1] += (scratch[1] - outRgb[1]) * frac;
                outRgb[2] += (scratch[2] - outRgb[2]) * frac;
            }
        }

        private void sampleBilinear(int lvl, float u, float v, float[] outRgb) {
            int w = widths[lvl];
            int h = heights[lvl];
            int[] buf = levels[lvl];
            float fx = u * w - 0.5f;
            float fy = v * h - 0.5f;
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

            final float inv255 = 1.0f / 255.0f;
            outRgb[0] = (((p00 >> 16) & 0xFF) * w00 + ((p10 >> 16) & 0xFF) * w10
                    + ((p01 >> 16) & 0xFF) * w01 + ((p11 >> 16) & 0xFF) * w11) * inv255;
            outRgb[1] = (((p00 >> 8) & 0xFF) * w00 + ((p10 >> 8) & 0xFF) * w10
                    + ((p01 >> 8) & 0xFF) * w01 + ((p11 >> 8) & 0xFF) * w11) * inv255;
            outRgb[2] = ((p00 & 0xFF) * w00 + (p10 & 0xFF) * w10
                    + (p01 & 0xFF) * w01 + (p11 & 0xFF) * w11) * inv255;
        }
    }

    private LiquidGlass() {}
}
