package com.halo.tvhome;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-app tvOS Liquid Glass icon customizer: searches Apple App Store / tvOS high-res artwork,
 * offers live 5:3 macOS styling previews, and supports inline Phone / Mac LAN image drops.
 */
final class IconPicker extends FrameLayout {
    interface Host {
        void onIconPickerClosed();
        void onIconChanged(String pkg);
    }

    private static final int PANEL_W_DP = 780;
    private static final int PANEL_H_DP = 470;
    private static final int PANEL_RADIUS_DP = 24;
    private static final int MAX_DIM_PX = 512;

    private static final ColorStateList INK_PRIMARY = ink(0xFF111318, 0xFFFFFFFF);
    private static final ColorStateList INK_SECONDARY = ink(0xCC111318, 0xB3FFFFFF);
    private static final ColorStateList INK_DANGER = ink(0xFFD70015, 0xFFFF6B5E);

    private static ColorStateList ink(int focused, int idle) {
        return new ColorStateList(
                new int[][] {{android.R.attr.state_focused}, {}},
                new int[] {focused, idle});
    }

    private static final class Candidate {
        final IconFetcher.Result result;
        final LinearLayout card;
        final ImageView thumb;
        Bitmap bmp;

        Candidate(IconFetcher.Result result, LinearLayout card, ImageView thumb) {
            this.result = result;
            this.card = card;
            this.thumb = thumb;
        }
    }

    private final Host host;
    private final AppRepo repo;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);
    private final AtomicInteger searchGen = new AtomicInteger();
    private final AtomicInteger dropGen = new AtomicInteger();
    private final Object serverLock = new Object();

    private final FrameLayout backdrop;
    private final LinearLayout panel;
    private final TextView titleView;
    private final TextView backHintView;
    private final TextView statusView;

    // Main picker view
    private final LinearLayout pickerContent;
    private final ImageView previewImg;
    private final List<TextView> stylePills = new ArrayList<>();
    private final TextView applyBtn;
    private final TextView dropBtn;
    private final TextView resetBtn;
    private final EditText searchInput;
    private final TextView searchBtn;
    private final LinearLayout resultsGrid;

    // Phone / Mac drop subview
    private final LinearLayout dropContent;
    private final ImageView qrImg;
    private final TextView dropTitle;
    private final TextView dropSub;
    private final TextView dropUrlView;
    private final TextView dropStatusView;
    private final TextView dropBackBtn;

    private final List<Candidate> candidates = new ArrayList<>();
    private AppEntry currentApp;
    private Bitmap lastBehind;
    private Bitmap selectedBmp;
    private Bitmap previewBmp;
    private Bitmap qrBmp;
    private String selectedUrl;
    private int style = Art.STYLE_AUTO;
    private boolean dropMode = false;
    private boolean busySaving = false;
    private boolean darkText;
    private LanDropServer dropServer;

    IconPicker(Context c, Host host, AppRepo repo) {
        super(c);
        this.host = host;
        this.repo = repo;
        setClickable(true);
        setClipChildren(false);

        backdrop = new FrameLayout(c);
        backdrop.setBackgroundColor(0xEB0A0C14);
        addView(backdrop, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(Ui.dp(22), Ui.dp(16), Ui.dp(22), Ui.dp(12));
        panel.setElevation(Ui.dp(24));
        panel.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(PANEL_RADIUS_DP));
            }
        });
        panel.setClipToOutline(true);
        backdrop.addView(panel, new LayoutParams(Ui.dp(PANEL_W_DP), Ui.dp(PANEL_H_DP), Gravity.CENTER));

        // Header
        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        titleView = text(17f, 700, 0xFFFFFFFF);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        backHintView = text(11f, 550, 0x99FFFFFF);
        backHintView.setText("Back to close");
        backHintView.setPadding(Ui.dp(12), 0, 0, 0);
        header.addView(backHintView, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(-1, -2);
        headerLp.bottomMargin = Ui.dp(10);
        panel.addView(header, headerLp);

        // Content switcher container
        FrameLayout body = new FrameLayout(c);
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        // --- Picker content ---
        pickerContent = new LinearLayout(c);
        pickerContent.setOrientation(LinearLayout.VERTICAL);
        body.addView(pickerContent, new FrameLayout.LayoutParams(-1, -1));

        // Top Preview & Controls Row
        LinearLayout topRow = new LinearLayout(c);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(-1, -2);
        topLp.bottomMargin = Ui.dp(10);
        pickerContent.addView(topRow, topLp);

        FrameLayout previewFrame = new FrameLayout(c);
        previewFrame.setBackground(Glass.flat(GridPanel.TILE_RADIUS, 0x1AFFFFFF));
        previewImg = new ImageView(c);
        previewImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewFrame.addView(previewImg, new FrameLayout.LayoutParams(-1, -1));
        topRow.addView(previewFrame, new LinearLayout.LayoutParams(Ui.dp(170), Ui.dp(102)));

        LinearLayout controlsCol = new LinearLayout(c);
        controlsCol.setOrientation(LinearLayout.VERTICAL);
        controlsCol.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLp.leftMargin = Ui.dp(18);
        topRow.addView(controlsCol, colLp);

        // Style pills row
        LinearLayout styleRow = new LinearLayout(c);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        styleRow.setGravity(Gravity.CENTER_VERTICAL);
        controlsCol.addView(styleRow, new LinearLayout.LayoutParams(-1, -2));

        for (int i = 0; i < Art.STYLE_LABELS.length; i++) {
            final int sIdx = i;
            TextView pill = pillButton(Art.STYLE_LABELS[i], INK_PRIMARY);
            pill.setOnClickListener(v -> {
                style = sIdx;
                updateStylePills();
                refreshPreview();
                status("Style: " + Art.STYLE_LABELS[sIdx]);
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) pLp.leftMargin = Ui.dp(8);
            styleRow.addView(pill, pLp);
            stylePills.add(pill);
        }

        // Action buttons row
        LinearLayout actionRow = new LinearLayout(c);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actRowLp = new LinearLayout.LayoutParams(-1, -2);
        actRowLp.topMargin = Ui.dp(10);
        controlsCol.addView(actionRow, actRowLp);

        applyBtn = pillButton("Apply Icon", INK_PRIMARY);
        applyBtn.setOnClickListener(v -> applySelectedIcon());
        actionRow.addView(applyBtn, new LinearLayout.LayoutParams(-2, -2));

        dropBtn = pillButton("Phone / Mac Drop", INK_PRIMARY);
        dropBtn.setOnClickListener(v -> showDropView());
        LinearLayout.LayoutParams dropBtnLp = new LinearLayout.LayoutParams(-2, -2);
        dropBtnLp.leftMargin = Ui.dp(8);
        actionRow.addView(dropBtn, dropBtnLp);

        resetBtn = pillButton("Reset Default", INK_DANGER);
        resetBtn.setOnClickListener(v -> resetToDefault());
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, -2);
        resetLp.leftMargin = Ui.dp(8);
        actionRow.addView(resetBtn, resetLp);

        // Search Row
        LinearLayout searchRow = new LinearLayout(c);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
        srLp.bottomMargin = Ui.dp(8);
        pickerContent.addView(searchRow, srLp);

        searchInput = new EditText(c);
        searchInput.setHint("Search Apple App Store…");
        searchInput.setHintTextColor(0x80FFFFFF);
        searchInput.setTextColor(0xFFFFFFFF);
        searchInput.setTextSize(13f);
        searchInput.setSingleLine(true);
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setTypeface(Ui.font(520));
        searchInput.setBackground(inputBg());
        searchInput.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8));
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                startSearch(searchInput.getText().toString());
                return true;
            }
            return false;
        });
        searchRow.addView(searchInput, new LinearLayout.LayoutParams(0, -2, 1f));

        searchBtn = pillButton("Search", INK_PRIMARY);
        searchBtn.setOnClickListener(v -> startSearch(searchInput.getText().toString()));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-2, -2);
        sbLp.leftMargin = Ui.dp(8);
        searchRow.addView(searchBtn, sbLp);

        // Results Grid inside ScrollView
        ScrollView scroller = new ScrollView(c);
        scroller.setClipToPadding(true);
        scroller.setClipChildren(true);
        scroller.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        scroller.setClipToOutline(true);
        scroller.setFillViewport(true);
        scroller.setVerticalScrollBarEnabled(false);
        pickerContent.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1f));

        resultsGrid = new LinearLayout(c);
        resultsGrid.setOrientation(LinearLayout.VERTICAL);
        scroller.addView(resultsGrid, new ScrollView.LayoutParams(-1, -2));

        // --- Phone / Mac Drop Subview ---
        dropContent = new LinearLayout(c);
        dropContent.setOrientation(LinearLayout.HORIZONTAL);
        dropContent.setGravity(Gravity.CENTER_VERTICAL);
        dropContent.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8));
        dropContent.setVisibility(GONE);
        body.addView(dropContent, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout qrWrap = new FrameLayout(c);
        GradientDrawable qrCard = new GradientDrawable();
        qrCard.setColor(0xFFFFFFFF);
        qrCard.setCornerRadius(Ui.dp(18));
        qrWrap.setBackground(qrCard);
        qrWrap.setPadding(Ui.dp(12), Ui.dp(12), Ui.dp(12), Ui.dp(12));
        qrImg = new ImageView(c);
        qrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrWrap.addView(qrImg, new FrameLayout.LayoutParams(Ui.dp(200), Ui.dp(200)));
        dropContent.addView(qrWrap, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout dropInfo = new LinearLayout(c);
        dropInfo.setOrientation(LinearLayout.VERTICAL);
        dropInfo.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams diLp = new LinearLayout.LayoutParams(0, -2, 1f);
        diLp.leftMargin = Ui.dp(24);
        dropContent.addView(dropInfo, diLp);

        dropTitle = text(16f, 700, 0xFFFFFFFF);
        dropTitle.setText("Upload Icon from Phone or Mac");
        dropInfo.addView(dropTitle);

        dropSub = text(11.5f, 500, 0xB3FFFFFF);
        dropSub.setText("Scan the QR code or open this address in any browser on the same Wi-Fi network. Uploaded images update and save automatically.");
        LinearLayout.LayoutParams dsLp = new LinearLayout.LayoutParams(-1, -2);
        dsLp.topMargin = Ui.dp(6);
        dropInfo.addView(dropSub, dsLp);

        dropUrlView = text(14f, 680, 0xFF5AC8FA);
        dropUrlView.setSingleLine(true);
        dropUrlView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams duLp = new LinearLayout.LayoutParams(-1, -2);
        duLp.topMargin = Ui.dp(14);
        dropInfo.addView(dropUrlView, duLp);

        dropStatusView = text(11f, 540, 0x99FFFFFF);
        LinearLayout.LayoutParams dstLp = new LinearLayout.LayoutParams(-1, -2);
        dstLp.topMargin = Ui.dp(8);
        dropInfo.addView(dropStatusView, dstLp);

        dropBackBtn = pillButton("Back to Apple Search", INK_PRIMARY);
        dropBackBtn.setOnClickListener(v -> hideDropView());
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(-2, -2);
        dbLp.topMargin = Ui.dp(16);
        dropInfo.addView(dropBackBtn, dbLp);

        // Footer status
        statusView = text(11f, 550, 0x99FFFFFF);
        statusView.setGravity(Gravity.CENTER_VERTICAL);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(-1, -2);
        footLp.topMargin = Ui.dp(6);
        panel.addView(statusView, footLp);

        setVisibility(GONE);
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    void focusDefault() {
        if (dropMode && dropBackBtn != null) dropBackBtn.requestFocus();
        else if (applyBtn != null) applyBtn.requestFocus();
    }

    void open(AppEntry app, Bitmap behind) {
        if (app == null) return;
        stopServer();
        releaseOverlayBitmaps();

        this.currentApp = app;
        this.lastBehind = behind;
        this.style = repo.iconStyle(app.pkg);
        if (this.style < Art.STYLE_AUTO || this.style > Art.STYLE_DARK_GLASS) {
            this.style = Art.STYLE_AUTO;
        }
        this.busySaving = false;
        this.dropMode = false;
        this.selectedUrl = null;

        applyBackdropGlass();
        updateAdaptiveContrast(behind);
        titleView.setText("Customize Icon \u00b7 " + app.label);
        backHintView.setText("Back to close");
        pickerContent.setVisibility(VISIBLE);
        dropContent.setVisibility(GONE);

        resetBtn.setVisibility(repo.hasCustomIcon(app.pkg) ? VISIBLE : GONE);
        updateStylePills();
        refreshPreview();

        String initialQuery = IconFetcher.normalizeQuery(app.pkg, app.label);
        searchInput.setText(initialQuery);
        searchInput.setSelection(initialQuery.length());

        setVisibility(VISIBLE);
        setAlpha(0f);
        animate().alpha(1f).setDuration(220).setInterpolator(AppTile.EASE).start();

        startSearch(initialQuery);
        post(() -> {
            if (!stylePills.isEmpty()) stylePills.get(style).requestFocus();
        });
    }

    void close() {
        if (!isOpen()) return;
        searchGen.incrementAndGet();
        stopServer();
        setVisibility(GONE);

        releaseBackdropGlass();
        releaseOverlayBitmaps();

        currentApp = null;
        busySaving = false;
        dropMode = false;
        if (host != null) host.onIconPickerClosed();
    }

    void stopServer() {
        dropGen.incrementAndGet();
        final LanDropServer s;
        synchronized (serverLock) {
            s = dropServer;
            dropServer = null;
        }
        if (s != null) {
            try {
                s.stop();
            } catch (Throwable ignored) {}
        }
    }

    boolean handleKeyEvent(KeyEvent e) {
        if (!isOpen()) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (dropMode) {
                hideDropView();
            } else {
                close();
            }
            return true;
        }
        return false;
    }

    // ---- Search & candidates ---------------------------------------------------------------

    private void startSearch(String rawQuery) {
        final int gen = searchGen.incrementAndGet();
        clearCandidates();
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            status("Enter an app name to search Apple artwork");
            return;
        }
        status("Searching Apple artwork\u2026");
        ioExec.execute(() -> {
            List<IconFetcher.Result> results = IconFetcher.search(query);
            ui.post(() -> {
                if (!isOpen() || searchGen.get() != gen) return;
                populateResults(results, gen);
            });
        });
    }

    private void populateResults(List<IconFetcher.Result> results, int gen) {
        clearCandidates();
        if (results.isEmpty()) {
            status("No Apple artwork found \u2014 edit query or use Phone / Mac Drop");
            return;
        }
        status("Select an icon or change style");

        Context c = getContext();
        final int cols = 4;
        LinearLayout row = null;
        for (int i = 0; i < results.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rLp.topMargin = Ui.dp(6);
                resultsGrid.addView(row, rLp);
            }
            final IconFetcher.Result res = results.get(i);
            final Candidate cand = buildCandidateCard(res);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i % cols > 0) cLp.leftMargin = Ui.dp(8);
            row.addView(cand.card, cLp);
            candidates.add(cand);
        }

        // Pad incomplete final row so column widths stay aligned
        int rem = results.size() % cols;
        if (rem != 0 && row != null) {
            for (int j = rem; j < cols; j++) {
                View spacer = new View(c);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, 1, 1f);
                sLp.leftMargin = Ui.dp(8);
                row.addView(spacer, sLp);
            }
        }

        // Download thumbnails concurrently on thumbPool
        for (int i = 0; i < candidates.size(); i++) {
            final int idx = i;
            final Candidate cand = candidates.get(i);
            thumbPool.execute(() -> {
                Bitmap bmp = IconFetcher.download(cand.result.artUrl);
                if (bmp == null) return;
                ui.post(() -> {
                    if (!isOpen() || searchGen.get() != gen) {
                        if (!bmp.isRecycled()) bmp.recycle();
                        return;
                    }
                    cand.bmp = bmp;
                    cand.thumb.setImageBitmap(bmp);
                    if (cand.card.hasFocus() || (idx == 0 && selectedBmp == null)) {
                        selectCandidate(cand);
                    }
                });
            });
        }
    }

    private Candidate buildCandidateCard(IconFetcher.Result res) {
        Context c = getContext();
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Ui.dp(8), Ui.dp(7), Ui.dp(8), Ui.dp(7));
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackground(Glass.settingsCard(14));

        final int thumbSize = Ui.dp(74);
        final int thumbRadius = Ui.dp(15);
        ImageView thumb = new ImageView(c);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(0x22FFFFFF);
        thumb.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), thumbRadius);
            }
        });
        thumb.setClipToOutline(true);
        card.addView(thumb, new LinearLayout.LayoutParams(thumbSize, thumbSize));

        TextView label = text(10.5f, 600, 0xFFFFFFFF);
        label.setDuplicateParentStateEnabled(true);
        label.setTextColor(INK_PRIMARY);
        label.setText(res.name.isEmpty() ? res.developer : res.name);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-1, -2);
        lLp.topMargin = Ui.dp(5);
        card.addView(label, lLp);

        final Candidate cand = new Candidate(res, card, thumb);
        card.setOnFocusChangeListener((v, focused) -> {
            if (focused && cand.bmp != null && !cand.bmp.isRecycled()) {
                selectCandidate(cand);
            }
        });
        card.setOnClickListener(v -> {
            if (cand.bmp != null && !cand.bmp.isRecycled()) {
                selectCandidate(cand);
                status("Selected \"" + label.getText() + "\" \u2014 click Apply Icon to save");
            } else {
                status("Still loading icon\u2026");
            }
        });
        return cand;
    }

    private void selectCandidate(Candidate cand) {
        if (cand == null || cand.bmp == null || cand.bmp.isRecycled()) return;
        if (cand.result.artUrl.equals(selectedUrl) && selectedBmp != null && !selectedBmp.isRecycled()) {
            return;
        }
        Bitmap copy = cand.bmp.copy(Bitmap.Config.ARGB_8888, false);
        if (copy == null) return;
        setSelectedBitmap(copy, cand.result.artUrl);
    }

    private void setSelectedBitmap(Bitmap ownedBmp, String urlKey) {
        Bitmap old = selectedBmp;
        selectedBmp = ownedBmp;
        selectedUrl = urlKey;
        refreshPreview();
        if (old != null && old != ownedBmp && !old.isRecycled()) {
            old.recycle();
        }
    }

    private void clearCandidates() {
        for (Candidate cand : candidates) {
            cand.thumb.setImageDrawable(null);
            if (cand.bmp != null && !cand.bmp.isRecycled()) {
                cand.bmp.recycle();
            }
            cand.bmp = null;
        }
        candidates.clear();
        resultsGrid.removeAllViews();
    }

    // ---- Preview & Save / Reset ------------------------------------------------------------

    private void refreshPreview() {
        Bitmap oldPreview = previewBmp;
        if (selectedBmp != null && !selectedBmp.isRecycled()) {
            float radius = Ui.dp(GridPanel.TILE_RADIUS) * repo.artW / (float) Ui.dp(GridPanel.TILE_W);
            Bitmap sculpted = Art.fromCustom(selectedBmp, repo.artW, repo.artH, style);
            Bitmap rounded = sculpted != null ? Art.round(sculpted, radius) : null;
            previewBmp = rounded;
            previewImg.setImageBitmap(previewBmp);
        } else {
            previewBmp = null;
            previewImg.setImageBitmap(currentApp != null ? currentApp.art : null);
        }
        if (oldPreview != null && oldPreview != previewBmp && !oldPreview.isRecycled()) {
            oldPreview.recycle();
        }
    }

    private void applySelectedIcon() {
        if (busySaving || currentApp == null) return;
        if (selectedBmp == null || selectedBmp.isRecycled()) {
            status("Select an icon or use Phone / Mac Drop first");
            return;
        }
        final Bitmap saveCopy = selectedBmp.copy(Bitmap.Config.ARGB_8888, false);
        if (saveCopy == null) {
            status("Could not prepare icon bitmap");
            return;
        }
        busySaving = true;
        final String targetPkg = currentApp.pkg;
        final int saveStyle = style;
        status("Applying custom icon\u2026");

        ioExec.execute(() -> {
            try {
                repo.saveCustomIcon(targetPkg, saveCopy, saveStyle);
            } finally {
                if (!saveCopy.isRecycled()) saveCopy.recycle();
            }
            ui.post(() -> {
                busySaving = false;
                if (host != null) host.onIconChanged(targetPkg);
                if (isOpen()) close();
            });
        });
    }

    private void resetToDefault() {
        if (busySaving || currentApp == null) return;
        busySaving = true;
        final String targetPkg = currentApp.pkg;
        status("Restoring default icon\u2026");

        ioExec.execute(() -> {
            repo.clearCustomIcon(targetPkg);
            ui.post(() -> {
                busySaving = false;
                if (host != null) host.onIconChanged(targetPkg);
                if (isOpen()) close();
            });
        });
    }

    // ---- Phone / Mac Drop ------------------------------------------------------------------

    private void showDropView() {
        if (currentApp == null) return;
        stopServer();
        dropMode = true;
        pickerContent.setVisibility(GONE);
        dropContent.setVisibility(VISIBLE);
        backHintView.setText("Back to return");
        dropUrlView.setText("Starting local drop server\u2026");
        dropStatusView.setText("Waiting for upload\u2026");
        status("Phone / Mac Drop active");
        clearQrBitmap();

        final int dGen = dropGen.incrementAndGet();
        final String targetPkg = currentApp.pkg;
        final String appLabel = currentApp.label;
        final Context ctx = getContext().getApplicationContext();

        ioExec.execute(() -> {
            LanDropServer server = new LanDropServer(ctx, repo, targetPkg, new LanDropServer.Listener() {
                @Override
                public void onApkReceived(File apkFile, String fileName) {
                    // Not used in fixed-icon mode
                }

                @Override
                public void onIconReceived(String pkg, Bitmap bmp, String fileName) {
                    if (bmp == null || bmp.isRecycled()) return;
                    final Bitmap bounded = scaleDownBounded(bmp);
                    if (bounded == null) return;
                    ui.post(() -> {
                        if (!isOpen() || currentApp == null || !targetPkg.equals(currentApp.pkg)) {
                            if (!bounded.isRecycled()) bounded.recycle();
                            return;
                        }
                        setSelectedBitmap(bounded, null);
                        String label = fileName != null && !fileName.isEmpty() ? fileName : "uploaded image";
                        dropStatusView.setText("Received " + label + " \u2014 saving\u2026");
                        status("Received " + label + " \u2014 saving\u2026");

                        final Bitmap saveCopy = bounded.copy(Bitmap.Config.ARGB_8888, false);
                        final int saveStyle = style;
                        ioExec.execute(() -> {
                            try {
                                if (saveCopy != null) repo.saveCustomIcon(targetPkg, saveCopy, saveStyle);
                            } finally {
                                if (saveCopy != null && !saveCopy.isRecycled()) saveCopy.recycle();
                            }
                            ui.post(() -> {
                                if (host != null) host.onIconChanged(targetPkg);
                                if (isOpen()) {
                                    status("Saved custom icon for " + appLabel);
                                    if (dropMode) hideDropView();
                                }
                            });
                        });
                    });
                }

                @Override
                public void onLog(String message) {
                    if (message == null || message.isEmpty()) return;
                    ui.post(() -> {
                        if (isOpen() && dropMode) dropStatusView.setText(message);
                    });
                }
            });

            String url = null;
            try {
                url = server.start();
            } catch (Throwable ignored) {
                url = null;
            }

            if (!isOpen() || !dropMode || dropGen.get() != dGen) {
                try { server.stop(); } catch (Throwable ignored) {}
                return;
            }

            synchronized (serverLock) {
                dropServer = server;
            }

            final String finalUrl = url;
            final Bitmap qr = (finalUrl != null && !finalUrl.isEmpty())
                    ? QrCode.encode(finalUrl, Ui.dp(200))
                    : null;

            ui.post(() -> {
                if (!isOpen() || !dropMode || dropGen.get() != dGen) {
                    if (qr != null && !qr.isRecycled()) qr.recycle();
                    return;
                }
                if (finalUrl == null || finalUrl.isEmpty()) {
                    dropUrlView.setText("Unavailable \u2014 check Wi-Fi connection");
                    dropStatusView.setText("Could not bind local HTTP server");
                } else {
                    dropUrlView.setText(finalUrl);
                    dropStatusView.setText("Ready for PNG / JPG / WebP upload");
                    setQrBitmap(qr);
                }
            });
        });

        post(() -> dropBackBtn.requestFocus());
    }

    private void hideDropView() {
        stopServer();
        dropMode = false;
        clearQrBitmap();
        dropContent.setVisibility(GONE);
        pickerContent.setVisibility(VISIBLE);
        backHintView.setText("Back to close");
        post(() -> dropBtn.requestFocus());
    }

    private void setQrBitmap(Bitmap bmp) {
        Bitmap old = qrBmp;
        qrBmp = bmp;
        qrImg.setImageBitmap(qrBmp);
        if (old != null && old != qrBmp && !old.isRecycled()) {
            old.recycle();
        }
    }

    private void clearQrBitmap() {
        qrImg.setImageDrawable(null);
        if (qrBmp != null && !qrBmp.isRecycled()) {
            qrBmp.recycle();
        }
        qrBmp = null;
    }

    private static Bitmap scaleDownBounded(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (w <= MAX_DIM_PX && h <= MAX_DIM_PX) {
            return src.copy(Bitmap.Config.ARGB_8888, false);
        }
        float scale = Math.min(MAX_DIM_PX / (float) w, MAX_DIM_PX / (float) h);
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(src, nw, nh, true);
        if (scaled == src) return src.copy(Bitmap.Config.ARGB_8888, false);
        if (scaled.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap conv = scaled.copy(Bitmap.Config.ARGB_8888, false);
            scaled.recycle();
            return conv;
        }
        return scaled;
    }

    // ---- Glass & UI helpers ----------------------------------------------------------------

    private void applyBackdropGlass() {
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : lastBehind;
        if (snap != null) {
            backdrop.setBackground(new FrostDrawable(backdrop, snap, 0,
                    GlassConfig.settingsBackdropTop(cl), GlassConfig.settingsBackdropBottom(cl),
                    0, 0, 0, false));
            FrostDrawable panelGlass = new FrostDrawable(panel, snap, Ui.dp(PANEL_RADIUS_DP),
                    GlassConfig.panelWashTop(cl), GlassConfig.panelWashBottom(cl),
                    GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), false);
            panel.setBackground(panelGlass);
            panelGlass.bakeRefractionAsync(snap, cl, GlassConfig.dispersion());
        } else {
            backdrop.setBackgroundColor(0xEB0A0C14);
            panel.setBackground(Glass.panel(PANEL_RADIUS_DP, 0xE6181C28));
        }
    }

    /** Updates the live video frost backdrop and panel in place without taking ownership of {@code liveSnap}. */
    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!isOpen() || liveSnap == null || liveSnap.isRecycled()) return;
        if (backdrop != null && backdrop.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) backdrop.getBackground()).updateLiveSnapshot(liveSnap);
            backdrop.invalidate();
        }
        if (panel != null && panel.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) panel.getBackground()).updateLiveSnapshot(liveSnap);
            panel.invalidate();
        }
        updateAdaptiveContrast(liveSnap);
    }

    private void updateAdaptiveContrast(Bitmap snap) {
        boolean nextDark = false;
        if (!GlassConfig.lighterMode() && snap != null && !snap.isRecycled()) {
            int sw = backdrop != null && backdrop.getWidth() > 0 ? backdrop.getWidth() : getWidth();
            int sh = backdrop != null && backdrop.getHeight() > 0 ? backdrop.getHeight() : getHeight();
            if (sw <= 0 || sh <= 0) {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                sw = dm.widthPixels;
                sh = dm.heightPixels;
            }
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
        if (titleView != null) titleView.setTextColor(primary);
        if (backHintView != null) backHintView.setTextColor(secondary);
        if (statusView != null) statusView.setTextColor(secondary);
        if (dropTitle != null) dropTitle.setTextColor(primary);
        if (dropSub != null) dropSub.setTextColor(dark ? 0x99141418 : 0xB3FFFFFF);
        if (dropStatusView != null) dropStatusView.setTextColor(secondary);
    }

    private void releaseBackdropGlass() {
        Drawable bg = backdrop.getBackground();
        backdrop.setBackground(null);
        if (bg instanceof FrostDrawable) ((FrostDrawable) bg).releaseRefracted();

        Drawable pBg = panel.getBackground();
        panel.setBackground(null);
        if (pBg instanceof FrostDrawable) ((FrostDrawable) pBg).releaseRefracted();
    }

    private void releaseOverlayBitmaps() {
        previewImg.setImageDrawable(null);
        if (previewBmp != null && !previewBmp.isRecycled()) previewBmp.recycle();
        previewBmp = null;

        if (selectedBmp != null && !selectedBmp.isRecycled()) selectedBmp.recycle();
        selectedBmp = null;
        selectedUrl = null;

        clearCandidates();
        clearQrBitmap();

        final Bitmap prevBehind = lastBehind;
        lastBehind = null;
        if (prevBehind != null && !prevBehind.isRecycled()) {
            post(() -> {
                if (!prevBehind.isRecycled()) prevBehind.recycle();
            });
        }
    }

    private void updateStylePills() {
        for (int i = 0; i < stylePills.size(); i++) {
            stylePills.get(i).setBackground(stylePillBg(i == style));
        }
    }

    private static Drawable stylePillBg(boolean active) {
        float r = Ui.dp(11);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFFFFFFFF, 0xFFF2F4FA});
        focused.setCornerRadius(r);
        s.addState(new int[] {android.R.attr.state_focused}, focused);

        GradientDrawable idleFill = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                active ? new int[] {0x44FFFFFF, 0x2CFFFFFF} : new int[] {0x1AFFFFFF, 0x10FFFFFF});
        idleFill.setCornerRadius(r);
        GradientDrawable rim = new GradientDrawable();
        rim.setCornerRadius(r);
        rim.setColor(0x00000000);
        rim.setStroke(Math.max(1, Ui.dp(active ? 1.1f : 0.75f)), active ? 0xB8FFFFFF : 0x38FFFFFF);
        s.addState(new int[] {}, new LayerDrawable(new Drawable[] {idleFill, rim}));
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        return s;
    }

    private static Drawable inputBg() {
        float r = Ui.dp(10);
        StateListDrawable s = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setCornerRadius(r);
        focused.setColor(0x3DFFFFFF);
        focused.setStroke(Math.max(1, Ui.dp(1.2f)), 0xCCFFFFFF);
        s.addState(new int[] {android.R.attr.state_focused}, focused);

        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(r);
        idle.setColor(0x24FFFFFF);
        idle.setStroke(Math.max(1, Ui.dp(0.75f)), 0x42FFFFFF);
        s.addState(new int[] {}, idle);
        return s;
    }

    private TextView pillButton(String label, ColorStateList ink) {
        TextView b = text(11.5f, 620, 0xFFFFFFFF);
        b.setText(label);
        b.setTextColor(ink);
        b.setFocusable(true);
        b.setClickable(true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Glass.settingsCard(11));
        b.setPadding(Ui.dp(14), Ui.dp(7), Ui.dp(14), Ui.dp(7));
        return b;
    }

    private TextView text(float sp, int weight, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(sp);
        t.setTypeface(Ui.font(weight));
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private void status(String msg) {
        statusView.setText(msg);
    }
}
