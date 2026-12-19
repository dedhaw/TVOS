package com.halo.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Displays HDMI, AV, and passthrough TV inputs via {@link TvView} with a Liquid Glass live
 * preview switcher and an in-HDMI quick switcher overlay.
 */
public final class InputActivity extends Activity {
    static final String EXTRA_ID = "id", EXTRA_NAME = "name", EXTRA_MODE = "mode";
    static final int MODE_PREVIEW = 0, MODE_FULLSCREEN = 1;

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long NAME_MS = 2500L, SIGNAL_MS = 6000L, PREVIEW_DEBOUNCE_MS = 280L;
    private static final String FAILED = "Could not open input", NO_SIGNAL = "No signal";

    private static final int DOT_LIVE = 0xFF30D158;
    private static final int DOT_CONNECTED = 0xFF0A84FF;
    private static final int DOT_STANDBY = 0x80FFFFFF;
    private static final int DOT_STANDBY_FOCUSED = 0x66000000;

    private static final ColorStateList CARD_SUB_FG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xB3000000, 0xCCFFFFFF});

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "InputGlass");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger glassGen = new AtomicInteger();
    private final AudioManager.OnAudioFocusChangeListener focus = change -> { };

    private SharedPreferences prefs;
    private SoundFx fx;
    private List<Inputs.Entry> entries = Collections.emptyList();
    private final List<CardHolder> cards = new ArrayList<>();

    private int mode = MODE_PREVIEW;
    private boolean quickSwitcherOpen;
    private int activeIndex = -1;
    private int focusedIndex = -1;
    private String extraId;
    private String extraName;
    private String tunedId;
    private int tuneAttempts;
    private boolean videoLive;
    private String lastErrorText;
    private boolean clockRegistered;
    private volatile boolean destroyed;

    private final Rect previewRect = new Rect();
    private FrameLayout root;
    private TvView tvView;
    private InputBackdropView backdrop;

    private FrameLayout previewOverlay;
    private LinearLayout previewVeil;
    private ImageView veilIcon;
    private TextView veilTitle, veilStatus;
    private View badgeDot;
    private TextView badgeName, badgeState;

    private TextView fullStatus, fullName;
    private FrameLayout topChrome;
    private LinearLayout topRightPill;
    private TextView clockView;

    private LinearLayout dockSection;
    private TextView quickHint;
    private FrameLayout dockWrap;
    private FrostDock dockGlass;
    private HorizontalScrollView dockScroll;
    private LinearLayout dockRow;

    private Bitmap wallScreen, wallDock;
    private String loadedWallpaper;
    /** Average colour of the bar behind the cards; dark until the wallpaper frost arrives. */
    private int barColor = 0xFF000000;
    private int lastDockW, lastDockH, lastRightW, lastRightH;
    private final int[] focusLoc = new int[2];

    private final Runnable hideFullName = () -> fullName.animate().alpha(0f).setDuration(250)
            .setInterpolator(Spring.LIQUID_CLOSE)
            .withEndAction(() -> fullName.setVisibility(View.GONE)).start();
    private final Runnable noSignal = () -> onSignalState(NO_SIGNAL);
    private Runnable previewTuneTask;

    private final BroadcastReceiver clockTicks = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateClock();
        }
    };

    private final TvView.TvInputCallback watch = new TvView.TvInputCallback() {
        @Override
        public void onConnectionFailed(String inputId) {
            if (tunedId != null && tunedId.equals(inputId) && !retryTune(inputId)) {
                onSignalState(FAILED);
            }
        }

        @Override
        public void onDisconnected(String inputId) {
            if (tunedId != null && tunedId.equals(inputId)) onSignalState(FAILED);
        }

        @Override
        public void onVideoAvailable(String inputId) {
            if (tunedId != null && tunedId.equals(inputId)) onSignalState(null);
        }

        @Override
        public void onVideoUnavailable(String inputId, int reason) {
            if (tunedId == null || !tunedId.equals(inputId)) return;
            boolean pending = reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING
                    || reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING;
            if (!pending) onSignalState(NO_SIGNAL);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        prefs = getSharedPreferences("halo", MODE_PRIVATE);
        GlassConfig.init(prefs);
        fx = new SoundFx(this, prefs);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        List<Inputs.Entry> loaded = Inputs.list(this);
        if (loaded != null) entries = loaded;

        extraId = getIntent().getStringExtra(EXTRA_ID);
        CharSequence nameExtra = getIntent().getCharSequenceExtra(EXTRA_NAME);
        extraName = !TextUtils.isEmpty(nameExtra) ? nameExtra.toString() : null;

        int modeExtra = getIntent().getIntExtra(EXTRA_MODE, -1);
        if (modeExtra == MODE_PREVIEW || modeExtra == MODE_FULLSCREEN) {
            mode = modeExtra;
        } else {
            mode = extraId != null ? MODE_FULLSCREEN : MODE_PREVIEW;
        }

        if (entries.isEmpty() && extraId == null) {
            Toast.makeText(this, "No TV inputs found", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        activeIndex = pickInitialIndex();
        focusedIndex = activeIndex;

        computePreviewRect();
        buildViews();
        populateDockCards();
        applyModeLayout();
        loadBackdropAndGlass();
    }

    private int pickInitialIndex() {
        if (entries.isEmpty()) return -1;
        if (extraId != null) {
            for (int i = 0; i < entries.size(); i++) {
                if (extraId.equals(entries.get(i).id)) return i;
            }
            return -1;
        }
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).connected) return i;
        }
        return 0;
    }

    private void computePreviewRect() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int sw = dm.widthPixels;
        int sh = dm.heightPixels;
        int topLimit = Ui.dp(72); // 28 + 30 + 14
        int bottomReserve = Ui.dp(24 + 112 + 16);
        int availH = Math.max(Ui.dp(120), sh - topLimit - bottomReserve);
        int availW = Math.max(Ui.dp(200), sw - Ui.dp(80));

        int previewH = Math.min(Ui.dp(290), availH);
        int previewW = Math.round(previewH * 16f / 9f);
        if (previewW > availW) {
            previewW = availW;
            previewH = Math.round(previewW * 9f / 16f);
        }

        int previewTop = Ui.dp(74);
        if (previewTop + previewH > sh - bottomReserve) {
            previewTop = Math.max(topLimit, topLimit + (sh - bottomReserve - topLimit - previewH) / 2);
        }
        int previewLeft = (sw - previewW) / 2;
        previewRect.set(previewLeft, previewTop, previewLeft + previewW, previewTop + previewH);
    }

    private void buildViews() {
        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // Layer 0: TvView
        if (getSystemService(Context.TV_INPUT_SERVICE) != null) {
            tvView = new TvView(this);
            tvView.setCallback(watch);
            root.addView(tvView, new FrameLayout.LayoutParams(MATCH, MATCH));
        }

        // Layer 1: Liquid Glass backdrop with cutout for preview window
        backdrop = new InputBackdropView(this);
        root.addView(backdrop, new FrameLayout.LayoutParams(MATCH, MATCH));

        // Layer 2: Preview overlay (veil + bottom-left status badge + bottom-right hint)
        previewOverlay = new FrameLayout(this);
        previewOverlay.setClipChildren(false);
        previewOverlay.setClipToPadding(false);

        previewVeil = new LinearLayout(this);
        previewVeil.setOrientation(LinearLayout.VERTICAL);
        previewVeil.setGravity(Gravity.CENTER);
        previewVeil.setBackground(roundBg(0xCC10141E, Ui.dp(20)));
        previewVeil.setPadding(Ui.dp(24), Ui.dp(24), Ui.dp(24), Ui.dp(24));

        veilIcon = new ImageView(this);
        veilIcon.setImageTintList(ColorStateList.valueOf(0x99FFFFFF));
        previewVeil.addView(veilIcon, new LinearLayout.LayoutParams(Ui.dp(34), Ui.dp(34)));

        veilTitle = makeText(18f, 640, 0xFFFFFFFF);
        veilTitle.setSingleLine(true);
        veilTitle.setEllipsize(TextUtils.TruncateAt.END);
        veilTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vtlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        vtlp.topMargin = Ui.dp(12);
        previewVeil.addView(veilTitle, vtlp);

        veilStatus = makeText(12.5f, 520, 0xA6FFFFFF);
        veilStatus.setSingleLine(true);
        veilStatus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vslp = new LinearLayout.LayoutParams(WRAP, WRAP);
        vslp.topMargin = Ui.dp(6);
        previewVeil.addView(veilStatus, vslp);

        previewOverlay.addView(previewVeil, new FrameLayout.LayoutParams(MATCH, MATCH));

        LinearLayout badgePill = new LinearLayout(this);
        badgePill.setOrientation(LinearLayout.HORIZONTAL);
        badgePill.setGravity(Gravity.CENTER_VERTICAL);
        badgePill.setBackground(Glass.panel(12, 0x99141822));
        badgePill.setPadding(Ui.dp(10), Ui.dp(6), Ui.dp(11), Ui.dp(6));

        badgeDot = new View(this);
        badgeDot.setBackground(circleDot(DOT_STANDBY));
        badgePill.addView(badgeDot, new LinearLayout.LayoutParams(Ui.dp(7), Ui.dp(7)));

        badgeName = makeText(12f, 640, 0xFFFFFFFF);
        badgeName.setSingleLine(true);
        badgeName.setMaxWidth(Ui.dp(220));
        badgeName.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bnlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        bnlp.leftMargin = Ui.dp(7);
        badgePill.addView(badgeName, bnlp);

        badgeState = makeText(11.5f, 520, 0xB3FFFFFF);
        badgeState.setSingleLine(true);
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(WRAP, WRAP);
        bslp.leftMargin = Ui.dp(8);
        badgePill.addView(badgeState, bslp);

        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.START);
        badgeLp.setMargins(Ui.dp(14), 0, 0, Ui.dp(14));
        previewOverlay.addView(badgePill, badgeLp);

        TextView hintPill = makeText(11f, 560, 0xD9FFFFFF);
        hintPill.setText("OK for Fullscreen");
        hintPill.setBackground(Glass.panel(12, 0x80141822));
        hintPill.setPadding(Ui.dp(10), Ui.dp(6), Ui.dp(10), Ui.dp(6));
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.END);
        hintLp.setMargins(0, 0, Ui.dp(14), Ui.dp(14));
        previewOverlay.addView(hintPill, hintLp);

        root.addView(previewOverlay, previewLayoutParams());

        // Layer 3: Fullscreen status & auto-fading name pill
        fullStatus = makeText(22f, 560, 0xB3FFFFFF);
        fullStatus.setVisibility(View.GONE);
        root.addView(fullStatus, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        fullName = makeText(18f, 640, 0xFFF2F2F3);
        fullName.setPadding(Ui.dp(20), Ui.dp(10), Ui.dp(20), Ui.dp(10));
        fullName.setBackground(Glass.panel(18, 0xB3141822));
        fullName.setVisibility(View.GONE);
        FrameLayout.LayoutParams fnLp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
        fnLp.setMargins(Ui.dp(56), Ui.dp(40), 0, 0);
        root.addView(fullName, fnLp);

        // Layer 4: Top chrome (right clock pill)
        topChrome = new FrameLayout(this);
        topChrome.setClipChildren(false);
        topChrome.setClipToPadding(false);

        int pillH = Ui.dp(ControlBar.HEIGHT);
        float pillR = ControlBar.HEIGHT / 2f;

        topRightPill = new LinearLayout(this);
        topRightPill.setOrientation(LinearLayout.HORIZONTAL);
        topRightPill.setGravity(Gravity.CENTER);
        topRightPill.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        topRightPill.setBackground(Glass.panel(pillR, 0x55141822));

        clockView = makeText(12.5f, 640, 0xF2FFFFFF);
        topRightPill.addView(clockView, new LinearLayout.LayoutParams(WRAP, WRAP));

        FrameLayout.LayoutParams trlp = new FrameLayout.LayoutParams(WRAP, pillH, Gravity.TOP | Gravity.END);
        trlp.topMargin = Ui.dp(28);
        trlp.rightMargin = Ui.dp(28);
        topChrome.addView(topRightPill, trlp);

        topRightPill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastRightW || h != lastRightH)) {
                boolean resized = lastRightW > 0;
                lastRightW = w;
                lastRightH = h;
                if (resized || !(topRightPill.getBackground() instanceof FrostDrawable)) {
                    applyPillFrost(topRightPill, null);
                }
            }
        });

        root.addView(topChrome, new FrameLayout.LayoutParams(MATCH, WRAP));

        // Layer 5: Bottom frosted dock + quick-switcher caption
        dockSection = new LinearLayout(this);
        dockSection.setOrientation(LinearLayout.VERTICAL);
        dockSection.setGravity(Gravity.CENTER_HORIZONTAL);
        dockSection.setClipChildren(false);
        dockSection.setClipToPadding(false);

        quickHint = makeText(12f, 560, 0xF2FFFFFF);
        quickHint.setText("Switch Input  \u00B7  Press OK to switch  \u00B7  Back to close");
        quickHint.setBackground(Glass.panel(16, 0xB3141822));
        quickHint.setPadding(Ui.dp(14), Ui.dp(6), Ui.dp(14), Ui.dp(6));
        quickHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams qhlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        qhlp.bottomMargin = Ui.dp(10);
        dockSection.addView(quickHint, qhlp);

        dockWrap = new FrameLayout(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                measureChildWithMargins(dockScroll, widthMeasureSpec, 0, heightMeasureSpec, 0);
                int w = dockScroll.getMeasuredWidth();
                int h = dockScroll.getMeasuredHeight();
                dockGlass.measure(
                        MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
                setMeasuredDimension(w, h);
            }
        };
        dockWrap.setClipChildren(false);
        dockWrap.setClipToPadding(false);

        dockGlass = new FrostDock(this);
        dockGlass.radius = Ui.dp(24);
        dockGlass.setTranslationZ(-Ui.dp(6));
        dockWrap.addView(dockGlass, new FrameLayout.LayoutParams(WRAP, WRAP));

        final int maxScrollW = Math.max(Ui.dp(240),
                getResources().getDisplayMetrics().widthPixels - Ui.dp(56));
        dockScroll = new HorizontalScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int wMode = MeasureSpec.getMode(widthMeasureSpec);
                int wSize = MeasureSpec.getSize(widthMeasureSpec);
                if (wMode == MeasureSpec.UNSPECIFIED || wSize > maxScrollW) {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(maxScrollW, MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
                return 0;
            }
        };
        dockScroll.setClipChildren(false);
        dockScroll.setClipToPadding(false);
        dockScroll.setHorizontalScrollBarEnabled(false);
        dockScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        dockScroll.setPadding(Ui.dp(24), Ui.dp(19), Ui.dp(24), Ui.dp(19));
        dockScroll.setFocusable(false);
        // Keep dockScroll above FrostDock's resting elevation (10dp - 6dp = 4dp).
        dockScroll.setElevation(Ui.dp(6));

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER_VERTICAL);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        dockScroll.addView(dockRow, new FrameLayout.LayoutParams(WRAP, WRAP));
        dockWrap.addView(dockScroll, new FrameLayout.LayoutParams(WRAP, WRAP));

        dockGlass.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastDockW || h != lastDockH)) {
                lastDockW = w;
                lastDockH = h;
                scheduleGlassBake();
            }
        });

        dockSection.addView(dockWrap, new LinearLayout.LayoutParams(WRAP, WRAP));
        FrameLayout.LayoutParams dslp = new FrameLayout.LayoutParams(
                WRAP, WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dslp.bottomMargin = Ui.dp(24);
        root.addView(dockSection, dslp);

        setContentView(root);
    }

    private void populateDockCards() {
        dockRow.removeAllViews();
        cards.clear();
        int cardW = Ui.dp(122);
        int cardH = Ui.dp(72);
        int gap = Ui.dp(22);
        final float cardRadius = Ui.dp(14);

        for (int i = 0; i < entries.size(); i++) {
            final int index = i;
            final Inputs.Entry entry = entries.get(i);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
            card.setBackground(Glass.clearCard(14, barColor));
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setFocusable(true);
            card.setClickable(true);
            card.setElevation(Ui.dp(6));
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    // A shadow beneath translucent idle glass shows through as a dark inner box.
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), cardRadius);
                    o.setAlpha(v.isFocused() ? 1f : 0f);
                }
            });

            LinearLayout iconRow = new LinearLayout(this);
            iconRow.setOrientation(LinearLayout.HORIZONTAL);
            iconRow.setGravity(Gravity.CENTER);
            iconRow.setDuplicateParentStateEnabled(true);

            ImageView icon = new ImageView(this);
            icon.setImageResource(entry.type == TvInputInfo.TYPE_HDMI
                    ? R.drawable.ic_input_hdmi : R.drawable.ic_input_tv);
            icon.setImageTintList(Glass.FG);
            icon.setDuplicateParentStateEnabled(true);
            iconRow.addView(icon, new LinearLayout.LayoutParams(Ui.dp(25), Ui.dp(25)));

            View dot = new View(this);
            dot.setBackground(circleDot(DOT_STANDBY));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(Ui.dp(6), Ui.dp(6));
            dotLp.leftMargin = Ui.dp(6);
            iconRow.addView(dot, dotLp);

            card.addView(iconRow, new LinearLayout.LayoutParams(WRAP, WRAP));

            TextView label = makeText(13f, 640, 0xFFFFFFFF);
            label.setTextColor(Glass.FG);
            label.setDuplicateParentStateEnabled(true);
            label.setText(entry.label);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(MATCH, WRAP);
            llp.topMargin = Ui.dp(5);
            card.addView(label, llp);

            TextView sub = makeText(9.5f, 520, 0x99FFFFFF);
            sub.setTextColor(CARD_SUB_FG);
            sub.setDuplicateParentStateEnabled(true);
            sub.setSingleLine(true);
            sub.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WRAP, WRAP);
            slp.topMargin = Ui.dp(2);
            card.addView(sub, slp);

            CardHolder holder = new CardHolder(card, dot, sub, entry);
            cards.add(holder);

            Glass.interactive(card, 1.12f, true, (v, f) -> {
                v.invalidateOutline();
                onCardFocusChanged(index, f);
            });
            card.setOnClickListener(v -> onCardClicked(index));

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i < entries.size() - 1) clp.rightMargin = gap;
            dockRow.addView(card, clp);
        }
        refreshCardStates();
    }

    private void onCardFocusChanged(int index, boolean focused) {
        if (index < 0 || index >= cards.size()) return;
        final CardHolder holder = cards.get(index);
        updateCardVisual(index, holder);

        if (dockGlass != null) {
            if (focused) {
                if (holder.card.getWidth() > 0 && holder.card.getHeight() > 0) {
                    holder.card.getLocationOnScreen(focusLoc);
                    float fx = focusLoc[0] + holder.card.getWidth() * 0.5f * holder.card.getScaleX();
                    float fy = focusLoc[1] + holder.card.getHeight() * 0.5f * holder.card.getScaleY();
                    dockGlass.setFocusLight(fx, fy);
                } else {
                    holder.card.post(() -> {
                        if (!destroyed && holder.card.hasFocus() && dockGlass != null
                                && holder.card.getWidth() > 0 && holder.card.getHeight() > 0) {
                            holder.card.getLocationOnScreen(focusLoc);
                            float fx = focusLoc[0] + holder.card.getWidth() * 0.5f * holder.card.getScaleX();
                            float fy = focusLoc[1] + holder.card.getHeight() * 0.5f * holder.card.getScaleY();
                            dockGlass.setFocusLight(fx, fy);
                        }
                    });
                }
            } else {
                dockGlass.clearFocusLight();
            }
        }

        if (!focused) return;

        if (focusedIndex != -1 && focusedIndex != index && fx != null) {
            fx.focus();
        }
        focusedIndex = index;

        if (mode == MODE_PREVIEW) {
            Inputs.Entry entry = holder.entry;
            activeIndex = index;
            if (entry.id.equals(tunedId)) {
                cancelPreviewTune();
                refreshPreviewState(entry);
            } else {
                videoLive = false;
                lastErrorText = null;
                refreshCardStates();
                showConnectingPreview(entry);
                schedulePreviewTune(index);
            }
        }
    }

    private void onCardClicked(int index) {
        if (index < 0 || index >= entries.size()) return;
        if (index < cards.size()) {
            View card = cards.get(index).card;
            GlassSpring.WobbleController ctrl = GlassSpring.WobbleController.get(card);
            if (ctrl != null) ctrl.pulsePress();
            if (dockGlass != null && card.getWidth() > 0 && card.getHeight() > 0) {
                card.getLocationOnScreen(focusLoc);
                float cx = focusLoc[0] + card.getWidth() * 0.5f * card.getScaleX();
                float cy = focusLoc[1] + card.getHeight() * 0.5f * card.getScaleY();
                dockGlass.pulsePress(cx, cy);
            }
        }
        if (fx != null) fx.select();
        cancelPreviewTune();

        Inputs.Entry chosen = entries.get(index);
        activeIndex = index;
        focusedIndex = index;

        if (mode == MODE_PREVIEW) {
            mode = MODE_FULLSCREEN;
            quickSwitcherOpen = false;
            applyModeLayout();
            if (chosen.id.equals(tunedId)) {
                if (!videoLive && lastErrorText != null) {
                    fullStatus.setText(lastErrorText);
                    fullStatus.setVisibility(View.VISIBLE);
                } else {
                    fullStatus.setVisibility(View.GONE);
                }
                showFullName(chosen.label);
            } else {
                tuneTo(chosen.id);
                showFullName(chosen.label);
            }
        } else if (mode == MODE_FULLSCREEN) {
            if (!chosen.id.equals(tunedId)) {
                tuneTo(chosen.id);
                showFullName(chosen.label);
            }
            setQuickSwitcher(false);
        }
    }

    private void schedulePreviewTune(final int index) {
        cancelPreviewTune();
        previewTuneTask = () -> {
            if (destroyed || mode != MODE_PREVIEW || index < 0 || index >= entries.size()) return;
            Inputs.Entry entry = entries.get(index);
            tuneTo(entry.id);
        };
        ui.postDelayed(previewTuneTask, PREVIEW_DEBOUNCE_MS);
    }

    private void cancelPreviewTune() {
        if (previewTuneTask != null) {
            ui.removeCallbacks(previewTuneTask);
            previewTuneTask = null;
        }
    }

    private void applyModeLayout() {
        if (mode == MODE_PREVIEW) {
            if (tvView != null) {
                tvView.setFocusable(false);
                tvView.setLayoutParams(previewLayoutParams());
            }
            backdrop.setVisibility(View.VISIBLE);
            backdrop.setCutout(previewRect.left, previewRect.top,
                    previewRect.right, previewRect.bottom, Ui.dp(20));

            previewOverlay.setLayoutParams(previewLayoutParams());
            previewOverlay.setVisibility(View.VISIBLE);

            topChrome.setVisibility(View.VISIBLE);
            fullStatus.setVisibility(View.GONE);
            fullName.setVisibility(View.GONE);

            quickHint.setVisibility(View.GONE);
            dockSection.animate().cancel();
            dockSection.setAlpha(1f);
            dockSection.setTranslationY(0f);
            dockSection.setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            if (tvView != null) {
                tvView.setLayoutParams(new FrameLayout.LayoutParams(MATCH, MATCH));
                tvView.setFocusable(!quickSwitcherOpen);
            }
            backdrop.setVisibility(View.GONE);
            previewOverlay.setVisibility(View.GONE);
            topChrome.setVisibility(View.GONE);

            if (!quickSwitcherOpen) {
                if (dockGlass != null) dockGlass.clearFocusLight();
                dockSection.setVisibility(View.GONE);
                quickHint.setVisibility(View.GONE);
                if (tvView != null) tvView.requestFocus();
            }
        }
    }

    private FrameLayout.LayoutParams previewLayoutParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                previewRect.width(), previewRect.height());
        lp.leftMargin = previewRect.left;
        lp.topMargin = previewRect.top;
        return lp;
    }

    private void setQuickSwitcher(boolean open) {
        if (mode != MODE_FULLSCREEN || entries.isEmpty() || quickSwitcherOpen == open) return;
        quickSwitcherOpen = open;
        if (open) {
            if (fx != null) fx.focus();
            if (tvView != null) tvView.setFocusable(false);
            refreshCardStates();
            quickHint.setVisibility(View.VISIBLE);
            dockSection.animate().cancel();
            dockSection.setVisibility(View.VISIBLE);
            dockSection.setAlpha(0f);
            dockSection.setTranslationY(Ui.dp(24));
            dockSection.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(300)
                    .setInterpolator(Spring.LIQUID_OPEN)
                    .setUpdateListener(a -> dockSection.setAlpha(
                            Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                    .start();
            int idx = activeIndex >= 0 && activeIndex < cards.size() ? activeIndex : 0;
            focusedIndex = idx;
            cards.get(idx).card.requestFocus();
        } else {
            if (dockGlass != null) dockGlass.clearFocusLight();
            dockSection.animate().cancel();
            dockSection.animate()
                    .alpha(0f)
                    .translationY(Ui.dp(20))
                    .setDuration(220)
                    .setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> dockSection.setAlpha(
                            Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                    .withEndAction(() -> {
                        if (!quickSwitcherOpen && mode == MODE_FULLSCREEN) {
                            dockSection.setVisibility(View.GONE);
                            quickHint.setVisibility(View.GONE);
                        }
                    })
                    .start();
            if (tvView != null) {
                tvView.setFocusable(true);
                tvView.requestFocus();
            }
        }
    }

    @Override
    @SuppressWarnings("deprecation") // AudioFocusRequest requires API 26+; keep parity with Launcher audio focus
    protected void onStart() {
        super.onStart();
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clockTicks, tf);
        clockRegistered = true;
        updateClock();

        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            am.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }

        backdrop.refreshGlass();

        if (mode == MODE_PREVIEW && !cards.isEmpty()) {
            int idx = activeIndex >= 0 && activeIndex < cards.size() ? activeIndex : 0;
            focusedIndex = idx;
            Inputs.Entry entry = entries.get(idx);
            tuneTo(entry.id);
            cards.get(idx).card.requestFocus();
        } else {
            if (tvView != null && !quickSwitcherOpen) tvView.requestFocus();
            String targetId = activeEntry() != null ? activeEntry().id : extraId;
            String targetLabel = activeEntry() != null ? activeEntry().label
                    : (!TextUtils.isEmpty(extraName) ? extraName : (targetId != null ? targetId : ""));
            showFullName(targetLabel);
            tuneTo(targetId);
        }
    }

    /** True while this full-screen HDMI input is visible (read by the volume HUD's glass). */
    static volatile boolean showing;

    @Override
    protected void onResume() {
        super.onResume();
        showing = true;
        String currentWall = Scenery.resolveName(this,
                prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER));
        if (loadedWallpaper != null && !loadedWallpaper.equals(currentWall)) {
            loadBackdropAndGlass();
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!isFinishing() && !Guard.isPaused()) {
            Guard.preCover();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onStop() {
        showing = false;
        cancelPreviewTune();
        ui.removeCallbacks(noSignal);
        ui.removeCallbacks(hideFullName);
        if (clockRegistered) {
            unregisterReceiver(clockTicks);
            clockRegistered = false;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (tvView != null) {
            tvView.reset();
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.abandonAudioFocus(focus);
        }
        if (dockGlass != null) dockGlass.clearFocusLight();
        tunedId = null;
        videoLive = false;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        glassGen.incrementAndGet();
        ui.removeCallbacksAndMessages(null);
        previewTuneTask = null;
        worker.shutdownNow();
        if (fx != null) fx.release();

        if (backdrop != null) backdrop.setWallpaper(null);
        if (dockGlass != null) {
            dockGlass.setFrost(null);
            dockGlass.setRefracted(null);
        }
        if (topRightPill != null) {
            if (topRightPill.getBackground() instanceof FrostDrawable) {
                ((FrostDrawable) topRightPill.getBackground()).releaseRefracted();
            }
            topRightPill.setBackground(null);
        }

        recycleBitmap(wallScreen);
        recycleBitmap(wallDock);
        wallScreen = null;
        wallDock = null;

        super.onDestroy();
    }

    private void tuneTo(String id) {
        cancelPreviewTune();
        ui.removeCallbacks(noSignal);
        tunedId = id;
        tuneAttempts = 0;
        videoLive = false;
        lastErrorText = null;
        refreshCardStates();

        Inputs.Entry active = activeEntry();
        if (mode == MODE_PREVIEW && active != null) {
            showConnectingPreview(active);
        } else {
            fullStatus.setVisibility(View.GONE);
        }

        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (tvView == null || id == null) {
            onSignalState(FAILED);
            return;
        }
        startTune(id);
    }

    private void startTune(String id) {
        if (tvView == null || id == null) return;
        tuneAttempts++;
        tvView.setStreamVolume(1f);
        tvView.tune(id, TvContract.buildChannelUriForPassthroughInput(id));
        ui.postDelayed(noSignal, SIGNAL_MS);
    }

    private boolean retryTune(String id) {
        if (destroyed || isFinishing() || tvView == null || tuneAttempts >= 2) return false;
        tuneAttempts = 2;
        ui.removeCallbacks(noSignal);
        ui.postDelayed(() -> {
            if (destroyed || isFinishing() || !id.equals(tunedId) || tvView == null) return;
            startTune(id);
        }, 350L);
        return true;
    }

    private void onSignalState(String text) {
        Log.i("halo", "input " + tunedId + ": " + (text == null ? "video" : text));
        ui.removeCallbacks(noSignal);
        if (text == null) {
            videoLive = true;
            lastErrorText = null;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            fullStatus.setVisibility(View.GONE);
            fadeVeilOut();
        } else {
            videoLive = false;
            lastErrorText = text;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (mode == MODE_FULLSCREEN) {
                fullStatus.setText(text);
                fullStatus.setVisibility(View.VISIBLE);
            } else {
                fullStatus.setVisibility(View.GONE);
                Inputs.Entry active = activeEntry();
                if (active != null) {
                    String veilMsg = (NO_SIGNAL.equals(text) && active.standby) ? "Standby" : text;
                    showVeil(active, veilMsg);
                }
            }
        }
        Inputs.Entry active = activeEntry();
        if (active != null) updatePreviewBadge(active);
        refreshCardStates();
    }

    private void showConnectingPreview(Inputs.Entry entry) {
        String veilMsg = entry.standby ? "Standby" : "Connecting\u2026";
        showVeil(entry, veilMsg);
        updatePreviewBadge(entry);
    }

    private void refreshPreviewState(Inputs.Entry entry) {
        updatePreviewBadge(entry);
        if (videoLive) {
            fadeVeilOut();
        } else if (lastErrorText != null) {
            String veilMsg = (NO_SIGNAL.equals(lastErrorText) && entry.standby) ? "Standby" : lastErrorText;
            showVeil(entry, veilMsg);
        } else {
            showConnectingPreview(entry);
        }
    }

    private void showVeil(Inputs.Entry entry, String message) {
        veilIcon.setImageResource(entry.type == TvInputInfo.TYPE_HDMI
                ? R.drawable.ic_input_hdmi : R.drawable.ic_input_tv);
        veilTitle.setText(entry.label);
        veilStatus.setText(message);
        previewVeil.animate().cancel();
        if (previewVeil.getVisibility() != View.VISIBLE) {
            previewVeil.setAlpha(0f);
            previewVeil.setVisibility(View.VISIBLE);
        }
        if (previewVeil.getAlpha() < 1f) {
            previewVeil.animate().alpha(1f).setDuration(220).setInterpolator(Spring.LIQUID_OPEN)
                    .setUpdateListener(a -> previewVeil.setAlpha(
                            Math.max(0f, Math.min(1f, previewVeil.getAlpha()))))
                    .start();
        }
    }

    private void fadeVeilOut() {
        previewVeil.animate().cancel();
        if (previewVeil.getVisibility() != View.VISIBLE) return;
        previewVeil.animate()
                .alpha(0f)
                .setDuration(240)
                .setInterpolator(Spring.LIQUID_CLOSE)
                .setUpdateListener(a -> previewVeil.setAlpha(
                        Math.max(0f, Math.min(1f, previewVeil.getAlpha()))))
                .withEndAction(() -> {
                    if (videoLive) previewVeil.setVisibility(View.GONE);
                })
                .start();
    }

    private void updatePreviewBadge(Inputs.Entry entry) {
        badgeName.setText(entry.label);
        int dotColor;
        String stateText;
        if (videoLive && entry.id.equals(tunedId)) {
            dotColor = DOT_LIVE;
            stateText = "Live";
        } else if (lastErrorText != null && entry.id.equals(tunedId)) {
            dotColor = entry.connected ? DOT_CONNECTED : DOT_STANDBY;
            stateText = "No Signal";
        } else {
            dotColor = entry.connected ? DOT_CONNECTED : DOT_STANDBY;
            stateText = "Tuning\u2026";
        }
        setDotColor(badgeDot, dotColor);
        badgeState.setText(stateText);
    }

    private void refreshCardStates() {
        for (int i = 0; i < cards.size(); i++) {
            updateCardVisual(i, cards.get(i));
        }
    }

    private void updateCardVisual(int index, CardHolder holder) {
        boolean isLive = index == activeIndex && videoLive && holder.entry.id.equals(tunedId);
        int dotColor;
        String state;
        if (isLive) {
            dotColor = DOT_LIVE;
            state = "Live";
        } else if (holder.entry.connected) {
            dotColor = DOT_CONNECTED;
            state = "Connected";
        } else {
            dotColor = holder.card.hasFocus() ? DOT_STANDBY_FOCUSED : DOT_STANDBY;
            state = "Standby";
        }
        setDotColor(holder.dot, dotColor);
        holder.sub.setText(state);
    }

    private Inputs.Entry activeEntry() {
        return activeIndex >= 0 && activeIndex < entries.size() ? entries.get(activeIndex) : null;
    }

    private void showFullName(String label) {
        ui.removeCallbacks(hideFullName);
        fullName.animate().cancel();
        if (mode != MODE_FULLSCREEN || TextUtils.isEmpty(label)) {
            fullName.setVisibility(View.GONE);
            return;
        }
        fullName.setText(label);
        fullName.setAlpha(1f);
        fullName.setVisibility(View.VISIBLE);
        ui.postDelayed(hideFullName, NAME_MS);
    }

    private void updateClock() {
        int fmt = GlassConfig.clockFormat();
        CharSequence text;
        if (fmt == 1) text = DateFormat.format("h:mm a", new Date());
        else if (fmt == 2) text = DateFormat.format("H:mm", new Date());
        else text = DateFormat.format(DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm a", new Date());
        clockView.setText(text);
    }

    // ---- Wallpaper & Liquid Glass loading -------------------------------------------------

    private void loadBackdropAndGlass() {
        final String wallName = Scenery.resolveName(this,
                prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER));
        loadedWallpaper = wallName;
        final DisplayMetrics dm = getResources().getDisplayMetrics();

        worker.execute(() -> {
            if (destroyed) return;
            Bitmap full = Scenery.load(this, wallName);
            if (full == null || destroyed) {
                recycleBitmap(full);
                return;
            }
            Bitmap dock = Art.toScreen(Art.dockBlur(full, GlassConfig.clarity()), dm);
            Bitmap screen = Art.scrim(Art.toScreen(full, dm));
            if (!full.isRecycled()) full.recycle();

            ui.post(() -> {
                if (destroyed || isFinishing() || isDestroyed()) {
                    recycleBitmap(screen);
                    recycleBitmap(dock);
                    return;
                }
                Bitmap prevScreen = wallScreen;
                Bitmap prevDock = wallDock;
                wallScreen = screen;
                wallDock = dock;

                backdrop.setWallpaper(wallScreen);
                backdrop.refreshGlass();

                dockGlass.setFrost(wallDock);
                dockGlass.clearRefracted();
                dockGlass.refreshGlass();

                applyPillFrost(topRightPill, null);
                scheduleGlassBake();

                if (prevScreen != null && prevScreen != wallScreen) {
                    recycleBitmap(prevScreen);
                }
                if (prevDock != null && prevDock != wallDock) {
                    recycleBitmap(prevDock);
                }
            });
        });
    }

    private void applyPillFrost(View pill, Bitmap lens) {
        if (wallScreen == null || wallScreen.isRecycled()) return;
        Drawable oldBg = pill.getBackground();
        float r = Ui.dp(ControlBar.HEIGHT / 2f);
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : wallScreen;
        GlassOptics pillOptics = GlassOptics.clearPill(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        int washTop = GlassConfig.lighterMode() ? 0xD90A0A0C : GlassConfig.pillWashTop(cl);
        int washBottom = GlassConfig.lighterMode() ? 0xE60A0A0C : GlassConfig.pillWashBottom(cl);
        FrostDrawable fd = new FrostDrawable(pill, snap, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), pillOptics);
        if (lens != null) {
            fd.setRefracted(lens);
        } else if (snap != null) {
            fd.bakeRefractionAsync(snap, pillOptics);
        }
        pill.setBackground(fd);
        if (oldBg instanceof FrostDrawable) {
            ((FrostDrawable) oldBg).releaseRefracted();
        }
    }

    /** Matches the idle cards to the bar behind them; runs only when the frost or layout changes. */
    private void retintCards() {
        if (wallDock == null || wallDock.isRecycled()) return;
        int w = dockGlass.getWidth(), h = dockGlass.getHeight();
        if (w <= 0 || h <= 0) return;
        int[] p = new int[2];
        restingPosition(dockGlass, p);
        int color = Glass.barColor(wallDock, p[0], p[1], w, h);
        if (color == barColor) return;
        barColor = color;
        for (CardHolder holder : cards) {
            holder.card.setBackground(Glass.clearCard(14, barColor));
            holder.card.jumpDrawablesToCurrentState();
        }
    }

    private void scheduleGlassBake() {
        if (destroyed || wallScreen == null || wallScreen.isRecycled()) return;
        retintCards();
        final int gen = glassGen.incrementAndGet();

        final int dockW = dockGlass.getWidth(), dockH = dockGlass.getHeight();
        if (dockW <= 0 || dockH <= 0) return;
        final int[] dockLoc = new int[2];
        restingPosition(dockGlass, dockLoc);

        final Bitmap sharp = wallScreen;
        final Bitmap dockFrost = wallDock;
        final int cl = GlassConfig.clarity();
        final boolean disp = GlassConfig.dispersion();
        final boolean mirror = GlassConfig.rimMirror();
        final boolean doRefract = GlassConfig.refract() && !GlassConfig.lighterMode();
        if (!doRefract) return;

        worker.execute(() -> {
            if (destroyed || gen != glassGen.get() || sharp.isRecycled()) return;
            Bitmap dLens = null;
            try {
                GlassOptics dockOptics = GlassOptics.dock(cl, disp, mirror);
                dLens = LiquidGlass.bake(sharp, dockFrost, dockLoc[0], dockLoc[1],
                        dockW, dockH, dockGlass.radius, dockOptics);
            } catch (RuntimeException ignored) {
                // Defensive guard if teardown recycles bitmaps mid-bake.
                recycleBitmap(dLens);
                return;
            }

            final Bitmap dFinal = dLens;
            final float dockRadius = dockGlass.radius;
            ui.post(() -> {
                if (destroyed || gen != glassGen.get() || isFinishing() || isDestroyed()) {
                    recycleBitmap(dFinal);
                    return;
                }
                int[] p = new int[2];
                restingPosition(dockGlass, p);
                boolean geomOk = dockGlass.getWidth() == dockW && dockGlass.getHeight() == dockH
                        && Math.abs(dockGlass.radius - dockRadius) <= 0.75f
                        && p[0] == dockLoc[0] && p[1] == dockLoc[1];
                if (dFinal != null) {
                    if (geomOk) {
                        dockGlass.setRefracted(dFinal, dockW, dockH, dockRadius);
                        dockGlass.refreshGlass();
                    } else if (!dFinal.isRecycled()) {
                        dFinal.recycle();
                    }
                }
            });
        });
    }

    // ---- Key handling ---------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        int action = e.getAction();

        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_UP) {
                if (fx != null) fx.back();
                if (mode == MODE_FULLSCREEN && quickSwitcherOpen) {
                    setQuickSwitcher(false);
                } else {
                    finish();
                }
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_MENU
                || code == KeyEvent.KEYCODE_INFO
                || code == KeyEvent.KEYCODE_TV_INPUT
                || code == KeyEvent.KEYCODE_AVR_INPUT) {
            if (action == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && mode == MODE_FULLSCREEN) {
                if (entries.isEmpty()) {
                    String label = !TextUtils.isEmpty(extraName) ? extraName : tunedId;
                    showFullName(label);
                } else {
                    setQuickSwitcher(!quickSwitcherOpen);
                }
            }
            return true;
        }

        if ((mode == MODE_PREVIEW || quickSwitcherOpen) && !cards.isEmpty()) {
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (action == KeyEvent.ACTION_DOWN) ensureCardFocused();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action == KeyEvent.ACTION_DOWN) {
                    int cur = currentCardFocusIndex();
                    int next = code == KeyEvent.KEYCODE_DPAD_LEFT ? cur - 1 : cur + 1;
                    if (next >= 0 && next < cards.size()) {
                        cards.get(next).card.requestFocus();
                    } else if (fx != null) {
                        fx.edge();
                    }
                }
                return true;
            }
        }

        return super.dispatchKeyEvent(e);
    }

    private int currentCardFocusIndex() {
        for (int i = 0; i < cards.size(); i++) {
            if (cards.get(i).card.hasFocus()) return i;
        }
        return focusedIndex >= 0 && focusedIndex < cards.size() ? focusedIndex
                : (activeIndex >= 0 && activeIndex < cards.size() ? activeIndex : 0);
    }

    private void ensureCardFocused() {
        for (CardHolder h : cards) {
            if (h.card.hasFocus()) return;
        }
        int idx = currentCardFocusIndex();
        cards.get(idx).card.requestFocus();
    }

    // ---- Helpers --------------------------------------------------------------------------

    private TextView makeText(float sp, int weight, int color) {
        TextView v = new TextView(this);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTypeface(Ui.font(weight));
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        return v;
    }

    private static GradientDrawable roundBg(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static GradientDrawable circleDot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private static void setDotColor(View dot, int color) {
        if (dot.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) dot.getBackground()).setColor(color);
        } else {
            dot.setBackground(circleDot(color));
        }
    }

    private static void restingPosition(View v, int[] out) {
        int x = 0, y = 0;
        View cur = v;
        while (cur != null) {
            x += cur.getLeft() - cur.getScrollX();
            y += cur.getTop() - cur.getScrollY();
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        out[0] = x;
        out[1] = y;
    }

    private static void recycleBitmap(Bitmap b) {
        if (b != null && !b.isRecycled()) b.recycle();
    }

    private static final class CardHolder {
        final LinearLayout card;
        final View dot;
        final TextView sub;
        final Inputs.Entry entry;

        CardHolder(LinearLayout card, View dot, TextView sub, Inputs.Entry entry) {
            this.card = card;
            this.dot = dot;
            this.sub = sub;
            this.entry = entry;
        }
    }
}
