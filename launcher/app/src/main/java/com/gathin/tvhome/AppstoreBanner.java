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
 * Full-bleed tile banner for the Fire OS Appstore, which ships only a small phone icon: an "appstore"
 * wordmark with an orange smile arrow on Amazon's dark navy, drawn to fit any tile size.
 */
final class AppstoreBanner extends Drawable {

    private static final int NAVY_TOP = 0xFF2B3A4E, NAVY_BOTTOM = 0xFF131A22, ORANGE = 0xFFFF9900;
    private static final String WORD = "appstore";

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smile = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    AppstoreBanner() {
        text.setColor(0xFFFFFFFF);
        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setTextAlign(Paint.Align.CENTER);
        smile.setColor(ORANGE);
        smile.setStyle(Paint.Style.STROKE);
        smile.setStrokeCap(Paint.Cap.ROUND);
        smile.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    protected void onBoundsChange(@NonNull Rect b) {
        bg.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, NAVY_TOP, NAVY_BOTTOM, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(@NonNull Canvas c) {
        Rect b = getBounds();
        float w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        c.drawRect(b, bg);

        // Wordmark: as large as fits 70% of the width or 34% of the height.
        text.setTextSize(h * 0.34f);
        float tw = text.measureText(WORD);
        if (tw > w * 0.70f) {
            text.setTextSize(text.getTextSize() * w * 0.70f / tw);
            tw = w * 0.70f;
        }
        float cx = b.left + w / 2f;
        float baseline = b.top + h * 0.52f;
        c.drawText(WORD, cx, baseline, text);

        // Smile from under the first letter to under the last, ending in an arrowhead.
        float stroke = text.getTextSize() * 0.13f;
        smile.setStrokeWidth(stroke);
        float x0 = cx - tw * 0.40f, x1 = cx + tw * 0.36f;
        float y0 = baseline + text.getTextSize() * 0.30f;
        path.reset();
        path.moveTo(x0, y0);
        path.quadTo(cx - tw * 0.02f, y0 + text.getTextSize() * 0.48f, x1, y0 + text.getTextSize() * 0.04f);
        float head = text.getTextSize() * 0.22f;
        path.moveTo(x1 - head * 0.95f, y0 - head * 0.20f);
        path.lineTo(x1, y0 + text.getTextSize() * 0.04f);
        path.lineTo(x1 - head * 0.25f, y0 + head * 0.95f);
        c.drawPath(path, smile);
    }

    @Override
    public void setAlpha(int alpha) {
        bg.setAlpha(alpha);
        text.setAlpha(alpha);
        smile.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        bg.setColorFilter(cf);
        text.setColorFilter(cf);
        smile.setColorFilter(cf);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
