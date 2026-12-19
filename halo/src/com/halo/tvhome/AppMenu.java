package com.halo.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * tvOS context menu: a compact frosted panel that opens beside the held app icon, one action
 * per row with the label on the left and its symbol on the right; destructive actions in red.
 */
final class AppMenu extends FrameLayout {
    static final class Item {
        final String label;
        final int icon;
        final boolean destructive;
        final Runnable action;

        Item(String label, int icon, boolean destructive, Runnable action) {
            this.label = label;
            this.icon = icon;
            this.destructive = destructive;
            this.action = action;
        }
    }

    private static final int WIDTH = 236, RADIUS = 20, INSET = 6, ROW_H = 36, GAP = 2;
    private static final ColorStateList TEXT = states(0xFFFFFFFF, 0xF2FFFFFF);
    private static final ColorStateList RED = states(0xFFFF3B30, 0xFFFF453A);

    private final LinearLayout card;
    private Runnable onClose;
    private ValueAnimator panelAnim;
    private boolean open;
    private boolean darkText;
    private TextView headView;
    private final List<TextView> rowTitles = new ArrayList<>();
    private final List<ImageView> rowIcons = new ArrayList<>();
    private final int[] lumaLoc = new int[2];

    AppMenu(Context c) {
        super(c);
        setClickable(true);
        setClipChildren(false);
        setBackgroundColor(0x33000000);
        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(INSET), Ui.dp(INSET), Ui.dp(INSET), Ui.dp(INSET - GAP));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(RADIUS));
            }
        });
        card.setElevation(Ui.dp(20));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        addView(card, new LayoutParams(Ui.dp(WIDTH), LayoutParams.WRAP_CONTENT));
        setVisibility(GONE);
    }

    private static ColorStateList states(int focused, int idle) {
        return new ColorStateList(new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                new int[] {focused, idle});
    }

    boolean isOpen() {
        return open;
    }

    /** Updates live glass surface from a caller-owned double buffer without recycling it. */
    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!open || liveSnap == null || liveSnap.isRecycled()) return;
        updateDarkText(liveSnap);
        if (card != null && card.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) card.getBackground()).updateLiveSnapshot(liveSnap);
            card.invalidate();
        }
    }

    private void clearAdaptiveViews() {
        headView = null;
        rowTitles.clear();
        rowIcons.clear();
    }

    private void updateDarkText(Bitmap snap) {
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int l, t, w, h;
        if (card != null && card.getWidth() > 0 && card.getHeight() > 0) {
            card.getLocationOnScreen(lumaLoc);
            l = lumaLoc[0];
            t = lumaLoc[1];
            w = card.getWidth();
            h = card.getHeight();
        } else {
            w = Ui.dp(WIDTH);
            h = Ui.dp(200);
            l = (sw - w) / 2;
            t = (sh - h) / 2;
        }
        updateDarkTextForRect(snap, l, t, w, h, sw, sh);
    }

    private void updateDarkTextForRect(Bitmap snap, int l, int t, int w, int h, int sw, int sh) {
        boolean next = !GlassConfig.lighterMode() && snap != null && !snap.isRecycled()
                && Glass.isLightBackdrop(Glass.regionLuma(snap, l, t, w, h, sw, sh), darkText);
        if (next != darkText) {
            darkText = next;
            applyAdaptiveColors();
        }
    }

    private void applyAdaptiveColors() {
        if (headView != null) {
            headView.setTextColor(darkText ? 0x99141418 : 0x99FFFFFF);
        }
        ColorStateList fg = darkText ? Glass.FG_LIGHT_BG : TEXT;
        for (int i = 0, n = rowTitles.size(); i < n; i++) {
            rowTitles.get(i).setTextColor(fg);
        }
        for (int i = 0, n = rowIcons.size(); i < n; i++) {
            rowIcons.get(i).setImageTintList(fg);
        }
    }

    /** Opens above the anchor tile (or below it if there is no room), aligned to its left edge. */
    void show(View anchor, String title, List<Item> items, Bitmap behind, Runnable onClose) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        releaseCardFrost();
        this.onClose = onClose;
        this.open = true;
        this.darkText = false;
        clearAdaptiveViews();
        card.removeAllViews();
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : behind;
        GlassOptics popOptics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        FrostDrawable fd = new FrostDrawable(card, snap, Ui.dp(RADIUS),
                GlassConfig.panelWashTop(cl), GlassConfig.panelWashBottom(cl),
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), popOptics);
        if (snap != null) fd.bakeRefractionAsync(snap, popOptics);
        card.setBackground(fd);

        TextView head = headView = text(11.5f, 600, 0x99FFFFFF);
        head.setText(title);
        head.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(6));
        card.addView(head);

        View first = null;
        for (Item it : items) {
            View r = row(it);
            if (first == null) first = r;
        }

        setVisibility(VISIBLE);
        final View focusFirst = first;
        card.measure(MeasureSpec.makeMeasureSpec(Ui.dp(WIDTH), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int ch = card.getMeasuredHeight(), gap = Ui.dp(14);
        float scaleH = anchor.getHeight() * (anchor.getScaleY() - 1) / 2;
        int x = Math.max(Ui.dp(24), Math.min(loc[0], sw - Ui.dp(WIDTH) - Ui.dp(24)));
        int above = (int) (loc[1] - scaleH) - gap - ch;
        int y = above > Ui.dp(24) ? above : (int) (loc[1] + anchor.getHeight() + scaleH) + gap;
        card.setTranslationX(x);
        card.setTranslationY(y);
        int rectW = Ui.dp(WIDTH);
        int rectH = ch > 0 ? ch : Ui.dp(200);
        int rectX = ch > 0 ? x : (sw - rectW) / 2;
        int rectY = ch > 0 ? y : (sh - rectH) / 2;
        updateDarkTextForRect(behind, rectX, rectY, rectW, rectH, sw, sh);
        applyAdaptiveColors();
        card.setPivotX(Ui.dp(30));
        card.setPivotY(above > Ui.dp(24) ? ch : 0);
        card.setAlpha(0f);
        final ValueAnimator openAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = openAnim;
        if (GlassConfig.lighterMode()) {
            setBackgroundColor(0x33000000);
            card.setScaleX(1f);
            card.setScaleY(1f);
            openAnim.setDuration(140);
            openAnim.setInterpolator(AppTile.EASE);
            openAnim.addUpdateListener(a -> card.setAlpha(clamp01((float) a.getAnimatedValue())));
        } else {
            setBackgroundColor(0x00000000);
            card.setScaleX(0.9f);
            card.setScaleY(0.9f);
            openAnim.setDuration(340);
            openAnim.setInterpolator(Spring.LIQUID_OPEN);
            openAnim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                float alpha = clamp01(t);
                card.setAlpha(alpha);
                setBackgroundColor(Math.round(0x33 * alpha) << 24);
                float s = 0.9f + 0.1f * t;
                card.setScaleX(s);
                card.setScaleY(s);
            });
        }
        openAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == openAnim) panelAnim = null;
            }
        });
        openAnim.start();
        if (focusFirst != null) post(() -> {
            if (open) focusFirst.requestFocus();
        });
    }

    void hide() {
        if (!open) return;
        open = false;
        Runnable r = onClose;
        onClose = null;
        if (r != null) r.run();
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        if (!isAttachedToWindow() || GlassConfig.lighterMode()) {
            finishHide();
            return;
        }
        final float startAlpha = card.getAlpha();
        final float startScale = card.getScaleX();
        final ValueAnimator closeAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = closeAnim;
        closeAnim.setDuration(220);
        closeAnim.setInterpolator(Spring.LIQUID_CLOSE);
        closeAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            float alpha = clamp01(startAlpha * (1f - t));
            card.setAlpha(alpha);
            setBackgroundColor(Math.round(0x33 * alpha) << 24);
            float s = startScale + (0.9f - startScale) * t;
            card.setScaleX(s);
            card.setScaleY(s);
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
                    finishHide();
                }
            }
        });
        closeAnim.start();
    }

    private void finishHide() {
        setVisibility(GONE);
        setBackgroundColor(0x33000000);
        card.setAlpha(1f);
        card.setScaleX(1f);
        card.setScaleY(1f);
        darkText = false;
        clearAdaptiveViews();
        card.removeAllViews();
        releaseCardFrost();
    }

    private void releaseCardFrost() {
        Drawable bg = card.getBackground();
        card.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    @Override
    protected void onDetachedFromWindow() {
        open = false;
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        darkText = false;
        clearAdaptiveViews();
        releaseCardFrost();
        super.onDetachedFromWindow();
    }

    private View row(Item it) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        r.setBackground(Glass.glassRow(RADIUS - INSET));
        r.setFocusable(true);
        Glass.interactive(r, 1.03f, true);
        TextView t = text(13.5f, 560, 0);
        t.setTextColor(it.destructive ? RED : TEXT);
        t.setDuplicateParentStateEnabled(true);
        t.setText(it.label);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView iv = new ImageView(c);
        iv.setImageResource(it.icon);
        iv.setImageTintList(it.destructive ? RED : TEXT);
        iv.setDuplicateParentStateEnabled(true);
        r.addView(iv, new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15)));
        if (!it.destructive) {
            rowTitles.add(t);
            rowIcons.add(iv);
        }
        r.setOnClickListener(v -> {
            Drawable bg = card.getBackground();
            if (bg instanceof FrostDrawable) {
                float rowNormY = card.getHeight() > 0
                        ? (r.getTop() + r.getHeight() * 0.5f) / card.getHeight()
                        : 0.5f;
                ((FrostDrawable) bg).triggerGlow(0.5f, rowNormY);
            }
            Runnable close = onClose;
            onClose = null;
            hide();
            it.action.run();
            if (close != null && !isOpen()) close.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(ROW_H));
        lp.bottomMargin = Ui.dp(GAP);
        card.addView(r, lp);
        return r;
    }

    private TextView text(float sp, int weight, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(sp);
        t.setTypeface(Ui.font(weight));
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }
}
