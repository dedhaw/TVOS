package com.halo.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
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
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint prismEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint();
    private final Paint causticPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pressGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix sheenMatrix = new Matrix();
    private final RectF rect = new RectF();
    private final Path clipPath = new Path(), edgePath = new Path(), prismPath = new Path();
    private final float radius = Ui.dp(GridPanel.TILE_RADIUS);
    private final GlassSpring.WobbleController wobble;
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
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1, Ui.dp(0.75f)));
        focusEdge.setStyle(Paint.Style.STROKE);
        focusEdge.setStrokeWidth(edge.getStrokeWidth());
        prismEdge.setStyle(Paint.Style.STROKE);
        prismEdge.setStrokeWidth(Math.max(1, Ui.dp(1f)));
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
        float in = edge.getStrokeWidth() * 0.5f;
        Squircle.set(edgePath, in, in, w - in, h - in, Math.max(0f, radius - in));
        float in2 = in + prismEdge.getStrokeWidth() * 0.5f;
        Squircle.set(prismPath, in2, in2, w - in2, h - in2, Math.max(0f, radius - in2));
        invalidateOutline();
        gloss.setShader(new RadialGradient(0, 0, w * 0.85f,
                new int[] {0x6BFFFFFF, 0x26FFFFFF, 0x00FFFFFF}, new float[] {0f, 0.45f, 1f},
                Shader.TileMode.CLAMP));
        edge.setShader(new LinearGradient(0, 0, w * 0.45f, h,
                new int[] {0x73FFFFFF, 0x26FFFFFF, 0x33000000}, new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
        focusEdge.setShader(new LinearGradient(0, 0, w * 0.45f, h,
                new int[] {0xF2FFFFFF, 0x55FFFFFF, 0x99FFFFFF}, new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
        prismEdge.setShader(new LinearGradient(0, 0, w * 0.65f, h,
                new int[] {0x55A8E8FF, 0x00FFFFFF, 0x44FFD8B0}, new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
        causticPaint.setShader(new LinearGradient(
                0f, h - Math.max(1f, h * 0.28f), 0f, h,
                new int[] {0x00FFFFFF, 0x28FFEBD8},
                new float[] {0f, 1f}, Shader.TileMode.CLAMP));
        RadialGradient pressGlowShader = new RadialGradient(
                0f, 0f, 1f,
                new int[] {0x88FFFFFF, 0x38FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
        sheenMatrix.setScale(Math.max(1f, w * 0.58f), Math.max(1f, h * 0.72f));
        sheenMatrix.postTranslate(w * 0.5f, h * 0.5f);
        pressGlowShader.setLocalMatrix(sheenMatrix);
        pressGlowPaint.setShader(pressGlowShader);
        placeLight(0f);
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

    /** Light position for sway phase t (radians): above centre, drifting side to side. */
    private void placeLight(float t) {
        int w = getWidth(), h = getHeight();
        sheenMatrix.setTranslate(w * (0.5f + 0.16f * (float) Math.sin(t)), -h * (0.12f + 0.06f * (float) Math.cos(t)));
        if (gloss.getShader() != null) gloss.getShader().setLocalMatrix(sheenMatrix);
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
        if (g > 0f) {
            int gAlpha = Math.round(255 * g);
            gloss.setAlpha(gAlpha);
            c.drawPath(clipPath, gloss);
            causticPaint.setAlpha(gAlpha);
            c.drawPath(clipPath, causticPaint);
        }
        if (pressGlow > 0.002f) {
            float pg = Math.min(1f, pressGlow);
            pressGlowPaint.setAlpha(Math.round(255 * pg));
            c.drawPath(clipPath, pressGlowPaint);
        }
        if (g < 1f) {
            edge.setAlpha(Math.round(255 * (1f - g)));
            c.drawPath(edgePath, edge);
        }
        if (g > 0f) {
            focusEdge.setAlpha(Math.round(255 * g));
            c.drawPath(edgePath, focusEdge);
            if (GlassConfig.dispersion() && !GlassConfig.lighterMode()) {
                prismEdge.setAlpha(Math.round(255 * g));
                c.drawPath(prismPath, prismEdge);
            }
        }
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
        placeLight(0f);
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
