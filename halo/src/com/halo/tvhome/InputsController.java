package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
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
 * Home's wallpaper, minimalist frosted bottom HDMI dock bar, seamless fullscreen mode, and
 * in-HDMI quick switcher with zero Activity switch or black flash.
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
    private static final long PREVIEW_DEBOUNCE_MS = 320L;
    private static final long LIVE_SWITCH_VEIL_MS = 260L;

    private static final String FAILED = "Could not open input";
    private static final String NO_SIGNAL = "No signal";
    private static final int LIVE_BAR_COLOR = 0xFF181C26;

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
    private int tuneAttempts;
    private boolean videoLive;
    private boolean previewVeiled;
    private String lastErrorText;
    private boolean clockRegistered;

    private TvView tvView;
    private FrameLayout overlayRoot;

    private FrameLayout topChrome;
    private LinearLayout topRightPill;
    private TextView clockView;

    private TextView fullStatus;
    private TextView fullName;

    private LinearLayout dockSection;
    private TextView quickHint;
    private FrameLayout dockWrap;
    private FrostDock dockGlass;
    private HorizontalScrollView dockScroll;
    private LinearLayout dockRow;

    private Bitmap dockFrost;
    /** Average colour of the bar behind the cards; dark until the wallpaper frost arrives. */
    private int barColor = 0xFF000000;
    private boolean liveGlass;
    private boolean clockDarkText;
    private Bitmap dockRefracted;
    private int dockRefrW, dockRefrH, dockRefrL, dockRefrT;
    private float dockRefrR;
    private final AtomicInteger dockBakeGen = new AtomicInteger();
    private int lastDockW, lastDockH;
    private int lastRightW, lastRightH;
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
            if (pending) return;
            if (fullscreen && videoLive) {
                ui.removeCallbacks(noSignalTask);
                ui.postDelayed(noSignalTask, 1200L);
            } else {
                onSignalState(NO_SIGNAL);
            }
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
        if (refracted == null) {
            dockRefrW = dockRefrH = dockRefrL = dockRefrT = 0;
            dockRefrR = 0f;
        }
        if (dockGlass != null) {
            dockGlass.setFrost(dockFrost);
            if (refracted != null && dockRefrW > 0 && dockRefrH > 0) {
                dockGlass.setRefracted(refracted, dockRefrW, dockRefrH, dockRefrR);
            } else {
                dockGlass.setRefracted(null);
            }
            dockGlass.refreshGlass();
        }
        if (dockFrost != null && !dockFrost.isRecycled()) {
            applyPillFrost(topRightPill);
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
        previewVeiled = false;
        lastErrorText = null;
        tunedId = null;

        ensureTvView();
        populateDockCards();
        liveGlass = false;
        if (dockGlass != null) {
            dockGlass.setLiveVideo(false);
            dockGlass.post(() -> {
                if (!destroyed && active) {
                    retintCards();
                    scheduleDockGlassBake();
                }
            });
        }
        applyPillFrost(topRightPill);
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
        setLiveGlass(false);
        host.onLiveVideoChanged(false);

        animatePreviewIn();

        Inputs.Entry initial = entries.get(initialIndex);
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
        liveGlass = false;
        dockBakeGen.incrementAndGet();
        exitImmediate();
        ui.removeCallbacksAndMessages(null);
        releaseFrostBackground(topRightPill);
        if (dockGlass != null) {
            dockGlass.setFrost(null);
            dockGlass.clearRefracted();
        }
        dockFrost = null;
        dockRefracted = null;
        dockRefrW = dockRefrH = dockRefrL = dockRefrT = 0;
        dockRefrR = 0f;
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
                    int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                    int next = cur + dir;
                    if (next >= 0 && next < cards.size()) {
                        if (fx != null) fx.focus();
                        if (cur >= 0 && cur < cards.size()) {
                            cards.get(cur).card.tug(dir);
                        }
                        InputCard nextCard = cards.get(next).card;
                        nextCard.prepareArrival(dir);
                        nextCard.requestFocus();
                        scrollCardIntoView(nextCard);
                    } else {
                        if (fx != null) fx.edge();
                        if (cur >= 0 && cur < cards.size()) {
                            cards.get(cur).card.nudge(dir);
                        }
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
        buildDockSection();

        overlayLayer.addView(overlayRoot, new FrameLayout.LayoutParams(MATCH, MATCH));
    }

    private void buildTopChrome() {
        topChrome = new FrameLayout(act);
        topChrome.setClipChildren(false);
        topChrome.setClipToPadding(false);

        int pillH = Ui.dp(ControlBar.HEIGHT);
        float pillR = ControlBar.HEIGHT / 2f;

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

        topRightPill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastRightW || h != lastRightH)) {
                boolean resized = lastRightW > 0;
                lastRightW = w;
                lastRightH = h;
                if ((liveGlass || (dockFrost != null && !dockFrost.isRecycled()))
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

        dockGlass = new FrostDock(act);
        dockGlass.radius = Ui.dp(24);
        dockGlass.setTranslationZ(-Ui.dp(6));
        if (dockFrost != null) dockGlass.setFrost(dockFrost);
        if (dockRefracted != null && dockRefrW > 0 && dockRefrH > 0) {
            dockGlass.setRefracted(dockRefracted, dockRefrW, dockRefrH, dockRefrR);
        }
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
                scheduleDockGlassBake();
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
        int gap = Ui.dp(22);

        for (int i = 0; i < entries.size(); i++) {
            final int index = i;
            final Inputs.Entry entry = entries.get(i);

            InputCard card = new InputCard(act, entry);
            CardHolder holder = new CardHolder(card, entry);
            cards.add(holder);

            card.setOnFocusChangeListener((v, f) -> onCardFocusChanged(index, f));
            card.setOnClickListener(v -> onCardClicked(index));

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cardW, cardH);
            if (i < entries.size() - 1) clp.rightMargin = gap;
            dockRow.addView(card, clp);
        }
    }

    // ---- Focus, click & tuning -------------------------------------------------------------

    private void onCardFocusChanged(int index, boolean focused) {
        if (!active || exiting || index < 0 || index >= cards.size()) return;
        final CardHolder holder = cards.get(index);
        holder.card.setFocusedState(focused);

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
                previewVeiled = false;
                setLiveGlass(videoLive);
                host.onLiveVideoChanged(videoLive);
            } else {
                if (videoLive && !previewVeiled) {
                    previewVeiled = true;
                    setLiveGlass(false);
                    host.onLiveVideoChanged(false);
                }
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
                setLiveGlass(false);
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
        boolean needsVeilDelay = videoLive && !previewVeiled;
        tunedId = id;
        tuneAttempts = 0;
        videoLive = false;
        previewVeiled = false;
        lastErrorText = null;
        if (needsVeilDelay) {
            setLiveGlass(false);
            host.onLiveVideoChanged(false);
        }
        fullStatus.setVisibility(View.GONE);

        act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (tvView == null || id == null) {
            onSignalState(FAILED);
            return;
        }
        if (needsVeilDelay) {
            final int gen = sessionGen;
            final String nextId = id;
            previewTuneTask = () -> {
                if (destroyed || !active || exiting || gen != sessionGen || !nextId.equals(tunedId)) return;
                startTvTune(nextId);
            };
            ui.postDelayed(previewTuneTask, LIVE_SWITCH_VEIL_MS);
            return;
        }
        startTvTune(id);
    }

    private void startTvTune(String id) {
        if (tvView == null || id == null) {
            onSignalState(FAILED);
            return;
        }
        tuneAttempts++;
        tvView.setStreamVolume(1f);
        tvView.tune(id, TvContract.buildChannelUriForPassthroughInput(id));
        ui.postDelayed(noSignalTask, SIGNAL_MS);
    }

    private boolean retryTune(String id) {
        if (destroyed || !active || exiting || tvView == null || tuneAttempts >= 2) return false;
        tuneAttempts = 2;
        ui.removeCallbacks(noSignalTask);
        ui.postDelayed(() -> {
            if (destroyed || !active || exiting || !id.equals(tunedId) || tvView == null) return;
            tvView.setStreamVolume(1f);
            tvView.tune(id, TvContract.buildChannelUriForPassthroughInput(id));
            ui.postDelayed(noSignalTask, SIGNAL_MS);
        }, 350L);
        return true;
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
            previewVeiled = false;
            lastErrorText = null;
            act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            fullStatus.setVisibility(View.GONE);
            setLiveGlass(true);
            host.onLiveVideoChanged(true);
        } else {
            videoLive = false;
            previewVeiled = false;
            lastErrorText = text;
            act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setLiveGlass(false);
            host.onLiveVideoChanged(false);
            if (fullscreen) {
                fullStatus.setText(text);
                fullStatus.setVisibility(View.VISIBLE);
            } else {
                fullStatus.setVisibility(View.GONE);
            }
        }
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

        dockSection.animate().cancel();
        dockSection.setVisibility(View.VISIBLE);
        dockSection.setAlpha(0f);
        dockSection.setTranslationY(Ui.dp(38));
        dockSection.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(380)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> {
                    dockSection.setAlpha(Math.max(0f, Math.min(1f, dockSection.getAlpha())));
                    dockGlass.invalidate();
                })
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
                .setUpdateListener(a -> {
                    dockSection.setAlpha(Math.max(0f, Math.min(1f, dockSection.getAlpha())));
                    dockGlass.invalidate();
                })
                .withEndAction(() -> {
                    if (fullscreen && !quickSwitcherOpen) {
                        dockSection.setVisibility(View.GONE);
                        quickHint.setVisibility(View.GONE);
                    }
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
            setLiveGlass(false);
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

        dockSection.animate().cancel();
        dockSection.setVisibility(View.VISIBLE);
        dockSection.setAlpha(0f);
        dockSection.setTranslationY(Ui.dp(34));
        dockSection.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(360)
                .setInterpolator(Spring.LIQUID_OPEN)
                .setUpdateListener(a -> {
                    dockSection.setAlpha(Math.max(0f, Math.min(1f, dockSection.getAlpha())));
                    dockGlass.invalidate();
                })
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
                    .setUpdateListener(a -> {
                        dockSection.setAlpha(Math.max(0f, Math.min(1f, dockSection.getAlpha())));
                        dockGlass.invalidate();
                    })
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
                    .setUpdateListener(a -> {
                        dockSection.setAlpha(Math.max(0f, Math.min(1f, dockSection.getAlpha())));
                        dockGlass.invalidate();
                    })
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

        dockSection.animate().cancel();
        if (dockSection.getVisibility() == View.VISIBLE) {
            dockSection.animate().alpha(0f).translationY(Ui.dp(44)).setDuration(260)
                    .setInterpolator(Spring.LIQUID_CLOSE)
                    .setUpdateListener(a -> {
                        dockSection.setAlpha(Math.max(0f, Math.min(1f, dockSection.getAlpha())));
                        dockGlass.invalidate();
                    })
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
        dockSection.animate().cancel();
        fullName.animate().cancel();

        overlayRoot.setVisibility(View.GONE);
        dockSection.setVisibility(View.GONE);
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
        previewVeiled = false;
        lastErrorText = null;
        for (CardHolder h : cards) h.card.cancelAnim();

        liveGlass = false;
        if (dockGlass != null) dockGlass.setLiveVideo(false);
        host.onLiveVideoChanged(false);
        host.onInputsModeChanged(false, false);
    }

    @SuppressWarnings("deprecation")
    private void abandonAudioFocus() {
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.abandonAudioFocus(audioFocus);
    }

    // ---- Visual state updates --------------------------------------------------------------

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
            int contentW = dockRow.getWidth() + dockScroll.getPaddingLeft() + dockScroll.getPaddingRight();
            int maxScroll = Math.max(0, contentW - scrollW);
            if (maxScroll <= 0) return;
            int pad = Ui.dp(24);
            int left = dockRow.getLeft() + card.getLeft();
            int right = dockRow.getLeft() + card.getRight();
            int curScroll = dockScroll.getScrollX();
            int target = curScroll;
            if (left - pad < curScroll) {
                target = Math.max(0, left - pad);
            } else if (right + pad > curScroll + scrollW) {
                target = Math.min(maxScroll, right + pad - scrollW);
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

    private void setLiveGlass(boolean live) {
        if (destroyed) return;
        boolean changed = (liveGlass != live);
        liveGlass = live;
        if (dockGlass != null) dockGlass.setLiveVideo(live);
        if (changed) {
            applyPillFrost(topRightPill);
            retintCards();
        }
    }

    private void applyPillFrost(View pill) {
        if (destroyed || pill == null) return;
        if (!liveGlass && (dockFrost == null || dockFrost.isRecycled())) return;
        Drawable oldBg = pill.getBackground();
        float r = Ui.dp(ControlBar.HEIGHT / 2f);
        int cl = GlassConfig.clarity();
        Bitmap snap = (liveGlass || GlassConfig.lighterMode()) ? null : dockFrost;
        GlassOptics pillOptics = GlassOptics.clearPill(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        int washTop;
        int washBottom;
        if (liveGlass) {
            washTop = GlassConfig.lighterMode() ? 0xC80C1018 : 0x52121620;
            washBottom = GlassConfig.lighterMode() ? 0xD80A0E16 : 0x620E121C;
        } else {
            washTop = GlassConfig.lighterMode() ? 0xD90A0A0C : GlassConfig.pillWashTop(cl);
            washBottom = GlassConfig.lighterMode() ? 0xE60A0A0C : GlassConfig.pillWashBottom(cl);
        }
        FrostDrawable fd = new FrostDrawable(pill, snap, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), pillOptics);
        if (snap != null) {
            fd.bakeRefractionAsync(snap, pillOptics);
        }
        pill.setBackground(fd);
        if (oldBg instanceof FrostDrawable) {
            ((FrostDrawable) oldBg).releaseRefracted();
        }
        if (pill == topRightPill && clockView != null) {
            if (liveGlass || GlassConfig.lighterMode() || dockFrost == null || dockFrost.isRecycled()) {
                setClockDarkText(false);
            } else {
                android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
                int sw = dm.widthPixels;
                int sh = dm.heightPixels;
                int pl, pt, pw, ph;
                if (pill.getWidth() > 0 && pill.getHeight() > 0) {
                    restingPosition(pill, glassLoc);
                    pl = glassLoc[0];
                    pt = glassLoc[1];
                    pw = pill.getWidth();
                    ph = pill.getHeight();
                } else {
                    pl = sw - Ui.dp(100);
                    pt = Ui.dp(28);
                    pw = Ui.dp(72);
                    ph = Ui.dp(ControlBar.HEIGHT);
                }
                if (sw > 0 && sh > 0) {
                    float luma = Glass.regionLuma(dockFrost, pl, pt, pw, ph, sw, sh);
                    setClockDarkText(Glass.isLightBackdrop(luma, clockDarkText));
                }
            }
        }
    }

    private void setClockDarkText(boolean dark) {
        if (dark == clockDarkText) return;
        clockDarkText = dark;
        if (clockView != null) {
            clockView.setTextColor(dark ? 0xE6141418 : 0xF2FFFFFF);
        }
    }

    /** Matches the idle cards to the bar behind them; runs only when the frost or layout changes. */
    private void retintCards() {
        final int color;
        if (liveGlass) {
            color = LIVE_BAR_COLOR;
        } else {
            if (dockFrost == null || dockFrost.isRecycled() || dockGlass == null) return;
            int w = dockGlass.getWidth(), h = dockGlass.getHeight();
            if (w <= 0 || h <= 0) return;
            int[] p = new int[2];
            restingPosition(dockGlass, p);
            color = Glass.barColor(dockFrost, p[0], p[1], w, h);
        }
        if (color == barColor) return;
        barColor = color;
        for (CardHolder holder : cards) {
            holder.card.setBackground(Glass.clearCard(14, barColor));
            holder.card.jumpDrawablesToCurrentState();
        }
    }

    private void scheduleDockGlassBake() {
        if (destroyed || dockGlass == null || dockFrost == null || dockFrost.isRecycled()) return;
        retintCards();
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
                int[] p = new int[2];
                restingPosition(dockGlass, p);
                if (dockGlass.getWidth() != w || dockGlass.getHeight() != h
                        || Math.abs(dockGlass.radius - radius) > 0.75f
                        || p[0] != left || p[1] != top || dockFrost != frostBmp
                        || dockFrost == null || dockFrost.isRecycled()) {
                    if (!result.isRecycled()) result.recycle();
                    return;
                }
                dockRefracted = result;
                dockRefrW = w;
                dockRefrH = h;
                dockRefrL = left;
                dockRefrT = top;
                dockRefrR = radius;
                dockGlass.setRefracted(result, w, h, radius);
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

    private static int blendColor(int from, int to, float t) {
        float c = Math.max(0f, Math.min(1f, t));
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * c);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * c);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * c);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * c);
        return Color.argb(a, r, g, b);
    }

    /** tvOS-style input card using the same Liquid Glass surface as the rest of the launcher. */
    private final class InputCard extends LinearLayout {
        private static final int FG_IDLE = 0xFFFFFFFF;
        private static final int FG_FOCUSED = 0xFF101318;

        private final float radius = Ui.dp(14);
        private final ImageView icon;
        private final TextView label;
        private float glow;
        private ValueAnimator glowAnim;

        InputCard(Context c, Inputs.Entry entry) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
            setClipChildren(false);
            setClipToPadding(false);
            setFocusable(true);
            setClickable(true);
            setBackground(Glass.clearCard(14, barColor));
            setElevation(Ui.dp(6));
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    // Idle glass is translucent, so a shadow beneath it shows through as a dark
                    // inner box. Fade the shadow in with the opaque focus fill instead.
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
                    o.setAlpha(Math.max(0f, Math.min(1f, glow)));
                }
            });

            icon = new ImageView(c);
            icon.setImageResource(entry.type == TvInputInfo.TYPE_HDMI
                    ? R.drawable.ic_input_hdmi : R.drawable.ic_input_tv);
            icon.setImageTintList(ColorStateList.valueOf(FG_IDLE));
            addView(icon, new LayoutParams(Ui.dp(25), Ui.dp(25)));

            label = makeText(14f, 680, FG_IDLE);
            label.setText(entry.label);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            LayoutParams llp = new LayoutParams(MATCH, WRAP);
            llp.topMargin = Ui.dp(7);
            addView(label, llp);
        }

        void prepareArrival(int dir) {
            setTranslationX(-dir * Ui.dp(4));
        }

        void tug(int dir) {
            setTranslationX(dir * Ui.dp(4));
        }

        void nudge(int dir) {
            animate().cancel();
            animate().translationX(dir * Ui.dp(6)).setDuration(80).setInterpolator(AppTile.EASE)
                    .withEndAction(() -> animate().translationX(0f).setDuration(320)
                            .setInterpolator(new Spring(0.45f, 4f)).start())
                    .start();
        }

        void setFocusedState(boolean focused) {
            boolean light = GlassConfig.lighterMode();
            animate().cancel();
            animate()
                    .scaleX(focused ? 1.13f : 1f)
                    .scaleY(focused ? 1.13f : 1f)
                    .translationZ(focused ? Ui.dp(14) : 0f)
                    .translationX(0f)
                    .setDuration(light ? 140 : (focused ? 300 : 260))
                    .setInterpolator(Spring.FOCUS)
                    .start();

            if (glowAnim != null) glowAnim.cancel();
            glowAnim = ValueAnimator.ofFloat(glow, focused ? 1f : 0f);
            glowAnim.setDuration(light ? 100 : (focused ? 180 : 140));
            glowAnim.setInterpolator(AppTile.EASE);
            glowAnim.addUpdateListener(a -> {
                glow = (float) a.getAnimatedValue();
                invalidateOutline();
                int fg = blendColor(FG_IDLE, FG_FOCUSED, glow);
                icon.setImageTintList(ColorStateList.valueOf(fg));
                label.setTextColor(fg);
            });
            glowAnim.start();
        }

        void cancelAnim() {
            animate().cancel();
            if (glowAnim != null) {
                glowAnim.cancel();
                glowAnim = null;
            }
        }
    }

    private static final class CardHolder {
        final InputCard card;
        final Inputs.Entry entry;

        CardHolder(InputCard card, Inputs.Entry entry) {
            this.card = card;
            this.entry = entry;
        }
    }
}
