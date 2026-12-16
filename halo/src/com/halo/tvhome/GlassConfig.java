package com.halo.tvhome;

import android.content.SharedPreferences;

/** Persistent Liquid Glass configuration and calibrated step tables. */
final class GlassConfig {
    static final String PREF_CLARITY = "glass_clarity";
    static final String PREF_REFRACT = "glass_refract";
    static final String PREF_LIGHTER = "lighter_mode";
    static final String PREF_GLASS_ICONS = "glass_icons";
    static final String PREF_GLASS_ICONS_STAY = "glass_icons_stay";
    static final String PREF_CLOCK_FORMAT = "clock_format";

    static final String[] CLARITY_LABELS = {"Frosted", "Soft", "Balanced", "Clear", "Very Clear"};
    static final String[] CLOCK_LABELS = {"System default", "12 hour", "24 hour"};

    private static final float[] SATURATION = {1.65f, 1.75f, 1.85f, 1.90f, 1.95f};
    private static final float[] BRIGHTNESS = {1.06f, 1.06f, 1.05f, 1.05f, 1.04f};
    private static final int[] DOCK_TINT = {0x5716161E, 0x4516161E, 0x3316161E, 0x2116161E, 0x1416161E};
    private static final int[] DOCK_TINT_LIGHTER = {0xB8181820, 0xA8181820, 0x99181820, 0x85181820, 0x73181820};
    private static final int[] SHEEN_TOP = {0x48FFFFFF, 0x3CFFFFFF, 0x30FFFFFF, 0x22FFFFFF, 0x14FFFFFF};
    private static final int[] SHEEN_BOTTOM = {0x22FFFFFF, 0x1CFFFFFF, 0x16FFFFFF, 0x10FFFFFF, 0x0AFFFFFF};
    private static final int[] RIM_TOP_LEFT = {0xA6FFFFFF, 0xB3FFFFFF, 0xBFFFFFFF, 0xCCFFFFFF, 0xD9FFFFFF};
    private static final int[] RIM_MID = {0x2EFFFFFF, 0x33FFFFFF, 0x38FFFFFF, 0x3EFFFFFF, 0x45FFFFFF};
    private static final int[] RIM_BOTTOM_RIGHT = {0x40FFFFFF, 0x48FFFFFF, 0x52FFFFFF, 0x5CFFFFFF, 0x66FFFFFF};
    private static final int[] PANEL_WASH_TOP = {0x9E262630, 0x8C24242E, 0x7822222C, 0x6120202A, 0x4A1E1E28};
    private static final int[] PANEL_WASH_BOTTOM = {0xAD1C1C24, 0x991A1A22, 0x85181820, 0x6E16161E, 0x5714141C};
    private static final int[] CC_WASH_TOP = {0xB03C3C46, 0x9E383842, 0x8C34343E, 0x7530303A, 0x5E2C2C36};
    private static final int[] CC_WASH_BOTTOM = {0xBF282830, 0xAD24242C, 0x99202028, 0x821C1C24, 0x6B181820};
    private static final int[] PILL_WASH_TOP = {0x3816161E, 0x2B16161E, 0x1F16161E, 0x1416161E, 0x0D16161E};
    private static final int[] PILL_WASH_BOTTOM = {0x4716161E, 0x3816161E, 0x2916161E, 0x1C16161E, 0x1216161E};
    private static final int[] SIDEBAR_WASH_TOP = {0xB3DCDCE4, 0xA3D8D8E0, 0x94D4D4DC, 0x80D0D0D8, 0x6CCCCCDE};
    private static final int[] SIDEBAR_WASH_BOTTOM = {0x99B4B4BE, 0x8AB0B0BA, 0x7AACACB6, 0x66A8A8B2, 0x54A4A4AE};

    private static SharedPreferences prefs;
    private static int clarity = 3;
    private static boolean refract = true;
    private static boolean lighter = false;
    private static boolean glassIcons = false;
    private static boolean glassIconsStay = false;
    private static int clockFormat = 0;

    static void init(SharedPreferences p) {
        prefs = p;
        if (p == null) return;
        clarity = clampClarity(p.getInt(PREF_CLARITY, 3));
        refract = p.getBoolean(PREF_REFRACT, true);
        lighter = p.getBoolean(PREF_LIGHTER, false);
        glassIcons = p.getBoolean(PREF_GLASS_ICONS, false);
        glassIconsStay = p.getBoolean(PREF_GLASS_ICONS_STAY, false);
        clockFormat = clampClock(p.getInt(PREF_CLOCK_FORMAT, 0));
    }

    private static int clampClarity(int v) {
        return v < 1 ? 1 : (v > 5 ? 5 : v);
    }

    private static int idx(int clarityValue) {
        return clampClarity(clarityValue) - 1;
    }

    private static int clampClock(int v) {
        return v < 0 ? 0 : (v > 2 ? 2 : v);
    }

    static int clarity() {
        return clarity;
    }

    static void setClarity(int v) {
        clarity = clampClarity(v);
        if (prefs != null) prefs.edit().putInt(PREF_CLARITY, clarity).apply();
    }

    static String clarityLabel(int c) {
        return CLARITY_LABELS[idx(c)];
    }

    static boolean refract() {
        return refract;
    }

    static void setRefract(boolean on) {
        refract = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_REFRACT, on).apply();
    }

    static boolean lighterMode() {
        return lighter;
    }

    static void setLighterMode(boolean on) {
        lighter = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_LIGHTER, on).apply();
    }

    static boolean glassIcons() {
        return glassIcons;
    }

    static void setGlassIcons(boolean on) {
        glassIcons = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_GLASS_ICONS, on).apply();
    }

    static boolean glassIconsStayGlass() {
        return glassIconsStay;
    }

    static void setGlassIconsStayGlass(boolean on) {
        glassIconsStay = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_GLASS_ICONS_STAY, on).apply();
    }

    static int clockFormat() {
        return clockFormat;
    }

    static void setClockFormat(int v) {
        clockFormat = clampClock(v);
        if (prefs != null) prefs.edit().putInt(PREF_CLOCK_FORMAT, clockFormat).apply();
    }

    static float saturation(int clarity) {
        return SATURATION[idx(clarity)];
    }

    static float brightness(int clarity) {
        return BRIGHTNESS[idx(clarity)];
    }

    static int dockTint(int clarity) {
        return DOCK_TINT[idx(clarity)];
    }

    static int dockTintLighter(int clarity) {
        return DOCK_TINT_LIGHTER[idx(clarity)];
    }

    static int sheenTop(int clarity) {
        return SHEEN_TOP[idx(clarity)];
    }

    static int sheenBottom(int clarity) {
        return SHEEN_BOTTOM[idx(clarity)];
    }

    static int rimTopLeft(int clarity) {
        return RIM_TOP_LEFT[idx(clarity)];
    }

    static int rimMid(int clarity) {
        return RIM_MID[idx(clarity)];
    }

    static int rimBottomRight(int clarity) {
        return RIM_BOTTOM_RIGHT[idx(clarity)];
    }

    static int panelWashTop(int clarity) {
        return lighter ? 0xD91A1A22 : PANEL_WASH_TOP[idx(clarity)];
    }

    static int panelWashBottom(int clarity) {
        return lighter ? 0xE614141C : PANEL_WASH_BOTTOM[idx(clarity)];
    }

    static int ccWashTop(int clarity) {
        return lighter ? 0xD4282830 : CC_WASH_TOP[idx(clarity)];
    }

    static int ccWashBottom(int clarity) {
        return lighter ? 0xE01E1E26 : CC_WASH_BOTTOM[idx(clarity)];
    }

    static int pillWashTop(int clarity) {
        return PILL_WASH_TOP[idx(clarity)];
    }

    static int pillWashBottom(int clarity) {
        return PILL_WASH_BOTTOM[idx(clarity)];
    }

    static int sidebarWashTop(int clarity) {
        return lighter ? 0xD9D4D4DC : SIDEBAR_WASH_TOP[idx(clarity)];
    }

    static int sidebarWashBottom(int clarity) {
        return lighter ? 0xC8B0B0BA : SIDEBAR_WASH_BOTTOM[idx(clarity)];
    }

    private GlassConfig() {}
}
