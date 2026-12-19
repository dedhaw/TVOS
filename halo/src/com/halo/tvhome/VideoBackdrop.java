package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Muted, looping hardware video backdrop rendered in a {@link TextureView}.
 * The {@link MediaPlayer} exists only while Home is in front so the hardware
 * video decoder is completely free for streaming apps and HDMI inputs; it
 * remembers its position across pauses and fades in on the first rendered frame.
 */
final class VideoBackdrop extends TextureView implements TextureView.SurfaceTextureListener {
    private static final String TAG = "VideoBackdrop";
    private static final long FADE_IN_MS = 600L;

    /** Serializes off-thread MediaPlayer/Surface teardown so onPause() never stalls the UI thread. */
    private static final ExecutorService DECODER_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VideoBackdropRelease");
        t.setDaemon(true);
        return t;
    });

    interface Listener {
        void onVideoRendering(boolean rendering);
    }

    private File file;
    private boolean wanted;
    private MediaPlayer player;
    private Surface surface;
    private int position;
    private int videoW, videoH;
    private int openGen;
    private Listener listener;
    private boolean rendering;

    VideoBackdrop(Context c) {
        super(c);
        setOpaque(false);
        setAlpha(0f);
        setSurfaceTextureListener(this);
    }

    void setListener(Listener l) {
        this.listener = l;
    }

    boolean isRendering() {
        return rendering;
    }

    Bitmap captureCurrentFrame() {
        if (!rendering || !isAvailable() || getWidth() <= 0 || getHeight() <= 0) return null;
        try {
            return getBitmap();
        } catch (RuntimeException | OutOfMemoryError ignored) {
            return null;
        }
    }

    /** Starts or resumes playing {@code f} while Home is in front; {@code null} stops and resets. */
    void play(File f) {
        if (f == null ? file != null : !f.equals(file)) {
            release();
            position = 0;
            videoW = 0;
            videoH = 0;
        }
        file = f;
        wanted = f != null;
        open();
    }

    /** Releases the decoder immediately while preserving the playback position. */
    void pause() {
        wanted = false;
        release();
    }

    private void open() {
        if (!wanted || player != null || file == null || !isAvailable()) return;
        final int gen = ++openGen;
        // Wait for any in-flight off-thread MediaPlayer.release() to free the hardware decoder.
        DECODER_EXEC.execute(() -> post(() -> openNow(gen)));
    }

    private void openNow(int gen) {
        if (gen != openGen || !wanted || player != null || file == null || !isAvailable()) return;
        SurfaceTexture st = getSurfaceTexture();
        if (st == null) return;
        if (surface == null) surface = new Surface(st);

        MediaPlayer p = new MediaPlayer();
        player = p;
        try {
            p.setDataSource(file.getPath());
            p.setSurface(surface);
            p.setLooping(true);
            p.setVolume(0f, 0f);
            p.setOnPreparedListener(mp -> {
                if (mp != player || !wanted) return;
                if (position > 0) {
                    mp.setOnSeekCompleteListener(m -> {
                        m.setOnSeekCompleteListener(null);
                        if (m == player && wanted) m.start();
                    });
                    mp.seekTo(position);
                } else {
                    mp.start();
                }
            });
            p.setOnVideoSizeChangedListener((mp, w, h) -> {
                if (mp != player) return;
                videoW = w;
                videoH = h;
                crop();
            });
            p.setOnInfoListener((mp, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && mp == player && wanted) {
                    animate().alpha(1f).setDuration(FADE_IN_MS).setInterpolator(AppTile.EASE).start();
                    rendering = true;
                    if (listener != null) listener.onVideoRendering(true);
                }
                return false;
            });
            p.setOnErrorListener((mp, what, extra) -> {
                Log.w(TAG, "video error " + what + "/" + extra + " for " + file);
                if (mp == player) {
                    release();
                } else {
                    try {
                        mp.release();
                    } catch (Exception ignored) {
                    }
                }
                return true;
            });
            p.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "failed to open video " + file, e);
            release();
        }
    }

    private void release() {
        openGen++;
        animate().cancel();
        setAlpha(0f);
        boolean wasRendering = rendering;
        rendering = false;
        final MediaPlayer p = player;
        player = null;
        if (wasRendering && listener != null) listener.onVideoRendering(false);
        if (p == null) return;
        try {
            if (p.isPlaying()) position = p.getCurrentPosition();
        } catch (IllegalStateException ignored) {
            // Not prepared yet: preserve the previous position.
        }
        DECODER_EXEC.execute(() -> {
            try {
                p.setSurface(null);
            } catch (Exception ignored) {
            }
            try {
                p.release();
            } catch (Exception ignored) {
            }
        });
    }

    /** Applies a CENTER_CROP transform matching ImageView.ScaleType.CENTER_CROP. */
    private void crop() {
        int w = getWidth(), h = getHeight();
        if (videoW == 0 || videoH == 0 || w == 0 || h == 0) return;
        float scale = Math.max(w / (float) videoW, h / (float) videoH);
        Matrix m = new Matrix();
        m.setScale(videoW * scale / w, videoH * scale / h, w / 2f, h / 2f);
        setTransform(m);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        crop();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        open();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
        crop();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        release();
        final Surface s = surface;
        surface = null;
        if (s != null) {
            DECODER_EXEC.execute(() -> {
                try {
                    s.release();
                } catch (Exception ignored) {
                }
            });
        }
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {}
}
