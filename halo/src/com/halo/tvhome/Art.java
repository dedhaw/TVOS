package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;

/** Builds tile artwork, blurred backdrops and screen-scaled backdrops. */
final class Art {
    static final int STYLE_AUTO = 0, STYLE_BLEED = 1, STYLE_CARD = 2, STYLE_DARK_GLASS = 3;
    static final String[] STYLE_LABELS = {"Auto", "Full Bleed", "macOS Card", "Dark Glass"};

    /** Computes the tight bounding box of pixels with alpha &gt; 24 (falls back to full bitmap). */
    static Rect trimAlphaBounds(Bitmap b) {
        if (b == null || b.isRecycled()) return new Rect(0, 0, 0, 0);
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) > 24) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) return new Rect(0, 0, w, h);
        return new Rect(minX, minY, maxX + 1, maxY + 1);
    }

    /**
     * Android TV banners are typically 16:9 while tvOS tiles are 5:3. Uses a 128x72 probe to
     * sample smoothed edge colors, cover-fits near-5:3 banners, and feathers horizontal seams.
     */
    static Bitmap fromBanner(Drawable banner, int w, int h) {
        if (banner == null) return darkStudioBackdrop(w, h);
        int iw = banner.getIntrinsicWidth(), ih = banner.getIntrinsicHeight();
        float aspect = (iw > 0 && ih > 0) ? iw / (float) ih : 16f / 9f;

        final int pw = 128, ph = 72;
        Bitmap probe = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
        Canvas pc = new Canvas(probe);
        pc.drawColor(0xFF2C2C2E);
        banner.setBounds(0, 0, pw, ph);
        banner.draw(pc);
        int top = rowsAverage(probe, 0, 2);
        int bottom = rowsAverage(probe, ph - 2, 2);
        probe.recycle();

        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        float targetAspect = w / (float) Math.max(1, h);

        if (Math.abs(aspect - targetAspect) / targetAspect <= 0.04f) {
            p.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            int dw, dh;
            if (aspect >= targetAspect) {
                dh = h;
                dw = Math.round(h * aspect);
            } else {
                dw = w;
                dh = Math.round(w / aspect);
            }
            int dx = (w - dw) / 2, dy = (h - dh) / 2;
            banner.setBounds(dx, dy, dx + dw, dy + dh);
            banner.draw(c);
            return b;
        }

        int bh = Math.max(1, Math.round(w / aspect));
        int y = (h - bh) / 2;
        if (y > 1) {
            p.setShader(new LinearGradient(0, 0, 0, y + 2,
                    scaleColor(top, 0.84f), top, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, y + 2, p);
            p.setShader(new LinearGradient(0, y, 0, y + bh,
                    top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, y, w, y + bh, p);
            p.setShader(new LinearGradient(0, y + bh - 2, 0, h,
                    bottom, scaleColor(bottom, 0.72f), Shader.TileMode.CLAMP));
            c.drawRect(0, y + bh - 2, w, h, p);

            Bitmap tmp = Bitmap.createBitmap(w, bh, Bitmap.Config.ARGB_8888);
            Canvas tc = new Canvas(tmp);
            banner.setBounds(0, 0, w, bh);
            banner.draw(tc);

            float feather = Math.min(5f, bh * 0.15f);
            Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            mask.setShader(new LinearGradient(0, 0, 0, feather,
                    0x00FFFFFF, 0xFFFFFFFF, Shader.TileMode.CLAMP));
            tc.drawRect(0, 0, w, feather, mask);
            mask.setShader(new LinearGradient(0, bh - feather, 0, bh,
                    0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            tc.drawRect(0, bh - feather, w, bh, mask);

            c.drawBitmap(tmp, 0, y, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            tmp.recycle();
        } else {
            p.setShader(new LinearGradient(0, 0, 0, h, top, bottom, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            banner.setBounds(0, y, w, y + bh);
            banner.draw(c);
        }
        return b;
    }

    /** Composes an Android AdaptiveIconDrawable cleanly without distortion or double-boxing. */
    static Bitmap fromAdaptiveIcon(AdaptiveIconDrawable icon, int w, int h) {
        if (icon == null) return darkStudioBackdrop(w, h);
        Drawable bg = icon.getBackground();
        Drawable fg = icon.getForeground();

        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);

        boolean bgDrawn = false;
        if (bg != null) {
            final int ps = 64;
            Bitmap probe = Bitmap.createBitmap(ps, ps, Bitmap.Config.ARGB_8888);
            Canvas pc = new Canvas(probe);
            bg.setBounds(0, 0, ps, ps);
            bg.draw(pc);

            int[] px = new int[ps * ps];
            probe.getPixels(px, 0, ps, 0, 0, ps, ps);
            probe.recycle();

            long rSum = 0, gSum = 0, bSum = 0;
            int opaqueCount = 0;
            for (int p : px) {
                if ((p >>> 24) >= 128) {
                    rSum += (p >> 16) & 0xFF;
                    gSum += (p >> 8) & 0xFF;
                    bSum += p & 0xFF;
                    opaqueCount++;
                }
            }
            if (opaqueCount > (px.length / 4)) {
                int avgR = (int) (rSum / opaqueCount);
                int avgG = (int) (gSum / opaqueCount);
                int avgB = (int) (bSum / opaqueCount);
                long diffSum = 0;
                for (int p : px) {
                    if ((p >>> 24) >= 128) {
                        diffSum += Math.abs(((p >> 16) & 0xFF) - avgR)
                                + Math.abs(((p >> 8) & 0xFF) - avgG)
                                + Math.abs((p & 0xFF) - avgB);
                    }
                }
                float meanDev = diffSum / (float) (opaqueCount * 3);
                int avgColor = Color.rgb(avgR, avgG, avgB);
                if (meanDev < 12f) {
                    drawStudioBackdrop(c, w, h, avgColor);
                } else {
                    c.drawColor(avgColor);
                    c.save();
                    c.clipRect(0, 0, w, h);
                    int size = Math.max(w, h);
                    int left = (w - size) / 2;
                    int top = (h - size) / 2;
                    bg.setBounds(left, top, left + size, top + size);
                    bg.draw(c);
                    c.restore();
                }
                bgDrawn = true;
            }
        }

        if (fg != null) {
            int fgSize = Math.max(256, h * 2);
            Bitmap fgBmp = Bitmap.createBitmap(fgSize, fgSize, Bitmap.Config.ARGB_8888);
            Canvas fc = new Canvas(fgBmp);
            fg.setBounds(0, 0, fgSize, fgSize);
            fg.draw(fc);
            Rect bounds = trimAlphaBounds(fgBmp);

            if (!bgDrawn) {
                Bitmap cropped = Bitmap.createBitmap(fgBmp, bounds.left, bounds.top, bounds.width(), bounds.height());
                int dom = dominantColor(cropped);
                cropped.recycle();
                drawStudioBackdrop(c, w, h, dom);
                bgDrawn = true;
            }

            if (hasOpaquePixels(fgBmp, bounds)) {
                drawGlyphWithShadow(c, fgBmp, bounds, w, h, w * 0.72f, h * 0.64f);
            }
            fgBmp.recycle();
        }

        if (!bgDrawn) {
            drawObsidianBackdrop(c, w, h);
        }
        return out;
    }

    /** tvOS/macOS studio tile for apps that ship an AdaptiveIcon, legacy square badge, or floating glyph. */
    static Bitmap fromIcon(Drawable icon, int w, int h) {
        if (icon == null) return darkStudioBackdrop(w, h);
        if (icon instanceof AdaptiveIconDrawable) {
            return fromAdaptiveIcon((AdaptiveIconDrawable) icon, w, h);
        }

        int size = Math.max(256, h * 2);
        Bitmap work = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas wc = new Canvas(work);
        icon.setBounds(0, 0, size, size);
        icon.draw(wc);

        Rect bounds = trimAlphaBounds(work);
        Bitmap trimmed;
        if (bounds.left == 0 && bounds.top == 0 && bounds.width() == size && bounds.height() == size) {
            trimmed = work;
        } else {
            trimmed = Bitmap.createBitmap(work, bounds.left, bounds.top, bounds.width(), bounds.height());
            work.recycle();
        }

        if (isOpaqueBadge(trimmed)) {
            Bitmap out = composeOpaqueArtwork(trimmed, w, h, STYLE_AUTO);
            trimmed.recycle();
            return out;
        }

        int base = dominantColor(trimmed);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        drawStudioBackdrop(c, w, h, base);
        drawGlyphWithShadow(c, trimmed, new Rect(0, 0, trimmed.getWidth(), trimmed.getHeight()),
                w, h, w * 0.70f, h * 0.64f);
        trimmed.recycle();
        return out;
    }

    /**
     * Composes custom artwork onto a 5:3 tile according to {@code style}. Never recycles {@code src}.
     */
    static Bitmap fromCustom(Bitmap src, int w, int h, int style) {
        if (src == null || src.isRecycled()) return darkStudioBackdrop(w, h);
        float aspect = src.getWidth() / (float) Math.max(1, src.getHeight());
        if (style == STYLE_AUTO && aspect >= 1.35f) {
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            float scale = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate((w - src.getWidth() * scale) * 0.5f, (h - src.getHeight() * scale) * 0.5f);
            c.drawBitmap(src, m, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
            return out;
        }
        return composeOpaqueArtwork(src, w, h, style);
    }

    /** Apple App Store-inspired studio tile. */
    static Bitmap storeArt(Context ctx, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {0xFF38B6FF, 0xFF0A84FF, 0xFF004AC6},
                new float[] {0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        p.setShader(new RadialGradient(w * 0.5f, h * 0.14f, Math.max(w, h) * 0.72f,
                0x44C8F0FF, 0x00C8F0FF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        Drawable icon = null;
        try {
            icon = ctx.getDrawable(R.drawable.ic_store);
        } catch (Exception ignored) {}
        if (icon != null) {
            int s = Math.round(h * 0.56f);
            Bitmap glyph = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas gc = new Canvas(glyph);
            Drawable d = icon.mutate();
            d.setTint(0xFFF5FAFF);
            d.setBounds(0, 0, s, s);
            d.draw(gc);
            drawGlyphWithShadow(c, glyph, new Rect(0, 0, s, s), w, h, s, s);
            glyph.recycle();
        }
        return b;
    }

    private static Bitmap composeOpaqueArtwork(Bitmap src, int w, int h, int style) {
        Rect trim = trimAlphaBounds(src);
        int resolved = style;
        int perimeterColor = samplePerimeterColor(src, trim);
        if (resolved == STYLE_AUTO) {
            resolved = isPerimeterUniform(src, trim) ? STYLE_BLEED : STYLE_CARD;
        }

        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);

        if (resolved == STYLE_BLEED) {
            int topC = liftColor(perimeterColor, 1.07f);
            int botC = scaleColor(perimeterColor, 0.86f);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, 0, h,
                    new int[] {topC, perimeterColor, botC},
                    new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);

            float trimAspect = trim.width() / (float) Math.max(1, trim.height());
            int drawH = h;
            int drawW = Math.round(h * trimAspect);
            if (drawW > w) {
                drawW = w;
                drawH = Math.max(1, Math.round(w / trimAspect));
            }
            Bitmap artTmp = Bitmap.createBitmap(drawW, drawH, Bitmap.Config.ARGB_8888);
            Canvas ac = new Canvas(artTmp);
            ac.drawBitmap(src, trim, new Rect(0, 0, drawW, drawH),
                    new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));

            float featherX = Math.min(8f, drawW * 0.12f);
            Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            mask.setShader(new LinearGradient(0, 0, featherX, 0,
                    0x00FFFFFF, 0xFFFFFFFF, Shader.TileMode.CLAMP));
            ac.drawRect(0, 0, featherX, drawH, mask);
            mask.setShader(new LinearGradient(drawW - featherX, 0, drawW, 0,
                    0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            ac.drawRect(drawW - featherX, 0, drawW, drawH, mask);
            if (drawH < h - 2) {
                float featherY = Math.min(5f, drawH * 0.12f);
                mask.setShader(new LinearGradient(0, 0, 0, featherY,
                        0x00FFFFFF, 0xFFFFFFFF, Shader.TileMode.CLAMP));
                ac.drawRect(0, 0, drawW, featherY, mask);
                mask.setShader(new LinearGradient(0, drawH - featherY, 0, drawH,
                        0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
                ac.drawRect(0, drawH - featherY, drawW, drawH, mask);
            }

            c.drawBitmap(artTmp, (w - drawW) * 0.5f, (h - drawH) * 0.5f,
                    new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            artTmp.recycle();
            return out;
        }

        if (resolved == STYLE_DARK_GLASS) {
            drawObsidianBackdrop(c, w, h);
            if (isRegionOpaqueBadge(src, trim)) {
                int s = Math.round(h * 0.74f);
                drawCenteredSquircleCard(c, src, trim, w, h, s);
            } else {
                drawGlyphWithShadow(c, src, trim, w, h, w * 0.70f, h * 0.64f);
            }
            return out;
        }

        // STYLE_CARD
        Bitmap bgSmall = Bitmap.createBitmap(120, 72, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(bgSmall);
        float bgScale = Math.max(120f / Math.max(1, trim.width()), 72f / Math.max(1, trim.height()));
        int bw = Math.round(trim.width() * bgScale);
        int bh = Math.round(trim.height() * bgScale);
        int bx = (120 - bw) / 2, by = (72 - bh) / 2;
        bc.drawColor(perimeterColor);
        bc.drawBitmap(src, trim, new Rect(bx, by, bx + bw, by + bh),
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        blurInPlace(bgSmall, 4, 2);
        Bitmap satBg = saturateAndLift(bgSmall, 1.38f, 0.88f);
        if (satBg != null && satBg != bgSmall) bgSmall.recycle();
        Bitmap finalBg = satBg != null ? satBg : bgSmall;
        c.drawBitmap(finalBg, new Rect(0, 0, finalBg.getWidth(), finalBg.getHeight()),
                new Rect(0, 0, w, h), new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        finalBg.recycle();

        Paint dimP = new Paint(Paint.DITHER_FLAG);
        dimP.setShader(new LinearGradient(0, 0, 0, h, 0x33080A10, 0x5E080A10, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, dimP);

        int s = Math.round(h * 0.78f);
        drawCenteredSquircleCard(c, src, trim, w, h, s);
        return out;
    }

    private static void drawCenteredSquircleCard(Canvas c, Bitmap src, Rect trim, int w, int h, int s) {
        float cardR = s * 0.22f;
        Bitmap card = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(card);

        Bitmap squareSrc = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas sc = new Canvas(squareSrc);
        float scale = Math.max(s / (float) Math.max(1, trim.width()), s / (float) Math.max(1, trim.height()));
        int dw = Math.round(trim.width() * scale);
        int dh = Math.round(trim.height() * scale);
        int dx = (s - dw) / 2, dy = (s - dh) / 2;
        sc.drawBitmap(src, trim, new Rect(dx, dy, dx + dw, dy + dh),
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));

        Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        cp.setShader(new BitmapShader(squareSrc, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        cc.drawPath(Squircle.build(0, 0, s, s, cardR), cp);
        squareSrc.recycle();

        int cx = (w - s) / 2, cy = (h - s) / 2;
        Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        blurPaint.setMaskFilter(new BlurMaskFilter(Math.max(3f, h * 0.055f), BlurMaskFilter.Blur.NORMAL));
        int[] offset = new int[2];
        Bitmap shadow = card.extractAlpha(blurPaint, offset);
        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        sp.setColor(0x5A000000);
        c.drawBitmap(shadow, cx + offset[0], cy + Math.max(2f, h * 0.035f) + offset[1], sp);
        shadow.recycle();

        Paint contact = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        contact.setColorFilter(new PorterDuffColorFilter(0x28000000, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(card, cx, cy + Math.max(1f, h * 0.012f), contact);

        c.drawBitmap(card, cx, cy, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        card.recycle();

        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.25f);
        rim.setShader(new LinearGradient(cx, cy, cx, cy + s,
                new int[] {0x52FFFFFF, 0x1AFFFFFF, 0x12000000},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(Squircle.build(cx + 0.625f, cy + 0.625f, cx + s - 0.625f, cy + s - 0.625f,
                Math.max(0f, cardR - 0.625f)), rim);
    }

    private static void drawGlyphWithShadow(Canvas c, Bitmap src, Rect srcBounds, int w, int h, float maxW, float maxH) {
        int sw = Math.max(1, srcBounds.width());
        int sh = Math.max(1, srcBounds.height());
        float scale = Math.min(maxW / sw, maxH / sh);
        int dw = Math.max(1, Math.round(sw * scale));
        int dh = Math.max(1, Math.round(sh * scale));

        Bitmap glyph = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888);
        Canvas gc = new Canvas(glyph);
        gc.drawBitmap(src, srcBounds, new Rect(0, 0, dw, dh),
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));

        int ix = Math.round((w - dw) * 0.5f);
        int iy = Math.round((h - dh) * 0.5f);

        Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float blurR = Math.max(2f, h * 0.045f);
        blurPaint.setMaskFilter(new BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL));
        int[] offset = new int[2];
        Bitmap shadow = glyph.extractAlpha(blurPaint, offset);
        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        sp.setColor(0x4D000000);
        c.drawBitmap(shadow, ix + offset[0], iy + Math.max(2f, h * 0.032f) + offset[1], sp);
        shadow.recycle();

        Paint contact = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        contact.setColorFilter(new PorterDuffColorFilter(0x24000000, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(glyph, ix, iy + Math.max(1f, h * 0.012f), contact);

        c.drawBitmap(glyph, ix, iy, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        glyph.recycle();
    }

    private static void drawStudioBackdrop(Canvas c, int w, int h, int base) {
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        hsv[2] = Math.min(hsv[2], 0.64f);
        int top = Color.HSVToColor(new float[] {hsv[0], Math.max(0f, hsv[1] * 0.88f), Math.min(1f, hsv[2] + 0.22f)});
        int mid = Color.HSVToColor(new float[] {hsv[0], hsv[1], hsv[2] * 0.92f});
        int bottom = Color.HSVToColor(new float[] {hsv[0], Math.min(1f, hsv[1] + 0.12f), hsv[2] * 0.48f});

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {top, mid, bottom}, new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        int glow = Color.HSVToColor(0x44, new float[] {hsv[0], Math.max(0f, hsv[1] * 0.45f), 1f});
        p.setShader(new RadialGradient(w * 0.5f, h * 0.14f, Math.max(w, h) * 0.72f,
                glow, glow & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    private static void drawObsidianBackdrop(Canvas c, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {0xFF23252C, 0xFF171920, 0xFF0E1015},
                new float[] {0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.5f, h * 0.12f, Math.max(w, h) * 0.72f,
                0x28FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    private static Bitmap darkStudioBackdrop(int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        drawObsidianBackdrop(new Canvas(b), w, h);
        return b;
    }

    private static boolean hasOpaquePixels(Bitmap b, Rect r) {
        int sx = Math.max(0, r.left), sy = Math.max(0, r.top);
        int ex = Math.min(b.getWidth(), r.right), ey = Math.min(b.getHeight(), r.bottom);
        int stepX = Math.max(1, (ex - sx) / 16);
        int stepY = Math.max(1, (ey - sy) / 16);
        for (int y = sy; y < ey; y += stepY) {
            for (int x = sx; x < ex; x += stepX) {
                if ((b.getPixel(x, y) >>> 24) > 24) return true;
            }
        }
        return false;
    }

    private static boolean isOpaqueBadge(Bitmap b) {
        return isRegionOpaqueBadge(b, new Rect(0, 0, b.getWidth(), b.getHeight()));
    }

    private static boolean isRegionOpaqueBadge(Bitmap b, Rect r) {
        int rw = r.width(), rh = r.height();
        if (rw <= 4 || rh <= 4) return false;
        int samples = 0, opaque = 0;
        int stepX = Math.max(1, rw / 24);
        int stepY = Math.max(1, rh / 24);
        int insetX = Math.max(1, Math.round(rw * 0.04f));
        int insetY = Math.max(1, Math.round(rh * 0.04f));
        for (int x = r.left; x < r.right; x += stepX) {
            samples += 2;
            if ((b.getPixel(x, r.top) >>> 24) >= 200) opaque++;
            if ((b.getPixel(x, r.bottom - 1) >>> 24) >= 200) opaque++;
        }
        for (int y = r.top; y < r.bottom; y += stepY) {
            samples += 2;
            if ((b.getPixel(r.left, y) >>> 24) >= 200) opaque++;
            if ((b.getPixel(r.right - 1, y) >>> 24) >= 200) opaque++;
        }
        int[] cx = {r.left + insetX, r.right - 1 - insetX, r.left + insetX, r.right - 1 - insetX};
        int[] cy = {r.top + insetY, r.top + insetY, r.bottom - 1 - insetY, r.bottom - 1 - insetY};
        for (int i = 0; i < 4; i++) {
            samples++;
            if ((b.getPixel(cx[i], cy[i]) >>> 24) >= 200) opaque++;
        }
        return samples > 0 && (opaque / (float) samples) >= 0.75f;
    }

    private static int samplePerimeterColor(Bitmap b, Rect r) {
        long rs = 0, gs = 0, bs = 0;
        int count = 0;
        int rw = r.width(), rh = r.height();
        int stepX = Math.max(1, rw / 32);
        int stepY = Math.max(1, rh / 32);
        for (int yOff = 0; yOff < Math.min(2, rh); yOff++) {
            for (int x = r.left; x < r.right; x += stepX) {
                int pTop = b.getPixel(x, r.top + yOff);
                if ((pTop >>> 24) >= 200) {
                    rs += (pTop >> 16) & 0xFF; gs += (pTop >> 8) & 0xFF; bs += pTop & 0xFF; count++;
                }
                int pBot = b.getPixel(x, r.bottom - 1 - yOff);
                if ((pBot >>> 24) >= 200) {
                    rs += (pBot >> 16) & 0xFF; gs += (pBot >> 8) & 0xFF; bs += pBot & 0xFF; count++;
                }
            }
        }
        for (int xOff = 0; xOff < Math.min(2, rw); xOff++) {
            for (int y = r.top; y < r.bottom; y += stepY) {
                int pL = b.getPixel(r.left + xOff, y);
                if ((pL >>> 24) >= 200) {
                    rs += (pL >> 16) & 0xFF; gs += (pL >> 8) & 0xFF; bs += pL & 0xFF; count++;
                }
                int pR = b.getPixel(r.right - 1 - xOff, y);
                if ((pR >>> 24) >= 200) {
                    rs += (pR >> 16) & 0xFF; gs += (pR >> 8) & 0xFF; bs += pR & 0xFF; count++;
                }
            }
        }
        if (count > 0) return Color.rgb((int) (rs / count), (int) (gs / count), (int) (bs / count));
        Bitmap sub = Bitmap.createBitmap(b, r.left, r.top, Math.max(1, rw), Math.max(1, rh));
        int dom = dominantColor(sub);
        sub.recycle();
        return dom;
    }

    private static boolean isPerimeterUniform(Bitmap b, Rect r) {
        int avg = samplePerimeterColor(b, r);
        int ar = Color.red(avg), ag = Color.green(avg), ab = Color.blue(avg);
        long diff = 0;
        int count = 0;
        int rw = r.width(), rh = r.height();
        int stepX = Math.max(1, rw / 24);
        int stepY = Math.max(1, rh / 24);
        for (int x = r.left; x < r.right; x += stepX) {
            int pTop = b.getPixel(x, r.top);
            if ((pTop >>> 24) >= 200) {
                diff += Math.abs(((pTop >> 16) & 0xFF) - ar)
                        + Math.abs(((pTop >> 8) & 0xFF) - ag)
                        + Math.abs((pTop & 0xFF) - ab);
                count++;
            }
            int pBot = b.getPixel(x, r.bottom - 1);
            if ((pBot >>> 24) >= 200) {
                diff += Math.abs(((pBot >> 16) & 0xFF) - ar)
                        + Math.abs(((pBot >> 8) & 0xFF) - ag)
                        + Math.abs((pBot & 0xFF) - ab);
                count++;
            }
        }
        for (int y = r.top; y < r.bottom; y += stepY) {
            int pL = b.getPixel(r.left, y);
            if ((pL >>> 24) >= 200) {
                diff += Math.abs(((pL >> 16) & 0xFF) - ar)
                        + Math.abs(((pL >> 8) & 0xFF) - ag)
                        + Math.abs((pL & 0xFF) - ab);
                count++;
            }
            int pR = b.getPixel(r.right - 1, y);
            if ((pR >>> 24) >= 200) {
                diff += Math.abs(((pR >> 16) & 0xFF) - ar)
                        + Math.abs(((pR >> 8) & 0xFF) - ag)
                        + Math.abs((pR & 0xFF) - ab);
                count++;
            }
        }
        if (count < 8) return false;
        return (diff / (float) (count * 3)) < 18f;
    }

    private static int scaleColor(int color, float factor) {
        int r = Math.min(255, Math.round(Color.red(color) * factor));
        int g = Math.min(255, Math.round(Color.green(color) * factor));
        int bl = Math.min(255, Math.round(Color.blue(color) * factor));
        return Color.rgb(r, g, bl);
    }

    private static int liftColor(int color, float factor) {
        int r = Math.min(255, Math.round(Color.red(color) * factor + 8f));
        int g = Math.min(255, Math.round(Color.green(color) * factor + 8f));
        int bl = Math.min(255, Math.round(Color.blue(color) * factor + 8f));
        return Color.rgb(r, g, bl);
    }

    private static int rowsAverage(Bitmap b, int yStart, int rowCount) {
        long r = 0, g = 0, bl = 0;
        int w = b.getWidth(), h = b.getHeight();
        int count = 0;
        int yEnd = Math.min(h, yStart + rowCount);
        for (int y = Math.max(0, yStart); y < yEnd; y++) {
            for (int x = 0; x < w; x++) {
                int px = b.getPixel(x, y);
                r += Color.red(px);
                g += Color.green(px);
                bl += Color.blue(px);
                count++;
            }
        }
        if (count == 0) return 0xFF2C2C2E;
        return Color.rgb((int) (r / count), (int) (g / count), (int) (bl / count));
    }

    static Bitmap settingsArt(Context ctx, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFFA1A1A6, 0xFF5A5A5F, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        Drawable gear = ctx.getDrawable(R.drawable.ic_gear);
        int s = Math.round(h * 0.6f);
        gear.setTint(0xFF3A3A3C);
        gear.setBounds((w - s) / 2, (h - s) / 2 + 2, (w + s) / 2, (h + s) / 2 + 2);
        gear.draw(c);
        gear.setTint(0xFFF2F2F7);
        gear.setBounds((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2);
        gear.draw(c);
        return b;
    }

    /** Frost for the dock glass: blurred more than the backdrop, less than the scrolled grid. */
    static Bitmap dockBlur(Bitmap src) {
        return dockBlur(src, 3);
    }

    /** Frost for the dock glass, scaled and saturated per the Liquid Glass clarity step. */
    static Bitmap dockBlur(Bitmap src, int clarity) {
        int step = Math.max(1, Math.min(5, clarity));
        int w = new int[] {224, 288, 360, 480, 640}[step - 1];
        int h = new int[] {126, 162, 202, 270, 360}[step - 1];
        int radius = new int[] {4, 3, 3, 2, 2}[step - 1];
        int passes = new int[] {3, 3, 2, 2, 1}[step - 1];
        Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
        if (s == src || !s.isMutable()) s = s.copy(Bitmap.Config.ARGB_8888, true);
        blurInPlace(s, radius, passes);
        Bitmap out = saturateAndLift(s, GlassConfig.saturation(step), GlassConfig.brightness(step));
        if (out != s && out != null) s.recycle();
        return out != null ? out : s;
    }

    /** Saturation boost + gentle brightness lift in one ColorMatrix pass. */
    static Bitmap saturateAndLift(Bitmap b, float saturation, float brightness) {
        if (b == null) return null;
        float bAdd = (brightness - 1f) * 255f;
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(saturation);
        cm.postConcat(new ColorMatrix(new float[] {
                1, 0, 0, 0, bAdd,
                0, 1, 0, 0, bAdd,
                0, 0, 1, 0, bAdd,
                0, 0, 0, 1, 0}));
        Bitmap out = b.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(out);
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(b, 0, 0, p);
        return out;
    }

    /**
     * Optical rim lens refraction around the dock's rounded corners via {@link LiquidGlass}.
     * Baked once off the main thread.
     */
    static Bitmap refractDock(Bitmap backdropScreen, int left, int top, int width, int height,
                              float radiusPx, int clarity) {
        return LiquidGlass.bake(backdropScreen, backdropScreen, left, top, width, height,
                radiusPx, GlassOptics.dock(clarity, GlassConfig.dispersion(), GlassConfig.rimMirror()));
    }

    /**
     * Clear/monochrome Liquid Glass tile: desaturated crystal luminance lift, top reflection
     * ivory sheen, inner bevel shadow band, warm bottom caustic, directional studio Fresnel rim,
     * and a subtle dark outer outline.
     */
    static Bitmap glassTile(Bitmap src, float radius) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth(), h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        cm.postConcat(new ColorMatrix(new float[] {
                1.20f, 0, 0, 0, 16f,
                0, 1.20f, 0, 0, 16f,
                0, 0, 1.20f, 0, 16f,
                0, 0, 0, 1f, 0}));
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(src, 0, 0, p);

        // Crystal resting wash clipped to the squircle tile silhouette
        PorterDuffXfermode atop = new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP);
        p.setColorFilter(null);
        p.setXfermode(atop);
        p.setColor(0x2E222836);
        c.drawPath(Squircle.build(0, 0, w, h, radius), p);

        // Top reflection dim ivory sheen (bilalgursen/liquid-glass topRefl balance)
        Path topSheen = new Path();
        topSheen.moveTo(0, 0);
        topSheen.lineTo(w, 0);
        topSheen.lineTo(w, h * 0.42f);
        topSheen.quadTo(w * 0.5f, h * 0.54f, 0, h * 0.38f);
        topSheen.close();
        p.setShader(new LinearGradient(0, 0, w * 0.28f, h * 0.48f,
                new int[] {0x5CFFFDF2, 0x22FFF8E4, 0x00FFFFFF},
                new float[] {0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(topSheen, p);

        // Warm bottom caustic (0x44FFEBD8)
        Path caustic = new Path();
        caustic.moveTo(0, h);
        caustic.lineTo(w, h);
        caustic.lineTo(w, h * 0.76f);
        caustic.quadTo(w * 0.5f, h * 0.66f, 0, h * 0.80f);
        caustic.close();
        p.setShader(new LinearGradient(0, h * 0.72f, 0, h,
                new int[] {0x00FFEBD8, 0x44FFEBD8, 0x52FFF4E8},
                new float[] {0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(caustic, p);

        // Inner bevel shadow band just inside the rim
        Paint bevel = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        bevel.setStyle(Paint.Style.STROKE);
        float bevelW = Math.max(2f, Ui.dp(2.4f));
        bevel.setStrokeWidth(bevelW);
        bevel.setXfermode(atop);
        float bevelIn = Math.max(1.5f, Ui.dp(1.8f)) + bevelW * 0.5f;
        Path bevelPath = Squircle.build(bevelIn, bevelIn, w - bevelIn, h - bevelIn, Math.max(0f, radius - bevelIn));
        bevel.setShader(new LinearGradient(0, 0, w * 0.7f, h,
                new int[] {0x3804060E, 0x1E04060E, 0x1404060E},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(bevelPath, bevel);

        // Crisp directional studio Fresnel rim (right/left studio lobes + soft bottom)
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        float sw = Math.max(1.25f, Ui.dp(1.25f));
        rim.setStrokeWidth(sw);
        rim.setXfermode(atop);
        float rimIn = Math.max(0.8f, Ui.dp(0.8f)) + sw * 0.5f;
        Path inner = Squircle.build(rimIn, rimIn, w - rimIn, h - rimIn, Math.max(0f, radius - rimIn));
        rim.setShader(new LinearGradient(0, h * 0.15f, w, h * 0.85f,
                new int[] {0x9CFFFFFF, 0x30FFFFFF, 0xECFFFFFF, 0x62FFEEDB},
                new float[] {0f, 0.42f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(inner, rim);

        // Subtle dark outer hairline outline
        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        outline.setStyle(Paint.Style.STROKE);
        float ow = Math.max(1f, Ui.dp(0.8f));
        outline.setStrokeWidth(ow);
        outline.setXfermode(atop);
        outline.setColor(0x36000000);
        float halfOw = ow * 0.5f;
        Path outer = Squircle.build(halfOw, halfOw, w - halfOw, h - halfOw, Math.max(0f, radius - halfOw));
        c.drawPath(outer, outline);
        return out;
    }

    /** Darkens a mutable bitmap in place with a flat overlay. */
    static Bitmap dim(Bitmap b, int overlay) {
        new Canvas(b).drawColor(overlay);
        return b;
    }

    /** Bakes the legibility gradient into the wallpaper instead of drawing it every frame. */
    static Bitmap scrim(Bitmap b) {
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, b.getHeight(),
                new int[] {0x33000000, 0x00000000, 0x1A000000, 0x8C000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, b.getWidth(), b.getHeight(), p);
        return b;
    }

    /** Center-crops and scales to exactly the screen, as ARGB_8888, recycling the source. */
    static Bitmap toScreen(Bitmap src, android.util.DisplayMetrics dm) {
        int w = dm.widthPixels, h = dm.heightPixels;
        float s = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((w - src.getWidth() * s) / 2f, (h - src.getHeight() * s) / 2f);
        c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        src.recycle();
        return out;
    }

    /** Bakes squircle corners and tvOS/macOS glass depth into the bitmap so tiles never need a live clip. */
    static Bitmap round(Bitmap src, float radius) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        c.drawPath(Squircle.build(0, 0, src.getWidth(), src.getHeight(), radius), p);
        src.recycle();
        sculpt(out, radius);
        return out;
    }

    /** Adds subtle curved upper glass sheen, bottom grounding shade, and 1.5px specular/bevel rims. */
    private static void sculpt(Bitmap b, float radius) {
        int w = b.getWidth(), h = b.getHeight();
        Canvas c = new Canvas(b);
        PorterDuffXfermode atop = new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP);

        // Soft upper curved specular glass reflection (~top 42%)
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setXfermode(atop);
        Path sheen = new Path();
        sheen.moveTo(0, 0);
        sheen.lineTo(w, 0);
        sheen.lineTo(w, h * 0.36f);
        sheen.quadTo(w * 0.5f, h * 0.46f, 0, h * 0.36f);
        sheen.close();
        p.setShader(new LinearGradient(0, 0, 0, h * 0.42f,
                new int[] {0x22FFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(sheen, p);

        // Subtle bottom-edge depth shading (~bottom 22%)
        p.setShader(new LinearGradient(0, h * 0.78f, 0, h,
                0x00000000, 0x24000000, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.78f, w, h, p);

        // Crisp 1.5px inner rim highlights & bevels clipped cleanly to the squircle
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.5f);
        rim.setXfermode(atop);
        Path inner = Squircle.build(0.75f, 0.75f, w - 0.75f, h - 0.75f, Math.max(0f, radius - 0.75f));

        rim.setShader(new LinearGradient(0, 0, 0, h * 0.45f,
                new int[] {0x4DFFFFFF, 0x18FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(inner, rim);

        rim.setShader(new LinearGradient(0, h * 0.65f, 0, h,
                new int[] {0x00000000, 0x14000000, 0x33000000},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(inner, rim);
    }

    static int dominantColor(Drawable d) {
        if (d == null) return 0xFF3A3A3C;
        Bitmap b = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, 32, 32);
        d.draw(c);
        int col = dominantColor(b);
        b.recycle();
        return col;
    }

    private static int dominantColor(Bitmap src) {
        if (src == null || src.isRecycled()) return 0xFF3A3A3C;
        Bitmap s = (src.getWidth() == 32 && src.getHeight() == 32)
                ? src : Bitmap.createScaledBitmap(src, 32, 32, true);
        float[] bucketW = new float[12];
        float[] bucketR = new float[12];
        float[] bucketG = new float[12];
        float[] bucketB = new float[12];
        float achW = 0, achR = 0, achG = 0, achB = 0;
        float[] hsv = new float[3];
        int[] px = new int[32 * 32];
        s.getPixels(px, 0, 32, 0, 0, 32, 32);
        if (s != src) s.recycle();

        for (int c : px) {
            if ((c >>> 24) < 128) continue;
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, bl = c & 0xFF;
            Color.colorToHSV(c, hsv);
            if (hsv[1] >= 0.18f && hsv[2] >= 0.18f) {
                int bin = Math.min(11, Math.max(0, (int) (hsv[0] / 30f)));
                float wt = hsv[1] * hsv[1] * (0.4f + 0.6f * hsv[2]);
                bucketW[bin] += wt;
                bucketR[bin] += r * wt;
                bucketG[bin] += g * wt;
                bucketB[bin] += bl * wt;
            } else {
                float wt = 0.25f + 0.75f * hsv[2];
                achW += wt;
                achR += r * wt;
                achG += g * wt;
                achB += bl * wt;
            }
        }
        int best = -1;
        float bestW = 0f;
        for (int i = 0; i < 12; i++) {
            if (bucketW[i] > bestW) {
                bestW = bucketW[i];
                best = i;
            }
        }
        if (best >= 0) {
            return Color.rgb(
                    Math.round(bucketR[best] / bestW),
                    Math.round(bucketG[best] / bestW),
                    Math.round(bucketB[best] / bestW));
        }
        if (achW > 0f) {
            return Color.rgb(
                    Math.round(achR / achW),
                    Math.round(achG / achW),
                    Math.round(achB / achW));
        }
        return 0xFF3A3A3C;
    }

    /** Cheap, heavy blur: shrink to 48x27, then three box-blur passes. */
    static Bitmap blur(Bitmap src) {
        int w = 48, h = 27;
        Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
        if (!s.isMutable() || s == src) s = s.copy(Bitmap.Config.ARGB_8888, true);
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        s.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            box(px, tmp, w, h, 3, true);
            box(tmp, px, w, h, 3, false);
        }
        s.setPixels(px, 0, w, 0, 0, w, h);
        return s;
    }

    /** Soft, out-of-focus backdrop: still recognisable, like a glass pane in front of the photo. */
    static Bitmap glassBlur(Bitmap src) {
        Bitmap s = Bitmap.createScaledBitmap(src, 480, 270, true);
        if (s == src || !s.isMutable()) s = s.copy(Bitmap.Config.ARGB_8888, true);
        blurInPlace(s, 2, 2);
        return s;
    }

    /** Builds the full-screen Now Playing backdrop from {@code crop} without recycling it. */
    static Bitmap coverBackdrop(Bitmap crop, android.util.DisplayMetrics dm) {
        int w = dm.widthPixels, h = dm.heightPixels;
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Bitmap drawSrc = crop;
        if (crop.getWidth() < 500) {
            Bitmap s = Bitmap.createScaledBitmap(crop, 960, 540, true);
            if (s == crop) {
                s = s.copy(Bitmap.Config.ARGB_8888, true);
            } else if (!s.isMutable()) {
                Bitmap copy = s.copy(Bitmap.Config.ARGB_8888, true);
                s.recycle();
                s = copy;
            }
            blurInPlace(s, 1, 1);
            drawSrc = s;
        }
        try {
            float scale = Math.max(w / (float) drawSrc.getWidth(), h / (float) drawSrc.getHeight());
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate((w - drawSrc.getWidth() * scale) * 0.5f,
                    (h - drawSrc.getHeight() * scale) * 0.5f);
            new Canvas(out).drawBitmap(drawSrc, m,
                    new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        } finally {
            if (drawSrc != crop && !drawSrc.isRecycled()) {
                drawSrc.recycle();
            }
        }
        return dim(scrim(out), 0x4D000000);
    }

    /** Box-blurs {@code b} in place and applies Liquid Glass vibrant saturation and luminance lift. */
    static Bitmap vibrantBlur(Bitmap b, int radius, int passes) {
        if (b == null || b.isRecycled()) return b;
        blurInPlace(b, radius, passes);
        int cl = GlassConfig.clarity();
        Bitmap lifted = saturateAndLift(b, GlassConfig.saturation(cl) * 0.85f, GlassConfig.brightness(cl));
        if (lifted != null && lifted != b) {
            if (b.isMutable()) {
                Paint copy = new Paint();
                copy.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
                new Canvas(b).drawBitmap(lifted, 0, 0, copy);
                lifted.recycle();
            } else {
                return lifted;
            }
        }
        return b;
    }

    static void blurInPlace(Bitmap b, int radius, int passes) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < passes; pass++) {
            box(px, tmp, w, h, radius, true);
            box(tmp, px, w, h, radius, false);
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h, lines = horizontal ? h : w;
        int div = r * 2 + 1;
        for (int l = 0; l < lines; l++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[idx(l, clamp(i, len), w, horizontal)];
                sr += (p >> 16) & 0xFF; sg += (p >> 8) & 0xFF; sb += p & 0xFF;
            }
            for (int i = 0; i < len; i++) {
                out[idx(l, i, w, horizontal)] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int add = in[idx(l, clamp(i + r + 1, len), w, horizontal)];
                int sub = in[idx(l, clamp(i - r, len), w, horizontal)];
                sr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                sb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static int clamp(int i, int len) {
        return i < 0 ? 0 : (i >= len ? len - 1 : i);
    }

    private static int idx(int line, int i, int w, boolean horizontal) {
        return horizontal ? line * w + i : i * w + line;
    }

    private Art() {}
}
