package com.halo.tvhome;

import android.app.Activity;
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
 * Enumerates passthrough TV inputs from {@link TvInputManager} and launches {@link InputActivity}.
 */
final class Inputs {
    private Inputs() {}

    static final class Entry {
        final String id;
        final String label;
        final int type;
        final int state;
        final boolean connected;
        final boolean standby;

        Entry(String id, String label, int type, int state) {
            this.id = id;
            this.label = label;
            this.type = type;
            this.state = state;
            this.connected = state == TvInputManager.INPUT_STATE_CONNECTED;
            this.standby = state == TvInputManager.INPUT_STATE_CONNECTED_STANDBY;
        }
    }

    static List<Entry> list(Context c) {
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
                    int type = info.getType();
                    int state = tv.getInputState(id);
                    Entry entry = new Entry(id, label, type, state);
                    (type == TvInputInfo.TYPE_HDMI ? hdmi : other).add(entry);
                }
            }
        }

        Collator collator = Collator.getInstance();
        Collections.sort(hdmi, (a, b) -> collator.compare(a.label, b.label));
        Collections.sort(other, (a, b) -> collator.compare(a.label, b.label));
        List<Entry> entries = new ArrayList<>(hdmi.size() + other.size());
        entries.addAll(hdmi);
        entries.addAll(other);
        return entries;
    }

    static void open(Context c) {
        if (c instanceof HomeActivity) {
            ((HomeActivity) c).openInputs();
            return;
        }
        if (list(c).isEmpty()) {
            Toast.makeText(c, "No TV inputs found", Toast.LENGTH_SHORT).show();
            return;
        }
        launch(c, new Intent(c, InputActivity.class)
                .putExtra(InputActivity.EXTRA_MODE, InputActivity.MODE_PREVIEW));
    }

    static void openFullscreen(Context c, String id, String label) {
        launch(c, new Intent(c, InputActivity.class)
                .putExtra(InputActivity.EXTRA_MODE, InputActivity.MODE_FULLSCREEN)
                .putExtra(InputActivity.EXTRA_ID, id)
                .putExtra(InputActivity.EXTRA_NAME, label));
    }

    private static void launch(Context c, Intent intent) {
        if (!(c instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        c.startActivity(intent);
    }
}
