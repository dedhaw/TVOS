package com.halo.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.DecelerateInterpolator;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Fire OS keeps HOME bound to Amazon's protected launcher and handles the HOME key before any
 * accessibility filter sees it, so this service waits for Amazon's home window and replaces it.
 *
 * A plain startActivity right after a HOME press is held back by Android's five-second
 * app-switch delay. An alarm-fired PendingIntent is sent by system_server, which is exempt,
 * so {@link #home} launches through an alarm. That alarm only fires at once with
 * {@code min_futurity=0}, set in global {@code alarm_manager_constants} up to Android 11 and in
 * DeviceConfig {@code alarm_manager} from Android 12.
 *
 * Amazon's home is covered with a plain overlay until ours has drawn, so it never shows.
 *
 * Android 11 refuses an activity start from an app with no visible window, even one sent
 * through system_server by an alarm ("Background activity start ... callingUidHasAnyVisibleWindow:
 * false"). The cover is such a window, so the launch waits until the cover has reached the
 * window manager: {@link #launchWhenCovered} fires it from the cover's first draw pass.
 * Android 14 counts the cover only once the window manager has shown its surface, a frame or
 * more after that draw, so there the alarm is set {@link #SHOWN_DELAY_MS} later.
 *
 * Going to standby, Fire OS 7 brings Amazon's home to the front with the screen already off.
 * The launch alarm is a wakeup alarm because Android holds back other alarms for minutes while
 * the screen is off, so ours came back up to three minutes into standby, or not before the wake.
 * Waking resumes whatever was on screen without a new window event. If the last window was
 * Amazon's home screen, ours is brought up at once. Amazon's other launcher screens, such as
 * its settings grid, are left alone, as is a wake before any window was seen.
 *
 * After a long idle standby Fire OS 7 can raise its home behind the dark panel with no window
 * event at all: the last window Guard saw is then ours, yet ours is not in front at the wake.
 * Ours is brought up if it has still not resumed {@link #UNSEEN_WAKE_MS} later. A wake into
 * an app is left alone: its window was the last one seen.
 */
public final class Guard extends AccessibilityService {
    static final String AMAZON = "com.amazon.tv.launcher";
    private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
    private static final String AMAZON_HOME_LEGACY = "com.amazon.tv.launcher.ui.HomeActivity";
    private static final String HOME_STARTER = "com.amazon.firehomestarter";
    private static final String PROFILE_PICKER = "com.amazon.ftv.profilepicker";
    private static final long COVER_MAX_MS = 2500;
    private static final long PRE_COVER_MAX_MS = 1200;
    private static final long UNCOVER_MS = 200;
    private static final long UNCOVER_FAST_MS = 120;
    private static final String COVER_CACHE_FILE = "guard_cover.jpg";
    private static final DecelerateInterpolator UNCOVER_EASE = new DecelerateInterpolator(2.0f);
    private static final int COVER_FALLBACK_COLOR = 0xFF10141E;
    private static final long LAUNCH_FALLBACK_MS = 150;
    private static final long SHOWN_DELAY_MS = Build.VERSION.SDK_INT >= 34 ? 300 : 0;
    /** Ours normally resumes before the screen-on broadcast; this only waits for a late resume. */
    private static final long UNSEEN_WAKE_MS = 1000;
    private static final int TRACE_SIZE = 40;
    private static final String PREF_DIM_PCT = "dim_pct";
    private static final float MAX_DIM_ALPHA = 0.78f;

    private static volatile boolean paused;
    private static volatile Bitmap coverBackdrop;
    private static volatile Guard running;

    private static final Object CACHE_LOCK = new Object();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable uncover = this::uncover;
    private final Runnable launch = () -> {
        clearPreDraw();
        home(this);
    };
    private final HomeRetry homeRetry = new HomeRetry();
    private final Runnable retry = this::retryHome;
    private final Runnable unseenWake = this::unseenWake;
    private final String[] trace = new String[TRACE_SIZE];
    private int traceNext;
    private WindowManager wm;
    private WindowManager.LayoutParams coverLp;
    private WindowManager.LayoutParams dimLp;
    private VolumeHud volumeHud;
    private View cover;
    private View dimmer;
    private BitmapDrawable coverDrawable;
    private int coverGen;
    private volatile boolean covering;
    private ViewTreeObserver.OnPreDrawListener pendingDraw;
    private boolean onAmazonHome;
    /** The last window seen was our home screen; false until one is seen. */
    private boolean lastSawHome;
    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            handler.removeCallbacks(unseenWake);
            log("screen on");
            if (!HomeActivity.inFront && !paused) {
                if (onAmazonHome) launchWhenCovered();
                else if (lastSawHome) handler.postDelayed(unseenWake, UNSEEN_WAKE_MS);
            }
        }
    };
    private final BroadcastReceiver closeDialogs = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (paused || running != Guard.this || i == null) return;
            String reason = i.getStringExtra("reason");
            if ("homekey".equals(reason)) {
                onHomeKeyPressed();
            }
        }
    };

    /** Sets a pre-blurred wallpaper backdrop for the cover overlay so it avoids black flashes. */
    static void setCoverBackdrop(Bitmap b) {
        Guard g = running;
        if (g != null) {
            g.handler.post(() -> g.applyCoverBackdrop(b));
        } else {
            Bitmap old = coverBackdrop;
            coverBackdrop = b;
            if (old != null && old != b && !old.isRecycled()) old.recycle();
        }
    }

    /** Lets Amazon's home stay on screen until the user leaves it. */
    static void pause() {
        paused = true;
        if (running != null) running.cancelRetry();
    }

    static boolean isPaused() {
        return paused;
    }

    static boolean isCovering() {
        Guard g = running;
        return g != null && g.covering;
    }

    /** Returns the persisted global software-dimmer brightness percentage (5..100). */
    static int getDimLevel(Context c) {
        int pct = c.getSharedPreferences("halo", MODE_PRIVATE).getInt(PREF_DIM_PCT, 100);
        return Math.max(5, Math.min(100, pct));
    }

    /** Applies and persists a global software dimmer level (100 = transparent, 5 = max dim). */
    static void setDimLevel(Context c, int pct) {
        final int clamped = Math.max(5, Math.min(100, pct));
        c.getSharedPreferences("halo", MODE_PRIVATE).edit().putInt(PREF_DIM_PCT, clamped).apply();
        final Guard g = running;
        if (g == null) return;
        Runnable r = () -> {
            if (running == g) g.applyDimLevel(clamped);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            g.handler.post(r);
        }
    }

    private static float dimAlphaForPct(int pct) {
        int clamped = Math.max(5, Math.min(100, pct));
        if (clamped >= 100) return 0f;
        return ((100 - clamped) / 95f) * MAX_DIM_ALPHA;
    }

    private void applyDimLevel(int pct) {
        if (dimmer == null || dimLp == null || wm == null) return;
        float alpha = dimAlphaForPct(pct);
        if (dimLp.alpha == alpha) return;
        dimLp.alpha = alpha;
        try {
            wm.updateViewLayout(dimmer, dimLp);
        } catch (Exception ignored) {
        }
    }

    /**
     * Injects a real power key through the accessibility framework, putting the TV into
     * standby. GLOBAL_ACTION_POWER only exists from API 30, so it is invoked reflectively by
     * its int value (5) — Fire OS 7's AccessibilityManagerService may or may not handle it;
     * returns false when Guard is not bound or the action is rejected, so callers fall back.
     */
    static boolean powerOff() {
        Guard g = running;
        if (g == null) return false;
        try {
            java.lang.reflect.Method m = AccessibilityService.class.getMethod(
                    "performGlobalAction", int.class);
            Object result = m.invoke(g, 5);
            boolean ok = Boolean.TRUE.equals(result);
            g.log("power action (5) dispatched ok=" + ok);
            return ok;
        } catch (Exception e) {
            g.log("power action failed: " + e);
            return false;
        }
    }

    /** Speculatively raises the cover before leaving Halo Home so Amazon's launcher never flashes. */
    static void preCover() {
        if (paused) return;
        final Guard g = running;
        if (g == null) return;
        Runnable r = () -> {
            if (paused || running != g) return;
            g.showPreCover();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            g.handler.post(r);
        }
    }

    static void home(Context c) {
        home(c, 0);
    }

    private static void home(Context c, long delayMs) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (alarms != null) {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + delayMs, launch(c));
        }
    }

    /** Drops a queued launch, so it cannot pull the user back after they opened an app. */
    static void arrived(Context c) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (alarms != null) alarms.cancel(launch(c));
        if (running != null) running.handler.removeCallbacks(running.unseenWake);
    }

    /** Called once our home window is on screen. */
    static void shown() {
        final Guard g = running;
        if (g == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            g.onHomeShown();
        } else {
            g.handler.post(g::onHomeShown);
        }
    }

    private void onHomeShown() {
        if (running != this) return;
        cancelRetry();
        onAmazonHome = false;
        paused = false;
        lastSawHome = true;
        homeRetry.reset();
        uncover(UNCOVER_MS);
    }

    private static PendingIntent launch(Context c) {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setClass(c, HomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT,
                ActivityOptions.makeCustomAnimation(c, 0, 0).toBundle());
    }

    static void amazon(Context c) {
        pause();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage(AMAZON).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (ActivityNotFoundException e) {
            paused = false;
        }
    }

    @Override
    protected void onServiceConnected() {
        running = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        View view = new View(this);
        view.setVisibility(View.VISIBLE);
        view.setAlpha(0f);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.windowAnimations = 0;
        lp.alpha = 0f;
        coverLp = lp;
        cover = view;
        if (coverBackdrop == null) {
            File cache = new File(getCacheDir(), COVER_CACHE_FILE);
            if (cache.isFile()) {
                coverBackdrop = BitmapFactory.decodeFile(cache.getPath());
            }
        }
        applyCoverBackground(coverBackdrop);
        dimmer = new View(this);
        dimmer.setBackgroundColor(0xFF000000);
        dimLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        dimLp.windowAnimations = 0;
        dimLp.alpha = dimAlphaForPct(getDimLevel(this));
        if (wm != null) {
            wm.addView(dimmer, dimLp);
            wm.addView(view, lp);
        }
        volumeHud = new VolumeHud(this, wm);
        volumeHud.start();
        registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
        registerReceiver(closeDialogs, new IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS));
        Filter.watch(this);
    }

    @Override
    public void onDestroy() {
        cancelRetry();
        clearPreDraw();
        if (volumeHud != null) volumeHud.release();
        volumeHud = null;
        handler.removeCallbacks(uncover);
        handler.removeCallbacks(launch);
        covering = false;
        try {
            unregisterReceiver(screenOn);
        } catch (IllegalArgumentException ignored) {
        }
        try {
            unregisterReceiver(closeDialogs);
        } catch (IllegalArgumentException ignored) {
        }
        if (dimmer != null) {
            if (wm != null) {
                try {
                    wm.removeView(dimmer);
                } catch (Exception ignored) {
                }
            }
            dimmer = null;
        }
        dimLp = null;
        if (cover != null) {
            cover.animate().cancel();
            cover.setBackground(null);
            if (wm != null) {
                try {
                    wm.removeView(cover);
                } catch (Exception ignored) {
                }
            }
            cover = null;
        }
        coverLp = null;
        wm = null;
        coverDrawable = null;
        if (running == this) running = null;
        super.onDestroy();
    }

    private static boolean isAmazonHomePackage(CharSequence pkg) {
        return AMAZON.contentEquals(pkg) || HOME_STARTER.contentEquals(pkg) || PROFILE_PICKER.contentEquals(pkg);
    }

    private static boolean isAmazonHomeWindow(CharSequence pkg, CharSequence cls) {
        if (AMAZON.contentEquals(pkg)) {
            return cls != null && (AMAZON_HOME.contentEquals(cls) || AMAZON_HOME_LEGACY.contentEquals(cls));
        }
        return HOME_STARTER.contentEquals(pkg) || PROFILE_PICKER.contentEquals(pkg);
    }

    private static boolean isAmazonTransientSubwindow(CharSequence pkg, CharSequence cls) {
        if (!AMAZON.contentEquals(pkg) || cls == null) return false;
        String name = cls.toString();
        return name.startsWith("android.widget.")
                || name.startsWith("android.view.")
                || name.startsWith("android.app.Dialog")
                || name.startsWith("android.app.AlertDialog");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = e.getPackageName(), cls = e.getClassName();
        if (pkg == null) return;
        // The volume HUD is our own overlay, never "what is in front": ignore it entirely.
        if (cls != null && VolumeHud.HudView.class.getName().contentEquals(cls)) return;
        log("window " + pkg + "/" + cls);
        if (!isAmazonHomePackage(pkg)) {
            if ("com.android.systemui".contentEquals(pkg) || "android".contentEquals(pkg)) return;
            boolean own = getPackageName().contentEquals(pkg);
            if (own && !OwnWindow.showsWhatIsInFront(cls, View.class.getName(),
                    HomeActivity.class.getName(), HomeActivity.inFront)) return;
            cancelRetry();
            onAmazonHome = false;
            paused = false;
            lastSawHome = own && HomeActivity.class.getName().contentEquals(cls);
            if (!own) {
                arrived(this);
                if (isCoverShown()) {
                    uncover(UNCOVER_FAST_MS);
                }
            }
            return;
        }
        if (isAmazonTransientSubwindow(pkg, cls) && (onAmazonHome || isCoverShown())) return;
        lastSawHome = false;
        onAmazonHome = isAmazonHomeWindow(pkg, cls);
        if (paused || !onAmazonHome) {
            cancelRetry();
            if (isCoverShown()) {
                uncover(UNCOVER_FAST_MS);
            }
            return;
        }
        cover(COVER_MAX_MS);
        homeRetry.request(SystemClock.uptimeMillis());
        retryHome();
    }

    private void onHomeKeyPressed() {
        if (paused || running != this) return;
        log("homekey broadcast");
        cover(COVER_MAX_MS);
        if (HomeActivity.inFront) {
            HomeActivity.pressHome();
        }
        long now = SystemClock.uptimeMillis();
        homeRetry.request(now);
        if (homeRetry.take(now)) {
            launchWhenCovered();
        } else {
            long delay = homeRetry.delay(now);
            if (delay >= 0) {
                handler.removeCallbacks(retry);
                handler.postAtTime(retry, now + delay);
            }
        }
    }

    /** Retain a throttled HOME event: Fire OS may leave Amazon Home on top after a burst. */
    private void retryHome() {
        handler.removeCallbacks(retry);
        if (running != this || paused) {
            homeRetry.cancel();
            return;
        }
        if (HomeActivity.inFront) {
            homeRetry.cancel();
            if (!onAmazonHome && isCoverShown()) {
                uncover(UNCOVER_MS);
            }
            return;
        }
        if (!onAmazonHome) {
            homeRetry.cancel();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (homeRetry.take(now)) {
            log("HOME burst settled");
            launchWhenCovered();
        }
        long delay = homeRetry.delay(now);
        if (delay >= 0) handler.postAtTime(retry, now + delay);
    }

    /** Ours lost the front to a window Guard never saw; bring it back if still not up. */
    private void unseenWake() {
        if (running != this || paused || !lastSawHome || onAmazonHome || HomeActivity.inFront) return;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return;
        log("woke behind a window never seen");
        launchWhenCovered();
    }

    private void cancelRetry() {
        handler.removeCallbacks(retry);
        handler.removeCallbacks(unseenWake);
        homeRetry.cancel();
    }

    private void clearPreDraw() {
        if (pendingDraw != null && cover != null) {
            cover.getViewTreeObserver().removeOnPreDrawListener(pendingDraw);
        }
        pendingDraw = null;
    }

    /**
     * Shows the cover, then starts the launch once that window is visible to the window manager.
     * A cover that is already on screen (a repeat within {@link #COVER_MAX_MS}) gets no new draw
     * pass, so the launch goes out at once; otherwise it waits for the first pre-draw, which runs
     * after the window's relayout. A short fallback covers a window that never draws.
     */
    private void launchWhenCovered() {
        log("bringing Halo home up");
        clearPreDraw();
        handler.removeCallbacks(launch);
        if (cover == null) {
            home(this);
            return;
        }
        boolean shown = isCoverShown();
        cover(COVER_MAX_MS);
        if (Build.VERSION.SDK_INT < 29) {
            // Android 9 / Fire OS 7 has no background activity start restriction, so launch immediately.
            home(this, 0);
            return;
        }
        if (shown) {
            home(this);
            return;
        }
        final ViewTreeObserver observer = cover.getViewTreeObserver();
        pendingDraw = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                clearPreDraw();
                handler.removeCallbacks(launch);
                home(Guard.this, SHOWN_DELAY_MS);
                return true;
            }
        };
        observer.addOnPreDrawListener(pendingDraw);
        handler.postDelayed(launch, LAUNCH_FALLBACK_MS);
    }

    private void showPreCover() {
        if (running != this || paused || cover == null) return;
        log("pre-covering on user leave");
        cover(PRE_COVER_MAX_MS);
    }

    private void applyCoverBackdrop(Bitmap b) {
        if (running != this) {
            if (b != null && b != coverBackdrop && !b.isRecycled()) b.recycle();
            return;
        }
        final Bitmap old = coverBackdrop;
        coverBackdrop = b;
        applyCoverBackground(b);
        if (b != null && !b.isRecycled()) {
            saveCoverCache(b);
        }
        if (old != null && old != b && !old.isRecycled()) {
            if (cover != null && cover.isAttachedToWindow()) {
                cover.postOnAnimation(() -> {
                    if (old != coverBackdrop && !old.isRecycled()) old.recycle();
                });
            } else {
                old.recycle();
            }
        }
    }

    private void saveCoverCache(Bitmap b) {
        if (b == null || b.isRecycled()) return;
        final Bitmap snap;
        try {
            snap = b.copy(Bitmap.Config.ARGB_8888, false);
        } catch (OutOfMemoryError | IllegalArgumentException e) {
            return;
        }
        if (snap == null) return;
        final File cacheDir = getCacheDir();
        Thread t = new Thread(() -> {
            try {
                synchronized (CACHE_LOCK) {
                    File tmp = new File(cacheDir, COVER_CACHE_FILE + ".tmp");
                    File dst = new File(cacheDir, COVER_CACHE_FILE);
                    boolean ok = false;
                    try (FileOutputStream out = new FileOutputStream(tmp)) {
                        ok = snap.compress(Bitmap.CompressFormat.JPEG, 82, out);
                    }
                    if (ok) {
                        if (!tmp.renameTo(dst)) tmp.delete();
                    } else {
                        tmp.delete();
                    }
                }
            } catch (IOException ignored) {
            } finally {
                if (!snap.isRecycled()) snap.recycle();
            }
        }, "GuardCoverCache");
        t.setDaemon(true);
        t.start();
    }

    private void applyCoverBackground(Bitmap b) {
        if (cover == null) return;
        if (b != null && !b.isRecycled()) {
            coverDrawable = new BitmapDrawable(getResources(), b);
            coverDrawable.setGravity(Gravity.FILL);
            cover.setBackground(coverDrawable);
        } else {
            coverDrawable = null;
            cover.setBackgroundColor(COVER_FALLBACK_COLOR);
        }
    }

    private boolean isCoverShown() {
        return covering || (coverLp != null && coverLp.alpha > 0f);
    }

    /**
     * Keeps the overlay surface pre-warmed with {@code lp.alpha = 0f} at rest (culled by
     * SurfaceFlinger with zero GPU/HWC cost) so raising it flips in a single VSYNC (<16ms).
     */
    private void cover(long maxMs) {
        if (cover == null || coverLp == null) return;
        coverGen++;
        covering = true;
        cover.animate().cancel();
        cover.setAlpha(1f);
        if (cover.getBackground() == null || (coverBackdrop != null && coverDrawable == null)) {
            applyCoverBackground(coverBackdrop);
        }
        if (coverLp.alpha != 1f) {
            coverLp.alpha = 1f;
            if (wm != null) {
                try {
                    wm.updateViewLayout(cover, coverLp);
                } catch (Exception ignored) {
                }
            }
        }
        handler.removeCallbacks(uncover);
        handler.postDelayed(uncover, maxMs);
    }

    private void uncover() {
        uncover(UNCOVER_MS);
    }

    private void uncover(long durationMs) {
        clearPreDraw();
        handler.removeCallbacks(uncover);
        covering = false;
        if (cover == null || coverLp == null || coverLp.alpha == 0f) return;
        final int gen = coverGen;
        cover.animate().cancel();
        cover.animate().alpha(0f).setDuration(durationMs).setInterpolator(UNCOVER_EASE)
                .withEndAction(() -> {
                    if (cover != null && coverLp != null && gen == coverGen) {
                        coverLp.alpha = 0f;
                        if (wm != null) {
                            try {
                                wm.updateViewLayout(cover, coverLp);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }).start();
    }

    /**
     * What Guard knew at each step, for {@code adb logcat -s Halo} and {@code dumpsys activity
     * service com.halo.tvhome/.Guard} (which keeps the last {@link #TRACE_SIZE} lines after
     * logcat wraps).
     */
    private void log(String what) {
        String msg = "guard: " + what + " (amazonHome=" + onAmazonHome + " paused=" + paused
                + " homeInFront=" + HomeActivity.inFront + " lastSawHome=" + lastSawHome + ")";
        Log.i("Halo", msg);
        String stamp = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        synchronized (trace) {
            trace[traceNext++ % TRACE_SIZE] = stamp + " " + msg;
        }
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        synchronized (trace) {
            int count = Math.min(traceNext, TRACE_SIZE);
            int start = traceNext - count;
            for (int i = 0; i < count; i++) {
                writer.println(trace[(start + i) % TRACE_SIZE]);
            }
        }
    }

    @Override
    public void onInterrupt() {}
}
