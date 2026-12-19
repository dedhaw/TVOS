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
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** A tvOS-style glass action sheet: dark frosted card, the focused row turns white. */
final class MenuOverlay extends FrameLayout {
    private static final int RADIUS = 28;
    private final LinearLayout card;
    private Runnable onClose;
    private ValueAnimator panelAnim;
    private boolean open;
    private boolean darkText;
    private TextView titleView, subView;
    private final List<TextView> rowViews = new ArrayList<>();
    private final int[] lumaLoc = new int[2];

    MenuOverlay(Context c) {
        super(c);
        setBackgroundColor(0x66000000);
        setClickable(true);
        setClipChildren(false);
        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        int padH = Ui.dp(10);
        card.setPadding(padH, Ui.dp(22), padH, Ui.dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(RADIUS));
        bg.setColor(0xF02C2C2E);
        bg.setStroke(Math.max(1, Ui.dp(0.75f)), 0x33FFFFFF);
        card.setBackground(bg);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(RADIUS));
            }
        });
        card.setElevation(Ui.dp(24));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        addView(card, new LayoutParams(Ui.dp(400), LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setVisibility(GONE);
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
        titleView = null;
        subView = null;
        rowViews.clear();
    }

    private void updateDarkText(Bitmap snap) {
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int l, t, w, h;
        if (card != null && card.getWidth() > 0 && card.getHeight() > 0 && isShown()) {
            card.getLocationOnScreen(lumaLoc);
            l = lumaLoc[0];
            t = lumaLoc[1];
            w = card.getWidth();
            h = card.getHeight();
        } else {
            w = Ui.dp(340);
            h = Ui.dp(260);
            l = (sw - w) / 2;
            t = (sh - h) / 2;
        }
        boolean next = !GlassConfig.lighterMode() && snap != null && !snap.isRecycled()
                && Glass.isLightBackdrop(Glass.regionLuma(snap, l, t, w, h, sw, sh), darkText);
        if (next != darkText) {
            darkText = next;
            applyAdaptiveColors();
        }
    }

    private void applyAdaptiveColors() {
        if (titleView != null) {
            titleView.setTextColor(darkText ? 0xE6141418 : 0xFFFFFFFF);
        }
        if (subView != null) {
            subView.setTextColor(darkText ? 0x99141418 : 0x99FFFFFF);
        }
        ColorStateList rowFg = darkText ? Glass.FG_LIGHT_BG : Glass.FG;
        for (int i = 0, n = rowViews.size(); i < n; i++) {
            rowViews.get(i).setTextColor(rowFg);
        }
    }

    void show(String title, String subtitle, String[] items, IntConsumer onPick, Runnable onClose) {
        show(title, subtitle, items, null, onPick, onClose);
    }

    void show(String title, String subtitle, String[] items, Bitmap behind, IntConsumer onPick, Runnable onClose) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        releaseCardFrost();
        this.open = true;
        this.onClose = onClose;
        this.darkText = false;
        clearAdaptiveViews();
        card.removeAllViews();
        setBackgroundColor(0x66000000);
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : behind;
        GlassOptics optics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        FrostDrawable fd = new FrostDrawable(card, snap, Ui.dp(RADIUS),
                GlassConfig.panelWashTop(cl), GlassConfig.panelWashBottom(cl),
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), optics);
        card.setBackground(fd);
        if (snap != null) fd.bakeRefractionAsync(snap, optics);
        updateDarkText(behind);
        Context c = getContext();

        TextView t = titleView = new TextView(c);
        t.setText(title);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(21);
        t.setTypeface(Ui.font(700));
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        card.addView(t);
        if (subtitle != null) {
            TextView s = subView = new TextView(c);
            s.setText(subtitle);
            s.setTextColor(0x99FFFFFF);
            s.setTextSize(13);
            s.setTypeface(Ui.font(450));
            s.setGravity(Gravity.CENTER);
            s.setPadding(Ui.dp(8), Ui.dp(4), Ui.dp(8), 0);
            card.addView(s);
        }
        View spacer = new View(c);
        card.addView(spacer, new LinearLayout.LayoutParams(1, Ui.dp(14)));

        FrameLayout scrollWrap = new FrameLayout(c);
        scrollWrap.setClipChildren(true);
        scrollWrap.setClipToPadding(true);

        final int maxScrollH = Ui.dp(360);
        ScrollView sv = new ScrollView(c) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int capped = mode == MeasureSpec.UNSPECIFIED ? maxScrollH : Math.min(size, maxScrollH);
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST));
            }
        };
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        sv.setFocusable(false);

        LinearLayout rowsBox = new LinearLayout(c);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        rowsBox.setPadding(Ui.dp(12), Ui.dp(4), Ui.dp(12), Ui.dp(4));
        rowsBox.setClipChildren(false);
        rowsBox.setClipToPadding(false);

        ColorStateList text = darkText ? Glass.FG_LIGHT_BG : Glass.FG;
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView row = new TextView(c);
            row.setText(items[i]);
            row.setTextSize(17);
            row.setTypeface(Ui.font(560));
            row.setTextColor(text);
            row.setGravity(Gravity.CENTER);
            row.setPadding(Ui.dp(18), Ui.dp(12), Ui.dp(18), Ui.dp(12));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(Glass.row(14));
            Glass.interactive(row, 1.04f, true, null);
            row.setOnClickListener(v -> {
                triggerCardGlow(v);
                hide(false);
                onPick.accept(idx);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = Ui.dp(4);
            rowsBox.addView(row, lp);
            rowViews.add(row);
        }
        sv.addView(rowsBox, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        scrollWrap.addView(sv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        card.addView(scrollWrap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        applyAdaptiveColors();

        setVisibility(VISIBLE);
        setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        final ValueAnimator openAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = openAnim;
        openAnim.setDuration(340);
        openAnim.setInterpolator(Spring.LIQUID_OPEN);
        openAnim.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            setAlpha(Math.max(0f, Math.min(1f, v)));
            float s = 0.94f + 0.06f * v;
            card.setScaleX(s);
            card.setScaleY(s);
        });
        openAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == openAnim) panelAnim = null;
            }
        });
        openAnim.start();
        View first = rowViews.isEmpty() ? null : rowViews.get(0);
        if (first != null) first.requestFocus();
    }

    /** @param notify run the close callback (used for Back; picks handle their own focus). */
    void hide(boolean notify) {
        if (!open) return;
        open = false;
        Runnable r = onClose;
        onClose = null;
        if (notify && r != null) r.run();
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        if (!isAttachedToWindow() || GlassConfig.lighterMode()) {
            finishHide();
            return;
        }
        final float startAlpha = getAlpha();
        final float startScale = card.getScaleX();
        final ValueAnimator closeAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = closeAnim;
        closeAnim.setDuration(240);
        closeAnim.setInterpolator(Spring.LIQUID_CLOSE);
        closeAnim.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            setAlpha(Math.max(0f, Math.min(1f, startAlpha * (1f - v))));
            float s = startScale + (0.94f - startScale) * v;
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
        setAlpha(1f);
        card.setScaleX(1f);
        card.setScaleY(1f);
        darkText = false;
        clearAdaptiveViews();
        card.removeAllViews();
        releaseCardFrost();
    }

    private void triggerCardGlow(View row) {
        Drawable bg = card.getBackground();
        if (!(bg instanceof FrostDrawable) || card.getHeight() <= 0) return;
        float centerY = row.getHeight() * 0.5f;
        View cur = row;
        while (cur != card) {
            centerY += cur.getTop();
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return;
            View pv = (View) p;
            centerY -= pv.getScrollY();
            cur = pv;
        }
        ((FrostDrawable) bg).triggerGlow(0.5f, centerY / card.getHeight());
    }

    private void releaseCardFrost() {
        Drawable bg = card.getBackground();
        card.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        darkText = false;
        clearAdaptiveViews();
        releaseCardFrost();
        super.onDetachedFromWindow();
    }
}
