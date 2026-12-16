package com.halo.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Synthesizes soft, damped Apple tvOS-style UI sound effects (focus tick, select tap, back glide,
 * edge bump) into tiny WAV files in cache and plays them through a low-latency SoundPool.
 */
final class SoundFx {
    static final String PREF = "nav_sounds";
    private static final int SAMPLE_RATE = 44100;
    private static final long FOCUS_THROTTLE_MS = 28;

    private final SharedPreferences prefs;
    private final SoundPool pool;
    private volatile int idFocus, idSelect, idBack, idEdge;
    private volatile boolean released;
    private long lastFocusAt;

    SoundFx(Context context, SharedPreferences prefs) {
        this.prefs = prefs;
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        pool = new SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(attrs)
                .build();

        final File dir = new File(context.getCacheDir(), "halo-sfx-v1");
        new Thread(() -> loadAll(dir), "halo-sfx").start();
    }

    boolean isEnabled() {
        return prefs.getBoolean(PREF, true);
    }

    void setEnabled(boolean on) {
        prefs.edit().putBoolean(PREF, on).apply();
    }

    void focus() {
        if (!isEnabled() || idFocus == 0) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastFocusAt < FOCUS_THROTTLE_MS) return;
        lastFocusAt = now;
        pool.play(idFocus, 0.28f, 0.28f, 1, 0, 1.0f);
    }

    void select() {
        if (!isEnabled() || idSelect == 0) return;
        pool.play(idSelect, 0.34f, 0.34f, 1, 0, 1.0f);
    }

    void back() {
        if (!isEnabled() || idBack == 0) return;
        pool.play(idBack, 0.26f, 0.26f, 1, 0, 1.0f);
    }

    void edge() {
        if (!isEnabled() || idEdge == 0) return;
        pool.play(idEdge, 0.24f, 0.24f, 1, 0, 1.0f);
    }

    void release() {
        released = true;
        pool.release();
    }

    private void loadAll(File dir) {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        try {
            File fFocus = ensure(dir, "focus.wav", synthFocus());
            File fSelect = ensure(dir, "select.wav", synthSelect());
            File fBack = ensure(dir, "back.wav", synthBack());
            File fEdge = ensure(dir, "edge.wav", synthEdge());
            if (released) return;
            idFocus = pool.load(fFocus.getPath(), 1);
            idSelect = pool.load(fSelect.getPath(), 1);
            idBack = pool.load(fBack.getPath(), 1);
            idEdge = pool.load(fEdge.getPath(), 1);
        } catch (IOException ignored) {
            // Silent fallback if cache storage is unavailable.
        }
    }

    /** Soft, warm damped pop (22 ms) reminiscent of tvOS focus movement. */
    private static short[] synthFocus() {
        return synthTone(0.022, 360.0, 205.0, 0.22, 0.0018, 0.0055, 0.42);
    }

    /** Warm two-body glass tap (30 ms) for OK / select actions. */
    private static short[] synthSelect() {
        int n = (int) (SAMPLE_RATE * 0.030);
        short[] pcm = new short[n];
        double p1 = 0, p2 = 0;
        for (int i = 0; i < n; i++) {
            double t = i / (double) SAMPLE_RATE;
            double frac = i / (double) n;
            double f1 = 520.0 + (330.0 - 520.0) * frac;
            double f2 = 240.0 + (180.0 - 240.0) * frac;
            p1 += 2.0 * Math.PI * f1 / SAMPLE_RATE;
            p2 += 2.0 * Math.PI * f2 / SAMPLE_RATE;
            double attack = t < 0.0015 ? 0.5 - 0.5 * Math.cos(Math.PI * t / 0.0015) : 1.0;
            double env = attack * Math.exp(-t / 0.0075);
            double tail = frac > 0.85 ? (1.0 - frac) / 0.15 : 1.0;
            double v = (Math.sin(p1) * 0.65 + Math.sin(p2) * 0.35) * env * tail * 0.48;
            pcm[i] = clamp(v);
        }
        return pcm;
    }

    /** Soft downward muted glide (32 ms) for Back / panel dismiss. */
    private static short[] synthBack() {
        return synthTone(0.032, 290.0, 140.0, 0.15, 0.0020, 0.0085, 0.42);
    }

    /** Subtle low muted knock (24 ms) when nudging against a grid edge. */
    private static short[] synthEdge() {
        return synthTone(0.024, 150.0, 88.0, 0.10, 0.0020, 0.0065, 0.44);
    }

    private static short[] synthTone(double sec, double fStart, double fEnd,
            double harmonic2, double attackSec, double decayTau, double gain) {
        int n = (int) (SAMPLE_RATE * sec);
        short[] pcm = new short[n];
        double phase = 0;
        for (int i = 0; i < n; i++) {
            double t = i / (double) SAMPLE_RATE;
            double frac = i / (double) n;
            double freq = fStart + (fEnd - fStart) * frac;
            phase += 2.0 * Math.PI * freq / SAMPLE_RATE;
            double attack = t < attackSec ? 0.5 - 0.5 * Math.cos(Math.PI * t / attackSec) : 1.0;
            double env = attack * Math.exp(-t / decayTau);
            double tail = frac > 0.85 ? (1.0 - frac) / 0.15 : 1.0;
            double wave = Math.sin(phase) + harmonic2 * Math.sin(2.0 * phase);
            pcm[i] = clamp(wave * env * tail * gain);
        }
        return pcm;
    }

    private static short clamp(double v) {
        int s = (int) Math.round(v * 32767.0);
        if (s > 32767) return 32767;
        if (s < -32768) return -32768;
        return (short) s;
    }

    private static File ensure(File dir, String name, short[] pcm) throws IOException {
        File f = new File(dir, name);
        if (f.isFile() && f.length() == 44L + pcm.length * 2L) return f;
        byte[] wav = encodeWav(pcm);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(wav);
        }
        return f;
    }

    private static byte[] encodeWav(short[] pcm) {
        int dataBytes = pcm.length * 2;
        int totalSize = 36 + dataBytes;
        byte[] out = new byte[44 + dataBytes];
        // RIFF header
        out[0] = 'R'; out[1] = 'I'; out[2] = 'F'; out[3] = 'F';
        putIntLE(out, 4, totalSize);
        out[8] = 'W'; out[9] = 'A'; out[10] = 'V'; out[11] = 'E';
        // fmt chunk
        out[12] = 'f'; out[13] = 'm'; out[14] = 't'; out[15] = ' ';
        putIntLE(out, 16, 16);
        putShortLE(out, 20, 1); // PCM
        putShortLE(out, 22, 1); // mono
        putIntLE(out, 24, SAMPLE_RATE);
        putIntLE(out, 28, SAMPLE_RATE * 2);
        putShortLE(out, 32, 2);
        putShortLE(out, 34, 16);
        // data chunk
        out[36] = 'd'; out[37] = 'a'; out[38] = 't'; out[39] = 'a';
        putIntLE(out, 40, dataBytes);
        for (int i = 0; i < pcm.length; i++) {
            putShortLE(out, 44 + i * 2, pcm[i]);
        }
        return out;
    }

    private static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static void putShortLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }
}
