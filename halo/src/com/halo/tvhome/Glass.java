package com.halo.tvhome;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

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

    private static GradientDrawable rimOnly(float radiusPx, int widthPx, int color) {
        GradientDrawable g = grad(radiusPx, new int[] {0x00000000, 0x00000000});
        g.setStroke(widthPx, color);
        return g;
    }

    static GradientDrawable flat(float radiusDp, int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dp(radiusDp));
        g.setColor(fill);
        g.setStroke(Math.max(1, Ui.dp(0.75f)), 0x33FFFFFF);
        return g;
    }

    /** Translucent gradient base, upper curved meniscus sheen, bottom caustic bounce and bright bevel rim. */
    static Drawable panel(float radiusDp, int fill) {
        float r = Ui.dp(radiusDp);
        GradientDrawable base;
        int a = Color.alpha(fill);
        if (a == 0) {
            base = new GradientDrawable();
            base.setCornerRadius(r);
            base.setColor(0);
        } else {
            int topA = Math.min(255, Math.round(a * 1.08f));
            int top = (topA << 24) | (fill & 0x00FFFFFF);
            base = grad(r, new int[] {top, fill});
        }
        GradientDrawable sheen = grad(r, new int[] {0x38FFFFFF, 0x0CFFFFFF, 0x00FFFFFF});
        GradientDrawable caustic = grad(r, new int[] {0x00FFFFFF, 0x00FFFFFF, 0x14FFFFFF});
        GradientDrawable rim = rimOnly(r, Math.max(1, Ui.dp(0.85f)), 0x5CFFFFFF);
        return new LayerDrawable(new Drawable[] {base, sheen, caustic, rim});
    }

    /** Pill or circle button background (radiusDp large enough = circle). */
    static Drawable button(float radiusDp, int idleFill) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = grad(Ui.dp(radiusDp), new int[] {0xF0FFFFFF, 0xDEF4F4F7});
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, panel(radiusDp, idleFill));
        return s;
    }

    /**
     * Apple-style list highlight: not flat white but a slightly translucent, softly graded
     * white, so the frosted panel still faintly shows through.
     */
    static Drawable softRow(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = grad(Ui.dp(radiusDp), new int[] {0xF0FFFFFF, 0xDEF4F4F7});
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, new ColorDrawable(0));
        return s;
    }

    /** Translucent glass platter shown only under a focused glyph button. */
    static Drawable focusPlatter(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = grad(Ui.dp(radiusDp), new int[] {0x5CFFFFFF, 0x36FFFFFF});
        on.setStroke(Math.max(1, Ui.dp(0.75f)), 0x66FFFFFF);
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

    static Drawable glassButton(float radiusDp, int idleFill) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, glassLit(radiusDp));
        s.addState(new int[] {}, panel(radiusDp, idleFill));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    static Drawable glassRow(float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, glassLit(radiusDp));
        s.addState(new int[] {}, new ColorDrawable(0));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    /** Layered Liquid Glass card for the Settings UI: crisp bright white on focus. */
    static Drawable settingsCard(float radiusDp) {
        float r = Ui.dp(radiusDp);
        StateListDrawable s = new StateListDrawable();
        Drawable idle = new LayerDrawable(new Drawable[] {
                grad(r, new int[] {0x22FFFFFF, 0x14FFFFFF}),
                grad(r, new int[] {0x24FFFFFF, 0x00FFFFFF, 0x00FFFFFF}),
                rimOnly(r, Math.max(1, Ui.dp(0.75f)), 0x42FFFFFF)
        });
        GradientDrawable on = grad(r, new int[] {0xFFFFFFFF, 0xFFF2F4FA});
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(140);
        s.setExitFadeDuration(140);
        return s;
    }

    /** Category rail row: transparent idle, layered glass wash when active, crisp white when focused. */
    static Drawable settingsCategory(float radiusDp, boolean active) {
        float r = Ui.dp(radiusDp);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = grad(r, new int[] {0xFFFFFFFF, 0xFFF2F4FA});
        s.addState(new int[] {android.R.attr.state_focused}, on);
        if (active) {
            Drawable activeFill = new LayerDrawable(new Drawable[] {
                    grad(r, new int[] {0x26FFFFFF, 0x18FFFFFF}),
                    grad(r, new int[] {0x22FFFFFF, 0x00FFFFFF, 0x00FFFFFF}),
                    rimOnly(r, Math.max(1, Ui.dp(0.75f)), 0x48FFFFFF)
            });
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
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(Ui.dp(radiusDp));
        on.setColor(0xFFFFFFFF);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, new ColorDrawable(0));
        return s;
    }

    /**
     * tvOS focus: the highlight grows slightly and lifts off the glass on a soft shadow.
     * The shadow follows the background's outline, so idle (transparent) rows cast none.
     */
    static void lift(android.view.View v, float scale) {
        v.setOnFocusChangeListener((x, f) -> x.animate().scaleX(f ? scale : 1f).scaleY(f ? scale : 1f)
                .translationZ(f ? Ui.dp(2) : 0).setDuration(180).setInterpolator(AppTile.EASE).start());
    }

    private Glass() {}
}
