package com.halo.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.ImageView;

/**
 * Sleep mode: the Power Off control shows the current wallpaper full-screen, static. Replaces the
 * Art Mode screensaver (which cycles pictures) with the wallpaper as the "off" state. Any key press
 * or a wake screen returns to the home screen.
 */
public class SleepModeActivity extends Activity {
    private ImageView wallpaperView;
    private final BroadcastReceiver wake = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        wallpaperView = new ImageView(this);
        wallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wallpaperView.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(wallpaperView);
        loadWallpaper();
        registerReceiver(wake, new android.content.IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    private void loadWallpaper() {
        SharedPreferences prefs = getSharedPreferences("halo", MODE_PRIVATE);
        String name = prefs.getString("wallpaper", Scenery.DEFAULT_WALLPAPER);
        Bitmap bmp = Scenery.load(this, name);
        if (bmp == null || bmp.isRecycled()) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        // Art.toScreen recycles its source, so bmp is consumed here.
        Bitmap screen = Art.toScreen(bmp, dm);
        wallpaperView.setImageBitmap(screen);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) finish();
        return true;
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(wake);
        super.onDestroy();
    }
}
