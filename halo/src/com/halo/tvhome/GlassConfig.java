package com.halo.tvhome;

import android.content.SharedPreferences;

/** Persistent Liquid Glass configuration and calibrated step tables. */
final class GlassConfig {
    static final String PREF_CLARITY = "glass_clarity";
    static final String PREF_REFRACT = "glass_refract";
    static final String PREF_DISPERSION = "glass_dispersion";
    static final String PREF_LIGHTER = "lighter_mode";
    static final String PREF_GLASS_ICONS = "glass_icons";
    static final String PREF_GLASS_ICONS_STAY = "glass_icons_stay";
    static final String PREF_CLOCK_FORMAT = "clock_format";
    static final String PREF_BEND_MODE = "glass_bend_mode";
    static final String PREF_RIM_MIRROR = "glass_rim_mirror";
    static final String PREF_SPRING_PHYSICS = "glass_spring_physics";

    static final String[] CLARITY_LABELS = {"Frosted", "Soft", "Balanced", "Clear", "Very Clear"};
    static final String[] CLOCK_LABELS = {"System default", "12 hour", "24 hour"};
    static final String[] BEND_MODE_LABELS = {"Edge Lens", "Bezel Dome", "Radial Card"};

    private static final float[] SATURATION = {1.55f, 1.65f, 1.75f, 1.85f, 1.92f};
    private static final float[] BRIGHTNESS = {1.08f, 1.08f, 1.07f, 1.06f, 1.05f};
    private static final int[] DOCK_TINT = {0x38181C28, 0x2B181C28, 0x1F181C28, 0x14181C28, 0x0A181C28};
    private static final int[] DOCK_TINT_LIGHTER = {0xB8181820, 0xA8181820, 0x99181820, 0x85181820, 0x73181820};
    private static final int[] SHEEN_TOP = {0x4CFFFFFF, 0x42FFFFFF, 0x38FFFFFF, 0x2EFFFFFF, 0x24FFFFFF};
    private static final int[] SHEEN_BOTTOM = {0x28FFFFFF, 0x22FFFFFF, 0x1CFFFFFF, 0x16FFFFFF, 0x12FFFFFF};
    private static final int[] RIM_TOP_LEFT = {0xCCFFFFFF, 0xD8FFFFFF, 0xE6FFFFFF, 0xF0FFFFFF, 0xFAFFFFFF};
    private static final int[] RIM_MID = {0x26FFFFFF, 0x2CFFFFFF, 0x33FFFFFF, 0x3BFFFFFF, 0x44FFFFFF};
    private static final int[] RIM_BOTTOM_RIGHT = {0x66FFFFFF, 0x73FFFFFF, 0x82FFFFFF, 0x8FFFFFFF, 0x9EFFFFFF};
    private static final int[] RIM_INNER_SHADOW = {0x2E040610, 0x28040610, 0x22040610, 0x1C040610, 0x16040610};
    private static final int[] PRISM_COOL = {0x3AA4E8FF, 0x45A8EAFF, 0x52B0EEFF, 0x5EB8F2FF, 0x6BC2F5FF};
    private static final int[] PRISM_WARM = {0x2EFFD6B0, 0x38FFDAB8, 0x42FFDFC2, 0x4CFFE4CC, 0x56FFEAD6};
    private static final int[] PANEL_WASH_TOP = {0x7D1E2230, 0x6E1C202E, 0x5E1A1E2C, 0x4D181C28, 0x3D161A26};
    private static final int[] PANEL_WASH_BOTTOM = {0x8C141824, 0x7D121622, 0x6B101420, 0x590E121C, 0x470C101A};
    private static final int[] CC_WASH_TOP = {0x88282C3A, 0x78262A38, 0x66222634, 0x541E2230, 0x421C202C};
    private static final int[] CC_WASH_BOTTOM = {0x961C202C, 0x851A1E2A, 0x73181C28, 0x61161A24, 0x4F141822};
    private static final int[] PILL_WASH_TOP = {0x26181C28, 0x1E181C28, 0x16181C28, 0x0F181C28, 0x08181C28};
    private static final int[] PILL_WASH_BOTTOM = {0x33141824, 0x28141824, 0x1E141824, 0x14141824, 0x0C141824};
    private static final int[] SIDEBAR_WASH_TOP = {0x9CE0E4EE, 0x8CDCE0EA, 0x7AD8DCE6, 0x69D4D8E2, 0x57D0D4DE};
    private static final int[] SIDEBAR_WASH_BOTTOM = {0x85C2C6D2, 0x75BEC2CE, 0x64BAC0CC, 0x54B6BCC8, 0x45B2B8C4};
    private static final int[] SETTINGS_BACKDROP_TOP = {0x880C0E18, 0x7A0C0E18, 0x6B0C0E18, 0x5C0C0E18, 0x4D0C0E18};
    private static final int[] SETTINGS_BACKDROP_BOTTOM = {0x990A0C16, 0x8A0A0C16, 0x7A0A0C16, 0x6B0A0C16, 0x5C0A0C16};

    private static SharedPreferences prefs;
    private static int clarity = 3;
    private static boolean refract = true;
    private static boolean dispersion = true;
    private static boolean lighter = false;
    private static boolean glassIcons = false;
    private static boolean glassIconsStay = false;
    private static int clockFormat = 0;
    private static int bendModeIndex = 0;
    private static boolean rimMirror = true;
    private static boolean springPhysics = true;

    static void init(SharedPreferences p) {
        prefs = p;
        if (p == null) return;
        clarity = clampClarity(p.getInt(PREF_CLARITY, 3));
        refract = p.getBoolean(PREF_REFRACT, true);
        dispersion = p.getBoolean(PREF_DISPERSION, true);
        lighter = p.getBoolean(PREF_LIGHTER, false);
        glassIcons = p.getBoolean(PREF_GLASS_ICONS, false);
        glassIconsStay = p.getBoolean(PREF_GLASS_ICONS_STAY, false);
        clockFormat = clampClock(p.getInt(PREF_CLOCK_FORMAT, 0));
        bendModeIndex = clampBendMode(p.getInt(PREF_BEND_MODE, 0));
        rimMirror = p.getBoolean(PREF_RIM_MIRROR, true);
        springPhysics = p.getBoolean(PREF_SPRING_PHYSICS, true);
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

    private static int clampBendMode(int v) {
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

    static boolean dispersion() {
        return dispersion;
    }

    static void setDispersion(boolean on) {
        dispersion = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_DISPERSION, on).apply();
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

    static int bendModeIndex() {
        return bendModeIndex;
    }

    static void setBendModeIndex(int v) {
        bendModeIndex = clampBendMode(v);
        if (prefs != null) prefs.edit().putInt(PREF_BEND_MODE, bendModeIndex).apply();
    }

    static GlassOptics.BendMode bendMode() {
        switch (bendModeIndex) {
            case 1: return GlassOptics.BendMode.BEZEL;
            case 2: return GlassOptics.BendMode.RADIAL;
            default: return GlassOptics.BendMode.EDGE;
        }
    }

    static String bendModeLabel(int idx) {
        return BEND_MODE_LABELS[clampBendMode(idx)];
    }

    static boolean rimMirror() {
        return rimMirror;
    }

    static void setRimMirror(boolean on) {
        rimMirror = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_RIM_MIRROR, on).apply();
    }

    static boolean springPhysics() {
        return springPhysics;
    }

    static void setSpringPhysics(boolean on) {
        springPhysics = on;
        if (prefs != null) prefs.edit().putBoolean(PREF_SPRING_PHYSICS, on).apply();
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

    static int rimInnerShadow(int clarity) {
        return RIM_INNER_SHADOW[idx(clarity)];
    }

    static int prismCool(int clarity) {
        return PRISM_COOL[idx(clarity)];
    }

    static int prismWarm(int clarity) {
        return PRISM_WARM[idx(clarity)];
    }

    static int settingsBackdropTop(int clarity) {
        return lighter ? 0xE00C0E16 : SETTINGS_BACKDROP_TOP[idx(clarity)];
    }

    static int settingsBackdropBottom(int clarity) {
        return lighter ? 0xEB080A12 : SETTINGS_BACKDROP_BOTTOM[idx(clarity)];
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
