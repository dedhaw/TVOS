package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The tvOS 26 top-right capsule. At rest it is just the time and your avatar; moving up into it
 * slides open the Home and Control Center buttons, each of which drops down its panel.
 */
final class ControlBar extends LinearLayout {
    static final int AUDIO = 0, HEADPHONES = 1, CONTROLS = 2, PROFILE = 3;
    static final int HEIGHT = 30;
    private static final int BTN = 24, BTN_GAP = 4;

    interface Host {
        void openPanel(int which, View anchor);
    }

    private final TextView time;
    private final TextView avatar;
    private final LinearLayout icons;

    private boolean expanded;
    private boolean darkText;
    private boolean controlCenterVisible;
    private ValueAnimator anim;
    final View[] buttons = new View[4];

    ControlBar(Context c, Host host) {
        super(c);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Ui.dp(12), Ui.dp(3), Ui.dp(3), Ui.dp(3));
        setClipChildren(false);
        setClipToPadding(false);

        time = new TextView(c);
        time.setTextSize(12.5f);
        time.setTypeface(Ui.font(640));
        time.setTextColor(0xF2FFFFFF);
        time.setIncludeFontPadding(false);
        LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = Ui.dp(6);
        addView(time, tlp);

        icons = new LinearLayout(c);
        icons.setOrientation(HORIZONTAL);
        icons.setGravity(Gravity.CENTER_VERTICAL);
        icons.setClipChildren(false);
        icons.setAlpha(0f);
        icons.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        addView(icons, new LayoutParams(0, Ui.dp(BTN)));
        // Control Center always; audio and headphones only while relevant.
        buttons[AUDIO] = icon(c, R.drawable.ic_wave, AUDIO, host);
        buttons[HEADPHONES] = icon(c, R.drawable.ic_headphones, HEADPHONES, host);
        buttons[CONTROLS] = icon(c, R.drawable.ic_toggle, CONTROLS, host);
        buttons[AUDIO].setVisibility(GONE);
        buttons[HEADPHONES].setVisibility(GONE);

        avatar = new TextView(c);
        avatar.setGravity(Gravity.CENTER);
        avatar.setTextSize(11);
        avatar.setTypeface(Ui.font(700));
        avatar.setTextColor(0xFFFFFFFF);
        avatar.setBackground(Profile.avatar(c));
        FrameLayout ring = new FrameLayout(c);
        ring.setBackground(Glass.button(BTN / 2f, 0x00000000));
        ring.setPadding(Ui.dp(1.5f), Ui.dp(1.5f), Ui.dp(1.5f), Ui.dp(1.5f));
        ring.addView(avatar, new FrameLayout.LayoutParams(-1, -1));
        ring.setFocusable(true);
        ring.setOnClickListener(x -> host.openPanel(PROFILE, x));
        Glass.interactive(ring, 1.12f, true);
        addView(ring, new LayoutParams(Ui.dp(BTN), Ui.dp(BTN)));
        buttons[PROFILE] = ring;
    }

    private View icon(Context c, int res, int which, Host host) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(Glass.row(BTN / 2f));
        ImageView i = new ImageView(c);
        i.setImageResource(res);
        i.setImageTintList(Glass.FG_DIM);
        i.setDuplicateParentStateEnabled(true);
        f.addView(i, new FrameLayout.LayoutParams(Ui.dp(13), Ui.dp(13), Gravity.CENTER));
        f.setFocusable(true);
        f.setOnClickListener(x -> host.openPanel(which, x));
        Glass.interactive(f, 1.12f, true);
        LayoutParams lp = new LayoutParams(Ui.dp(BTN), Ui.dp(BTN));
        lp.rightMargin = Ui.dp(BTN_GAP);
        icons.addView(f, lp);
        return f;
    }

    /**
     * tvOS 26: entering the bar dissolves the capsule. The time slides left to line up with the
     * Control Center below, and each button stands alone with its own focus highlight.
     */
    private ValueAnimator dissolve;

    /** Long, soft ease-out: the time glides rather than snaps. */
    private static final android.view.animation.PathInterpolator GLIDE =
            new android.view.animation.PathInterpolator(0.22f, 0.9f, 0.3f, 1f);

    /** Slides the time to screen x (px) while a panel is open, or back home. */
    void slideTime(boolean open, float screenX) {
        float shift = 0;
        if (open) {
            int[] loc = new int[2];
            time.getLocationOnScreen(loc);
            // The icons expand to the right of the time, pushing its layout position left,
            // so measure against where it will land, not where it sits right now.
            float growth = Math.max(0, iconsWidth() - icons.getLayoutParams().width);
            shift = screenX - (loc[0] - time.getTranslationX() - growth);
        }
        time.animate().cancel();
        time.animate().translationX(shift).setDuration(open ? 460 : 380).setInterpolator(GLIDE).start();
    }

    void setExpanded(boolean e) {
        if (e == expanded) return;
        expanded = e;
        if (dissolve != null) dissolve.cancel();
        final android.graphics.drawable.Drawable bg = getBackground();
        float from = bg != null ? bg.getAlpha() / 255f : 1f;
        dissolve = ValueAnimator.ofFloat(from, e ? 0f : 1f);
        dissolve.setDuration(e ? 300 : 260);
        dissolve.setInterpolator(e ? Spring.LIQUID_OPEN : Spring.LIQUID_CLOSE);
        dissolve.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            android.graphics.drawable.Drawable b = getBackground();
            if (b != null) b.setAlpha(Math.max(0, Math.min(255, Math.round(255f * v))));
        });
        dissolve.start();
        // Clock mode pins Control Center open beside the avatar; only the capsule dissolves.
        final boolean open = e || controlCenterVisible;
        icons.setDescendantFocusability(open ? FOCUS_AFTER_DESCENDANTS : FOCUS_BLOCK_DESCENDANTS);
        if (anim != null) anim.cancel();
        final ViewGroup.LayoutParams lp = icons.getLayoutParams();
        anim = ValueAnimator.ofInt(lp.width, open ? iconsWidth() : 0);
        anim.setDuration(e ? 280 : 200);
        anim.setInterpolator(e ? Spring.LIQUID_OPEN : Spring.LIQUID_CLOSE);
        anim.addUpdateListener(a -> {
            lp.width = Math.max(0, (int) a.getAnimatedValue());
            icons.setLayoutParams(lp);
        });
        anim.start();
        icons.animate().cancel();
        icons.animate().alpha(open ? 1f : 0f).setStartDelay(e ? 80 : 0).setDuration(e ? 220 : 120)
                .setInterpolator(e ? Spring.LIQUID_OPEN : Spring.LIQUID_CLOSE)
                .setUpdateListener(a -> icons.setAlpha(Math.max(0f, Math.min(1f, icons.getAlpha()))))
                .start();
        if (!e) slideTime(false, 0);
    }

    private int iconsWidth() {
        int n = 0;
        for (int i = 0; i < icons.getChildCount(); i++) if (icons.getChildAt(i).getVisibility() == VISIBLE) n++;
        return Ui.dp(n * (BTN + BTN_GAP));
    }

    /** Show the audio button while something plays and the headphones button while connected. */
    void setContext(boolean playing, boolean headphones) {
        boolean changed = (buttons[AUDIO].getVisibility() == VISIBLE) != playing
                || (buttons[HEADPHONES].getVisibility() == VISIBLE) != headphones;
        if (!changed) return;
        buttons[AUDIO].setVisibility(playing ? VISIBLE : GONE);
        buttons[HEADPHONES].setVisibility(headphones ? VISIBLE : GONE);
        if (expanded || controlCenterVisible) {
            // Drop any in-flight width animation: it targets the old button count and would
            // overwrite this width on its next frame (leaving the bar never at rest).
            if (anim != null) anim.cancel();
            ViewGroup.LayoutParams lp = icons.getLayoutParams();
            lp.width = iconsWidth();
            icons.setLayoutParams(lp);
        }
    }

    /**
     * True when nothing is animating and the icons container sits at its resting width (0, or
     * fully open when Control Center is pinned): the capsule is a stable, fully opaque pill.
     */
    boolean isAtRest() {
        if (expanded) return false;
        if (anim != null && anim.isRunning()) return false;
        int rest = controlCenterVisible ? iconsWidth() : 0;
        return icons.getLayoutParams().width == rest && icons.getWidth() == rest;
    }

    /** A freshly set background must match the dissolve state, not carry a stale alpha. */
    @Override
    public void setBackground(android.graphics.drawable.Drawable d) {
        super.setBackground(d);
        if (d != null) d.setAlpha(expanded ? 0 : 255);
    }

    void setTime(CharSequence t) {
        time.setText(t);
    }

    /** Clock home screen: the big clock already shows the time, so the pill drops it (same glass, same buttons). */
    void setTimeHidden(boolean hidden) {
        if ((time.getVisibility() == View.GONE) == hidden) return;
        time.setVisibility(hidden ? View.GONE : View.VISIBLE);
        // Without the time the capsule is just buttons: keep its ends symmetric.
        setPadding(hidden ? Ui.dp(3) : Ui.dp(12), Ui.dp(3), Ui.dp(3), Ui.dp(3));
    }

    /** Shows the control center buttons next to the avatar (used in Clock home screen mode). */
    void setControlCenterVisible(boolean visible) {
        if (visible == controlCenterVisible) return;
        controlCenterVisible = visible;
        if (expanded) return; // already open; setExpanded(false) will honour the pin
        if (anim != null) anim.cancel();
        icons.animate().cancel();
        ViewGroup.LayoutParams lp = icons.getLayoutParams();
        lp.width = visible ? iconsWidth() : 0;
        icons.setLayoutParams(lp);
        icons.setAlpha(visible ? 1f : 0f);
        icons.setDescendantFocusability(visible ? FOCUS_AFTER_DESCENDANTS : FOCUS_BLOCK_DESCENDANTS);
    }

    void setInitial(String s) {
        avatar.setText(Profile.hasPhoto(getContext()) ? "" : s);
        avatar.setBackground(Profile.avatar(getContext()));
    }

    void setDarkText(boolean dark) {
        if (dark == darkText) return;
        darkText = dark;
        time.setTextColor(dark ? 0xE6141418 : 0xF2FFFFFF);
        ColorStateList iconTint = dark ? Glass.FG_DIM_LIGHT_BG : Glass.FG_DIM;
        int[] indices = {AUDIO, HEADPHONES, CONTROLS};
        for (int b : indices) {
            if (buttons[b] instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) buttons[b];
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View child = vg.getChildAt(i);
                    if (child instanceof ImageView) {
                        ((ImageView) child).setImageTintList(iconTint);
                    }
                }
            }
        }
    }
}
