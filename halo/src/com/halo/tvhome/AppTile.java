package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/** One app icon: rounded, lifts and tilts on focus with a specular sweep, like tvOS. */
final class AppTile extends View {
    static final PathInterpolator EASE = new PathInterpolator(0.2f, 0.9f, 0.25f, 1f);

    AppEntry app;
    final TextView label;
    /** tvOS shows names under focused icons in the grid, but never in the dock. */
    boolean showLabel = true;

    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpFocus = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint light = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final Path clipPath = new Path();
    private final float radius = Ui.dp(GridPanel.TILE_RADIUS);
    private final GlassSpring.WobbleController wobble;
    private TileLight lights;
    private float glow;
    private float pressGlow;
    private boolean keyDownPulsed;
    private ValueAnimator sheenAnim, wiggleAnim;

    AppTile(Context c, AppEntry app, TextView label) {
        super(c);
        this.app = app;
        this.label = label;
        setFocusable(true);
        setClickable(true);
        setLongClickable(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                if (!clipPath.isEmpty()) {
                    try {
                        o.setConvexPath(clipPath);
                        return;
                    } catch (Exception ignored) {}
                }
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        // Corners are baked into the art (see Art.round), so no per-frame outline clipping;
        // a subtle resting elevation floats tiles above the glass dock and grid, rising on focus.
        setElevation(Ui.dp(6));
        setCameraDistance(9000 * Ui.density);
        wobble = GlassSpring.WobbleController.attach(this, GridPanel.FOCUS_SCALE, 24f,
                (scaleX, scaleY, press, pressGlowLevel, light) -> {
                    if (glow != light || pressGlow != pressGlowLevel) {
                        glow = light;
                        pressGlow = pressGlowLevel;
                        invalidate();
                    }
                });
    }

    /**
     * tvOS focus, per Apple's HIG: the icon lifts toward the viewer, sways gently, and its surface
     * lights up. The light is a soft round glow above the top edge that drifts with the sway
     * (no diagonal sweep).
     */
    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w <= 0 || h <= 0) return;
        Squircle.set(clipPath, 0, 0, w, h, radius);
        invalidateOutline();
        lights = TileLight.get(w, h, radius, prism());
    }

    private static boolean prism() {
        return GlassConfig.dispersion() && !GlassConfig.lighterMode();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ensureGlassArt();
    }

    void ensureGlassArt() {
        if (GlassConfig.glassIcons() && app != null && app.art != null && app.glassArt == null) {
            app.glassArt = Art.glassTile(app.art, radius * app.art.getWidth() / (float) Math.max(1, Ui.dp(GridPanel.TILE_W)));
        }
    }

    void refreshGlassStyle() {
        ensureGlassArt();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        rect.set(0, 0, w, h);
        float g = Math.max(0f, Math.min(1f, glow));
        if (app != null) {
            if (GlassConfig.glassIcons() && app.glassArt != null) {
                c.drawBitmap(app.glassArt, null, rect, bmp);
                if (!GlassConfig.glassIconsStayGlass() && g > 0f && app.art != null) {
                    bmpFocus.setAlpha(Math.round(255 * g));
                    c.drawBitmap(app.art, null, rect, bmpFocus);
                }
            } else if (app.art != null) {
                c.drawBitmap(app.art, null, rect, bmp);
            }
        }
        if (w <= 0 || h <= 0) return;
        boolean prism = prism();
        if (lights == null || !lights.matches(w, h, radius, prism)) {
            lights = TileLight.get(w, h, radius, prism);  // only after a glass setting changes
        }
        drawLight(c, lights.focus, g);
        drawLight(c, lights.press, Math.min(1f, pressGlow));
        drawLight(c, lights.rest, 1f - g);
    }

    private void drawLight(Canvas c, Bitmap layer, float level) {
        if (level <= 0.002f) return;
        light.setAlpha(Math.round(255 * level));
        c.drawBitmap(layer, null, rect, light);
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        // tvOS "pull and land": the tile losing focus is tugged a few dp toward where focus
        // went, the new one arrives from that side; both settle on a spring.
        float pull = Ui.dp(5);
        int dx = direction == FOCUS_RIGHT ? 1 : direction == FOCUS_LEFT ? -1 : 0;
        int dy = direction == FOCUS_DOWN ? 1 : direction == FOCUS_UP ? -1 : 0;
        boolean light = GlassConfig.lighterMode();
        if (GlassConfig.springPhysics() && !light && wobble != null) {
            animate().cancel();
            stop(sheenAnim);
            if (gained && (dx != 0 || dy != 0)) {
                wobble.setTug(-dx * pull, -dy * pull);
            }
            wobble.setFocused(gained);
        } else {
            if (gained && (dx != 0 || dy != 0)) {
                setTranslationX(-dx * pull);
                setTranslationY(-dy * pull);
            }
            animate().scaleX(gained ? GridPanel.FOCUS_SCALE : 1f).scaleY(gained ? GridPanel.FOCUS_SCALE : 1f)
                    .translationZ(gained ? Ui.dp(24) : 0).translationX(0).translationY(0)
                    .setDuration(light ? 140 : (gained ? 320 : 280)).setInterpolator(Spring.FOCUS).start();
            stop(sheenAnim);
            pressGlow = 0f;
            sheenAnim = ValueAnimator.ofFloat(glow, gained ? 1f : 0f);
            sheenAnim.setDuration(light ? 110 : (gained ? 220 : 150));
            sheenAnim.setInterpolator(EASE);
            sheenAnim.addUpdateListener(a -> {
                glow = (float) a.getAnimatedValue();
                invalidate();
            });
            sheenAnim.start();
        }
        label.animate().alpha(gained && showLabel ? 1f : 0f).translationY(gained ? Ui.dp(8) : 0)
                .setDuration(light ? 110 : (gained ? 220 : 120)).setInterpolator(EASE).start();
        // No continuous sway: with a button remote there is no thumb to follow, and an endless
        // animation keeps the TV GPU busy, which delayed every remote press.
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (event.getRepeatCount() == 0
                && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                && GlassConfig.springPhysics() && !GlassConfig.lighterMode() && wobble != null) {
            keyDownPulsed = true;
            wobble.pulsePress();
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        boolean handled = super.onKeyUp(keyCode, event);
        keyDownPulsed = false;
        return handled;
    }

    @Override
    public boolean performClick() {
        if (!keyDownPulsed && GlassConfig.springPhysics() && !GlassConfig.lighterMode() && wobble != null) {
            wobble.pulsePress();
        }
        keyDownPulsed = false;
        return super.performClick();
    }

    /** A nudge toward a d-pad press that hits the edge of the grid. */
    void nudge(int dx, int dy) {
        if (GlassConfig.springPhysics() && !GlassConfig.lighterMode() && wobble != null) {
            float limit = Ui.dp(8);
            float rx = GlassSpring.rubberBand(dx * Ui.dp(12), limit, 0.55f);
            float ry = GlassSpring.rubberBand(dy * Ui.dp(12), limit, 0.55f);
            wobble.kickNudge(rx, ry);
            return;
        }
        animate().translationX(dx * Ui.dp(7)).translationY(dy * Ui.dp(7)).setDuration(80)
                .setInterpolator(EASE)
                .withEndAction(() -> animate().translationX(0).translationY(0).setDuration(340)
                        .setInterpolator(new Spring(0.45f, 4f)).start())
                .start();
    }

    /** Losing focus toward (dx, dy): a quick tug that way before the spring brings it home. */
    void tug(int dx, int dy) {
        if (GlassConfig.springPhysics() && !GlassConfig.lighterMode() && wobble != null) {
            wobble.setTug(dx * Ui.dp(5), dy * Ui.dp(5));
            return;
        }
        setTranslationX(dx * Ui.dp(5));
        setTranslationY(dy * Ui.dp(5));
    }

    void wiggle(boolean on) {
        stop(wiggleAnim);
        if (!on) {
            setRotation(0);
            return;
        }
        wiggleAnim = ValueAnimator.ofFloat(-1.6f, 1.6f);
        wiggleAnim.setDuration(130);
        wiggleAnim.setRepeatMode(ValueAnimator.REVERSE);
        wiggleAnim.setRepeatCount(ValueAnimator.INFINITE);
        wiggleAnim.addUpdateListener(a -> setRotation((float) a.getAnimatedValue()));
        wiggleAnim.start();
    }

    private static void stop(ValueAnimator a) {
        if (a != null) a.cancel();
    }
}
