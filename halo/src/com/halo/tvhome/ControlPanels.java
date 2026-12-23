package com.halo.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Interactive Control Center sub-panels for Wi-Fi and Display brightness. */
final class ControlPanels {
    private static final int MAX_WIFI_ROWS = 10;

    static void buildWifi(Activity act, Dropdown d, Runnable onRefresh, Runnable onOpenSystemWifi) {
        WifiManager wm = null;
        ConnectivityManager cm = null;
        try {
            wm = (WifiManager) act.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        } catch (Exception ignored) {
        }
        try {
            cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE);
        } catch (Exception ignored) {
        }

        boolean eth = false;
        try {
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                NetworkCapabilities nc = active != null ? cm.getNetworkCapabilities(active) : null;
                eth = nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            }
        } catch (Exception ignored) {
        }

        boolean wifiOn = false;
        try {
            wifiOn = wm != null && wm.isWifiEnabled();
        } catch (Exception ignored) {
        }

        String connectedSsid = "";
        try {
            if (wm != null && wifiOn) {
                WifiInfo info = wm.getConnectionInfo();
                if (info != null && info.getNetworkId() != -1) {
                    String raw = info.getSSID();
                    if (raw != null && !raw.contains("<unknown ssid>")) {
                        connectedSsid = stripQuotes(raw);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        String subtitle = eth
                ? "Connected"
                : (!wifiOn ? "Off" : (!connectedSsid.isEmpty() ? connectedSsid : "Not Connected"));
        d.header(eth ? R.drawable.ic_ethernet : R.drawable.ic_wifi,
                eth ? "Ethernet" : "Wi-Fi", subtitle);

        final WifiManager wifiMgr = wm;
        final boolean isWifiOn = wifiOn;
        d.rowBadge(R.drawable.ic_wifi, "Wi-Fi", isWifiOn ? "Enabled" : "Disabled",
                isWifiOn ? "On" : "Off", isWifiOn, () -> {
                    if (wifiMgr == null) {
                        Toast.makeText(act, "Wi-Fi unavailable", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    boolean next = !isWifiOn;
                    try {
                        @SuppressWarnings("deprecation")
                        boolean ok = wifiMgr.setWifiEnabled(next);
                        Toast.makeText(act, next ? "Turning Wi-Fi on…" : "Turning Wi-Fi off…",
                                Toast.LENGTH_SHORT).show();
                        if (ok) {
                            scheduleRefresh(act, d, onRefresh, 900);
                        }
                    } catch (Exception e) {
                        Toast.makeText(act, "Unable to change Wi-Fi state", Toast.LENGTH_SHORT).show();
                    }
                });

        if (isWifiOn && wifiMgr != null) {
            try {
                @SuppressWarnings("deprecation")
                boolean started = wifiMgr.startScan();
                if (!started) {
                    // Best-effort scan trigger on SDK 28.
                }
            } catch (Exception ignored) {
            }

            List<ScanResult> results = null;
            try {
                results = wifiMgr.getScanResults();
            } catch (Exception ignored) {
            }

            List<WifiConfiguration> saved = null;
            try {
                @SuppressWarnings("deprecation")
                List<WifiConfiguration> cfgs = wifiMgr.getConfiguredNetworks();
                saved = cfgs;
            } catch (Exception ignored) {
            }

            Map<String, WifiConfiguration> savedMap = new LinkedHashMap<>();
            if (saved != null) {
                for (WifiConfiguration cfg : saved) {
                    if (cfg == null || TextUtils.isEmpty(cfg.SSID)) continue;
                    String s = stripQuotes(cfg.SSID);
                    if (!s.isEmpty()) savedMap.put(s, cfg);
                }
            }

            Map<String, ScanResult> dedup = new LinkedHashMap<>();
            if (results != null) {
                for (ScanResult sr : results) {
                    if (sr == null || TextUtils.isEmpty(sr.SSID)) continue;
                    String s = stripQuotes(sr.SSID);
                    if (s.isEmpty()) continue;
                    ScanResult prev = dedup.get(s);
                    if (prev == null || sr.level > prev.level) {
                        dedup.put(s, sr);
                    }
                }
            }

            List<ScanResult> sorted = new ArrayList<>(dedup.values());
            final String activeSsid = connectedSsid;
            Collections.sort(sorted, (a, b) -> {
                boolean ac = !activeSsid.isEmpty() && activeSsid.equals(stripQuotes(a.SSID));
                boolean bc = !activeSsid.isEmpty() && activeSsid.equals(stripQuotes(b.SSID));
                if (ac != bc) return ac ? -1 : 1;
                return Integer.compare(b.level, a.level);
            });

            d.section("Networks");
            LinearLayout netList = new LinearLayout(act);
            netList.setOrientation(LinearLayout.VERTICAL);
            netList.setClipChildren(false);
            netList.setClipToPadding(false);

            if (sorted.isEmpty()) {
                LinearLayout row = buildWifiRow(act, d.panelColor(), "Scanning for networks…",
                        "Select to refresh", "", false, () -> {
                            if (onRefresh != null) onRefresh.run();
                        });
                netList.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(38)));
            } else {
                int limit = Math.min(MAX_WIFI_ROWS, sorted.size());
                for (int i = 0; i < limit; i++) {
                    ScanResult sr = sorted.get(i);
                    String ssid = stripQuotes(sr.SSID);
                    boolean isConnected = !activeSsid.isEmpty() && activeSsid.equals(ssid);
                    WifiConfiguration savedCfg = savedMap.get(ssid);
                    boolean isOpen = isOpenNetwork(sr.capabilities);
                    int level = WifiManager.calculateSignalLevel(sr.level, 3);
                    String sub = wifiSubtitle(sr, isConnected, savedCfg != null, isOpen, level);
                    String badge = isConnected ? "✓" : signalBars(level);

                    LinearLayout row = buildWifiRow(act, d.panelColor(), ssid, sub, badge, isConnected,
                            () -> handleWifiClick(act, d, wifiMgr, ssid, isConnected, savedCfg, isOpen, onRefresh));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(38));
                    if (i < limit - 1) lp.bottomMargin = Ui.dp(6);
                    netList.addView(row, lp);
                }
            }
            d.addScrollable(netList, 185);
        }

        d.row(R.drawable.ic_gear, "Network Settings…", null, onOpenSystemWifi);
    }

    static void buildDisplay(Activity act, Dropdown d, SoundFx fx, Runnable onOpenSystemDisplay) {
        int curVal = 128;
        try {
            curVal = Settings.System.getInt(act.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
        } catch (Exception ignored) {
        }
        try {
            WindowManager.LayoutParams wlp = act.getWindow().getAttributes();
            if (wlp != null && wlp.screenBrightness > 0f) {
                curVal = Math.round(wlp.screenBrightness * 255f);
            }
        } catch (Exception ignored) {
        }
        final int[] curPct = new int[] {Math.max(5, Math.min(100, Math.round(curVal * 100f / 255f)))};

        d.header(R.drawable.ic_brightness, "Display", "Backlight · " + curPct[0] + "%");
        d.section("Brightness");

        final FrameLayout bar = new FrameLayout(act);
        bar.setBackground(Glass.clearCard(16, d.panelColor()));
        bar.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(16));
            }
        });
        bar.setClipToOutline(true);
        bar.setFocusable(true);
        Glass.interactive(bar, 1.03f, false);

        final View fill = new View(act);
        StateListDrawable fillBg = new StateListDrawable();
        fillBg.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(0xFFE5E5EA));
        fillBg.addState(new int[] {}, new ColorDrawable(0x66FFFFFF));
        fill.setBackground(fillBg);
        fill.setDuplicateParentStateEnabled(true);
        bar.addView(fill, new FrameLayout.LayoutParams(0, -1, Gravity.START));

        LinearLayout content = new LinearLayout(act);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        content.setDuplicateParentStateEnabled(true);

        ImageView iv = new ImageView(act);
        iv.setImageResource(R.drawable.ic_brightness);
        iv.setImageTintList(Glass.FG);
        iv.setDuplicateParentStateEnabled(true);
        content.addView(iv, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));

        TextView label = new TextView(act);
        label.setText("Brightness");
        label.setTextSize(11);
        label.setTypeface(Ui.font(640));
        label.setTextColor(Glass.FG);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setIncludeFontPadding(false);
        label.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, -2, 1f);
        llp.leftMargin = Ui.dp(10);
        content.addView(label, llp);

        final TextView pctView = new TextView(act);
        pctView.setText(curPct[0] + "%");
        pctView.setTextSize(11);
        pctView.setTypeface(Ui.font(640));
        pctView.setTextColor(Glass.FG);
        pctView.setSingleLine(true);
        pctView.setIncludeFontPadding(false);
        pctView.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
        plp.leftMargin = Ui.dp(8);
        content.addView(pctView, plp);

        bar.addView(content, new FrameLayout.LayoutParams(-1, -1));

        bar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int bw = r - l;
            if (bw > 0 && bw != (or - ol)) {
                v.post(() -> updateFillWidth(bar, fill, curPct[0]));
            }
        });
        bar.post(() -> updateFillWidth(bar, fill, curPct[0]));
        bar.setTag("brightness_slider");

        boolean canWrite = false;
        try {
            canWrite = Settings.System.canWrite(act);
        } catch (Exception ignored) {
        }
        final boolean canWriteFinal = canWrite;

        bar.setOnKeyListener((v, keyCode, event) -> {
            if (!canWriteFinal) {
                if (fx != null) fx.edge();
                return true;
            }
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (curPct[0] > 5) {
                    int next = Math.max(5, curPct[0] - 5);
                    setBrightnessPct(act, bar, fill, pctView, curPct, next);
                    if (fx != null) fx.focus();
                } else if (fx != null) {
                    fx.edge();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (curPct[0] < 100) {
                    int next = Math.min(100, curPct[0] + 5);
                    setBrightnessPct(act, bar, fill, pctView, curPct, next);
                    if (fx != null) fx.focus();
                } else if (fx != null) {
                    fx.edge();
                }
                return true;
            }
            return false;
        });

        d.addCustom(bar, 46);

        d.tiles(
                new int[] {R.drawable.ic_moon, R.drawable.ic_brightness, R.drawable.ic_w_sun},
                new String[] {"Dim 25%", "Mid 60%", "Max 100%"},
                new Runnable[] {
                        () -> {
                            if (canWriteFinal) {
                                setBrightnessPct(act, bar, fill, pctView, curPct, 25);
                                if (fx != null) fx.select();
                            } else {
                                if (fx != null) fx.edge();
                            }
                        },
                        () -> {
                            if (canWriteFinal) {
                                setBrightnessPct(act, bar, fill, pctView, curPct, 60);
                                if (fx != null) fx.select();
                            } else {
                                if (fx != null) fx.edge();
                            }
                        },
                        () -> {
                            if (canWriteFinal) {
                                setBrightnessPct(act, bar, fill, pctView, curPct, 100);
                                if (fx != null) fx.select();
                            } else {
                                if (fx != null) fx.edge();
                            }
                        }
                },
                42);

        if (!canWrite) {
            d.row(R.drawable.ic_gear, "Allow System Backlight", "Required for global TV brightness", () -> {
                Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + act.getPackageName()));
                Actions.start(act, i);
            });
        }

        d.row(R.drawable.ic_tv, "More Display Settings…", null, onOpenSystemDisplay);
    }

    private static LinearLayout buildWifiRow(Context c, int panelColor, String title, String subtitle,
                                             String badge, boolean connected, Runnable click) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        r.setBackground(Glass.clearCard(14, panelColor));
        r.setFocusable(true);
        Glass.lift(r, 1f);

        ImageView iv = new ImageView(c);
        iv.setImageResource(R.drawable.ic_wifi);
        iv.setImageTintList(new ColorStateList(
                new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                new int[] {0xFF0A84FF, 0xFF64B5FF}));
        iv.setDuplicateParentStateEnabled(true);
        r.addView(iv, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = Ui.dp(12);
        r.addView(col, cl);

        TextView t = new TextView(c);
        t.setTextSize(11);
        t.setTypeface(Ui.font(640));
        t.setTextColor(Glass.FG);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        t.setDuplicateParentStateEnabled(true);
        t.setText(title);
        col.addView(t);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView s = new TextView(c);
            s.setTextSize(9.5f);
            s.setTypeface(Ui.font(500));
            s.setTextColor(new ColorStateList(
                    new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                    new int[] {0xB3000000, 0xCCFFFFFF}));
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setIncludeFontPadding(false);
            s.setDuplicateParentStateEnabled(true);
            s.setText(subtitle);
            s.setPadding(0, Ui.dp(1.5f), 0, 0);
            col.addView(s);
        }

        if (!TextUtils.isEmpty(badge)) {
            TextView b = new TextView(c);
            b.setText(badge);
            b.setTextSize(connected ? 11f : 9f);
            b.setTypeface(Ui.font(connected ? 700 : 600));
            b.setSingleLine(true);
            b.setIncludeFontPadding(false);
            b.setDuplicateParentStateEnabled(true);
            b.setTextColor(new ColorStateList(
                    new int[][] {new int[] {android.R.attr.state_focused}, new int[] {}},
                    connected ? new int[] {0xFF0A84FF, 0xFF0A84FF} : new int[] {0xB3000000, 0x99FFFFFF}));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = Ui.dp(8);
            r.addView(b, blp);
        }

        r.setOnClickListener(v -> {
            if (click != null) click.run();
        });
        return r;
    }

    private static void handleWifiClick(Activity act, Dropdown d, WifiManager wm, String ssid,
                                        boolean isConnected, WifiConfiguration savedCfg,
                                        boolean isOpen, Runnable onRefresh) {
        if (isConnected) {
            Toast.makeText(act, "Connected to " + ssid, Toast.LENGTH_SHORT).show();
            return;
        }
        if (savedCfg != null) {
            try {
                @SuppressWarnings("deprecation")
                boolean ok = wm.enableNetwork(savedCfg.networkId, true);
                @SuppressWarnings("deprecation")
                boolean rec = wm.reconnect();
                if (ok || rec) {
                    Toast.makeText(act, "Connecting to " + ssid + "…", Toast.LENGTH_SHORT).show();
                    scheduleRefresh(act, d, onRefresh, 1500);
                } else {
                    Toast.makeText(act, "Could not connect to " + ssid, Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(act, "Could not connect to " + ssid, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (isOpen) {
            try {
                @SuppressWarnings("deprecation")
                WifiConfiguration cfg = new WifiConfiguration();
                cfg.SSID = quoteSsid(ssid);
                cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                @SuppressWarnings("deprecation")
                int id = wm.addNetwork(cfg);
                if (id != -1) {
                    @SuppressWarnings("deprecation")
                    boolean ok = wm.enableNetwork(id, true);
                    @SuppressWarnings("deprecation")
                    boolean rec = wm.reconnect();
                    if (ok || rec) {
                        Toast.makeText(act, "Connecting to " + ssid + "…", Toast.LENGTH_SHORT).show();
                        scheduleRefresh(act, d, onRefresh, 1500);
                        return;
                    }
                }
                Toast.makeText(act, "Could not connect to " + ssid, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(act, "Could not connect to " + ssid, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        promptWifiPassword(act, d, wm, ssid, onRefresh);
    }

    private static void promptWifiPassword(Activity act, Dropdown d, WifiManager wm, String ssid,
                                           Runnable onRefresh) {
        FrameLayout box = new FrameLayout(act);
        box.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), 0);
        final EditText input = new EditText(act);
        input.setHint("Password");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(input, new FrameLayout.LayoutParams(-1, -2));

        new AlertDialog.Builder(act)
                .setTitle("Join \"" + ssid + "\"")
                .setView(box)
                .setPositiveButton("Connect", (dialog, which) -> {
                    String pass = input.getText().toString();
                    if (pass.isEmpty()) {
                        Toast.makeText(act, "Enter password", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        @SuppressWarnings("deprecation")
                        WifiConfiguration cfg = new WifiConfiguration();
                        cfg.SSID = quoteSsid(ssid);
                        cfg.preSharedKey = quoteSsid(pass);
                        cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                        @SuppressWarnings("deprecation")
                        int id = wm.addNetwork(cfg);
                        if (id != -1) {
                            @SuppressWarnings("deprecation")
                            boolean ok = wm.enableNetwork(id, true);
                            @SuppressWarnings("deprecation")
                            boolean rec = wm.reconnect();
                            if (ok || rec) {
                                Toast.makeText(act, "Connecting to " + ssid + "…", Toast.LENGTH_SHORT).show();
                                scheduleRefresh(act, d, onRefresh, 1500);
                                return;
                            }
                        }
                        Toast.makeText(act, "Could not connect to " + ssid, Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(act, "Could not connect to " + ssid, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void scheduleRefresh(Activity act, Dropdown d, Runnable onRefresh, long delayMs) {
        if (onRefresh == null) return;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!act.isFinishing() && !act.isDestroyed() && d.isOpen()) {
                onRefresh.run();
            }
        }, delayMs);
    }

    private static String wifiSubtitle(ScanResult sr, boolean isConnected, boolean isSaved,
                                       boolean isOpen, int level) {
        String band = sr.frequency >= 4900 ? "5 GHz" : "2.4 GHz";
        if (isConnected) return "Connected · " + band;
        String sig = level >= 2 ? "Strong" : (level == 1 ? "Good" : "Weak");
        if (isSaved) return "Saved · " + sig;
        return isOpen ? "Open" : "Secured";
    }

    private static String signalBars(int level) {
        if (level >= 2) return "●●●";
        if (level == 1) return "●●○";
        return "●○○";
    }

    private static boolean isOpenNetwork(String caps) {
        if (caps == null) return true;
        String u = caps.toUpperCase(Locale.US);
        return !u.contains("WPA") && !u.contains("WEP") && !u.contains("EAP")
                && !u.contains("PSK") && !u.contains("SAE");
    }

    private static String stripQuotes(String s) {
        if (s == null) return "";
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String quoteSsid(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static void setBrightnessPct(Activity act, FrameLayout bar, View fill, TextView pctView,
                                         int[] curPct, int nextPct) {
        int clamped = Math.max(5, Math.min(100, nextPct));
        curPct[0] = clamped;
        applyBrightness(act, clamped);
        pctView.setText(clamped + "%");
        updateFillWidth(bar, fill, clamped);
    }

    private static void updateFillWidth(FrameLayout bar, View fill, int pct) {
        int bw = bar.getWidth();
        if (bw <= 0) return;
        int targetW = Math.max(Ui.dp(12), Math.round(bw * (pct / 100f)));
        if (fill.getLayoutParams().width != targetW) {
            fill.getLayoutParams().width = targetW;
            fill.requestLayout();
        }
    }

    private static void applyBrightness(Activity act, int pct) {
        int val = Math.max(13, Math.min(255, Math.round(pct * 255f / 100f)));
        try {
            WindowManager.LayoutParams lp = act.getWindow().getAttributes();
            if (lp != null) {
                lp.screenBrightness = val / 255f;
                act.getWindow().setAttributes(lp);
            }
        } catch (Exception ignored) {
        }
        try {
            if (Settings.System.canWrite(act)) {
                ContentResolver cr = act.getContentResolver();
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, val);
            }
        } catch (Exception ignored) {
        }
    }

    private ControlPanels() {
    }
}
