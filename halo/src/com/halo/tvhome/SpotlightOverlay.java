package com.halo.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvInputInfo;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Apple tvOS-style Liquid Glass Spotlight search overlay with voice listening state,
 * live-ranked OS/app/input/wallpaper results, and a built-in D-pad TV keyboard.
 */
final class SpotlightOverlay extends FrameLayout {
    interface Host {
        void onSpotlightClosed();
        List<AppEntry> allApps();
        void launchApp(AppEntry e);
        void openInputs();
        void openWifiMenu();
        void openDisplayMenu();
        void openHomeSettings();
        void openWallpaperPicker();
        void openRotation();
        void openHiddenApps();
        void resetLayout();
        void openAppStore();
    }

    private static final int STACK_WIDTH_DP = 560;
    private static final int TOP_MARGIN_DP = 28;
    private static final int BAR_HEIGHT_DP = 50;
    private static final int BAR_RADIUS_DP = 25;
    private static final int CARD_RADIUS_DP = 20;
    private static final int RESULTS_MAX_H_DP = 175;
    private static final int MAX_RESULTS = 12;
    private static final int MAX_QUICK_ITEMS = 6;

    private static final int BLUE = 0xFF0A84FF;
    private static final ColorStateList SUBTITLE_INK = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xB3000000, 0x99FFFFFF});
    private static final ColorStateList BUBBLE_BG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0x1A000000, 0x29FFFFFF});
    private static final ColorStateList BUBBLE_BG_LIGHT = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0x1A000000, 0x1A141418});
    private static final ColorStateList MIC_ACTIVE_INK = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {BLUE, 0xFF409CFF});

    private static final ViewOutlineProvider BAR_OUTLINE = roundOutline(BAR_RADIUS_DP);
    private static final ViewOutlineProvider CARD_OUTLINE = roundOutline(CARD_RADIUS_DP);
    private static final ViewOutlineProvider APP_ICON_OUTLINE = roundOutline(6);

    private static final String[][] ALPHA_KEYS = {
            {"Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"},
            {"A", "S", "D", "F", "G", "H", "J", "K", "L"},
            {"123", "Z", "X", "C", "V", "B", "N", "M", "\u232B"},
            {"Space", "Clear", "Mic", "Go"}
    };
    private static final String[][] SYMBOL_KEYS = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"-", "/", ":", ".", "@", "_", "&", "+", "!"},
            {"ABC", "(", ")", "?", "#", "%", "'", "\"", "\u232B"},
            {"Space", "Clear", "Mic", "Go"}
    };

    private static ViewOutlineProvider roundOutline(final float radiusDp) {
        return new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(radiusDp));
            }
        };
    }

    private static final class MaxHeightScrollView extends ScrollView {
        private final int maxHeightPx;

        MaxHeightScrollView(Context c, int maxHeightPx) {
            super(c);
            this.maxHeightPx = maxHeightPx;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            int capped = mode == MeasureSpec.UNSPECIFIED
                    ? MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
                    : MeasureSpec.makeMeasureSpec(Math.min(size, maxHeightPx), MeasureSpec.AT_MOST);
            super.onMeasure(widthMeasureSpec, capped);
        }
    }

    private static final class SearchItem {
        final String title;
        final String titleLower;
        final String subtitle;
        final String subtitleLower;
        final String keywordsLower;
        final int iconRes;
        final AppEntry app;
        final int order;
        final Runnable action;

        SearchItem(String title, String subtitle, String keywords, int iconRes,
                   AppEntry app, int order, Runnable action) {
            this.title = title != null ? title : "";
            this.titleLower = this.title.toLowerCase(Locale.ROOT);
            this.subtitle = subtitle != null ? subtitle : "";
            this.subtitleLower = this.subtitle.toLowerCase(Locale.ROOT);
            this.keywordsLower = keywords != null ? keywords.toLowerCase(Locale.ROOT) : "";
            this.iconRes = iconRes;
            this.app = app;
            this.order = order;
            this.action = action;
        }
    }

    private static final class RankedMatch {
        final SearchItem item;
        final int score;

        RankedMatch(SearchItem item, int score) {
            this.item = item;
            this.score = score;
        }
    }

    private static final Comparator<RankedMatch> MATCH_ORDER = (a, b) -> {
        if (a.score != b.score) return Integer.compare(b.score, a.score);
        return Integer.compare(a.item.order, b.item.order);
    };

    private final Host host;
    private final LinearLayout stack;
    private final LinearLayout searchBar;
    private final ImageView barIcon;
    private final TextView queryText;
    private final LinearLayout voiceBadge;
    private TextView voiceBadgeLabel;
    private final View[] voiceBars = new View[3];
    private final FrameLayout micBtn;
    private final ImageView micBtnIcon;
    private final FrameLayout clearBtn;
    private final ImageView clearBtnIcon;
    private final FrameLayout resultsCard;
    private final MaxHeightScrollView resultsScroll;
    private final LinearLayout resultsList;
    private final LinearLayout keyboardCard;
    private final TextView[][] keyViews = new TextView[4][];
    private TextView firstKey;

    private final StringBuilder query = new StringBuilder();
    private final List<SearchItem> allItems = new ArrayList<>();
    private final List<SearchItem> quickItems = new ArrayList<>();
    private final List<SearchItem> currentResults = new ArrayList<>();
    private final List<TextView> adaptiveResultTitles = new ArrayList<>();
    private final List<TextView> adaptiveResultSubs = new ArrayList<>();
    private final List<ImageView> adaptiveResultIcons = new ArrayList<>();
    private final List<GradientDrawable> adaptiveResultBubbles = new ArrayList<>();
    private TextView emptyResultView;

    private Bitmap behind;
    private ValueAnimator panelAnim;
    private ValueAnimator voiceAnim;
    private boolean open;
    private boolean voiceMode;
    private boolean symbolsMode;
    private boolean darkText;

    SpotlightOverlay(Context c, Host host) {
        super(c);
        this.host = host;
        setBackgroundColor(0x66000000);
        setClickable(true);
        setClipChildren(false);
        setClipToPadding(false);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setVisibility(GONE);

        stack = new LinearLayout(c);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setClipChildren(false);
        stack.setClipToPadding(false);
        LayoutParams stackLp = new LayoutParams(Ui.dp(STACK_WIDTH_DP), LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        stackLp.topMargin = Ui.dp(TOP_MARGIN_DP);
        addView(stack, stackLp);

        // 1. Spotlight Search Bar
        searchBar = new LinearLayout(c);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(Ui.dp(18), 0, Ui.dp(10), 0);
        searchBar.setOutlineProvider(BAR_OUTLINE);
        searchBar.setElevation(Ui.dp(20));
        searchBar.setClipChildren(false);
        searchBar.setClipToPadding(false);
        stack.addView(searchBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(BAR_HEIGHT_DP)));

        barIcon = new ImageView(c);
        barIcon.setImageResource(R.drawable.ic_search);
        barIcon.setImageTintList(ColorStateList.valueOf(0xE6FFFFFF));
        LinearLayout.LayoutParams barIconLp = new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18));
        barIconLp.rightMargin = Ui.dp(12);
        searchBar.addView(barIcon, barIconLp);

        queryText = new TextView(c);
        queryText.setTextSize(15f);
        queryText.setTypeface(Ui.font(550));
        queryText.setSingleLine(true);
        queryText.setEllipsize(TextUtils.TruncateAt.END);
        queryText.setIncludeFontPadding(false);
        searchBar.addView(queryText, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        voiceBadge = buildVoiceBadge(c);
        voiceBadge.setVisibility(GONE);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = Ui.dp(8);
        searchBar.addView(voiceBadge, badgeLp);

        micBtnIcon = new ImageView(c);
        micBtn = makeBarButton(c, micBtnIcon, R.drawable.ic_mic, 15, () -> setVoiceMode(!voiceMode));
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(Ui.dp(32), Ui.dp(32));
        micLp.leftMargin = Ui.dp(8);
        searchBar.addView(micBtn, micLp);

        clearBtnIcon = new ImageView(c);
        clearBtnIcon.setImageTintList(Glass.FG);
        clearBtn = makeBarButton(c, clearBtnIcon, R.drawable.ic_x, 13, this::clearQuery);
        clearBtn.setVisibility(GONE);
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(Ui.dp(32), Ui.dp(32));
        clearLp.leftMargin = Ui.dp(6);
        searchBar.addView(clearBtn, clearLp);

        // 2. Results Card
        resultsCard = new FrameLayout(c);
        resultsCard.setOutlineProvider(CARD_OUTLINE);
        resultsCard.setClipToOutline(true);
        resultsCard.setElevation(Ui.dp(18));
        resultsCard.setClipChildren(true);
        resultsCard.setClipToPadding(true);
        LinearLayout.LayoutParams resultsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        resultsLp.topMargin = Ui.dp(10);
        stack.addView(resultsCard, resultsLp);

        resultsScroll = new MaxHeightScrollView(c, Ui.dp(RESULTS_MAX_H_DP));
        resultsScroll.setVerticalScrollBarEnabled(false);
        resultsScroll.setVerticalFadingEdgeEnabled(true);
        resultsScroll.setFadingEdgeLength(Ui.dp(12));
        resultsScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        resultsScroll.setClipToOutline(true);
        resultsScroll.setClipChildren(true);
        resultsScroll.setClipToPadding(true);
        resultsCard.addView(resultsScroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        resultsList = new LinearLayout(c);
        resultsList.setOrientation(LinearLayout.VERTICAL);
        resultsList.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        resultsList.setClipChildren(false);
        resultsList.setClipToPadding(false);
        resultsScroll.addView(resultsList, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        // 3. Built-in On-Screen TV Keyboard
        keyboardCard = new LinearLayout(c);
        keyboardCard.setOrientation(LinearLayout.VERTICAL);
        keyboardCard.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        keyboardCard.setOutlineProvider(CARD_OUTLINE);
        keyboardCard.setElevation(Ui.dp(18));
        keyboardCard.setClipChildren(false);
        keyboardCard.setClipToPadding(false);
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        kbLp.topMargin = Ui.dp(10);
        stack.addView(keyboardCard, kbLp);

        buildKeyboard(c);
    }

    private LinearLayout buildVoiceBadge(Context c) {
        LinearLayout badge = new LinearLayout(c);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(Ui.dp(9), Ui.dp(5), Ui.dp(9), Ui.dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(12));
        bg.setColor(0x290A84FF);
        bg.setStroke(Math.max(1, Ui.dp(0.75f)), 0x660A84FF);
        badge.setBackground(bg);

        for (int i = 0; i < voiceBars.length; i++) {
            View bar = new View(c);
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(Ui.dp(1.5f));
            pill.setColor(BLUE);
            bar.setBackground(pill);
            bar.setPivotY(Ui.dp(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(2.5f), Ui.dp(12));
            lp.rightMargin = Ui.dp(i == voiceBars.length - 1 ? 6 : 2.5f);
            badge.addView(bar, lp);
            voiceBars[i] = bar;
        }

        TextView label = new TextView(c);
        label.setText("Listening");
        label.setTextSize(11f);
        label.setTypeface(Ui.font(600));
        label.setTextColor(0xFFD6EEFF);
        label.setIncludeFontPadding(false);
        label.setSingleLine(true);
        voiceBadgeLabel = label;
        badge.addView(label);
        return badge;
    }

    private FrameLayout makeBarButton(Context c, ImageView icon, int res, int iconDp, Runnable onClick) {
        FrameLayout btn = new FrameLayout(c);
        btn.setBackground(Glass.button(16, 0x24FFFFFF));
        btn.setFocusable(true);
        btn.setClickable(true);
        icon.setImageResource(res);
        icon.setImageTintList(Glass.FG);
        icon.setDuplicateParentStateEnabled(true);
        btn.addView(icon, new FrameLayout.LayoutParams(Ui.dp(iconDp), Ui.dp(iconDp), Gravity.CENTER));
        Glass.interactive(btn, 1.08f, true);
        btn.setOnClickListener(v -> {
            triggerCardGlow(searchBar, v);
            onClick.run();
        });
        return btn;
    }

    private void buildKeyboard(Context c) {
        keyboardCard.removeAllViews();
        for (int r = 0; r < ALPHA_KEYS.length; r++) {
            String[] rowLabels = ALPHA_KEYS[r];
            keyViews[r] = new TextView[rowLabels.length];

            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            if (r == 1) {
                row.setPadding(Ui.dp(18), 0, Ui.dp(18), 0);
            }

            for (int i = 0; i < rowLabels.length; i++) {
                final int rowIdx = r;
                final int colIdx = i;
                TextView key = new TextView(c);
                key.setGravity(Gravity.CENTER);
                key.setTextColor(Glass.FG);
                key.setTypeface(Ui.font(600));
                key.setSingleLine(true);
                key.setIncludeFontPadding(false);
                key.setFocusable(true);
                key.setClickable(true);
                key.setBackground(Glass.button(8, 0x24FFFFFF));
                Glass.interactive(key, 1.08f, true);
                key.setOnClickListener(v -> onKeyPressed(rowIdx, colIdx, v));

                float weight = keyWeight(r, rowLabels[i]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(36), weight);
                int halfGap = Ui.dp(2.5f);
                lp.leftMargin = i == 0 ? 0 : halfGap;
                lp.rightMargin = i == rowLabels.length - 1 ? 0 : halfGap;
                row.addView(key, lp);
                keyViews[r][i] = key;
            }

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = r == ALPHA_KEYS.length - 1 ? 0 : Ui.dp(6);
            keyboardCard.addView(row, rowLp);
        }
        firstKey = keyViews[0][0];
        refreshKeyLabels();
    }

    private static float keyWeight(int row, String label) {
        if (row == 2 && ("123".equals(label) || "\u232B".equals(label))) return 1.45f;
        if (row == 3) {
            if ("Space".equals(label)) return 3.4f;
            if ("Go".equals(label)) return 1.35f;
            return 1.2f;
        }
        return 1f;
    }

    private void refreshKeyLabels() {
        String[][] layout = symbolsMode ? SYMBOL_KEYS : ALPHA_KEYS;
        for (int r = 0; r < layout.length; r++) {
            for (int c = 0; c < layout[r].length; c++) {
                String label = layout[r][c];
                TextView tv = keyViews[r][c];
                tv.setText(label);
                tv.setTextSize(label.length() > 1 ? 12.5f : 14f);
            }
        }
    }

    private void onKeyPressed(int row, int col, View keyView) {
        triggerCardGlow(keyboardCard, keyView);
        String label = (symbolsMode ? SYMBOL_KEYS : ALPHA_KEYS)[row][col];
        if ("123".equals(label) || "ABC".equals(label)) {
            symbolsMode = !symbolsMode;
            refreshKeyLabels();
            return;
        }
        if ("Mic".equals(label)) {
            setVoiceMode(!voiceMode);
            return;
        }
        if (voiceMode) {
            setVoiceMode(false);
        }
        if ("\u232B".equals(label)) {
            deleteLastChar();
            return;
        }
        if ("Clear".equals(label)) {
            clearQuery();
            return;
        }
        if ("Space".equals(label)) {
            if (query.length() > 0 && query.charAt(query.length() - 1) != ' ') {
                appendChar(' ');
            }
            return;
        }
        if ("Go".equals(label)) {
            if (!currentResults.isEmpty()) {
                currentResults.get(0).action.run();
            }
            return;
        }
        appendChar(symbolsMode ? label.charAt(0) : Character.toLowerCase(label.charAt(0)));
    }

    boolean isOpen() {
        return open;
    }

    void open(boolean voiceMode, Bitmap behind) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        stopVoiceAnim();
        this.open = true;
        this.symbolsMode = false;
        this.query.setLength(0);
        refreshKeyLabels();
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);

        swapBehind(behind);
        applyAllGlass(behind);
        updateAdaptiveBackdrop(behind);
        buildIndex();
        setVoiceMode(voiceMode);
        updateQueryUi();
        updateResults();

        setVisibility(VISIBLE);
        setAlpha(0f);
        stack.setScaleX(0.95f);
        stack.setScaleY(0.95f);
        stack.setTranslationY(-Ui.dp(14));

        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = anim;
        anim.setDuration(320);
        anim.setInterpolator(Spring.LIQUID_OPEN);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            setAlpha(Math.max(0f, Math.min(1f, t)));
            float s = 0.95f + 0.05f * t;
            stack.setScaleX(s);
            stack.setScaleY(s);
            stack.setTranslationY(-Ui.dp(14) * (1f - t));
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == anim) panelAnim = null;
            }
        });
        anim.start();
        focusDefault();
    }

    void close() {
        if (!open) return;
        open = false;
        stopVoiceAnim();
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        if (host != null) host.onSpotlightClosed();
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        if (!isAttachedToWindow() || GlassConfig.lighterMode()) {
            finishClose();
            return;
        }
        final float startAlpha = getAlpha();
        final float startScale = stack.getScaleX();
        final float startTy = stack.getTranslationY();
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = anim;
        anim.setDuration(220);
        anim.setInterpolator(Spring.LIQUID_CLOSE);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            setAlpha(Math.max(0f, Math.min(1f, startAlpha * (1f - t))));
            float s = startScale + (0.95f - startScale) * t;
            stack.setScaleX(s);
            stack.setScaleY(s);
            stack.setTranslationY(startTy + (-Ui.dp(10) - startTy) * t);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (panelAnim == anim) panelAnim = null;
                if (!cancelled && !open) {
                    finishClose();
                }
            }
        });
        anim.start();
    }

    private void finishClose() {
        setVisibility(GONE);
        setAlpha(1f);
        stack.setScaleX(1f);
        stack.setScaleY(1f);
        stack.setTranslationY(0f);
        resultsList.removeAllViews();
        clearAdaptiveResultRefs();
        allItems.clear();
        quickItems.clear();
        currentResults.clear();
        releaseAllFrosts();
        releaseBehind(true);
    }

    void focusDefault() {
        if (!open) return;
        if (firstKey != null && firstKey.isFocusable() && firstKey.isShown()) {
            firstKey.requestFocus();
        }
    }

    void refreshBackdrop(Bitmap snapshot) {
        if (!open) {
            if (snapshot != null && !snapshot.isRecycled()) {
                snapshot.recycle();
            }
            return;
        }
        swapBehind(snapshot);
        applyAllGlass(snapshot);
        updateAdaptiveBackdrop(snapshot);
    }

    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!open || liveSnap == null || liveSnap.isRecycled()) return;
        updateFrostLive(searchBar, liveSnap);
        updateFrostLive(resultsCard, liveSnap);
        updateFrostLive(keyboardCard, liveSnap);
        updateAdaptiveBackdrop(liveSnap);
    }

    private void updateAdaptiveBackdrop(Bitmap snap) {
        boolean nextDark = false;
        if (!GlassConfig.lighterMode() && snap != null && !snap.isRecycled()) {
            int sw = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
            int sh = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
            if (sw > 0 && sh > 0) {
                int regW = stack.getWidth() > 0 ? stack.getWidth() : Math.min(sw, Ui.dp(STACK_WIDTH_DP));
                int regH = stack.getHeight() > 0 ? stack.getHeight() : Math.min(sh - Ui.dp(TOP_MARGIN_DP), Ui.dp(400));
                int regL = stack.getWidth() > 0 ? stack.getLeft() : Math.max(0, (sw - regW) / 2);
                int regT = stack.getHeight() > 0 ? stack.getTop() : Ui.dp(TOP_MARGIN_DP);
                float luma = Glass.regionLuma(snap, regL, regT, regW, regH, sw, sh);
                nextDark = Glass.isLightBackdrop(luma, darkText);
            }
        }
        if (nextDark != darkText) {
            darkText = nextDark;
            applyAdaptiveText(darkText);
        }
    }

    private void applyAdaptiveText(boolean dark) {
        ColorStateList fg = dark ? Glass.FG_LIGHT_BG : Glass.FG;
        ColorStateList subFg = dark ? Glass.SUB_LIGHT_BG : SUBTITLE_INK;
        ColorStateList bubbleBg = dark ? BUBBLE_BG_LIGHT : BUBBLE_BG;
        if (!voiceMode) {
            barIcon.setImageTintList(ColorStateList.valueOf(dark ? 0xE6141418 : 0xE6FFFFFF));
            micBtnIcon.setImageTintList(fg);
        }
        clearBtnIcon.setImageTintList(fg);
        if (voiceBadgeLabel != null) {
            voiceBadgeLabel.setTextColor(dark ? 0xFF0055CC : 0xFFD6EEFF);
        }
        updateQueryUi();
        if (emptyResultView != null) {
            emptyResultView.setTextColor(dark ? 0x99141418 : 0x8CFFFFFF);
        }
        for (int i = 0; i < adaptiveResultTitles.size(); i++) {
            adaptiveResultTitles.get(i).setTextColor(fg);
        }
        for (int i = 0; i < adaptiveResultSubs.size(); i++) {
            adaptiveResultSubs.get(i).setTextColor(subFg);
        }
        for (int i = 0; i < adaptiveResultIcons.size(); i++) {
            adaptiveResultIcons.get(i).setImageTintList(fg);
        }
        for (int i = 0; i < adaptiveResultBubbles.size(); i++) {
            adaptiveResultBubbles.get(i).setColor(bubbleBg);
        }
        for (int r = 0; r < keyViews.length; r++) {
            if (keyViews[r] == null) continue;
            for (int c = 0; c < keyViews[r].length; c++) {
                if (keyViews[r][c] != null) keyViews[r][c].setTextColor(fg);
            }
        }
    }

    private void clearAdaptiveResultRefs() {
        emptyResultView = null;
        adaptiveResultTitles.clear();
        adaptiveResultSubs.clear();
        adaptiveResultIcons.clear();
        adaptiveResultBubbles.clear();
    }

    private static void updateFrostLive(View v, Bitmap liveSnap) {
        Drawable bg = v.getBackground();
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).updateLiveSnapshot(liveSnap);
            v.invalidate();
        }
    }

    boolean handleKeyEvent(KeyEvent e) {
        if (!open || e.getAction() != KeyEvent.ACTION_DOWN) return false;
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            close();
            return true;
        }
        if (code == KeyEvent.KEYCODE_VOICE_ASSIST
                || code == KeyEvent.KEYCODE_ASSIST
                || code == KeyEvent.KEYCODE_SEARCH) {
            setVoiceMode(!voiceMode);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DEL) {
            if (voiceMode) setVoiceMode(false);
            deleteLastChar();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT
                || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_CENTER
                || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            return false;
        }
        int uni = e.getUnicodeChar();
        if (uni != 0
                && (uni & KeyCharacterMap.COMBINING_ACCENT) == 0
                && !Character.isISOControl(uni)
                && Character.isDefined(uni)) {
            if (voiceMode) setVoiceMode(false);
            appendChar((char) uni);
            return true;
        }
        return false;
    }

    private void setVoiceMode(boolean active) {
        voiceMode = active;
        if (active) {
            barIcon.setImageResource(R.drawable.ic_mic);
            barIcon.setImageTintList(ColorStateList.valueOf(BLUE));
            micBtnIcon.setImageTintList(MIC_ACTIVE_INK);
            voiceBadge.setVisibility(VISIBLE);
            startVoiceAnim();
        } else {
            stopVoiceAnim();
            barIcon.setImageResource(R.drawable.ic_search);
            barIcon.setImageTintList(ColorStateList.valueOf(darkText ? 0xE6141418 : 0xE6FFFFFF));
            barIcon.setScaleX(1f);
            barIcon.setScaleY(1f);
            barIcon.setAlpha(1f);
            micBtnIcon.setImageTintList(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
            voiceBadge.setVisibility(GONE);
        }
        updateQueryUi();
    }

    private void startVoiceAnim() {
        if (voiceAnim != null || !open) return;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        voiceAnim = anim;
        anim.setDuration(1100);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            float phase = (float) a.getAnimatedValue();
            float pulse = 0.5f + 0.5f * (float) Math.sin(phase);
            barIcon.setScaleX(1f + 0.10f * pulse);
            barIcon.setScaleY(1f + 0.10f * pulse);
            barIcon.setAlpha(0.75f + 0.25f * pulse);
            for (int i = 0; i < voiceBars.length; i++) {
                float w = 0.5f + 0.5f * (float) Math.sin(phase + i * 2.1f);
                voiceBars[i].setScaleY(0.32f + 0.68f * w);
            }
        });
        anim.start();
    }

    private void stopVoiceAnim() {
        if (voiceAnim != null) {
            voiceAnim.cancel();
            voiceAnim = null;
        }
        for (View bar : voiceBars) {
            bar.setScaleY(1f);
        }
    }

    private void appendChar(char ch) {
        if (query.length() >= 48) return;
        query.append(ch);
        updateQueryUi();
        updateResults();
    }

    private void deleteLastChar() {
        if (query.length() == 0) return;
        query.deleteCharAt(query.length() - 1);
        updateQueryUi();
        updateResults();
    }

    private void clearQuery() {
        boolean hadFocus = clearBtn.hasFocus();
        if (query.length() == 0) return;
        query.setLength(0);
        updateQueryUi();
        updateResults();
        if (hadFocus) {
            micBtn.requestFocus();
        }
    }

    private void updateQueryUi() {
        if (query.length() > 0) {
            queryText.setText(query.toString());
            queryText.setTextColor(darkText ? 0xE6141418 : 0xFFFFFFFF);
            queryText.setEllipsize(TextUtils.TruncateAt.START);
            clearBtn.setVisibility(VISIBLE);
        } else if (voiceMode) {
            queryText.setText("Listening with microphone\u2026");
            queryText.setTextColor(darkText ? 0xB3141418 : 0xB3FFFFFF);
            queryText.setEllipsize(TextUtils.TruncateAt.END);
            clearBtn.setVisibility(GONE);
        } else {
            queryText.setText("Spotlight Search");
            queryText.setTextColor(darkText ? 0x99141418 : 0x8CFFFFFF);
            queryText.setEllipsize(TextUtils.TruncateAt.END);
            clearBtn.setVisibility(GONE);
        }
    }

    private void buildIndex() {
        allItems.clear();
        quickItems.clear();
        Context c = getContext();
        int order = 0;

        // 1. Installed Apps
        List<AppEntry> apps = host != null ? host.allApps() : null;
        int quickApps = 0;
        if (apps != null) {
            for (final AppEntry app : apps) {
                if (app == null || TextUtils.isEmpty(app.label)) continue;
                SearchItem item = new SearchItem(
                        app.label,
                        "App",
                        app.pkg != null ? app.pkg : "",
                        R.drawable.ic_app,
                        app,
                        order++,
                        () -> {
                            close();
                            if (host != null) host.launchApp(app);
                        });
                allItems.add(item);
                if (quickApps < 3) {
                    quickItems.add(item);
                    quickApps++;
                }
            }
        }

        // 2. TV Inputs + TV Inputs shortcut
        List<Inputs.Entry> inputs = Inputs.list(c);
        for (final Inputs.Entry in : inputs) {
            if (in == null || TextUtils.isEmpty(in.label)) continue;
            int icon = in.type == TvInputInfo.TYPE_HDMI ? R.drawable.ic_input_hdmi : R.drawable.ic_input_tv;
            allItems.add(new SearchItem(
                    in.label,
                    "TV Input",
                    in.id + " input hdmi tv source",
                    icon,
                    null,
                    order++,
                    () -> {
                        close();
                        Inputs.openFullscreen(c, in.id, in.label);
                    }));
        }

        SearchItem tvInputsShortcut = new SearchItem(
                "TV Inputs",
                "Control",
                "tv inputs hdmi source switch",
                R.drawable.ic_tv,
                null,
                order++,
                () -> {
                    close();
                    if (host != null) host.openInputs();
                });
        allItems.add(tvInputsShortcut);
        quickItems.add(tvInputsShortcut);

        // 3. System Controls & OS Settings
        SearchItem wifiItem = new SearchItem(
                "Wi-Fi & Network",
                "Settings",
                "wifi internet ethernet network",
                R.drawable.ic_wifi,
                null,
                order++,
                () -> {
                    close();
                    if (host != null) host.openWifiMenu();
                });
        allItems.add(wifiItem);

        SearchItem displayItem = new SearchItem(
                "Display & Brightness",
                "Settings",
                "display brightness backlight screen picture",
                R.drawable.ic_brightness,
                null,
                order++,
                () -> {
                    close();
                    if (host != null) host.openDisplayMenu();
                });
        allItems.add(displayItem);
        quickItems.add(displayItem);
        quickItems.add(wifiItem);

        allItems.add(new SearchItem("AirPlay", "Control",
                "airplay cast mirror screen audio apple",
                R.drawable.ic_airplay, null, order++,
                () -> { close(); Actions.airplay(c); }));

        allItems.add(new SearchItem("Art Mode", "Control",
                "art screensaver frame gallery ambient",
                R.drawable.ic_photo, null, order++,
                () -> { close(); Actions.start(c, new Intent(c, ArtModeActivity.class)); }));

        SearchItem homeSettingsItem = new SearchItem("Home Settings", "Settings",
                "home glass clock weather sound launcher",
                R.drawable.ic_home, null, order++,
                () -> {
                    close();
                    if (host != null) host.openHomeSettings();
                });
        allItems.add(homeSettingsItem);

        SearchItem wallpapersItem = new SearchItem("Wallpapers", "Settings",
                "wallpaper background scenery aerial photo video",
                R.drawable.ic_sparkles, null, order++,
                () -> {
                    close();
                    if (host != null) host.openWallpaperPicker();
                });
        allItems.add(wallpapersItem);

        allItems.add(new SearchItem("Rotate Wallpapers", "Settings",
                "rotate cycle slideshow",
                R.drawable.ic_rotate, null, order++,
                () -> {
                    close();
                    if (host != null) host.openRotation();
                }));

        allItems.add(new SearchItem("Hidden Apps", "Settings",
                "hidden unhide apps",
                R.drawable.ic_hide, null, order++,
                () -> {
                    close();
                    if (host != null) host.openHiddenApps();
                }));

        allItems.add(new SearchItem("Reset Layout", "Settings",
                "reset layout order default",
                R.drawable.ic_grid, null, order++,
                () -> {
                    close();
                    if (host != null) host.resetLayout();
                }));

        allItems.add(new SearchItem("App Store", "Control",
                "store install download apps",
                R.drawable.ic_store, null, order++,
                () -> {
                    close();
                    if (host != null) host.openAppStore();
                }));

        allItems.add(new SearchItem("Sleep Timer", "Control",
                "sleep timer off shutdown",
                R.drawable.ic_timer, null, order++,
                () -> {
                    close();
                    int mins = SleepTimer.cycle(c);
                    Toast.makeText(c, mins == 0 ? "Sleep Timer: Off"
                            : "Sleep Timer: " + SleepTimer.label(c), Toast.LENGTH_SHORT).show();
                }));

        allItems.add(new SearchItem("Do Not Disturb", "Control",
                "dnd mute notifications quiet",
                R.drawable.ic_dnd, null, order++,
                () -> {
                    boolean next = !MediaListener.dndOn(c);
                    boolean ok = MediaListener.setDnd(c, next);
                    Toast.makeText(c, ok ? ("Do Not Disturb " + (next ? "on" : "off"))
                            : "Do Not Disturb isn't available", Toast.LENGTH_SHORT).show();
                    close();
                }));

        allItems.add(new SearchItem("Power Off", "Control",
                "power sleep off standby",
                R.drawable.ic_power, null, order++,
                () -> { close(); Actions.sleep(c); }));

        allItems.add(new SearchItem("Bluetooth & Remotes", "Settings",
                "bluetooth remote headphones audio pair",
                R.drawable.ic_bluetooth, null, order++,
                () -> { close(); Actions.bluetooth(c); }));

        allItems.add(new SearchItem("Accessibility", "Settings",
                "accessibility captions voice",
                R.drawable.ic_access, null, order++,
                () -> { close(); Actions.accessibility(c); }));

        allItems.add(new SearchItem("Applications", "Settings",
                "apps manage uninstall storage",
                R.drawable.ic_app, null, order++,
                () -> { close(); Actions.apps(c); }));

        allItems.add(new SearchItem("Sound Settings", "Settings",
                "sound audio volume speakers",
                R.drawable.ic_wave, null, order++,
                () -> { close(); Actions.sound(c); }));

        allItems.add(new SearchItem("Screensaver Settings", "Settings",
                "screensaver dream ambient",
                R.drawable.ic_moon, null, order++,
                () -> { close(); Actions.screensaverSettings(c); }));

        allItems.add(new SearchItem("Device Settings", "Settings",
                "settings system about device fire",
                R.drawable.ic_gear, null, order++,
                () -> { close(); Actions.settings(c); }));

        // Fill quickItems up to MAX_QUICK_ITEMS if fewer than 3 apps were installed
        if (quickItems.size() < MAX_QUICK_ITEMS) quickItems.add(homeSettingsItem);
        if (quickItems.size() < MAX_QUICK_ITEMS) quickItems.add(wallpapersItem);

        // 4. Local/built-in Wallpapers from Scenery
        List<String> wallpapers = Scenery.all(c);
        for (String wp : wallpapers) {
            if (TextUtils.isEmpty(wp)) continue;
            boolean video = wp.startsWith("Video: ");
            String display = wp;
            if (wp.startsWith("Photo: ")) display = wp.substring(7);
            else if (video) display = wp.substring(7);
            allItems.add(new SearchItem(
                    display,
                    "Wallpaper",
                    "wallpaper scenery background " + wp,
                    video ? R.drawable.ic_play : R.drawable.ic_photo,
                    null,
                    order++,
                    () -> {
                        close();
                        if (host != null) host.openWallpaperPicker();
                    }));
        }
    }

    private void updateResults() {
        currentResults.clear();
        resultsList.removeAllViews();
        clearAdaptiveResultRefs();

        String raw = query.toString().trim();
        String q = raw.toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            int limit = Math.min(MAX_QUICK_ITEMS, quickItems.size());
            for (int i = 0; i < limit; i++) {
                currentResults.add(quickItems.get(i));
            }
        } else {
            List<RankedMatch> matches = new ArrayList<>();
            for (SearchItem item : allItems) {
                int score = matchScore(item, q);
                if (score >= 0) {
                    matches.add(new RankedMatch(item, score));
                }
            }
            Collections.sort(matches, MATCH_ORDER);
            int limit = Math.min(MAX_RESULTS, matches.size());
            for (int i = 0; i < limit; i++) {
                currentResults.add(matches.get(i).item);
            }
        }

        Context c = getContext();
        if (currentResults.isEmpty()) {
            TextView empty = new TextView(c);
            empty.setText("No results for \"" + raw + "\"");
            empty.setTextSize(12.5f);
            empty.setTypeface(Ui.font(500));
            empty.setTextColor(darkText ? 0x99141418 : 0x8CFFFFFF);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(Ui.dp(12), Ui.dp(16), Ui.dp(12), Ui.dp(20));
            empty.setSingleLine(true);
            empty.setEllipsize(TextUtils.TruncateAt.END);
            emptyResultView = empty;
            resultsList.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else {
            for (int i = 0; i < currentResults.size(); i++) {
                resultsList.addView(buildResultRow(c, currentResults.get(i), i == currentResults.size() - 1));
            }
        }
        resultsScroll.scrollTo(0, 0);
    }

    private static int matchScore(SearchItem item, String q) {
        if (item.titleLower.startsWith(q)) return 3;
        if (startsWord(item.titleLower, q)) return 2;
        if (item.titleLower.contains(q)) return 1;
        if (item.keywordsLower.contains(q) || item.subtitleLower.contains(q)) return 0;
        return -1;
    }

    private static boolean startsWord(String text, String q) {
        int len = text.length();
        boolean atBoundary = false;
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            boolean sep = !Character.isLetterOrDigit(ch);
            if (sep) {
                atBoundary = true;
            } else if (atBoundary) {
                if (text.startsWith(q, i)) return true;
                atBoundary = false;
            }
        }
        return false;
    }

    private View buildResultRow(Context c, SearchItem item, boolean last) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        row.setBackground(Glass.softRow(12));
        row.setFocusable(true);
        row.setClickable(true);
        Glass.interactive(row, 1.015f, true);
        row.setOnClickListener(v -> {
            triggerCardGlow(resultsCard, v);
            item.action.run();
        });

        if (item.app != null) {
            ImageView iv = new ImageView(c);
            try {
                iv.setImageDrawable(c.getPackageManager().getApplicationIcon(item.app.pkg));
            } catch (Exception ex) {
                if (item.app.art != null && !item.app.art.isRecycled()) {
                    iv.setImageBitmap(item.app.art);
                } else {
                    iv.setImageResource(item.iconRes);
                    iv.setImageTintList(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
                    adaptiveResultIcons.add(iv);
                }
            }
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setOutlineProvider(APP_ICON_OUTLINE);
            iv.setClipToOutline(true);
            row.addView(iv, new LinearLayout.LayoutParams(Ui.dp(24), Ui.dp(24)));
        } else {
            FrameLayout bubble = new FrameLayout(c);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(darkText ? BUBBLE_BG_LIGHT : BUBBLE_BG);
            adaptiveResultBubbles.add(bg);
            bubble.setBackground(bg);
            bubble.setDuplicateParentStateEnabled(true);
            ImageView iv = new ImageView(c);
            iv.setImageResource(item.iconRes);
            iv.setImageTintList(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
            adaptiveResultIcons.add(iv);
            iv.setDuplicateParentStateEnabled(true);
            bubble.addView(iv, new FrameLayout.LayoutParams(Ui.dp(13), Ui.dp(13), Gravity.CENTER));
            row.addView(bubble, new LinearLayout.LayoutParams(Ui.dp(24), Ui.dp(24)));
        }

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = Ui.dp(10);
        row.addView(col, colLp);

        TextView title = new TextView(c);
        title.setText(item.title);
        title.setTextSize(12.5f);
        title.setTypeface(Ui.font(600));
        title.setTextColor(darkText ? Glass.FG_LIGHT_BG : Glass.FG);
        adaptiveResultTitles.add(title);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setIncludeFontPadding(false);
        title.setDuplicateParentStateEnabled(true);
        col.addView(title);

        if (!item.subtitle.isEmpty()) {
            TextView sub = new TextView(c);
            sub.setText(item.subtitle);
            sub.setTextSize(10f);
            sub.setTypeface(Ui.font(450));
            sub.setTextColor(darkText ? Glass.SUB_LIGHT_BG : SUBTITLE_INK);
            adaptiveResultSubs.add(sub);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setIncludeFontPadding(false);
            sub.setPadding(0, Ui.dp(1.5f), 0, 0);
            sub.setDuplicateParentStateEnabled(true);
            col.addView(sub);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(38));
        lp.bottomMargin = last ? 0 : Ui.dp(4);
        row.setLayoutParams(lp);
        return row;
    }

    private void applyAllGlass(Bitmap snapshot) {
        applyGlass(searchBar, BAR_RADIUS_DP, snapshot);
        applyGlass(resultsCard, CARD_RADIUS_DP, snapshot);
        applyGlass(keyboardCard, CARD_RADIUS_DP, snapshot);
    }

    private static void applyGlass(View surface, float radiusDp, Bitmap snapshot) {
        releaseFrost(surface);
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : snapshot;
        GlassOptics optics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        FrostDrawable fd = new FrostDrawable(surface, snap, Ui.dp(radiusDp),
                GlassConfig.panelWashTop(cl), GlassConfig.panelWashBottom(cl),
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl),
                optics);
        surface.setBackground(fd);
        if (snap != null) fd.bakeRefractionAsync(snap, optics);
    }

    private void releaseAllFrosts() {
        releaseFrost(searchBar);
        releaseFrost(resultsCard);
        releaseFrost(keyboardCard);
    }

    private static void releaseFrost(View surface) {
        Drawable bg = surface.getBackground();
        surface.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
        }
    }

    private void swapBehind(Bitmap snapshot) {
        final Bitmap prev = behind;
        behind = snapshot;
        if (prev != null && prev != snapshot && !prev.isRecycled()) {
            if (isAttachedToWindow()) {
                post(() -> {
                    if (!prev.isRecycled()) prev.recycle();
                });
            } else {
                prev.recycle();
            }
        }
    }

    private void releaseBehind(boolean deferIfAttached) {
        final Bitmap prev = behind;
        behind = null;
        if (prev != null && !prev.isRecycled()) {
            if (deferIfAttached && isAttachedToWindow()) {
                post(() -> {
                    if (!prev.isRecycled()) prev.recycle();
                });
            } else {
                prev.recycle();
            }
        }
    }

    private static void triggerCardGlow(View card, View target) {
        Drawable bg = card.getBackground();
        if (!(bg instanceof FrostDrawable) || card.getWidth() <= 0 || card.getHeight() <= 0) return;
        float cx = target.getWidth() * 0.5f;
        float cy = target.getHeight() * 0.5f;
        View cur = target;
        while (cur != null && cur != card) {
            cx += cur.getLeft() - cur.getScrollX();
            cy += cur.getTop() - cur.getScrollY();
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        if (cur == card) {
            ((FrostDrawable) bg).triggerGlow(cx / card.getWidth(), cy / card.getHeight());
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        open = false;
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        stopVoiceAnim();
        releaseAllFrosts();
        releaseBehind(false);
        super.onDetachedFromWindow();
    }
}
