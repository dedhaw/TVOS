package com.halo.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen two-pane tvOS Liquid Glass App Store overlay combining curated TV apps,
 * multi-catalog search (Aptoide TV, F-Droid, GitHub), and wireless QR APK/icon drop.
 */
final class AppStoreOverlay extends FrameLayout {
    interface Host {
        void onAppStoreClosed();
        void onAppsChanged();
    }

    private static final int TAB_SEARCH = 0;
    private static final int TAB_FEATURED = 1;
    private static final int TAB_MEDIA = 2;
    private static final int TAB_UTILITIES = 3;
    private static final int TAB_DROP = 4;

    private static final String[] TAB_LABELS = {
            "Search", "Featured", "Media", "Utilities", "From Phone / Mac"
    };
    private static final int[] TAB_ICONS = {
            R.drawable.ic_search, R.drawable.ic_sparkles, R.drawable.ic_tv,
            R.drawable.ic_grid, R.drawable.ic_download
    };
    private static final String[] TAB_HINTS = {
            "Search Aptoide TV, F-Droid & GitHub",
            "Essential TV apps",
            "Streaming & video players",
            "Browsers, streaming & tools",
            "Wireless QR APK & icon drop"
    };

    private static final String[] FILTER_LABELS = {"All", "Aptoide TV", "F-Droid", "GitHub"};
    private static final String[] FILTER_SOURCES = {
            null, AppCatalog.SRC_APTOIDE_TV, AppCatalog.SRC_FDROID, AppCatalog.SRC_GITHUB
    };
    private static final String[] QUICK_SUGGESTIONS = {
            "YouTube", "Netflix", "Spotify", "VLC", "Kodi", "Jellyfin"
    };

    private static final ColorStateList INK_PRIMARY = ink(0xFF0E1118, 0xFFFFFFFF);
    private static final ColorStateList INK_RAIL = ink(0xFF0E1118, 0xFFE2E8F4);
    private static final ColorStateList INK_SECONDARY = ink(0xFF3E475C, 0xFFB0BCD4);
    private static final ColorStateList INK_TERTIARY = ink(0xFF525D75, 0xFF8C99B5);
    private static final ColorStateList INK_TRUSTED = ink(0xFF15803D, 0xFF34D399);
    private static final ColorStateList INK_BLUE_BTN = ink(0xFF0A84FF, 0xFFFFFFFF);

    private static ColorStateList ink(int focused, int idle) {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {}},
                new int[] {focused, idle});
    }

    private final Host host;
    private final AppRepo repo;
    private final ApkInstaller installer;
    private final FrameLayout backdrop;
    private final LinearLayout rail;
    private final LinearLayout paneFrame;
    private final TextView paneTitle;
    private final TextView paneHint;
    private final ScrollView scroller;
    private final LinearLayout paneCards;
    private final TextView footer;
    private final List<View> railRows = new ArrayList<>();
    private final List<CardHolder> cardHolders = new ArrayList<>();
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(24);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService iconWorker = Executors.newFixedThreadPool(3);

    private int activeTab = TAB_FEATURED;
    private Bitmap lastBehind;
    private Runnable statusReset;
    private volatile boolean released = false;
    private boolean packageReceiverRegistered = false;

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (released || !isOpen() || intent == null) return;
            if (!Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) return;
            refreshCardsInstallState();
            if (host != null) host.onAppsChanged();
        }
    };

    // Search state
    private EditText searchInput;
    private LinearLayout searchResultsContainer;
    private final List<TextView> filterPills = new ArrayList<>();
    private int activeFilterIdx = 0;
    private String lastSearchQuery = "";
    private List<AppCatalog.Item> lastSearchResults;
    private int searchGeneration = 0;
    private boolean searchInFlight = false;

    // Install state
    private boolean installing = false;
    private String installingItemKey;
    private CardHolder installingCard;

    // Wireless drop state
    private LanDropServer dropServer;
    private ImageView dropQrView;
    private Bitmap dropQrBitmap;
    private TextView dropUrlView;
    private TextView dropLogView;
    private final List<String> dropLogs = new ArrayList<>();

    private static final class CardHolder {
        final AppCatalog.Item item;
        final String key;
        final TextView badge;
        boolean alive = true;

        CardHolder(AppCatalog.Item item, String key, TextView badge) {
            this.item = item;
            this.key = key;
            this.badge = badge;
        }
    }

    AppStoreOverlay(Context c, Host host, AppRepo repo) {
        super(c);
        this.host = host;
        this.repo = repo;
        this.installer = new ApkInstaller(c);
        setClickable(true);
        setClipChildren(false);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);

        backdrop = new FrameLayout(c);
        backdrop.setBackground(appCanvasBackground());
        backdrop.setElevation(Ui.dp(0));
        addView(backdrop, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Solid App Store left sidebar (212dp) with crisp right divider
        rail = new LinearLayout(c);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(Ui.dp(16), Ui.dp(26), Ui.dp(16), Ui.dp(20));
        rail.setElevation(Ui.dp(2));
        rail.setBackgroundColor(0xFF121623);
        LayoutParams railLp = new LayoutParams(Ui.dp(212), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        backdrop.addView(rail, railLp);

        View railDivider = new View(c);
        railDivider.setBackgroundColor(0x1EFFFFFF);
        LayoutParams divLp = new LayoutParams(Math.max(1, Ui.dp(1)), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        divLp.leftMargin = Ui.dp(212);
        backdrop.addView(railDivider, divLp);

        // Brand header: Apple App Store blue rounded icon badge + title
        LinearLayout brandRow = new LinearLayout(c);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout brandBadge = new FrameLayout(c);
        GradientDrawable badgeBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xFF38B6FF, 0xFF0A84FF, 0xFF0055D4});
        badgeBg.setCornerRadius(Ui.dp(9));
        brandBadge.setBackground(badgeBg);
        ImageView brandGlyph = new ImageView(c);
        brandGlyph.setImageResource(R.drawable.ic_store);
        brandGlyph.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
        brandBadge.addView(brandGlyph, new FrameLayout.LayoutParams(Ui.dp(18), Ui.dp(18), Gravity.CENTER));
        LinearLayout.LayoutParams bbLp = new LinearLayout.LayoutParams(Ui.dp(32), Ui.dp(32));
        bbLp.rightMargin = Ui.dp(10);
        brandRow.addView(brandBadge, bbLp);

        LinearLayout brandText = new LinearLayout(c);
        brandText.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(c);
        title.setText("App Store");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(19);
        title.setTypeface(Ui.font(700));
        title.setIncludeFontPadding(false);
        brandText.addView(title);

        TextView subtitle = new TextView(c);
        subtitle.setText("Halo TV Store");
        subtitle.setTextColor(0xFF7D8BA8);
        subtitle.setTextSize(10);
        subtitle.setTypeface(Ui.font(550));
        subtitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = Ui.dp(2);
        brandText.addView(subtitle, subLp);
        brandRow.addView(brandText, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, -2);
        brLp.bottomMargin = Ui.dp(22);
        rail.addView(brandRow, brLp);

        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(12), Ui.dp(11), Ui.dp(12), Ui.dp(11));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(railRowDrawable(false));
            row.setOnClickListener(v -> selectTab(idx));
            row.setOnFocusChangeListener((v, f) -> {
                if (f && activeTab != idx) selectTab(idx);
            });

            ImageView icon = new ImageView(c);
            icon.setImageResource(TAB_ICONS[i]);
            icon.setDuplicateParentStateEnabled(true);
            icon.setImageTintList(INK_PRIMARY);
            row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(19), Ui.dp(19)));

            TextView label = new TextView(c);
            label.setText(TAB_LABELS[i]);
            label.setDuplicateParentStateEnabled(true);
            label.setTextColor(INK_RAIL);
            label.setTextSize(13);
            label.setTypeface(Ui.font(600));
            label.setIncludeFontPadding(false);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setPadding(Ui.dp(12), 0, 0, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = Ui.dp(5);
            rail.addView(row, lp);
            railRows.add(row);
        }

        // Right storefront canvas
        paneFrame = new LinearLayout(c);
        paneFrame.setOrientation(LinearLayout.VERTICAL);
        paneFrame.setPadding(Ui.dp(18), Ui.dp(26), Ui.dp(20), Ui.dp(48));
        LayoutParams paneLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        paneLp.leftMargin = Ui.dp(213);
        backdrop.addView(paneFrame, paneLp);

        paneTitle = new TextView(c);
        paneTitle.setTextColor(0xFFFFFFFF);
        paneTitle.setTextSize(22);
        paneTitle.setTypeface(Ui.font(720));
        paneTitle.setIncludeFontPadding(false);
        paneTitle.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        paneFrame.addView(paneTitle, new LinearLayout.LayoutParams(-1, -2));

        paneHint = new TextView(c);
        paneHint.setTextColor(0xFF8C99B5);
        paneHint.setTextSize(12);
        paneHint.setTypeface(Ui.font(500));
        paneHint.setIncludeFontPadding(false);
        paneHint.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
        hintLp.topMargin = Ui.dp(4);
        paneFrame.addView(paneHint, hintLp);

        scroller = new ScrollView(c);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setFocusable(false);
        scroller.setFocusableInTouchMode(false);
        scroller.setClipToPadding(true);
        scroller.setClipChildren(true);
        scroller.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        scroller.setClipToOutline(true);
        scroller.setFillViewport(true);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        scLp.topMargin = Ui.dp(14);
        paneFrame.addView(scroller, scLp);

        paneCards = new LinearLayout(c);
        paneCards.setOrientation(LinearLayout.VERTICAL);
        paneCards.setClipChildren(false);
        paneCards.setClipToPadding(false);
        paneCards.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(16));
        scroller.addView(paneCards, new ScrollView.LayoutParams(-1, -2));

        // Solid opaque status footer bar
        View footerLine = new View(c);
        footerLine.setBackgroundColor(0x1AFFFFFF);
        LayoutParams flLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(1)), Gravity.BOTTOM);
        flLp.leftMargin = Ui.dp(212);
        flLp.bottomMargin = Ui.dp(34);
        backdrop.addView(footerLine, flLp);

        footer = new TextView(c);
        footer.setTextColor(0xFF8C99B5);
        footer.setTextSize(11);
        footer.setTypeface(Ui.font(560));
        footer.setGravity(Gravity.CENTER);
        footer.setSingleLine(true);
        footer.setEllipsize(TextUtils.TruncateAt.END);
        footer.setIncludeFontPadding(false);
        footer.setBackgroundColor(0xFF0C101A);
        footer.setPadding(Ui.dp(12), Ui.dp(9), Ui.dp(12), Ui.dp(9));
        LayoutParams fLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(34), Gravity.BOTTOM | Gravity.START);
        fLp.leftMargin = Ui.dp(212);
        backdrop.addView(footer, fLp);

        setVisibility(GONE);
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    void focusDefault() {
        if (activeTab >= 0 && activeTab < railRows.size()) {
            railRows.get(activeTab).requestFocus();
        }
    }

    private void applyBackdropGlass() {
        backdrop.setBackground(appCanvasBackground());
    }

    private Drawable appCanvasBackground() {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] {0xFF0E1424, 0xFF0B0E17, 0xFF080A11});
        return g;
    }

    /** Opens the App Store overlay. @param behind blurred home snapshot (or null). */
    void open(Bitmap behind) {
        if (released) return;
        final Bitmap prev = this.lastBehind;
        this.lastBehind = behind;
        if (prev != null && prev != behind && !prev.isRecycled()) {
            post(() -> { if (!prev.isRecycled()) prev.recycle(); });
        }
        applyBackdropGlass();
        activeTab = TAB_FEATURED;
        selectTab(TAB_FEATURED);
        setVisibility(VISIBLE);
        registerPackageReceiver();
        prewarmCuratedIcons();
        setAlpha(0f);
        animate().alpha(1f).setDuration(220).setInterpolator(AppTile.EASE).start();
        post(() -> {
            View first = railRows.get(activeTab);
            if (first != null) first.requestFocus();
        });
    }

    void close() {
        if (!isOpen()) return;
        unregisterPackageReceiver();
        hideKeyboard();
        stopServer();
        setVisibility(GONE);
        clearCards();
        dropLogs.clear();
        iconCache.evictAll();

        final Bitmap prev = lastBehind;
        lastBehind = null;
        Drawable bg = backdrop.getBackground();
        backdrop.setBackground(null);
        if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();
        if (prev != null && !prev.isRecycled()) {
            post(() -> { if (!prev.isRecycled()) prev.recycle(); });
        }
        Host h = host;
        if (h != null) h.onAppStoreClosed();
    }

    void stopServer() {
        LanDropServer srv = dropServer;
        dropServer = null;
        if (srv != null) {
            try {
                srv.stop();
            } catch (Exception ignored) {}
        }
        if (dropQrView != null) {
            dropQrView.setImageDrawable(null);
        }
        if (dropQrBitmap != null && !dropQrBitmap.isRecycled()) {
            dropQrBitmap.recycle();
        }
        dropQrBitmap = null;
    }

    void release() {
        released = true;
        unregisterPackageReceiver();
        stopServer();
        ui.removeCallbacksAndMessages(null);
        installer.release();
        worker.shutdownNow();
        iconWorker.shutdownNow();
        clearCards();
        iconCache.evictAll();
        final Bitmap prev = lastBehind;
        lastBehind = null;
        Drawable bg = backdrop.getBackground();
        backdrop.setBackground(null);
        if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();
        if (prev != null && !prev.isRecycled()) {
            prev.recycle();
        }
    }

    private void registerPackageReceiver() {
        if (packageReceiverRegistered || released) return;
        IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        filter.addDataScheme("package");
        try {
            getContext().registerReceiver(packageReceiver, filter);
            packageReceiverRegistered = true;
        } catch (Exception ignored) {
        }
    }

    private void unregisterPackageReceiver() {
        if (!packageReceiverRegistered) return;
        packageReceiverRegistered = false;
        try {
            getContext().unregisterReceiver(packageReceiver);
        } catch (Exception ignored) {
        }
    }

    private void prewarmCuratedIcons() {
        if (released || worker.isShutdown()) return;
        final List<AppCatalog.Item> items = AppCatalog.curated(AppCatalog.CAT_FEATURED);
        if (items == null || items.isEmpty()) return;
        try {
            worker.execute(() -> {
                for (AppCatalog.Item item : items) {
                    if (released || !isOpen() || activeTab != TAB_FEATURED
                            || searchInFlight || Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    String url = item.iconUrl;
                    if (TextUtils.isEmpty(url)) continue;
                    Bitmap cached = iconCache.get(url);
                    if (cached != null && !cached.isRecycled()) continue;
                    Bitmap bmp = null;
                    try {
                        bmp = AppCatalog.fetchIcon(url);
                    } catch (Exception ignored) {
                    }
                    if (bmp != null && !bmp.isRecycled()) {
                        if (released || !isOpen()) {
                            bmp.recycle();
                            return;
                        }
                        iconCache.put(url, bmp);
                    }
                }
            });
        } catch (Exception ignored) {
        }
    }

    // ---- tabs / panes ----------------------------------------------------------------------

    private void selectTab(int idx) {
        if (idx < 0 || idx >= TAB_LABELS.length) return;
        if (activeTab == TAB_DROP && idx != TAB_DROP) stopServer();
        if (activeTab == TAB_SEARCH && idx != TAB_SEARCH) hideKeyboard();
        activeTab = idx;
        for (int i = 0; i < railRows.size(); i++) {
            railRows.get(i).setBackground(railRowDrawable(i == idx));
        }
        paneTitle.setText(TAB_LABELS[idx]);
        paneHint.setText(TAB_HINTS[idx]);
        resetFooterDefault();
        rebuildPane();
    }

    private void rebuildPane() {
        clearCards();
        paneCards.removeAllViews();
        scroller.scrollTo(0, 0);
        searchResultsContainer = null;
        searchInput = null;
        filterPills.clear();
        dropQrView = null;
        dropUrlView = null;
        dropLogView = null;

        switch (activeTab) {
            case TAB_SEARCH:
                buildSearchPane();
                break;
            case TAB_FEATURED:
                buildCatalogPane(AppCatalog.CAT_FEATURED);
                break;
            case TAB_MEDIA:
                buildCatalogPane(AppCatalog.CAT_MEDIA);
                break;
            case TAB_UTILITIES:
                buildCatalogPane(AppCatalog.CAT_UTILITIES);
                break;
            case TAB_DROP:
                buildDropPane();
                break;
        }
    }

    private void clearCards() {
        for (CardHolder h : cardHolders) h.alive = false;
        cardHolders.clear();
        installingCard = null;
    }

    // ---- Search tab ------------------------------------------------------------------------

    private void buildSearchPane() {
        Context c = getContext();

        // Top search bar card
        LinearLayout searchCard = card();
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        searchInput = new EditText(c);
        searchInput.setHint("Search apps across all catalogs…");
        searchInput.setHintTextColor(0x80FFFFFF);
        searchInput.setTextColor(0xFFFFFFFF);
        searchInput.setTextSize(14);
        searchInput.setSingleLine(true);
        searchInput.setTypeface(Ui.font(500));
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setBackground(inputBackground());
        searchInput.setPadding(Ui.dp(12), Ui.dp(9), Ui.dp(12), Ui.dp(9));
        if (!lastSearchQuery.isEmpty()) {
            searchInput.setText(lastSearchQuery);
            searchInput.setSelection(lastSearchQuery.length());
        }
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                triggerSearchFromInput();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0, -2, 1f);
        inLp.rightMargin = Ui.dp(10);
        bar.addView(searchInput, inLp);

        TextView searchBtn = new TextView(c);
        searchBtn.setText("Search");
        searchBtn.setTextColor(INK_BLUE_BTN);
        searchBtn.setTextSize(12.5f);
        searchBtn.setTypeface(Ui.font(700));
        searchBtn.setIncludeFontPadding(false);
        searchBtn.setGravity(Gravity.CENTER);
        searchBtn.setFocusable(true);
        searchBtn.setClickable(true);
        searchBtn.setBackground(primaryButtonDrawable(12));
        searchBtn.setPadding(Ui.dp(20), Ui.dp(11), Ui.dp(20), Ui.dp(11));
        searchBtn.setOnClickListener(v -> triggerSearchFromInput());
        bar.addView(searchBtn, new LinearLayout.LayoutParams(-2, -2));

        searchCard.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        // Filter pills row
        LinearLayout filterRow = new LinearLayout(c);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(-1, -2);
        frLp.topMargin = Ui.dp(12);
        for (int i = 0; i < FILTER_LABELS.length; i++) {
            final int idx = i;
            TextView pill = new TextView(c);
            pill.setText(FILTER_LABELS[i]);
            pill.setTextColor(INK_PRIMARY);
            pill.setTextSize(11);
            pill.setTypeface(Ui.font(650));
            pill.setIncludeFontPadding(false);
            pill.setGravity(Gravity.CENTER);
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setBackground(filterPillDrawable(i == activeFilterIdx));
            pill.setPadding(Ui.dp(14), Ui.dp(7), Ui.dp(14), Ui.dp(7));
            pill.setOnClickListener(v -> selectFilter(idx));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-2, -2);
            if (i < FILTER_LABELS.length - 1) pLp.rightMargin = Ui.dp(8);
            filterRow.addView(pill, pLp);
            filterPills.add(pill);
        }
        searchCard.addView(filterRow, frLp);
        paneCards.addView(searchCard);

        searchResultsContainer = new LinearLayout(c);
        searchResultsContainer.setOrientation(LinearLayout.VERTICAL);
        searchResultsContainer.setClipChildren(false);
        paneCards.addView(searchResultsContainer, new LinearLayout.LayoutParams(-1, -2));

        renderSearchBody();
    }

    private void selectFilter(int idx) {
        if (idx < 0 || idx >= FILTER_LABELS.length) return;
        activeFilterIdx = idx;
        for (int i = 0; i < filterPills.size(); i++) {
            filterPills.get(i).setBackground(filterPillDrawable(i == idx));
        }
        String q = searchInput != null ? searchInput.getText().toString().trim() : lastSearchQuery;
        if (!q.isEmpty()) {
            runSearch(q);
        }
    }

    private void triggerSearchFromInput() {
        if (searchInput == null) return;
        String q = searchInput.getText().toString().trim();
        if (q.isEmpty()) {
            status("Type an app name or choose a suggestion");
            return;
        }
        hideKeyboard();
        runSearch(q);
    }

    private void runSearch(final String query) {
        final String trimmed = query != null ? query.trim() : "";
        if (trimmed.isEmpty()) return;
        lastSearchQuery = trimmed;
        searchInFlight = true;
        final int gen = ++searchGeneration;
        final String sourceFilter = FILTER_SOURCES[activeFilterIdx];

        renderSearchBody();
        worker.execute(() -> {
            List<AppCatalog.Item> found;
            try {
                found = AppCatalog.searchAll(trimmed, sourceFilter);
            } catch (Exception ex) {
                found = new ArrayList<>();
            }
            final List<AppCatalog.Item> finalFound = found != null ? found : new ArrayList<>();
            ui.post(() -> {
                if (released || gen != searchGeneration) return;
                searchInFlight = false;
                lastSearchResults = finalFound;
                if (activeTab == TAB_SEARCH && isOpen()) {
                    renderSearchBody();
                }
            });
        });
    }

    private void renderSearchBody() {
        if (searchResultsContainer == null) return;
        clearCards();
        searchResultsContainer.removeAllViews();
        Context c = getContext();

        if (searchInFlight) {
            LinearLayout card = card();
            TextView msg = text(12, 600, 0xFFFFFFFF);
            msg.setText("Searching catalogs for \"" + lastSearchQuery + "\"…");
            card.addView(msg);
            TextView sub = text(10.5f, 500, 0x99FFFFFF);
            sub.setText("Querying " + FILTER_LABELS[activeFilterIdx] + " sources");
            sub.setPadding(0, Ui.dp(4), 0, 0);
            card.addView(sub);
            searchResultsContainer.addView(card);
            return;
        }

        if (lastSearchQuery.isEmpty()) {
            sectionHeaderInto(searchResultsContainer, "Popular searches");
            LinearLayout chipCard = card();
            for (int rowStart = 0; rowStart < QUICK_SUGGESTIONS.length; rowStart += 3) {
                LinearLayout row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                for (int j = rowStart; j < Math.min(rowStart + 3, QUICK_SUGGESTIONS.length); j++) {
                    final String term = QUICK_SUGGESTIONS[j];
                    TextView chip = new TextView(c);
                    chip.setText(term);
                    chip.setTextColor(INK_PRIMARY);
                    chip.setTextSize(12);
                    chip.setTypeface(Ui.font(600));
                    chip.setIncludeFontPadding(false);
                    chip.setGravity(Gravity.CENTER);
                    chip.setFocusable(true);
                    chip.setClickable(true);
                    chip.setBackground(storeTileDrawable(12));
                    chip.setPadding(Ui.dp(14), Ui.dp(11), Ui.dp(14), Ui.dp(11));
                    chip.setOnClickListener(v -> {
                        if (searchInput != null) {
                            searchInput.setText(term);
                            searchInput.setSelection(term.length());
                        }
                        hideKeyboard();
                        runSearch(term);
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                    if (j % 3 < 2) lp.rightMargin = Ui.dp(8);
                    row.addView(chip, lp);
                }
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (rowStart > 0) rowLp.topMargin = Ui.dp(8);
                chipCard.addView(row, rowLp);
            }
            searchResultsContainer.addView(chipCard);
            return;
        }

        if (lastSearchResults == null || lastSearchResults.isEmpty()) {
            LinearLayout empty = card();
            TextView msg = text(12.5f, 600, 0xFFFFFFFF);
            msg.setText("No matches for \"" + lastSearchQuery + "\"");
            empty.addView(msg);
            TextView hint = text(10.5f, 500, 0x99FFFFFF);
            hint.setText("Try another query, switch catalog filter, or use From Phone / Mac to sideload an APK.");
            hint.setPadding(0, Ui.dp(4), 0, 0);
            empty.addView(hint);
            searchResultsContainer.addView(empty);
        } else {
            sectionHeaderInto(searchResultsContainer,
                    lastSearchResults.size() + " result" + (lastSearchResults.size() == 1 ? "" : "s"));
            addAppGridInto(searchResultsContainer, lastSearchResults);
        }

        if (AppCatalog.hasAmazonAppstore(c)) {
            searchResultsContainer.addView(buildAmazonSearchCard(lastSearchQuery));
        }
    }

    private View buildAmazonSearchCard(final String query) {
        final Context c = getContext();
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(15), Ui.dp(13), Ui.dp(15), Ui.dp(13));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(storeTileDrawable(16));
        row.setElevation(Ui.dp(2));
        Glass.lift(row, 1.015f);

        FrameLayout iconWrap = new FrameLayout(c);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setCornerRadius(Ui.dp(13));
        iconBg.setColor(0xFF252D42);
        iconBg.setStroke(Math.max(1, Ui.dp(0.75f)), 0x2EFFFFFF);
        iconWrap.setBackground(iconBg);

        ImageView icon = new ImageView(c);
        icon.setImageResource(R.drawable.ic_store);
        icon.setImageTintList(ColorStateList.valueOf(0xFF5AC8FA));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconWrap.addView(icon, new FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), Gravity.CENTER));

        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44));
        iconLp.rightMargin = Ui.dp(14);
        row.addView(iconWrap, iconLp);

        LinearLayout metaCol = new LinearLayout(c);
        metaCol.setOrientation(LinearLayout.VERTICAL);
        metaCol.setDuplicateParentStateEnabled(true);

        TextView title = text(13, 700, 0xFFFFFFFF);
        title.setText("Search in Amazon Appstore");
        title.setDuplicateParentStateEnabled(true);
        title.setTextColor(INK_PRIMARY);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView sub = text(10.5f, 500, 0xFFB0BCD4);
        sub.setText("Search Fire TV Appstore for \"" + query + "\"");
        sub.setDuplicateParentStateEnabled(true);
        sub.setTextColor(INK_SECONDARY);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = Ui.dp(3);
        metaCol.addView(sub, subLp);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLp.rightMargin = Ui.dp(12);
        row.addView(metaCol, colLp);

        TextView actionBadge = new TextView(c);
        actionBadge.setText("Open");
        actionBadge.setDuplicateParentStateEnabled(true);
        actionBadge.setTextColor(0xFFFFFFFF);
        actionBadge.setBackground(pillDrawable(0xFF0066E5, 0xFF0A84FF));
        actionBadge.setTextSize(11f);
        actionBadge.setTypeface(Ui.font(750));
        actionBadge.setIncludeFontPadding(false);
        actionBadge.setGravity(Gravity.CENTER);
        actionBadge.setSingleLine(true);
        actionBadge.setMinWidth(Ui.dp(56));
        actionBadge.setPadding(Ui.dp(12), Ui.dp(7), Ui.dp(12), Ui.dp(7));
        row.addView(actionBadge, new LinearLayout.LayoutParams(-2, -2));

        row.setOnClickListener(v -> {
            Intent intent = AppCatalog.amazonSearchIntent(query);
            if (intent == null || intent.resolveActivity(c.getPackageManager()) == null) {
                intent = AppCatalog.amazonSearchIntent(c, query);
            }
            if (intent == null) {
                status("Amazon Appstore is unavailable");
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                c.startActivity(intent);
            } catch (Exception ex) {
                status("Could not open Amazon Appstore");
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(4);
        lp.bottomMargin = Ui.dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    // ---- Curated Catalog tabs --------------------------------------------------------------

    private void buildCatalogPane(int category) {
        List<AppCatalog.Item> items = AppCatalog.curated(category);
        if (items == null || items.isEmpty()) {
            LinearLayout empty = card();
            TextView msg = text(12, 600, 0xFFFFFFFF);
            msg.setText("No apps in this category yet");
            empty.addView(msg);
            paneCards.addView(empty);
            return;
        }
        if (category == AppCatalog.CAT_FEATURED && !items.isEmpty()) {
            paneCards.addView(buildHeroCard(items.get(0)));
            if (items.size() > 1) {
                sectionHeaderInto(paneCards, "Essential TV apps");
                addAppGridInto(paneCards, items.subList(1, items.size()));
            }
            return;
        }
        sectionHeaderInto(paneCards, items.size() + " curated TV apps");
        addAppGridInto(paneCards, items);
    }

    /** Arranges app cards in a crisp 2-column tvOS App Store grid. */
    private void addAppGridInto(LinearLayout parent, List<AppCatalog.Item> items) {
        Context c = getContext();
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            View left = buildAppCard(items.get(i));
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lLp.rightMargin = Ui.dp(10);
            row.addView(left, lLp);
            if (i + 1 < items.size()) {
                View right = buildAppCard(items.get(i + 1));
                row.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            } else {
                row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            rLp.bottomMargin = Ui.dp(10);
            parent.addView(row, rLp);
        }
    }

    /** Full-width editorial spotlight banner at the top of Featured, like the Apple TV App Store. */
    private View buildHeroCard(final AppCatalog.Item item) {
        final Context c = getContext();
        final String key = itemKey(item);

        LinearLayout hero = new LinearLayout(c);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(18));
        hero.setFocusable(true);
        hero.setClickable(true);
        hero.setBackground(heroCardDrawable());
        hero.setElevation(Ui.dp(4));
        Glass.lift(hero, 1.015f);

        FrameLayout iconWrap = new FrameLayout(c);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setCornerRadius(Ui.dp(16));
        iconBg.setColor(0xFF1F273B);
        iconBg.setStroke(Math.max(1, Ui.dp(1f)), 0x33FFFFFF);
        iconWrap.setBackground(iconBg);
        iconWrap.setClipToOutline(true);

        ImageView iconPlaceholder = new ImageView(c);
        iconPlaceholder.setImageResource(R.drawable.ic_store);
        iconPlaceholder.setImageTintList(ColorStateList.valueOf(0x80FFFFFF));
        iconPlaceholder.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconWrap.addView(iconPlaceholder, new FrameLayout.LayoutParams(Ui.dp(30), Ui.dp(30), Gravity.CENTER));

        ImageView iconView = new ImageView(c);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconWrap.addView(iconView, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(64));
        iconLp.rightMargin = Ui.dp(18);
        hero.addView(iconWrap, iconLp);
        loadIconAsync(item.iconUrl, iconView, iconPlaceholder);

        LinearLayout meta = new LinearLayout(c);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setDuplicateParentStateEnabled(true);

        TextView eyebrow = text(9.5f, 750, 0xFF5AC8FA);
        eyebrow.setText("FEATURED FOR YOUR TV");
        eyebrow.setLetterSpacing(0.10f);
        eyebrow.setDuplicateParentStateEnabled(true);
        eyebrow.setTextColor(ink(0xFF0A84FF, 0xFF5AC8FA));
        meta.addView(eyebrow);

        TextView name = text(17.5f, 750, 0xFFFFFFFF);
        name.setText(item.name != null ? item.name : item.pkg);
        name.setDuplicateParentStateEnabled(true);
        name.setTextColor(INK_PRIMARY);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(-1, -2);
        nLp.topMargin = Ui.dp(3);
        meta.addView(name, nLp);

        TextView desc = text(11.5f, 500, 0xFFB8C5DE);
        desc.setText(!TextUtils.isEmpty(item.summary) ? item.summary : item.pkg);
        desc.setDuplicateParentStateEnabled(true);
        desc.setTextColor(INK_SECONDARY);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
        dLp.topMargin = Ui.dp(3);
        meta.addView(desc, dLp);

        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, -2, 1f);
        mLp.rightMargin = Ui.dp(16);
        hero.addView(meta, mLp);

        TextView actionBadge = new TextView(c);
        actionBadge.setDuplicateParentStateEnabled(true);
        actionBadge.setTextSize(12.5f);
        actionBadge.setTypeface(Ui.font(750));
        actionBadge.setIncludeFontPadding(false);
        actionBadge.setGravity(Gravity.CENTER);
        actionBadge.setSingleLine(true);
        actionBadge.setMinWidth(Ui.dp(78));
        actionBadge.setPadding(Ui.dp(18), Ui.dp(9), Ui.dp(18), Ui.dp(9));
        hero.addView(actionBadge, new LinearLayout.LayoutParams(-2, -2));

        final CardHolder holder = new CardHolder(item, key, actionBadge);
        cardHolders.add(holder);
        if (installing && key.equals(installingItemKey)) {
            installingCard = holder;
            applyActionBadge(holder, "Installing…", BadgeStyle.PROGRESS);
        } else {
            refreshCardBadge(holder);
        }
        hero.setOnClickListener(v -> onAppCardClicked(holder));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(12);
        hero.setLayoutParams(lp);
        return hero;
    }

    private View buildAppCard(final AppCatalog.Item item) {
        final Context c = getContext();
        final String key = itemKey(item);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(13), Ui.dp(12), Ui.dp(13), Ui.dp(12));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(storeTileDrawable(16));
        row.setElevation(Ui.dp(2));
        Glass.lift(row, 1.02f);

        // App icon container
        FrameLayout iconWrap = new FrameLayout(c);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setCornerRadius(Ui.dp(13));
        iconBg.setColor(0xFF252D42);
        iconBg.setStroke(Math.max(1, Ui.dp(0.75f)), 0x2EFFFFFF);
        iconWrap.setBackground(iconBg);
        iconWrap.setClipToOutline(true);

        ImageView iconPlaceholder = new ImageView(c);
        iconPlaceholder.setImageResource(R.drawable.ic_store);
        iconPlaceholder.setImageTintList(ColorStateList.valueOf(0x80FFFFFF));
        iconPlaceholder.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        FrameLayout.LayoutParams phLp = new FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), Gravity.CENTER);
        iconWrap.addView(iconPlaceholder, phLp);

        ImageView iconView = new ImageView(c);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconWrap.addView(iconView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48));
        iconLp.rightMargin = Ui.dp(12);
        row.addView(iconWrap, iconLp);

        loadIconAsync(item.iconUrl, iconView, iconPlaceholder);

        // Middle metadata column
        LinearLayout metaCol = new LinearLayout(c);
        metaCol.setOrientation(LinearLayout.VERTICAL);
        metaCol.setDuplicateParentStateEnabled(true);

        TextView name = text(13, 700, 0xFFFFFFFF);
        name.setText(item.name != null ? item.name : item.pkg);
        name.setDuplicateParentStateEnabled(true);
        name.setTextColor(INK_PRIMARY);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(name, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout badgeRow = new LinearLayout(c);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);
        badgeRow.setDuplicateParentStateEnabled(true);

        TextView srcBadge = new TextView(c);
        srcBadge.setText(sourceLabel(item.source));
        srcBadge.setDuplicateParentStateEnabled(true);
        srcBadge.setTextColor(INK_SECONDARY);
        srcBadge.setTextSize(9f);
        srcBadge.setTypeface(Ui.font(650));
        srcBadge.setIncludeFontPadding(false);
        srcBadge.setSingleLine(true);
        srcBadge.setBackground(pillDrawable(0xFFE5EAF5, 0xFF283148));
        srcBadge.setPadding(Ui.dp(6), Ui.dp(2), Ui.dp(6), Ui.dp(2));
        badgeRow.addView(srcBadge, new LinearLayout.LayoutParams(-2, -2));

        if (item.trusted) {
            TextView trusted = new TextView(c);
            trusted.setText("Trusted");
            trusted.setDuplicateParentStateEnabled(true);
            trusted.setTextColor(INK_TRUSTED);
            trusted.setTextSize(9f);
            trusted.setTypeface(Ui.font(700));
            trusted.setIncludeFontPadding(false);
            trusted.setSingleLine(true);
            trusted.setBackground(pillDrawable(0xFFDCFCE7, 0xFF143826));
            trusted.setPadding(Ui.dp(6), Ui.dp(2), Ui.dp(6), Ui.dp(2));
            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(-2, -2);
            trLp.leftMargin = Ui.dp(5);
            badgeRow.addView(trusted, trLp);
        }

        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, -2);
        brLp.topMargin = Ui.dp(4);
        metaCol.addView(badgeRow, brLp);

        String subMeta = formatVersionSize(item);
        String bodyText = !TextUtils.isEmpty(item.summary) ? item.summary
                : (!subMeta.isEmpty() ? subMeta : item.pkg);
        TextView desc = text(10f, 450, 0xFF8C99B5);
        desc.setText(bodyText);
        desc.setDuplicateParentStateEnabled(true);
        desc.setTextColor(INK_TERTIARY);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
        dLp.topMargin = Ui.dp(4);
        metaCol.addView(desc, dLp);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLp.rightMargin = Ui.dp(10);
        row.addView(metaCol, colLp);

        // Right Apple-blue Get / green Open action pill
        TextView actionBadge = new TextView(c);
        actionBadge.setDuplicateParentStateEnabled(true);
        actionBadge.setTextSize(11f);
        actionBadge.setTypeface(Ui.font(750));
        actionBadge.setIncludeFontPadding(false);
        actionBadge.setGravity(Gravity.CENTER);
        actionBadge.setSingleLine(true);
        actionBadge.setMinWidth(Ui.dp(56));
        actionBadge.setPadding(Ui.dp(12), Ui.dp(7), Ui.dp(12), Ui.dp(7));
        row.addView(actionBadge, new LinearLayout.LayoutParams(-2, -2));

        final CardHolder holder = new CardHolder(item, key, actionBadge);
        cardHolders.add(holder);
        if (installing && key.equals(installingItemKey)) {
            installingCard = holder;
            applyActionBadge(holder, "Installing…", BadgeStyle.PROGRESS);
        } else {
            refreshCardBadge(holder);
        }

        row.setOnClickListener(v -> onAppCardClicked(holder));
        return row;
    }

    private enum BadgeStyle { GET, OPEN, PROGRESS }

    private void refreshCardsInstallState() {
        for (CardHolder h : cardHolders) {
            if (!h.alive) continue;
            if (installing && h.key.equals(installingItemKey)) {
                installingCard = h;
            } else {
                refreshCardBadge(h);
            }
        }
    }

    private void refreshCardBadge(CardHolder h) {
        boolean installed = AppCatalog.isInstalled(getContext(), h.item.pkg);
        applyActionBadge(h, installed ? "Open" : "Get", installed ? BadgeStyle.OPEN : BadgeStyle.GET);
    }

    private void applyActionBadge(CardHolder h, String label, BadgeStyle style) {
        if (!h.alive) return;
        h.badge.setText(label);
        if (style == BadgeStyle.OPEN) {
            h.badge.setTextColor(0xFFFFFFFF);
            h.badge.setBackground(pillDrawable(0xFF16A34A, 0xFF1E8E3E));
        } else if (style == BadgeStyle.PROGRESS) {
            h.badge.setTextColor(0xFFFFFFFF);
            h.badge.setBackground(pillDrawable(0xFF0284C7, 0xFF0369A1));
        } else {
            h.badge.setTextColor(0xFFFFFFFF);
            h.badge.setBackground(pillDrawable(0xFF0066E5, 0xFF0A84FF));
        }
    }

    private void onAppCardClicked(final CardHolder holder) {
        final AppCatalog.Item item = holder.item;
        Context c = getContext();
        if (AppCatalog.isInstalled(c, item.pkg)) {
            Intent launch = AppCatalog.launchIntent(c, item.pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                close();
                try {
                    c.startActivity(launch);
                } catch (Exception ex) {
                    status("Could not launch " + item.name);
                }
            } else {
                status(item.name + " has no TV launch activity");
            }
            return;
        }

        if (!ApkInstaller.canInstall(c)) {
            status("Allow Unknown Apps for Halo Home, then try again");
            ApkInstaller.openUnknownSourcesSettings(c);
            return;
        }

        if (installing) {
            status("Finish the active download before starting another");
            return;
        }

        installing = true;
        installingItemKey = holder.key;
        installingCard = holder;
        applyActionBadge(holder, "Resolving…", BadgeStyle.PROGRESS);
        setFooterProgress("Resolving download link for " + item.name + "…");

        worker.execute(() -> {
            String resolved = null;
            try {
                resolved = AppCatalog.resolveApkUrl(item);
            } catch (Exception ignored) {}
            final String apkUrl = resolved;
            ui.post(() -> {
                if (released) return;
                if (TextUtils.isEmpty(apkUrl)) {
                    installing = false;
                    installingItemKey = null;
                    installingCard = null;
                    refreshCardsInstallState();
                    status("No compatible APK found for " + item.name);
                    return;
                }
                startUrlInstall(item, apkUrl);
            });
        });
    }

    private void startUrlInstall(final AppCatalog.Item item, String apkUrl) {
        installer.installFromUrl(apkUrl, new ApkInstaller.Callback() {
            @Override
            public void onStatus(String s) {
                ui.post(() -> {
                    if (released) return;
                    if (!TextUtils.isEmpty(s)) {
                        setFooterProgress(s + "  ·  " + item.name);
                        if (installingCard != null && installingCard.alive) {
                            applyActionBadge(installingCard, s, BadgeStyle.PROGRESS);
                        }
                    }
                });
            }

            @Override
            public void onProgress(int pct) {
                ui.post(() -> {
                    if (released) return;
                    String pctText = pct >= 0 ? ("Downloading " + pct + "%") : "Downloading…";
                    setFooterProgress(pctText + "  ·  " + item.name);
                    if (installingCard != null && installingCard.alive) {
                        applyActionBadge(installingCard, pct >= 0 ? (pct + "%") : "…", BadgeStyle.PROGRESS);
                    }
                });
            }

            @Override
            public void onComplete(boolean ok, String message) {
                ui.post(() -> {
                    if (released) return;
                    installing = false;
                    installingItemKey = null;
                    installingCard = null;
                    String msg = !TextUtils.isEmpty(message) ? message
                            : (ok ? "Installed " + item.name : "Install failed for " + item.name);
                    status(msg);
                    if (ok && host != null) host.onAppsChanged();
                    if (isOpen()) refreshCardsInstallState();
                });
            }
        });
    }

    private void loadIconAsync(final String url, final ImageView iconView, final ImageView placeholder) {
        if (TextUtils.isEmpty(url)) {
            iconView.setTag(null);
            iconView.setVisibility(GONE);
            placeholder.setVisibility(VISIBLE);
            return;
        }
        iconView.setTag(url);
        Bitmap cached = iconCache.get(url);
        if (cached != null && !cached.isRecycled()) {
            iconView.setImageBitmap(cached);
            iconView.setVisibility(VISIBLE);
            placeholder.setVisibility(GONE);
            return;
        }
        iconView.setImageDrawable(null);
        iconView.setVisibility(GONE);
        placeholder.setVisibility(VISIBLE);

        try {
            iconWorker.execute(() -> {
                if (released) return;
                Bitmap cachedNow = iconCache.get(url);
                Bitmap bmp = (cachedNow != null && !cachedNow.isRecycled()) ? cachedNow : null;
                if (bmp == null) {
                    try {
                        bmp = AppCatalog.fetchIcon(url);
                    } catch (Exception ignored) {}
                    if (bmp != null && !bmp.isRecycled()) {
                        if (released) {
                            bmp.recycle();
                            return;
                        }
                        iconCache.put(url, bmp);
                    }
                }
                final Bitmap finalBmp = bmp;
                ui.post(() -> {
                    if (released || finalBmp == null || finalBmp.isRecycled()) return;
                    if (url.equals(iconView.getTag())) {
                        iconView.setImageBitmap(finalBmp);
                        iconView.setVisibility(VISIBLE);
                        placeholder.setVisibility(GONE);
                    }
                });
            });
        } catch (Exception ignored) {
        }
    }

    // ---- From Phone / Mac (LAN QR drop) tab ------------------------------------------------

    private void buildDropPane() {
        Context c = getContext();

        // Main QR + instructions glass card
        LinearLayout topCard = card();
        LinearLayout split = new LinearLayout(c);
        split.setOrientation(LinearLayout.HORIZONTAL);
        split.setGravity(Gravity.CENTER_VERTICAL);

        // Crisp white rounded card holding the QR code
        FrameLayout qrFrame = new FrameLayout(c);
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(0xFFFFFFFF);
        qrBg.setCornerRadius(Ui.dp(16));
        qrFrame.setBackground(qrBg);
        qrFrame.setPadding(Ui.dp(10), Ui.dp(10), Ui.dp(10), Ui.dp(10));

        dropQrView = new ImageView(c);
        dropQrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(dropQrView, new FrameLayout.LayoutParams(Ui.dp(170), Ui.dp(170)));

        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(-2, -2);
        qrLp.rightMargin = Ui.dp(18);
        split.addView(qrFrame, qrLp);

        LinearLayout info = new LinearLayout(c);
        info.setOrientation(LinearLayout.VERTICAL);

        TextView step1 = text(13, 600, 0xFFFFFFFF);
        step1.setText("Connect your phone or Mac to the same Wi-Fi");
        info.addView(step1);

        dropUrlView = text(18, 700, 0xFF5AC8FA);
        dropUrlView.setText("Starting wireless receiver…");
        dropUrlView.setShadowLayer(Ui.dp(10), 0, 0, 0x665AC8FA);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(-1, -2);
        urlLp.topMargin = Ui.dp(8);
        urlLp.bottomMargin = Ui.dp(8);
        info.addView(dropUrlView, urlLp);

        TextView step2 = text(11.5f, 500, 0xCCFFFFFF);
        step2.setText("Drop any .apk to install it on the TV, or upload a high-res app icon.");
        info.addView(step2);

        split.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
        topCard.addView(split, new LinearLayout.LayoutParams(-1, -2));
        paneCards.addView(topCard);

        // Action row (keeps right-pane focusable for D-pad navigation & permissions check)
        if (!ApkInstaller.canInstall(c)) {
            paneCards.addView(dropActionRow(
                    "Allow Unknown Apps",
                    "Required before installing .apk files dropped from your phone or Mac",
                    "Open settings",
                    () -> ApkInstaller.openUnknownSourcesSettings(getContext())));
        }
        paneCards.addView(dropActionRow(
                "Restart wireless receiver",
                "Rebind the local upload server and refresh the QR code",
                "Refresh",
                this::startDropServer));

        // Live activity log card
        sectionHeaderInto(paneCards, "Activity log");
        LinearLayout logCard = card();
        dropLogView = text(11, 500, 0xCCFFFFFF);
        dropLogView.setLineSpacing(Ui.dp(3), 1f);
        logCard.addView(dropLogView, new LinearLayout.LayoutParams(-1, -2));
        paneCards.addView(logCard);

        if (dropLogs.isEmpty()) {
            dropLogs.add("Waiting for connection…");
        }
        renderDropLogs();
        startDropServer();
    }

    private View dropActionRow(String title, String subtitle, String value, Runnable onClick) {
        LinearLayout card = card();
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(storeTileDrawable(13));
        row.setOnClickListener(v -> onClick.run());

        TextView t = text(12, 600, 0xFFFFFFFF);
        t.setDuplicateParentStateEnabled(true);
        t.setTextColor(INK_PRIMARY);
        t.setText(title);
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView v = text(11, 600, 0xB3FFFFFF);
        v.setDuplicateParentStateEnabled(true);
        v.setTextColor(INK_SECONDARY);
        v.setText(value);
        row.addView(v, new LinearLayout.LayoutParams(-2, -2));

        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        TextView s = text(10, 500, 0x99FFFFFF);
        s.setText(subtitle);
        s.setPadding(Ui.dp(2), Ui.dp(5), Ui.dp(2), 0);
        card.addView(s);
        return card;
    }

    private void startDropServer() {
        stopServer();
        final LanDropServer srv = new LanDropServer(getContext(), repo, null, dropListener);
        dropServer = srv;
        if (dropUrlView != null) dropUrlView.setText("Starting wireless receiver…");

        worker.execute(() -> {
            String url = null;
            try {
                url = srv.start();
            } catch (Exception ex) {
                url = null;
            }
            final String finalUrl = url;
            Bitmap qr = null;
            if (!TextUtils.isEmpty(finalUrl)) {
                try {
                    qr = QrCode.encode(finalUrl, Ui.dp(170));
                } catch (Exception ignored) {}
            }
            final Bitmap finalQr = qr;
            ui.post(() -> {
                if (released || dropServer != srv || activeTab != TAB_DROP || !isOpen()) {
                    try { srv.stop(); } catch (Exception ignored) {}
                    if (finalQr != null && !finalQr.isRecycled()) finalQr.recycle();
                    return;
                }
                if (TextUtils.isEmpty(finalUrl)) {
                    if (dropUrlView != null) dropUrlView.setText("No Wi-Fi / LAN IP found");
                    appendDropLog("Could not start local upload server — check TV network connection");
                    return;
                }
                if (dropUrlView != null) dropUrlView.setText(finalUrl);
                if (dropQrView != null && finalQr != null) {
                    dropQrBitmap = finalQr;
                    dropQrView.setImageBitmap(finalQr);
                }
                appendDropLog("Listening at " + finalUrl);
            });
        });
    }

    private final LanDropServer.Listener dropListener = new LanDropServer.Listener() {
        @Override
        public void onApkReceived(final File apkFile, final String fileName) {
            ui.post(() -> {
                if (released) return;
                String name = !TextUtils.isEmpty(fileName) ? fileName : apkFile.getName();
                appendDropLog("Received APK: " + name);
                if (!ApkInstaller.canInstall(getContext())) {
                    appendDropLog("Permission required: Allow Unknown Apps for Halo Home");
                    status("Allow Unknown Apps for Halo Home, then re-drop APK");
                    ApkInstaller.openUnknownSourcesSettings(getContext());
                    return;
                }
                appendDropLog("Installing " + name + "…");
                setFooterProgress("Installing " + name + "…");
                installer.installFromFile(apkFile, true, new ApkInstaller.Callback() {
                    @Override
                    public void onStatus(String s) {
                        ui.post(() -> {
                            if (released || TextUtils.isEmpty(s)) return;
                            appendDropLog(s);
                            setFooterProgress(s + "  ·  " + name);
                        });
                    }

                    @Override
                    public void onProgress(int pct) {
                        ui.post(() -> {
                            if (released) return;
                            setFooterProgress("Installing " + name + (pct >= 0 ? " (" + pct + "%)" : "…"));
                        });
                    }

                    @Override
                    public void onComplete(boolean ok, String message) {
                        ui.post(() -> {
                            if (released) return;
                            String msg = !TextUtils.isEmpty(message) ? message
                                    : (ok ? "Installed " + name : "Failed to install " + name);
                            appendDropLog((ok ? "✓ " : "✕ ") + msg);
                            status(msg);
                            if (ok && host != null) host.onAppsChanged();
                        });
                    }
                });
            });
        }

        @Override
        public void onIconReceived(final String pkg, final Bitmap bmp, final String fileName) {
            ui.post(() -> {
                if (released) return;
                String label = !TextUtils.isEmpty(fileName) ? fileName : "icon";
                appendDropLog("Received icon: " + label + " → " + pkg);
                if (bmp != null && !bmp.isRecycled()) {
                    repo.saveCustomIcon(pkg, bmp, Art.STYLE_AUTO);
                    repo.forget(pkg);
                    if (host != null) host.onAppsChanged();
                    appendDropLog("✓ Updated custom tile icon for " + pkg);
                    status("Updated icon for " + pkg);
                } else {
                    appendDropLog("✕ Could not decode icon " + label);
                }
            });
        }

        @Override
        public void onLog(final String message) {
            ui.post(() -> {
                if (released || TextUtils.isEmpty(message)) return;
                appendDropLog(message);
            });
        }
    };

    private void appendDropLog(String line) {
        if (dropLogs.size() == 1 && "Waiting for connection…".equals(dropLogs.get(0))) {
            dropLogs.clear();
        }
        dropLogs.add(line);
        while (dropLogs.size() > 8) dropLogs.remove(0);
        renderDropLogs();
    }

    private void renderDropLogs() {
        if (dropLogView == null) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < dropLogs.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append("• ").append(dropLogs.get(i));
        }
        dropLogView.setText(sb.toString());
    }

    // ---- UI builders & helpers -------------------------------------------------------------

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(16), Ui.dp(14));
        card.setBackground(solidSurfaceDrawable(16, 0xFF161B2A, 0x22FFFFFF));
        card.setElevation(Ui.dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private Drawable solidSurfaceDrawable(float radiusDp, int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(Ui.dp(radiusDp));
        g.setColor(fill);
        g.setStroke(Math.max(1, Ui.dp(0.85f)), stroke);
        return g;
    }

    private Drawable storeTileDrawable(float radiusDp) {
        float r = Ui.dp(radiusDp);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFFFFFFFF, 0xFFF2F5FC});
        on.setCornerRadius(r);
        GradientDrawable idle = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF1D2336, 0xFF171C2B});
        idle.setCornerRadius(r);
        idle.setStroke(Math.max(1, Ui.dp(0.85f)), 0x26FFFFFF);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    private Drawable heroCardDrawable() {
        float r = Ui.dp(20);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[] {0xFFFFFFFF, 0xFFEAF1FF});
        on.setCornerRadius(r);
        GradientDrawable idle = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[] {0xFF173366, 0xFF1B1F42, 0xFF151C2F});
        idle.setCornerRadius(r);
        idle.setStroke(Math.max(1, Ui.dp(1f)), 0x385AC8FA);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    private Drawable railRowDrawable(boolean active) {
        float r = Ui.dp(12);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(r);
        on.setColor(0xFFFFFFFF);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(r);
        idle.setColor(active ? 0xFF212940 : 0x00000000);
        if (active) idle.setStroke(Math.max(1, Ui.dp(0.75f)), 0x2EFFFFFF);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    private Drawable filterPillDrawable(boolean active) {
        float r = Ui.dp(999);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(r);
        on.setColor(0xFFFFFFFF);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(r);
        idle.setColor(active ? 0xFF0A84FF : 0xFF1F263B);
        if (!active) idle.setStroke(Math.max(1, Ui.dp(0.75f)), 0x26FFFFFF);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(100);
        s.setExitFadeDuration(100);
        return s;
    }

    private Drawable primaryButtonDrawable(float radiusDp) {
        float r = Ui.dp(radiusDp);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(r);
        on.setColor(0xFFFFFFFF);
        GradientDrawable idle = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF1B8EFF, 0xFF0070E0});
        idle.setCornerRadius(r);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        s.setEnterFadeDuration(100);
        s.setExitFadeDuration(100);
        return s;
    }

    private void sectionHeaderInto(LinearLayout parent, String label) {
        TextView t = new TextView(getContext());
        t.setText(label.toUpperCase());
        t.setTextColor(0xFF7D8BA8);
        t.setTextSize(10f);
        t.setTypeface(Ui.font(750));
        t.setLetterSpacing(0.09f);
        t.setPadding(Ui.dp(2), Ui.dp(8), Ui.dp(2), Ui.dp(8));
        t.setIncludeFontPadding(false);
        parent.addView(t);
    }

    private TextView text(float sp, int weight, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(sp);
        t.setTypeface(Ui.font(weight));
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private Drawable inputBackground() {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(Ui.dp(12));
        on.setColor(0xFF111624);
        on.setStroke(Math.max(1, Ui.dp(1.8f)), 0xFF0A84FF);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(Ui.dp(12));
        idle.setColor(0xFF0E1320);
        idle.setStroke(Math.max(1, Ui.dp(1f)), 0xFF2D3650);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        return s;
    }

    private Drawable pillDrawable(int focusedColor, int idleColor) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(Ui.dp(999));
        on.setColor(focusedColor);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(Ui.dp(999));
        idle.setColor(idleColor);
        s.addState(new int[] {android.R.attr.state_focused}, on);
        s.addState(new int[] {}, idle);
        return s;
    }

    private void resetFooterDefault() {
        if (statusReset != null) ui.removeCallbacks(statusReset);
        footer.setTextColor(0x99FFFFFF);
        footer.setText("OK to select   ·   Back to rail / close");
    }

    private void setFooterProgress(String msg) {
        if (statusReset != null) ui.removeCallbacks(statusReset);
        footer.setTextColor(0xFF5AC8FA);
        footer.setText(msg);
    }

    private void status(String msg) {
        if (statusReset != null) ui.removeCallbacks(statusReset);
        footer.setText(msg);
        footer.setTextColor(0xFF5AC8FA);
        statusReset = this::resetFooterDefault;
        ui.postDelayed(statusReset, 2200);
    }

    private static String itemKey(AppCatalog.Item item) {
        return (item.source != null ? item.source : "") + "|" + (item.id != null ? item.id : item.pkg);
    }

    private static String sourceLabel(String src) {
        if (AppCatalog.SRC_CURATED.equals(src)) return "Curated";
        if (AppCatalog.SRC_APTOIDE_TV.equals(src)) return "Aptoide TV";
        if (AppCatalog.SRC_APTOIDE.equals(src)) return "Aptoide";
        if (AppCatalog.SRC_FDROID.equals(src)) return "F-Droid";
        if (AppCatalog.SRC_GITHUB.equals(src)) return "GitHub";
        return !TextUtils.isEmpty(src) ? src : "Catalog";
    }

    private static String formatVersionSize(AppCatalog.Item item) {
        boolean hasVer = !TextUtils.isEmpty(item.version);
        boolean hasSize = !TextUtils.isEmpty(item.sizeLabel);
        if (hasVer && hasSize) return "v" + item.version + "  ·  " + item.sizeLabel;
        if (hasVer) return "v" + item.version;
        if (hasSize) return item.sizeLabel;
        return "";
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    // ---- Key handling & focus containment --------------------------------------------------

    @Override
    public View focusSearch(View focused, int direction) {
        View next = FocusFinder.getInstance().findNextFocus(this, focused, direction);
        if (next != null && isInside(next, this)) return next;
        return focused != null ? focused : super.focusSearch(focused, direction);
    }

    /** Returns true if the key event was consumed by the App Store overlay. */
    boolean handleKeyEvent(KeyEvent e) {
        if (!isOpen()) return false;
        int key = e.getKeyCode();
        if (e.getAction() != KeyEvent.ACTION_DOWN) {
            return key == KeyEvent.KEYCODE_BACK;
        }

        View focus = getRootView() != null ? getRootView().findFocus() : null;
        boolean focusInRail = focus != null && isInside(focus, rail);
        boolean focusInPane = focus != null && isInside(focus, paneFrame);

        if (key == KeyEvent.KEYCODE_BACK) {
            if (focusInPane) {
                hideKeyboard();
                View row = railRows.get(activeTab);
                if (row != null) row.requestFocus();
                return true;
            }
            close();
            return true;
        }

        if (focusInRail) {
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT || key == KeyEvent.KEYCODE_DPAD_CENTER) {
                View first = firstFocusableIn(paneFrame);
                if (first != null) {
                    first.requestFocus();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                return true; // clamp inside rail
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                int dir = key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
                View next = FocusFinder.getInstance().findNextFocus(rail, focus, dir);
                if (next == null || !isInside(next, rail)) return true; // clamp at top/bottom rail edge
                next.requestFocus();
                return true;
            }
            return false;
        }

        if (focusInPane) {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (focus instanceof EditText) {
                    EditText et = (EditText) focus;
                    if (et.getSelectionStart() > 0) return false;
                } else {
                    View nextLeft = FocusFinder.getInstance().findNextFocus(paneFrame, focus, View.FOCUS_LEFT);
                    if (nextLeft != null && nextLeft != focus && isInside(nextLeft, paneFrame)) {
                        nextLeft.requestFocus();
                        return true;
                    }
                }
                hideKeyboard();
                View row = railRows.get(activeTab);
                if (row != null) row.requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (focus instanceof EditText) {
                    EditText et = (EditText) focus;
                    if (et.getSelectionEnd() < et.length()) return false;
                }
                View nextRight = FocusFinder.getInstance().findNextFocus(paneFrame, focus, View.FOCUS_RIGHT);
                if (nextRight != null && isInside(nextRight, paneFrame)) nextRight.requestFocus();
                return true; // clamp even if null
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                int dir = key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
                View next = FocusFinder.getInstance().findNextFocus(paneFrame, focus, dir);
                if (next != null && isInside(next, paneFrame)) next.requestFocus();
                return true; // never escape overlay
            }
        }
        return false;
    }

    private View firstFocusableIn(View root) {
        if (root == null || root.getVisibility() != VISIBLE) return null;
        if (root.isFocusable()) return root;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = firstFocusableIn(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean isInside(View v, View parent) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) {
            if (p == parent) return true;
        }
        return false;
    }
}
