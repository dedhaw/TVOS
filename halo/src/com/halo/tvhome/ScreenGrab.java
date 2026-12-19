package com.halo.tvhome;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.nio.ByteBuffer;

/**
 * Tiny screen captures so overlays drawn over other apps (the volume HUD) can use the same
 * Liquid Glass engine as Halo's own menus: a 1/5-scale blurred frame of whatever is on screen,
 * in the exact snapshot format {@link FrostDrawable} and {@link LiquidGlass} expect.
 *
 * Uses MediaProjection. `make deploy` grants the PROJECT_MEDIA app-op, so SystemUI's consent
 * activity approves silently; {@link Request} fetches the token once per process. Protected
 * (DRM) video captures as black, which simply reads as darker glass.
 */
final class ScreenGrab {
    interface Callback {
        /** Main thread. {@code frost} is blurred like the menus' snapshot, or null. */
        void onGrab(Bitmap frost);
    }

    private static final String OP_PROJECT_MEDIA = "android:project_media";
    private static final int SCALE = 5;
    private static final long TIMEOUT_MS = 450L;

    private static MediaProjection projection;
    private static boolean requested;
    private static Handler worker;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ScreenGrab() {}

    static boolean ready() {
        return projection != null;
    }

    /** True when the PROJECT_MEDIA app-op is granted, i.e. capture needs no consent dialog. */
    static boolean allowed(Context c) {
        try {
            AppOpsManager ops = c.getSystemService(AppOpsManager.class);
            return ops != null && ops.checkOpNoThrow(OP_PROJECT_MEDIA,
                    android.os.Process.myUid(), c.getPackageName()) == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Once per process, from a foreground activity: fetch the capture token silently. */
    static void ensure(Activity a) {
        if (projection != null || requested || !allowed(a)) return;
        requested = true;
        try {
            // NO_USER_ACTION: not a user "leave", so HomeActivity.onUserLeaveHint won't pre-cover.
            a.startActivity(new Intent(a, Request.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            a.overridePendingTransition(0, 0);
        } catch (RuntimeException e) {
            requested = false;
        }
    }

    private static Handler worker() {
        if (worker == null) {
            HandlerThread t = new HandlerThread("HaloGrab");
            t.start();
            worker = new Handler(t.getLooper());
        }
        return worker;
    }

    /** Captures the screen at 1/5 scale, blurs it like the menus' snapshot, and calls back once. */
    static void grab(Context c, final Callback cb) {
        final MediaProjection p = projection;
        if (p == null) {
            cb.onGrab(null);
            return;
        }
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        final int w = Math.max(1, dm.widthPixels / SCALE), h = Math.max(1, dm.heightPixels / SCALE);
        final Handler bg = worker();
        final boolean[] done = {false};
        final ImageReader reader;
        final VirtualDisplay vd;
        try {
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            vd = p.createVirtualDisplay("HaloGlass", w, h, Math.max(1, dm.densityDpi / SCALE),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        } catch (RuntimeException e) {
            cb.onGrab(null);
            return;
        }
        final Runnable[] finish = new Runnable[1];
        final Bitmap[] result = new Bitmap[1];
        finish[0] = () -> {
            if (done[0]) return;
            done[0] = true;
            bg.removeCallbacksAndMessages(finish);
            try {
                vd.release();
            } catch (RuntimeException ignored) {
            }
            reader.close();
            final Bitmap out = result[0];
            MAIN.post(() -> cb.onGrab(out));
        };
        reader.setOnImageAvailableListener(r -> {
            if (done[0]) return;
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) return;
                Image.Plane plane = img.getPlanes()[0];
                ByteBuffer buf = plane.getBuffer();
                int px = plane.getPixelStride(), row = plane.getRowStride();
                Bitmap wide = Bitmap.createBitmap(row / px, h, Bitmap.Config.ARGB_8888);
                wide.copyPixelsFromBuffer(buf);
                Bitmap b = wide.getWidth() == w ? wide : Bitmap.createBitmap(wide, 0, 0, w, h);
                if (b != wide) wide.recycle();
                Bitmap mutable = b.isMutable() ? b : b.copy(Bitmap.Config.ARGB_8888, true);
                if (mutable != b) b.recycle();
                result[0] = GlassConfig.lighterMode() ? mutable : Art.vibrantBlur(mutable, 3, 3);
            } catch (RuntimeException e) {
                result[0] = null;
            } finally {
                if (img != null) img.close();
            }
            finish[0].run();
        }, bg);
        bg.postAtTime(finish[0], finish, android.os.SystemClock.uptimeMillis() + TIMEOUT_MS);
    }

    /** Invisible activity that obtains the MediaProjection token (approved silently by the app-op). */
    public static final class Request extends Activity {
        private static final int REQ = 7;

        @Override
        protected void onCreate(Bundle b) {
            super.onCreate(b);
            try {
                MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
                startActivityForResult(m.createScreenCaptureIntent(), REQ);
            } catch (RuntimeException e) {
                requested = false;
                finish();
            }
        }

        @Override
        protected void onActivityResult(int req, int code, Intent data) {
            if (req == REQ && code == RESULT_OK && data != null) {
                try {
                    MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
                    MediaProjection p = m.getMediaProjection(code, data);
                    if (p != null) {
                        p.registerCallback(new MediaProjection.Callback() {
                            @Override public void onStop() {
                                if (projection == p) projection = null;
                                requested = false;
                            }
                        }, MAIN);
                        projection = p;
                    }
                } catch (RuntimeException ignored) {
                }
            }
            if (projection == null) requested = false;
            finish();
            overridePendingTransition(0, 0);
        }
    }
}
