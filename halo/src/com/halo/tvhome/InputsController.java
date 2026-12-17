package com.halo.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateFormat;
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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-{@link HomeActivity} TV Inputs controller: full-screen live {@link TvView} preview behind
 * Home's wallpaper, frosted bottom HDMI dock bar, Spotify/Apple Music-style floating info card,
 * seamless fullscreen mode, and in-HDMI quick switcher with zero Activity switch or black flash.
 */
final class InputsController {
    interface Host {
        void onInputsModeChanged(boolean active, boolean fullscreen);
        void onLiveVideoChanged(boolean live);
        void onInputsExited(Runnable afterFadeIn);
    }

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private static final long NAME_MS = 2500L;
    private static final long SIGNAL_MS = 6000L;
    private static final long PREVIEW_DEBOUNCE_MS = 260L;

    private static final String FAILED = "Could not open input";
    private static final String NO_SIGNAL = "No signal";

    private static final int DOT_LIVE = 0xFF30D158;
    private static final int DOT_CONNECTED = 0xFF0A84FF;
    private static final int DOT_STANDBY = 0x80FFFFFF;
    private static final int DOT_STANDBY_FOCUSED = 0x66000000;

    private static final ColorStateList CARD_SUB_FG = new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
            new int[] {0xB3000000, 0xA6FFFFFF});

    private final Activity act;
    private final FrameLayout tvLayer;
    private final FrameLayout overlayLayer;
    private final SoundFx fx;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @SuppressWarnings("deprecation")
    private final AudioManager.OnAudioFocusChangeListener audioFocus = change -> { };

    private List<Inputs.Entry> entries = Collections.emptyList();
    private final List<CardHolder> cards = new ArrayList<>();

    private boolean active;
    private boolean fullscreen;
    private boolean quickSwitcherOpen;
    private boolean exiting;
    private boolean destroyed;
    private int sessionGen;

    private int activeIndex = -1;
    private int focusedIndex = -1;
    private String tunedId;
    private boolean videoLive;
    private String lastErrorText;
    private boolean clockRegistered;

    private TvView tvView;
    private FrameLayout overlayRoot;

    private FrameLayout topChrome;
    private LinearLayout topLeftPill;
    private LinearLayout topRightPill;
    private TextView clockView;

    private TextView fullStatus;
    private TextView fullName;

    private LinearLayout infoCard;
    private ImageView infoIcon;
    private TextView infoTitle;
    private LinearLayout infoBadgePill;
    private View infoDot;
    private TextView infoBadgeText;
    private TextView infoSub;

    private LinearLayout dockSection;
    private TextView quickHint;
    private FrameLayout dockWrap;
    private FrostDock dockGlass;
    private HorizontalScrollView dockScroll;
    private LinearLayout dockRow;

    private Bitmap dockFrost;
    private Bitmap dockRefracted;
    private final AtomicInteger dockBakeGen = new AtomicInteger();
    private int lastDockW, lastDockH;
    private int lastLeftW, lastLeftH, lastRightW, lastRightH, lastInfoW, lastInfoH;
    private final int[] focusLoc = new int[2];
    private final int[] glassLoc = new int[2];

    private Runnable previewTuneTask;
    private final Runnable hideFullName = () -> {
        if (fullName == null) return;
        fullName.animate().cancel();
        fullName.animate().alpha(0f).setDuration(250).setInterpolator(Spring.LIQUID_CLOSE)
                .setUpdateListener(a -> {
                    if (fullName != null) {
                        fullName.setAlpha(Math.max(0f, Math.min(1f, fullName.getAlpha())));
                    }
                })
                .withEndAction(() -> {
                    if (fullName != null) fullName.setVisibility(View.GONE);
                }).start();
    };
    private final Runnable noSignalTask = () -> onSignalState(NO_SIGNAL);

    private final BroadcastReceiver clockTicks = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateClock();
        }
    };

    private final TvView.TvInputCallback tvCallback = new TvView.TvInputCallback() {
        @Override
        public void onConnectionFailed(String inputId) {
            if (tunedId != null && tunedId.equals(inputId)) onSignalState(FAILED);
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

    InputsController(Activity act, FrameLayout tvLayer, FrameLayout overlayLayer, SoundFx fx, Host host) {
        this.act = act;
        this.tvLayer = tvLayer;
        this.overlayLayer = overlayLayer;
        this.fx = fx;
        this.host = host;
        buildOverlayViews();
    }

    boolean isActive() {
        return active;
    }

    boolean isFullscreen() {
        return fullscreen;
    }

    boolean isQuickSwitcherOpen() {
        return quickSwitcherOpen;
    }

    void setGlassFrost(Bitmap dockFrost, Bitmap refracted) {
        if (destroyed) return;
        dockBakeGen.incrementAndGet();
        this.dockFrost = dockFrost;
        this.dockRefracted = refracted;
        if (dockGlass != null) {
            dockGlass.setFrost(dockFrost);
            dockGlass.setRefracted(refracted);
            dockGlass.refreshGlass();
        }
        if (dockFrost != null && !dockFrost.isRecycled()) {
            applyPillFrost(topLeftPill);
            applyPillFrost(topRightPill);
            applyInfoCardFrost();
            if (refracted == null) {
                scheduleDockGlassBake();
            }
        }
    }

    @SuppressWarnings("deprecation")
    boolean open() {
        if (destroyed) return false;
        if (active && !exiting) {
            if (fullscreen) {
                enterPreviewFromFullscreen();
            } else {
                ensureCardFocused();
            }
            return true;
        }
        List<Inputs.Entry> loaded = Inputs.list(act);
        if (loaded == null || loaded.isEmpty()) {
            Toast.makeText(act, "No TV inputs found", Toast.LENGTH_SHORT).show();
            return false;
        }

        sessionGen++;
        exiting = false;
        entries = loaded;
        int initialIndex = pickInitialIndex(entries);
        activeIndex = initialIndex;
        focusedIndex = initialIndex;
        active = true;
        fullscreen = false;
        quickSwitcherOpen = false;
        videoLive = false;
        lastErrorText = null;
        tunedId = null;

        ensureTvView();
        populateDockCards();
        registerClock();

        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            am.requestAudioFocus(audioFocus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }

        if (tvView != null) {
            tvView.setFocusable(false);
            tvView.setVisibility(View.VISIBLE);
        }

        overlayRoot.setVisibility(View.VISIBLE);
        fullStatus.setVisibility(View.GONE);
        fullName.setVisibility(View.GONE);
        quickHint.setVisibility(View.GONE);
        dockRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        host.onInputsModeChanged(true, false);
        dockRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        host.onLiveVideoChanged(false);

        animatePreviewIn();

        Inputs.Entry initial = entries.get(initialIndex);
        updateInfoCard(initial);
        tuneTo(initial.id);

        if (initialIndex < cards.size()) {
            View card = cards.get(initialIndex).card;
            card.requestFocus();
            scrollCardIntoView(card);
        }
        return true;
    }

    void exitAnimated() {
        if (!active || exiting) return;
        exiting = true;
        cancelPreviewTune();
        ui.removeCallbacks(noSignalTask);
        ui.removeCallbacks(hideFullName);

        final int gen = sessionGen;
        animateViewsOut();
        host.onInputsExited(() -> {
            if (gen == sessionGen && !destroyed) {
                finishTeardown();
            }
        });
    }

    void exitImmediate() {
        if (!active && !exiting) return;
        sessionGen++;
        finishTeardown();
    }

    void onStop() {
        if (active || exiting) {
            exitImmediate();
        }
    }

    void onDestroy() {
        destroyed = true;
        dockBakeGen.incrementAndGet();
        exitImmediate();
        ui.removeCallbacksAndMessages(null);
        releaseFrostBackground(topLeftPill);
        releaseFrostBackground(topRightPill);
        releaseFrostBackground(infoCard);
        if (dockGlass != null) {
            dockGlass.setFrost(null);
            dockGlass.clearRefracted();
        }
        dockFrost = null;
        dockRefracted = null;
        tvView = null;
        cards.clear();
    }

    boolean dispatchKeyEvent(KeyEvent e) {
        if (!active) return false;
        int code = e.getKeyCode();
        int action = e.getAction();

        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_UP) {
                if (fx != null) fx.back();
                if (fullscreen && quickSwitcherOpen) {
                    setQuickSwitcher(false);
                } else if (fullscreen) {
                    enterPreviewFromFullscreen();
                } else {
                    exitAnimated();
                }
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_MENU
                || code == KeyEvent.KEYCODE_INFO
                || code == KeyEvent.KEYCODE_TV_INPUT
                || code == KeyEvent.KEYCODE_AVR_INPUT) {
            if (action == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && fullscreen) {
                setQuickSwitcher(!quickSwitcherOpen);
            }
            return true;
        }

        if (!fullscreen || quickSwitcherOpen) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action == KeyEvent.ACTION_DOWN && !cards.isEmpty()) {
                    int cur = currentCardFocusIndex();
                    int next = code == KeyEvent.KEYCODE_DPAD_LEFT ? cur - 1 : cur + 1;
                    if (next >= 0 && next < cards.size()) {
                        View nextCard = cards.get(next).card;
                        nextCard.requestFocus();
                        scrollCardIntoView(nextCard);
                    } else if (fx != null) {
                        fx.edge();
                    }
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (action == KeyEvent.ACTION_DOWN) ensureCardFocused();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                if (action == KeyEvent.ACTION_DOWN) ensureCardFocused();
                return false;
            }
        } else {
            // In fullscreen without the quick switcher, keep D-pad navigation from reaching hidden Home views.
            if (code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_LEFT
                    || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER) {
                return true;
            }
        }

        return false;
    }

    // ---- View construction -----------------------------------------------------------------

    private void ensureTvView() {
        if (tvView != null || tvLayer == null) return;
        if (act.getSystemService(Context.TV_INPUT_SERVICE) == null) return;
        tvView = new TvView(act);
        tvView.setCallback(tvCallback);
        tvView.setFocusable(false);
        tvView.setVisibility(View.GONE);
        tvLayer.addView(tvView, 0, new FrameLayout.LayoutParams(MATCH, MATCH));
    }

    private void buildOverlayViews() {
        overlayRoot = new FrameLayout(act);
        overlayRoot.setClipChildren(false);
        overlayRoot.setClipToPadding(false);
        overlayRoot.setVisibility(View.GONE);

        buildTopChrome();
        buildFullscreenOverlays();
        buildInfoCard();
        buildDockSection();

        overlayLayer.addView(overlayRoot, new FrameLayout.LayoutParams(MATCH, MATCH));
    }

    private void buildTopChrome() {
        topChrome = new FrameLayout(act);
        topChrome.setClipChildren(false);
        topChrome.setClipToPadding(false);

        int pillH = Ui.dp(ControlBar.HEIGHT);
        float pillR = ControlBar.HEIGHT / 2f;

        topLeftPill = new LinearLayout(act);
        topLeftPill.setOrientation(LinearLayout.HORIZONTAL);
        topLeftPill.setGravity(Gravity.CENTER_VERTICAL);
        topLeftPill.setPadding(Ui.dp(11), 0, Ui.dp(13), 0);
        topLeftPill.setBackground(Glass.panel(pillR, 0x55141822));

        ImageView tvIcon = new ImageView(act);
        tvIcon.setImageResource(R.drawable.ic_tv);
        tvIcon.setImageTintList(ColorStateList.valueOf(0xF2FFFFFF));
        topLeftPill.addView(tvIcon, new LinearLayout.LayoutParams(Ui.dp(14), Ui.dp(14)));

        TextView tvTitle = makeText(12.5f, 640, 0xF2FFFFFF);
        tvTitle.setText("TV Inputs");
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        ttlp.leftMargin = Ui.dp(6);
        topLeftPill.addView(tvTitle, ttlp);

        FrameLayout.LayoutParams tllp = new FrameLayout.LayoutParams(WRAP, pillH, Gravity.TOP | Gravity.START);
        tllp.topMargin = Ui.dp(28);
        tllp.leftMargin = Ui.dp(28);
        topChrome.addView(topLeftPill, tllp);

        topRightPill = new LinearLayout(act);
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

        topLeftPill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastLeftW || h != lastLeftH)) {
                boolean resized = lastLeftW > 0;
                lastLeftW = w;
                lastLeftH = h;
                if (dockFrost != null && !dockFrost.isRecycled()
                        && (resized || !(topLeftPill.getBackground() instanceof FrostDrawable))) {
                    applyPillFrost(topLeftPill);
                }
            }
        });
        topRightPill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastRightW || h != lastRightH)) {
                boolean resized = lastRightW > 0;
                lastRightW = w;
                lastRightH = h;
                if (dockFrost != null && !dockFrost.isRecycled()
                        && (resized || !(topRightPill.getBackground() instanceof FrostDrawable))) {
                    applyPillFrost(topRightPill);
                }
            }
        });

        overlayRoot.addView(topChrome, new FrameLayout.LayoutParams(MATCH, WRAP));
    }

    private void buildFullscreenOverlays() {
        fullStatus = makeText(18f, 560, 0xE6FFFFFF);
        fullStatus.setBackground(Glass.panel(16, 0x99121620));
        fullStatus.setPadding(Ui.dp(22), Ui.dp(12), Ui.dp(22), Ui.dp(12));
        fullStatus.setVisibility(View.GONE);
        overlayRoot.addView(fullStatus, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        fullName = makeText(15f, 640, 0xFFF2F2F3);
        fullName.setBackground(Glass.panel(16, 0xB3141822));
        fullName.setPadding(Ui.dp(18), Ui.dp(9), Ui.dp(18), Ui.dp(9));
        fullName.setVisibility(View.GONE);
        FrameLayout.LayoutParams fnLp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
        fnLp.setMargins(Ui.dp(28), Ui.dp(28), 0, 0);
        overlayRoot.addView(fullName, fnLp);
    }

    private void buildInfoCard() {
        infoCard = new LinearLayout(act);
        infoCard.setOrientation(LinearLayout.HORIZONTAL);
        infoCard.setGravity(Gravity.CENTER_VERTICAL);
        infoCard.setBackground(Glass.panel(18, 0x99121620));
        infoCard.setElevation(Ui.dp(12));
        infoCard.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(18), Ui.dp(12));
        infoCard.setVisibility(View.GONE);

        FrameLayout iconBubble = new FrameLayout(act);
        iconBubble.setBackground(Glass.panel(18, 0x2EFFFFFF));
        infoIcon = new ImageView(act);
        infoIcon.setImageResource(R.drawable.ic_hdmi);
        infoIcon.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
        iconBubble.addView(infoIcon, new FrameLayout.LayoutParams(Ui.dp(18), Ui.dp(18), Gravity.CENTER));
        infoCard.addView(iconBubble, new LinearLayout.LayoutParams(Ui.dp(36), Ui.dp(36)));

        LinearLayout textCol = new LinearLayout(act);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(WRAP, WRAP);
        colLp.leftMargin = Ui.dp(14);
        infoCard.addView(textCol, colLp);

        LinearLayout topLine = new LinearLayout(act);
        topLine.setOrientation(LinearLayout.HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);

        infoTitle = makeText(19f, 700, 0xFFFFFFFF);
        infoTitle.setSingleLine(true);
        infoTitle.setEllipsize(TextUtils.TruncateAt.END);
        infoTitle.setMaxWidth(Ui.dp(280));
        topLine.addView(infoTitle, new LinearLayout.LayoutParams(WRAP, WRAP));

        infoBadgePill = new LinearLayout(act);
        infoBadgePill.setOrientation(LinearLayout.HORIZONTAL);
        infoBadgePill.setGravity(Gravity.CENTER_VERTICAL);
        infoBadgePill.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(9), Ui.dp(3));
        infoBadgePill.setBackground(roundBg(0x2E0A84FF, Ui.dp(10)));

        infoDot = new View(act);
        infoDot.setBackground(circleDot(DOT_CONNECTED));
        infoBadgePill.addView(infoDot, new LinearLayout.LayoutParams(Ui.dp(7), Ui.dp(7)));

        infoBadgeText = makeText(10.5f, 700, 0xFFFFFFFF);
        infoBadgeText.setLetterSpacing(0.05f);
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        btlp.leftMargin = Ui.dp(6);
        infoBadgePill.addView(infoBadgeText, btlp);

        LinearLayout.LayoutParams bplp = new LinearLayout.LayoutParams(WRAP, WRAP);
        bplp.leftMargin = Ui.dp(10);
        topLine.addView(infoBadgePill, bplp);

        textCol.addView(topLine, new LinearLayout.LayoutParams(WRAP, WRAP));

        infoSub = makeText(12f, 500, 0xCCFFFFFF);
        infoSub.setSingleLine(true);
        infoSub.setEllipsize(TextUtils.TruncateAt.END);
        infoSub.setMaxWidth(Ui.dp(440));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WRAP, WRAP);
        slp.topMargin = Ui.dp(3);
        textCol.addView(infoSub, slp);

        float screenDp = act.getResources().getDisplayMetrics().widthPixels / Ui.density;
        int alignLeft = Ui.dp(Math.max(28f, GridPanel.firstIconLeftDp(screenDp)));
        int dockHeightDp = 74 + 32; // card 74dp + dockScroll top/bottom 16dp padding
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.START);
        iclp.leftMargin = alignLeft;
        iclp.bottomMargin = Ui.dp(24 + dockHeightDp + 18);
        infoCard.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastInfoW || h != lastInfoH)) {
                boolean resized = lastInfoW > 0;
                lastInfoW = w;
                lastInfoH = h;
                if (dockFrost != null && !dockFrost.isRecycled()
                        && (resized || !(infoCard.getBackground() instanceof FrostDrawable))) {
                    applyInfoCardFrost();
                }
            }
        });
        overlayRoot.addView(infoCard, iclp);
    }

    private void buildDockSection() {
        dockSection = new LinearLayout(act);
        dockSection.setOrientation(LinearLayout.VERTICAL);
        dockSection.setGravity(Gravity.CENTER_HORIZONTAL);
        dockSection.setClipChildren(false);
        dockSection.setClipToPadding(false);
        dockSection.setVisibility(View.GONE);

        quickHint = makeText(12f, 560, 0xF2FFFFFF);
        quickHint.setText("Switch Input  \u00B7  OK to switch  \u00B7  Back to close");
        quickHint.setBackground(Glass.panel(16, 0xB3141822));
        quickHint.setPadding(Ui.dp(14), Ui.dp(6), Ui.dp(14), Ui.dp(6));
        quickHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams qhlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        qhlp.bottomMargin = Ui.dp(10);
        dockSection.addView(quickHint, qhlp);

        dockWrap = new FrameLayout(act) {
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
        dockWrap.setBackground(dockBackdropDrawable(Ui.dp(24)));

        dockGlass = new FrostDock(act);
        dockGlass.radius = Ui.dp(24);
        dockGlass.setTranslationZ(-Ui.dp(6));
        if (dockFrost != null) dockGlass.setFrost(dockFrost);
        if (dockRefracted != null) dockGlass.setRefracted(dockRefracted);
        dockWrap.addView(dockGlass, new FrameLayout.LayoutParams(WRAP, WRAP));

        final int maxScrollW = Math.max(Ui.dp(240),
                act.getResources().getDisplayMetrics().widthPixels - Ui.dp(56));
        dockScroll = new HorizontalScrollView(act) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int wMode = MeasureSpec.getMode(widthMeasureSpec);
                int wSize = MeasureSpec.getSize(widthMeasureSpec);
                if (wMode == MeasureSpec.UNSPECIFIED || wSize > maxScrollW) {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(maxScrollW, MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        };
        dockScroll.setClipChildren(false);
        dockScroll.setClipToPadding(false);
        dockScroll.setHorizontalScrollBarEnabled(false);
        dockScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        dockScroll.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(16));
        dockScroll.setFocusable(false);
        // Keep dockScroll above FrostDock's resting elevation (10dp - 6dp = 4dp).
        dockScroll.setElevation(Ui.dp(6));

        dockRow = new LinearLayout(act);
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
                if (dockRefracted == null) {
                    scheduleDockGlassBake();
                }
            }
        });

        dockSection.addView(dockWrap, new LinearLayout.LayoutParams(WRAP, WRAP));

        FrameLayout.LayoutParams dslp = new FrameLayout.LayoutParams(
                WRAP, WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dslp.bottomMargin = Ui.dp(24);
        overlayRoot.addView(dockSection, dslp);
    }

    private void populateDockCards() {
        dockRow.removeAllViews();
        cards.clear();
        int cardW = Ui.dp(124);
        int cardH = Ui.dp(74);
        int gap = Ui.dp(14);
        final float cardRadius = Ui.dp(14);

        for (int i = 0; i < entries.size(); i++) {
            final int index = i;
            final Inputs.Entry entry = entries.get(i);

            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
            card.setBackground(Glass.settingsCard(14));
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setFocusable(true);
            card.setClickable(true);
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), cardRadius);
                }
            });

            LinearLayout iconRow = new LinearLayout(act);
            iconRow.setOrientation(LinearLayout.HORIZONTAL);
            iconRow.setGravity(Gravity.CENTER);
            iconRow.setDuplicateParentStateEnabled(true);

            ImageView icon = new ImageView(act);
            icon.setImageResource(entry.type == TvInputInfo.TYPE_HDMI
                    ? R.drawable.ic_hdmi : R.drawable.ic_tv);
            icon.setImageTintList(Glass.FG);
            icon.setDuplicateParentStateEnabled(true);
            iconRow.addView(icon, new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20)));

            View dot = new View(act);
            dot.setBackground(circleDot(DOT_STANDBY));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(Ui.dp(6), Ui.dp(6));
            dotLp.leftMargin = Ui.dp(6);
            iconRow.addView(dot, dotLp);

            card.addView(iconRow, new LinearLayout.LayoutParams(WRAP, WRAP));

            TextView label = makeText(13.5f, 680, 0xFFFFFFFF);
            label.setTextColor(Glass.FG);
            label.setDuplicateParentStateEnabled(true);
            label.setText(entry.label);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(MATCH, WRAP);
            llp.topMargin = Ui.dp(5);
            card.addView(label, llp);

            TextView sub = makeText(10f, 540, 0xA6FFFFFF);
            sub.setTextColor(CARD_SUB_FG);
            sub.setDuplicateParentStateEnabled(true);
            sub.setSingleLine(true);
            sub.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WRAP, WRAP);
            slp.topMargin = Ui.dp(2);
            card.addView(sub, slp);

            CardHolder holder = new CardHolder(card, dot, sub, entry);
            cards.add(holder);

            Glass.interactive(card, 1.13f, true, (v, f) -> onCardFocusChanged(index, f));
            card.setOnClickListener(v -> onCardClicked(index));

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i < entries.size() - 1) clp.rightMargin = gap;
            dockRow.addView(card, clp);
        }
        refreshCardStates();
    }

    // ---- Focus, click & tuning -------------------------------------------------------------

    private void onCardFocusChanged(int index, boolean focused) {
        if (!active || exiting || index < 0 || index >= cards.size()) return;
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
                        if (!destroyed && active && !exiting && holder.card.hasFocus()
                                && dockGlass != null && holder.card.getWidth() > 0
                                && holder.card.getHeight() > 0) {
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

        focusedIndex = index;

        if (!fullscreen) {
            Inputs.Entry entry = holder.entry;
            activeIndex = index;
            if (entry.id.equals(tunedId)) {
                cancelPreviewTune();
                refreshCardStates();
                updateInfoCard(entry);
                host.onLiveVideoChanged(videoLive);
            } else {
                refreshCardStates();
                updateInfoCard(entry);
                schedulePreviewTune(index);
            }
        }
    }

    private void onCardClicked(int index) {
        if (!active || exiting || index < 0 || index >= entries.size()) return;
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

        if (!fullscreen) {
            enterFullscreen(index);
        } else {
            if (!chosen.id.equals(tunedId)) {
                boolean wasLive = videoLive;
                videoLive = false;
                lastErrorText = null;
                host.onLiveVideoChanged(false);
                showFullName(chosen.label);
                if (wasLive) {
                    final int gen = sessionGen;
                    final String nextId = chosen.id;
                    previewTuneTask = () -> {
                        if (destroyed || !active || exiting || gen != sessionGen) return;
                        tuneTo(nextId);
                    };
                    ui.postDelayed(previewTuneTask, 220L);
                } else {
                    tuneTo(chosen.id);
                }
            }
            setQuickSwitcher(false);
        }
    }

    private void schedulePreviewTune(final int index) {
        cancelPreviewTune();
        final int gen = sessionGen;
        previewTuneTask = () -> {
            if (destroyed || !active || exiting || fullscreen || gen != sessionGen) return;
            if (index < 0 || index >= entries.size()) return;
            tuneTo(entries.get(index).id);
        };
        ui.postDelayed(previewTuneTask, PREVIEW_DEBOUNCE_MS);
    }

    private void cancelPreviewTune() {
        if (previewTuneTask != null) {
            ui.removeCallbacks(previewTuneTask);
            previewTuneTask = null;
        }
    }

    private void tuneTo(String id) {
        cancelPreviewTune();
        ui.removeCallbacks(noSignalTask);
        boolean wasLive = videoLive;
        tunedId = id;
        videoLive = false;
        lastErrorText = null;
        if (wasLive) host.onLiveVideoChanged(false);
        refreshCardStates();

        Inputs.Entry activeEntry = activeEntry();
        if (!fullscreen && activeEntry != null) {
            updateInfoCard(activeEntry);
        }
        fullStatus.setVisibility(View.GONE);

        act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (tvView == null || id == null) {
            onSignalState(FAILED);
            return;
        }
        tvView.setStreamVolume(1f);
        tvView.tune(id, TvContract.buildChannelUriForPassthroughInput(id));
        ui.postDelayed(noSignalTask, SIGNAL_MS);
    }

    private void onSignalState(String text) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> onSignalState(text));
            return;
        }
        if (!active || exiting) return;
        Log.i("halo", "input " + tunedId + ": " + (text == null ? "video" : text));
        ui.removeCallbacks(noSignalTask);

        if (text == null) {
            videoLive = true;
            lastErrorText = null;
            act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            fullStatus.setVisibility(View.GONE);
            host.onLiveVideoChanged(true);
        } else {
            videoLive = false;
            lastErrorText = text;
            act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            host.onLiveVideoChanged(false);
            if (fullscreen) {
                fullStatus.setText(text);
                fullStatus.setVisibility(View.VISIBLE);
            } else {
                fullStatus.setVisibility(View.GONE);
            }
        }
        Inputs.Entry activeEntry = activeEntry();
        if (activeEntry != null) updateInfoCard(activeEntry);
        refreshCardStates();
    }

    // ---- Mode transitions & animations -----------------------------------------------------

    private void animatePreviewIn() {
        topChrome.animate().cancel();
        topChrome.setVisibility(View.VISIBLE);
        topChrome.setAlpha(0f);
        topChrome.setTranslationY(-Ui.dp(16));
        topChrome.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(360)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> topChrome.setAlpha(
                        Math.max(0f, Math.min(1f, topChrome.getAlpha()))))
                .start();

        infoCard.animate().cancel();
        infoCard.setVisibility(View.VISIBLE);
        infoCard.setAlpha(0f);
        infoCard.setTranslationY(Ui.dp(22));
        infoCard.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(420)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> infoCard.setAlpha(
                        Math.max(0f, Math.min(1f, infoCard.getAlpha()))))
                .start();

        dockSection.animate().cancel();
        dockSection.setVisibility(View.VISIBLE);
        dockSection.setAlpha(0f);
        dockSection.setTranslationY(Ui.dp(38));
        dockSection.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(380)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> dockSection.setAlpha(
                        Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                .start();
    }

    private void enterFullscreen(int index) {
        if (index < 0 || index >= entries.size()) return;
        Inputs.Entry chosen = entries.get(index);
        fullscreen = true;
        quickSwitcherOpen = false;
        if (dockGlass != null) dockGlass.clearFocusLight();
        dockRow.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        host.onInputsModeChanged(true, true);

        dockSection.animate().cancel();
        dockSection.animate()
                .alpha(0f)
                .translationY(Ui.dp(44))
                .setDuration(280)
                .setInterpolator(Spring.LIQUID_CLOSE)
                .setUpdateListener(a -> dockSection.setAlpha(
                        Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                .withEndAction(() -> {
                    if (fullscreen && !quickSwitcherOpen) {
                        dockSection.setVisibility(View.GONE);
                        quickHint.setVisibility(View.GONE);
                    }
                })
                .start();

        infoCard.animate().cancel();
        infoCard.animate()
                .alpha(0f)
                .translationY(Ui.dp(24))
                .setDuration(220)
                .setInterpolator(Spring.LIQUID_CLOSE)
                .setUpdateListener(a -> infoCard.setAlpha(
                        Math.max(0f, Math.min(1f, infoCard.getAlpha()))))
                .withEndAction(() -> {
                    if (fullscreen) infoCard.setVisibility(View.GONE);
                })
                .start();

        topChrome.animate().cancel();
        topChrome.animate()
                .alpha(0f)
                .translationY(-Ui.dp(16))
                .setDuration(220)
                .setInterpolator(Spring.LIQUID_CLOSE)
                .setUpdateListener(a -> topChrome.setAlpha(
                        Math.max(0f, Math.min(1f, topChrome.getAlpha()))))
                .withEndAction(() -> {
                    if (fullscreen) topChrome.setVisibility(View.GONE);
                })
                .start();

        if (chosen.id.equals(tunedId)) {
            if (!videoLive && lastErrorText != null) {
                fullStatus.setText(lastErrorText);
                fullStatus.setVisibility(View.VISIBLE);
            } else {
                fullStatus.setVisibility(View.GONE);
            }
            showFullName(chosen.label);
        } else {
            host.onLiveVideoChanged(false);
            tuneTo(chosen.id);
            showFullName(chosen.label);
        }
    }

    private void enterPreviewFromFullscreen() {
        if (!active || exiting || !fullscreen) return;
        fullscreen = false;
        quickSwitcherOpen = false;
        ui.removeCallbacks(hideFullName);
        fullName.animate().cancel();
        fullName.setVisibility(View.GONE);
        fullStatus.setVisibility(View.GONE);
        quickHint.setVisibility(View.GONE);

        host.onInputsModeChanged(true, false);
        dockRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        Inputs.Entry cur = activeEntry();
        if (cur != null) updateInfoCard(cur);
        refreshCardStates();

        topChrome.animate().cancel();
        topChrome.setVisibility(View.VISIBLE);
        topChrome.setAlpha(0f);
        topChrome.setTranslationY(-Ui.dp(16));
        topChrome.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(360)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> topChrome.setAlpha(
                        Math.max(0f, Math.min(1f, topChrome.getAlpha()))))
                .start();

        infoCard.animate().cancel();
        infoCard.setVisibility(View.VISIBLE);
        infoCard.setAlpha(0f);
        infoCard.setTranslationY(Ui.dp(16));
        infoCard.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(360)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> infoCard.setAlpha(
                        Math.max(0f, Math.min(1f, infoCard.getAlpha()))))
                .start();

        dockSection.animate().cancel();
        dockSection.setVisibility(View.VISIBLE);
        dockSection.setAlpha(0f);
        dockSection.setTranslationY(Ui.dp(34));
        dockSection.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(360)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> dockSection.setAlpha(
                        Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                .start();

        int idx = activeIndex >= 0 && activeIndex < cards.size() ? activeIndex : 0;
        focusedIndex = idx;
        if (idx < cards.size()) {
            View card = cards.get(idx).card;
            card.requestFocus();
            scrollCardIntoView(card);
        }
    }

    private void setQuickSwitcher(boolean open) {
        if (!fullscreen || entries.isEmpty() || quickSwitcherOpen == open) return;
        quickSwitcherOpen = open;
        if (open) {
            refreshCardStates();
            dockRow.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            quickHint.setVisibility(View.VISIBLE);
            dockSection.animate().cancel();
            dockSection.setVisibility(View.VISIBLE);
            dockSection.setAlpha(0f);
            dockSection.setTranslationY(Ui.dp(32));
            dockSection.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(340)
                    .setInterpolator(Spring.LIQUID_OPEN)
                    .setUpdateListener(a -> dockSection.setAlpha(
                            Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                    .start();
            int idx = activeIndex >= 0 && activeIndex < cards.size() ? activeIndex : 0;
            focusedIndex = idx;
            if (idx < cards.size()) {
                View card = cards.get(idx).card;
                card.requestFocus();
                scrollCardIntoView(card);
            }
        } else {
            if (dockGlass != null) dockGlass.clearFocusLight();
            dockRow.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            dockSection.animate().cancel();
            dockSection.animate()
                    .alpha(0f)
                    .translationY(Ui.dp(24))
                    .setDuration(200)
                    .setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> dockSection.setAlpha(
                            Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                    .withEndAction(() -> {
                        if (!quickSwitcherOpen && fullscreen) {
                            dockSection.setVisibility(View.GONE);
                            quickHint.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }
    }

    private void animateViewsOut() {
        ui.removeCallbacks(hideFullName);
        fullName.animate().cancel();
        if (fullName.getVisibility() == View.VISIBLE) {
            fullName.animate().alpha(0f).setDuration(180).setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> fullName.setAlpha(
                            Math.max(0f, Math.min(1f, fullName.getAlpha()))))
                    .start();
        }
        fullStatus.setVisibility(View.GONE);

        topChrome.animate().cancel();
        if (topChrome.getVisibility() == View.VISIBLE) {
            topChrome.animate().alpha(0f).translationY(-Ui.dp(16)).setDuration(220)
                    .setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> topChrome.setAlpha(
                            Math.max(0f, Math.min(1f, topChrome.getAlpha()))))
                    .start();
        }

        infoCard.animate().cancel();
        if (infoCard.getVisibility() == View.VISIBLE) {
            infoCard.animate().alpha(0f).translationY(Ui.dp(24)).setDuration(220)
                    .setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> infoCard.setAlpha(
                            Math.max(0f, Math.min(1f, infoCard.getAlpha()))))
                    .start();
        }

        dockSection.animate().cancel();
        if (dockSection.getVisibility() == View.VISIBLE) {
            dockSection.animate().alpha(0f).translationY(Ui.dp(44)).setDuration(260)
                    .setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> dockSection.setAlpha(
                            Math.max(0f, Math.min(1f, dockSection.getAlpha()))))
                    .start();
        }
    }

    private void finishTeardown() {
        active = false;
        fullscreen = false;
        quickSwitcherOpen = false;
        exiting = false;
        if (dockGlass != null) dockGlass.clearFocusLight();
        cancelPreviewTune();
        ui.removeCallbacks(noSignalTask);
        ui.removeCallbacks(hideFullName);
        unregisterClock();

        topChrome.animate().cancel();
        infoCard.animate().cancel();
        dockSection.animate().cancel();
        fullName.animate().cancel();

        overlayRoot.setVisibility(View.GONE);
        dockSection.setVisibility(View.GONE);
        infoCard.setVisibility(View.GONE);
        topChrome.setVisibility(View.GONE);
        quickHint.setVisibility(View.GONE);
        fullName.setVisibility(View.GONE);
        fullStatus.setVisibility(View.GONE);

        act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (tvView != null) {
            tvView.reset();
            tvView.setVisibility(View.GONE);
        }

        abandonAudioFocus();
        tunedId = null;
        videoLive = false;
        lastErrorText = null;

        host.onLiveVideoChanged(false);
        host.onInputsModeChanged(false, false);
    }

    @SuppressWarnings("deprecation")
    private void abandonAudioFocus() {
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.abandonAudioFocus(audioFocus);
    }

    // ---- Visual state updates --------------------------------------------------------------

    private void updateInfoCard(Inputs.Entry entry) {
        if (entry == null) return;
        infoIcon.setImageResource(entry.type == TvInputInfo.TYPE_HDMI
                ? R.drawable.ic_hdmi : R.drawable.ic_tv);
        infoTitle.setText(entry.label);

        boolean sameTuned = entry.id.equals(tunedId);
        int dotColor;
        int pillBgColor;
        int badgeTextColor;
        String badgeLabel;
        String subText;

        if (videoLive && sameTuned) {
            dotColor = DOT_LIVE;
            pillBgColor = 0x2E30D158;
            badgeTextColor = 0xFF69F08A;
            badgeLabel = "LIVE";
            subText = "Live preview \u00B7 Press OK for Fullscreen";
        } else if (lastErrorText != null && sameTuned) {
            if (FAILED.equals(lastErrorText)) {
                dotColor = 0xFFFF453A;
                pillBgColor = 0x2EFF453A;
                badgeTextColor = 0xFFFF8A80;
                badgeLabel = "UNAVAILABLE";
                subText = FAILED;
            } else if (entry.standby) {
                dotColor = 0x99FFFFFF;
                pillBgColor = 0x24FFFFFF;
                badgeTextColor = 0xD9FFFFFF;
                badgeLabel = "STANDBY";
                subText = "No signal \u00B7 Check connected device";
            } else {
                dotColor = 0xFFFF9F0A;
                pillBgColor = 0x2EFF9F0A;
                badgeTextColor = 0xFFFFD180;
                badgeLabel = "NO SIGNAL";
                subText = "No signal \u00B7 Check connected device";
            }
        } else if (entry.standby) {
            dotColor = 0x99FFFFFF;
            pillBgColor = 0x24FFFFFF;
            badgeTextColor = 0xD9FFFFFF;
            badgeLabel = "STANDBY";
            subText = "Connecting to " + entry.label + "\u2026";
        } else {
            dotColor = DOT_CONNECTED;
            pillBgColor = 0x2E0A84FF;
            badgeTextColor = 0xFF70B8FF;
            badgeLabel = "CONNECTING";
            subText = "Connecting to " + entry.label + "\u2026";
        }

        setDotColor(infoDot, dotColor);
        if (infoBadgePill.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) infoBadgePill.getBackground()).setColor(pillBgColor);
        } else {
            infoBadgePill.setBackground(roundBg(pillBgColor, Ui.dp(10)));
        }
        infoBadgeText.setText(badgeLabel);
        infoBadgeText.setTextColor(badgeTextColor);
        infoSub.setText(subText);
    }

    private void refreshCardStates() {
        for (int i = 0; i < cards.size(); i++) {
            updateCardVisual(i, cards.get(i));
        }
    }

    private void updateCardVisual(int index, CardHolder holder) {
        boolean isTuned = index == activeIndex && holder.entry.id.equals(tunedId);
        boolean isLive = isTuned && videoLive;
        int dotColor;
        String state;
        if (isLive) {
            dotColor = DOT_LIVE;
            state = "Live";
        } else if (isTuned) {
            dotColor = holder.entry.connected ? DOT_CONNECTED
                    : (holder.card.hasFocus() ? DOT_STANDBY_FOCUSED : DOT_STANDBY);
            state = "Active";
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

    private void showFullName(String label) {
        ui.removeCallbacks(hideFullName);
        fullName.animate().cancel();
        if (!fullscreen || TextUtils.isEmpty(label)) {
            fullName.setVisibility(View.GONE);
            return;
        }
        fullName.setText(label);
        fullName.setAlpha(1f);
        fullName.setVisibility(View.VISIBLE);
        ui.postDelayed(hideFullName, NAME_MS);
    }

    private void registerClock() {
        if (!clockRegistered) {
            IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
            tf.addAction(Intent.ACTION_TIME_CHANGED);
            tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            act.registerReceiver(clockTicks, tf);
            clockRegistered = true;
        }
        updateClock();
    }

    private void unregisterClock() {
        if (clockRegistered) {
            try {
                act.unregisterReceiver(clockTicks);
            } catch (IllegalArgumentException ignored) {
            }
            clockRegistered = false;
        }
    }

    private void updateClock() {
        if (clockView == null) return;
        int fmt = GlassConfig.clockFormat();
        CharSequence text;
        if (fmt == 1) text = DateFormat.format("h:mm a", new Date());
        else if (fmt == 2) text = DateFormat.format("H:mm", new Date());
        else text = DateFormat.format(DateFormat.is24HourFormat(act) ? "H:mm" : "h:mm a", new Date());
        clockView.setText(text);
    }

    // ---- Focus & scroll helpers ------------------------------------------------------------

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
        if (cards.isEmpty()) return;
        int idx = currentCardFocusIndex();
        View card = cards.get(idx).card;
        card.requestFocus();
        scrollCardIntoView(card);
    }

    private void scrollCardIntoView(final View card) {
        if (dockScroll == null || card == null) return;
        dockScroll.post(() -> {
            if (destroyed || !active) return;
            int scrollW = dockScroll.getWidth();
            if (scrollW <= 0) return;
            int pad = Ui.dp(24);
            int left = dockRow.getLeft() + card.getLeft();
            int right = dockRow.getLeft() + card.getRight();
            int curScroll = dockScroll.getScrollX();
            int target = curScroll;
            if (left - pad < curScroll) {
                target = Math.max(0, left - pad);
            } else if (right + pad > curScroll + scrollW) {
                target = right + pad - scrollW;
            }
            if (target != curScroll) {
                dockScroll.smoothScrollTo(target, 0);
            }
        });
    }

    // ---- Lookup & drawable helpers ---------------------------------------------------------

    private Inputs.Entry activeEntry() {
        return activeIndex >= 0 && activeIndex < entries.size() ? entries.get(activeIndex) : null;
    }

    private static int pickInitialIndex(List<Inputs.Entry> list) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).connected) return i;
        }
        return 0;
    }

    private void applyPillFrost(View pill) {
        if (destroyed || pill == null || dockFrost == null || dockFrost.isRecycled()) return;
        Drawable oldBg = pill.getBackground();
        float r = Ui.dp(ControlBar.HEIGHT / 2f);
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : dockFrost;
        GlassOptics pillOptics = GlassOptics.clearPill(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        int washTop = GlassConfig.lighterMode() ? 0xD90A0A0C : GlassConfig.pillWashTop(cl);
        int washBottom = GlassConfig.lighterMode() ? 0xE60A0A0C : GlassConfig.pillWashBottom(cl);
        FrostDrawable fd = new FrostDrawable(pill, snap, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), pillOptics);
        if (snap != null) {
            fd.bakeRefractionAsync(snap, pillOptics);
        }
        pill.setBackground(fd);
        if (oldBg instanceof FrostDrawable) {
            ((FrostDrawable) oldBg).releaseRefracted();
        }
    }

    private void applyInfoCardFrost() {
        if (destroyed || infoCard == null || dockFrost == null || dockFrost.isRecycled()) return;
        Drawable oldBg = infoCard.getBackground();
        float r = Ui.dp(18);
        int cl = GlassConfig.clarity();
        Bitmap snap = GlassConfig.lighterMode() ? null : dockFrost;
        GlassOptics cardOptics = GlassOptics.popover(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        int washTop = GlassConfig.panelWashTop(cl);
        int washBottom = GlassConfig.panelWashBottom(cl);
        FrostDrawable fd = new FrostDrawable(infoCard, snap, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), cardOptics);
        if (snap != null) {
            fd.bakeRefractionAsync(snap, cardOptics);
        }
        infoCard.setBackground(fd);
        if (oldBg instanceof FrostDrawable) {
            ((FrostDrawable) oldBg).releaseRefracted();
        }
    }

    private void scheduleDockGlassBake() {
        if (destroyed || dockGlass == null || dockFrost == null || dockFrost.isRecycled()) return;
        if (!GlassConfig.refract() || GlassConfig.lighterMode()) return;
        final int w = dockGlass.getWidth();
        final int h = dockGlass.getHeight();
        if (w <= 0 || h <= 0) return;

        final int gen = dockBakeGen.incrementAndGet();
        restingPosition(dockGlass, glassLoc);
        final int left = glassLoc[0];
        final int top = glassLoc[1];
        final float radius = dockGlass.radius;
        final Bitmap frostBmp = dockFrost;
        final int cl = GlassConfig.clarity();
        final boolean disp = GlassConfig.dispersion();
        final boolean mirror = GlassConfig.rimMirror();

        LiquidGlass.EXECUTOR.execute(() -> {
            if (destroyed || gen != dockBakeGen.get() || frostBmp.isRecycled()) return;
            Bitmap baked = null;
            try {
                GlassOptics dockOptics = GlassOptics.dock(cl, disp, mirror);
                baked = LiquidGlass.bake(frostBmp, frostBmp, left, top, w, h, radius, dockOptics);
            } catch (RuntimeException ignored) {
                if (baked != null && !baked.isRecycled()) baked.recycle();
                return;
            }
            final Bitmap result = baked;
            if (result == null) return;
            ui.post(() -> {
                if (destroyed || gen != dockBakeGen.get() || dockGlass == null) {
                    if (!result.isRecycled()) result.recycle();
                    return;
                }
                dockRefracted = result;
                dockGlass.setRefracted(result);
                dockGlass.refreshGlass();
            });
        });
    }

    private static void releaseFrostBackground(View v) {
        if (v == null) return;
        Drawable bg = v.getBackground();
        v.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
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

    private TextView makeText(float sp, int weight, int color) {
        TextView v = new TextView(act);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTypeface(Ui.font(weight));
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        return v;
    }

    private static GradientDrawable dockBackdropDrawable(float radiusPx) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x58121622, 0x720D111B});
        d.setCornerRadius(radiusPx);
        return d;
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
