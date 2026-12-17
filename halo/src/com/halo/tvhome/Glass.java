package com.halo.tvhome;

import android.content.res.ColorStateList;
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
        return new LiquidGlassDrawable(
                Ui.dp(radiusDp),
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
                    LiquidGlassDrawable lg = LiquidGlassDrawable.findIn(view.getBackground());
                    if (lg != null) {
                        lg.setGlow(glow);
                        lg.setLight(light);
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
