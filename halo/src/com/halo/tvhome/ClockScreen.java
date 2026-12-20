package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Clock home screen mode: the time grows out of the top-right capsule and settles large in the
 * upper part of the screen, as Liquid Glass. The grid, dock and everything else stay exactly as
 * they are — only the clock moves.
 *
 * Depth (iOS-style): for a still wallpaper the clock is sandwiched between the sky and whatever
 * stands in front of it. {@link DepthMask} finds the sky/land horizon across the clock's band; we
 * cut the land out of the very same wallpaper pixels and draw that cut-out over the digits, so a
 * mountain ridge passes in front of the numbers while the sky stays behind them. When the
 * picture has no clean ridge behind the clock, depth stays off and the clock is fully visible.
 */
final class ClockScreen extends FrameLayout {
    /** Top of the clock view, in dp from the top of the screen. */
    static final int CLOCK_TOP_DP = 70;

    private final LinearLayout block;
    private final TextView date;
    private final ClockTextView clock;
    private final Paint occluderPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** Foreground cut-out drawn over the clock, at screen y {@link #occluderTop}. Owned. */
    private Bitmap occluder;
    private int occluderTop;
    private float occluderAlpha;
    private android.animation.ValueAnimator occluderAnim;
    private int job;
    private boolean shown;

    ClockScreen(Context c) {
        super(c);
        setClipChildren(false);
        setClipToPadding(false);
        setWillNotDraw(false);

        block = new LinearLayout(c);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setGravity(Gravity.CENTER_HORIZONTAL);
        block.setClipChildren(false);
        block.setClipToPadding(false);
        block.setAlpha(0f);

        date = new TextView(c);
        date.setTextColor(0xEBFFFFFF);
        date.setTextSize(13f);
        date.setTypeface(Ui.font(600));
        date.setLetterSpacing(0.14f);
        date.setGravity(Gravity.CENTER);
        date.setIncludeFontPadding(false);
        date.setShadowLayer(Ui.dp(8), 0f, Ui.dp(1), 0x59000000);
        block.addView(date, new LinearLayout.LayoutParams(-1, -2));

        clock = new ClockTextView(c);
        block.addView(clock, new LinearLayout.LayoutParams(-1, -2));

        // The date sits just above the clock: pull the block up by the date's height + gap so
        // the clock itself lands exactly on CLOCK_TOP_DP (the depth mask relies on that).
        LayoutParams lp = new LayoutParams(-1, -2, Gravity.TOP);
        lp.topMargin = Ui.dp(CLOCK_TOP_DP) - dateHeight();
        addView(block, lp);
    }

    private int dateHeight() {
        date.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
        return date.getMeasuredHeight();
    }

    void setTime(String t) {
        clock.setTime(t);
    }

    void setDate(String d) {
        if (d != null && !d.equals(String.valueOf(date.getText()))) date.setText(d);
    }

    /** Grows the clock out of the capsule at screen (capsuleCx, capsuleCy) into place. */
    void show(float capsuleCx, float capsuleCy) {
        shown = true;
        float cx = getWidth() / 2f;
        float cy = Ui.dp(CLOCK_TOP_DP) + clock.getHeight() / 2f;
        block.animate().cancel();
        block.setPivotX(cx);
        block.setPivotY(cy - block.getTop());
        block.setAlpha(0f);
        block.setScaleX(0.08f);
        block.setScaleY(0.08f);
        block.setTranslationX(capsuleCx - cx);
        block.setTranslationY(capsuleCy - cy);
        // The letters spread as the clock lands.
        clock.setLetterSpacing(-0.10f);
        android.animation.ValueAnimator spread = android.animation.ValueAnimator.ofFloat(-0.10f, -0.02f);
        spread.setDuration(620);
        spread.setInterpolator(Spring.PANEL);
        spread.addUpdateListener(a -> clock.setLetterSpacing((float) a.getAnimatedValue()));
        spread.start();
        block.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(520).setInterpolator(Spring.PANEL)
                .withEndAction(() -> fadeOccluder(1f)).start();
    }

    /** Shrinks the clock back into the capsule, then runs {@code done}. */
    void hide(float capsuleCx, float capsuleCy, Runnable done) {
        shown = false;
        fadeOccluder(0f);
        float cx = getWidth() / 2f;
        float cy = Ui.dp(CLOCK_TOP_DP) + clock.getHeight() / 2f;
        block.animate().cancel();
        block.animate().alpha(0f).scaleX(0.08f).scaleY(0.08f)
                .translationX(capsuleCx - cx).translationY(capsuleCy - cy)
                .setDuration(380).setInterpolator(Spring.PANEL)
                .withEndAction(() -> {
                    if (done != null) done.run();
                }).start();
    }

    // ---- backdrop & depth ---------------------------------------------------------------

    /**
     * @param sharp the exact on-screen still wallpaper (screen-sized), or null to turn depth
     *              off (video wallpaper, now-playing artwork). Only read here, never kept.
     * @param frost the frosted screen-sized backdrop for the glass digits. Kept, not owned.
     * @param depth optional precomputed subject mask for this wallpaper (see Scenery.depthFile)
     */
    void setBackdrop(Bitmap sharp, Bitmap frost, java.io.File depth) {
        clock.setFrost(frost);
        final int id = ++job;
        clearOccluder();
        if (sharp == null || sharp.isRecycled()) return;
        int sw = sharp.getWidth(), sh = sharp.getHeight();
        // The band the occluder may cover: the clock's glyphs, plus a little feather room.
        final int glyphTop = Ui.dp(CLOCK_TOP_DP) + Math.round(clock.glyphTop());
        final int glyphBottom = Ui.dp(CLOCK_TOP_DP) + Math.round(clock.glyphBottom());
        final int top = Math.max(0, glyphTop - Ui.dp(10));
        final int bottom = Math.min(sh, glyphBottom + Ui.dp(24));
        if (bottom - top < 8) return;
        float tw = clock.maxTextWidth();
        final int clockLeft = Math.round((sw - tw) / 2f), clockRight = Math.round((sw + tw) / 2f);
        // Copies taken now, on the UI thread: the caller may recycle `sharp` at any time after.
        final Bitmap small;
        final Bitmap band;
        try {
            small = Bitmap.createScaledBitmap(sharp, Math.max(1, sw / 4), Math.max(1, sh / 4), true);
            band = Bitmap.createBitmap(sharp, 0, top, sw, bottom - top);
        } catch (Throwable t) {
            return;
        }
        LiquidGlass.EXECUTOR.execute(() -> {
            Bitmap out = null;
            try {
                out = buildOccluder(small, band, top, glyphTop, glyphBottom, clockLeft, clockRight,
                        depth, sw, sh);
            } catch (Throwable ignored) {
            } finally {
                if (band != out && !band.isRecycled()) band.recycle();
                if (!small.isRecycled()) small.recycle();
            }
            final Bitmap result = out;
            android.util.Log.i("HaloClock", "depth " + (out != null ? "on" : "off") + ": " + DepthMask.lastReason);
            ui.post(() -> {
                if (id != job) {
                    if (result != null) result.recycle();
                    return;
                }
                occluder = result;
                occluderTop = top;
                if (shown) fadeOccluder(1f);
                invalidate();
            });
        });
    }

    /** Swaps only the glass digits' frost (glass rebuilds), keeping the depth cut-out. */
    void setFrost(Bitmap frost) {
        clock.setFrost(frost);
    }

    /** Drops the cut-out (e.g. while leaving clock mode or trimming memory). */
    void clearOccluder() {
        if (occluderAnim != null) occluderAnim.cancel();
        occluderAlpha = 0f;
        Bitmap old = occluder;
        occluder = null;
        invalidate();
        if (old != null) old.recycle();
    }

    void cancelBackdrop() {
        job++;
        clearOccluder();
        clock.setFrost(null);
    }

    private void fadeOccluder(float to) {
        if (occluderAnim != null) occluderAnim.cancel();
        if (occluder == null) {
            occluderAlpha = 0f;
            return;
        }
        occluderAnim = android.animation.ValueAnimator.ofFloat(occluderAlpha, to);
        occluderAnim.setDuration(to > 0 ? 420 : 200);
        occluderAnim.addUpdateListener(a -> {
            occluderAlpha = (float) a.getAnimatedValue();
            invalidate();
        });
        occluderAnim.start();
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        Bitmap o = occluder;
        if (o != null && !o.isRecycled() && occluderAlpha > 0.003f) {
            occluderPaint.setAlpha(Math.round(255 * occluderAlpha));
            c.drawBitmap(o, 0, occluderTop, occluderPaint);
        }
    }

    // ---- depth cut-out (worker thread) ---------------------------------------------------

    /**
     * Reads the precomputed subject mask for the band, or null when there is none or it would
     * hide too much of the digits (a planet or a pattern filling the frame): the top of the
     * glyphs must stay readable, as on iOS.
     */
    private static byte[] subjectAlpha(java.io.File depth, int bw, int bh, int bandTop,
                                       int screenW, int screenH, int glyphTop, int glyphBottom,
                                       int clockLeft, int clockRight) {
        if (depth == null) return null;
        Bitmap m = android.graphics.BitmapFactory.decodeFile(depth.getPath());
        if (m == null) return null;
        try {
            int mw = m.getWidth(), mh = m.getHeight();
            int[] row = new int[mw];
            byte[] out = new byte[bw * bh];
            for (int y = 0; y < bh; y++) {
                int my = Math.min(mh - 1, (int) ((y + bandTop) * (long) mh / screenH));
                m.getPixels(row, 0, mw, 0, my, mw, 1);
                for (int x = 0; x < bw; x++) {
                    int mx = Math.min(mw - 1, (int) (x * (long) mw / screenW));
                    out[y * bw + x] = (byte) ((row[mx] >> 16) & 0xFF);
                }
            }
            // Readability guard, measured over the digits only.
            int gh = glyphBottom - glyphTop;
            int topEnd = glyphTop + Math.round(gh * 0.35f);
            int l = Math.max(0, clockLeft), r = Math.min(bw - 1, clockRight);
            long top = 0, topN = 0, all = 0, allN = 0;
            for (int y = Math.max(0, glyphTop - bandTop); y < Math.min(bh, glyphBottom - bandTop); y++) {
                boolean inTop = y + bandTop < topEnd;
                for (int x = l; x <= r; x += 2) {
                    boolean on = (out[y * bw + x] & 0xFF) > 127;
                    if (on) all++;
                    allN++;
                    if (inTop) {
                        if (on) top++;
                        topN++;
                    }
                }
            }
            if (allN == 0 || all == 0) return null;
            if (top > topN * 0.20f || all > allN * 0.50f) {
                DepthMask.lastReason += " | subject mask hides too much, skipped";
                return null;
            }
            DepthMask.lastReason += " | subject mask applied";
            return out;
        } finally {
            m.recycle();
        }
    }

    /**
     * Builds an ARGB cut-out of {@code band} holding only what stands in front of the clock (see
     * {@link DepthMask}), or null when depth is off for this picture.
     */
    private static Bitmap buildOccluder(Bitmap small, Bitmap band, int bandTop, int glyphTop,
                                        int glyphBottom, int clockLeft, int clockRight,
                                        java.io.File depth, int screenW, int screenH) {
        int sw = small.getWidth(), sh = small.getHeight();
        int bw = band.getWidth(), bh = band.getHeight();
        int[] sp = new int[sw * sh];
        small.getPixels(sp, 0, sw, 0, 0, sw, sh);
        int[] px = new int[bw * bh];
        band.getPixels(px, 0, bw, 0, 0, bw, bh);
        int[] line = DepthMask.line(sp, sw, sh, Math.max(1, bw / sw), px, bw, bh, bandTop,
                glyphTop, glyphBottom, clockLeft, clockRight);
        byte[] subject = subjectAlpha(depth, bw, bh, bandTop, screenW, screenH,
                glyphTop, glyphBottom, clockLeft, clockRight);
        if (line == null && subject == null) return null;
        // Land below the line (2px feathered edge) and/or the precomputed subject, whichever is
        // more opaque.
        for (int x = 0; x < bw; x++) {
            int l = line != null ? line[x] : bh;
            for (int y = 0; y < bh; y++) {
                int i = y * bw + x;
                float a = Math.max(0f, Math.min(1f, (y - l + 1) / 2f));
                if (subject != null) a = Math.max(a, (subject[i] & 0xFF) / 255f);
                if (a <= 0f) px[i] = 0;
                else if (a < 1f) px[i] = ((int) (a * 255) << 24) | (px[i] & 0x00FFFFFF);
                else px[i] |= 0xFF000000;
            }
        }
        Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, bw, 0, 0, bw, bh);
        return out;
    }
}
