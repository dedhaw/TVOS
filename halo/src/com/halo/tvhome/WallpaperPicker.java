package com.halo.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen local still and video wallpaper picker. */
final class WallpaperPicker extends FrameLayout {
    interface Host {
        void onWallpaperSelected(String name);
        void onWallpaperPickerClosed();
    }

    private static final int THUMB_W = 480, THUMB_H = 270;

    private final SharedPreferences prefs;
    private final Host host;
    private final FrameLayout backdrop;
    private final LinearLayout content;
    private final ScrollView scroller;
    private final LinearLayout cards;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<ImageView> thumbViews = new ArrayList<>();
    private final List<Bitmap> thumbBitmaps = new ArrayList<>();
    private final List<TextView> adaptiveHeaders = new ArrayList<>();
    private final TextView titleView;

    private Bitmap behind;
    private View initialFocus;
    private boolean open;
    private boolean released;
    private boolean darkText;
    private volatile int generation;

    WallpaperPicker(Context context, SharedPreferences prefs, Host host) {
        super(context);
        this.prefs = prefs;
        this.host = host;
        setVisibility(GONE);
        setClickable(true);
        setFocusable(true);
        setClipChildren(false);

        backdrop = new FrameLayout(context);
        backdrop.setBackgroundColor(0xE80A0C14);
        backdrop.setClipChildren(false);
        backdrop.setClipToPadding(false);
        addView(backdrop, new LayoutParams(-1, -1));

        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(34), Ui.dp(24), Ui.dp(34), Ui.dp(28));
        content.setClipChildren(false);
        content.setClipToPadding(false);
        backdrop.addView(content, new LayoutParams(-1, -1));

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(header, new LinearLayout.LayoutParams(-1, -2));

        titleView = text(24, 700, 0xFFFFFFFF);
        titleView.setText("Wallpaper");
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView close = text(13, 600, 0xFFFFFFFF);
        close.setTextColor(Glass.FG);
        close.setText("Back");
        close.setGravity(Gravity.CENTER);
        close.setPadding(Ui.dp(20), Ui.dp(10), Ui.dp(20), Ui.dp(10));
        close.setFocusable(true);
        close.setClickable(true);
        close.setBackground(Glass.settingsCard(18));
        close.setOnClickListener(v -> close());
        Glass.interactive(close, 1.03f, true, null);
        header.addView(close, new LinearLayout.LayoutParams(-2, -2));

        scroller = new ScrollView(context);
        scroller.setFillViewport(true);
        scroller.setClipToPadding(false);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        scrollLp.topMargin = Ui.dp(18);
        content.addView(scroller, scrollLp);

        cards = new LinearLayout(context);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(14));
        cards.setClipChildren(false);
        cards.setClipToPadding(false);
        scroller.addView(cards, new ScrollView.LayoutParams(-1, -2));
        initialFocus = close;
    }

    boolean isOpen() {
        return open;
    }

    void open(Bitmap snapshot) {
        if (released) {
            recycle(snapshot);
            return;
        }
        swapBackdrop(snapshot);
        open = true;
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        generation++;
        buildGrid(generation);
        setVisibility(VISIBLE);
        post(this::focusDefault);
    }

    void refreshBackdrop(Bitmap snapshot) {
        if (!open || released) {
            recycle(snapshot);
            return;
        }
        swapBackdrop(snapshot);
    }

    /** Updates the live video frost backdrop in place without taking ownership of {@code liveSnap}. */
    void updateLiveBackdrop(Bitmap liveSnap) {
        if (!open || released || liveSnap == null || liveSnap.isRecycled()) return;
        if (backdrop != null && backdrop.getBackground() instanceof FrostDrawable) {
            ((FrostDrawable) backdrop.getBackground()).updateLiveSnapshot(liveSnap);
            backdrop.invalidate();
        }
        updateAdaptiveContrast(liveSnap);
    }

    private void swapBackdrop(Bitmap snapshot) {
        clearBackdrop();
        Bitmap oldSnapshot = behind;
        behind = snapshot;
        if (oldSnapshot != snapshot) recycle(oldSnapshot);
        applyBackdrop();
        updateAdaptiveContrast(behind);
    }

    private void updateAdaptiveContrast(Bitmap snap) {
        boolean nextDark = false;
        if (!GlassConfig.lighterMode() && snap != null && !snap.isRecycled()) {
            int sw = backdrop != null && backdrop.getWidth() > 0 ? backdrop.getWidth() : getWidth();
            int sh = backdrop != null && backdrop.getHeight() > 0 ? backdrop.getHeight() : getHeight();
            if (sw <= 0 || sh <= 0) {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                sw = dm.widthPixels;
                sh = dm.heightPixels;
            }
            if (sw > 0 && sh > 0) {
                float luma = Glass.regionLuma(snap, 0, 0, sw, sh, sw, sh);
                nextDark = Glass.isLightBackdrop(luma, darkText);
            }
        }
        if (nextDark != darkText) {
            darkText = nextDark;
            applyAdaptiveText(darkText);
        }
    }

    private void applyAdaptiveText(boolean dark) {
        if (titleView != null) titleView.setTextColor(dark ? 0xE6141418 : 0xFFFFFFFF);
        int sub = dark ? 0xB3141418 : 0xB3FFFFFF;
        for (int i = 0; i < adaptiveHeaders.size(); i++) {
            adaptiveHeaders.get(i).setTextColor(sub);
        }
    }

    void close() {
        if (!open) return;
        open = false;
        generation++;
        setVisibility(GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        clearGrid();
        clearBackdrop();
        clearSnapshot();
        if (host != null) host.onWallpaperPickerClosed();
    }

    void release() {
        if (released) return;
        released = true;
        open = false;
        generation++;
        setVisibility(GONE);
        clearGrid();
        clearBackdrop();
        clearSnapshot();
        worker.shutdownNow();
    }

    boolean handleKeyEvent(KeyEvent event) {
        if (!open || event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE) {
            close();
            return true;
        }
        return false;
    }

    void focusDefault() {
        if (!open) return;
        View target = initialFocus;
        if (target != null && target.isFocusable() && target.isShown()) {
            target.requestFocus();
        }
    }

    private void applyBackdrop() {
        clearBackdrop();
        if (behind != null && !behind.isRecycled() && !GlassConfig.lighterMode()) {
            int clarity = GlassConfig.clarity();
            backdrop.setBackground(new FrostDrawable(backdrop, behind, 0,
                    GlassConfig.settingsBackdropTop(clarity), GlassConfig.settingsBackdropBottom(clarity),
                    0, 0, 0, GlassOptics.backdrop(clarity)));
        } else {
            backdrop.setBackgroundColor(0xE80A0C14);
        }
    }

    private void buildGrid(int taskGeneration) {
        clearGrid();
        java.util.Map<String, List<String>> grouped = Scenery.grouped(getContext());
        String selected = prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER);
        List<String> names = Scenery.all(getContext());
        if (names.isEmpty()) {
            TextView empty = text(16, 500, darkText ? 0xB3141418 : 0xB3FFFFFF);
            empty.setText("Add photos or videos to Android/data/com.halo.tvhome/files/wallpapers to see them here.");
            empty.setPadding(Ui.dp(18), Ui.dp(18), Ui.dp(18), Ui.dp(18));
            empty.setFocusable(true);
            adaptiveHeaders.add(empty);
            cards.addView(empty, new LinearLayout.LayoutParams(-1, -2));
            initialFocus = empty;
            return;
        }

        for (java.util.Map.Entry<String, List<String>> entry : grouped.entrySet()) {
            String category = entry.getKey();
            List<String> catNames = entry.getValue();
            if (catNames.isEmpty()) continue;

            TextView header = text(12, 700, darkText ? 0xB3141418 : 0xB3FFFFFF);
            header.setText(Scenery.categoryLabel(category).toUpperCase(java.util.Locale.ROOT));
            header.setLetterSpacing(0.14f);
            header.setPadding(Ui.dp(8), Ui.dp(18), Ui.dp(8), Ui.dp(2));
            header.setFocusable(false);
            adaptiveHeaders.add(header);
            cards.addView(header, new LinearLayout.LayoutParams(-1, -2));

            GridLayout grid = new GridLayout(getContext());
            grid.setColumnCount(3);
            grid.setUseDefaultMargins(false);
            grid.setClipChildren(false);
            grid.setClipToPadding(false);
            for (int i = 0; i < catNames.size(); i++) {
                final String name = catNames.get(i);
                FrameLayout tile = createTile(name, selected, taskGeneration);
                GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                lp.columnSpec = GridLayout.spec(i % 3, 1f);
                lp.width = 0;
                lp.height = Ui.dp(150);
                lp.setMargins(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
                grid.addView(tile, lp);
            }
            cards.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        }

        if (initialFocus == null && !names.isEmpty()) initialFocus = thumbViews.get(0).getParent() instanceof View ? (View) thumbViews.get(0).getParent() : null;

        // Fill in outward from the selected wallpaper, which is what is on screen first.
        int n = names.size(), start = Math.max(0, names.indexOf(selected));
        for (int d = 0; d < n; d++) {
            if (start + d < n) loadThumb(names.get(start + d), thumbViews.get(start + d), taskGeneration);
            if (d > 0 && start - d >= 0) loadThumb(names.get(start - d), thumbViews.get(start - d), taskGeneration);
        }
    }

    /** Creates a focusable tile with a thumbnail and label; tracks the thumbnail in thumbViews. */
    private FrameLayout createTile(String name, String selected, int taskGeneration) {
        FrameLayout tile = new FrameLayout(getContext());
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setBackground(Glass.settingsCard(14));

        ImageView thumb = new ImageView(getContext());
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setCornerRadius(Ui.dp(8));
        thumbBg.setColor(0x26FFFFFF);
        thumb.setBackground(thumbBg);
        FrameLayout.LayoutParams thumbLp = new FrameLayout.LayoutParams(-1, -1);
        thumbLp.setMargins(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(26));
        tile.addView(thumb, thumbLp);
        thumbViews.add(thumb);

        TextView label = text(12, 600, 0xFFFFFFFF);
        label.setTextColor(Glass.FG);
        label.setText(name.replaceFirst("^(Photo|Video): ", "").replaceFirst("\\.[^.]+$", ""));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        label.setPadding(Ui.dp(4), 0, Ui.dp(4), Ui.dp(4));
        label.setDuplicateParentStateEnabled(true);
        FrameLayout.LayoutParams labelLp = new FrameLayout.LayoutParams(-1, Ui.dp(22), Gravity.BOTTOM);
        tile.addView(label, labelLp);

        if (name.equals(selected)) {
            ImageView check = new ImageView(getContext());
            check.setImageResource(R.drawable.ic_check);
            check.setImageTintList(android.content.res.ColorStateList.valueOf(0xFF30D158));
            GradientDrawable checkBg = new GradientDrawable();
            checkBg.setShape(GradientDrawable.OVAL);
            checkBg.setColor(0xB3000000);
            check.setBackground(checkBg);
            check.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
            FrameLayout.LayoutParams checkLp = new FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), Gravity.TOP | Gravity.END);
            checkLp.setMargins(0, Ui.dp(10), Ui.dp(10), 0);
            tile.addView(check, checkLp);
            initialFocus = tile;
        }

        tile.setOnClickListener(v -> {
            prefs.edit().putString("wallpaper", name)
                    .putLong("wallpaper_rotated_at", System.currentTimeMillis()).apply();
            if (host != null) host.onWallpaperSelected(name);
            close();
        });
        Glass.interactive(tile, 1.03f, true, null);
        return tile;
    }

    private void loadThumb(String name, ImageView view, int taskGeneration) {
        worker.execute(() -> {
            // The picker was closed or reopened while this waited: don't decode for nobody.
            if (generation != taskGeneration) return;
            final Bitmap result;
            try {
                result = Scenery.thumb(getContext(), name, THUMB_W, THUMB_H);
            } catch (RuntimeException e) {
                return;
            }
            if (result == null) return;
            ui.post(() -> {
                if (!released && open && generation == taskGeneration) {
                    view.setImageBitmap(result);
                    thumbBitmaps.add(result);
                } else {
                    recycle(result);
                }
            });
        });
    }

    private void clearGrid() {
        for (ImageView view : thumbViews) view.setImageDrawable(null);
        thumbViews.clear();
        for (Bitmap bitmap : thumbBitmaps) recycle(bitmap);
        thumbBitmaps.clear();
        adaptiveHeaders.clear();
        cards.removeAllViews();
        initialFocus = null;
    }

    private void clearBackdrop() {
        Drawable background = backdrop.getBackground();
        backdrop.setBackground(null);
        if (background instanceof FrostDrawable) {
            ((FrostDrawable) background).releaseRefracted();
        }
    }

    private void clearSnapshot() {
        Bitmap old = behind;
        behind = null;
        recycle(old);
    }

    private TextView text(float size, int weight, int color) {
        TextView view = new TextView(getContext());
        view.setTextSize(size);
        view.setTypeface(Ui.font(weight));
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static void recycle(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }
}
