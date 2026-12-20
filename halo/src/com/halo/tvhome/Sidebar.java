package com.halo.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Apple TV app sidebar, measured from tvOS and scaled to this 960x540dp screen: a 169dp light
 * frosted panel (a real blur of what is behind it under a pale tint), 39dp rows with 24dp icon
 * circles, 12.5sp labels, and a white highlight on the focused row.
 */
final class Sidebar extends FrameLayout {
    static final int MARGIN = 18, WIDTH = 178, RADIUS = 24;
    private static final int ROW_H = 35, ROW_GAP = 4, INSET = 6, ROW_PAD = 7;
    /** Highlight corners stay concentric with the panel: panel radius minus the inset. */
    private static final float HIGHLIGHT_RADIUS = RADIUS - INSET - 3;
    private static final ColorStateList BUBBLE_DARK_INK = states(0x1A000000, 0x14141418);
    private static final ColorStateList BUBBLE_LIGHT_INK = states(0x1A000000, 0x26FFFFFF);

    interface Host {
        void onSidebarClosed();
        void openSpotlight(boolean voiceMode);
        void openInputs();
        void openHomeSettings();
        void openWallpaperPicker();
        void openRotation();
        void openHiddenApps();
        void resetLayout();
    }

    private final Host host;
    private final LinearLayout list;
    private final FrameLayout panel;
    private final ScrollView scroller;
    private View firstRow;
    private Bitmap behind;
    private ValueAnimator panelAnim;
    private boolean open;
    /** Dark ink on a very light backdrop, same rule as Dropdown/MenuOverlay. */
    private boolean darkText;

    Sidebar(Context c, Host host) {
        super(c);
        this.host = host;
        setClickable(true);
        setClipChildren(false);

        panel = new FrameLayout(c);
        panel.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(RADIUS));
            }
        });
        // No outline clip: the frost draws its own rounded shape, and a clip would cut the
        // focused row's shadow.
        panel.setElevation(Ui.dp(18));
        panel.setClipChildren(true);
        panel.setClipToPadding(false);
        LayoutParams plp = new LayoutParams(Ui.dp(WIDTH), -1);
        plp.setMargins(Ui.dp(MARGIN), Ui.dp(MARGIN), 0, Ui.dp(MARGIN));
        addView(panel, plp);

        ScrollView sv = scroller = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        sv.setClipToPadding(false);
        sv.setClipChildren(true);
        sv.setPadding(Ui.dp(INSET), Ui.dp(INSET + 4), Ui.dp(INSET), Ui.dp(14));
        panel.addView(sv, new LayoutParams(-1, -1));
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        sv.addView(list, new ScrollView.LayoutParams(-1, -2));
        setVisibility(GONE);
    }

    private static ColorStateList states(int focused, int idle) {
        return new ColorStateList(new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                new int[] {focused, idle});
    }

    boolean isOpen() {
        return open;
    }

    /** Refreshes the sidebar glass backdrop while it is open. */
    void refreshBackdrop(Bitmap snapshot) {
        if (!open) {
            if (snapshot != null && !snapshot.isRecycled()) snapshot.recycle();
            return;
        }
        setBackdrop(snapshot);
    }

    /** Updates the sidebar glass from a caller-owned live buffer without recycling it. */
    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!open || liveSnap == null || liveSnap.isRecycled()) return;
        Drawable bg = panel.getBackground();
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).updateLiveSnapshot(liveSnap);
            panel.invalidate();
        }
    }

    /** @param behind a small, already blurred snapshot of the whole screen, or null. */
    void open(String name, CharSequence clock, Bitmap behind) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        this.open = true;
        Context c = getContext();
        setBackdrop(behind);
        list.removeAllViews();

        firstRow = row(R.drawable.ic_search, "Search", () -> { close(); host.openSpotlight(false); });
        row(R.drawable.ic_tv, "TV Inputs", () -> { close(); host.openInputs(); });
        row(R.drawable.ic_photo, "Art Mode", () -> { close(); Actions.start(c, new android.content.Intent(c, ArtModeActivity.class)); });

        TextView sec = text(11, 640);
        sec.setTextColor(darkText ? 0x99141418 : 0x99FFFFFF);
        sec.setText("Settings & Preferences");
        sec.setPadding(Ui.dp(ROW_PAD), Ui.dp(14), 0, Ui.dp(6));
        list.addView(sec);

        row(R.drawable.ic_sparkles, "Home Settings", () -> { close(); host.openHomeSettings(); });
        row(R.drawable.ic_brush, "Wallpaper", () -> { close(); host.openWallpaperPicker(); });
        row(R.drawable.ic_rotate, "Rotate Wallpapers", () -> { close(); host.openRotation(); });
        row(R.drawable.ic_hide, "Hidden Apps", () -> { close(); host.openHiddenApps(); });
        row(R.drawable.ic_home, "Reset Layout", () -> { close(); host.resetLayout(); });
        row(R.drawable.ic_access, "Accessibility", () -> { close(); Actions.accessibility(c); });
        row(R.drawable.ic_gear, "Device Settings", () -> { close(); Actions.settings(c); });

        scroller.scrollTo(0, 0);
        setVisibility(VISIBLE);
        final float startTx = -Ui.dp(28);
        panel.setAlpha(0f);
        panel.setTranslationX(startTx);
        final ValueAnimator openAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = openAnim;
        openAnim.setDuration(380);
        openAnim.setInterpolator(Spring.LIQUID_OPEN);
        openAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            panel.setAlpha(Math.max(0f, Math.min(1f, t)));
            panel.setTranslationX(startTx * (1f - t));
        });
        openAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == openAnim) panelAnim = null;
            }
        });
        openAnim.start();
        firstRow.requestFocus();
    }

    /** Popover Liquid Glass (same recipe as Control Center) over a live blur of what is behind the panel. */
    private Drawable frost(Bitmap behind) {
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : behind;
        GlassOptics sidebarOptics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        FrostDrawable fd = new FrostDrawable(panel, snap, Ui.dp(RADIUS),
                GlassConfig.panelWashTop(cl), GlassConfig.panelWashBottom(cl),
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), sidebarOptics);
        if (snap != null) fd.bakeRefractionAsync(snap, sidebarOptics);
        return fd;
    }

    void close() {
        if (!open) return;
        open = false;
        host.onSidebarClosed();
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        if (!isAttachedToWindow() || GlassConfig.lighterMode()) {
            finishClose();
            return;
        }
        final float startAlpha = panel.getAlpha();
        final float startTx = panel.getTranslationX();
        final float endTx = -Ui.dp(20);
        final ValueAnimator closeAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = closeAnim;
        closeAnim.setDuration(240);
        closeAnim.setInterpolator(Spring.LIQUID_CLOSE);
        closeAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            panel.setAlpha(Math.max(0f, Math.min(1f, startAlpha * (1f - t))));
            panel.setTranslationX(startTx + (endTx - startTx) * t);
        });
        closeAnim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == closeAnim) panelAnim = null;
                if (!cancelled && !open) {
                    finishClose();
                }
            }
        });
        closeAnim.start();
    }

    private void setBackdrop(Bitmap snapshot) {
        releasePanelFrost();
        final Bitmap prev = behind;
        behind = snapshot;
        if (prev != null && prev != snapshot && !prev.isRecycled()) {
            if (isAttachedToWindow()) post(() -> { if (!prev.isRecycled()) prev.recycle(); });
            else prev.recycle();
        }
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        darkText = !GlassConfig.lighterMode() && snapshot != null && !snapshot.isRecycled()
                && Glass.isLightBackdrop(Glass.regionLuma(snapshot, Ui.dp(MARGIN), Ui.dp(MARGIN),
                        Ui.dp(WIDTH), Math.max(1, sh - Ui.dp(MARGIN * 2)), sw, sh), false);
        panel.setBackground(frost(snapshot));
    }

    private void releaseBehind(boolean deferIfAttached) {
        final Bitmap prev = behind;
        behind = null;
        if (prev != null && !prev.isRecycled()) {
            if (deferIfAttached && isAttachedToWindow()) {
                post(() -> { if (!prev.isRecycled()) prev.recycle(); });
            } else {
                prev.recycle();
            }
        }
    }

    private void finishClose() {
        setVisibility(GONE);
        panel.setAlpha(1f);
        panel.setTranslationX(0f);
        list.removeAllViews();
        firstRow = null;
        releasePanelFrost();
        releaseBehind(true);
    }

    private void releasePanelFrost() {
        Drawable bg = panel.getBackground();
        panel.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
        }
    }

    private void triggerPanelGlow(View row) {
        Drawable bg = panel.getBackground();
        if (!(bg instanceof FrostDrawable) || panel.getHeight() <= 0) return;
        float centerY = row.getHeight() * 0.5f;
        View cur = row;
        while (cur != null && cur != panel) {
            centerY += cur.getTop() - cur.getScrollY();
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        if (cur == panel) {
            ((FrostDrawable) bg).triggerGlow(0.5f, centerY / panel.getHeight());
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        releasePanelFrost();
        releaseBehind(false);
        super.onDetachedFromWindow();
    }

    private int firstRowIndex() {
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i).isFocusable()) return i;
        return 0;
    }

    private void spacer(int dp) {
        list.addView(new View(getContext()), new LinearLayout.LayoutParams(1, Ui.dp(dp)));
    }

    private View row(int icon, String label, Runnable click) {
        Context c = getContext();
        LinearLayout r = base();
        FrameLayout bubble = new FrameLayout(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(darkText ? BUBBLE_DARK_INK : BUBBLE_LIGHT_INK);
        bubble.setBackground(g);
        bubble.setDuplicateParentStateEnabled(true);
        ImageView iv = new ImageView(c);
        iv.setImageResource(icon);
        iv.setImageTintList(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        iv.setDuplicateParentStateEnabled(true);
        bubble.addView(iv, new LayoutParams(Ui.dp(12), Ui.dp(12), Gravity.CENTER));
        r.addView(bubble, new LinearLayout.LayoutParams(Ui.dp(24), Ui.dp(24)));
        finish(r, label, click);
        return r;
    }

    private LinearLayout base() {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(ROW_PAD), 0, Ui.dp(10), 0);
        r.setBackground(Glass.softRow(HIGHLIGHT_RADIUS));
        r.setFocusable(true);
        Glass.interactive(r, 1.03f, true, (v, f) -> {
            // The header above the first row can't take focus, so scroll it back into view
            // ourselves when the top row is reached; otherwise the list stops short of the top.
            if (f && list.indexOfChild(v) <= firstRowIndex()) scroller.post(() -> scroller.smoothScrollTo(0, 0));
        });
        return r;
    }

    private void finish(LinearLayout r, String label, Runnable click) {
        TextView t = text(12.5f, 640);
        t.setTextColor(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        t.setDuplicateParentStateEnabled(true);
        t.setText(label);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(10);
        r.addView(t, tl);
        r.setOnClickListener(v -> {
            triggerPanelGlow(v);
            click.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(ROW_H));
        lp.bottomMargin = Ui.dp(ROW_GAP);
        list.addView(r, lp);
    }

    private TextView text(float sp, int weight) {
        TextView t = new TextView(getContext());
        t.setTextSize(sp);
        t.setTypeface(Ui.font(weight));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }
}
