package com.halo.tvhome;

import android.app.Activity;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

public class HomeActivity extends Activity
        implements ControlBar.Host, Sidebar.Host, NowPlayingCard.Listener, SpotlightOverlay.Host {
    static boolean inFront;
    private static volatile HomeActivity current;

    private SharedPreferences prefs;
    private SoundFx fx;
    private AppRepo repo;
    private final List<AppEntry> apps = new ArrayList<>();
    private final Map<String, AppTile> tiles = new HashMap<>();

    private FrameLayout root, content, tvLayer, inputsOverlay;
    /** Sharp-ish wallpaper underneath; the frosted, dimmed copy on top fades in over the grid. */
    private ImageView bgSharp, bgFade, bgFrost;
    private VideoBackdrop videoBg;
    private File activeVideo;
    private File syncedVideoFile;
    private boolean syncedVideoPlaying;
    /** Now-playing artwork backdrop, between the wallpaper and the frost. */
    private ImageView bgArt;
    private Bitmap wallpaperDock;
    private Bitmap glassSharp;
    private Bitmap cachedSnap;
    private boolean snapDirty = true;
    private boolean snapBuilding;
    private int snapVersion;
    private Bitmap pendingCrossfadeBmp;
    private Runnable pendingFrostFade;
    private Bitmap pendingFrostFadeBmp;
    private Bitmap overlayTransitionSnap;
    private boolean suppressVideoStopRebuild;
    private int lastDockL, lastDockT, lastDockW, lastDockH;
    private int lastWeatherW, lastWeatherH, lastBarW, lastBarH;
    private boolean barExpanded;
    private boolean weatherDarkText, barDarkText, labelsDarkText, npDarkText;
    private final int[] lumaLoc = new int[2];
    private final java.util.concurrent.atomic.AtomicInteger glassGen =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger wallGen =
            new java.util.concurrent.atomic.AtomicInteger();
    private String artKey;
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final long WALLPAPER_FADE_MS = 650L;
    private static final long GLASS_FADE_MS = 380L;
    private static final int LIVE_GLASS_W = 240, LIVE_GLASS_H = 135;
    private static final long LIVE_GLASS_INTERVAL_MS = 100L;
    private static final long LIVE_GLASS_KEY_PAUSE_MS = 80L;
    private static final int[] LIVE_BLUR_RADIUS = {4, 3, 2, 2, 1};
    private static final int[] LIVE_BLUR_PASSES = {3, 2, 2, 1, 1};
    private final java.util.concurrent.ExecutorService liveGlassWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "halo-live-glass");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
    private Bitmap liveFrontBuf, liveBackBuf;
    private boolean liveGlassRunning, liveGlassInFlight;
    private volatile int liveGlassGen;
    private TextView moveHint;
    private GridPanel grid;
    private NowPlayingCard nowPlaying;
    private ControlBar controlBar;
    private ClockScreen clockScreen;
    private int homeScreenMode;
    private LinearLayout topLeftRow, weather;
    private ImageView weatherIcon;
    private TextView weatherTemp;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private Splash splash;
    /** Once per process: the boot splash shows on the first HomeActivity after power-on. */
    private static boolean bootSplashShown;
    private final BroadcastReceiver screenPower = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (splash == null) return;
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) splash.cover();
            else if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) splash.show(Splash.WAKE_HOLD_MS);
        }
    };
    private final Runnable weatherTick = new Runnable() {
        @Override
        public void run() {
            refreshWeather();
            ui.postDelayed(this, Weather.intervalMinutes(HomeActivity.this) * 60 * 1000L);
        }
    };
    private static final int PANEL_WIFI = 10, PANEL_DISPLAY = 11;
    private boolean ccSubPanel;
    private Dropdown dropdown;
    private Sidebar sidebar;
    private SpotlightOverlay spotlight;
    private MenuOverlay menu;
    private AppMenu appMenu;
    private WeatherPanel weatherPanel;
    private HomeSettings homeSettings;
    private WallpaperPicker wallpaperPicker;
    private AppStoreOverlay appStore;
    private IconPicker iconPicker;
    private InputsController inputs;
    private boolean inputsActive, inputsFullscreen, inputsLive;
    /** Package last opened from Halo: Android protects it as the "previous" app. */
    private String lastLaunched;

    private Bitmap wallpaper, wallpaperSoft;
    private int currentRow = -1;
    private AppTile focused, moving;
    private View sidebarReturn;
    private View spotlightReturn;
    private boolean dirty;
    private long ownLaunchAt;
    private int revealGen;
    private boolean awaitingReveal;
    private boolean revealAnimStaged;
    private boolean pendingReturnAnim;
    private android.view.ViewTreeObserver.OnDrawListener pendingRevealDraw;
    private Runnable pendingRevealFallback;
    private final int[] focusLoc = new int[2];
    private final int[] pillLoc = new int[2];
    private android.view.ViewTreeObserver.OnGlobalFocusChangeListener decorFocusListener;
    private android.view.ViewTreeObserver.OnGlobalFocusChangeListener rootFocusListener;

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Uri d = i.getData();
            if (d != null) repo.forget(d.getSchemeSpecificPart());
            if (hasWindowFocus()) reload(); else dirty = true;
        }
    };
    private final BroadcastReceiver ticks = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateClock();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        Ui.init(this);
        prefs = getSharedPreferences("halo", MODE_PRIVATE);
        GlassConfig.init(prefs);
        homeScreenMode = prefs.getInt("home_screen_mode", 0);
        fx = new SoundFx(this, prefs);
        repo = new AppRepo(this, prefs, Ui.dp(GridPanel.TILE_W * GridPanel.FOCUS_SCALE), Ui.dp(GridPanel.TILE_H * GridPanel.FOCUS_SCALE));
        buildViews();
        applyHomeScreenMode();
        if (!bootSplashShown) {
            bootSplashShown = true;
            splash.show(Splash.BOOT_HOLD_MS);
        }
        LiquidGlass.warmup();
        decorFocusListener = (oldFocus, newFocus) -> {
            if (oldFocus != null && newFocus != null && oldFocus != newFocus && fx != null) fx.focus();
        };
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(decorFocusListener);
        takeWallpaperExtra(getIntent());
        applyWallpaper(prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER));
        reload();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(ticks, tf);
        IntentFilter sf = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        sf.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenPower, sf);
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        clearPendingReveal();
        glassGen.incrementAndGet();
        stopLiveVideoGlass(false);
        ui.removeCallbacksAndMessages(null);
        pendingFrostFade = null;
        if (decorFocusListener != null) {
            android.view.View decor = getWindow() != null ? getWindow().getDecorView() : null;
            if (decor != null) {
                android.view.ViewTreeObserver vto = decor.getViewTreeObserver();
                if (vto.isAlive()) vto.removeOnGlobalFocusChangeListener(decorFocusListener);
            }
            decorFocusListener = null;
        }
        if (root != null && rootFocusListener != null) {
            android.view.ViewTreeObserver vto = root.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnGlobalFocusChangeListener(rootFocusListener);
            rootFocusListener = null;
        }
        unregisterReceiver(packages);
        unregisterReceiver(ticks);
        unregisterReceiver(screenPower);
        if (splash != null) splash.hideNow();
        if (fx != null) fx.release();
        if (appStore != null) appStore.release();
        if (wallpaperPicker != null) wallpaperPicker.release();
        if (iconPicker != null) iconPicker.stopServer();
        if (videoBg != null) videoBg.pause();
        if (inputs != null) inputs.onDestroy();
        if (grid != null && grid.dock != null) {
            grid.dock.setFrost(null);
            grid.dock.clearRefracted();
        }
        releaseFrostBackground(weather);
        releaseFrostBackground(controlBar);
        if (bgSharp != null) {
            bgSharp.animate().cancel();
            bgSharp.setImageDrawable(null);
        }
        if (bgFade != null) {
            bgFade.animate().cancel();
            bgFade.setImageDrawable(null);
        }
        if (bgFrost != null) {
            bgFrost.animate().cancel();
            bgFrost.setImageDrawable(null);
        }
        if (bgArt != null) {
            bgArt.animate().cancel();
            bgArt.setImageDrawable(null);
        }
        final Bitmap w = wallpaper;
        final Bitmap ws = wallpaperSoft;
        final Bitmap wd = wallpaperDock;
        final Bitmap pc = pendingCrossfadeBmp;
        final Bitmap pff = pendingFrostFadeBmp;
        final Bitmap ots = overlayTransitionSnap;
        final Bitmap lf = liveFrontBuf;
        final Bitmap lb = liveBackBuf;
        final List<Bitmap> artBmps = new ArrayList<>();
        for (Bitmap[] pair : artCache.values()) {
            if (pair == null) continue;
            for (Bitmap b : pair) if (b != null) artBmps.add(b);
        }
        artCache.clear();
        if (clockScreen != null) clockScreen.cancelBackdrop();
        wallpaper = null;
        wallpaperSoft = null;
        wallpaperDock = null;
        pendingCrossfadeBmp = null;
        pendingFrostFadeBmp = null;
        overlayTransitionSnap = null;
        liveFrontBuf = null;
        liveBackBuf = null;
        glassSharp = null;
        if (cachedSnap != null && !cachedSnap.isRecycled()) cachedSnap.recycle();
        cachedSnap = null;
        FrostDrawable.clearBakedCache();
        if (!liveGlassWorker.isShutdown()) {
            try {
                liveGlassWorker.execute(() -> recycleNow(lf, lb));
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                recycleNow(lf, lb);
            }
            liveGlassWorker.shutdown();
        } else {
            recycleNow(lf, lb);
        }
        if (!worker.isShutdown()) {
            try {
                worker.execute(() -> {
                    recycleNow(w, ws, wd, pc, pff, ots);
                    for (Bitmap b : artBmps) recycleNow(b);
                    LiquidGlass.releaseGl();
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                recycleNow(w, ws, wd, pc, pff, ots);
                for (Bitmap b : artBmps) recycleNow(b);
                LiquidGlass.releaseGl();
            }
            worker.shutdown();
        } else {
            recycleNow(w, ws, wd, pc, pff, ots);
            for (Bitmap b : artBmps) recycleNow(b);
            LiquidGlass.releaseGl();
        }
        super.onDestroy();
    }

    @Override
    protected void onStart() {
        super.onStart();
        nowPlaying.start();
        ui.post(weatherTick);
        scheduleRotation();
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(weatherTick);
        ui.removeCallbacks(rotateTick);
        nowPlaying.stop();
        if (inputs != null) inputs.onStop();
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
        Guard.arrived(this);
        Filter.wake(this);
        updateClock();
        controlBar.setInitial(profileName().substring(0, 1).toUpperCase());
        applyHomeScreenMode();
        if (inputsActive && (inputs == null || !inputs.isActive())) {
            restoreHomeFromInputsImmediate();
        }
        if (dirty) reload();
        syncVideo();
        ensureBackdropVisible();
        markSnapDirty();
        // Volume HUD glass over other apps needs a capture token; fetched silently, once.
        ui.postDelayed(() -> { if (inFront) ScreenGrab.ensure(this); }, 1200L);
        boolean animate = pendingReturnAnim || Guard.isCovering();
        pendingReturnAnim = false;
        scheduleHomeReveal(animate);
        if (root != null) {
            root.postOnAnimation(() -> {
                if (inFront && !anyOverlayOpen() && getCurrentFocus() == null) focusFirst();
            });
        }
    }

    @Override
    protected void onPause() {
        inFront = false;
        revealGen++;
        awaitingReveal = false;
        clearPendingReveal();
        if (revealAnimStaged) restoreStagedReturnViews();
        stopLiveVideoGlass(false);
        if (videoBg != null) videoBg.pause();
        if (appStore != null) appStore.stopServer();
        if (iconPicker != null) iconPicker.stopServer();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && awaitingReveal && inFront && root != null) {
            final int gen = revealGen;
            root.postOnAnimation(() -> {
                if (gen == revealGen && inFront) commitHomeReveal(gen);
            });
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        long dt = android.os.SystemClock.uptimeMillis() - ownLaunchAt;
        if (dt > 700L && !Guard.isPaused()) {
            Guard.preCover();
        }
    }

    @Override
    public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
        ownLaunchAt = android.os.SystemClock.uptimeMillis();
        super.startActivityForResult(intent, requestCode, options);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if ((level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL)
                && !inFront && videoBg != null) {
            videoBg.pause();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (takeWallpaperExtra(intent)) applyWallpaper(prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER));
        resetHome(true);
    }

    /** Called by Guard when HOME is pressed while Halo Home is already in front. */
    static void pressHome() {
        HomeActivity a = current;
        if (a != null && !a.isFinishing() && !a.isDestroyed()) a.resetHome(false);
    }

    /** Closes every panel and returns to the top row, like tvOS when HOME is pressed at home. */
    private void resetHome(boolean reveal) {
        boolean hadOverlay = (inputs != null && inputs.isActive()) || anyOverlayOpen() || moving != null || currentRow > 0;
        if (inputs != null && inputs.isActive()) {
            restoreHomeFromInputsImmediate();
            inputs.exitImmediate();
        }
        menu.hide(false);
        appMenu.hide();
        weatherPanel.hide();
        dropdown.hide();
        sidebar.close();
        if (spotlight != null && spotlight.isOpen()) spotlight.close();
        homeSettings.close();
        if (wallpaperPicker != null) wallpaperPicker.close();
        if (appStore != null) appStore.close();
        if (iconPicker != null) iconPicker.close();
        if (wallpaperPicker != null && wallpaperPicker.isOpen()) wallpaperPicker.close();
        if (moving != null) endMove();
        setMainFocus(true);
        focusFirst();
        ensureBackdropVisible();
        if (!reveal) return;
        boolean animate = Guard.isCovering() || hadOverlay;
        if (inFront) {
            scheduleHomeReveal(animate);
        } else {
            pendingReturnAnim = animate;
        }
    }

    private void settleArtBackdrop() {
        settleArtBackdrop(inputsActive && (inputsLive || inputsFullscreen));
    }

    /**
     * Cancels backdrop animations and snaps bgArt/bgSharp to the canonical state implied by
     * artKey, so the layers never depend on animation end callbacks having run.
     */
    private void settleArtBackdrop(boolean covered) {
        if (bgArt == null || bgSharp == null) return;
        bgArt.animate().cancel();
        bgSharp.animate().cancel();
        boolean hasArt = artKey != null && bgArt.getDrawable() != null;
        if (artKey == null && bgArt.getDrawable() != null) bgArt.setImageDrawable(null);
        if (wallpaper != null) {
            android.graphics.drawable.Drawable d = bgSharp.getDrawable();
            if (!(d instanceof android.graphics.drawable.BitmapDrawable)
                    || ((android.graphics.drawable.BitmapDrawable) d).getBitmap() != wallpaper) {
                bgSharp.setImageBitmap(wallpaper);
            }
        }
        bgSharp.setVisibility(hasArt ? View.INVISIBLE : View.VISIBLE);
        bgArt.setVisibility(View.VISIBLE);
        bgArt.setAlpha(hasArt && !covered ? 1f : 0f);
        bgSharp.setAlpha(covered ? 0f : 1f);
    }

    private void ensureBackdropVisible() {
        if (inputsActive && (inputsLive || inputsFullscreen)) return;
        settleArtBackdrop();
        if (bgFrost != null && !inputsActive) {
            bgFrost.animate().cancel();
            bgFrost.setAlpha(currentRow > 0 ? 1f : 0f);
        }
    }

    private void clearPendingRevealDraw() {
        if (pendingRevealDraw != null) {
            if (root != null) {
                android.view.ViewTreeObserver vto = root.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnDrawListener(pendingRevealDraw);
                }
            }
            pendingRevealDraw = null;
        }
    }

    private void clearPendingReveal() {
        clearPendingRevealDraw();
        if (pendingRevealFallback != null) {
            ui.removeCallbacks(pendingRevealFallback);
            pendingRevealFallback = null;
        }
    }

    private void restoreStagedReturnViews() {
        if (content != null) content.animate().cancel();
        if (topLeftRow != null) topLeftRow.animate().cancel();
        if (controlBar != null) controlBar.animate().cancel();
        if (!inputsActive) {
            if (content != null) {
                content.setScaleX(1f);
                content.setScaleY(1f);
                content.setAlpha(1f);
                content.setTranslationY(contentRestY());
            }
            float topA = currentRow <= 0 ? 1f : 0f;
            float topY = currentRow <= 0 ? 0f : -Ui.dp(12);
            if (topLeftRow != null) {
                topLeftRow.setAlpha(topA);
                topLeftRow.setTranslationY(topY);
            }
            if (controlBar != null) {
                controlBar.setAlpha(topA);
                controlBar.setTranslationY(topY);
            }
        }
        revealAnimStaged = false;
    }

    private void stageHomeReturnAnim() {
        if (root == null || content == null || inputsActive) return;
        ensureBackdropVisible();
        content.animate().cancel();
        if (root.getWidth() > 0 && root.getHeight() > 0) {
            content.setPivotX(root.getWidth() * 0.5f);
            content.setPivotY(root.getHeight() * 0.52f);
        }
        content.setVisibility(View.VISIBLE);
        content.setScaleX(0.95f);
        content.setScaleY(0.95f);
        content.setAlpha(0f);
        content.setTranslationY(contentRestY() + Ui.dp(12));
        if (currentRow <= 0) {
            if (topLeftRow != null) {
                topLeftRow.animate().cancel();
                topLeftRow.setAlpha(0f);
                topLeftRow.setTranslationY(-Ui.dp(8));
            }
            if (controlBar != null) {
                controlBar.animate().cancel();
                controlBar.setAlpha(0f);
                controlBar.setTranslationY(-Ui.dp(8));
            }
        }
        revealAnimStaged = true;
    }

    private void scheduleHomeReveal(boolean animate) {
        clearPendingReveal();
        final int gen = ++revealGen;
        awaitingReveal = true;
        if (animate && !revealAnimStaged) stageHomeReturnAnim();
        if (root == null) {
            commitHomeReveal(gen);
            return;
        }
        pendingRevealDraw = () -> {
            if (gen != revealGen) return;
            root.post(() -> {
                if (gen != revealGen) return;
                clearPendingRevealDraw();
                root.postOnAnimation(() -> {
                    if (gen == revealGen && inFront && hasWindowFocus()) commitHomeReveal(gen);
                });
            });
        };
        root.getViewTreeObserver().addOnDrawListener(pendingRevealDraw);
        pendingRevealFallback = () -> {
            if (gen == revealGen && inFront && hasWindowFocus()) commitHomeReveal(gen);
        };
        ui.postDelayed(pendingRevealFallback, 160L);
        root.invalidate();
    }

    private void commitHomeReveal(int gen) {
        if (gen != revealGen || !awaitingReveal) return;
        awaitingReveal = false;
        clearPendingReveal();
        Guard.shown();
        if (revealAnimStaged) {
            revealAnimStaged = false;
            if (!inputsActive) {
                if (content != null) {
                    content.animate().scaleX(1f).scaleY(1f).alpha(1f).translationY(contentRestY())
                            .setDuration(300).setInterpolator(Spring.PANEL)
                            .setUpdateListener(a -> {
                                if (grid != null && grid.dock != null) grid.dock.invalidate();
                            }).start();
                }
                if (currentRow <= 0) {
                    if (topLeftRow != null) {
                        topLeftRow.animate().alpha(1f).translationY(0f)
                                .setDuration(260).setInterpolator(Spring.PANEL).start();
                    }
                    if (controlBar != null) {
                        controlBar.animate().alpha(1f).translationY(0f)
                                .setDuration(260).setInterpolator(Spring.PANEL).start();
                    }
                }
            }
        }
    }

    // ---- views ---------------------------------------------------------------------------

    private void buildViews() {
        root = new FrameLayout(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        getWindow().setFormat(android.graphics.PixelFormat.TRANSLUCENT);
        root.setClipChildren(false);

        tvLayer = new FrameLayout(this);
        root.addView(tvLayer, match());

        bgSharp = backdrop();
        bgFade = backdrop();
        bgFade.setVisibility(View.GONE);
        bgFade.setAlpha(0f);
        videoBg = new VideoBackdrop(this);
        videoBg.setVisibility(View.GONE);
        videoBg.setListener(rendering -> {
            if (rendering) startLiveVideoGlass();
            else stopLiveVideoGlass(true);
        });
        root.addView(videoBg, match());
        bgArt = backdrop();
        bgArt.setAlpha(0f);
        bgFrost = backdrop();
        bgFrost.setColorFilter(new android.graphics.PorterDuffColorFilter(0x59000000,
                android.graphics.PorterDuff.Mode.SRC_ATOP));
        bgFrost.setAlpha(0f);


        // Clock mode: above the wallpaper, below the grid and dock.
        clockScreen = new ClockScreen(this);
        root.addView(clockScreen, match());
        clockScreen.setVisibility(View.GONE);
        clockScreen.setDate(dateText());
        clockScreen.setTime(bigClockText());

        content = new FrameLayout(this);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        root.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        nowPlaying = new NowPlayingCard(this, this);
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // Artwork lines up with the first dock icon, and sits the dock's own 19dp inner gap above it.
        float screenDp = getResources().getDisplayMetrics().widthPixels / Ui.density;
        nlp.leftMargin = Ui.dp(GridPanel.firstIconLeftDp(screenDp));
        nlp.topMargin = Ui.dp(GridPanel.DOCK_TOP_DP - 19 - NowPlayingCard.ART);
        content.addView(nowPlaying, nlp);

        grid = new GridPanel(this);
        content.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        grid.dock.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            int w = right - left, h = bottom - top;
            if (w > 0 && h > 0 && (left != lastDockL || top != lastDockT || w != lastDockW || h != lastDockH)) {
                rebuildGlass();
            }
        });

        controlBar = new ControlBar(this, this);
        controlBar.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            int w = right - left, h = bottom - top;
            if (w > 0 && h > 0 && isBarAtRest() && (w != lastBarW || h != lastBarH)) {
                rebuildGlass();
            }
        });
        controlBar.setInitial(profileName().substring(0, 1).toUpperCase());
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        clp.topMargin = Ui.dp(28);
        clp.rightMargin = Ui.dp(28);
        root.addView(controlBar, clp);
        nowPlaying.setUpTarget(controlBar.buttons[ControlBar.PROFILE]);

        // Top-left weather pill at 28dp from top-left.
        topLeftRow = new LinearLayout(this);
        topLeftRow.setOrientation(LinearLayout.HORIZONTAL);
        topLeftRow.setGravity(Gravity.CENTER_VERTICAL);
        topLeftRow.setClipChildren(false);
        topLeftRow.setClipToPadding(false);

        // Weather, top left, level with the capsule: icon, temperature, conditions.
        // A glass pill matching the top-right capsule: just the conditions icon and temperature.
        weather = new LinearLayout(this);
        weather.setGravity(Gravity.CENTER_VERTICAL);
        weather.setPadding(Ui.dp(11), 0, Ui.dp(13), 0);
        weatherIcon = new ImageView(this);
        weatherIcon.setImageTintList(android.content.res.ColorStateList.valueOf(0xF2FFFFFF));
        weather.addView(weatherIcon, new LinearLayout.LayoutParams(Ui.dp(14), Ui.dp(14)));
        weatherTemp = new TextView(this);
        weatherTemp.setTextSize(15);
        weatherTemp.setTypeface(Ui.font(640));
        weatherTemp.setTextColor(0xF2FFFFFF);
        weatherTemp.setTextSize(12.5f);
        weatherTemp.setIncludeFontPadding(false);
        LinearLayout.LayoutParams wt = new LinearLayout.LayoutParams(-2, -2);
        wt.leftMargin = Ui.dp(6);
        weather.addView(weatherTemp, wt);
        weather.setVisibility(View.GONE);
        // Selectable: lifts with a lit-glass highlight; OK opens the forecast.
        weather.setFocusable(true);
        android.graphics.drawable.StateListDrawable wf = new android.graphics.drawable.StateListDrawable();
        wf.addState(new int[] {android.R.attr.state_focused}, Glass.glassLit(ControlBar.HEIGHT / 2f));
        wf.setEnterFadeDuration(120);
        wf.setExitFadeDuration(120);
        weather.setForeground(wf);
        weather.setOnFocusChangeListener((v, f) -> v.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f)
                .setDuration(300).setInterpolator(Spring.FOCUS).start());
        weather.setOnClickListener(v -> openWeather());
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(ControlBar.HEIGHT));
        topLeftRow.addView(weather, wlp);
        weather.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            int w = right - left, h = bottom - top;
            if (w > 0 && h > 0 && (w != lastWeatherW || h != lastWeatherH)) {
                rebuildGlass();
            }
        });

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tlp.topMargin = Ui.dp(28);
        tlp.leftMargin = Ui.dp(28);
        root.addView(topLeftRow, tlp);
        showWeather(Weather.cached(this));

        moveHint = new TextView(this);
        moveHint.setTextSize(15);
        moveHint.setTypeface(Ui.font(560));
        moveHint.setTextColor(0xFFFFFFFF);
        moveHint.setText("Use arrows to move  ·  Press OK when done");
        moveHint.setBackground(Glass.panel(20, 0xB32C2C2E));
        moveHint.setPadding(Ui.dp(20), Ui.dp(10), Ui.dp(20), Ui.dp(10));
        moveHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        mlp.topMargin = Ui.dp(28);
        root.addView(moveHint, mlp);

        inputsOverlay = new FrameLayout(this);
        inputsOverlay.setClipChildren(false);
        inputsOverlay.setClipToPadding(false);
        root.addView(inputsOverlay, match());
        inputs = new InputsController(this, tvLayer, inputsOverlay, fx, inputsHost);

        dropdown = new Dropdown(this);
        root.addView(dropdown, match());
        sidebar = new Sidebar(this, this);
        root.addView(sidebar, match());
        spotlight = new SpotlightOverlay(this, this);
        root.addView(spotlight, match());
        menu = new MenuOverlay(this);
        root.addView(menu, match());
        appMenu = new AppMenu(this);
        root.addView(appMenu, match());
        weatherPanel = new WeatherPanel(this);
        root.addView(weatherPanel, match());
        homeSettings = new HomeSettings(this, new HomeSettings.Host() {
            @Override public void onSettingsClosed() {
                if (snapDirty) scheduleSnapRefresh();
                if (appStore != null && appStore.isOpen()) return;
                setMainFocus(true);
                focusFirst();
            }
            @Override public void onGlassChanged() {
                FrostDrawable.clearBakedCache();
                rebuildGlass();
                for (AppTile t : tiles.values()) t.refreshGlassStyle();
                refreshOpenOverlayBackdrops();
                if (GlassConfig.lighterMode()) stopLiveVideoGlass(true);
                else if (videoBg != null && videoBg.isRendering()) startLiveVideoGlass();
                updateAdaptiveContrast(videoBg != null && videoBg.isRendering() && liveFrontBuf != null && !liveFrontBuf.isRecycled() ? liveFrontBuf : wallpaper);
            }
            @Override public void onWallpaperSelected(String name) {
                applyWallpaperAsync(name);
            }
            @Override public void openWallpaperPicker() {
                HomeActivity.this.openWallpaperPicker();
            }
            @Override public void onRotationChanged() {
                scheduleRotation();
            }
            @Override public void onClockFormatChanged() {
                updateClock();
            }
            @Override public void onHomeScreenModeChanged() {
                homeScreenMode = prefs.getInt("home_screen_mode", 0);
                applyHomeScreenMode();
            }
            @Override public void onWeatherSettingsChanged(boolean refetch) {
                applyWeatherSettings(refetch);
            }
            @Override public void onAppsChanged() {
                reload();
            }
            @Override public void openAppStore() {
                HomeActivity.this.openAppStore();
            }
            @Override public void onProfileNameChanged() {
                controlBar.setInitial(profileName().substring(0, 1).toUpperCase());
            }
            @Override public void onRestartHome() {
                finish();
                startActivity(getIntent());
            }
            @Override public void onResetAllSettings() {
                resetAllSettings();
            }
        }, repo, fx, prefs);
        root.addView(homeSettings, match());

        wallpaperPicker = new WallpaperPicker(this, prefs, new WallpaperPicker.Host() {
            @Override public void onWallpaperSelected(String name) {
                applyWallpaperAsync(name);
            }
            @Override public void onWallpaperPickerClosed() {
                if (snapDirty) scheduleSnapRefresh();
                if (homeSettings.isOpen()) {
                    homeSettings.updateWallpaperSummary();
                    homeSettings.focusWallpaperRow();
                } else {
                    setMainFocus(true);
                    if (focused != null && focused.getParent() != null) focused.requestFocus();
                    else focusFirst();
                }
            }
        });
        root.addView(wallpaperPicker, match());

        appStore = new AppStoreOverlay(this, new AppStoreOverlay.Host() {
            @Override public void onAppStoreClosed() {
                setMainFocus(true);
                if (focused != null && focused.getParent() != null) focused.requestFocus();
                else focusFirst();
            }
            @Override public void onAppsChanged() {
                reload();
            }
        }, repo);
        root.addView(appStore, match());

        iconPicker = new IconPicker(this, new IconPicker.Host() {
            @Override public void onIconPickerClosed() {
                setMainFocus(true);
                if (focused != null && focused.getParent() != null) focused.requestFocus();
                else focusFirst();
            }
            @Override public void onIconChanged(String pkg) {
                repo.forget(pkg);
                reload();
            }
        }, repo);
        root.addView(iconPicker, match());

        rootFocusListener = (oldV, newV) -> {
            boolean inBar = newV != null && (isInside(newV, controlBar) || dropdown.isOpen());
            if (inBar) {
                refreshCapsule();
            }
            boolean wasExpanded = barExpanded;
            barExpanded = inBar;
            controlBar.setExpanded(inBar);
            if (wasExpanded && !inBar) {
                // With the Control Center pinned the bar's width does not change on collapse, so the
                // layout listener never fires; bring the lens back once the collapse has settled.
                ui.postDelayed(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    if (isBarAtRest() && lastBarW == 0) rebuildGlass();
                }, 320);
            }
            if (newV instanceof AppTile) onTileFocused((AppTile) newV);
            else if (newV != null && (isInside(newV, nowPlaying) || isInside(newV, controlBar) || isInside(newV, topLeftRow))) setRow(0);
            updateGlassFocusLight(newV);
        };
        root.getViewTreeObserver().addOnGlobalFocusChangeListener(rootFocusListener);
        splash = new Splash(this);
        root.addView(splash, match());
        setContentView(root);
    }

    private void updateGlassFocusLight(View newFocus) {
        if (newFocus == null) {
            if (grid != null && grid.dock != null) grid.dock.clearFocusLight();
            return;
        }
        newFocus.getLocationOnScreen(focusLoc);
        float fx = focusLoc[0] + newFocus.getWidth() * 0.5f * newFocus.getScaleX();
        float fy = focusLoc[1] + newFocus.getHeight() * 0.5f * newFocus.getScaleY();
        if (grid != null && grid.dock != null) {
            if (grid.isDockTile(newFocus)) grid.dock.setFocusLight(fx, fy);
            else grid.dock.clearFocusLight();
        }
        aimPillLight(weather, fx, fy);
        aimPillLight(controlBar, fx, fy);
    }

    private void aimPillLight(View pill, float fx, float fy) {
        if (pill == null || pill.getWidth() <= 0 || pill.getHeight() <= 0) return;
        android.graphics.drawable.Drawable bg = pill.getBackground();
        if (!(bg instanceof FrostDrawable)) return;
        pill.getLocationOnScreen(pillLoc);
        float px = pillLoc[0] + pill.getWidth() * 0.5f * pill.getScaleX();
        float py = pillLoc[1] + pill.getHeight() * 0.5f * pill.getScaleY();
        float dx = fx - px;
        float dy = fy - py;
        float len = (float) Math.hypot(dx, dy);
        if (len > 1e-4f) {
            ((FrostDrawable) bg).setLightDirection(dx / len, dy / len, 0.72f);
        } else {
            ((FrostDrawable) bg).setLightDirection(0f, 0f, 0f);
        }
    }

    private static boolean isInside(View v, View parent) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) if (p == parent) return true;
        return false;
    }

    private ImageView backdrop() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(v, match());
        return v;
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private boolean isBarAtRest() {
        return !barExpanded && !dropdown.isOpen() && controlBar.isAtRest();
    }

    /**
     * One glass for the dock and both top pills: the same frosted backdrop, tint and sheen,
     * with baked crystal pill lenses when available.
     */
    private void setGlass(Bitmap frost) {
        setGlass(frost, null, null, null);
    }

    private void setGlass(Bitmap frost, Bitmap weatherLens, Bitmap barLens, GlassOptics pillOptics) {
        grid.dock.setFrost(frost);
        // The top pills are Apple's *clear* glass: the backdrop shows through almost unchanged
        // (a whisper of darkening), with a bright rim catching the light.
        Bitmap sharp = wallpaper;
        if (artKey != null && bgArt.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) {
            sharp = ((android.graphics.drawable.BitmapDrawable) bgArt.getDrawable()).getBitmap();
        }
        glassSharp = sharp;
        float r = Ui.dp(ControlBar.HEIGHT / 2f);
        int bgAlpha = controlBar.getBackground() != null ? controlBar.getBackground().getAlpha() : 255;
        int cl = GlassConfig.clarity();
        GlassOptics optics = pillOptics != null
                ? pillOptics
                : GlassOptics.clearPill(cl, GlassConfig.dispersion(), GlassConfig.rimMirror());
        int washTop = GlassConfig.lighterMode() ? 0xD90A0A0C : GlassConfig.pillWashTop(cl);
        int washBottom = GlassConfig.lighterMode() ? 0xE60A0A0C : GlassConfig.pillWashBottom(cl);
        android.graphics.drawable.Drawable oldW = weather.getBackground();
        android.graphics.drawable.Drawable oldB = controlBar.getBackground();
        FrostDrawable wfd = new FrostDrawable(weather, sharp, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), optics);
        wfd.setRefracted(weatherLens);
        weather.setBackground(wfd);
        FrostDrawable bfd = new FrostDrawable(controlBar, sharp, r, washTop, washBottom,
                GlassConfig.rimTopLeft(cl), GlassConfig.rimMid(cl), GlassConfig.rimBottomRight(cl), optics);
        bfd.setRefracted(barLens);
        controlBar.setBackground(bfd);
        controlBar.getBackground().setAlpha(bgAlpha);
        if (oldW instanceof FrostDrawable) ((FrostDrawable) oldW).releaseRefracted();
        if (oldB instanceof FrostDrawable) ((FrostDrawable) oldB).releaseRefracted();
        View curFocus = getCurrentFocus();
        if (curFocus != null) {
            updateGlassFocusLight(curFocus);
        }
    }

    /** Adapts foreground text/icon contrast on glass pills and grid labels to the sampled backdrop luminance. */
    private void updateAdaptiveContrast(Bitmap sample) {
        if (root == null) return;
        int sw = root.getWidth(), sh = root.getHeight();
        if (sw <= 0 || sh <= 0) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            sw = dm.widthPixels;
            sh = dm.heightPixels;
        }
        if (sw <= 0 || sh <= 0) return;
        if (GlassConfig.lighterMode() || sample == null || sample.isRecycled()) {
            applyWeatherContrast(false);
            barDarkText = false;
            if (controlBar != null) controlBar.setDarkText(false);
            applyLabelsContrast(false);
            npDarkText = false;
            if (nowPlaying != null) nowPlaying.setDarkText(false);
            return;
        }

        int wl, wt, ww, wh;
        if (weather != null && weather.getWidth() > 0 && weather.getHeight() > 0) {
            screenPos(weather, lumaLoc);
            wl = lumaLoc[0];
            wt = lumaLoc[1];
            ww = weather.getWidth();
            wh = weather.getHeight();
        } else {
            wl = Ui.dp(28);
            wt = Ui.dp(28);
            ww = Ui.dp(88);
            wh = Ui.dp(ControlBar.HEIGHT);
        }
        float wLuma = Glass.regionLuma(sample, wl, wt, ww, wh, sw, sh);
        applyWeatherContrast(Glass.isLightBackdrop(wLuma, weatherDarkText));

        int bl, bt, bw, bh;
        if (controlBar != null && controlBar.getWidth() > 0 && controlBar.getHeight() > 0) {
            screenPos(controlBar, lumaLoc);
            bl = lumaLoc[0];
            bt = lumaLoc[1];
            bw = controlBar.getWidth();
            bh = controlBar.getHeight();
        } else {
            bl = sw - Ui.dp(150);
            bt = Ui.dp(28);
            bw = Ui.dp(122);
            bh = Ui.dp(ControlBar.HEIGHT);
        }
        float bLuma = Glass.regionLuma(sample, bl, bt, bw, bh, sw, sh);
        boolean nextBarDark = Glass.isLightBackdrop(bLuma, barDarkText);
        barDarkText = nextBarDark;
        if (controlBar != null) controlBar.setDarkText(barDarkText);

        if (currentRow > 0 || artKey != null) {
            applyLabelsContrast(false);
            npDarkText = false;
            if (nowPlaying != null) nowPlaying.setDarkText(false);
        } else {
            float gLuma = Glass.regionLuma(sample, 0, Math.round(sh * 0.68f), sw, Math.round(sh * 0.28f), sw, sh);
            applyLabelsContrast(Glass.isLightBackdrop(gLuma, labelsDarkText));

            int nl, nt, nw, nh;
            if (nowPlaying != null && nowPlaying.getWidth() > 0 && nowPlaying.getHeight() > 0) {
                screenPos(nowPlaying, lumaLoc);
                nl = lumaLoc[0];
                nt = lumaLoc[1];
                nw = nowPlaying.getWidth();
                nh = nowPlaying.getHeight();
            } else {
                nl = Ui.dp(60);
                nt = Ui.dp(150);
                nw = Ui.dp(540);
                nh = Ui.dp(150);
            }
            float npLuma = Glass.regionLuma(sample, nl, nt, nw, nh, sw, sh);
            npDarkText = Glass.isLightBackdrop(npLuma, npDarkText);
            if (nowPlaying != null) nowPlaying.setDarkText(npDarkText);
        }
    }

    private void applyWeatherContrast(boolean dark) {
        if (dark == weatherDarkText) return;
        weatherDarkText = dark;
        int c = dark ? 0xE6141418 : 0xF2FFFFFF;
        if (weatherIcon != null) weatherIcon.setImageTintList(android.content.res.ColorStateList.valueOf(c));
        if (weatherTemp != null) weatherTemp.setTextColor(c);
    }

    private void applyLabelsContrast(boolean dark) {
        if (dark == labelsDarkText) return;
        labelsDarkText = dark;
        int c = dark ? 0xE6141418 : 0xFFFFFFFF;
        for (AppTile t : tiles.values()) {
            t.label.setTextColor(c);
        }
    }

    /** Rebuilds the dock frost + baked optical lens refraction off the main thread. */
    private void rebuildGlass() {
        markSnapDirty();
        final Bitmap src = wallpaper;
        final Bitmap art = (artKey != null && bgArt.getDrawable() instanceof android.graphics.drawable.BitmapDrawable)
                ? ((android.graphics.drawable.BitmapDrawable) bgArt.getDrawable()).getBitmap() : null;
        final Bitmap srcFinal = art != null ? art : src;
        if (srcFinal == null) return;

        final int gen = glassGen.incrementAndGet();
        final int[] sp = new int[2];
        screenPos(grid.dock, sp);
        final int dockLeft = sp[0], dockTop = sp[1];
        final int dockW = grid.dock.getWidth(), dockH = grid.dock.getHeight();
        if (dockW > 0 && dockH > 0) {
            lastDockL = dockLeft;
            lastDockT = dockTop;
            lastDockW = dockW;
            lastDockH = dockH;
        }
        screenPos(weather, sp);
        final int weatherLeft = sp[0];
        final int weatherTop = sp[1];
        final int weatherW = weather.getVisibility() == View.VISIBLE ? weather.getWidth() : 0;
        final int weatherH = weather.getVisibility() == View.VISIBLE ? weather.getHeight() : 0;
        if (weatherW > 0 && weatherH > 0) {
            lastWeatherW = weatherW;
            lastWeatherH = weatherH;
        }
        final boolean barRest = isBarAtRest();
        screenPos(controlBar, sp);
        final int barLeft = sp[0], barTop = sp[1];
        final int barW = barRest ? controlBar.getWidth() : 0;
        final int barH = barRest ? controlBar.getHeight() : 0;
        if (barW > 0 && barH > 0) {
            lastBarW = barW;
            lastBarH = barH;
        } else if (!barRest) {
            lastBarW = 0;
            lastBarH = 0;
        }

        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        runWorker(() -> {
            if (gen != glassGen.get() || srcFinal.isRecycled()) return;
            final int cl = GlassConfig.clarity();
            final boolean disp = GlassConfig.dispersion();
            final boolean mirror = GlassConfig.rimMirror();
            final boolean doRefract = GlassConfig.refract() && !GlassConfig.lighterMode();
            final GlassOptics dockOptics = GlassOptics.dock(cl, disp, mirror);
            final GlassOptics pillOptics = GlassOptics.clearPill(cl, disp, mirror);
            Bitmap dock = Art.toScreen(Art.dockBlur(srcFinal, cl), dm);
            Bitmap refracted = null;
            Bitmap wLens = null;
            Bitmap bLens = null;
            if (doRefract) {
                if (dockW > 0 && dockH > 0) {
                    try {
                        refracted = LiquidGlass.bake(srcFinal, dock, dockLeft, dockTop,
                                dockW, dockH, Ui.dp(GridPanel.DOCK_RADIUS), dockOptics);
                    } catch (Exception ignored) {
                    }
                }
                float pillR = Ui.dp(ControlBar.HEIGHT / 2f);
                if (weatherW > 0 && weatherH > 0) {
                    try {
                        wLens = LiquidGlass.bake(srcFinal, dock, weatherLeft, weatherTop,
                                weatherW, weatherH, pillR, pillOptics);
                    } catch (Exception ignored) {
                    }
                }
                if (barW > 0 && barH > 0) {
                    try {
                        bLens = LiquidGlass.bake(srcFinal, dock, barLeft, barTop,
                                barW, barH, pillR, pillOptics);
                    } catch (Exception ignored) {
                    }
                }
            }
            final Bitmap refractedFinal = refracted;
            final Bitmap wLensFinal = wLens;
            final Bitmap bLensFinal = bLens;
            ui.post(() -> {
                if (gen != glassGen.get() || isDestroyed() || isFinishing()) {
                    if (dock != null && dock != srcFinal && !dock.isRecycled()) dock.recycle();
                    if (refractedFinal != null && !refractedFinal.isRecycled()) refractedFinal.recycle();
                    if (wLensFinal != null && !wLensFinal.isRecycled()) wLensFinal.recycle();
                    if (bLensFinal != null && !bLensFinal.isRecycled()) bLensFinal.recycle();
                    return;
                }
                final Bitmap prevDock = wallpaperDock;
                wallpaperDock = dock;
                if (clockScreen != null && isClockMode()) clockScreen.setFrost(dock);
                int[] p = new int[2];
                screenPos(grid.dock, p);
                boolean dockOk = dockW > 0 && grid.dock.getWidth() == dockW && grid.dock.getHeight() == dockH
                        && p[0] == dockLeft && p[1] == dockTop;
                screenPos(weather, p);
                boolean weatherOk = weatherW > 0 && weather.getVisibility() == View.VISIBLE
                        && weather.getWidth() == weatherW && weather.getHeight() == weatherH
                        && p[0] == weatherLeft && p[1] == weatherTop;
                screenPos(controlBar, p);
                boolean barOk = barW > 0 && barRest && controlBar.getWidth() == barW
                        && controlBar.getHeight() == barH && p[0] == barLeft && p[1] == barTop;
                if (!weatherOk && wLensFinal != null && !wLensFinal.isRecycled()) wLensFinal.recycle();
                if (!barOk && bLensFinal != null && !bLensFinal.isRecycled()) bLensFinal.recycle();
                if (!dockOk && refractedFinal != null && !refractedFinal.isRecycled()) refractedFinal.recycle();
                boolean lighter = GlassConfig.lighterMode();
                int washTop = lighter ? 0xD90A0A0C : GlassConfig.pillWashTop(cl);
                int washBottom = lighter ? 0xE60A0A0C : GlassConfig.pillWashBottom(cl);
                android.graphics.drawable.Drawable wBg = weather.getBackground();
                android.graphics.drawable.Drawable bBg = controlBar.getBackground();
                if (!lighter && wBg instanceof FrostDrawable && bBg instanceof FrostDrawable
                        && ((FrostDrawable) wBg).matchesWash(washTop, washBottom)
                        && ((FrostDrawable) bBg).matchesWash(washTop, washBottom)) {
                    glassSharp = srcFinal;
                    grid.dock.setFrostKeepingRefracted(dock);
                    float pillR = Ui.dp(ControlBar.HEIGHT / 2f);
                    ((FrostDrawable) wBg).updateBackdropAndRefracted(
                            srcFinal, weatherOk ? wLensFinal : null,
                            weatherW, weatherH, weatherLeft, weatherTop, pillR, pillOptics, GLASS_FADE_MS);
                    ((FrostDrawable) bBg).updateBackdropAndRefracted(
                            srcFinal, barOk ? bLensFinal : null,
                            barW, barH, barLeft, barTop, pillR, pillOptics, GLASS_FADE_MS);
                    View curFocus = getCurrentFocus();
                    if (curFocus != null) {
                        updateGlassFocusLight(curFocus);
                    }
                } else {
                    setGlass(dock, weatherOk ? wLensFinal : null, barOk ? bLensFinal : null, pillOptics);
                }
                grid.dock.setRefracted(dockOk ? refractedFinal : null, dockW, dockH,
                        Ui.dp(GridPanel.DOCK_RADIUS), GLASS_FADE_MS);
                grid.dock.refreshGlass();
                if (inputs != null) inputs.setGlassFrost(dock, null);
                if (prevDock != null && prevDock != dock && prevDock != srcFinal
                        && !isBitmapReferenced(prevDock) && !prevDock.isRecycled()) {
                    grid.dock.post(() -> {
                        if (!isBitmapReferenced(prevDock) && !prevDock.isRecycled()) {
                            prevDock.recycle();
                        }
                    });
                }
            });
        });
    }

    /** Applies the weather pill visibility + interval + format after a settings change. */
    private void applyWeatherSettings(boolean refetch) {
        weather.setVisibility(Weather.isShown(this) ? View.VISIBLE : View.GONE);
        Weather.Now n = Weather.cached(this);
        if (n != null) showWeather(n);
        linkWeather();
        if (refetch) refreshWeather();
    }

    /** Clears every Halo preference and reloads the home screen. */
    private void resetAllSettings() {
        prefs.edit().clear().apply();
        GlassConfig.init(prefs);
        if (fx != null) fx.release();
        fx = new SoundFx(this, prefs);
        reload();
        applyWallpaper(prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER));
        updateClock();
        controlBar.setInitial(profileName().substring(0, 1).toUpperCase());
        applyWeatherSettings(false);
    }

    private void refreshWeather() {
        if (Weather.fresh(this) && Weather.cached(this) != null && Weather.cachedFull(this) != null) {
            showWeather(Weather.cached(this));
            return;
        }
        runWorker(() -> {
            Weather.Now n = Weather.fetch(this);
            if (n != null) ui.post(() -> {
                if (!isDestroyed() && !isFinishing()) showWeather(n);
            });
        });
    }

    /** Left from the first capsule button reaches the weather pill, and right comes back. */
    private void linkWeather() {
        if (weather.getId() == View.NO_ID) weather.setId(View.generateViewId());
        View first = null;
        for (View b : controlBar.buttons) {
            if (b == null) continue;
            if (b.getId() == View.NO_ID) b.setId(View.generateViewId());
            if (b.getVisibility() == View.VISIBLE && b.isShown() && (first == null || b.getLeft() + ((View) b.getParent()).getLeft() < first.getLeft() + ((View) first.getParent()).getLeft())) first = b;
        }
        boolean showW = weather.getVisibility() == View.VISIBLE;
        weather.setNextFocusRightId(first != null ? first.getId() : View.NO_ID);
        if (first == null) return;
        first.setNextFocusLeftId(showW ? weather.getId() : View.NO_ID);
    }

    private void openWeather() {
        if (weather != null && weather.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) weather.getBackground()).triggerGlow(0.5f, 0.5f);
        }
        org.json.JSONObject f = Weather.cachedFull(this);
        if (f == null) {
            Toast.makeText(this, "Loading weather…", Toast.LENGTH_SHORT).show();
            refreshWeather();
            return;
        }
        setMainFocus(false);
        weatherPanel.show(f, Weather.city(this), snapshotBlurred(), () -> {
            setMainFocus(true);
            weather.requestFocus();
        });
    }

    private void showWeather(Weather.Now n) {
        if (n == null) return;
        weatherIcon.setImageResource(n.icon());
        weatherTemp.setText(Weather.formatTemp(this, n.temp));
        if (!Weather.isShown(this)) {
            weather.setVisibility(View.GONE);
            linkWeather();
            return;
        }
        if (weather.getVisibility() != View.VISIBLE) {
            weather.setAlpha(0f);
            weather.setVisibility(View.VISIBLE);
            weather.animate().alpha(1f).setDuration(400).start();
            linkWeather();
        }
    }

    private String clockText() {
        int fmt = GlassConfig.clockFormat();
        if (fmt == 1) return String.valueOf(DateFormat.format("h:mm a", new Date()));
        if (fmt == 2) return String.valueOf(DateFormat.format("H:mm", new Date()));
        return String.valueOf(DateFormat.format(DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm a", new Date()));
    }

    /** The big clock: just the time, no AM/PM. */
    private String bigClockText() {
        int fmt = GlassConfig.clockFormat();
        boolean h24 = fmt == 2 || (fmt == 0 && DateFormat.is24HourFormat(this));
        return String.valueOf(DateFormat.format(h24 ? "H:mm" : "h:mm", new Date()));
    }

    private void updateClock() {
        controlBar.setTime(clockText());
        if (clockScreen != null) {
            clockScreen.setTime(bigClockText());
            clockScreen.setDate(dateText());
        }
    }

    private String dateText() {
        return String.valueOf(DateFormat.format("EEEE · MMM d", new Date())).toUpperCase();
    }

    private boolean isClockMode() {
        return homeScreenMode == 1;
    }

    private boolean clockModeApplied;

    private void applyHomeScreenMode() {
        if (clockScreen == null || content == null) return;
        boolean clock = isClockMode();
        clockScreen.setDate(dateText());
        clockScreen.setTime(bigClockText());
        controlBar.setTimeHidden(clock);
        controlBar.setControlCenterVisible(clock);
        if (clock == clockModeApplied) return;
        clockModeApplied = clock;
        if (inputsActive) {
            // Hidden behind the HDMI inputs: just settle the clock's state; restoring shows it.
            int[] loc = new int[2];
            controlBar.getLocationOnScreen(loc);
            float cx = loc[0] + controlBar.getWidth() / 2f, cy = loc[1] + controlBar.getHeight() / 2f;
            if (clock) clockScreen.show(cx, cy);
            else clockScreen.hide(cx, cy, null);
            return;
        }
        if (clock) {
            // The grid, dock and everything else stay exactly as they are; only the clock moves.
            clockScreen.setVisibility(View.VISIBLE);
            syncClockBackdrop();
            clockScreen.post(() -> {
                int[] loc = new int[2];
                controlBar.getLocationOnScreen(loc);
                clockScreen.show(loc[0] + controlBar.getWidth() / 2f, loc[1] + controlBar.getHeight() / 2f);
            });
        } else {
            int[] loc = new int[2];
            controlBar.getLocationOnScreen(loc);
            clockScreen.hide(loc[0] + controlBar.getWidth() / 2f, loc[1] + controlBar.getHeight() / 2f, () -> {
                if (isClockMode()) return;
                clockScreen.setVisibility(View.GONE);
                clockScreen.cancelBackdrop();
            });
        }
    }

    /**
     * Feeds the clock the current backdrop: the frosted dock bitmap for its glass digits and, for
     * a still wallpaper with no now-playing artwork over it, the sharp wallpaper for depth.
     */
    private void syncClockBackdrop() {
        if (clockScreen == null || !isClockMode() || inputsActive) return;
        boolean still = activeVideo == null && artKey == null
                && wallpaper != null && !wallpaper.isRecycled();
        Bitmap frost = wallpaperDock != null && !wallpaperDock.isRecycled() ? wallpaperDock : null;
        File depth = still ? Scenery.depthFile(this, prefs.getString("wallpaper", null)) : null;
        clockScreen.setBackdrop(still ? wallpaper : null, frost, depth);
    }

    private String profileName() {
        return prefs.getString("profile_name", "Dev");
    }

    private String deviceName() {
        String n = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
        return n == null || n.trim().isEmpty() ? "Home" : n.trim();
    }

    /** Lets set-wallpaper.sh pick the background: am start ... --es wallpaper "Photo: x.jpg". */
    private boolean takeWallpaperExtra(Intent i) {
        // ... --ei home_screen_mode 0|1 switches Grid / Clock from the Mac (tests, scripts).
        if (i != null && i.hasExtra("home_screen_mode")) {
            homeScreenMode = i.getIntExtra("home_screen_mode", 0) == 1 ? 1 : 0;
            prefs.edit().putInt("home_screen_mode", homeScreenMode).apply();
            applyHomeScreenMode();
        }
        String w = i != null ? i.getStringExtra("wallpaper") : null;
        if (w == null) return false;
        prefs.edit().putString("wallpaper", w).apply();
        return true;
    }

    private void applyWallpaper(String name) {
        wallGen.incrementAndGet();
        name = resolveWallpaperName(name);
        Bitmap[] set = buildWallpaper(name);
        showWallpaper(set, Scenery.videoFile(this, name), false);
    }

    private String resolveWallpaperName(String name) {
        String resolved = Scenery.resolveName(this, name);
        if (name == null || !name.equals(resolved)) {
            prefs.edit().putString("wallpaper", resolved).apply();
        }
        return resolved;
    }

    /**
     * Builds [home, scrolled-grid frost, dock frost], each pre-scaled once to the exact screen
     * size (stretching a small bitmap every frame costs this GPU ~80ms). The home backdrop stays
     * sharp, so the glass on top has real detail to bend.
     */
    private Bitmap[] buildWallpaper(String name) {
        Bitmap full = Scenery.load(this, name);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        Bitmap soft = Art.toScreen(Art.blur(full), dm);
        Bitmap dock = Art.toScreen(Art.dockBlur(full, GlassConfig.clarity()), dm);
        Bitmap cover = Art.scrim(Art.glassBlur(full));
        Bitmap home = Art.scrim(Art.toScreen(full, dm));
        if (!full.isRecycled()) full.recycle();
        return new Bitmap[] {home, soft, dock, cover};
    }

    private void showWallpaper(Bitmap[] set, File video, boolean crossfade) {
        if (set == null || set.length < 3) return;
        if (isDestroyed() || isFinishing()) {
            recycleNow(set);
            return;
        }
        if (set.length > 3 && set[3] != null) {
            Guard.setCoverBackdrop(set[3]);
        }
        FrostDrawable.clearBakedCache();
        if (bgFade != null) bgFade.animate().cancel();
        final Bitmap staleCrossfade = pendingCrossfadeBmp;
        pendingCrossfadeBmp = null;
        if (pendingFrostFade != null) {
            ui.removeCallbacks(pendingFrostFade);
            pendingFrostFade = null;
        }
        final Bitmap staleFrostFade = pendingFrostFadeBmp;
        pendingFrostFadeBmp = null;

        final Bitmap oldWall = wallpaper;
        final Bitmap oldSoft = wallpaperSoft;
        Bitmap fadeFrom = null;
        boolean fromVideo = false;
        if (crossfade && artKey == null) {
            if (videoBg != null && videoBg.isRendering()) {
                fadeFrom = videoBg.captureCurrentFrame();
                fromVideo = fadeFrom != null;
            }
            if (fadeFrom == null && oldWall != null && oldWall != set[0] && !oldWall.isRecycled()) {
                fadeFrom = oldWall;
            }
        }

        activeVideo = video;
        Bitmap oldDockToRecycle = null;
        wallpaper = set[0];
        wallpaperSoft = set[1];

        bgSharp.setImageBitmap(wallpaper);
        if (fadeFrom != null && bgFade != null) {
            final Bitmap fadeBmp = fadeFrom;
            pendingCrossfadeBmp = fadeBmp;
            bgFade.setImageBitmap(fadeBmp);
            bgFade.setAlpha(1f);
            bgFade.setVisibility(View.VISIBLE);
            bgFade.animate().alpha(0f).setDuration(WALLPAPER_FADE_MS).setInterpolator(AppTile.EASE)
                    .withEndAction(() -> {
                        if (pendingCrossfadeBmp == fadeBmp) {
                            pendingCrossfadeBmp = null;
                        }
                        if (bgFade != null) {
                            bgFade.setVisibility(View.GONE);
                            bgFade.setImageDrawable(null);
                        }
                        recycleBitmapSafe(fadeBmp);
                        if (!isDestroyed() && !isFinishing()) {
                            markSnapDirty();
                        }
                    }).start();
        } else {
            if (bgFade != null) {
                bgFade.setVisibility(View.GONE);
                bgFade.setImageDrawable(null);
            }
            if (fromVideo) {
                recycleBitmapSafe(fadeFrom);
                fadeFrom = null;
            }
        }

        if (artKey == null || !(bgArt.getDrawable() instanceof android.graphics.drawable.BitmapDrawable)) {
            if (crossfade && bgFrost.getAlpha() > 0.01f && oldSoft != null
                    && oldSoft != wallpaperSoft && !oldSoft.isRecycled()) {
                android.graphics.drawable.TransitionDrawable ftd =
                        new android.graphics.drawable.TransitionDrawable(
                                new android.graphics.drawable.Drawable[] {
                                        new android.graphics.drawable.BitmapDrawable(getResources(), oldSoft),
                                        new android.graphics.drawable.BitmapDrawable(getResources(), wallpaperSoft)});
                ftd.setCrossFadeEnabled(true);
                bgFrost.setImageDrawable(ftd);
                ftd.startTransition(450);
                pendingFrostFadeBmp = oldSoft;
                pendingFrostFade = () -> {
                    pendingFrostFade = null;
                    final Bitmap doneSoft = pendingFrostFadeBmp;
                    pendingFrostFadeBmp = null;
                    if (isDestroyed() || isFinishing()) {
                        if (bgFrost != null && bgFrost.getDrawable() instanceof android.graphics.drawable.TransitionDrawable) {
                            bgFrost.setImageDrawable(null);
                        }
                        recycleBitmapSafe(doneSoft);
                        return;
                    }
                    if (artKey == null || bgFrost.getDrawable() instanceof android.graphics.drawable.TransitionDrawable) {
                        bgFrost.setImageBitmap(wallpaperSoft);
                    }
                    recycleBitmapSafe(doneSoft);
                };
                ui.postDelayed(pendingFrostFade, 500);
            } else {
                bgFrost.setImageBitmap(wallpaperSoft);
            }
            oldDockToRecycle = wallpaperDock;
            wallpaperDock = set[2];
            syncClockBackdrop();
            boolean glassInit = weather != null && weather.getBackground() instanceof FrostDrawable
                    && controlBar != null && controlBar.getBackground() instanceof FrostDrawable;
            if (!glassInit) {
                setGlass(wallpaperDock);
            } else {
                grid.dock.setFrostKeepingRefracted(wallpaperDock);
            }
            if (inputs != null) inputs.setGlassFrost(wallpaperDock, null);
            rebuildGlass();
        } else {
            if (set[2] != wallpaper && set[2] != wallpaperSoft && set[2] != wallpaperDock) {
                recycleBitmapSafe(set[2]);
            }
            if (oldSoft != null && drawableBitmap(bgFrost) == oldSoft) {
                bgFrost.setImageBitmap(wallpaperSoft);
            }
            if (oldWall != null && oldWall == glassSharp) {
                rebuildGlass();
            }
        }

        if (staleCrossfade != null && staleCrossfade != fadeFrom) {
            recycleBitmapSafe(staleCrossfade);
        }
        if (staleFrostFade != null && staleFrostFade != oldSoft) {
            recycleBitmapSafe(staleFrostFade);
        }
        if (oldWall != null && oldWall != fadeFrom) {
            recycleBitmapSafe(oldWall);
        }
        if (oldSoft != null && oldSoft != pendingFrostFadeBmp) {
            recycleBitmapSafe(oldSoft);
        }
        if (oldDockToRecycle != null) {
            recycleBitmapSafe(oldDockToRecycle);
        }
        suppressVideoStopRebuild = true;
        try {
            syncVideo();
        } finally {
            suppressVideoStopRebuild = false;
        }
        markSnapDirty();
        refreshOpenOverlayBackdrops();
        updateAdaptiveContrast(artKey != null && bgArt.getDrawable() instanceof android.graphics.drawable.BitmapDrawable
                ? ((android.graphics.drawable.BitmapDrawable) bgArt.getDrawable()).getBitmap()
                : wallpaper);
    }

    private void refreshOpenOverlayBackdrops() {
        if (wallpaperPicker != null && wallpaperPicker.isOpen()) {
            Bitmap s = snapshotBlurred();
            if (s != null) wallpaperPicker.refreshBackdrop(s);
        }
        if (homeSettings != null && homeSettings.isOpen()) {
            Bitmap s = snapshotBlurred();
            if (s != null) homeSettings.refreshBackdrop(s);
        }
        if (dropdown != null && dropdown.isOpen()) {
            Bitmap s = snapshotBlurred();
            if (s != null) dropdown.refreshBackdrop(s);
        }
        if (sidebar != null && sidebar.isOpen()) {
            Bitmap s = snapshotBlurred();
            if (s != null) sidebar.refreshBackdrop(s);
        }
        if (spotlight != null && spotlight.isOpen()) {
            Bitmap s = snapshotBlurred();
            if (s != null) spotlight.refreshBackdrop(s);
        }
        boolean anyLiveOnly = (weatherPanel != null && weatherPanel.isOpen())
                || (menu != null && menu.isOpen())
                || (appMenu != null && appMenu.isOpen())
                || (iconPicker != null && iconPicker.isOpen());
        if (!anyLiveOnly) return;
        Bitmap snap = snapshotBlurred();
        if (snap == null) return;
        Bitmap prevSnap = overlayTransitionSnap;
        overlayTransitionSnap = snap;
        if (weatherPanel != null && weatherPanel.isOpen()) {
            weatherPanel.updateLiveBackdrop(snap);
        }
        if (menu != null && menu.isOpen()) {
            menu.updateLiveBackdrop(snap);
        }
        if (appMenu != null && appMenu.isOpen()) {
            appMenu.updateLiveBackdrop(snap);
        }
        if (iconPicker != null && iconPicker.isOpen()) {
            iconPicker.updateLiveBackdrop(snap);
        }
        if (prevSnap != null && prevSnap != snap) {
            recycleBitmapSafe(prevSnap);
        }
    }

    private static void releaseFrostBackground(View v) {
        if (v == null) return;
        android.graphics.drawable.Drawable bg = v.getBackground();
        v.setBackground(null);
        if (bg instanceof FrostDrawable) {
            ((FrostDrawable) bg).releaseRefracted();
        }
    }

    private static void recycleNow(Bitmap... bmps) {
        for (Bitmap b : bmps) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private static Bitmap drawableBitmap(ImageView iv) {
        if (iv == null) return null;
        android.graphics.drawable.Drawable d = iv.getDrawable();
        if (d instanceof android.graphics.drawable.BitmapDrawable) {
            return ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
        }
        return null;
    }

    private static boolean drawableUsesBitmap(ImageView iv, Bitmap b) {
        if (iv == null || b == null) return false;
        android.graphics.drawable.Drawable d = iv.getDrawable();
        if (d instanceof android.graphics.drawable.BitmapDrawable) {
            return ((android.graphics.drawable.BitmapDrawable) d).getBitmap() == b;
        }
        if (d instanceof android.graphics.drawable.LayerDrawable) {
            android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) d;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                android.graphics.drawable.Drawable layer = ld.getDrawable(i);
                if (layer instanceof android.graphics.drawable.BitmapDrawable
                        && ((android.graphics.drawable.BitmapDrawable) layer).getBitmap() == b) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isBitmapReferenced(Bitmap b) {
        return b == null || b == wallpaper || b == wallpaperSoft || b == wallpaperDock
                || b == pendingCrossfadeBmp || b == pendingFrostFadeBmp
                || b == overlayTransitionSnap || b == glassSharp
                || b == liveFrontBuf || b == liveBackBuf
                || drawableUsesBitmap(bgSharp, b) || drawableUsesBitmap(bgFade, b)
                || drawableUsesBitmap(bgFrost, b) || drawableUsesBitmap(bgArt, b);
    }

    /** View position in screen coordinates, unaffected by temporary view translations. */
    private static void screenPos(View v, int[] out) {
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

    private boolean runWorker(Runnable r) {
        if (isDestroyed() || isFinishing() || worker.isShutdown()) return false;
        try {
            worker.execute(r);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            return false;
        }
    }

    private void recycleBitmapSafe(final Bitmap b) {
        if (isBitmapReferenced(b) || b.isRecycled()) return;
        final Runnable uiRecycle = () -> {
            if (!isBitmapReferenced(b) && !b.isRecycled()) {
                b.recycle();
            }
        };
        if (!worker.isShutdown()) {
            try {
                worker.execute(() -> ui.post(uiRecycle));
                return;
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
            }
        }
        ui.post(uiRecycle);
    }

    private void syncVideo() {
        if (videoBg == null) return;
        int prevVis = videoBg.getVisibility();
        boolean wasPlaying = syncedVideoPlaying;
        File prevFile = syncedVideoFile;
        if (inFront && !inputsActive && activeVideo != null && activeVideo.isFile() && artKey == null) {
            videoBg.setVisibility(View.VISIBLE);
            videoBg.play(activeVideo);
            syncedVideoPlaying = true;
            syncedVideoFile = activeVideo;
            if (!wasPlaying || prevVis != View.VISIBLE || !java.util.Objects.equals(prevFile, activeVideo)) {
                markSnapDirty();
            }
            if (videoBg.isRendering()) {
                startLiveVideoGlass();
            }
        } else {
            videoBg.pause();
            if (activeVideo == null || artKey != null || inputsActive) videoBg.setVisibility(View.GONE);
            syncedVideoPlaying = false;
            syncedVideoFile = null;
            if (wasPlaying || prevVis != videoBg.getVisibility()) {
                markSnapDirty();
            }
        }
    }

    private void startLiveVideoGlass() {
        if (isDestroyed() || isFinishing() || !inFront || inputsActive || artKey != null || GlassConfig.lighterMode()) {
            return;
        }
        if (videoBg == null || !videoBg.isRendering()) return;
        if (liveGlassRunning) return;
        liveGlassRunning = true;
        ui.removeCallbacks(liveGlassTask);
        ui.post(liveGlassTask);
    }

    private void stopLiveVideoGlass(boolean restoreStatic) {
        boolean wasRunning = liveGlassRunning;
        liveGlassRunning = false;
        liveGlassGen++;
        ui.removeCallbacks(liveGlassTask);
        if (wasRunning && restoreStatic && !isDestroyed() && !isFinishing()) {
            if (grid != null && grid.dock != null && wallpaperDock != null && !wallpaperDock.isRecycled()) {
                grid.dock.setFrostKeepingRefracted(wallpaperDock);
            }
            if (!suppressVideoStopRebuild) {
                rebuildGlass();
            }
        }
    }

    private final Runnable liveGlassTask = new Runnable() {
        @Override
        public void run() {
            if (!liveGlassRunning || isDestroyed() || isFinishing() || !inFront || inputsActive
                    || artKey != null || GlassConfig.lighterMode() || videoBg == null
                    || videoBg.getVisibility() != View.VISIBLE || !videoBg.isRendering()
                    || !videoBg.isAvailable()) {
                liveGlassRunning = false;
                return;
            }
            if (liveGlassInFlight || (android.os.SystemClock.uptimeMillis() - lastKeyAt < LIVE_GLASS_KEY_PAUSE_MS)) {
                ui.postDelayed(this, LIVE_GLASS_INTERVAL_MS);
                return;
            }
            if (liveFrontBuf == null || liveFrontBuf.isRecycled()) {
                liveFrontBuf = Bitmap.createBitmap(LIVE_GLASS_W, LIVE_GLASS_H, Bitmap.Config.ARGB_8888);
            }
            if (liveBackBuf == null || liveBackBuf.isRecycled()) {
                liveBackBuf = Bitmap.createBitmap(LIVE_GLASS_W, LIVE_GLASS_H, Bitmap.Config.ARGB_8888);
            }
            if (liveGlassWorker.isShutdown()) {
                liveGlassRunning = false;
                return;
            }
            try {
                videoBg.getBitmap(liveBackBuf);
            } catch (RuntimeException ignored) {
                if (liveGlassRunning) ui.postDelayed(this, LIVE_GLASS_INTERVAL_MS);
                return;
            }
            liveGlassInFlight = true;
            final int gen = liveGlassGen;
            final Bitmap work = liveBackBuf;
            try {
                liveGlassWorker.execute(() -> {
                    if (gen != liveGlassGen || work.isRecycled()) {
                        ui.post(() -> liveGlassInFlight = false);
                        return;
                    }
                    int step = Math.max(1, Math.min(5, GlassConfig.clarity()));
                    int blurRadius = LIVE_BLUR_RADIUS[step - 1];
                    int blurPasses = LIVE_BLUR_PASSES[step - 1];
                    Art.blurInPlace(work, blurRadius, blurPasses);
                    ui.post(() -> {
                        liveGlassInFlight = false;
                        if (!liveGlassRunning || gen != liveGlassGen || isDestroyed() || isFinishing()
                                || work.isRecycled()) {
                            return;
                        }
                        Bitmap prevFront = liveFrontBuf;
                        liveFrontBuf = work;
                        liveBackBuf = prevFront;
                        int sw = root != null ? root.getWidth() : 0;
                        int sh = root != null ? root.getHeight() : 0;
                        if (sw > 0 && sh > 0) {
                            if (grid != null && grid.dock != null) {
                                grid.dock.setLiveFrost(liveFrontBuf, sw, sh);
                            }
                            if (weather != null && weather.getBackground() instanceof FrostDrawable) {
                                ((FrostDrawable) weather.getBackground()).updateLiveSnapshot(liveFrontBuf);
                                weather.invalidate();
                            }
                            if (controlBar != null && controlBar.getBackground() instanceof FrostDrawable) {
                                ((FrostDrawable) controlBar.getBackground()).updateLiveSnapshot(liveFrontBuf);
                                controlBar.invalidate();
                            }
                            if (dropdown != null && dropdown.isOpen()) {
                                dropdown.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (sidebar != null && sidebar.isOpen()) {
                                sidebar.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (spotlight != null && spotlight.isOpen()) {
                                spotlight.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (weatherPanel != null && weatherPanel.isOpen()) {
                                weatherPanel.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (menu != null && menu.isOpen()) {
                                menu.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (appMenu != null && appMenu.isOpen()) {
                                appMenu.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (homeSettings != null && homeSettings.isOpen()) {
                                homeSettings.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (wallpaperPicker != null && wallpaperPicker.isOpen()) {
                                wallpaperPicker.updateLiveBackdrop(liveFrontBuf);
                            }
                            if (iconPicker != null && iconPicker.isOpen()) {
                                iconPicker.updateLiveBackdrop(liveFrontBuf);
                            }
                            VolumeHud.dispatchLiveBackdrop(liveFrontBuf);
                        }
                        updateAdaptiveContrast(liveFrontBuf);
                        if (liveGlassRunning) {
                            ui.postDelayed(liveGlassTask, LIVE_GLASS_INTERVAL_MS);
                        }
                    });
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                liveGlassInFlight = false;
                liveGlassRunning = false;
            }
        }
    };

    /** Builds off the main thread, then crossfades in. */
    private void applyWallpaperAsync(String name) {
        final String resolved = resolveWallpaperName(name);
        final int gen = wallGen.incrementAndGet();
        runWorker(() -> {
            if (gen != wallGen.get()) return;
            Bitmap[] set = buildWallpaper(resolved);
            if (gen != wallGen.get()) {
                recycleNow(set);
                return;
            }
            File video = Scenery.videoFile(this, resolved);
            ui.post(() -> {
                if (gen != wallGen.get() || isDestroyed() || isFinishing()) {
                    recycleNow(set);
                    return;
                }
                showWallpaper(set, video, true);
            });
        });
    }

    // ---- wallpaper rotation ----------------------------------------------------------------

    private static final String[] ROTATE_LABELS = {"Off", "Every 15 Minutes", "Every Hour", "Every Day"};
    private static final long[] ROTATE_MS = {0, 15 * 60_000L, 60 * 60_000L, 24 * 60 * 60_000L};

    private final Runnable rotateTick = new Runnable() {
        @Override
        public void run() {
            rotateWallpaper();
            scheduleRotation();
        }
    };

    private long rotateMs() {
        return ROTATE_MS[Math.max(0, Math.min(ROTATE_MS.length - 1, prefs.getInt("wallpaper_rotate", 0)))];
    }

    /** "Every Hour · next in 34 min" (or just "Off"). */
    private String rotationStatus() {
        String label = ROTATE_LABELS[prefs.getInt("wallpaper_rotate", 0)];
        long every = rotateMs();
        if (every == 0) return label;
        long due = prefs.getLong("wallpaper_rotated_at", System.currentTimeMillis()) + every - System.currentTimeMillis();
        long min = Math.max(1, (due + 59_999) / 60_000);
        return label + " · next in " + (min >= 120 ? (min / 60) + " hr" : min + " min");
    }

    private void scheduleRotation() {
        ui.removeCallbacks(rotateTick);
        long every = rotateMs();
        if (every == 0) return;
        long last = prefs.getLong("wallpaper_rotated_at", System.currentTimeMillis());
        ui.postDelayed(rotateTick, Math.max(5_000, last + every - System.currentTimeMillis()));
    }

    /** Next photo wallpaper in order (falls back to every wallpaper if there are no photos). */
    private void rotateWallpaper() {
        List<String> pool = new ArrayList<>();
        for (java.io.File f : Scenery.photos(this)) pool.add("Photo: " + f.getName());
        if (pool.size() < 2) pool = Scenery.all(this);
        if (pool.isEmpty()) {
            prefs.edit().putString("wallpaper", Scenery.DEFAULT_WALLPAPER)
                    .putLong("wallpaper_rotated_at", System.currentTimeMillis()).apply();
            applyWallpaperAsync(Scenery.DEFAULT_WALLPAPER);
            return;
        }
        String cur = prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER);
        String next = pool.get((pool.indexOf(cur) + 1) % pool.size());
        prefs.edit().putString("wallpaper", next).putLong("wallpaper_rotated_at", System.currentTimeMillis()).apply();
        applyWallpaperAsync(next);
    }

    private void showRotation() {
        openMenu("Rotate Wallpapers", "Cycles through your wallpaper photos", ROTATE_LABELS, i -> {
            prefs.edit().putInt("wallpaper_rotate", i).putLong("wallpaper_rotated_at", System.currentTimeMillis()).apply();
            scheduleRotation();
        });
    }

    // ---- data ----------------------------------------------------------------------------

    private void reload() {
        dirty = false;
        String keep = focused != null ? focused.app.key : null;
        Set<String> hidden = repo.hidden();
        apps.clear();
        for (AppEntry e : repo.loadAll()) if (!hidden.contains(e.key)) apps.add(e);

        Map<String, AppTile> old = new HashMap<>(tiles);
        tiles.clear();
        List<AppTile> list = new ArrayList<>();
        for (AppEntry e : apps) {
            AppTile t = old.get(e.key);
            if (t == null) t = newTile(e); else t.app = e;
            tiles.put(e.key, t);
            list.add(t);
        }
        grid.setTiles(list);
        AppTile target = keep != null ? tiles.get(keep) : null;
        if (target == null && !list.isEmpty()) target = list.get(0);
        if (target != null) {
            final AppTile ft = target;
            grid.post(() -> {
                if (anyOverlayOpen()) return;
                ft.requestFocus();
                onTileFocused(ft);
            });
        }
    }

    private AppTile newTile(AppEntry e) {
        TextView label = new TextView(this);
        label.setTextSize(14);
        label.setTypeface(Ui.font(560));
        label.setTextColor(labelsDarkText ? 0xE6141418 : 0xFFFFFFFF);
        label.setIncludeFontPadding(false);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setAlpha(0f);
        label.setText(e.label);
        AppTile t = new AppTile(this, e, label);
        t.setOnClickListener(v -> {
            if (moving == null) {
                AppTile tile = (AppTile) v;
                if (grid != null && grid.dock != null && grid.isDockTile(tile)) {
                    tile.getLocationOnScreen(focusLoc);
                    float cx = focusLoc[0] + tile.getWidth() * 0.5f * tile.getScaleX();
                    float cy = focusLoc[1] + tile.getHeight() * 0.5f * tile.getScaleY();
                    grid.dock.pulsePress(cx, cy);
                }
                launchApp(tile.app);
            }
        });
        t.setOnLongClickListener(v -> {
            if (moving == null) showAppOptions((AppTile) v);
            return true;
        });
        return t;
    }

    @Override
    public void launchApp(AppEntry e) {
        if (AppRepo.STORE_PKG.equals(e.pkg)) {
            openAppStore();
            return;
        }
        lastLaunched = e.pkg;
        if ("com.amazon.tv.launcher".equals(e.pkg)) Guard.pause();
        Intent intent = e.intent;
        if ("com.amazon.venezia".equals(e.pkg)) {
            Intent store = new Intent(Intent.ACTION_MAIN)
                    .setClassName("com.amazon.venezia", "com.amazon.venezia.ade.ADEHomeActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            if (store.resolveActivity(getPackageManager()) != null) intent = store;
        }
        try {
            startActivity(intent);
        } catch (Exception ex) {
            Toast.makeText(this, "Couldn't open " + e.label, Toast.LENGTH_SHORT).show();
        }
    }

    // ---- focus, scrolling, backdrop ------------------------------------------------------

    private void onTileFocused(AppTile t) {
        focused = t;
        int idx = grid.tiles.indexOf(t);
        if (idx < 0) return;
        t.label.setText(t.app.label);
        setRow(idx / GridPanel.COLS);
    }

    /** Row 0 shows the Top Shelf over the sharp wallpaper; lower rows slide up over a frosted one. */
    private void setRow(int row) {
        if (row == currentRow) return;
        currentRow = row;
        float ty = contentRestY();
        grid.dock.setScrolling(row != 0);
        content.animate().translationY(ty).setDuration(440).setInterpolator(Spring.SCROLL)
                .setUpdateListener(a -> grid.dock.invalidate()).start();
        ui.postDelayed(() -> markSnapDirty(), 500);
        float top = row == 0 ? 1f : 0f;
        nowPlaying.animate().alpha(top).setDuration(row == 0 ? 320 : 160).start();
        topLeftRow.animate().alpha(top).translationY(row == 0 ? 0 : -Ui.dp(12))
                .setDuration(row == 0 ? 320 : 180).setInterpolator(AppTile.EASE).start();
        controlBar.animate().alpha(top).translationY(row == 0 ? 0 : -Ui.dp(12))
                .setDuration(row == 0 ? 320 : 180).setInterpolator(AppTile.EASE).start();
        // One fade (ImageView alpha needs no offscreen layer), on the same curve and timing as the scroll, so the frost
        // deepens exactly as the grid slides up.
        bgFrost.animate().cancel();
        bgFrost.animate().alpha(row == 0 ? 0f : 1f).setStartDelay(0).setDuration(420)
                .setInterpolator(AppTile.EASE).start();
        updateAdaptiveContrast(videoBg != null && videoBg.isRendering() && liveFrontBuf != null && !liveFrontBuf.isRecycled() ? liveFrontBuf : wallpaper);
    }

    private float contentRestY() {
        return currentRow <= 0 ? 0f : Ui.dp(150) - grid.rowY(currentRow);
    }

    private void focusFirst() {
        if (!grid.tiles.isEmpty()) grid.tiles.get(0).requestFocus();
    }

    private boolean anyOverlayOpen() {
        return menu.isOpen() || dropdown.isOpen() || sidebar.isOpen()
                || (spotlight != null && spotlight.isOpen())
                || appMenu.isOpen() || weatherPanel.isOpen() || homeSettings.isOpen()
                || (wallpaperPicker != null && wallpaperPicker.isOpen())
                || (appStore != null && appStore.isOpen())
                || (iconPicker != null && iconPicker.isOpen())
                || (inputs != null && inputs.isActive());
    }

    /** Blocks the grid, Now Playing and the top pills/capsule while a panel owns focus. */
    private void setMainFocus(boolean on) {
        int mode = on ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS;
        content.setDescendantFocusability(mode);
        topLeftRow.setDescendantFocusability(mode);
        controlBar.setDescendantFocusability(mode);
    }

    @Override
    public void openInputs() {
        if (inputs == null) return;
        menu.hide(false);
        appMenu.hide();
        weatherPanel.hide();
        dropdown.hide();
        sidebar.close();
        if (spotlight != null && spotlight.isOpen()) spotlight.close();
        homeSettings.close();
        if (appStore != null) appStore.close();
        if (iconPicker != null) iconPicker.close();
        if (wallpaperPicker != null && wallpaperPicker.isOpen()) wallpaperPicker.close();
        if (moving != null) endMove();
        inputs.open();
    }

    private void restoreHomeFromInputsImmediate() {
        inputsActive = false;
        inputsFullscreen = false;
        inputsLive = false;
        settleArtBackdrop(false);
        if (bgFade != null) {
            bgFade.animate().cancel();
            bgFade.setVisibility(View.GONE);
            bgFade.setImageDrawable(null);
        }
        final Bitmap staleFade = pendingCrossfadeBmp;
        pendingCrossfadeBmp = null;
        if (staleFade != null) recycleBitmapSafe(staleFade);
        bgFrost.animate().cancel();
        content.animate().cancel();
        topLeftRow.animate().cancel();
        controlBar.animate().cancel();
        currentRow = 0;
        if (grid != null && grid.dock != null) grid.dock.setScrolling(false);
        bgFrost.setAlpha(0f);
        content.setVisibility(View.VISIBLE);
        content.setScaleX(1f);
        content.setScaleY(1f);
        content.setAlpha(1f);
        content.setTranslationY(0f);
        topLeftRow.setVisibility(View.VISIBLE);
        topLeftRow.setAlpha(1f);
        topLeftRow.setTranslationY(0f);
        controlBar.setVisibility(View.VISIBLE);
        controlBar.setAlpha(1f);
        controlBar.setTranslationY(0f);
        if (clockScreen != null) {
            clockScreen.animate().cancel();
            clockScreen.setAlpha(1f);
            if (isClockMode()) {
                clockScreen.setVisibility(View.VISIBLE);
                syncClockBackdrop();
            } else {
                clockScreen.setVisibility(View.GONE);
            }
        }
        setMainFocus(true);
    }

    private final InputsController.Host inputsHost = new InputsController.Host() {
        @Override
        public void onInputsModeChanged(boolean active, boolean fullscreen) {
            boolean wasActive = inputsActive;
            inputsActive = active;
            inputsFullscreen = fullscreen;
            if (active) {
                syncVideo();
                setMainFocus(false);
                content.animate().cancel();
                content.animate().alpha(0f).translationY(contentRestY() + Ui.dp(28))
                        .setDuration(240).setInterpolator(AppTile.EASE)
                        .withEndAction(() -> {
                            if (inputsActive) content.setVisibility(View.INVISIBLE);
                        }).start();
                topLeftRow.animate().cancel();
                topLeftRow.animate().alpha(0f).translationY(-Ui.dp(18))
                        .setDuration(240).setInterpolator(AppTile.EASE).start();
                controlBar.animate().cancel();
                controlBar.animate().alpha(0f).translationY(-Ui.dp(18))
                        .setDuration(240).setInterpolator(AppTile.EASE).start();
                if (clockScreen != null && clockScreen.getVisibility() == View.VISIBLE) {
                    clockScreen.animate().cancel();
                    clockScreen.animate().alpha(0f).setDuration(240).setInterpolator(AppTile.EASE)
                            .withEndAction(() -> {
                                if (inputsActive) {
                                    clockScreen.setVisibility(View.GONE);
                                    clockScreen.cancelBackdrop();
                                }
                            }).start();
                }
                if (!inputsLive && !fullscreen) {
                    bgSharp.animate().cancel();
                    bgSharp.setVisibility(View.VISIBLE);
                    bgSharp.animate().alpha(1f).setDuration(300).setInterpolator(AppTile.EASE).start();
                    if (artKey != null) {
                        bgArt.animate().cancel();
                        bgArt.animate().alpha(1f).setDuration(300).setInterpolator(AppTile.EASE).start();
                    }
                    bgFrost.animate().cancel();
                    bgFrost.animate().alpha(0.45f).setDuration(320).setInterpolator(AppTile.EASE).start();
                }
            } else if (wasActive) {
                restoreHomeFromInputsImmediate();
            }
        }

        @Override
        public void onLiveVideoChanged(boolean live) {
            inputsLive = live;
            bgFrost.animate().cancel();
            if (live) {
                if (bgFade != null) {
                    bgFade.animate().cancel();
                    bgFade.setVisibility(View.GONE);
                    bgFade.setImageDrawable(null);
                }
                final Bitmap staleFade = pendingCrossfadeBmp;
                pendingCrossfadeBmp = null;
                if (staleFade != null) recycleBitmapSafe(staleFade);
                if (bgSharp.getAlpha() > 0f) {
                    bgSharp.animate().cancel();
                    bgSharp.animate().alpha(0f).setDuration(420).setInterpolator(AppTile.EASE).start();
                } else {
                    bgSharp.animate().cancel();
                    bgSharp.setAlpha(0f);
                }
                if (artKey != null && bgArt.getAlpha() > 0f) {
                    bgArt.animate().cancel();
                    bgArt.animate().alpha(0f).setDuration(420).setInterpolator(AppTile.EASE).start();
                } else {
                    bgArt.animate().cancel();
                    bgArt.setAlpha(0f);
                }
                if (bgFrost.getAlpha() > 0f) {
                    bgFrost.animate().alpha(0f).setDuration(360).setInterpolator(AppTile.EASE).start();
                } else {
                    bgFrost.setAlpha(0f);
                }
            } else if (inputsFullscreen) {
                // Never flash the Home wallpaper over fullscreen HDMI during a brief signal drop.
                settleArtBackdrop(true);
                bgFrost.setAlpha(0f);
            } else {
                // Start the fade-in from fully covered (alpha 0) in preview mode.
                settleArtBackdrop(true);
                bgSharp.setVisibility(View.VISIBLE);
                bgSharp.animate().alpha(1f).setDuration(300).setInterpolator(AppTile.EASE).start();
                if (artKey != null) {
                    bgArt.animate().alpha(1f).setDuration(300).setInterpolator(AppTile.EASE).start();
                }
                bgFrost.animate().alpha(inputsActive ? 0.45f : (currentRow > 0 ? 1f : 0f))
                        .setDuration(300).setInterpolator(AppTile.EASE).start();
            }
        }

        @Override
        public void onInputsExited(Runnable afterFadeIn) {
            final boolean wasCovered = inputsActive && inputsLive;
            inputsActive = false;
            inputsFullscreen = false;
            inputsLive = false;

            settleArtBackdrop(wasCovered);
            bgFrost.animate().cancel();
            content.animate().cancel();
            topLeftRow.animate().cancel();
            controlBar.animate().cancel();

            if (clockScreen != null) {
                clockScreen.animate().cancel();
                if (isClockMode()) {
                    clockScreen.setVisibility(View.VISIBLE);
                    clockScreen.animate().alpha(1f).setDuration(360).setInterpolator(Spring.PANEL).start();
                    syncClockBackdrop();
                } else {
                    clockScreen.setVisibility(View.GONE);
                    clockScreen.setAlpha(1f);
                }
            }
            content.setVisibility(View.VISIBLE);
            content.animate().scaleX(1f).scaleY(1f).alpha(1f).translationY(contentRestY())
                    .setDuration(360).setInterpolator(Spring.PANEL).start();
            topLeftRow.setVisibility(View.VISIBLE);
            topLeftRow.animate().alpha(currentRow > 0 ? 0f : 1f).translationY(currentRow > 0 ? -Ui.dp(12) : 0f)
                    .setDuration(360).setInterpolator(Spring.PANEL).start();
            controlBar.setVisibility(View.VISIBLE);
            controlBar.animate().alpha(currentRow > 0 ? 0f : 1f).translationY(currentRow > 0 ? -Ui.dp(12) : 0f)
                    .setDuration(360).setInterpolator(Spring.PANEL).start();

            setMainFocus(true);
            focusFirst();

            if (artKey != null && bgArt.getDrawable() != null) {
                bgArt.animate().alpha(1f).setDuration(300).setInterpolator(AppTile.EASE).start();
            }
            bgFrost.animate().alpha(currentRow > 0 ? 1f : 0f)
                    .setDuration(300).setInterpolator(AppTile.EASE).start();

            bgSharp.setVisibility(View.VISIBLE);
            bgSharp.animate().alpha(1f).setDuration(300).setInterpolator(AppTile.EASE)
                    .withEndAction(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        if (!inputsActive) settleArtBackdrop();
                        if (afterFadeIn != null) afterFadeIn.run();
                        if (!inputsActive) syncVideo();
                    }).start();
        }
    };

    /**
     * Spotify-style backdrop: while a song plays, its artwork fills the screen, blurred and
     * darkened. Built off the main thread; the dock and scrolled-grid frost follow it.
     */
    @Override
    public void onArtwork(Bitmap art) {
        // Players send a small placeholder while the real cover loads; keep the current
        // backdrop until the real one arrives rather than flashing to the placeholder.
        if (art != null && Math.max(art.getWidth(), art.getHeight()) < 300) return;
        String key = art == null ? null : artKey(art);
        if (key == null ? artKey == null : key.equals(artKey)) return;
        artKey = key;
        syncVideo();
        syncClockBackdrop();
        if (art == null) {
            if (bgFade != null) {
                bgFade.animate().cancel();
                bgFade.setVisibility(View.GONE);
                bgFade.setImageDrawable(null);
            }
            final Bitmap staleCrossfade = pendingCrossfadeBmp;
            pendingCrossfadeBmp = null;
            if (pendingFrostFade != null) {
                ui.removeCallbacks(pendingFrostFade);
                pendingFrostFade = null;
            }
            final Bitmap staleFrostFade = pendingFrostFadeBmp;
            pendingFrostFadeBmp = null;
            bgSharp.setImageBitmap(wallpaper);
            if (staleCrossfade != null) recycleBitmapSafe(staleCrossfade);
            bgSharp.setVisibility(View.VISIBLE);
            bgArt.animate().cancel();
            bgArt.animate().alpha(0f).setStartDelay(0).setDuration(450).withEndAction(() -> {
                if (!isDestroyed() && !isFinishing()) settleArtBackdrop();
            }).start();
            bgFrost.setImageBitmap(wallpaperSoft);
            if (staleFrostFade != null) recycleBitmapSafe(staleFrostFade);
            rebuildGlass();
            return;
        }
        Bitmap[] cached = artCache.get(key);
        if (cached != null) {
            applyArt(cached);
            return;
        }
        final Bitmap src = art.copy(Bitmap.Config.ARGB_8888, false);
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        if (!runWorker(() -> {
            Bitmap crop = null;
            try {
                if (!key.equals(artKey)) return;  // already superseded by a newer track: skip the work
                long t0 = android.os.SystemClock.uptimeMillis();
                int w = src.getWidth(), h = Math.min(src.getHeight(), Math.round(src.getWidth() * 9f / 16f));
                crop = Bitmap.createBitmap(src, 0, (src.getHeight() - h) / 2, w, h);
                // The main backdrop first, so the screen changes as soon as possible...
                // Build at screen resolution so HD artwork stays crisp and scrim gradients stay smooth.
                final Bitmap bg = Art.coverBackdrop(crop, dm);
                if (!key.equals(artKey)) {
                    recycleNow(bg);
                    return;
                }
                long t1 = android.os.SystemClock.uptimeMillis();
                ui.post(() -> {
                    if (!isDestroyed() && !isFinishing() && key.equals(artKey)) {
                        applyArt(new Bitmap[] {bg, null});
                    }
                });
                // ...then the frosted version for the scrolled grid; dock glass rebuilds from bgArt.
                final Bitmap soft = Art.toScreen(Art.blur(crop), dm);
                final Bitmap[] set = {bg, soft};
                android.util.Log.d("Halo", "backdrop " + (t1 - t0) + " ms, frost +" + (android.os.SystemClock.uptimeMillis() - t1) + " ms");
                ui.post(() -> {
                    if (isDestroyed() || isFinishing() || !key.equals(artKey)) {
                        if (!isBitmapReferenced(bg)) recycleNow(bg);
                        if (!isBitmapReferenced(soft)) recycleNow(soft);
                        return;
                    }
                    artCache.put(key, set);
                    bgFrost.setImageBitmap(soft);
                    if (pendingFrostFade != null) {
                        ui.removeCallbacks(pendingFrostFade);
                        pendingFrostFade = null;
                    }
                    final Bitmap staleFrost = pendingFrostFadeBmp;
                    pendingFrostFadeBmp = null;
                    if (staleFrost != null) recycleBitmapSafe(staleFrost);
                    rebuildGlass();
                });
            } finally {
                if (crop != null && crop != src && !crop.isRecycled()) crop.recycle();
                if (!src.isRecycled()) src.recycle();
            }
        })) {
            recycleNow(src);
        }
    }

    /** Last few artwork backdrops, so a cover that comes back (players resend) shows instantly. */
    private final java.util.LinkedHashMap<String, Bitmap[]> artCache =
            new java.util.LinkedHashMap<String, Bitmap[]>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap[]> e) {
                    return size() > 2;
                }
            };

    private void applyArt(Bitmap[] set) {
        bgArt.animate().cancel();
        boolean wasShowing = bgArt.getAlpha() > 0.99f && bgArt.getDrawable() != null;
        if (wasShowing) {
            // Already on an artwork backdrop: crossfade by fading the new one over the wallpaper
            // layer briefly showing the old picture.
            bgSharp.setImageBitmap(((android.graphics.drawable.BitmapDrawable) bgArt.getDrawable()).getBitmap());
            bgSharp.setVisibility(View.VISIBLE);
            bgArt.setAlpha(0f);
        }
        bgArt.setImageBitmap(set[0]);
        if (set[1] != null) {
            bgFrost.setImageBitmap(set[1]);
            if (pendingFrostFade != null) {
                ui.removeCallbacks(pendingFrostFade);
                pendingFrostFade = null;
            }
            final Bitmap staleFrost = pendingFrostFadeBmp;
            pendingFrostFadeBmp = null;
            if (staleFrost != null) recycleBitmapSafe(staleFrost);
            rebuildGlass();
        }
        if (inputsActive && (inputsLive || inputsFullscreen)) {
            bgArt.setAlpha(0f);
            bgSharp.setImageBitmap(wallpaper);
            bgSharp.setVisibility(View.VISIBLE);
            return;
        }
        bgArt.animate().alpha(1f).setStartDelay(0).setDuration(450).withEndAction(() -> {
            if (!isDestroyed() && !isFinishing()) settleArtBackdrop();
        }).start();
    }

    /** Cheap identity for artwork, since players resend the same picture as new bitmaps. */
    private static String artKey(Bitmap b) {
        StringBuilder k = new StringBuilder().append(b.getWidth()).append('x').append(b.getHeight());
        for (int y = 1; y < 4; y++)
            for (int x = 1; x < 4; x++) k.append(':').append(b.getPixel(b.getWidth() * x / 4, b.getHeight() * y / 4));
        return k.toString();
    }


    @Override
    public void onNowPlayingShown(boolean shown) {
        refreshCapsule();
        if (!shown && getCurrentFocus() == null && !anyOverlayOpen()) focusFirst();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        lastKeyAt = android.os.SystemClock.uptimeMillis();
        if (wallpaperPicker != null && wallpaperPicker.isOpen()) {
            if (wallpaperPicker.handleKeyEvent(e)) return true;
            int dir = direction(e.getKeyCode());
            if (dir != 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    View cur = getCurrentFocus();
                    if (cur != null && isInside(cur, wallpaperPicker)) {
                        View next = cur.focusSearch(dir);
                        if (next != null && isInside(next, wallpaperPicker)) next.requestFocus();
                    } else {
                        wallpaperPicker.focusDefault();
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (iconPicker != null && iconPicker.isOpen()) {
            if (iconPicker.handleKeyEvent(e)) return true;
            int dir = direction(e.getKeyCode());
            if (dir != 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    View cur = getCurrentFocus();
                    if (cur != null && isInside(cur, iconPicker)) {
                        View next = cur.focusSearch(dir);
                        if (next != null && isInside(next, iconPicker)) next.requestFocus();
                    } else {
                        iconPicker.focusDefault();
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (appStore != null && appStore.isOpen()) {
            if (appStore.handleKeyEvent(e)) return true;
            int dir = direction(e.getKeyCode());
            if (dir != 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    View cur = getCurrentFocus();
                    if (cur != null && isInside(cur, appStore)) {
                        View next = cur.focusSearch(dir);
                        if (next != null && isInside(next, appStore)) next.requestFocus();
                    } else {
                        appStore.focusDefault();
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (homeSettings.isOpen()) {
            if (homeSettings.handleKeyEvent(e)) return true;
            int code = e.getKeyCode();
            int dir = direction(code);
            if (dir != 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    View cur = getCurrentFocus();
                    if (cur != null && isInside(cur, homeSettings)) {
                        View next = cur.focusSearch(dir);
                        if (next != null && isInside(next, homeSettings)) next.requestFocus();
                    }
                }
                return true;  // the overlay owns navigation; the home screen never reacts
            }
            // OK/ENTER/input keys: let the view hierarchy handle them (row onClick, EditText).
            return super.dispatchKeyEvent(e);
        }
        if (spotlight != null && spotlight.isOpen()) {
            if (spotlight.handleKeyEvent(e)) return true;
            int dir = direction(e.getKeyCode());
            if (dir != 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    View cur = getCurrentFocus();
                    if (cur != null && isInside(cur, spotlight)) {
                        View next = cur.focusSearch(dir);
                        if (next != null && isInside(next, spotlight)) next.requestFocus();
                    } else {
                        spotlight.focusDefault();
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (inputs != null && inputs.isActive()) {
            if (inputs.dispatchKeyEvent(e)) return true;
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            int code = e.getKeyCode();
            if (code == KeyEvent.KEYCODE_VOICE_ASSIST || code == KeyEvent.KEYCODE_ASSIST
                    || code == KeyEvent.KEYCODE_SEARCH) {
                openSpotlight(true);
                return true;
            }
            if (fx != null) {
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) fx.select();
                else if (code == KeyEvent.KEYCODE_BACK) fx.back();
            }
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && nowPlaying.poke()) return true;
        if (moving != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                switch (e.getKeyCode()) {
                    case KeyEvent.KEYCODE_DPAD_LEFT: moveBy(-1); break;
                    case KeyEvent.KEYCODE_DPAD_RIGHT: moveBy(1); break;
                    case KeyEvent.KEYCODE_DPAD_UP: moveBy(-GridPanel.COLS); break;
                    case KeyEvent.KEYCODE_DPAD_DOWN: moveBy(GridPanel.COLS); break;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_BACK:
                        endMove();
                        break;
                    default:
                        return super.dispatchKeyEvent(e);
                }
            }
            return true;
        }
        // Top bar: step explicitly through weather ↔ capsule buttons (they may still be mid-
        // expansion, with zero width, so focus search can't find them).
        if (e.getAction() == KeyEvent.ACTION_DOWN && !anyOverlayOpen() && moving == null) {
            int dir = direction(e.getKeyCode());
            View cur = getCurrentFocus();
            if ((dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT) && cur != null
                    && (cur == weather || isInside(cur, controlBar))) {
                List<View> bar = new ArrayList<>();
                if (weather.getVisibility() == View.VISIBLE) bar.add(weather);
                for (int b : new int[] {ControlBar.AUDIO, ControlBar.HEADPHONES,
                        ControlBar.CONTROLS, ControlBar.PROFILE}) {
                    View v = controlBar.buttons[b];
                    if (v != null && v.getVisibility() == View.VISIBLE) bar.add(v);
                }
                int i = bar.indexOf(cur) + (dir == View.FOCUS_LEFT ? -1 : 1);
                if (i < 0) openSidebar(cur);
                else if (i < bar.size()) {
                    View target = bar.get(i);
                    if (isInside(target, controlBar)) {
                        barExpanded = true;
                        controlBar.setExpanded(true);
                    }
                    target.requestFocus();
                }
                return true;
            }
            // Up to the top row goes to whichever side is nearer: the weather pill on the left
            // half of the screen, the top-right capsule on the right half.
            if (dir == View.FOCUS_UP && cur != null && weather.getVisibility() == View.VISIBLE
                    && (isInside(cur, nowPlaying) || (cur instanceof AppTile && grid.tiles.indexOf(cur) >= 0
                        && grid.tiles.indexOf(cur) < GridPanel.COLS && !nowPlaying.hasMedia()))) {
                int[] l = new int[2];
                cur.getLocationOnScreen(l);
                boolean leftSide = l[0] + cur.getWidth() / 2 < getResources().getDisplayMetrics().widthPixels / 2;
                if (leftSide) weather.requestFocus();
                else controlBar.buttons[ControlBar.PROFILE].requestFocus();
                return true;
            }
            if (dir == View.FOCUS_DOWN && cur == weather) {
                if (nowPlaying.hasMedia()) nowPlaying.requestFocus(); else focusFirst();
                return true;
            }
        }
        if (weatherPanel.isOpen() && direction(e.getKeyCode()) != 0) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN) weatherPanel.hide();
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && (menu.isOpen() || appMenu.isOpen())) {
            int dir = direction(e.getKeyCode());
            View cur = getCurrentFocus();
            if (dir != 0 && cur != null) {
                View next = cur.focusSearch(dir);
                View box = menu.isOpen() ? menu : appMenu;
                if (next == null || !isInside(next, box)) return true;
            }
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && !menu.isOpen() && !appMenu.isOpen()) {
            int dir = direction(e.getKeyCode());
            View cur = getCurrentFocus();
            if (dir != 0 && cur != null) {
                if (!sidebar.isOpen() && !dropdown.isOpen() && !weatherPanel.isOpen()
                        && dir == View.FOCUS_RIGHT && cur instanceof AppTile) {
                    int idx = grid.tiles.indexOf(cur);
                    if (idx >= 0 && (idx + 1) % GridPanel.COLS == 0 && idx + 1 < grid.tiles.size()) {
                        grid.tiles.get(idx + 1).requestFocus();
                        return true;
                    }
                }
                View next = cur.focusSearch(dir);
                // Left at the grid's edge opens the sidebar; it must not hop up to the weather pill.
                if (next == null || (dir == View.FOCUS_LEFT && next == weather && cur != weather)
                        || (sidebar.isOpen() && !isInside(next, sidebar))
                        || (dropdown.isOpen() && !isInside(next, dropdown))) {
                    if (sidebar.isOpen()) {
                        if (dir == View.FOCUS_RIGHT) sidebar.close();
                        return true;
                    }
                    if (dropdown.isOpen()) {
                        if ((dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT)
                                && "brightness_slider".equals(cur.getTag())) {
                            return super.dispatchKeyEvent(e);
                        }
                        if (dir == View.FOCUS_UP) dropdown.hide();
                        return true;
                    }
                    if (dir == View.FOCUS_LEFT) {
                        openSidebar(cur);
                        return true;
                    }
                    if (cur instanceof AppTile) {
                        if (fx != null) fx.edge();
                        ((AppTile) cur).nudge(dir == View.FOCUS_RIGHT ? 1 : 0,
                                dir == View.FOCUS_UP ? -1 : dir == View.FOCUS_DOWN ? 1 : 0);
                        return true;
                    }
                }
                // The tile being left gets a tug toward the new one; the system then moves focus
                // (and plays the TV's own navigation sound).
                if (cur instanceof AppTile && next instanceof AppTile) {
                    ((AppTile) cur).tug(dir == View.FOCUS_RIGHT ? 1 : dir == View.FOCUS_LEFT ? -1 : 0,
                            dir == View.FOCUS_DOWN ? 1 : dir == View.FOCUS_UP ? -1 : 0);
                }
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private static int direction(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return View.FOCUS_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return View.FOCUS_DOWN;
            default: return 0;
        }
    }

    @Override
    public void onBackPressed() {
        if (wallpaperPicker != null && wallpaperPicker.isOpen()) wallpaperPicker.close();
        else if (iconPicker != null && iconPicker.isOpen()) iconPicker.close();
        else if (appStore != null && appStore.isOpen()) appStore.close();
        else if (homeSettings.isOpen()) homeSettings.close();
        else if (inputs != null && inputs.isActive()) inputs.exitAnimated();
        else if (spotlight != null && spotlight.isOpen()) {
            spotlight.close();
            return;
        }
        else if (weatherPanel.isOpen()) weatherPanel.hide();
        else if (appMenu.isOpen()) appMenu.hide();
        else if (menu.isOpen()) menu.hide(true);
        else if (dropdown.isOpen()) {
            if (ccSubPanel) {
                ccSubPanel = false;
                dropdown.hide();
                ui.post(() -> openPanel(ControlBar.CONTROLS, controlBar.buttons[ControlBar.CONTROLS]));
            } else {
                dropdown.hide();
            }
        }
        else if (sidebar.isOpen()) sidebar.close();
        else if (currentRow > 0 || !(getCurrentFocus() instanceof AppTile)) focusFirst();
        // Never leave the home screen.
    }

    // ---- sidebar -------------------------------------------------------------------------

    private void openSidebar(View from) {
        sidebarReturn = from;
        setMainFocus(false);
        sidebar.open(profileName(), clockText(), snapshotBlurred());
    }

    private void markSnapDirty() {
        snapDirty = true;
        snapVersion++;
        final Bitmap stale = cachedSnap;
        cachedSnap = null;
        if (stale != null && !stale.isRecycled()) stale.recycle();
        scheduleSnapRefresh();
    }

    private void scheduleSnapRefresh() {
        if (!snapDirty || snapBuilding || isFinishing() || isDestroyed()) return;
        ui.removeCallbacks(snapRefreshTask);
        ui.postDelayed(snapRefreshTask, 140);
    }

    private static final long SNAP_IDLE_MS = 600;
    private long lastKeyAt;

    private final Runnable snapRefreshTask = new Runnable() {
        @Override
        public void run() {
            if (!snapDirty || snapBuilding || isFinishing() || isDestroyed()) return;
            if (anyOverlayOpen() || inputsActive) return;
            // The capture reads back the video and draws the screen on this thread; wait for a
            // pause in remote presses rather than dropping frames in the middle of navigation.
            if (android.os.SystemClock.uptimeMillis() - lastKeyAt < SNAP_IDLE_MS) {
                ui.removeCallbacks(this);
                ui.postDelayed(this, SNAP_IDLE_MS);
                return;
            }
            snapBuilding = true;
            final int version = snapVersion;
            final Bitmap raw = captureHomeSnapshot();
            if (raw == null) {
                snapBuilding = false;
                return;
            }
            boolean started = runWorker(() -> {
                if (!GlassConfig.lighterMode()) Art.vibrantBlur(raw, 3, 3);
                ui.post(() -> {
                    snapBuilding = false;
                    if (isFinishing() || isDestroyed()) {
                        if (!raw.isRecycled()) raw.recycle();
                        return;
                    }
                    if (version != snapVersion) {
                        if (!raw.isRecycled()) raw.recycle();
                        if (snapDirty) scheduleSnapRefresh();
                        return;
                    }
                    Bitmap old = cachedSnap;
                    cachedSnap = raw;
                    snapDirty = false;
                    if (old != null && old != raw && !old.isRecycled()) old.recycle();
                });
            });
            if (!started) {
                snapBuilding = false;
                if (!raw.isRecycled()) raw.recycle();
            }
        }
    };

    /** A small blurred picture of the screen as it is now, for frosted panels to sit on. */
    /**
     * The menus' blurred home snapshot for overlays outside this activity (the volume HUD), or
     * null when Halo is not in front. Main thread; the caller owns the returned bitmap.
     */
    static Bitmap overlayBackdrop() {
        HomeActivity a = current;
        if (a == null || !inFront || a.root == null || a.isFinishing()) return null;
        // TV inputs: the cached home snapshot is the old wallpaper, not what's on screen.
        if (a.inputsActive) return null;
        return a.snapshotBlurred();
    }

    /**
     * True when live HDMI video is behind overlays (TV inputs here, or the full-screen
     * InputActivity). TvView can't be sampled, so overlays use InputsController's translucent
     * live glass there instead of a snapshot.
     */
    static boolean liveInputBehindOverlay() {
        if (InputActivity.showing) return true;
        HomeActivity a = current;
        return a != null && inFront && a.inputsActive && a.inputsLive;
    }

    private Bitmap snapshotBlurred() {
        boolean liveVideo = videoBg != null && videoBg.isRendering();
        Bitmap cached = cachedSnap;
        if (!liveVideo && !snapDirty && cached != null && !cached.isRecycled()) {
            try {
                return cached.copy(Bitmap.Config.ARGB_8888, false);
            } catch (RuntimeException ignored) {
            }
        }
        // First use before the precomputed cache is ready (or when dirty / live video): compute synchronously.
        Bitmap b = captureHomeSnapshot();
        if (b != null && !GlassConfig.lighterMode()) Art.vibrantBlur(b, 3, 3);
        if (!liveVideo && b != null && pendingCrossfadeBmp == null && pendingFrostFade == null) {
            try {
                Bitmap copy = b.copy(Bitmap.Config.ARGB_8888, false);
                Bitmap old = cachedSnap;
                cachedSnap = copy;
                snapDirty = false;
                snapVersion++;
                if (old != null && old != copy && !old.isRecycled()) old.recycle();
            } catch (RuntimeException ignored) {
            }
        }
        return b;
    }

    /** Small unblurred screen capture; blurring happens off the main thread. */
    private Bitmap captureHomeSnapshot() {
        try {
            int rw = root.getWidth(), rh = root.getHeight();
            if (rw <= 0 || rh <= 0) return null;
            int w = Math.max(1, rw / 5), h = Math.max(1, rh / 5);
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            Bitmap vid = (videoBg != null && videoBg.getVisibility() == View.VISIBLE
                    && videoBg.getAlpha() > 0.1f && videoBg.isAvailable())
                    ? videoBg.getBitmap(w, h) : null;
            if (vid != null) {
                float va = videoBg.getAlpha();
                if (va < 0.99f) {
                    int save = c.save();
                    c.scale(w / (float) rw, h / (float) rh);
                    drawLayer(c, bgSharp);
                    c.restoreToCount(save);
                    android.graphics.Paint vp = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                    vp.setAlpha(Math.round(va * 255));
                    c.drawBitmap(vid, 0, 0, vp);
                } else {
                    c.drawBitmap(vid, 0, 0, null);
                }
                vid.recycle();
                c.scale(w / (float) rw, h / (float) rh);
            } else {
                c.scale(w / (float) rw, h / (float) rh);
                drawLayer(c, bgSharp);
            }
            drawLayer(c, bgArt);
            drawLayer(c, bgFrost);
            drawLayer(c, content);
            drawLayer(c, controlBar);
            drawLayer(c, topLeftRow);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private static void drawLayer(android.graphics.Canvas c, View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        float a = v.getAlpha();
        if (a <= 0.01f) return;
        int save = c.save();
        c.translate(v.getLeft() + v.getTranslationX(), v.getTop() + v.getTranslationY());
        if (a < 0.99f) c.saveLayerAlpha(0f, 0f, v.getWidth(), v.getHeight(), Math.round(a * 255));
        v.draw(c);
        c.restoreToCount(save);
    }

    @Override
    public void onSidebarClosed() {
        if (snapDirty) scheduleSnapRefresh();
        if (anyOverlayOpen()) return;
        setMainFocus(true);
        if (sidebarReturn != null && sidebarReturn.isShown()) sidebarReturn.requestFocus(); else focusFirst();
    }

    public void showHomeScreenSettings() {
        openHomeSettings();
    }

    @Override
    public void openSpotlight(boolean voiceMode) {
        if (moving != null) endMove();
        if (menu != null && menu.isOpen()) menu.hide(false);
        if (appMenu != null && appMenu.isOpen()) appMenu.hide();
        if (weatherPanel != null && weatherPanel.isOpen()) weatherPanel.hide();
        if (dropdown != null && dropdown.isOpen()) {
            ccSubPanel = false;
            dropdown.hide();
        }
        if (sidebar != null && sidebar.isOpen()) sidebar.close();
        spotlightReturn = getCurrentFocus();
        setMainFocus(false);
        spotlight.open(voiceMode, snapshotBlurred());
    }

    @Override
    public void onSpotlightClosed() {
        if (snapDirty) scheduleSnapRefresh();
        if (anyOverlayOpen()) return;
        setMainFocus(true);
        if (spotlightReturn != null && spotlightReturn.isShown()) spotlightReturn.requestFocus();
        else focusFirst();
    }

    @Override
    public List<AppEntry> allApps() {
        return repo != null ? repo.loadAll() : apps;
    }

    @Override
    public void openWifiMenu() {
        openSubPanel(PANEL_WIFI);
    }

    @Override
    public void openDisplayMenu() {
        openSubPanel(PANEL_DISPLAY);
    }

    @Override
    public void openRotation() {
        showRotation();
    }

    @Override
    public void openHiddenApps() {
        showHidden();
    }

    @Override
    public void resetLayout() {
        repo.reset();
        focused = null;
        reload();
    }

    @Override
    public void openAppStore() {
        // Fire OS's Amazon Appstore is the authoritative catalog for this device: it
        // filters listings against the TV's Android version, ABI, and feature support.
        // Prefer it over Halo's APK catalog whenever the Fire TV store is available.
        Intent fireStore = new Intent(Intent.ACTION_MAIN)
                .setClassName("com.amazon.venezia", "com.amazon.venezia.ade.ADEHomeActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        if (fireStore.resolveActivity(getPackageManager()) != null) {
            try {
                startActivity(fireStore);
                return;
            } catch (Exception ignored) {
                // Fall through to Halo's catalog if this Fire OS build blocks the activity.
            }
        }
        setMainFocus(false);
        appStore.open(snapshotBlurred());
    }

    private void openIconPicker(AppEntry e) {
        setMainFocus(false);
        iconPicker.open(e, snapshotBlurred());
    }

    @Override
    public void openHomeSettings() {
        setMainFocus(false);
        homeSettings.open(snapshotBlurred());
    }

    @Override
    public void openWallpaperPicker() {
        setMainFocus(false);
        wallpaperPicker.open(snapshotBlurred());
    }

    // ---- Control Center ------------------------------------------------------------------

    @Override
    public void openPanel(int which, View anchor) {
        if (anchor != null && anchor.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) anchor.getBackground()).triggerGlow(0.5f, 0.5f);
        } else if (controlBar != null && controlBar.getBackground() instanceof FrostDrawable
                && (anchor == null || isInside(anchor, controlBar))) {
            ((FrostDrawable) controlBar.getBackground()).triggerGlow(0.5f, 0.5f);
        }
        ccSubPanel = (which == PANEL_WIFI || which == PANEL_DISPLAY);
        Dropdown d = dropdown.begin(snapshotBlurred(), Dropdown.CC_WIDTH);
        switch (which) {
            case ControlBar.AUDIO: buildAudio(d); break;
            case ControlBar.HEADPHONES: buildHeadphones(d); break;
            case ControlBar.CONTROLS: buildControls(d); break;
            case PANEL_WIFI: ControlPanels.buildWifi(this, d, () -> openSubPanel(PANEL_WIFI), then(() -> Actions.wifi(this))); break;
            case PANEL_DISPLAY: ControlPanels.buildDisplay(this, d, fx, then(() -> Actions.display(this))); break;
            default: buildProfile(d);
        }
        setMainFocus(false);
        d.show(() -> {
            ccSubPanel = false;
            if (snapDirty) scheduleSnapRefresh();
            setMainFocus(true);
            if (!menu.isOpen()) {
                if (anchor != null && anchor.isShown()) anchor.requestFocus();
                else if (!anyOverlayOpen()) focusFirst();
            }
        });
    }

    private void openSubPanel(int which) {
        if (dropdown.isOpen()) {
            dropdown.hide();
            ui.post(() -> openPanel(which, controlBar.buttons[ControlBar.CONTROLS]));
        } else {
            openPanel(which, controlBar.buttons[ControlBar.CONTROLS]);
        }
    }

    /** Closes the panel, then runs the action (used for anything that leaves the panel). */
    private Runnable then(Runnable r) {
        return () -> {
            dropdown.hide();
            r.run();
        };
    }

    /** tvOS 26 Control Center: Power Off, Wi-Fi, Do Not Disturb, AirPlay, Sleep Timer, shortcuts. */
    private void buildControls(Dropdown d) {
        d.ccGrid();
        d.ccLarge(0, 0, R.drawable.ic_power, "Power Off", then(() -> Actions.sleep(this)));
        String net = networkName();
        d.ccWide(0, 2, "Ethernet".equals(net) ? R.drawable.ic_ethernet : R.drawable.ic_wifi, 0xFF0A84FF,
                "Ethernet".equals(net) ? "Ethernet" : "Wi-Fi", "Ethernet".equals(net) ? "Connected" : net,
                () -> openSubPanel(PANEL_WIFI));
        d.ccWide(1, 2, R.drawable.ic_dnd, MediaListener.dndOn(this) ? 0xFF8E7CFF : 0xFFFFFFFF,
                "Do Not Disturb", null, then(() -> {
                    boolean on = !MediaListener.dndOn(this);
                    if (MediaListener.setDnd(this, on)) {
                        Toast.makeText(this, "Do Not Disturb " + (on ? "on" : "off"), Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "Do Not Disturb isn't available", Toast.LENGTH_SHORT).show();
                    }
                }));
        d.ccWide(2, 0, R.drawable.ic_airplay, 0xFFFFFFFF, "AirPlay", null, then(() -> Actions.airplay(this)));
        final TextView[] timer = new TextView[1];
        timer[0] = d.ccWide(2, 2, R.drawable.ic_timer, SleepTimer.remaining(this) > 0 ? 0xFFFF9F0A : 0xFFFFFFFF,
                "Sleep Timer", SleepTimer.remaining(this) > 0 ? SleepTimer.label(this) : null, () -> {
            SleepTimer.cycle(this);
            Toast.makeText(this, "Sleep Timer: " + SleepTimer.label(this), Toast.LENGTH_SHORT).show();
        });
        d.ccSmall(3, 0, R.drawable.ic_photo, "Art Mode", then(() -> Actions.start(this, new Intent(this, ArtModeActivity.class))));
        d.ccSmall(3, 1, R.drawable.ic_brightness, "Display", () -> openSubPanel(PANEL_DISPLAY));
        d.ccSmall(3, 2, R.drawable.ic_tv, "TV Inputs", then(this::openInputs));
        d.ccSmall(3, 3, R.drawable.ic_gear, "Settings", then(() -> Actions.settings(this)));
    }

    private String networkName() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null) return "Not Connected";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            @SuppressWarnings("deprecation")
            String ssid = getSystemService(WifiManager.class).getConnectionInfo().getSSID();
            return ssid == null || ssid.contains("unknown ssid") ? "Connected" : ssid.replace("\"", "");
        } catch (Exception e) {
            return "Connected";
        }
    }

    private String pairedSummary() {
        try {
            BluetoothManager bm = getSystemService(BluetoothManager.class);
            int n = bm.getAdapter().getBondedDevices().size();
            return n == 0 ? "None paired" : n + " paired";
        } catch (Exception e) {
            return "Bluetooth";
        }
    }

    /** Strips the media type and extension from the selected local wallpaper name. */
    private String prettyWallpaper() {
        String name = Scenery.resolveName(this, prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER));
        if (name.isEmpty()) return "No wallpaper";
        return name.replaceFirst("^(Photo|Video): ", "").replaceFirst("\\.[^.]+$", "");
    }

    /** Now playing: track, transport and volume, laid out as even tile rows. */
    private void buildAudio(Dropdown d) {
        if (nowPlaying.hasSession()) {
            d.header(R.drawable.ic_music, nowPlaying.title(), nowPlaying.subtitle());
            if (!nowPlaying.hasMedia()) {
                d.row(R.drawable.ic_home, "Show on Home Screen", null, then(nowPlaying::showOnHome));
            }
            d.tiles(new int[] {R.drawable.ic_prev, nowPlaying.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play,
                            R.drawable.ic_next},
                    new String[] {null, null, null},
                    new Runnable[] {nowPlaying::previous, nowPlaying::playPause, nowPlaying::next}, 48);
            d.row(R.drawable.ic_music, "Open in " + nowPlaying.sourceApp(), null, then(nowPlaying::open));
        } else {
            d.header(R.drawable.ic_music, "Not Playing", null);
        }
        d.section("Volume");
        d.tiles(new int[] {R.drawable.ic_voldown, R.drawable.ic_mute, R.drawable.ic_volup},
                new String[] {null, null, null},
                new Runnable[] {
                        () -> Actions.volume(this, AudioManager.ADJUST_LOWER),
                        () -> Actions.volume(this, AudioManager.ADJUST_TOGGLE_MUTE),
                        () -> Actions.volume(this, AudioManager.ADJUST_RAISE)}, 48);
    }

    /** Connected headphones, like the AirPods panel on tvOS. */
    private void buildHeadphones(Dropdown d) {
        String name = headphoneName();
        d.header(R.drawable.ic_headphones, name != null ? name : "Headphones", name != null ? "Connected" : "Not connected");
        d.tiles(new int[] {R.drawable.ic_voldown, R.drawable.ic_mute, R.drawable.ic_volup},
                new String[] {null, null, null},
                new Runnable[] {
                        () -> Actions.volume(this, AudioManager.ADJUST_LOWER),
                        () -> Actions.volume(this, AudioManager.ADJUST_TOGGLE_MUTE),
                        () -> Actions.volume(this, AudioManager.ADJUST_RAISE)}, 48);
        d.row(R.drawable.ic_bluetooth, "Bluetooth Settings…", null, then(() -> Actions.bluetooth(this)));
    }

    /** Name of the connected Bluetooth headphones, or null. */
    private String headphoneName() {
        AudioManager am = getSystemService(AudioManager.class);
        for (android.media.AudioDeviceInfo dev : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = dev.getType();
            if (t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || t == 26 /* TYPE_BLE_HEADSET */) {
                return String.valueOf(dev.getProductName());
            }
        }
        return null;
    }

    private void refreshCapsule() {
        controlBar.setContext(nowPlaying.hasSession(), headphoneName() != null);
        linkWeather();
    }

    /** Your account. */
    private void buildProfile(Dropdown d) {
        d.header(R.drawable.ic_home, profileName(), "Halo Home");
        d.row(R.drawable.ic_grid, "Applications", null, then(() -> Actions.apps(this)));
        d.row(R.drawable.ic_gear, "Device Settings", null, then(() -> Actions.settings(this)));
    }

    // ---- moving --------------------------------------------------------------------------

    private void startMove(AppTile t) {
        moving = t;
        t.requestFocus();
        t.wiggle(true);
        moveHint.setVisibility(View.VISIBLE);
        moveHint.setAlpha(0f);
        moveHint.animate().alpha(1f).setDuration(200).start();
    }

    private void moveBy(int delta) {
        int i = grid.tiles.indexOf(moving);
        int j = Math.max(0, Math.min(grid.tiles.size() - 1, i + delta));
        if (i == j) {
            moving.nudge(Math.abs(delta) == 1 ? delta : 0, Math.abs(delta) > 1 ? Integer.signum(delta) : 0);
            return;
        }
        List<AppTile> order = new ArrayList<>(grid.tiles);
        Map<AppTile, int[]> before = new HashMap<>();
        for (AppTile t : order) before.put(t, new int[] {t.getLeft(), t.getTop()});
        order.add(j, order.remove(i));
        apps.add(j, apps.remove(i));
        grid.setTiles(order);
        moving.requestFocus();
        grid.post(() -> {
            for (AppTile t : order) {
                int[] p = before.get(t);
                float ox = p[0] - t.getLeft(), oy = p[1] - t.getTop();
                if (ox == 0 && oy == 0) continue;
                t.setTranslationX(ox);
                t.setTranslationY(oy);
                t.animate().translationX(0).translationY(0).setDuration(240)
                        .setInterpolator(AppTile.EASE).start();
            }
            onTileFocused(moving);
        });
    }

    private void endMove() {
        moving.wiggle(false);
        moving = null;
        saveOrder();
        moveHint.animate().alpha(0f).setDuration(150).withEndAction(() -> moveHint.setVisibility(View.GONE));
    }

    private void saveOrder() {
        // Keep hidden apps' positions in the saved order too.
        List<AppEntry> all = new ArrayList<>(apps);
        for (AppEntry e : repo.loadAll()) if (!all.contains(e)) all.add(e);
        repo.saveOrder(all);
    }

    // ---- menus ---------------------------------------------------------------------------

    private void openMenu(String title, String sub, String[] items, IntConsumer pick) {
        final AppTile back = focused;
        setMainFocus(false);
        Runnable restore = () -> {
            setMainFocus(true);
            if (back != null && back.getParent() != null) back.requestFocus(); else focusFirst();
        };
        menu.show(title, sub, items, snapshotBlurred(), i -> {
            setMainFocus(true);
            pick.accept(i);
            if (!menu.isOpen() && moving == null) restore.run();
        }, restore);
    }

    /** tvOS-style context menu beside the held icon. */
    private void showAppOptions(AppTile t) {
        AppEntry e = t.app;
        boolean system = isSystem(e.pkg);
        List<AppMenu.Item> items = new ArrayList<>();
        items.add(new AppMenu.Item("Move", R.drawable.ic_move, false, () -> startMove(t)));
        items.add(new AppMenu.Item("Customize Icon", R.drawable.ic_brush, false, () -> openIconPicker(e)));
        items.add(new AppMenu.Item("Close App", R.drawable.ic_close, false, () -> closeApp(e)));
        items.add(new AppMenu.Item("Hide from Home Screen", R.drawable.ic_hide, false, () -> {
            repo.setHidden(e.key, true);
            focused = null;
            reload();
        }));
        if (!AppRepo.STORE_PKG.equals(e.pkg)) {
            items.add(new AppMenu.Item("App Info", R.drawable.ic_info, false, () -> Actions.start(this,
                    new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", e.pkg, null)))));
        }
        if (!system && !AppRepo.STORE_PKG.equals(e.pkg)) {
            items.add(new AppMenu.Item("Delete App", R.drawable.ic_trash, true, () -> Actions.start(this,
                    new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", e.pkg, null)))));
        }
        setMainFocus(false);
        appMenu.show(t, e.label, items, snapshotBlurred(), () -> {
            if (iconPicker != null && iconPicker.isOpen()) return;
            setMainFocus(true);
            if (moving == null && t.getParent() != null) t.requestFocus();
        });
    }

    /**
     * Closes an app running in the background (Halo is in front while the menu is open, so the
     * app is). Android only lets launchers end background processes; a player with an active
     * notification, like music still playing, may keep running.
     */
    private void closeApp(AppEntry e) {
        if (nowPlaying.hasMedia() && e.pkg.equals(String.valueOf(nowPlaying.sourcePackage()))) nowPlaying.stopPlayback();
        if (e.pkg.equals(lastLaunched)) {
            // Android shields the most recently used app from launchers, so hand over to its
            // settings page, where Force stop closes it.
            Actions.start(this, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", e.pkg, null)));
            Toast.makeText(this, "Choose Force stop to close " + e.label, Toast.LENGTH_LONG).show();
            return;
        }
        getSystemService(android.app.ActivityManager.class).killBackgroundProcesses(e.pkg);
        Toast.makeText(this, e.label + " closed", Toast.LENGTH_SHORT).show();
    }

    private List<AppEntry> hiddenEntries(Set<String> hidden) {
        List<AppEntry> out = new ArrayList<>();
        for (AppEntry e : repo.loadAll()) if (hidden.contains(e.key)) out.add(e);
        return out;
    }

    private void showHidden() {
        List<AppEntry> list = hiddenEntries(repo.hidden());
        if (list.isEmpty()) {
            Toast.makeText(this, "No hidden apps", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = list.get(i).label;
        openMenu("Hidden Apps", "Choose an app to show it again", names, i -> {
            repo.setHidden(list.get(i).key, false);
            reload();
        });
    }

    private boolean isSystem(String pkg) {
        try {
            return (getPackageManager().getApplicationInfo(pkg, 0).flags
                    & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Exception e) {
            return true;
        }
    }
}
