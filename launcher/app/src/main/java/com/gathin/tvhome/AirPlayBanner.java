package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;

/**
 * Full-bleed tile banner for Fire OS AirPlay, whose own banner is tiny text on black: the AirPlay glyph
 * (screen with a triangle) and the "AirPlay" wordmark on a dark graphite gradient, drawn to fit any tile size.
 */
final class AirPlayBanner extends Drawable {

    private static final int TOP = 0xFF3A3A3F, BOTTOM = 0xFF111114;
    private static final String WORD = "AirPlay";

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    AirPlayBanner() {
        text.setColor(0xFFFFFFFF);
        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        outline.setColor(0xFFFFFFFF);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeCap(Paint.Cap.ROUND);
        outline.setStrokeJoin(Paint.Join.ROUND);
        fill.setColor(0xFFFFFFFF);
    }

    @Override
    protected void onBoundsChange(@NonNull Rect b) {
        bg.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, TOP, BOTTOM, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(@NonNull Canvas c) {
        Rect b = getBounds();
        float w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        c.drawRect(b, bg);

        // Glyph and wordmark side by side, together at most 76% of the width.
        float icon = h * 0.36f;              // glyph height
        float iconW = icon * 1.25f, gap = icon * 0.30f;
        text.setTextSize(h * 0.28f);
        float tw = text.measureText(WORD);
        float total = iconW + gap + tw;
        if (total > w * 0.76f) {
            float k = w * 0.76f / total;
            icon *= k;
            iconW *= k;
            gap *= k;
            text.setTextSize(text.getTextSize() * k);
            tw *= k;
            total = w * 0.76f;
        }
        float left = b.left + (w - total) / 2f;
        float cy = b.top + h / 2f;

        // Screen: rounded outline whose bottom edge is open where the triangle sits.
        float stroke = icon * 0.10f;
        outline.setStrokeWidth(stroke);
        float top = cy - icon / 2f, bottom = top + icon * 0.80f;
        float r = icon * 0.12f, mid = left + iconW / 2f, notch = icon * 0.30f;
        path.reset();
        path.moveTo(mid - notch, bottom);
        path.lineTo(left + r, bottom);
        path.quadTo(left, bottom, left, bottom - r);
        path.lineTo(left, top + r);
        path.quadTo(left, top, left + r, top);
        path.lineTo(left + iconW - r, top);
        path.quadTo(left + iconW, top, left + iconW, top + r);
        path.lineTo(left + iconW, bottom - r);
        path.quadTo(left + iconW, bottom, left + iconW - r, bottom);
        path.lineTo(mid + notch, bottom);
        c.drawPath(path, outline);

        // Triangle pointing up into the screen.
        float base = cy + icon / 2f + stroke * 0.5f, half = icon * 0.34f;
        path.reset();
        path.moveTo(mid, base - icon * 0.48f);
        path.lineTo(mid + half, base);
        path.lineTo(mid - half, base);
        path.close();
        c.drawPath(path, fill);

        // Wordmark, vertically centred on the glyph.
        Paint.FontMetrics fm = text.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(WORD, left + iconW + gap, baseline, text);
    }

    @Override
    public void setAlpha(int alpha) {
        bg.setAlpha(alpha);
        text.setAlpha(alpha);
        outline.setAlpha(alpha);
        fill.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        bg.setColorFilter(cf);
        text.setColorFilter(cf);
        outline.setColorFilter(cf);
        fill.setColorFilter(cf);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
