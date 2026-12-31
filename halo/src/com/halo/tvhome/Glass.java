package com.halo.tvhome;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.KeyEvent;
import android.view.View;

import java.lang.ref.WeakReference;

/** Shared Liquid Glass-style surfaces: translucent fill, hairline edge, white when focused. */
final class Glass {
    static final ColorStateList FG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xFF000000, 0xFFFFFFFF});
    static final ColorStateList FG_DIM = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xFF000000, 0xD9FFFFFF});
    static final ColorStateList FG_LIGHT_BG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xFF000000, 0xE6141418});
    static final ColorStateList FG_DIM_LIGHT_BG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xFF000000, 0xBF141418});
    static final ColorStateList SUB_DARK_BG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xB3000000, 0xCCFFFFFF});
    static final ColorStateList SUB_LIGHT_BG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xB3000000, 0x99141418});

    private static GradientDrawable grad(float radiusPx, int[] colors) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
        g.setCornerRadius(radiusPx);
        return g;
    }

    private static LiquidGlassDrawable liquidWhite(float radiusDp) {
        return new LiquidGlassDrawable(
                Ui.dp(radiusDp),
                0xF5FFFFFF, 0xE4F2F4FA,
                0xFFFFFFFF, 0x99FFFFFF, 0xCCFFFFFF,
                true, false);
    }

    private static LiquidGlassDrawable settingsWhite(float radiusDp) {
        return settingsWhitePx(Ui.dp(radiusDp));
    }

    static LiquidGlassDrawable settingsWhitePx(float radiusPx) {
        return new LiquidGlassDrawable(
                radiusPx,
                0xFFFFFFFF, 0xFFF2F4FA,
                0xFFFFFFFF, 0xB8FFFFFF, 0xE0FFFFFF,
                true, false);
    }

    static GradientDrawable flat(float radiusDp, int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dp(radiusDp));
        g.setColor(fill);
        g.setStroke(Math.max(1, Ui.dp(0.75f)), 0x33FFFFFF);
        return g;
    }

    /** Translucent gradient base, warm-ivory top sheen, bottom caustic bounce, Fresnel rim, and dark hairline. */
    static Drawable panel(float radiusDp, int fill) {
        int a = Color.alpha(fill);
        int fillTop;
        if (a == 0) {
            fillTop = 0;
        } else {
            int topA = Math.min(255, Math.round(a * 1.08f));
            fillTop = (topA << 24) | (fill & 0x00FFFFFF);
        }
        return new LiquidGlassDrawable(
                Ui.dp(radiusDp),
                fillTop, fill,
                0x78FFFFFF, 0x2CFFFFFF, 0x52FFFFFF,
                true, true);
    }

    /** Pill or circle button background (radiusDp large enough = circle). */
    static Drawable button(float radiusDp, int idleFill) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, liquidWhite(radiusDp));
        s.addState(new int[] {}, panel(radiusDp, idleFill));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    /**
     * Apple-style list highlight: not flat white but a slightly translucent, softly graded
     * liquid white, so the frosted panel still faintly shows through.
     */
    static Drawable softRow(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, liquidWhite(radiusDp));
        s.addState(new int[] {}, new ColorDrawable(0));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    /** Translucent glass platter shown only under a focused glyph button. */
    static Drawable focusPlatter(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        LiquidGlassDrawable on = new LiquidGlassDrawable(
                Ui.dp(radiusDp),
                0x62FFFFFF, 0x34FFFFFF,
                0xB8FFFFFF, 0x42FFFFFF, 0x80FFFFFF,
                true, true);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, new ColorDrawable(0));
        s.setEnterFadeDuration(160);
        s.setExitFadeDuration(140);
        return s;
    }

    /** White text/icons on dark glass, in both states: tvOS 26 focus brightens the glass instead. */
    static final ColorStateList ON_GLASS = ColorStateList.valueOf(0xFFFFFFFF);

    /** tvOS 26 focus on dark glass: luminous frosted fill with a bright specular rim. */
    static GradientDrawable glassLit(float radiusDp) {
        GradientDrawable on = grad(Ui.dp(radiusDp), new int[] {0x94FFFFFF, 0x62FFFFFF});
        on.setStroke(Math.max(1, Ui.dp(1f)), 0xD8FFFFFF);
        return on;
    }

    private static LiquidGlassDrawable glassLitDrawable(float radiusDp) {
        return new LiquidGlassDrawable(
                Ui.dp(radiusDp),
                0x96FFFFFF, 0x5EFFFFFF,
                0xE6FFFFFF, 0x58FFFFFF, 0xA8FFFFFF,
                true, true);
    }

    static Drawable glassButton(float radiusDp, int idleFill) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, glassLitDrawable(radiusDp));
        s.addState(new int[] {}, panel(radiusDp, idleFill));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    static Drawable glassRow(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, glassLitDrawable(radiusDp));
        s.addState(new int[] {}, new ColorDrawable(0));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    /** Layered Liquid Glass card for the Settings UI: crisp bright white on focus. */
    static Drawable settingsCard(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        LiquidGlassDrawable idle = new LiquidGlassDrawable(
                Ui.dp(radiusDp),
                0x5C282828, 0x3E282828,
                0x73FFFFFF, 0x26FFFFFF, 0x4DFFFFFF,
                true, true);
        s.addState(new int[] {android.R.attr.state_focused}, settingsWhite(radiusDp));
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(140);
        s.setExitFadeDuration(140);
        return s;
    }

    /**
     * Clear glass card for the input dock: the idle body carries only a faint wash of the bar's own
     * hue, so the bar shows through and the rim, reflection and caustic define the card. Over a
     * bright bar the wash becomes a deeper shade of that hue to keep white text readable.
     *
     * @param barColor average colour of the bar, from {@link #barColor}
     */
    static Drawable clearCard(float radiusDp, int barColor) {
        int r = Color.red(barColor), g = Color.green(barColor), b = Color.blue(barColor);
        float luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
        int top, bottom;
        if (luma < 0.45f) {
            float k = Math.min(1f, (0.45f - luma) / 0.25f);
            int max = Math.max(r, Math.max(g, b));
            int lit = 0xFFFFFF;
            if (max >= 24) {
                // Halfway between white and the bar's hue at full brightness.
                lit = Color.rgb((255 + r * 255 / max) / 2, (255 + g * 255 / max) / 2,
                        (255 + b * 255 / max) / 2) & 0xFFFFFF;
            }
            top = Math.round(0x26 * k) << 24 | lit;
            bottom = Math.round(0x12 * k) << 24 | lit;
        } else {
            float k = Math.min(1f, (luma - 0.45f) / 0.40f);
            int deep = Color.rgb(Math.round(r * 0.35f), Math.round(g * 0.35f),
                    Math.round(b * 0.35f)) & 0xFFFFFF;
            top = Math.round(0xA0 * k) << 24 | deep;
            bottom = Math.round(0xB0 * k) << 24 | deep;
        }
        LiquidGlassDrawable idle = new LiquidGlassDrawable(
                Ui.dp(radiusDp),
                top, bottom,
                0xA6FFFFFF, 0x38FFFFFF, 0x73FFFFFF,
                true, true);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, settingsWhite(radiusDp));
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(140);
        s.setExitFadeDuration(140);
        return s;
    }

    /**
     * Samples every {@code (pxs[x], pys[y])} coordinate from {@code bmp} via row-by-row bulk
     * {@link Bitmap#getPixels} reads and stores the summed R, G, B channels into {@code rgbSum[0..2]}.
     */
    private static void sampleGridRgbSum(Bitmap bmp, int[] pxs, int[] pys, int[] rgbSum) {
        final int cols = pxs.length;
        final int rows = pys.length;
        final int bw = bmp.getWidth();
        final int bh = bmp.getHeight();
        int minPx = bw - 1, maxPx = 0;
        for (int x = 0; x < cols; x++) {
            int px = Math.max(0, Math.min(bw - 1, pxs[x]));
            pxs[x] = px;
            if (px < minPx) minPx = px;
            if (px > maxPx) maxPx = px;
        }
        final int spanW = maxPx - minPx + 1;
        final int[] rowBuf = new int[spanW];
        int r = 0, g = 0, b = 0;
        int prevPy = -1;
        for (int y = 0; y < rows; y++) {
            int py = Math.max(0, Math.min(bh - 1, pys[y]));
            if (py != prevPy) {
                bmp.getPixels(rowBuf, 0, spanW, minPx, py, spanW, 1);
                prevPy = py;
            }
            for (int x = 0; x < cols; x++) {
                int c = rowBuf[pxs[x] - minPx];
                r += Color.red(c);
                g += Color.green(c);
                b += Color.blue(c);
            }
        }
        rgbSum[0] = r;
        rgbSum[1] = g;
        rgbSum[2] = b;
    }

    /**
     * Average colour of a {@link FrostDock} at the given screen rect, including the dock tint.
     * Reads a sparse grid of pixels; call when the frost or layout changes, never while drawing.
     */
    static int barColor(Bitmap frost, int left, int top, int width, int height) {
        if (frost == null || frost.isRecycled()) return 0xFF000000;
        final int fw = frost.getWidth(), fh = frost.getHeight();
        if (fw <= 0 || fh <= 0) return 0xFF000000;
        final int cols = 16, rows = 4;
        final int[] pxs = new int[cols];
        final int[] pys = new int[rows];
        for (int x = 0; x < cols; x++) {
            int px = left + width * (2 * x + 1) / (2 * cols);
            pxs[x] = Math.max(0, Math.min(fw - 1, px));
        }
        for (int y = 0; y < rows; y++) {
            int py = top + height * (2 * y + 1) / (2 * rows);
            pys[y] = Math.max(0, Math.min(fh - 1, py));
        }
        final int[] rgb = new int[3];
        sampleGridRgbSum(frost, pxs, pys, rgb);
        int n = cols * rows;
        int cl = GlassConfig.clarity();
        int tint = GlassConfig.lighterMode()
                ? GlassConfig.dockTintLighter(cl) : GlassConfig.dockTint(cl);
        float a = Color.alpha(tint) / 255f;
        return Color.rgb(
                Math.round(rgb[0] / (float) n * (1f - a) + Color.red(tint) * a),
                Math.round(rgb[1] / (float) n * (1f - a) + Color.green(tint) * a),
                Math.round(rgb[2] / (float) n * (1f - a) + Color.blue(tint) * a));
    }

    /**
     * Average colour of a screen-space {@link Bitmap} snapshot at the given screen rect.
     * Reads a sparse grid of pixels; returns a neutral dark fallback if the snapshot is unavailable.
     */
    static int snapshotColor(Bitmap snap, int screenLeft, int screenTop, int width, int height,
                             int screenW, int screenH) {
        if (snap == null || snap.isRecycled()
                || screenW <= 0 || screenH <= 0 || width <= 0 || height <= 0) {
            return 0xFF161A24;
        }
        int sw = snap.getWidth(), sh = snap.getHeight();
        if (sw <= 0 || sh <= 0) return 0xFF161A24;
        final int cols = 8, rows = 8;
        final int[] pxs = new int[cols];
        final int[] pys = new int[rows];
        for (int x = 0; x < cols; x++) {
            float sx = screenLeft + width * (2f * x + 1f) / (2f * cols);
            pxs[x] = Math.max(0, Math.min(sw - 1, Math.round(sx * sw / screenW)));
        }
        for (int y = 0; y < rows; y++) {
            float sy = screenTop + height * (2f * y + 1f) / (2f * rows);
            pys[y] = Math.max(0, Math.min(sh - 1, Math.round(sy * sh / screenH)));
        }
        final int[] rgb = new int[3];
        sampleGridRgbSum(snap, pxs, pys, rgb);
        int n = cols * rows;
        return Color.rgb(rgb[0] / n, rgb[1] / n, rgb[2] / n);
    }

    /** Relative perceptual luminance in [0, 1] for an RGB color. */
    static float luma(int rgb) {
        return (0.299f * Color.red(rgb) + 0.587f * Color.green(rgb) + 0.114f * Color.blue(rgb)) / 255f;
    }

    /** Average luminance in [0, 1] of a screen-space snapshot region; 0f if unavailable. */
    static float regionLuma(Bitmap snap, int screenLeft, int screenTop, int width, int height,
                            int screenW, int screenH) {
        if (snap == null || snap.isRecycled()
                || screenW <= 0 || screenH <= 0 || width <= 0 || height <= 0) {
            return 0f;
        }
        return luma(snapshotColor(snap, screenLeft, screenTop, width, height, screenW, screenH));
    }

    /** Hysteresis threshold to avoid ink-flipping flicker across live video frames. */
    static boolean isLightBackdrop(float luma, boolean currentlyLight) {
        return currentlyLight ? (luma >= 0.54f) : (luma > 0.64f);
    }

    /** Category rail row: transparent idle, layered glass wash when active, crisp white when focused. */
    static Drawable settingsCategory(float radiusDp, boolean active) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, settingsWhite(radiusDp));
        if (active) {
            LiquidGlassDrawable activeFill = new LiquidGlassDrawable(
                    Ui.dp(radiusDp),
                    0x6E2E2E32, 0x4D282828,
                    0x78FFFFFF, 0x2CFFFFFF, 0x54FFFFFF,
                    true, true);
            s.addState(new int[] {}, activeFill);
        } else {
            s.addState(new int[] {}, new ColorDrawable(0));
        }
        s.setEnterFadeDuration(140);
        s.setExitFadeDuration(140);
        return s;
    }

    /** Row highlight used in lists: transparent until focused. */
    static Drawable row(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, settingsWhite(radiusDp));
        s.addState(new int[] {}, new ColorDrawable(0));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    /**
     * tvOS focus: the highlight grows slightly with out-of-phase liquid wobble and lifts off the
     * glass on a soft shadow while driving focus light and press glow on any LiquidGlassDrawable.
     */
    static void lift(View v, float scale) {
        interactive(v, scale, true, null);
    }

    static GlassSpring.WobbleController interactive(View v, float hoverScale, boolean enablePressGlow) {
        return interactive(v, hoverScale, enablePressGlow, null);
    }

    static GlassSpring.WobbleController interactive(View v, float hoverScale, boolean enablePressGlow,
                                                    View.OnFocusChangeListener extraFocus) {
        if (v == null) return null;
        float liftDp = hoverScale > 1.01f ? 3f : 1.5f;
        final WeakReference<View> viewRef = new WeakReference<>(v);
        final GlassSpring.WobbleController ctrl = GlassSpring.WobbleController.attach(
                v, hoverScale, liftDp,
                (scaleX, scaleY, press, glow, light) -> {
                    View view = viewRef.get();
                    if (view == null) return;
                    LiquidGlassDrawable lgBg = LiquidGlassDrawable.findIn(view.getBackground());
                    if (lgBg != null) {
                        lgBg.setGlow(glow);
                        lgBg.setLight(light);
                    }
                    LiquidGlassDrawable lgFg = LiquidGlassDrawable.findIn(view.getForeground());
                    if (lgFg != null && lgFg != lgBg) {
                        lgFg.setGlow(glow);
                        lgFg.setLight(light);
                    }
                });
        v.setOnFocusChangeListener((view, hasFocus) -> {
            ctrl.setFocused(hasFocus);
            if (extraFocus != null) {
                extraFocus.onFocusChange(view, hasFocus);
            }
        });
        if (enablePressGlow) {
            v.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN
                        && event.getRepeatCount() == 0
                        && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                        || keyCode == KeyEvent.KEYCODE_ENTER
                        || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    ctrl.pulsePress();
                }
                return false;
            });
        }
        if (v.hasFocus()) {
            ctrl.setFocused(true);
        }
        return ctrl;
    }

    private Glass() {}
}
