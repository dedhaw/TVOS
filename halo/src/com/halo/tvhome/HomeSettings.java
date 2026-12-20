package com.halo.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen two-pane Home Settings, modeled on couch-tv's home-settings.jpg: a left category
 * rail and a right scrollable pane of translucent cards with crisp white focus pills.
 *
 * Everything that changes the home screen is wired through the Host callbacks so the overlay
 * never reaches into HomeActivity directly.
 */
final class HomeSettings extends FrameLayout {
    interface Host {
        void onSettingsClosed();
        void onGlassChanged();
        void onWallpaperSelected(String name);
        void openWallpaperPicker();
        void onRotationChanged();
        void onClockFormatChanged();
        void onHomeScreenModeChanged();
        void onWeatherSettingsChanged(boolean refetch);
        void onAppsChanged();
        void openAppStore();
        void onProfileNameChanged();
        void onRestartHome();
        void onResetAllSettings();
    }

    private static final int CAT_LOOK = 0, CAT_WEATHER = 1, CAT_APPS = 2, CAT_SOUND = 3, CAT_SYSTEM = 4;
    private static final String[] CAT_LABELS = {"Look & Glass", "Weather", "Apps", "Sound & Motion", "System"};
    private static final int[] CAT_ICONS = {
            R.drawable.ic_sparkles, R.drawable.ic_w_cloud, R.drawable.ic_grid,
            R.drawable.ic_wave, R.drawable.ic_gear};
    private static final String[] CAT_HINTS = {
            "Glass, clarity, wallpaper, clock",
            "Location, units, refresh",
            "Show, hide and reorder apps",
            "Sounds, performance, screensaver",
            "Profile, shortcuts, reset"};

    private static final String[] WALL_ROTATE_LABELS = {"Off", "Every 15 Minutes", "Every Hour", "Every Day"};
    private static final long[] WALL_ROTATE_MS = {0, 15 * 60_000L, 60 * 60_000L, 24 * 60 * 60_000L};

    private static final android.content.res.ColorStateList INK_PRIMARY = ink(0xFF111318, 0xFFFFFFFF);
    private static final android.content.res.ColorStateList INK_RAIL = ink(0xFF111318, 0xE6FFFFFF);
    private static final android.content.res.ColorStateList INK_SECONDARY = ink(0xCC111318, 0xB3FFFFFF);
    private static final android.content.res.ColorStateList INK_DANGER = ink(0xFFD70015, 0xFFFF6B5E);

    private static android.content.res.ColorStateList ink(int focused, int idle) {
        return new android.content.res.ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {}},
                new int[] {focused, idle});
    }

    private final Host host;
    private final AppRepo repo;
    private final SoundFx fx;
    private final SharedPreferences prefs;
    private final FrameLayout backdrop;
    private final LinearLayout rail;
    private final TextView railTitle;
    private final LinearLayout paneCards;
    private final TextView paneTitle;
    private final TextView paneHint;
    private final ScrollView scroller;
    private final TextView footer;
    private final List<View> railRows = new ArrayList<>();
    private final List<ImageView> railIcons = new ArrayList<>();
    private final List<TextView> railLabels = new ArrayList<>();
    private final List<TextView> sectionHeaders = new ArrayList<>();
    private final List<View> paneRows = new ArrayList<>();
    private View wallpaperRow;
    private TextView wallpaperValue;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private int category = CAT_LOOK;
    private boolean reordering = false;
    private int reorderIndex = -1;
    private int appsRowOffset = 0;
    private final List<AppEntry> apps = new ArrayList<>();
    private boolean inlineMode = false;
    private Runnable statusReset;
    private View focusReturn;
    private Bitmap lastBehind;
    private boolean open;
    private boolean darkText;
    private ValueAnimator panelAnim;

    HomeSettings(Context c, Host host, AppRepo repo, SoundFx fx, SharedPreferences prefs) {
        super(c);
        this.host = host;
        this.repo = repo;
        this.fx = fx;
        this.prefs = prefs;
        setClickable(true);
        setClipChildren(false);

        backdrop = new FrameLayout(c);
        backdrop.setBackgroundColor(0xE80A0C14);
        backdrop.setElevation(Ui.dp(0));
        backdrop.setClipChildren(false);
        backdrop.setClipToPadding(false);
        addView(backdrop, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Left rail
        rail = new LinearLayout(c);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(Ui.dp(14), Ui.dp(26), Ui.dp(14), Ui.dp(20));
        rail.setElevation(Ui.dp(0));
        rail.setClipChildren(false);
        rail.setClipToPadding(false);
        rail.setBackground(new GradientDrawable());
        LayoutParams railLp = new LayoutParams(Ui.dp(204), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        backdrop.addView(rail, railLp);

        TextView title = new TextView(c);
        title.setText("Home settings");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(21);
        title.setTypeface(Ui.font(700));
        railTitle = title;
        rail.addView(title);
        View spacer = new View(c);
        rail.addView(spacer, new LinearLayout.LayoutParams(1, Ui.dp(18)));

        for (int i = 0; i < CAT_LABELS.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(12), Ui.dp(11), Ui.dp(12), Ui.dp(11));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(Glass.settingsCategory(14, false));
            row.setOnClickListener(v -> selectCategory(idx));
            ImageView icon = new ImageView(c);
            icon.setImageResource(CAT_ICONS[i]);
            icon.setDuplicateParentStateEnabled(true);
            icon.setImageTintList(INK_PRIMARY);
            row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20)));
            TextView label = new TextView(c);
            label.setText(CAT_LABELS[i]);
            label.setDuplicateParentStateEnabled(true);
            label.setTextColor(INK_RAIL);
            label.setTextSize(13);
            label.setTypeface(Ui.font(600));
            label.setIncludeFontPadding(false);
            label.setPadding(Ui.dp(12), 0, 0, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            Glass.interactive(row, 1.02f, true, (v, f) -> {
                if (f) selectCategory(idx);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = Ui.dp(4);
            rail.addView(row, lp);
            railRows.add(row);
            railIcons.add(icon);
            railLabels.add(label);
        }

        // Right pane
        LinearLayout paneFrame = new LinearLayout(c);
        paneFrame.setOrientation(LinearLayout.VERTICAL);
        paneFrame.setPadding(Ui.dp(12), Ui.dp(26), Ui.dp(26), Ui.dp(52));
        LayoutParams paneLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        paneLp.leftMargin = Ui.dp(204);
        backdrop.addView(paneFrame, paneLp);

        paneTitle = new TextView(c);
        paneTitle.setTextColor(0xFFFFFFFF);
        paneTitle.setTextSize(18);
        paneTitle.setTypeface(Ui.font(680));
        paneTitle.setIncludeFontPadding(false);
        paneTitle.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        paneFrame.addView(paneTitle, new LinearLayout.LayoutParams(-1, -2));

        paneHint = new TextView(c);
        paneHint.setTextColor(0x99FFFFFF);
        paneHint.setTextSize(12);
        paneHint.setTypeface(Ui.font(500));
        paneHint.setIncludeFontPadding(false);
        paneHint.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
        hintLp.topMargin = Ui.dp(4);
        paneFrame.addView(paneHint, hintLp);

        scroller = new ScrollView(c);
        scroller.setClipChildren(true);
        scroller.setClipToPadding(true);
        scroller.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        scroller.setClipToOutline(true);
        scroller.setFillViewport(true);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        scLp.topMargin = Ui.dp(10);
        paneFrame.addView(scroller, scLp);

        paneCards = new LinearLayout(c);
        paneCards.setOrientation(LinearLayout.VERTICAL);
        paneCards.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(14));
        paneCards.setClipChildren(false);
        paneCards.setClipToPadding(false);
        scroller.addView(paneCards, new ScrollView.LayoutParams(-1, -2));

        // Footer hint
        footer = new TextView(c);
        footer.setTextColor(0x99FFFFFF);
        footer.setTextSize(11);
        footer.setTypeface(Ui.font(560));
        footer.setGravity(Gravity.CENTER);
        footer.setSingleLine(true);
        footer.setIncludeFontPadding(false);
        footer.setBackgroundColor(0x4D0A0C16);
        footer.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        backdrop.addView(footer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        setVisibility(GONE);
    }

    boolean isOpen() {
        return open;
    }

    private void releaseBackdropFrost() {
        Drawable bg = backdrop.getBackground();
        backdrop.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
        }
    }

    private void applyBackdropGlass() {
        releaseBackdropFrost();
        int cl = GlassConfig.clarity();
        if (lastBehind != null && !lastBehind.isRecycled() && !GlassConfig.lighterMode()) {
            backdrop.setBackground(new FrostDrawable(backdrop, lastBehind, 0,
                    GlassConfig.settingsBackdropTop(cl), GlassConfig.settingsBackdropBottom(cl),
                    0, 0, 0, GlassOptics.backdrop(cl)));
        } else {
            backdrop.setBackgroundColor(0xE80A0C14);
        }
    }

    /** Refreshes the glass backdrop while Settings is open without replaying the open animation. */
    void refreshBackdrop(Bitmap snapshot) {
        if (!open) {
            if (snapshot != null && !snapshot.isRecycled()) snapshot.recycle();
            return;
        }
        swapBackdrop(snapshot);
    }

    /** Updates the live video frost backdrop in place without taking ownership of {@code liveSnap}. */
    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!open || liveSnap == null || liveSnap.isRecycled()) return;
        if (backdrop != null && backdrop.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) backdrop.getBackground()).updateLiveSnapshot(liveSnap);
            backdrop.invalidate();
        }
        updateAdaptiveBackdrop(liveSnap);
    }

    private void swapBackdrop(Bitmap behind) {
        releaseBackdropFrost();
        final Bitmap stale = this.lastBehind;
        this.lastBehind = behind;
        if (stale != null && stale != behind && !stale.isRecycled()) {
            if (isAttachedToWindow()) {
                post(() -> { if (!stale.isRecycled()) stale.recycle(); });
            } else {
                stale.recycle();
            }
        }
        applyBackdropGlass();
        updateAdaptiveBackdrop(behind);
    }

    private void updateAdaptiveBackdrop(Bitmap snap) {
        boolean nextDark = false;
        if (!GlassConfig.lighterMode() && snap != null && !snap.isRecycled()) {
            int sw = backdrop.getWidth() > 0 ? backdrop.getWidth() : snap.getWidth();
            int sh = backdrop.getHeight() > 0 ? backdrop.getHeight() : snap.getHeight();
            if (sw > 0 && sh > 0) {
                float luma = Glass.regionLuma(snap, 0, 0, sw, sh, sw, sh);
                nextDark = Glass.isLightBackdrop(luma, darkText);
            }
        }
        if (nextDark != darkText) {
            darkText = nextDark;
            applyAdaptiveText(darkText);
        }
    }

    private void applyAdaptiveText(boolean dark) {
        int primary = dark ? 0xE6141418 : 0xFFFFFFFF;
        int secondary = dark ? 0x99141418 : 0x99FFFFFF;
        int header = dark ? 0x99141418 : 0x80FFFFFF;
        railTitle.setTextColor(primary);
        applyRailRowsInk(dark);
        paneTitle.setTextColor(primary);
        paneHint.setTextColor(secondary);
        for (int i = 0; i < sectionHeaders.size(); i++) {
            sectionHeaders.get(i).setTextColor(header);
        }
        if (statusReset != null) {
            footer.setTextColor(dark ? 0xFF007AFF : 0xFF5AC8FA);
        } else {
            footer.setTextColor(secondary);
        }
    }

    private void applyRailRowsInk(boolean dark) {
        for (int i = 0; i < railRows.size(); i++) {
            boolean active = i == category;
            if (i < railIcons.size()) {
                railIcons.get(i).setImageTintList((!active && dark) ? Glass.FG_LIGHT_BG : INK_PRIMARY);
            }
            if (i < railLabels.size()) {
                railLabels.get(i).setTextColor((!active && dark) ? Glass.FG_LIGHT_BG : INK_RAIL);
            }
        }
    }

    /** Opens the overlay. @param behind a blurred snapshot of the home screen (or null). */
    void open(Bitmap behind) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        animate().cancel();
        swapBackdrop(behind);
        open = true;
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        reordering = false;
        reorderIndex = -1;
        inlineMode = false;
        category = CAT_LOOK;
        apps.clear();
        apps.addAll(repo.loadAll());
        selectCategory(CAT_LOOK);
        footer.setTextColor(darkText ? 0x99141418 : 0x99FFFFFF);
        setVisibility(VISIBLE);
        if (GlassConfig.lighterMode()) {
            setAlpha(1f);
        } else {
            setAlpha(0f);
            final ValueAnimator openAnim = ValueAnimator.ofFloat(0f, 1f);
            panelAnim = openAnim;
            openAnim.setDuration(300);
            openAnim.setInterpolator(Spring.LIQUID_OPEN);
            openAnim.addUpdateListener(a -> setAlpha(GlassSpring.clamp((float) a.getAnimatedValue(), 0f, 1f)));
            openAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (panelAnim == openAnim) panelAnim = null;
                }
            });
            openAnim.start();
        }
        post(() -> {
            if (!open) return;
            View first = railRows.get(category);
            if (first != null) first.requestFocus();
        });
    }

    void close() {
        if (!isOpen()) return;
        open = false;
        reordering = false;
        reorderIndex = -1;
        inlineMode = false;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        if (statusReset != null) {
            ui.removeCallbacks(statusReset);
            statusReset = null;
        }
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        animate().cancel();
        Host h = host;
        if (h != null) h.onSettingsClosed();
        if (!isAttachedToWindow() || GlassConfig.lighterMode()) {
            finishClose();
            return;
        }
        final float startAlpha = getAlpha();
        final ValueAnimator closeAnim = ValueAnimator.ofFloat(0f, 1f);
        panelAnim = closeAnim;
        closeAnim.setDuration(220);
        closeAnim.setInterpolator(Spring.LIQUID_CLOSE);
        closeAnim.addUpdateListener(a -> {
            float t = GlassSpring.clamp((float) a.getAnimatedValue(), 0f, 1f);
            setAlpha(GlassSpring.clamp(startAlpha * (1f - t), 0f, 1f));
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

    private void finishClose() {
        setVisibility(GONE);
        setAlpha(1f);
        releaseBackdropFrost();
        final Bitmap prev = lastBehind;
        lastBehind = null;
        if (prev != null && !prev.isRecycled()) {
            post(() -> { if (!prev.isRecycled()) prev.recycle(); });
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        if (statusReset != null) {
            ui.removeCallbacks(statusReset);
            statusReset = null;
        }
        releaseBackdropFrost();
        final Bitmap prev = lastBehind;
        lastBehind = null;
        if (prev != null && !prev.isRecycled()) {
            prev.recycle();
        }
        super.onDetachedFromWindow();
    }

    // ---- category / pane ---------------------------------------------------------------

    private void selectCategory(int idx) {
        if (idx < 0 || idx >= CAT_LABELS.length) return;
        category = idx;
        inlineMode = false;
        for (int i = 0; i < railRows.size(); i++) {
            View v = railRows.get(i);
            v.setBackground(Glass.settingsCategory(14, i == idx));
        }
        applyRailRowsInk(darkText);
        paneTitle.setText(CAT_LABELS[idx]);
        paneHint.setText(CAT_HINTS[idx]);
        rebuildPane();
        footer.setText("OK to change   ·   Back to go back");
    }

    private void rebuildPane() {
        View cur = findFocus();
        int prevRowIdx = cur != null ? paneRows.indexOf(cur) : -1;
        paneCards.removeAllViews();
        paneRows.clear();
        sectionHeaders.clear();
        switch (category) {
            case CAT_LOOK: buildLook(); break;
            case CAT_WEATHER: buildWeather(); break;
            case CAT_APPS: buildApps(); break;
            case CAT_SOUND: buildSound(); break;
            case CAT_SYSTEM: buildSystem(); break;
        }
        paneTitle.requestLayout();
        if (prevRowIdx >= 0 && !paneRows.isEmpty()) {
            final int restoreIdx = Math.min(prevRowIdx, paneRows.size() - 1);
            scroller.post(() -> {
                if (restoreIdx < paneRows.size()) paneRows.get(restoreIdx).requestFocus();
            });
        } else {
            scroller.post(() -> scroller.scrollTo(0, 0));
        }
    }

    // ---- Look & Glass -------------------------------------------------------------------

    private void buildLook() {
        sectionHeader("Liquid Glass");
        clarityRow();
        toggleRow("Liquid edge refraction", "Bends the backdrop around the dock edge",
                GlassConfig.refract(), () -> {
                    GlassConfig.setRefract(!GlassConfig.refract());
                    host.onGlassChanged();
                    applyBackdropGlass();
                    rebuildPane();
                    status("Refraction " + (GlassConfig.refract() ? "on" : "off"));
                });
        toggleRow("Prismatic dispersion", "Chromatic optical light split at curved glass edges",
                GlassConfig.dispersion(), () -> {
                    GlassConfig.setDispersion(!GlassConfig.dispersion());
                    host.onGlassChanged();
                    applyBackdropGlass();
                    rebuildPane();
                    status("Dispersion " + (GlassConfig.dispersion() ? "on" : "off"));
                });
        int bendIdx = GlassConfig.bendModeIndex();
        valueRow("Lens Refraction Mode",
                "How glass edges bend light behind the dock, pills, and panels",
                GlassConfig.bendModeLabel(bendIdx),
                () -> {
                    int next = (GlassConfig.bendModeIndex() + 1) % 3;
                    GlassConfig.setBendModeIndex(next);
                    host.onGlassChanged();
                    applyBackdropGlass();
                    rebuildPane();
                    status("Lens mode: " + GlassConfig.bendModeLabel(next));
                });
        toggleRow("Rim Mirror Reflection",
                "Reflects surrounding wallpaper colors along glass bevels",
                GlassConfig.rimMirror(), () -> {
                    boolean next = !GlassConfig.rimMirror();
                    GlassConfig.setRimMirror(next);
                    host.onGlassChanged();
                    applyBackdropGlass();
                    rebuildPane();
                    status("Rim mirror " + (next ? "on" : "off"));
                });
        toggleRow("Liquid Spring Physics",
                "Wobbly damped springs and press light glow on glass controls",
                GlassConfig.springPhysics(), () -> {
                    boolean next = !GlassConfig.springPhysics();
                    GlassConfig.setSpringPhysics(next);
                    host.onGlassChanged();
                    rebuildPane();
                    status("Spring physics " + (next ? "on" : "off"));
                });
        toggleRow("Glass app icons", "Monochrome frosted icons", GlassConfig.glassIcons(), () -> {
            GlassConfig.setGlassIcons(!GlassConfig.glassIcons());
            host.onGlassChanged();
            rebuildPane();
            status("Glass icons " + (GlassConfig.glassIcons() ? "on" : "off"));
        });
        if (GlassConfig.glassIcons()) {
            toggleRow("Focused app stays glass", "Keep full color off while focused",
                    GlassConfig.glassIconsStayGlass(), () -> {
                        GlassConfig.setGlassIconsStayGlass(!GlassConfig.glassIconsStayGlass());
                        host.onGlassChanged();
                        rebuildPane();
                        status("Focused glass " + (GlassConfig.glassIconsStayGlass() ? "on" : "off"));
                    });
        }
        sectionHeader("Wallpaper");
        wallpaperRow = valueRow("Wallpaper", "Choose a local photo or video",
                wallpaperSummary(), host::openWallpaperPicker);
        valueRow("Rotate wallpapers", "Cycles through your wallpaper photos",
                WALL_ROTATE_LABELS[Math.max(0, Math.min(WALL_ROTATE_LABELS.length - 1, prefs.getInt("wallpaper_rotate", 0)))],
                () -> {
                    int next = (prefs.getInt("wallpaper_rotate", 0) + 1) % WALL_ROTATE_LABELS.length;
                    prefs.edit().putInt("wallpaper_rotate", next).putLong("wallpaper_rotated_at", System.currentTimeMillis()).apply();
                    host.onRotationChanged();
                    rebuildPane();
                    status("Rotation: " + WALL_ROTATE_LABELS[next]);
                });
        valueRow("Clock format", "System default, 12 hour or 24 hour",
                GlassConfig.clockFormat() == 0 ? "System" : GlassConfig.clockFormat() == 1 ? "12 hour" : "24 hour",
                () -> {
                    int next = (GlassConfig.clockFormat() + 1) % 3;
                    GlassConfig.setClockFormat(next);
                    host.onClockFormatChanged();
                    rebuildPane();
                    status("Clock: " + (next == 0 ? "System" : next == 1 ? "12 hour" : "24 hour"));
                });
        valueRow("Home screen", "Grid (apps) or Clock (big time)",
                prefs.getInt("home_screen_mode", 0) == 1 ? "Clock" : "Grid",
                () -> {
                    int next = prefs.getInt("home_screen_mode", 0) == 1 ? 0 : 1;
                    prefs.edit().putInt("home_screen_mode", next).apply();
                    host.onHomeScreenModeChanged();
                    rebuildPane();
                    status("Home screen: " + (next == 1 ? "Clock" : "Grid"));
                });
    }

    private void clarityRow() {
        int step = GlassConfig.clarity();
        LinearLayout card = card();
        TextView t = text(11, 600, 0xFFFFFFFF);
        t.setText("Glass clarity");
        card.addView(t);
        TextView sub = text(9.5f, 500, 0x99FFFFFF);
        sub.setText(GlassConfig.clarityLabel(step) + " — tap to change");
        sub.setPadding(0, Ui.dp(2), 0, Ui.dp(8));
        card.addView(sub);
        LinearLayout meter = new LinearLayout(getContext());
        meter.setGravity(Gravity.CENTER_VERTICAL);
        meter.setFocusable(true);
        meter.setClickable(true);
        meter.setBackground(Glass.settingsCard(14));
        meter.setOnClickListener(v -> {
            int next = step >= 5 ? 1 : step + 1;
            GlassConfig.setClarity(next);
            host.onGlassChanged();
            applyBackdropGlass();
            rebuildPane();
            status("Clarity: " + GlassConfig.clarityLabel(next));
        });
        meter.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
        for (int i = 1; i <= 5; i++) {
            View seg = new View(getContext());
            seg.setDuplicateParentStateEnabled(true);
            seg.setBackground(segPaint(i <= step));
            meter.addView(seg, new LinearLayout.LayoutParams(0, Ui.dp(8), 1f));
            if (i < 5) meter.addView(new View(getContext()), new LinearLayout.LayoutParams(Ui.dp(6), 1));
        }
        card.addView(meter, new LinearLayout.LayoutParams(-1, -2));
        Glass.interactive(meter, 1.02f, true, null);
        paneCards.addView(card);
        paneRows.add(meter);
    }

    private android.graphics.drawable.Drawable segPaint(boolean filled) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setCornerRadius(Ui.dp(4));
        focused.setColor(filled ? 0xFF0A84FF : 0x33111318);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(Ui.dp(4));
        idle.setColor(filled ? 0xFFFFFFFF : 0x33FFFFFF);
        s.addState(new int[] {android.R.attr.state_focused}, focused);
        s.addState(new int[] {}, idle);
        return s;
    }

    private String wallpaperSummary() {
        String name = prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER);
        if (name == null || name.isEmpty()) return "No wallpaper";
        return name.replaceFirst("^(Photo|Video): ", "").replaceFirst("\\.[^.]+$", "");
    }

    void updateWallpaperSummary() {
        if (wallpaperValue != null) wallpaperValue.setText(wallpaperSummary());
    }

    void focusWallpaperRow() {
        if (!open || wallpaperRow == null) return;
        wallpaperRow.requestFocus();
        android.graphics.Rect rect = new android.graphics.Rect();
        wallpaperRow.getDrawingRect(rect);
        scroller.offsetDescendantRectToMyCoords(wallpaperRow, rect);
        scroller.requestChildRectangleOnScreen(wallpaperRow, rect, false);
    }

    // ---- Weather --------------------------------------------------------------------------

    private void buildWeather() {
        sectionHeader("Location & units");
        toggleRow("Show weather pill", "The weather pill in the top-left corner",
                Weather.isShown(getContext()), () -> {
                    boolean on = !Weather.isShown(getContext());
                    Weather.setShown(getContext(), on);
                    host.onWeatherSettingsChanged(false);
                    status("Weather pill " + (on ? "on" : "off"));
                });
        toggleRow("Fahrenheit", "Show temperatures in °F", Weather.isFahrenheit(getContext()), () -> {
                    boolean on = !Weather.isFahrenheit(getContext());
                    Weather.setFahrenheit(getContext(), on);
                    host.onWeatherSettingsChanged(false);
                    status("Units: " + (on ? "°F" : "°C"));
                });
        valueRow("Location", Weather.isCustomLocation(getContext()) ? "Custom" : "TV timezone",
                Weather.city(getContext()), () -> openSearch());
        if (Weather.isCustomLocation(getContext())) {
            valueRow("Auto (TV timezone)", "Reset to the TV's timezone city", "Reset", () -> {
                Weather.clearCustomLocation(getContext());
                host.onWeatherSettingsChanged(true);
                rebuildPane();
                status("Location: TV timezone");
            });
        }
        valueRow("Refresh interval", "How often weather refreshes",
                Weather.intervalMinutes(getContext()) + " min", () -> {
                    int next = Weather.intervalMinutes(getContext()) >= 60 ? 15 : Weather.intervalMinutes(getContext()) + 15;
                    Weather.setIntervalMinutes(getContext(), next);
                    host.onWeatherSettingsChanged(false);
                    rebuildPane();
                    status("Refresh: " + next + " min");
                });
        sectionHeader("Forecast");
        valueRow("Refresh now", "Fetch the latest conditions", Weather.city(getContext()), () -> {
            host.onWeatherSettingsChanged(true);
            status("Weather updated");
        });
    }

    private void openSearch() {
        inlineMode = true;
        paneCards.removeAllViews();
        paneRows.clear();
        sectionHeaders.clear();
        LinearLayout card = card();
        TextView t = text(11, 600, 0xFFFFFFFF);
        t.setText("City search");
        card.addView(t);
        LinearLayout results = new LinearLayout(getContext());
        results.setOrientation(LinearLayout.VERTICAL);
        results.setClipChildren(false);
        results.setClipToPadding(false);
        EditText input = new EditText(getContext());
        input.setHint("Type a city name");
        input.setHintTextColor(0x80FFFFFF);
        input.setTextColor(0xFFFFFFFF);
        input.setTextSize(16);
        input.setSingleLine(true);
        input.setTypeface(Ui.font(500));
        input.setBackground(new GradientDrawable());
        ((GradientDrawable) input.getBackground()).setColor(0x26FFFFFF);
        ((GradientDrawable) input.getBackground()).setCornerRadius(Ui.dp(10));
        input.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        // (results is captured by the lambdas below; it is declared before any click can fire)
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                runSearch(input.getText().toString(), results, input);
                return true;
            }
            return false;
        });
        card.addView(input, new LinearLayout.LayoutParams(-1, -2));
        Button search = new Button(getContext());
        search.setText("Search");
        search.setTextColor(0xFFFFFFFF);
        search.setTextSize(13);
        search.setTypeface(Ui.font(600));
        search.setBackground(new GradientDrawable());
        ((GradientDrawable) search.getBackground()).setColor(0x33FFFFFF);
        ((GradientDrawable) search.getBackground()).setCornerRadius(Ui.dp(10));
        search.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        search.setStateListAnimator(null);
        search.setOnClickListener(v -> runSearch(input.getText().toString(), results, input));
        Glass.interactive(search, 1.02f, true, null);
        card.addView(search, new LinearLayout.LayoutParams(-1, -2));
        card.addView(results);
        paneCards.addView(card);
        paneRows.add(input);
        paneRows.add(search);
        paneRows.add(results);
        post(() -> input.requestFocus());
    }

    private void runSearch(String query, LinearLayout results, EditText input) {
        results.removeAllViews();
        TextView hint = text(10.5f, 500, 0x99FFFFFF);
        hint.setText("Searching…");
        results.addView(hint);
        worker.execute(() -> {
            List<Weather.Place> places = Weather.searchCities(query);
            ui.post(() -> {
                results.removeAllViews();
                if (places.isEmpty()) {
                    TextView t = text(10.5f, 500, 0x99FFFFFF);
                    t.setText("No matches — try another spelling");
                    results.addView(t);
                    return;
                }
                for (Weather.Place p : places) {
                    final Weather.Place place = p;
                    LinearLayout row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
                    row.setFocusable(true);
                    row.setClickable(true);
                    row.setBackground(Glass.settingsCard(12));
                    TextView name = text(11.5f, 600, 0xFFFFFFFF);
                    name.setText(p.displayName());
                    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
                    row.setOnClickListener(v -> {
                        Weather.setLocation(getContext(), place);
                        host.onWeatherSettingsChanged(true);
                        inlineMode = false;
                        selectCategory(CAT_WEATHER);
                        status("Location: " + p.name);
                    });
                    Glass.interactive(row, 1.02f, true, null);
                    results.addView(row);
                }
                LinearLayout autoRow = new LinearLayout(getContext());
                autoRow.setOrientation(LinearLayout.HORIZONTAL);
                autoRow.setGravity(Gravity.CENTER_VERTICAL);
                autoRow.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
                autoRow.setFocusable(true);
                autoRow.setClickable(true);
                autoRow.setBackground(Glass.settingsCard(12));
                TextView auto = text(11.5f, 600, 0xFFFFFFFF);
                auto.setText("Auto (TV timezone)");
                autoRow.addView(auto, new LinearLayout.LayoutParams(0, -2, 1f));
                autoRow.setOnClickListener(v -> {
                    Weather.clearCustomLocation(getContext());
                    host.onWeatherSettingsChanged(true);
                    inlineMode = false;
                    selectCategory(CAT_WEATHER);
                    status("Location: TV timezone");
                });
                Glass.interactive(autoRow, 1.02f, true, null);
                results.addView(autoRow);
                post(() -> {
                    for (int i = 0; i < results.getChildCount(); i++) {
                        View c = results.getChildAt(i);
                        if (c.isFocusable()) { c.requestFocus(); return; }
                    }
                });
            });
        });
    }

    // ---- Apps ----------------------------------------------------------------------------

    private void buildApps() {
        sectionHeader("App Store & Icons");
        valueRow("Halo App Store", "Search Aptoide TV, F-Droid, GitHub & Wi-Fi Drop", "Open", () -> {
            close();
            host.openAppStore();
        });
        valueRow("Auto-Enhance Low-Res Icons", "Fetch high-res Apple artwork for blurry icons", "Run",
                this::autoEnhanceIcons);
        valueRow("Reset All Custom Icons", "Restore default APK artwork for every app", "Reset", () -> {
            repo.clearAllCustomIcons();
            host.onAppsChanged();
            rebuildPane();
            status("All custom icons cleared");
        });
        sectionHeader("All apps");
        appsRowOffset = paneRows.size();
        java.util.Set<String> hidden = repo.hidden();
        apps.clear();
        apps.addAll(repo.loadAll());
        for (int i = 0; i < apps.size(); i++) {
            final int idx = i;
            final AppEntry app = apps.get(i);
            boolean isHidden = hidden.contains(app.key);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(Glass.settingsCard(14));
            ImageView thumb = new ImageView(getContext());
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(new GradientDrawable());
            ((GradientDrawable) thumb.getBackground()).setCornerRadius(Ui.dp(6));
            ((GradientDrawable) thumb.getBackground()).setColor(0x26FFFFFF);
            if (app.art != null) thumb.setImageBitmap(app.art);
            thumb.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(36), Ui.dp(22)));
            row.addView(thumb);
            TextView label = text(11.5f, 600, 0xFFFFFFFF);
            label.setDuplicateParentStateEnabled(true);
            label.setTextColor(INK_PRIMARY);
            label.setText(app.label);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setPadding(Ui.dp(12), 0, 0, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            ImageView check = new ImageView(getContext());
            check.setImageResource(R.drawable.ic_check);
            check.setImageTintList(android.content.res.ColorStateList.valueOf(isHidden ? 0x4DFFFFFF : 0xFF30D158));
            check.setVisibility(isHidden ? GONE : VISIBLE);
            check.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20)));
            row.addView(check);
            row.setOnClickListener(v -> {
                repo.setHidden(app.key, !isHidden);
                host.onAppsChanged();
                rebuildPane();
                status(app.label + (isHidden ? " shown" : " hidden"));
            });
            row.setOnLongClickListener(v -> {
                startReorder(idx);
                return true;
            });
            Glass.interactive(row, 1.02f, true, null);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.bottomMargin = Ui.dp(6);
            paneCards.addView(row, rlp);
            paneRows.add(row);
        }
        sectionHeader("Hold OK on an app to reorder");
    }

    private void startReorder(int idx) {
        reordering = true;
        reorderIndex = idx;
        footer.setText("Up / Down to move   ·   OK or Back when done");
        int targetRow = appsRowOffset + idx;
        for (int i = 0; i < paneRows.size(); i++) {
            View v = paneRows.get(i);
            if (v instanceof LinearLayout) {
                v.setAlpha(i == targetRow ? 1f : 0.55f);
            }
        }
        if (targetRow >= 0 && targetRow < paneRows.size()) {
            View row = paneRows.get(targetRow);
            if (row != null) row.requestFocus();
        }
    }

    private void moveReorder(int delta) {
        if (reorderIndex < 0) return;
        int j = reorderIndex + delta;
        if (j < 0 || j >= apps.size()) return;
        AppEntry tmp = apps.get(reorderIndex);
        apps.set(reorderIndex, apps.get(j));
        apps.set(j, tmp);
        reorderIndex = j;
        repo.saveOrder(apps);
        host.onAppsChanged();
        rebuildPane();
        // Keep focus on the reordered row
        post(() -> {
            int rowIdx = appsRowOffset + reorderIndex;
            if (reorderIndex >= 0 && rowIdx < paneRows.size()) {
                paneRows.get(rowIdx).requestFocus();
            }
        });
    }

    private void endReorder() {
        reordering = false;
        reorderIndex = -1;
        footer.setText("OK to change   ·   Back to go back");
        for (View v : paneRows) v.setAlpha(1f);
        rebuildPane();
    }

    private void autoEnhanceIcons() {
        List<AppEntry> targets = new ArrayList<>();
        for (AppEntry e : apps) {
            if (AppRepo.SETTINGS_PKG.equals(e.pkg) || AppRepo.STORE_PKG.equals(e.pkg)) continue;
            if (repo.isLowResSource(e.pkg)) targets.add(e);
        }
        if (targets.isEmpty()) {
            status("All app icons are already high-res");
            return;
        }
        status("Enhancing " + targets.size() + " low-res icon" + (targets.size() == 1 ? "" : "s") + "…");
        worker.execute(() -> {
            int upgraded = 0;
            for (int i = 0; i < targets.size(); i++) {
                AppEntry e = targets.get(i);
                final int idx = i + 1;
                ui.post(() -> status("Enhancing " + idx + "/" + targets.size() + ": " + e.label));
                try {
                    String q = IconFetcher.normalizeQuery(e.pkg, e.label);
                    List<IconFetcher.Result> res = IconFetcher.search(q);
                    if (!res.isEmpty()) {
                        android.graphics.Bitmap bmp = IconFetcher.download(res.get(0).artUrl);
                        if (bmp != null) {
                            boolean ok = repo.saveCustomIcon(e.pkg, bmp, Art.STYLE_AUTO);
                            bmp.recycle();
                            if (ok) upgraded++;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            final int total = upgraded;
            ui.post(() -> {
                if (total > 0) host.onAppsChanged();
                rebuildPane();
                status(total > 0 ? ("Enhanced " + total + " icon" + (total == 1 ? "" : "s"))
                        : "No matching high-res artwork found");
            });
        });
    }

    // ---- Sound & Motion --------------------------------------------------------------------

    private void buildSound() {
        sectionHeader("Sounds & performance");
        toggleRow("Navigation sounds", "TvOS-style focus and select cues", fx.isEnabled(), () -> {
            boolean on = !fx.isEnabled();
            fx.setEnabled(on);
            if (on) fx.select();
            status("Sounds " + (on ? "on" : "off"));
        });
        toggleRow("Lighter mode", "Simplifies glass blur and animations for older TVs",
                GlassConfig.lighterMode(), () -> {
                    GlassConfig.setLighterMode(!GlassConfig.lighterMode());
                    host.onGlassChanged();
                    applyBackdropGlass();
                    updateAdaptiveBackdrop(lastBehind);
                    rebuildPane();
                    status("Lighter mode " + (GlassConfig.lighterMode() ? "on" : "off"));
                });
        sectionHeader("Screensaver");
        valueRow("Art Mode", "Play your artwork or aerial video", "Open", () -> {
            host.onSettingsClosed();
            getContext().startActivity(new android.content.Intent(getContext(), ArtModeActivity.class));
        });
        valueRow("Screensaver settings", "Open Art Mode or Home Screen", "Open", () -> {
            host.onSettingsClosed();
            getContext().startActivity(new android.content.Intent(getContext(), ArtModeActivity.class));
        });
    }

    // ---- System ----------------------------------------------------------------------------

    private void buildSystem() {
        sectionHeader("Profile");
        valueRow("Profile name", "Your name on the capsule", prefs.getString("profile_name", "Dev"), () -> openName());
        sectionHeader("Shortcuts");
        valueRow("Android TV settings", "Device, network, apps", "Open", () -> {
            host.onSettingsClosed();
            Actions.settings(getContext());
        });
        valueRow("Restart Halo Home", "Relaunch the home screen", "Restart", () -> {
            host.onRestartHome();
        });
        sectionHeader("Reset");
        dangerRow("Reset all settings", "Clear every Halo preference", () -> confirmReset());
    }

    private void openName() {
        inlineMode = true;
        paneCards.removeAllViews();
        paneRows.clear();
        sectionHeaders.clear();
        LinearLayout card = card();
        TextView t = text(11, 600, 0xFFFFFFFF);
        t.setText("Profile name");
        card.addView(t);
        EditText input = new EditText(getContext());
        input.setHint("Your name");
        input.setHintTextColor(0x80FFFFFF);
        input.setTextColor(0xFFFFFFFF);
        input.setTextSize(16);
        input.setSingleLine(true);
        input.setTypeface(Ui.font(500));
        input.setText(prefs.getString("profile_name", "Dev"));
        input.setSelectAllOnFocus(true);
        input.setBackground(new GradientDrawable());
        ((GradientDrawable) input.getBackground()).setColor(0x26FFFFFF);
        ((GradientDrawable) input.getBackground()).setCornerRadius(Ui.dp(10));
        input.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        card.addView(input, new LinearLayout.LayoutParams(-1, -2));
        Button save = new Button(getContext());
        save.setText("Save");
        save.setTextColor(0xFFFFFFFF);
        save.setTextSize(13);
        save.setTypeface(Ui.font(600));
        save.setBackground(new GradientDrawable());
        ((GradientDrawable) save.getBackground()).setColor(0x33FFFFFF);
        ((GradientDrawable) save.getBackground()).setCornerRadius(Ui.dp(10));
        save.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        save.setStateListAnimator(null);
        save.setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (!name.isEmpty()) {
                prefs.edit().putString("profile_name", name).apply();
                host.onProfileNameChanged();
                status("Saved");
            }
            inlineMode = false;
            selectCategory(CAT_SYSTEM);
        });
        card.addView(save, new LinearLayout.LayoutParams(-1, -2));
        Glass.interactive(save, 1.02f, true, null);
        paneCards.addView(card);
        paneRows.add(input);
        paneRows.add(save);
        post(() -> input.requestFocus());
    }

    private void confirmReset() {
        paneCards.removeAllViews();
        paneRows.clear();
        sectionHeaders.clear();
        LinearLayout card = card();
        TextView t = text(11, 600, 0xFFFFFFFF);
        t.setText("Reset all settings?");
        card.addView(t);
        TextView sub = text(10.5f, 500, 0x99FFFFFF);
        sub.setText("This clears every Halo preference — glass, wallpaper, apps, sounds. This can't be undone.");
        sub.setPadding(0, Ui.dp(4), 0, Ui.dp(10));
        card.addView(sub);
        Button yes = new Button(getContext());
        yes.setText("Reset everything");
        yes.setTextColor(0xFFFFFFFF);
        yes.setTextSize(12);
        yes.setTypeface(Ui.font(600));
        yes.setBackground(new GradientDrawable());
        ((GradientDrawable) yes.getBackground()).setColor(0xB33A2A2A);
        ((GradientDrawable) yes.getBackground()).setCornerRadius(Ui.dp(10));
        yes.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        yes.setStateListAnimator(null);
        yes.setOnClickListener(v -> {
            host.onResetAllSettings();
            close();
        });
        Glass.interactive(yes, 1.02f, true, null);
        card.addView(yes, new LinearLayout.LayoutParams(-1, -2));
        Button no = new Button(getContext());
        no.setText("Cancel");
        no.setTextColor(0xFFFFFFFF);
        no.setTextSize(12);
        no.setTypeface(Ui.font(600));
        no.setBackground(new GradientDrawable());
        ((GradientDrawable) no.getBackground()).setColor(0x26FFFFFF);
        ((GradientDrawable) no.getBackground()).setCornerRadius(Ui.dp(10));
        no.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        no.setStateListAnimator(null);
        no.setOnClickListener(v -> {
            inlineMode = false;
            selectCategory(CAT_SYSTEM);
        });
        Glass.interactive(no, 1.02f, true, null);
        card.addView(no, new LinearLayout.LayoutParams(-1, -2));
        paneCards.addView(card);
        paneRows.add(yes);
        paneRows.add(no);
        post(() -> no.requestFocus());
    }

    // ---- row builders ----------------------------------------------------------------------

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        card.setBackground(Glass.settingsCard(16));
        card.setElevation(Ui.dp(2));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(8);
        card.setLayoutParams(lp);
        return card;
    }

    private void sectionHeader(String text) {
        TextView t = new TextView(getContext());
        t.setText(text.toUpperCase());
        t.setTextColor(darkText ? 0x99141418 : 0x80FFFFFF);
        t.setTextSize(9.5f);
        t.setTypeface(Ui.font(700));
        t.setLetterSpacing(0.08f);
        t.setPadding(Ui.dp(2), Ui.dp(10), Ui.dp(2), Ui.dp(4));
        t.setIncludeFontPadding(false);
        sectionHeaders.add(t);
        paneCards.addView(t);
    }

    private TextView text(float sp, int weight, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(sp);
        t.setTypeface(Ui.font(weight));
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private void toggleRow(String title, String subtitle, boolean checked, Runnable onClick) {
        LinearLayout card = card();
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(Glass.settingsCard(14));
        row.setOnClickListener(v -> onClick.run());
        TextView t = text(11.5f, 600, 0xFFFFFFFF);
        t.setDuplicateParentStateEnabled(true);
        t.setTextColor(INK_PRIMARY);
        t.setText(title);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        View check = new View(getContext());
        check.setDuplicateParentStateEnabled(true);
        if (checked) {
            GradientDrawable onBg = new GradientDrawable();
            onBg.setCornerRadius(Ui.dp(10));
            onBg.setColor(0xFF30D158);
            ImageView tick = new ImageView(getContext());
            tick.setImageResource(R.drawable.ic_check);
            tick.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            LinearLayout tickWrap = new LinearLayout(getContext());
            tickWrap.setGravity(Gravity.CENTER);
            tickWrap.setBackground(onBg);
            tickWrap.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20)));
            tickWrap.addView(tick, new LinearLayout.LayoutParams(Ui.dp(13), Ui.dp(13)));
            row.addView(tickWrap);
        } else {
            StateListDrawable ring = new StateListDrawable();
            GradientDrawable fRing = new GradientDrawable();
            fRing.setCornerRadius(Ui.dp(10));
            fRing.setColor(0x00000000);
            fRing.setStroke(Math.max(1, Ui.dp(1.2f)), 0x99111318);
            GradientDrawable iRing = new GradientDrawable();
            iRing.setCornerRadius(Ui.dp(10));
            iRing.setColor(0x00000000);
            iRing.setStroke(Math.max(1, Ui.dp(1.2f)), 0x66FFFFFF);
            ring.addState(new int[] {android.R.attr.state_focused}, fRing);
            ring.addState(new int[] {}, iRing);
            check.setBackground(ring);
            check.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20)));
            row.addView(check);
        }
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        Glass.interactive(row, 1.02f, true, null);
        TextView s = text(9.5f, 500, 0x99FFFFFF);
        s.setText(subtitle);
        s.setPadding(Ui.dp(2), Ui.dp(4), Ui.dp(2), 0);
        card.addView(s);
        paneCards.addView(card);
        paneRows.add(row);
    }

    private LinearLayout valueRow(String title, String subtitle, String value, Runnable onClick) {
        LinearLayout card = card();
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(Glass.settingsCard(14));
        row.setOnClickListener(v -> onClick.run());
        TextView t = text(11.5f, 600, 0xFFFFFFFF);
        t.setDuplicateParentStateEnabled(true);
        t.setTextColor(INK_PRIMARY);
        t.setText(title);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = text(11, 600, 0xB3FFFFFF);
        v.setDuplicateParentStateEnabled(true);
        v.setTextColor(INK_SECONDARY);
        v.setText(value);
        v.setGravity(Gravity.END);
        row.addView(v, new LinearLayout.LayoutParams(-2, -2));
        if ("Wallpaper".equals(title)) wallpaperValue = v;
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        Glass.interactive(row, 1.02f, true, null);
        TextView s = text(9.5f, 500, 0x99FFFFFF);
        s.setText(subtitle);
        s.setPadding(Ui.dp(2), Ui.dp(4), Ui.dp(2), 0);
        card.addView(s);
        paneCards.addView(card);
        paneRows.add(row);
        return row;
    }

    private void dangerRow(String title, String subtitle, Runnable onClick) {
        LinearLayout card = card();
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(Glass.settingsCard(14));
        row.setOnClickListener(v -> onClick.run());
        TextView t = text(11.5f, 600, 0xFFFF6B5E);
        t.setDuplicateParentStateEnabled(true);
        t.setTextColor(INK_DANGER);
        t.setText(title);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        Glass.interactive(row, 1.02f, true, null);
        TextView s = text(9.5f, 500, 0x99FFFFFF);
        s.setText(subtitle);
        s.setPadding(Ui.dp(2), Ui.dp(4), Ui.dp(2), 0);
        card.addView(s);
        paneCards.addView(card);
        paneRows.add(row);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private void status(String msg) {
        if (statusReset != null) ui.removeCallbacks(statusReset);
        footer.setText(msg);
        footer.setTextColor(darkText ? 0xFF007AFF : 0xFF5AC8FA);
        statusReset = () -> {
            statusReset = null;
            footer.setTextColor(darkText ? 0x99141418 : 0x99FFFFFF);
            footer.setText(reordering ? "Up / Down to move   ·   OK or Back when done"
                    : "OK to change   ·   Back to go back");
        };
        ui.postDelayed(statusReset, 1600);
    }

    private void reloadApps() {
        apps.clear();
        apps.addAll(repo.loadAll());
    }

    // ---- key handling -----------------------------------------------------------------------

    /** Returns true if the key was consumed. */
    boolean handleKeyEvent(KeyEvent e) {
        if (!isOpen()) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        int key = e.getKeyCode();

        if (inlineMode) {
            if (key == KeyEvent.KEYCODE_BACK) {
                inlineMode = false;
                selectCategory(category);
                return true;
            }
            return false;  // let the system handle input keys
        }

        if (reordering) {
            if (key == KeyEvent.KEYCODE_DPAD_UP) { moveReorder(-1); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { moveReorder(1); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_BACK) {
                endReorder();
                return true;
            }
            return true;
        }

        if (key == KeyEvent.KEYCODE_BACK) {
            close();
            return true;
        }

        // Rail → pane / pane → rail navigation
        View focus = getRootView() != null ? getRootView().findFocus() : null;
        boolean focusInRail = focus != null && isInside(focus, rail);
        if (focusInRail && (key == KeyEvent.KEYCODE_DPAD_RIGHT || key == KeyEvent.KEYCODE_DPAD_CENTER)) {
            View first = paneRows.isEmpty() ? null : paneRows.get(0);
            if (first != null) {
                first.requestFocus();
                return true;
            }
        }
        if (!focusInRail && key == KeyEvent.KEYCODE_DPAD_LEFT) {
            View cat = railRows.get(category);
            if (cat != null) {
                cat.requestFocus();
                return true;
            }
        }
        return false;
    }

    private boolean isInside(View v, View parent) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) if (p == parent) return true;
        return false;
    }
}
