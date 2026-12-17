package com.halo.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Displays an HDMI, AV, or other passthrough TV input inside the launcher via {@link TvView}.
 */
public final class InputActivity extends Activity {
    static final String EXTRA_ID = "id", EXTRA_NAME = "name";

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final long NAME_MS = 2500L, SIGNAL_MS = 6000L;
    private static final String FAILED = "Could not open input", NO_SIGNAL = "No signal";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AudioManager.OnAudioFocusChangeListener focus = change -> { };
    private TvView view;
    private TextView name, status;
    private String id;
    private ValueAnimator nameAnim, statusAnim;
    private final Runnable hideName = () -> animateOverlay(
            name, false, true, () -> name.setVisibility(View.GONE));
    private final Runnable noSignal = () -> status(NO_SIGNAL);

    private final TvView.TvInputCallback watch = new TvView.TvInputCallback() {
        @Override
        public void onConnectionFailed(String inputId) {
            status(FAILED);
        }

        @Override
        public void onDisconnected(String inputId) {
            status(FAILED);
        }

        @Override
        public void onVideoAvailable(String inputId) {
            status(null);
        }

        @Override
        public void onVideoUnavailable(String inputId, int reason) {
            boolean pending = reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING
                    || reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING;
            if (!pending) status(NO_SIGNAL);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        id = getIntent().getStringExtra(EXTRA_ID);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        if (getSystemService(Context.TV_INPUT_SERVICE) != null) {
            view = new TvView(this);
            view.setCallback(watch);
            view.setFocusable(true);
            root.addView(view, new FrameLayout.LayoutParams(MATCH, MATCH));
        }

        status = makeText(22, 0xE6FFFFFF);
        status.setPadding(Ui.dp(26), Ui.dp(14), Ui.dp(26), Ui.dp(14));
        status.setBackground(Glass.panel(16, 0xB32C2C2E));
        status.setVisibility(View.GONE);
        root.addView(status, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        name = makeText(20, 0xFFF2F2F3);
        CharSequence label = getIntent().getCharSequenceExtra(EXTRA_NAME);
        name.setText(!TextUtils.isEmpty(label) ? label : (id != null ? id : ""));
        name.setPadding(Ui.dp(22), Ui.dp(10), Ui.dp(22), Ui.dp(10));
        name.setBackground(Glass.panel(14, 0xB32C2C2E));
        name.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
        lp.setMargins(Ui.dp(56), Ui.dp(40), 0, 0);
        root.addView(name, lp);
        setContentView(root);
    }

    @Override
    @SuppressWarnings("deprecation") // AudioFocusRequest requires API 26+; Fire OS 6 is API 25
    protected void onStart() {
        super.onStart();
        showName();
        if (view == null || id == null) {
            status(FAILED);
            return;
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            am.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        view.setStreamVolume(1f);
        view.tune(id, TvContract.buildChannelUriForPassthroughInput(id));
        view.requestFocus();
        ui.postDelayed(noSignal, SIGNAL_MS);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onStop() {
        ui.removeCallbacksAndMessages(null);
        cancelOverlayAnim(true);
        cancelOverlayAnim(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (view != null) {
            view.reset();
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.abandonAudioFocus(focus);
        }
        super.onStop();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_BACK:
                if (e.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:
                if (e.getAction() == KeyEvent.ACTION_DOWN) showName();
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private void showName() {
        ui.removeCallbacks(hideName);
        if (TextUtils.isEmpty(name.getText())) {
            cancelOverlayAnim(true);
            name.setVisibility(View.GONE);
            return;
        }
        if (name.getVisibility() == View.VISIBLE && nameAnim == null && name.getAlpha() >= 0.99f) {
            ui.postDelayed(hideName, NAME_MS);
            return;
        }
        animateOverlay(name, true, true, null);
        ui.postDelayed(hideName, NAME_MS);
    }

    private void status(String text) {
        Log.i("halo", "input " + id + ": " + (text == null ? "video" : text));
        if (text == null) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ui.removeCallbacks(noSignal);
        if (text == null) {
            if (status.getVisibility() == View.VISIBLE) {
                animateOverlay(status, false, false, () -> {
                    status.setText(null);
                    status.setVisibility(View.GONE);
                });
            } else {
                cancelOverlayAnim(false);
                status.setText(null);
                status.setVisibility(View.GONE);
            }
            return;
        }
        status.setText(text);
        if (status.getVisibility() == View.VISIBLE && statusAnim == null && status.getAlpha() >= 0.99f) {
            return;
        }
        animateOverlay(status, true, false, null);
    }

    private void cancelOverlayAnim(boolean isName) {
        ValueAnimator anim = isName ? nameAnim : statusAnim;
        if (anim != null) {
            if (isName) nameAnim = null;
            else statusAnim = null;
            anim.cancel();
        }
    }

    private void animateOverlay(final View target, final boolean show, final boolean isName,
                                final Runnable onEnd) {
        cancelOverlayAnim(isName);
        if (show) {
            if (target.getVisibility() != View.VISIBLE) {
                target.setAlpha(0f);
                target.setScaleX(0.92f);
                target.setScaleY(0.92f);
                target.setVisibility(View.VISIBLE);
            }
        } else if (target.getVisibility() != View.VISIBLE) {
            if (onEnd != null) onEnd.run();
            return;
        }
        final float startAlpha = target.getAlpha();
        final float startScale = target.getScaleX();
        final float endAlpha = show ? 1f : 0f;
        final float endScale = show ? 1f : 0.92f;
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        if (isName) nameAnim = anim;
        else statusAnim = anim;
        anim.setDuration(show ? 320 : 240);
        anim.setInterpolator(show ? Spring.LIQUID_OPEN : Spring.LIQUID_CLOSE);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            float alpha = startAlpha + (endAlpha - startAlpha) * t;
            target.setAlpha(Math.max(0f, Math.min(1f, alpha)));
            float s = startScale + (endScale - startScale) * t;
            target.setScaleX(s);
            target.setScaleY(s);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (isName && nameAnim == anim) nameAnim = null;
                else if (!isName && statusAnim == anim) statusAnim = null;
                if (!cancelled && onEnd != null) onEnd.run();
            }
        });
        anim.start();
    }

    private TextView makeText(float sp, int color) {
        TextView v = new TextView(this);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setTypeface(Ui.font(560));
        v.setIncludeFontPadding(false);
        return v;
    }
}
