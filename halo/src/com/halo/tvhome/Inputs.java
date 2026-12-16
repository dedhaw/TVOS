package com.halo.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.text.TextUtils;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Enumerates passthrough TV inputs from {@link TvInputManager} and shows a picker dialog.
 */
final class Inputs {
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

        CharSequence[] items = new CharSequence[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            items[i] = e.connected ? e.label + " \u2022 Connected" : e.label;
        }

        if (!(c instanceof Activity)) {
            Toast.makeText(c, "Open TV Inputs from the home screen", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(c, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TV Inputs")
                .setItems(items, (dialog, which) -> {
                    Entry chosen = entries.get(which);
                    Intent intent = new Intent(c, InputActivity.class)
                            .putExtra(InputActivity.EXTRA_ID, chosen.id)
                            .putExtra(InputActivity.EXTRA_NAME, chosen.label);
                    if (!(c instanceof Activity)) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    }
                    c.startActivity(intent);
                })
                .show();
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
