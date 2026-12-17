package com.halo.tvhome;

/**
 * Immutable optical descriptor for Liquid Glass surfaces, calibrated to
 * bilalgursen/liquid-glass (engine.ts, glass-layer.tsx, glass-card.tsx).
 */
final class GlassOptics {

    enum BendMode {
        EDGE,
        BEZEL,
        RADIAL
    }

    final BendMode bendMode;
    final float refraction;
    final float bendDepth;
    final float bendCurve;
    final float dispersion;
    final float magnify;
    final float zoom;
    final float rimShine;
    final float frost;
    final float blurPx;
    final float frostMix;
    final float frostEdge;
    final float saturation;
    final float clearBlur;
    final float clearBlurEdge;
    final float lightStrength;
    final float rim;
    final float rimWidth;
    final float bevel;
    final float fresnel;
    final float inner;
    final float reflection;
    final float caustic;
    final float mirror;
    final int tintColor;
    final int surfaceColor;
    final int borderColor;
    final float borderAlpha;
    final float borderWidthPx;
    final int outlineColor;
    final float outlineAlpha;
    final float outlineWidthPx;
    final float lightDirX;
    final float lightDirY;
    final float lightMix;
    final float glowX;
    final float glowY;
    final float glowRadius;
    final float glowAmount;
    final boolean clearPill;

    private GlassOptics(Builder b) {
        this.bendMode = b.bendMode;
        this.refraction = b.refraction;
        this.bendDepth = b.bendDepth;
        this.bendCurve = b.bendCurve;
        this.dispersion = b.dispersion;
        this.magnify = b.magnify;
        this.zoom = b.zoom;
        this.rimShine = b.rimShine;
        this.frost = b.frost;
        this.blurPx = b.blurPx;
        this.frostMix = b.frostMix;
        this.frostEdge = b.frostEdge;
        this.saturation = b.saturation;
        this.clearBlur = b.clearBlur;
        this.clearBlurEdge = b.clearBlurEdge;
        this.lightStrength = b.lightStrength;
        this.rim = b.rim;
        this.rimWidth = b.rimWidth;
        this.bevel = b.bevel;
        this.fresnel = b.fresnel;
        this.inner = b.inner;
        this.reflection = b.reflection;
        this.caustic = b.caustic;
        this.mirror = b.mirror;
        this.tintColor = b.tintColor;
        this.surfaceColor = b.surfaceColor;
        this.borderColor = b.borderColor;
        this.borderAlpha = b.borderAlpha;
        this.borderWidthPx = b.borderWidthPx;
        this.outlineColor = b.outlineColor;
        this.outlineAlpha = b.outlineAlpha;
        this.outlineWidthPx = b.outlineWidthPx;
        this.lightDirX = b.lightDirX;
        this.lightDirY = b.lightDirY;
        this.lightMix = b.lightMix;
        this.glowX = b.glowX;
        this.glowY = b.glowY;
        this.glowRadius = b.glowRadius;
        this.glowAmount = b.glowAmount;
        this.clearPill = b.clearPill;
    }

    Builder toBuilder() {
        return new Builder(this);
    }

    /** Stable hash of every field that affects a baked optical surface (for result caching). */
    long signature() {
        long h = 0x9E3779B97F4A7C15L;
        h = mix(h, bendMode != null ? bendMode.ordinal() + 1 : 0);
        h = mix(h, Float.floatToIntBits(refraction));
        h = mix(h, Float.floatToIntBits(bendDepth));
        h = mix(h, Float.floatToIntBits(bendCurve));
        h = mix(h, Float.floatToIntBits(dispersion));
        h = mix(h, Float.floatToIntBits(magnify));
        h = mix(h, Float.floatToIntBits(zoom));
        h = mix(h, Float.floatToIntBits(rimShine));
        h = mix(h, Float.floatToIntBits(frost));
        h = mix(h, Float.floatToIntBits(blurPx));
        h = mix(h, Float.floatToIntBits(frostMix));
        h = mix(h, Float.floatToIntBits(frostEdge));
        h = mix(h, Float.floatToIntBits(saturation));
        h = mix(h, Float.floatToIntBits(clearBlur));
        h = mix(h, Float.floatToIntBits(clearBlurEdge));
        h = mix(h, Float.floatToIntBits(lightStrength));
        h = mix(h, Float.floatToIntBits(rim));
        h = mix(h, Float.floatToIntBits(rimWidth));
        h = mix(h, Float.floatToIntBits(bevel));
        h = mix(h, Float.floatToIntBits(fresnel));
        h = mix(h, Float.floatToIntBits(inner));
        h = mix(h, Float.floatToIntBits(reflection));
        h = mix(h, Float.floatToIntBits(caustic));
        h = mix(h, Float.floatToIntBits(mirror));
        h = mix(h, tintColor);
        h = mix(h, surfaceColor);
        h = mix(h, borderColor);
        h = mix(h, Float.floatToIntBits(borderAlpha));
        h = mix(h, Float.floatToIntBits(borderWidthPx));
        h = mix(h, outlineColor);
        h = mix(h, Float.floatToIntBits(outlineAlpha));
        h = mix(h, Float.floatToIntBits(outlineWidthPx));
        h = mix(h, Float.floatToIntBits(lightDirX));
        h = mix(h, Float.floatToIntBits(lightDirY));
        h = mix(h, Float.floatToIntBits(lightMix));
        h = mix(h, Float.floatToIntBits(glowX));
        h = mix(h, Float.floatToIntBits(glowY));
        h = mix(h, Float.floatToIntBits(glowRadius));
        h = mix(h, Float.floatToIntBits(glowAmount));
        h = mix(h, clearPill ? 1 : 0);
        return h;
    }

    private static long mix(long h, int v) {
        return (h ^ (v & 0xFFFFFFFFL)) * 0x9E3779B185EBCA87L;
    }

    static final class Builder {
        private BendMode bendMode = BendMode.EDGE;
        private float refraction = 1f;
        private float bendDepth = 1f;
        private float bendCurve = 1.6f;
        private float dispersion = 0.12f;
        private float magnify = 0f;
        private float zoom = 1f;
        private float rimShine = 0f;
        private float frost = 0f;
        private float blurPx = 0f;
        private float frostMix = 1f;
        private float frostEdge = 1f;
        private float saturation = 1.5f;
        private float clearBlur = 0.35f;
        private float clearBlurEdge = 2.2f;
        private float lightStrength = 1f;
        private float rim = 1f;
        private float rimWidth = 1f;
        private float bevel = 1f;
        private float fresnel = 1f;
        private float inner = 1f;
        private float reflection = 1f;
        private float caustic = 1f;
        private float mirror = 1f;
        private int tintColor = 0x17181C;
        private int surfaceColor = 0x17181C;
        private int borderColor = 0xFFFFFF;
        private float borderAlpha = 0.45f;
        private float borderWidthPx = 0.95f * Ui.density;
        private int outlineColor = 0x000000;
        private float outlineAlpha = 0.17f;
        private float outlineWidthPx = 0.5f * Ui.density;
        private float lightDirX = -0.60f;
        private float lightDirY = -0.80f;
        private float lightMix = 0.35f;
        private float glowX = 0f;
        private float glowY = 0f;
        private float glowRadius = 0f;
        private float glowAmount = 0f;
        private boolean clearPill = false;

        Builder() {}

        private Builder(GlassOptics o) {
            this.bendMode = o.bendMode;
            this.refraction = o.refraction;
            this.bendDepth = o.bendDepth;
            this.bendCurve = o.bendCurve;
            this.dispersion = o.dispersion;
            this.magnify = o.magnify;
            this.zoom = o.zoom;
            this.rimShine = o.rimShine;
            this.frost = o.frost;
            this.blurPx = o.blurPx;
            this.frostMix = o.frostMix;
            this.frostEdge = o.frostEdge;
            this.saturation = o.saturation;
            this.clearBlur = o.clearBlur;
            this.clearBlurEdge = o.clearBlurEdge;
            this.lightStrength = o.lightStrength;
            this.rim = o.rim;
            this.rimWidth = o.rimWidth;
            this.bevel = o.bevel;
            this.fresnel = o.fresnel;
            this.inner = o.inner;
            this.reflection = o.reflection;
            this.caustic = o.caustic;
            this.mirror = o.mirror;
            this.tintColor = o.tintColor;
            this.surfaceColor = o.surfaceColor;
            this.borderColor = o.borderColor;
            this.borderAlpha = o.borderAlpha;
            this.borderWidthPx = o.borderWidthPx;
            this.outlineColor = o.outlineColor;
            this.outlineAlpha = o.outlineAlpha;
            this.outlineWidthPx = o.outlineWidthPx;
            this.lightDirX = o.lightDirX;
            this.lightDirY = o.lightDirY;
            this.lightMix = o.lightMix;
            this.glowX = o.glowX;
            this.glowY = o.glowY;
            this.glowRadius = o.glowRadius;
            this.glowAmount = o.glowAmount;
            this.clearPill = o.clearPill;
        }

        Builder bendMode(BendMode v) { this.bendMode = v != null ? v : BendMode.EDGE; return this; }
        Builder refraction(float v) { this.refraction = v; return this; }
        Builder bendDepth(float v) { this.bendDepth = v; return this; }
        Builder bendCurve(float v) { this.bendCurve = v; return this; }
        Builder dispersion(float v) { this.dispersion = v; return this; }
        Builder magnify(float v) { this.magnify = v; return this; }
        Builder zoom(float v) { this.zoom = v; return this; }
        Builder rimShine(float v) { this.rimShine = v; return this; }
        Builder frost(float v) { this.frost = v; return this; }
        Builder blurPx(float v) { this.blurPx = v; return this; }
        Builder frostMix(float v) { this.frostMix = v; return this; }
        Builder frostEdge(float v) { this.frostEdge = v; return this; }
        Builder saturation(float v) { this.saturation = v; return this; }
        Builder clearBlur(float v) { this.clearBlur = v; return this; }
        Builder clearBlurEdge(float v) { this.clearBlurEdge = v; return this; }
        Builder lightStrength(float v) { this.lightStrength = v; return this; }
        Builder rim(float v) { this.rim = v; return this; }
        Builder rimWidth(float v) { this.rimWidth = v; return this; }
        Builder bevel(float v) { this.bevel = v; return this; }
        Builder fresnel(float v) { this.fresnel = v; return this; }
        Builder inner(float v) { this.inner = v; return this; }
        Builder reflection(float v) { this.reflection = v; return this; }
        Builder caustic(float v) { this.caustic = v; return this; }
        Builder mirror(float v) { this.mirror = v; return this; }
        Builder tintColor(int v) { this.tintColor = v; return this; }
        Builder surfaceColor(int v) { this.surfaceColor = v; return this; }
        Builder borderColor(int v) { this.borderColor = v; return this; }
        Builder borderAlpha(float v) { this.borderAlpha = v; return this; }
        Builder borderWidthPx(float v) { this.borderWidthPx = v; return this; }
        Builder outlineColor(int v) { this.outlineColor = v; return this; }
        Builder outlineAlpha(float v) { this.outlineAlpha = v; return this; }
        Builder outlineWidthPx(float v) { this.outlineWidthPx = v; return this; }
        Builder lightDirX(float v) { this.lightDirX = v; return this; }
        Builder lightDirY(float v) { this.lightDirY = v; return this; }
        Builder lightMix(float v) { this.lightMix = v; return this; }
        Builder glowX(float v) { this.glowX = v; return this; }
        Builder glowY(float v) { this.glowY = v; return this; }
        Builder glowRadius(float v) { this.glowRadius = v; return this; }
        Builder glowAmount(float v) { this.glowAmount = v; return this; }
        Builder clearPill(boolean v) { this.clearPill = v; return this; }

        GlassOptics build() {
            return new GlassOptics(this);
        }
    }

    private static int clampStep(int clarity) {
        return clarity < 1 ? 1 : (clarity > 5 ? 5 : clarity);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    static GlassOptics clearPill(int clarity, boolean dispersion, boolean mirror) {
        int step = clampStep(clarity);
        float t = (step - 1) / 4f;
        BendMode mode = GlassConfig.bendMode();
        Builder b = new Builder()
                .bendMode(mode)
                .clearPill(true)
                .frost(lerp(0.10f, 0.04f, t))
                .blurPx(0f)
                .saturation(GlassConfig.saturation(step))
                .clearBlur(lerp(0.25f, 0.05f, t))
                .clearBlurEdge(lerp(1.6f, 1.0f, t))
                .rim(1.15f)
                .fresnel(1.2f)
                .inner(0.95f)
                .reflection(0.85f)
                .caustic(1.1f)
                .mirror(mirror ? 1.0f : 0f)
                .tintColor(0x181C28)
                .borderColor(0xFFFFFF)
                .borderAlpha(0.38f);

        if (mode == BendMode.BEZEL) {
            b.refraction(2.0f)
                    .bendDepth(0.42f)
                    .dispersion(dispersion ? 0.65f : 0f)
                    .rimShine(0.72f);
        } else if (mode == BendMode.RADIAL) {
            b.refraction(0.95f)
                    .bendDepth(0.72f)
                    .bendCurve(9.5f)
                    .blurPx(1.2f * (6 - step) / 5f)
                    .dispersion(dispersion ? 0.16f : 0f);
        } else {
            b.refraction(lerp(1.05f, 1.25f, t))
                    .bendCurve(1.6f)
                    .bendDepth(1.0f)
                    .dispersion(dispersion ? lerp(0.18f, 0.28f, t) : 0f);
        }
        return b.build();
    }

    static GlassOptics dock(int clarity, boolean dispersion, boolean mirror) {
        int step = clampStep(clarity);
        float t = (step - 1) / 4f;
        BendMode mode = GlassConfig.bendMode();
        Builder b = new Builder()
                .bendMode(mode)
                .frost(lerp(0.26f, 0.08f, t))
                .blurPx((6 - step) * 1.8f * Ui.density)
                .frostMix(lerp(0.75f, 0.35f, t))
                .saturation(GlassConfig.saturation(step))
                .dispersion(dispersion ? lerp(0.20f, 0.32f, t) : 0f)
                .rim(1.1f)
                .fresnel(1.25f)
                .inner(1.05f)
                .reflection(0.9f)
                .caustic(1.2f)
                .mirror(mirror ? 1.0f : 0f)
                .tintColor(0x181C28)
                .borderColor(0xFFFFFF)
                .borderAlpha(0.42f)
                .outlineAlpha(0.17f);

        if (mode == BendMode.BEZEL) {
            b.refraction(1.85f)
                    .bendDepth(0.42f)
                    .rimShine(0.65f);
        } else if (mode == BendMode.RADIAL) {
            b.refraction(0.95f)
                    .bendDepth(0.70f)
                    .bendCurve(9.0f);
        } else {
            b.refraction(1.0f)
                    .bendDepth(1.0f)
                    .bendCurve(1.6f);
        }
        return b.build();
    }

    static GlassOptics card(int clarity, boolean dispersion, boolean mirror) {
        int step = clampStep(clarity);
        float t = (step - 1) / 4f;
        BendMode mode = GlassConfig.bendMode();
        Builder b = new Builder()
                .bendMode(mode)
                .tintColor(0x282828)
                .borderColor(0xFFFFFF)
                .borderAlpha(0.45f)
                .borderWidthPx(0.95f * Ui.density)
                .outlineColor(0x000000)
                .outlineAlpha(0.17f)
                .outlineWidthPx(0.5f * Ui.density)
                .saturation(1.5f)
                .frost(lerp(0.58f, 0.26f, t))
                .blurPx((6 - step) * 2.2f * Ui.density)
                .dispersion(dispersion ? 0.12f : 0f)
                .rim(0.85f)
                .caustic(0.85f)
                .mirror(mirror ? 0.75f : 0f);

        if (mode == BendMode.RADIAL) {
            b.refraction(0.9f)
                    .bendDepth(0.7f)
                    .bendCurve(12f);
        } else if (mode == BendMode.BEZEL) {
            b.refraction(1.45f)
                    .bendDepth(0.38f)
                    .bendCurve(1.6f)
                    .rimShine(0.45f);
        } else {
            b.refraction(0.9f)
                    .bendDepth(0.75f)
                    .bendCurve(1.8f);
        }
        return b.build();
    }

    static GlassOptics popover(int clarity, boolean dispersion, boolean mirror) {
        int step = clampStep(clarity);
        float t = (step - 1) / 4f;
        BendMode mode = GlassConfig.bendMode();
        Builder b = new Builder()
                .bendMode(mode)
                .frost(lerp(0.46f, 0.18f, t))
                .blurPx((6 - step) * 1.9f * Ui.density)
                .frostMix(lerp(0.82f, 0.48f, t))
                .saturation(GlassConfig.saturation(step))
                .dispersion(dispersion ? 0.16f : 0f)
                .rim(1.0f)
                .inner(1.0f)
                .reflection(0.85f)
                .caustic(1.0f)
                .mirror(mirror ? 0.85f : 0f)
                .tintColor(0x1E2230)
                .borderColor(0xFFFFFF)
                .borderAlpha(0.42f);

        if (mode == BendMode.BEZEL) {
            b.refraction(1.65f)
                    .bendDepth(0.40f)
                    .rimShine(0.55f);
        } else if (mode == BendMode.RADIAL) {
            b.refraction(0.95f)
                    .bendDepth(0.72f)
                    .bendCurve(10f);
        } else {
            b.refraction(1.0f)
                    .bendDepth(0.90f)
                    .bendCurve(1.6f);
        }
        return b.build();
    }

    static GlassOptics sidebar(int clarity, boolean dispersion, boolean mirror) {
        int step = clampStep(clarity);
        float t = (step - 1) / 4f;
        BendMode mode = GlassConfig.bendMode();
        Builder b = new Builder()
                .bendMode(mode)
                .frost(lerp(0.54f, 0.26f, t))
                .blurPx((6 - step) * 2.4f * Ui.density)
                .saturation(GlassConfig.saturation(step))
                .dispersion(dispersion ? 0.12f : 0f)
                .tintColor(0xDCE0EA)
                .surfaceColor(0xD8DCE6)
                .borderColor(0xFFFFFF)
                .borderAlpha(0.50f)
                .mirror(mirror ? 0.65f : 0f)
                .rim(0.9f)
                .caustic(0.75f);

        if (mode == BendMode.BEZEL) {
            b.refraction(1.40f)
                    .bendDepth(0.36f)
                    .rimShine(0.40f);
        } else if (mode == BendMode.RADIAL) {
            b.refraction(0.85f)
                    .bendDepth(0.65f)
                    .bendCurve(10f);
        } else {
            b.refraction(0.85f)
                    .bendDepth(0.80f)
                    .bendCurve(1.8f);
        }
        return b.build();
    }

    static GlassOptics backdrop(int clarity) {
        int step = clampStep(clarity);
        float t = (step - 1) / 4f;
        return new Builder()
                .bendMode(BendMode.EDGE)
                .frost(lerp(0.52f, 0.24f, t))
                .blurPx((6 - step) * 2.8f * Ui.density)
                .refraction(0.25f)
                .dispersion(0f)
                .rim(0f)
                .bevel(0f)
                .fresnel(0f)
                .inner(0f)
                .reflection(0f)
                .caustic(0f)
                .mirror(0f)
                .tintColor(0x0C0E18)
                .borderAlpha(0f)
                .outlineAlpha(0f)
                .build();
    }
}
