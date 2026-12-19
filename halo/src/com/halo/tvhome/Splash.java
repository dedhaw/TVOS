package com.halo.tvhome;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen "made by Dev" splash shown on a cold start and whenever the TV screen
 * comes back on. It covers the home screen while wallpaper, tiles and glass load,
 * then fades away. Pure views (no bitmaps), so it costs no memory once hidden.
 */
final class Splash extends FrameLayout {
    static final long BOOT_HOLD_MS = 2200L;
    static final long WAKE_HOLD_MS = 1400L;
    private static final long FADE_MS = 520L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout mark;
    private final Runnable dismiss = this::fadeOut;

    Splash(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setClickable(true);
        setElevation(Ui.dp(2000));
        setTranslationZ(Ui.dp(2000));

        mark = new LinearLayout(c);
        mark.setOrientation(LinearLayout.VERTICAL);
        mark.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(c);
        title.setText("Halo");
        title.setTextColor(Color.WHITE);
        title.setTypeface(Ui.font(300));
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(64));
        title.setLetterSpacing(0.02f);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        // Full width: variable-weight Inter under-measures WRAP_CONTENT and clips the last glyph.
        mark.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView by = new TextView(c);
        by.setText("made by Dev");
        by.setTextColor(0x99FFFFFF);
        by.setTypeface(Ui.font(500));
        by.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(18));
        by.setLetterSpacing(0.12f);
        by.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(10);
        mark.addView(by, lp);

        addView(mark, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setVisibility(GONE);
    }

    /** Covers the screen at once; the wordmark eases in. Fades out after {@code holdMs}. */
    void show(long holdMs) {
        handler.removeCallbacks(dismiss);
        animate().cancel();
        mark.animate().cancel();
        setAlpha(1f);
        setVisibility(VISIBLE);
        bringToFront();
        mark.setAlpha(0f);
        mark.setScaleX(0.96f);
        mark.setScaleY(0.96f);
        mark.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(600L).setStartDelay(120L).start();
        handler.postDelayed(dismiss, holdMs);
    }

    /** Covers the screen with no animation (screen going off), and waits for {@link #show}. */
    void cover() {
        handler.removeCallbacks(dismiss);
        animate().cancel();
        mark.animate().cancel();
        setAlpha(1f);
        mark.setAlpha(0f);
        setVisibility(VISIBLE);
        bringToFront();
    }

    boolean isShowing() {
        return getVisibility() == VISIBLE;
    }

    void hideNow() {
        handler.removeCallbacks(dismiss);
        animate().cancel();
        mark.animate().cancel();
        setVisibility(GONE);
    }

    private void fadeOut() {
        animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> {
            setVisibility(GONE);
            setAlpha(1f);
        }).start();
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(dismiss);
        super.onDetachedFromWindow();
    }
}
