package com.halo.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;

/**
 * macOS-style volume feedback: a soft, short glassy "pop" played once per remote volume step,
 * alongside the Liquid Glass volume pill. Plays on the MEDIA stream so its loudness tracks the
 * new volume level. Synthesized in code (via {@link SoundFx}) into tiny cached WAVs.
 */
final class VolumeTick {
    private static final long THROTTLE_MS = 70;
    private static final float GAIN = 0.40f;

    private final SharedPreferences prefs;
    private final SoundPool pool;
    private volatile int idUp, idDown;
    private volatile boolean released;
    private long lastPlayAt = -THROTTLE_MS;

    VolumeTick(Context c) {
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        prefs = app.getSharedPreferences("halo", Context.MODE_PRIVATE);
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        pool = new SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(attrs)
                .build();
        final File dir = new File(app.getCacheDir(), "halo-vol-v1");
        new Thread(() -> load(dir), "halo-voltick").start();
    }

    /** Called on the main thread once per volume step. Allocation-free. */
    void play(boolean up) {
        if (released) return;
        int id = up ? idUp : idDown;
        if (id == 0) return;
        if (!prefs.getBoolean(SoundFx.PREF, true)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPlayAt < THROTTLE_MS) return;
        lastPlayAt = now;
        pool.play(id, GAIN, GAIN, 1, 0, 1.0f);
    }

    void release() {
        synchronized (this) {
            if (released) return;
            released = true;
            idUp = 0;
            idDown = 0;
        }
        pool.release();
    }

    private void load(File dir) {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        try {
            File fUp = SoundFx.ensure(dir, "volume-up.wav", synthUp());
            File fDown = SoundFx.ensure(dir, "volume-down.wav", synthDown());
            // Hold the lock so release() cannot free the pool mid-load.
            synchronized (this) {
                if (released) return;
                idUp = pool.load(fUp.getPath(), 1);
                idDown = pool.load(fDown.getPath(), 1);
            }
        } catch (IOException | RuntimeException ignored) {
            // Silent fallback if cache storage or the pool is unavailable.
        }
    }

    /**
     * Soft glassy pop (30 ms): a quick downward-gliding sine with a faint octave sheen, a 1.2 ms
     * raised-cosine attack (no click) and a ~6 ms exponential decay so it never rings or bites.
     */
    private static short[] synthUp() {
        return SoundFx.synthTone(0.030, 1020.0, 660.0, 0.12, 0.0012, 0.0062, 0.46);
    }

    /** Same pop pitched ~6% lower for volume down. */
    private static short[] synthDown() {
        return SoundFx.synthTone(0.030, 960.0, 620.0, 0.12, 0.0012, 0.0062, 0.46);
    }
}
