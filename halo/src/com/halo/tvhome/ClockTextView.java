package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.View;

/**
 * The big clock digits, rendered as Liquid Glass the same way the dock is: the frosted wallpaper
 * seen through each glyph (slightly magnified, like a lens), a milky white body that is brighter
 * at the top, a bright rim that catches the light along the top edge, and a soft drop shadow.
 *
 * Every shader and gradient is built when the text size or backdrop changes; {@link #onDraw}
 * only updates a reused matrix and issues draw calls.
 */
final class ClockTextView extends View {
    /** Lens magnification of the backdrop seen through the digits. */
    private static final float LENS = 1.07f;

    private final Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix lens = new Matrix();
    private final Rect bounds = new Rect();
    private final int[] loc = new int[2];
    /** Glyph outlines with overlapping contours merged, so the rim never traces inner seams. */
    private final Path raw = new Path();
    private final Path glyphs = new Path();

    private String text = "";
    private float textSize;
    private float letterSpacing = -0.02f;
    private Bitmap frost;
    private BitmapShader frostShader;
    private float glyphTop, glyphBottom;

    ClockTextView(Context c) {
        super(c);
        for (Paint p : new Paint[] {glass, body, rim}) {
            p.setTypeface(Ui.font(640));
            p.setTextAlign(Paint.Align.CENTER);
            p.setLetterSpacing(letterSpacing);
        }
        rim.setStyle(Paint.Style.STROKE);
        setTextSize(Ui.dp(150));
    }

    void setTime(String t) {
        if (t == null || t.equals(text)) return;
        text = t;
        rebuildPath();
        invalidate();
    }

    /** Text size in px. */
    void setTextSize(float px) {
        textSize = px;
        glass.setTextSize(px);
        body.setTextSize(px);
        rim.setTextSize(px);
        rim.setStrokeWidth(Math.max(1.5f, px * 0.011f));
        // Digits have no descenders: measure the cap band once so layout and depth masking
        // know exactly where the glass sits.
        body.getTextBounds("0123456789", 0, 10, bounds);
        glyphTop = (height() - bounds.height()) / 2f;
        glyphBottom = glyphTop + bounds.height();
        rebuildShaders();
        rebuildPath();
        requestLayout();
        invalidate();
    }

    void setLetterSpacing(float ls) {
        if (ls == letterSpacing) return;
        letterSpacing = ls;
        glass.setLetterSpacing(ls);
        body.setLetterSpacing(ls);
        rim.setLetterSpacing(ls);
        rebuildPath();
        invalidate();
    }

    /**
     * The frosted, screen-sized backdrop the dock uses. Not owned: the caller swaps in the
     * replacement before recycling the old one. Null falls back to a solid milky body.
     */
    void setFrost(Bitmap b) {
        if (b != null && b.isRecycled()) b = null;
        if (b == frost) return;
        frost = b;
        frostShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        glass.setShader(frostShader);
        rebuildShaders();
        invalidate();
    }

    /** Width of the widest time this clock shows, in px. */
    float maxTextWidth() {
        return body.measureText("00:00");
    }

    /** Top / bottom of the digit glyphs, relative to this view. */
    float glyphTop() {
        return glyphTop;
    }

    float glyphBottom() {
        return glyphBottom;
    }

    private int height() {
        return Math.round(textSize * 0.98f);
    }

    private void rebuildShaders() {
        // Without a backdrop the body carries the whole glyph, so it is far more opaque.
        boolean solid = frostShader == null;
        body.setShader(new LinearGradient(0, glyphTop, 0, glyphBottom,
                solid ? new int[] {0xF2FFFFFF, 0xD9FFFFFF, 0xC7FFFFFF}
                      : new int[] {0xA6FFFFFF, 0x5CFFFFFF, 0x45FFFFFF},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        // The shadow rides on whichever layer is drawn first.
        Paint first = solid ? body : glass;
        Paint other = solid ? glass : body;
        first.setShadowLayer(textSize * 0.07f, 0f, textSize * 0.025f, 0x4D000000);
        other.clearShadowLayer();
        // Rim: bright along the lit top edge, fading through the middle, a faint bounce at the base.
        rim.setShader(new LinearGradient(0, glyphTop, 0, glyphBottom,
                new int[] {0xF2FFFFFF, 0x59FFFFFF, 0x26FFFFFF, 0x8CFFFFFF},
                new float[] {0f, 0.35f, 0.75f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        rebuildPath();
    }

    /** Rebuilds the merged outline after text, size or spacing changed — never in onDraw. */
    private void rebuildPath() {
        raw.rewind();
        glyphs.rewind();
        if (getWidth() <= 0 || text.isEmpty()) return;
        body.getTextPath(text, 0, text.length(), getWidth() / 2f, glyphBottom, raw);
        glyphs.op(raw, Path.Op.UNION);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), wSpec), height());
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        if (w <= 0 || text.isEmpty()) return;
        float cx = w / 2f;
        if (frostShader != null && frost != null && !frost.isRecycled()) {
            // Map the screen-sized frost under the glyphs, magnified about their centre.
            getLocationOnScreen(loc);
            lens.setTranslate(-loc[0], -loc[1]);
            lens.postScale(LENS, LENS, cx, (glyphTop + glyphBottom) / 2f);
            frostShader.setLocalMatrix(lens);
            c.drawPath(glyphs, glass);
        }
        c.drawPath(glyphs, body);
        c.drawPath(glyphs, rim);
    }
}
