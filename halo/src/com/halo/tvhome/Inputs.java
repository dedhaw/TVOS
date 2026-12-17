package com.halo.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Enumerates passthrough TV inputs from {@link TvInputManager} and shows a Liquid Glass picker dialog.
 */
final class Inputs {
    private static final int CARD_RADIUS_DP = 22;
    private static final int CARD_FILL = 0xCC1E2230;
    private static final int ROW_RADIUS_DP = 14;

    private Inputs() {}

    static void showPicker(Context c) {
        TvInputManager tv = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
        List<Entry> hdmi = new ArrayList<>();
        List<Entry> other = new ArrayList<>();
        if (tv != null) {
            List<TvInputInfo> list = tv.getTvInputList();
            if (list != null) {
                for (TvInputInfo info : list) {
                    if (!info.isPassthroughInput() || info.getParentId() != null || info.isHidden(c)) {
                        continue;
                    }
                    CharSequence cs = info.loadCustomLabel(c);
                    if (TextUtils.isEmpty(cs)) cs = info.loadLabel(c);
                    String id = info.getId();
                    String label = TextUtils.isEmpty(cs) ? id : cs.toString();
                    boolean connected = tv.getInputState(id) == TvInputManager.INPUT_STATE_CONNECTED;
                    Entry entry = new Entry(id, label, connected);
                    (info.getType() == TvInputInfo.TYPE_HDMI ? hdmi : other).add(entry);
                }
            }
        }

        Collator collator = Collator.getInstance();
        Collections.sort(hdmi, (a, b) -> collator.compare(a.label, b.label));
        Collections.sort(other, (a, b) -> collator.compare(a.label, b.label));
        List<Entry> entries = new ArrayList<>(hdmi.size() + other.size());
        entries.addAll(hdmi);
        entries.addAll(other);

        if (entries.isEmpty()) {
            Toast.makeText(c, "No TV inputs found", Toast.LENGTH_SHORT).show();
            return;
        }

        if (!(c instanceof Activity)) {
            Toast.makeText(c, "Open TV Inputs from the home screen", Toast.LENGTH_SHORT).show();
            return;
        }

        Activity activity = (Activity) c;
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        final Dialog dialog = new Dialog(c, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.55f;
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            window.setAttributes(lp);
        }
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        FrameLayout root = new FrameLayout(c);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        int outerPad = Ui.dp(40);
        root.setPadding(outerPad, outerPad, outerPad, outerPad);
        root.setOnClickListener(v -> dialog.dismiss());

        final LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Glass.panel(CARD_RADIUS_DP, CARD_FILL));
        int cardPad = Ui.dp(20);
        card.setPadding(cardPad, cardPad, cardPad, cardPad);
        card.setMinimumWidth(Ui.dp(360));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setClickable(true);
        card.setElevation(Ui.dp(20));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(CARD_RADIUS_DP));
            }
        });

        TextView header = new TextView(c);
        header.setText("TV Inputs");
        header.setTextSize(17f);
        header.setTypeface(Ui.font(680));
        header.setTextColor(0xFFFFFFFF);
        header.setSingleLine(true);
        header.setIncludeFontPadding(false);
        header.setPadding(Ui.dp(18), 0, Ui.dp(18), Ui.dp(10));
        card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final int screenW = c.getResources().getDisplayMetrics().widthPixels;
        final int screenH = c.getResources().getDisplayMetrics().heightPixels;
        final int maxScrollH = Math.round(screenH * 0.62f);

        ScrollView scroller = new ScrollView(c) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int cap = mode == MeasureSpec.UNSPECIFIED ? maxScrollH : Math.min(size, maxScrollH);
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        scroller.setFocusable(false);
        card.addView(scroller, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(6), Ui.dp(4), Ui.dp(6), Ui.dp(4));
        list.setClipChildren(false);
        list.setClipToPadding(false);
        scroller.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        float maxContentW = header.getPaint().measureText("TV Inputs") + Ui.dp(36);
        View firstRow = null;
        for (int i = 0; i < entries.size(); i++) {
            final Entry entry = entries.get(i);
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(12), Ui.dp(11), Ui.dp(12), Ui.dp(11));
            row.setBackground(Glass.softRow(ROW_RADIUS_DP));
            row.setFocusable(true);
            row.setClickable(true);
            Glass.interactive(row, 1.03f, true);

            TextView label = new TextView(c);
            label.setText(entry.label);
            label.setTextColor(Glass.FG);
            label.setDuplicateParentStateEnabled(true);
            label.setTextSize(15f);
            label.setTypeface(Ui.font(560));
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setIncludeFontPadding(false);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            float rowW = Ui.dp(36) + label.getPaint().measureText(entry.label);
            if (entry.connected) {
                TextView badge = new TextView(c);
                badge.setText("Connected");
                badge.setTextColor(Glass.FG_DIM);
                badge.setDuplicateParentStateEnabled(true);
                badge.setTextSize(12.5f);
                badge.setTypeface(Ui.font(520));
                badge.setSingleLine(true);
                badge.setIncludeFontPadding(false);
                LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                badgeLp.leftMargin = Ui.dp(16);
                row.addView(badge, badgeLp);
                rowW += Ui.dp(16) + badge.getPaint().measureText("Connected");
            }
            if (rowW > maxContentW) {
                maxContentW = rowW;
            }

            row.setOnClickListener(v -> {
                dialog.dismiss();
                Intent intent = new Intent(c, InputActivity.class)
                        .putExtra(InputActivity.EXTRA_ID, entry.id)
                        .putExtra(InputActivity.EXTRA_NAME, entry.label);
                c.startActivity(intent);
            });

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < entries.size() - 1) {
                rowLp.bottomMargin = Ui.dp(4);
            }
            list.addView(row, rowLp);
            if (firstRow == null) {
                firstRow = row;
            }
        }

        int maxCardW = Math.max(Ui.dp(360), Math.min(screenW - outerPad * 2, Ui.dp(560)));
        int cardW = Math.max(Ui.dp(360), Math.min(maxCardW, (int) Math.ceil(maxContentW) + cardPad * 2));
        root.addView(card, new FrameLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        card.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);

        final View focusTarget = firstRow;
        final ValueAnimator[] openAnimRef = new ValueAnimator[1];
        dialog.setOnShowListener(d -> {
            if (focusTarget != null) {
                focusTarget.requestFocus();
                focusTarget.post(() -> {
                    if (dialog.isShowing() && !focusTarget.hasFocus()) {
                        focusTarget.requestFocus();
                    }
                });
            }
            ValueAnimator openAnim = ValueAnimator.ofFloat(0f, 1f);
            openAnimRef[0] = openAnim;
            openAnim.setDuration(320);
            openAnim.setInterpolator(Spring.LIQUID_OPEN);
            openAnim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                float alpha = t < 0f ? 0f : (t > 1f ? 1f : t);
                card.setAlpha(alpha);
                float scale = 0.94f + 0.06f * t;
                card.setScaleX(scale);
                card.setScaleY(scale);
            });
            openAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (openAnimRef[0] == openAnim) {
                        openAnimRef[0] = null;
                    }
                }
            });
            openAnim.start();
        });
        dialog.setOnDismissListener(d -> {
            if (openAnimRef[0] != null) {
                openAnimRef[0].cancel();
                openAnimRef[0] = null;
            }
        });

        dialog.setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.show();
    }

    private static final class Entry {
        final String id;
        final String label;
        final boolean connected;

        Entry(String id, String label, boolean connected) {
            this.id = id;
            this.label = label;
            this.connected = connected;
        }
    }
}
