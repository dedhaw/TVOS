package com.halo.tvhome;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Streams APK downloads or local APK files in 32 KB chunks directly into
 * Android's framework {@link PackageInstaller.Session} with zero full-APK buffering.
 */
final class ApkInstaller {
    interface Callback {
        void onStatus(String status);
        void onProgress(int pct);
        void onComplete(boolean ok, String message);
    }

    private static final int CHUNK_SIZE = 32 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int TIMEOUT_CONNECT_MS = 15_000;
    private static final int TIMEOUT_READ_MS = 30_000;
    private static final String USER_AGENT = "HaloHome/1.0";

    private final Context ctx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final String receiverAction;
    private final BroadcastReceiver receiver;

    private volatile Callback activeCallback;
    private volatile boolean released;

    static boolean canInstall(Context ctx) {
        return ctx != null && ctx.getPackageManager().canRequestPackageInstalls();
    }

    static void openUnknownSourcesSettings(Context ctx) {
        if (ctx == null) return;
        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + ctx.getPackageName()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(intent);
    }

    ApkInstaller(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.receiverAction = "com.halo.tvhome.INSTALL_RESULT_" + System.identityHashCode(this);
        this.receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                handleInstallResult(intent);
            }
        };
        this.ctx.registerReceiver(this.receiver, new IntentFilter(this.receiverAction));
    }

    void installFromUrl(final String apkUrl, final Callback cb) {
        if (released) return;
        activeCallback = cb;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                performUrlInstall(apkUrl, cb);
            }
        });
    }

    void installFromFile(final File apkFile, final boolean deleteAfter, final Callback cb) {
        if (released) return;
        activeCallback = cb;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                performFileInstall(apkFile, deleteAfter, cb);
            }
        });
    }

    void release() {
        released = true;
        activeCallback = null;
        try {
            ctx.unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {
        }
        executor.shutdownNow();
    }

    private void performUrlInstall(String apkUrl, Callback cb) {
        if (apkUrl == null || apkUrl.isEmpty()) {
            notifyComplete(cb, false, "No APK download URL available");
            return;
        }
        postStatus(cb, "Connecting...");
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String currentUrl = apkUrl;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                if (released) return;
                conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                conn.setConnectTimeout(TIMEOUT_CONNECT_MS);
                conn.setReadTimeout(TIMEOUT_READ_MS);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", USER_AGENT);

                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.isEmpty()) {
                        notifyComplete(cb, false, "Broken redirect response");
                        return;
                    }
                    currentUrl = new URL(new URL(currentUrl), location).toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    notifyComplete(cb, false, "Download failed (HTTP " + code + ")");
                    return;
                }
                long contentLen = conn.getContentLengthLong();
                in = new BufferedInputStream(conn.getInputStream(), CHUNK_SIZE);
                postStatus(cb, "Downloading APK...");
                streamIntoSession(in, contentLen, cb);
                return;
            }
            notifyComplete(cb, false, "Too many redirects");
        } catch (Exception e) {
            String msg = e.getMessage();
            notifyComplete(cb, false, msg != null && !msg.isEmpty() ? msg : "Download failed");
        } finally {
            closeQuietly(in);
            if (conn != null) conn.disconnect();
        }
    }

    private void performFileInstall(File apkFile, boolean deleteAfter, Callback cb) {
        if (apkFile == null || !apkFile.isFile()) {
            notifyComplete(cb, false, "APK file not found");
            return;
        }
        InputStream in = null;
        try {
            postStatus(cb, "Preparing package...");
            long length = apkFile.length();
            in = new BufferedInputStream(new FileInputStream(apkFile), CHUNK_SIZE);
            streamIntoSession(in, length > 0 ? length : -1L, cb);
        } catch (Exception e) {
            String msg = e.getMessage();
            notifyComplete(cb, false, msg != null && !msg.isEmpty() ? msg : "Install failed");
        } finally {
            closeQuietly(in);
            if (deleteAfter && apkFile != null) {
                apkFile.delete();
            }
        }
    }

    private void streamIntoSession(InputStream in, long totalBytes, Callback cb) throws IOException {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (totalBytes > 0) params.setSize(totalBytes);

        PackageInstaller.Session session = null;
        OutputStream out = null;
        boolean committed = false;
        try {
            int sessionId = pi.createSession(params);
            session = pi.openSession(sessionId);
            out = session.openWrite("base.apk", 0, totalBytes > 0 ? totalBytes : -1L);

            byte[] buf = new byte[CHUNK_SIZE];
            long written = 0;
            int lastPct = -1;
            int read;
            while ((read = in.read(buf)) != -1) {
                if (released || Thread.currentThread().isInterrupted()) {
                    throw new IOException("Installation cancelled");
                }
                out.write(buf, 0, read);
                written += read;
                if (totalBytes > 0) {
                    int pct = (int) Math.min(100L, (written * 100L) / totalBytes);
                    if (pct >= lastPct + 2 || pct == 100) {
                        lastPct = pct;
                        postProgress(cb, pct);
                    }
                }
            }

            session.fsync(out);
            closeQuietly(out);
            out = null;

            postProgress(cb, 100);
            postStatus(cb, "Installing...");

            Intent callbackIntent = new Intent(receiverAction).setPackage(ctx.getPackageName());
            PendingIntent pending = PendingIntent.getBroadcast(
                    ctx, sessionId, callbackIntent, PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(pending.getIntentSender());
            committed = true;
        } finally {
            closeQuietly(out);
            if (session != null) {
                if (!committed) {
                    try { session.abandon(); } catch (Exception ignored) {}
                }
                try { session.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void handleInstallResult(Intent intent) {
        if (intent == null || released) return;
        Callback cb = activeCallback;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    ctx.startActivity(confirm);
                    postStatus(cb, "Confirm install prompt on TV...");
                } catch (Exception e) {
                    notifyComplete(cb, false, "Unable to show install confirmation");
                }
            } else {
                notifyComplete(cb, false, "Missing user confirmation intent");
            }
            return;
        }

        if (status == PackageInstaller.STATUS_SUCCESS) {
            notifyComplete(cb, true, "Installed successfully");
            return;
        }

        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (msg == null || msg.trim().isEmpty()) {
            msg = fallbackMessage(status);
        }
        notifyComplete(cb, false, msg);
    }

    private static String fallbackMessage(int status) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "Installation cancelled";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "Installation blocked by system";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "Incompatible with existing package";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "APK incompatible with this TV";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "Invalid or corrupted APK";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "Not enough storage space";
            default: return "Installation failed (" + status + ")";
        }
    }

    private void postStatus(final Callback cb, final String status) {
        if (cb == null || released) return;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (!released) cb.onStatus(status);
            }
        });
    }

    private void postProgress(final Callback cb, final int pct) {
        if (cb == null || released) return;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (!released) cb.onProgress(pct);
            }
        });
    }

    private void notifyComplete(final Callback cb, final boolean ok, final String message) {
        if (activeCallback == cb) activeCallback = null;
        if (cb == null || released) return;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (!released) cb.onComplete(ok, message);
            }
        });
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try { c.close(); } catch (IOException ignored) {}
        }
    }
}
