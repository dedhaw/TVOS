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
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Control Center panel that drops from the top-right capsule. Clear Liquid Glass surfaces, white on focus. */
final class Dropdown extends FrameLayout {
    /**
     * One spacing system for every panel: a 10dp inset on all sides, 8dp between items, and
     * highlights whose corners are concentric with the panel (radius minus inset). Focused items
     * never grow past the inset, so nothing touches or gets clipped at the panel edge.
     */
    /** Matches Control Center: same width, corner radius and type sizes, so the panels read as one family. */
    private static final int WIDTH = 4 * 48 + 3 * 10, RADIUS = 22, INSET = 8, GAP = 6, ROW_H = 40;
    private static final float ROW_RADIUS = RADIUS - INSET;
    private final LinearLayout card;
    private final ViewOutlineProvider panelOutline = new ViewOutlineProvider() {
        @Override
        public void getOutline(View v, Outline o) {
            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(RADIUS));
        }
    };
    private Runnable onClose;
    private ValueAnimator panelAnim;
    private boolean open;
    private Bitmap behind;
    private int panelColor = 0xFF161A24;
    private int panelWidthDp = WIDTH;
    private boolean isCcGrid;
    private boolean darkText;
    private final List<TextView> adaptiveTitles = new ArrayList<>();
    private final List<TextView> adaptiveSubs = new ArrayList<>();
    private final List<TextView> adaptiveStaticTitles = new ArrayList<>();
    private final List<TextView> adaptiveStaticSubs = new ArrayList<>();
    private final List<ImageView> adaptiveIcons = new ArrayList<>();
    private final List<ImageView> adaptiveStaticIcons = new ArrayList<>();

    Dropdown(Context c) {
        super(c);
        setClickable(true);
        setClipChildren(false);  // focused tiles grow past the panel's edge
        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.panel(RADIUS, 0xB32C2C2E));
        card.setElevation(Ui.dp(20));
        // Every item carries GAP below it, so the bottom padding makes up the rest of the inset.
        card.setPadding(Ui.dp(INSET), Ui.dp(INSET), Ui.dp(INSET), Ui.dp(INSET - GAP));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        LayoutParams lp = new LayoutParams(Ui.dp(WIDTH), LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        lp.topMargin = Ui.dp(28 + ControlBar.HEIGHT + 10);
        lp.rightMargin = Ui.dp(28);
        addView(card, lp);
        setVisibility(GONE);
    }

    boolean isOpen() {
        return open;
    }

    Dropdown begin(Bitmap behind) {
        return begin(behind, WIDTH);
    }

    Dropdown begin(Bitmap behind, int widthDp) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        cancelChildAnimations();
        releaseFrosts();
        clearAdaptiveViews();
        card.removeAllViews();
        card.setAlpha(1f);
        card.setScaleX(1f);
        card.setScaleY(1f);
        card.setTranslationY(0f);
        card.getLayoutParams().width = Ui.dp(widthDp);
        card.requestLayout();
        Bitmap oldBehind = this.behind;
        this.behind = behind;
        if (oldBehind != null && oldBehind != behind) {
            recycleBitmap(oldBehind);
        }
        panelWidthDp = widthDp;
        updatePanelColor(behind, widthDp);
        darkText = !GlassConfig.lighterMode() && Glass.isLightBackdrop(Glass.luma(panelColor), false);
        isCcGrid = false;
        ccHint = null;
        applyPanelFrost(behind);
        card.setOutlineProvider(panelOutline);
        card.setElevation(Ui.dp(20));
        card.setPadding(Ui.dp(INSET), Ui.dp(INSET), Ui.dp(INSET), Ui.dp(INSET - GAP));
        return this;
    }

    void refreshBackdrop(Bitmap newBehind) {
        if (!open) {
            if (newBehind != null && !newBehind.isRecycled()) {
                newBehind.recycle();
            }
            return;
        }
        Bitmap oldBehind = this.behind;
        this.behind = newBehind;
        updatePanelColor(newBehind, panelWidthDp);
        updateAdaptiveState();
        if (isCcGrid && ccGrid != null) {
            for (int i = 0; i < ccGrid.getChildCount(); i++) {
                View t = ccGrid.getChildAt(i);
                float r = (t.getTag() instanceof Float)
                        ? (Float) t.getTag()
                        : (t.getHeight() > 0 ? t.getHeight() / 2f : Ui.dp(CC_RADIUS));
                applyTileFrost(t, newBehind, r);
            }
        } else {
            applyPanelFrost(newBehind);
        }
        if (oldBehind != null && oldBehind != newBehind) {
            recycleBitmap(oldBehind);
        }
    }

    /** Updates live glass surfaces from a caller-owned double buffer without recycling it. */
    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!open || liveSnap == null || liveSnap.isRecycled()) return;
        updatePanelColor(liveSnap, panelWidthDp);
        updateAdaptiveState();
        if (isCcGrid && ccGrid != null) {
            for (int i = 0; i < ccGrid.getChildCount(); i++) {
                View t = ccGrid.getChildAt(i);
                updateFrostDrawableLive(t.getBackground(), liveSnap);
                t.invalidate();
            }
        } else {
            Drawable bg = card.getBackground();
            if (bg instanceof FrostDrawable) {
                ((FrostDrawable) bg).updateLiveSnapshot(liveSnap);
                card.invalidate();
            }
        }
    }

    private static void updateFrostDrawableLive(Drawable d, Bitmap liveSnap) {
        if (d instanceof FrostDrawable) {
            ((FrostDrawable) d).updateLiveSnapshot(liveSnap);
        } else if (d instanceof android.graphics.drawable.DrawableContainer) {
            Drawable.ConstantState cs = d.getConstantState();
            if (cs instanceof android.graphics.drawable.DrawableContainer.DrawableContainerState) {
                Drawable[] children = ((android.graphics.drawable.DrawableContainer.DrawableContainerState) cs).getChildren();
                if (children != null) {
                    for (Drawable child : children) {
                        if (child instanceof FrostDrawable) {
                            ((FrostDrawable) child).updateLiveSnapshot(liveSnap);
                        }
                    }
                }
            }
        }
    }

    private void updatePanelColor(Bitmap snapSource, int widthDp) {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        panelColor = Glass.snapshotColor(snapSource,
                screenW - Ui.dp(28) - Ui.dp(widthDp),
                Ui.dp(28 + ControlBar.HEIGHT + 10),
                Ui.dp(widthDp),
                Ui.dp(240),
                screenW,
                screenH);
    }

    private void applyPanelFrost(Bitmap snapSource) {
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : snapSource;
        GlassOptics popOptics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        FrostDrawable fd = new FrostDrawable(card, snap, Ui.dp(RADIUS),
                GlassConfig.panelWashTop(cl), GlassConfig.panelWashBottom(cl),
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), popOptics);
        if (snap != null) fd.bakeRefractionAsync(snap, popOptics);
        Drawable oldBg = card.getBackground();
        card.setBackground(fd);
        if (oldBg instanceof FrostDrawable) {
            ((FrostDrawable) oldBg).releaseRefracted();
        }
    }

    private void applyTileFrost(View t, Bitmap snapSource, float r) {
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : snapSource;
        GlassOptics tileOptics = GlassOptics.clearPill(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        int washTop = GlassConfig.lighterMode() ? 0xD90A0A0C : GlassConfig.pillWashTop(cl);
        int washBottom = GlassConfig.lighterMode() ? 0xE60A0A0C : GlassConfig.pillWashBottom(cl);
        FrostDrawable fd = new FrostDrawable(t, snap, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), tileOptics);
        if (snap != null) fd.bakeRefractionAsync(snap, tileOptics);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_focused}, Glass.settingsWhitePx(r));
        bg.addState(new int[] {}, fd);
        bg.setEnterFadeDuration(150);
        bg.setExitFadeDuration(150);
        Drawable oldBg = t.getBackground();
        t.setBackground(bg);
        t.jumpDrawablesToCurrentState();
        releaseFrostDrawable(oldBg);
    }

    private void recycleBitmap(Bitmap b) {
        if (b == null || b.isRecycled()) return;
        if (isAttachedToWindow()) {
            post(() -> {
                if (!b.isRecycled()) b.recycle();
            });
        } else {
            b.recycle();
        }
    }

    int panelColor() {
        return panelColor;
    }

    Dropdown header(int icon, CharSequence title, CharSequence subtitle) {
        LinearLayout h = line(icon, title, subtitle, false);
        h.setPadding(Ui.dp(10), Ui.dp(2), Ui.dp(10), Ui.dp(8));
        card.addView(h);
        View div = new View(getContext());
        div.setBackgroundColor(0x26FFFFFF);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(0.75f)));
        dl.setMargins(Ui.dp(10), 0, Ui.dp(10), Ui.dp(GAP));
        card.addView(div, dl);
        return this;
    }

    Dropdown section(String text) {
        TextView t = text(9.5f, 650, darkText ? 0x99141418 : 0x99FFFFFF);
        adaptiveStaticSubs.add(t);
        t.setText(text.toUpperCase());
        t.setLetterSpacing(0.08f);
        t.setPadding(Ui.dp(10), Ui.dp(GAP), 0, Ui.dp(GAP / 2f + 2));
        card.addView(t);
        return this;
    }

    Dropdown row(int icon, CharSequence title, CharSequence subtitle, Runnable click) {
        LinearLayout r = line(icon, title, subtitle, true);
        r.setOnClickListener(v -> {
            triggerCardGlow(v);
            if (click != null) click.run();
        });
        // Every row is the same height, one line or two, so the list reads as an even stack.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(ROW_H));
        lp.bottomMargin = Ui.dp(GAP);
        card.addView(r, lp);
        return this;
    }

    Dropdown rowBadge(int icon, CharSequence title, CharSequence subtitle, String badge, boolean active,
                      Runnable click) {
        LinearLayout r = line(icon, title, subtitle, true);
        if (!TextUtils.isEmpty(badge)) {
            TextView b = text(9.5f, 620, 0);
            b.setText(badge);
            b.setGravity(Gravity.CENTER);
            b.setPadding(Ui.dp(8), Ui.dp(2.5f), Ui.dp(8), Ui.dp(2.5f));
            b.setDuplicateParentStateEnabled(true);
            b.setTextColor(new ColorStateList(
                    new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                    active ? new int[] {0xFFFFFFFF, 0xFF0A84FF} : new int[] {0xB3000000, 0x99FFFFFF}));
            GradientDrawable focusedBg = new GradientDrawable();
            focusedBg.setCornerRadius(Ui.dp(99));
            focusedBg.setColor(active ? 0xFF0A84FF : 0x16000000);
            GradientDrawable idleBg = new GradientDrawable();
            idleBg.setCornerRadius(Ui.dp(99));
            idleBg.setColor(active ? 0x260A84FF : 0x1AFFFFFF);
            StateListDrawable pillBg = new StateListDrawable();
            pillBg.addState(new int[] {android.R.attr.state_focused}, focusedBg);
            pillBg.addState(new int[] {}, idleBg);
            b.setBackground(pillBg);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = Ui.dp(8);
            r.addView(b, blp);
        }
        r.setOnClickListener(v -> {
            triggerCardGlow(v);
            if (click != null) click.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(ROW_H));
        lp.bottomMargin = Ui.dp(GAP);
        card.addView(r, lp);
        return this;
    }

    Dropdown addCustom(View v, int heightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                -1, heightDp > 0 ? Ui.dp(heightDp) : LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(GAP);
        card.addView(v, lp);
        return this;
    }

    Dropdown addScrollable(View inner, int maxHeightDp) {
        final int maxPx = Ui.dp(maxHeightDp);
        ScrollView sv = new ScrollView(getContext()) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int capped = (mode == MeasureSpec.UNSPECIFIED) ? maxPx : Math.min(size, maxPx);
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST));
            }
        };
        sv.setVerticalScrollBarEnabled(false);
        sv.setVerticalFadingEdgeEnabled(true);
        sv.setFadingEdgeLength(Ui.dp(12));
        sv.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        sv.setClipToPadding(true);
        sv.setClipChildren(true);
        sv.setFocusable(false);
        sv.addView(inner, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout wrap = new FrameLayout(getContext());
        wrap.setClipChildren(true);
        wrap.setClipToPadding(true);
        wrap.addView(sv, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(GAP);
        card.addView(wrap, lp);
        return this;
    }

    /** Square Control Center toggles, three per row. */
    Dropdown tiles(int[] icons, String[] labels, Runnable[] clicks) {
        return tiles(icons, labels, clicks, 74);
    }

    /** A row of equal tiles; a short height (e.g. ROW_H) makes compact icon-only buttons. */
    Dropdown tiles(int[] icons, String[] labels, Runnable[] clicks, int heightDp) {
        GridLayout g = new GridLayout(getContext());
        g.setColumnCount(3);
        g.setClipChildren(false);
        for (int i = 0; i < icons.length; i++) {
            final int idx = i;
            LinearLayout t = new LinearLayout(getContext());
            t.setOrientation(LinearLayout.VERTICAL);
            t.setGravity(Gravity.CENTER);
            t.setBackground(Glass.clearCard(ROW_RADIUS, panelColor));
            t.setFocusable(true);
            t.setOnClickListener(v -> {
                triggerCardGlow(v);
                clicks[idx].run();
            });
            Glass.lift(t, 1f);
            ImageView iv = new ImageView(getContext());
            iv.setImageResource(icons[i]);
            iv.setImageTintList(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
            adaptiveIcons.add(iv);
            iv.setDuplicateParentStateEnabled(true);
            t.addView(iv, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));
            if (labels[i] != null) {
                TextView l = text(10.5f, 600, 0);
                l.setTextColor(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
                adaptiveTitles.add(l);
                l.setDuplicateParentStateEnabled(true);
                l.setText(labels[i]);
                l.setGravity(Gravity.CENTER);
                l.setPadding(Ui.dp(4), Ui.dp(6), Ui.dp(4), 0);
                t.addView(l);
            }
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            int inner = Ui.dp(WIDTH - 2 * INSET);
            lp.width = (inner - 2 * Ui.dp(GAP)) / 3;
            lp.height = Ui.dp(heightDp);
            lp.setMargins(0, 0, i % 3 < 2 ? Ui.dp(GAP) : 0, Ui.dp(GAP));
            g.addView(t, lp);
        }
        card.addView(g);
        return this;
    }

    // ---- tvOS 26 Control Center grid: 4 columns of 46dp units, 9dp gaps -------------------

    /**
     * tvOS 26 Control Center: no panel behind it; every control is its own floating piece of
     * glass. Power Off is a rounded square, the wide controls are capsules, the shortcuts circles.
     */
    static final int CC_UNIT = 48, CC_GAP = 10;
    static final int CC_WIDTH = 4 * CC_UNIT + 3 * CC_GAP;
    private static final float CC_RADIUS = 22;
    private GridLayout ccGrid;
    private TextView ccHint;

    Dropdown ccGrid() {
        isCcGrid = true;
        releaseViewFrost(card);
        card.setOutlineProvider(null);
        card.setElevation(0);
        card.setPadding(0, 0, 0, 0);
        ccGrid = new GridLayout(getContext());
        ccGrid.setColumnCount(4);
        ccGrid.setClipChildren(false);
        card.addView(ccGrid);
        ccHint = text(10.5f, 550, 0xCCFFFFFF);
        ccHint.setGravity(Gravity.CENTER);
        ccHint.setText("");
        card.addView(ccHint, new LinearLayout.LayoutParams(-1, Ui.dp(18)));
        return this;
    }

    private View ccTile(int row, int col, int rowSpan, int colSpan, Runnable click) {
        return ccTile(row, col, rowSpan, colSpan, click, null);
    }

    private View ccTile(int row, int col, int rowSpan, int colSpan, Runnable click,
                        View.OnFocusChangeListener focusListener) {
        LinearLayout t = new LinearLayout(getContext());
        int w = Ui.dp(colSpan * CC_UNIT + (colSpan - 1) * CC_GAP);
        int h = Ui.dp(rowSpan * CC_UNIT + (rowSpan - 1) * CC_GAP);
        // Rounded square for the big tile; capsules and circles (radius = half height) otherwise.
        final float r = rowSpan > 1 ? Ui.dp(CC_RADIUS) : h / 2f;
        t.setTag(r);
        applyTileFrost(t, behind, r);
        // Explicit outline: the glass drawable has none, which would give a square shadow.
        t.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        t.setElevation(Ui.dp(6));
        t.setFocusable(true);
        t.setOnClickListener(v -> {
            triggerCardGlow(v);
            click.run();
        });
        Glass.interactive(t, 1.06f, true, focusListener != null ? focusListener : (v, hasFocus) -> {
            if (hasFocus && ccHint != null) {
                ccHint.setText("");
            }
        });
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                GridLayout.spec(row, rowSpan), GridLayout.spec(col, colSpan));
        lp.width = w;
        lp.height = h;
        lp.setMargins(0, 0, col + colSpan < 4 ? Ui.dp(CC_GAP) : 0, Ui.dp(CC_GAP));
        ccGrid.addView(t, lp);
        return t;
    }

    private ImageView ccIcon(int res, int sizeDp, ColorStateList tint) {
        ImageView iv = new ImageView(getContext());
        iv.setImageResource(res);
        iv.setImageTintList(tint);
        iv.setDuplicateParentStateEnabled(true);
        iv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(sizeDp), Ui.dp(sizeDp)));
        return iv;
    }

    /** The big square: icon over a label (Power Off). */
    Dropdown ccLarge(int row, int col, int icon, String label, Runnable click) {
        LinearLayout t = (LinearLayout) ccTile(row, col, 2, 2, click);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        ImageView iv = ccIcon(icon, 38, darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        adaptiveIcons.add(iv);
        t.addView(iv);
        TextView l = text(11, 640, 0);
        l.setTextColor(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        adaptiveTitles.add(l);
        l.setDuplicateParentStateEnabled(true);
        l.setText(label);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, Ui.dp(8), 0, 0);
        t.addView(l, new LinearLayout.LayoutParams(-2, -2));
        return this;
    }

    /** A wide tile: icon, then a title over a status line. Returns the status TextView. */
    TextView ccWide(int row, int col, int icon, int iconTint, String title, String status, Runnable click) {
        LinearLayout t = (LinearLayout) ccTile(row, col, 1, 2, click);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(Ui.dp(14), 0, Ui.dp(10), 0);
        // Monochrome icons adapt to light/dark glass; coloured ones keep their colour.
        if (iconTint == 0xFFFFFFFF) {
            ImageView iv = ccIcon(icon, 20, darkText ? Glass.FG_LIGHT_BG : Glass.FG);
            adaptiveIcons.add(iv);
            t.addView(iv);
        } else {
            t.addView(ccIcon(icon, 20, ColorStateList.valueOf(iconTint)));
        }
        LinearLayout col2 = new LinearLayout(getContext());
        col2.setOrientation(LinearLayout.VERTICAL);
        col2.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = Ui.dp(9);
        t.addView(col2, cl);
        TextView a = text(11, 640, 0);
        a.setTextColor(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        adaptiveTitles.add(a);
        a.setDuplicateParentStateEnabled(true);
        a.setText(title);
        if (status == null) {  // title-only tiles wrap to two lines, like "Do Not / Disturb"
            a.setSingleLine(false);
            a.setMaxLines(2);
        }
        col2.addView(a);
        if (status == null) return a;
        TextView b = text(9.5f, 500, 0);
        b.setTextColor(darkText ? Glass.SUB_LIGHT_BG : Glass.SUB_DARK_BG);
        adaptiveSubs.add(b);
        b.setDuplicateParentStateEnabled(true);
        b.setText(status);
        b.setPadding(0, Ui.dp(2), 0, 0);
        col2.addView(b);
        return b;
    }

    /** A small square icon button. */
    Dropdown ccSmall(int row, int col, int icon, Runnable click) {
        return ccSmall(row, col, icon, null, click);
    }

    /** A small square icon button with a hover hint label shown below the Control Center grid. */
    Dropdown ccSmall(int row, int col, int icon, String label, Runnable click) {
        LinearLayout t = (LinearLayout) ccTile(row, col, 1, 1, click, (v, hasFocus) -> {
            if (ccHint != null) {
                ccHint.setText(hasFocus && label != null ? label : "");
            }
        });
        t.setGravity(Gravity.CENTER);
        ImageView iv = ccIcon(icon, 19, darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        adaptiveIcons.add(iv);
        t.addView(iv);
        return this;
    }

    /** Control Center tiles arrive one after another, each popping in on a spring. */
    private void cascade() {
        if (GlassConfig.lighterMode() || ccGrid == null || ccGrid.getParent() != card) return;
        for (int i = 0; i < ccGrid.getChildCount(); i++) {
            final View t = ccGrid.getChildAt(i);
            t.animate().cancel();
            t.setAlpha(0f);
            t.setScaleX(0.86f);
            t.setScaleY(0.86f);
            t.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(20 + i * 18L).setDuration(320)
                    .setInterpolator(Spring.LIQUID_OPEN)
                    .setUpdateListener(a -> t.setAlpha(clamp01(t.getAlpha())))
                    .start();
        }
    }

    void show(Runnable onClose) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        this.onClose = onClose;
        this.open = true;
        setVisibility(VISIBLE);
        int pw = card.getWidth() > 0 ? card.getWidth()
                : (card.getLayoutParams().width > 0 ? card.getLayoutParams().width : Ui.dp(290));
        card.setPivotX(pw);
        card.setPivotY(0);
        card.setAlpha(0f);
        final ValueAnimator openAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = openAnim;
        if (GlassConfig.lighterMode()) {
            card.setScaleX(1f);
            card.setScaleY(1f);
            card.setTranslationY(0f);
            openAnim.setDuration(140);
            openAnim.setInterpolator(AppTile.EASE);
            openAnim.addUpdateListener(a -> card.setAlpha(clamp01((float) a.getAnimatedValue())));
        } else {
            final float startScale = 0.92f;
            final float startTy = -Ui.dp(8);
            card.setScaleX(startScale);
            card.setScaleY(startScale);
            card.setTranslationY(startTy);
            cascade();
            openAnim.setDuration(360);
            openAnim.setInterpolator(Spring.LIQUID_OPEN);
            openAnim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                card.setAlpha(clamp01(t));
                float s = startScale + (1f - startScale) * t;
                card.setScaleX(s);
                card.setScaleY(s);
                card.setTranslationY(startTy * (1f - t));
            });
        }
        openAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == openAnim) panelAnim = null;
            }
        });
        openAnim.start();
        post(() -> {
            if (!open) return;
            View first = firstFocusable(card);
            if (first != null) first.requestFocus();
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
        final float startTy = card.getTranslationY();
        final float endTy = -Ui.dp(8);
        final ValueAnimator closeAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = closeAnim;
        closeAnim.setDuration(240);
        closeAnim.setInterpolator(Spring.LIQUID_CLOSE);
        closeAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            card.setAlpha(clamp01(startAlpha * (1f - t)));
            float s = startScale + (0.92f - startScale) * t;
            card.setScaleX(s);
            card.setScaleY(s);
            card.setTranslationY(startTy + (endTy - startTy) * t);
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
        Bitmap oldBehind = this.behind;
        this.behind = null;
        isCcGrid = false;
        ccHint = null;
        cancelChildAnimations();
        card.setAlpha(1f);
        card.setScaleX(1f);
        card.setScaleY(1f);
        card.setTranslationY(0f);
        releaseFrosts();
        clearAdaptiveViews();
        card.removeAllViews();
        recycleBitmap(oldBehind);
    }

    private void cancelChildAnimations() {
        card.animate().cancel();
        if (ccGrid != null) {
            for (int i = 0; i < ccGrid.getChildCount(); i++) {
                ccGrid.getChildAt(i).animate().cancel();
            }
        }
    }

    private void releaseFrosts() {
        releaseViewFrost(card);
        ccGrid = null;
    }

    private static void releaseFrostDrawable(Drawable d) {
        if (d instanceof FrostDrawable) {
            ((FrostDrawable) d).releaseRefracted();
        } else if (d instanceof android.graphics.drawable.DrawableContainer) {
            Drawable.ConstantState cs = d.getConstantState();
            if (cs instanceof android.graphics.drawable.DrawableContainer.DrawableContainerState) {
                Drawable[] children = ((android.graphics.drawable.DrawableContainer.DrawableContainerState) cs).getChildren();
                if (children != null) {
                    for (Drawable child : children) {
                        if (child instanceof FrostDrawable) {
                            ((FrostDrawable) child).releaseRefracted();
                        }
                    }
                }
            }
        }
    }

    private static void releaseViewFrost(View v) {
        if (v == null) return;
        Drawable bg = v.getBackground();
        v.setBackground(null);
        releaseFrostDrawable(bg);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                releaseViewFrost(g.getChildAt(i));
            }
        }
    }

    private void triggerCardGlow(View target) {
        if (target != null) {
            Drawable tbg = target.getBackground();
            if (tbg instanceof StateListDrawable) tbg = tbg.getCurrent();
            if (tbg instanceof FrostDrawable) {
                ((FrostDrawable) tbg).triggerGlow(0.5f, 0.5f);
            }
        }
        Drawable cardBg = card.getBackground();
        if (!(cardBg instanceof FrostDrawable)) return;
        FrostDrawable fd = (FrostDrawable) cardBg;
        int cw = card.getWidth(), ch = card.getHeight();
        if (cw > 0 && ch > 0 && target != null) {
            float cx = target.getWidth() * 0.5f;
            float cy = target.getHeight() * 0.5f;
            View cur = target;
            while (cur != null && cur != card) {
                cx += cur.getLeft();
                cy += cur.getTop();
                ViewParent p = cur.getParent();
                cur = p instanceof View ? (View) p : null;
            }
            if (cur == card) {
                fd.triggerGlow(cx / cw, cy / ch);
                return;
            }
        }
        fd.triggerGlow(0.5f, 0.5f);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    @Override
    protected void onDetachedFromWindow() {
        open = false;
        isCcGrid = false;
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        cancelChildAnimations();
        releaseFrosts();
        Bitmap oldBehind = this.behind;
        this.behind = null;
        if (oldBehind != null && !oldBehind.isRecycled()) {
            oldBehind.recycle();
        }
        super.onDetachedFromWindow();
    }

    private static View firstFocusable(android.view.ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View v = g.getChildAt(i);
            if (v.isFocusable()) return v;
            if (v instanceof android.view.ViewGroup) {
                View f = firstFocusable((android.view.ViewGroup) v);
                if (f != null) return f;
            }
        }
        return null;
    }

    private LinearLayout line(int icon, CharSequence title, CharSequence subtitle, boolean focusable) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        if (focusable) {
            r.setBackground(Glass.clearCard(ROW_RADIUS, panelColor));
            r.setFocusable(true);
            Glass.lift(r, 1f);
        }
        ImageView iv = new ImageView(c);
        iv.setImageResource(icon);
        if (focusable) {
            iv.setImageTintList(new ColorStateList(
                    new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                    new int[] {0xFF0A84FF, 0xFF64B5FF}));
        } else {
            iv.setImageTintList(ColorStateList.valueOf(darkText ? 0xE6141418 : 0xFFFFFFFF));
            adaptiveStaticIcons.add(iv);
        }
        iv.setDuplicateParentStateEnabled(true);
        r.addView(iv, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = Ui.dp(12);
        r.addView(col, cl);
        TextView t = text(focusable ? 11 : 12.5f, 640, 0);
        if (focusable) {
            t.setTextColor(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
            adaptiveTitles.add(t);
        } else {
            t.setTextColor(darkText ? 0xE6141418 : 0xFFFFFFFF);
            adaptiveStaticTitles.add(t);
        }
        t.setDuplicateParentStateEnabled(true);
        t.setText(title);
        col.addView(t);
        if (!TextUtils.isEmpty(subtitle)) {
            TextView s = text(9.5f, 500, 0);
            if (focusable) {
                s.setTextColor(darkText ? Glass.SUB_LIGHT_BG : Glass.SUB_DARK_BG);
                adaptiveSubs.add(s);
            } else {
                s.setTextColor(darkText ? 0x99141418 : 0x99FFFFFF);
                adaptiveStaticSubs.add(s);
            }
            s.setDuplicateParentStateEnabled(true);
            s.setText(subtitle);
            s.setPadding(0, Ui.dp(1.5f), 0, 0);
            col.addView(s);
        }
        return r;
    }

    private void clearAdaptiveViews() {
        adaptiveTitles.clear();
        adaptiveSubs.clear();
        adaptiveStaticTitles.clear();
        adaptiveStaticSubs.clear();
        adaptiveIcons.clear();
        adaptiveStaticIcons.clear();
    }

    private void updateAdaptiveState() {
        boolean nextDark = !GlassConfig.lighterMode()
                && Glass.isLightBackdrop(Glass.luma(panelColor), darkText);
        if (nextDark != darkText) {
            darkText = nextDark;
            applyAdaptiveText(darkText);
        }
    }

    private void applyAdaptiveText(boolean dark) {
        ColorStateList titleFg = dark ? Glass.FG_LIGHT_BG : Glass.FG;
        ColorStateList subFg = dark ? Glass.SUB_LIGHT_BG : Glass.SUB_DARK_BG;
        int staticTitle = dark ? 0xE6141418 : 0xFFFFFFFF;
        int staticSub = dark ? 0x99141418 : 0x99FFFFFF;
        for (int i = 0; i < adaptiveTitles.size(); i++) {
            adaptiveTitles.get(i).setTextColor(titleFg);
        }
        for (int i = 0; i < adaptiveSubs.size(); i++) {
            adaptiveSubs.get(i).setTextColor(subFg);
        }
        for (int i = 0; i < adaptiveStaticTitles.size(); i++) {
            adaptiveStaticTitles.get(i).setTextColor(staticTitle);
        }
        for (int i = 0; i < adaptiveStaticSubs.size(); i++) {
            adaptiveStaticSubs.get(i).setTextColor(staticSub);
        }
        for (int i = 0; i < adaptiveIcons.size(); i++) {
            adaptiveIcons.get(i).setImageTintList(titleFg);
        }
        if (!adaptiveStaticIcons.isEmpty()) {
            ColorStateList staticIconTint = ColorStateList.valueOf(staticTitle);
            for (int i = 0; i < adaptiveStaticIcons.size(); i++) {
                adaptiveStaticIcons.get(i).setImageTintList(staticIconTint);
            }
        }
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
