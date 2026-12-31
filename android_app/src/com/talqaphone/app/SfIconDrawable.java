package com.talqaphone.app;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;

/**
 * Crisp custom-drawn Apple SF-Symbol style vector Drawable (zero emoji, zero bitmap blur).
 * Drawn on a 24x24 viewBox with rounded stroke caps & joins at any screen density.
 */
public class SfIconDrawable extends Drawable {
    private final String name;
    private final int sizePx;
    private final Paint p;
    private final Paint fillP;
    private final Path path = new Path();
    private final RectF rect = new RectF();

    public SfIconDrawable(String name, int sizePx, int color, float strokeDp, float density) {
        this.name = name != null ? name : "";
        this.sizePx = sizePx;
        this.p = new Paint(Paint.ANTI_ALIAS_FLAG);
        this.p.setStyle(Paint.Style.STROKE);
        this.p.setStrokeCap(Paint.Cap.ROUND);
        this.p.setStrokeJoin(Paint.Join.ROUND);
        this.p.setColor(color);
        this.p.setStrokeWidth(Math.max(1.2f, strokeDp * density));

        this.fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        this.fillP.setStyle(Paint.Style.FILL);
        this.fillP.setColor(color);
    }

    public void setTintColor(int color) {
        p.setColor(color);
        fillP.setColor(color);
        invalidateSelf();
    }

    @Override public int getIntrinsicWidth() { return sizePx; }
    @Override public int getIntrinsicHeight() { return sizePx; }

    @Override
    public boolean isAutoMirrored() {
        return "back".equals(name) || "chevron_right".equals(name) || "chevron_left".equals(name)
                || "enter".equals(name) || "backspace".equals(name)
                || "arrow_up_right".equals(name);
    }

    private RectF rf(float l, float t, float r, float b) {
        rect.set(l, t, r, b);
        return rect;
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float w = b.width() > 0 ? b.width() : sizePx;
        float h = b.height() > 0 ? b.height() : sizePx;
        float s = Math.min(w, h) / 24f;
        float ox = b.left + (w - 24f * s) * 0.5f;
        float oy = b.top + (h - 24f * s) * 0.5f;

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);
        if (isAutoMirrored() && Build.VERSION.SDK_INT >= 23 && getLayoutDirection() == android.view.View.LAYOUT_DIRECTION_RTL) {
            c.scale(-1f, 1f, 12f, 12f);
        }
        float savedSw = p.getStrokeWidth();
        p.setStrokeWidth(savedSw / s);

        path.reset();
        if ("back".equals(name)) {
            path.moveTo(15f, 5.5f); path.lineTo(8.5f, 12f); path.lineTo(15f, 18.5f);
            c.drawPath(path, p);
        } else if ("bolt".equals(name)) {
            path.moveTo(13.2f, 2.5f); path.lineTo(5.5f, 13.2f); path.lineTo(11.6f, 13.2f);
            path.lineTo(10.8f, 21.5f); path.lineTo(18.5f, 10.8f); path.lineTo(12.4f, 10.8f); path.close();
            c.drawPath(path, p);
        } else if ("rotate".equals(name)) {
            c.drawArc(new RectF(4.2f, 4.2f, 19.8f, 19.8f), -50f, 290f, false, p);
            path.moveTo(18.5f, 4.2f); path.lineTo(19.5f, 8.6f); path.lineTo(15.1f, 8.1f);
            c.drawPath(path, p);
        } else if ("rotate_screen".equals(name)) {
            c.save();
            c.rotate(-45f, 12f, 12f);
            c.drawRoundRect(new RectF(8.4f, 5.2f, 15.6f, 18.8f), 1.8f, 1.8f, p);
            c.drawLine(11f, 16.8f, 13f, 16.8f, p);
            c.restore();
            c.drawArc(new RectF(2.6f, 2.6f, 21.4f, 21.4f), -72f, 48f, false, p);
            path.moveTo(19.6f, 4.9f); path.lineTo(20.4f, 8.2f); path.lineTo(17.1f, 7.6f);
            c.drawPath(path, p);
            path.reset();
            c.drawArc(new RectF(2.6f, 2.6f, 21.4f, 21.4f), 108f, 48f, false, p);
            path.moveTo(4.4f, 19.1f); path.lineTo(3.6f, 15.8f); path.lineTo(6.9f, 16.4f);
            c.drawPath(path, p);
        } else if ("display".equals(name)) {
            c.drawRoundRect(new RectF(2.8f, 4f, 21.2f, 16.2f), 2.4f, 2.4f, p);
            c.drawLine(8.5f, 20f, 15.5f, 20f, p);
            c.drawLine(12f, 16.2f, 12f, 20f, p);
        } else if ("trackpad".equals(name)) {
            c.drawRoundRect(new RectF(3f, 4.2f, 21f, 19.8f), 3f, 3f, p);
            c.drawLine(3.5f, 15.2f, 20.5f, 15.2f, p);
            c.drawLine(12f, 15.2f, 12f, 19.6f, p);
        } else if ("sliders".equals(name)) {
            c.drawLine(4f, 7f, 20f, 7f, p);
            c.drawLine(4f, 12f, 20f, 12f, p);
            c.drawLine(4f, 17f, 20f, 17f, p);
            c.drawCircle(9f, 7f, 2.1f, fillP);
            c.drawCircle(15.5f, 12f, 2.1f, fillP);
            c.drawCircle(10.5f, 17f, 2.1f, fillP);
        } else if ("keyboard".equals(name)) {
            c.drawRoundRect(new RectF(2.5f, 5.5f, 21.5f, 18.5f), 2.6f, 2.6f, p);
            c.drawLine(6.5f, 9.5f, 7.2f, 9.5f, p); c.drawLine(10.2f, 9.5f, 10.9f, 9.5f, p);
            c.drawLine(13.8f, 9.5f, 14.5f, 9.5f, p); c.drawLine(17.2f, 9.5f, 17.8f, 9.5f, p);
            c.drawLine(6.5f, 12.6f, 7.2f, 12.6f, p); c.drawLine(10.2f, 12.6f, 10.9f, 12.6f, p);
            c.drawLine(13.8f, 12.6f, 14.5f, 12.6f, p); c.drawLine(17.2f, 12.6f, 17.8f, 12.6f, p);
            c.drawLine(8f, 15.6f, 16f, 15.6f, p);
        } else if ("mouse_r".equals(name)) {
            c.drawRoundRect(new RectF(6.2f, 3f, 17.8f, 21f), 5.8f, 5.8f, p);
            c.drawLine(12f, 3.2f, 12f, 10.5f, p);
            c.drawLine(6.5f, 10.5f, 17.5f, 10.5f, p);
            c.drawCircle(14.8f, 7.2f, 1.3f, fillP);
        } else if ("up".equals(name)) {
            path.moveTo(6.5f, 14.8f); path.lineTo(12f, 9.2f); path.lineTo(17.5f, 14.8f);
            c.drawPath(path, p);
        } else if ("down".equals(name)) {
            path.moveTo(6.5f, 9.2f); path.lineTo(12f, 14.8f); path.lineTo(17.5f, 9.2f);
            c.drawPath(path, p);
        } else if ("eye_off".equals(name)) {
            c.drawArc(new RectF(2.8f, 6.2f, 21.2f, 17.8f), 195f, 150f, false, p);
            c.drawArc(new RectF(2.8f, 6.2f, 21.2f, 17.8f), 15f, 150f, false, p);
            c.drawCircle(12f, 12f, 2.6f, p);
            c.drawLine(4f, 4f, 20f, 20f, p);
        } else if ("eye".equals(name)) {
            c.drawArc(new RectF(2.8f, 6.2f, 21.2f, 17.8f), 195f, 150f, false, p);
            c.drawArc(new RectF(2.8f, 6.2f, 21.2f, 17.8f), 15f, 150f, false, p);
            c.drawCircle(12f, 12f, 2.8f, fillP);
        } else if ("menu".equals(name)) {
            c.drawLine(4.5f, 7.5f, 19.5f, 7.5f, p);
            c.drawLine(4.5f, 12f, 19.5f, 12f, p);
            c.drawLine(4.5f, 16.5f, 19.5f, 16.5f, p);
        } else if ("dots".equals(name)) {
            c.drawCircle(6.5f, 12f, 1.6f, fillP);
            c.drawCircle(12f, 12f, 1.6f, fillP);
            c.drawCircle(17.5f, 12f, 1.6f, fillP);
        } else if ("zoom_reset".equals(name)) {
            c.drawCircle(11f, 11f, 6.2f, p);
            c.drawLine(15.6f, 15.6f, 20.2f, 20.2f, p);
            c.drawLine(8.5f, 11f, 13.5f, 11f, p);
        } else if ("vol_down".equals(name)) {
            path.moveTo(4f, 9.5f); path.lineTo(8.2f, 9.5f); path.lineTo(13f, 5.2f);
            path.lineTo(13f, 18.8f); path.lineTo(8.2f, 14.5f); path.lineTo(4f, 14.5f); path.close();
            c.drawPath(path, p);
            c.drawArc(new RectF(13.5f, 8.2f, 18.8f, 15.8f), -50f, 100f, false, p);
        } else if ("vol_mute".equals(name)) {
            path.moveTo(4f, 9.5f); path.lineTo(8.2f, 9.5f); path.lineTo(13f, 5.2f);
            path.lineTo(13f, 18.8f); path.lineTo(8.2f, 14.5f); path.lineTo(4f, 14.5f); path.close();
            c.drawPath(path, p);
            c.drawLine(16.2f, 9.2f, 20.8f, 14.8f, p);
            c.drawLine(20.8f, 9.2f, 16.2f, 14.8f, p);
        } else if ("vol_up".equals(name)) {
            path.moveTo(3.5f, 9.5f); path.lineTo(7.6f, 9.5f); path.lineTo(12.2f, 5.2f);
            path.lineTo(12.2f, 18.8f); path.lineTo(7.6f, 14.5f); path.lineTo(3.5f, 14.5f); path.close();
            c.drawPath(path, p);
            c.drawArc(new RectF(12.5f, 8.2f, 17.5f, 15.8f), -50f, 100f, false, p);
            c.drawArc(new RectF(13.5f, 5.4f, 21.2f, 18.6f), -55f, 110f, false, p);
        } else if ("prev".equals(name)) {
            c.drawLine(6.2f, 6.2f, 6.2f, 17.8f, p);
            path.moveTo(17.8f, 6.4f); path.lineTo(9.4f, 12f); path.lineTo(17.8f, 17.6f); path.close();
            c.drawPath(path, fillP);
        } else if ("next".equals(name)) {
            c.drawLine(17.8f, 6.2f, 17.8f, 17.8f, p);
            path.moveTo(6.2f, 6.4f); path.lineTo(14.6f, 12f); path.lineTo(6.2f, 17.6f); path.close();
            c.drawPath(path, fillP);
        } else if ("play_pause".equals(name)) {
            path.moveTo(5.2f, 6.4f); path.lineTo(12.4f, 12f); path.lineTo(5.2f, 17.6f); path.close();
            c.drawPath(path, fillP);
            c.drawLine(15.2f, 6.8f, 15.2f, 17.2f, p);
            c.drawLine(18.8f, 6.8f, 18.8f, 17.2f, p);
        } else if ("moon".equals(name)) {
            path.moveTo(19.2f, 14.2f);
            path.arcTo(rf(4.2f, 4.2f, 19.8f, 19.8f), 20f, 250f, false);
            path.arcTo(rf(9.2f, 3.2f, 20.8f, 14.8f), 195f, -125f, false);
            path.close();
            c.drawPath(path, p);
        } else if ("sun".equals(name)) {
            c.drawCircle(12f, 12f, 4.2f, p);
            for (int i = 0; i < 8; i++) {
                double ang = Math.toRadians(i * 45.0);
                float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
                c.drawLine(12f + 6.6f * cos, 12f + 6.6f * sin, 12f + 9f * cos, 12f + 9f * sin, p);
            }
        } else if ("qr".equals(name)) {
            c.drawRoundRect(rf(4f, 4f, 10f, 10f), 1.2f, 1.2f, p);
            c.drawRoundRect(rf(14f, 4f, 20f, 10f), 1.2f, 1.2f, p);
            c.drawRoundRect(rf(4f, 14f, 10f, 20f), 1.2f, 1.2f, p);
            c.drawRect(rf(6.2f, 6.2f, 7.8f, 7.8f), fillP);
            c.drawRect(rf(16.2f, 6.2f, 17.8f, 7.8f), fillP);
            c.drawRect(rf(6.2f, 16.2f, 7.8f, 17.8f), fillP);
            c.drawLine(14f, 14f, 16.5f, 14f, p);
            c.drawLine(19.5f, 14f, 19.5f, 16.5f, p);
            c.drawLine(14f, 17f, 14f, 19.8f, p);
            c.drawLine(17f, 19.5f, 20f, 19.5f, p);
        } else if ("flash_on".equals(name)) {
            path.moveTo(13.2f, 2.5f); path.lineTo(5.5f, 13.2f); path.lineTo(11.6f, 13.2f);
            path.lineTo(10.8f, 21.5f); path.lineTo(18.5f, 10.8f); path.lineTo(12.4f, 10.8f); path.close();
            c.drawPath(path, fillP);
        } else if ("flash_off".equals(name)) {
            path.moveTo(13.2f, 2.5f); path.lineTo(9.2f, 8.0f);
            path.moveTo(7.2f, 10.8f); path.lineTo(5.5f, 13.2f); path.lineTo(11.6f, 13.2f);
            path.lineTo(10.8f, 21.5f); path.lineTo(15.2f, 15.4f);
            c.drawPath(path, p);
            c.drawLine(4.5f, 4.5f, 19.5f, 19.5f, p);
        } else if ("lock".equals(name)) {
            c.drawRoundRect(new RectF(5.5f, 10.5f, 18.5f, 20f), 2.5f, 2.5f, p);
            c.drawArc(new RectF(8.2f, 4.5f, 15.8f, 12.5f), 180f, 180f, false, p);
            c.drawLine(8.2f, 8.5f, 8.2f, 10.5f, p);
            c.drawLine(15.8f, 8.5f, 15.8f, 10.5f, p);
        } else if ("power".equals(name)) {
            c.drawLine(12f, 3.5f, 12f, 11.5f, p);
            c.drawArc(new RectF(4.6f, 5.2f, 19.4f, 20f), -50f, 280f, false, p);
        } else if ("backspace".equals(name)) {
            path.moveTo(8.5f, 6.5f); path.lineTo(20f, 6.5f); path.lineTo(20f, 17.5f);
            path.lineTo(8.5f, 17.5f); path.lineTo(3.5f, 12f); path.close();
            c.drawPath(path, p);
            c.drawLine(12f, 9.8f, 16.4f, 14.2f, p);
            c.drawLine(16.4f, 9.8f, 12f, 14.2f, p);
        } else if ("enter".equals(name)) {
            path.moveTo(18.5f, 6.5f); path.lineTo(18.5f, 13.5f); path.lineTo(6.5f, 13.5f);
            c.drawPath(path, p);
            path.reset();
            path.moveTo(10.2f, 9.8f); path.lineTo(6.2f, 13.5f); path.lineTo(10.2f, 17.2f);
            c.drawPath(path, p);
        } else if ("globe".equals(name)) {
            c.drawCircle(12f, 12f, 8.2f, p);
            c.drawLine(3.8f, 12f, 20.2f, 12f, p);
            c.drawOval(new RectF(8.2f, 3.8f, 15.8f, 20.2f), p);
        } else if ("play_rect".equals(name)) {
            c.drawRoundRect(new RectF(3f, 5.5f, 21f, 18.5f), 4f, 4f, p);
            path.moveTo(10f, 9.2f); path.lineTo(15.6f, 12f); path.lineTo(10f, 14.8f); path.close();
            c.drawPath(path, fillP);
        } else if ("chat".equals(name)) {
            c.drawRoundRect(new RectF(3.5f, 4.5f, 20.5f, 16.8f), 4f, 4f, p);
            path.moveTo(8f, 16.8f); path.lineTo(6f, 20.5f); path.lineTo(11.5f, 16.8f);
            c.drawPath(path, p);
        } else if ("folder".equals(name)) {
            path.moveTo(3.5f, 7f); path.lineTo(9.5f, 7f); path.lineTo(11.5f, 9.2f);
            path.lineTo(20.5f, 9.2f); path.lineTo(20.5f, 18.5f); path.lineTo(3.5f, 18.5f); path.close();
            c.drawPath(path, p);
        } else if ("cpu".equals(name)) {
            c.drawRoundRect(new RectF(6.5f, 6.5f, 17.5f, 17.5f), 2.2f, 2.2f, p);
            c.drawRect(new RectF(10f, 10f, 14f, 14f), fillP);
            c.drawLine(9.5f, 3.5f, 9.5f, 6.5f, p); c.drawLine(14.5f, 3.5f, 14.5f, 6.5f, p);
            c.drawLine(9.5f, 17.5f, 9.5f, 20.5f, p); c.drawLine(14.5f, 17.5f, 14.5f, 20.5f, p);
            c.drawLine(3.5f, 9.5f, 6.5f, 9.5f, p); c.drawLine(3.5f, 14.5f, 6.5f, 14.5f, p);
            c.drawLine(17.5f, 9.5f, 20.5f, 9.5f, p); c.drawLine(17.5f, 14.5f, 20.5f, 14.5f, p);
        } else if ("calc".equals(name)) {
            c.drawRoundRect(new RectF(5f, 3.2f, 19f, 20.8f), 2.8f, 2.8f, p);
            c.drawRect(new RectF(8f, 6.2f, 16f, 9.2f), p);
            c.drawCircle(9f, 13f, 1f, fillP); c.drawCircle(12f, 13f, 1f, fillP); c.drawCircle(15f, 13f, 1f, fillP);
            c.drawCircle(9f, 16.8f, 1f, fillP); c.drawCircle(12f, 16.8f, 1f, fillP); c.drawCircle(15f, 16.8f, 1f, fillP);
        } else if ("arrow_up_right".equals(name)) {
            c.drawLine(7f, 17f, 17f, 7f, p);
            path.moveTo(9.5f, 7f); path.lineTo(17f, 7f); path.lineTo(17f, 14.5f);
            c.drawPath(path, p);
        } else if ("arrow_up".equals(name)) {
            c.drawLine(12f, 18.5f, 12f, 5.5f, p);
            path.moveTo(6.8f, 10.7f); path.lineTo(12f, 5.5f); path.lineTo(17.2f, 10.7f);
            c.drawPath(path, p);
        } else if ("command".equals(name)) {
            // Genuine Apple SF-Symbol Command (⌘) glyph
            c.drawRect(new RectF(9f, 9f, 15f, 15f), p);
            c.drawCircle(6.8f, 6.8f, 2.2f, p);
            c.drawCircle(17.2f, 6.8f, 2.2f, p);
            c.drawCircle(6.8f, 17.2f, 2.2f, p);
            c.drawCircle(17.2f, 17.2f, 2.2f, p);
        } else if ("close".equals(name)) {
            c.drawLine(7f, 7f, 17f, 17f, p);
            c.drawLine(17f, 7f, 7f, 17f, p);
        } else if ("phone".equals(name)) {
            c.drawRoundRect(new RectF(6.5f, 2.8f, 17.5f, 21.2f), 2.8f, 2.8f, p);
            c.drawLine(10.2f, 5.4f, 13.8f, 5.4f, p);
            c.drawLine(10.5f, 18.6f, 13.5f, 18.6f, p);
        } else if ("download".equals(name)) {
            c.drawLine(12f, 4f, 12f, 15.2f, p);
            path.moveTo(8f, 11.6f); path.lineTo(12f, 15.6f); path.lineTo(16f, 11.6f);
            c.drawPath(path, p);
            path.reset();
            path.moveTo(4.5f, 16.5f); path.lineTo(4.5f, 19.2f); path.lineTo(19.5f, 19.2f); path.lineTo(19.5f, 16.5f);
            c.drawPath(path, p);
        } else if ("upload".equals(name)) {
            c.drawLine(12f, 15.2f, 12f, 4f, p);
            path.moveTo(8f, 7.8f); path.lineTo(12f, 3.8f); path.lineTo(16f, 7.8f);
            c.drawPath(path, p);
            path.reset();
            path.moveTo(4.5f, 16.5f); path.lineTo(4.5f, 19.2f); path.lineTo(19.5f, 19.2f); path.lineTo(19.5f, 16.5f);
            c.drawPath(path, p);
        } else if ("doc".equals(name) || "file".equals(name)) {
            path.moveTo(6f, 3.2f); path.lineTo(14.2f, 3.2f); path.lineTo(18.5f, 7.5f);
            path.lineTo(18.5f, 20.8f); path.lineTo(6f, 20.8f); path.close();
            c.drawPath(path, p);
            path.reset();
            path.moveTo(14f, 3.2f); path.lineTo(14f, 7.8f); path.lineTo(18.5f, 7.8f);
            c.drawPath(path, p);
            if ("doc".equals(name)) {
                c.drawLine(9f, 12.2f, 15.5f, 12.2f, p);
                c.drawLine(9f, 15.8f, 13.8f, 15.8f, p);
            }
        } else if ("image".equals(name)) {
            c.drawRoundRect(new RectF(3.2f, 4.2f, 20.8f, 19.8f), 3f, 3f, p);
            c.drawCircle(8.6f, 9.2f, 1.5f, fillP);
            path.moveTo(4.2f, 17.8f); path.lineTo(9.5f, 12.5f); path.lineTo(13.2f, 16f);
            path.lineTo(16.2f, 13.2f); path.lineTo(20f, 17.5f);
            c.drawPath(path, p);
        } else if ("video".equals(name)) {
            c.drawRoundRect(new RectF(3f, 5.5f, 16.2f, 18.5f), 2.6f, 2.6f, p);
            path.moveTo(16.5f, 10f); path.lineTo(21f, 7.2f); path.lineTo(21f, 16.8f); path.lineTo(16.5f, 14f); path.close();
            c.drawPath(path, p);
        } else if ("music".equals(name)) {
            path.moveTo(9.5f, 17f); path.lineTo(9.5f, 6.2f); path.lineTo(18.8f, 4.5f); path.lineTo(18.8f, 15f);
            c.drawPath(path, p);
            c.drawCircle(7.3f, 17.2f, 2.3f, p);
            c.drawCircle(16.6f, 15.4f, 2.3f, p);
        } else if ("cleaner".equals(name)) {
            c.drawLine(12f, 3.2f, 12f, 10.5f, p);
            path.moveTo(6.5f, 10.5f); path.lineTo(17.5f, 10.5f); path.lineTo(19.5f, 20.2f); path.lineTo(4.5f, 20.2f); path.close();
            c.drawPath(path, p);
            c.drawLine(9.5f, 15f, 9.2f, 20f, p);
            c.drawLine(14.5f, 15f, 14.8f, 20f, p);
        } else if ("apps".equals(name)) {
            c.drawRoundRect(new RectF(4f, 4f, 10.5f, 10.5f), 2f, 2f, p);
            c.drawRoundRect(new RectF(13.5f, 4f, 20f, 10.5f), 2f, 2f, p);
            c.drawRoundRect(new RectF(4f, 13.5f, 10.5f, 20f), 2f, 2f, p);
            c.drawRoundRect(new RectF(13.5f, 13.5f, 20f, 20f), 2f, 2f, p);
        } else if ("scan".equals(name)) {
            path.moveTo(4f, 8.5f); path.lineTo(4f, 4.5f); path.lineTo(8.5f, 4.5f);
            path.moveTo(15.5f, 4.5f); path.lineTo(20f, 4.5f); path.lineTo(20f, 8.5f);
            path.moveTo(4f, 15.5f); path.lineTo(4f, 19.5f); path.lineTo(8.5f, 19.5f);
            path.moveTo(15.5f, 19.5f); path.lineTo(20f, 19.5f); path.lineTo(20f, 15.5f);
            c.drawPath(path, p);
            c.drawLine(6.2f, 12f, 17.8f, 12f, p);
        } else if ("drive".equals(name)) {
            c.drawRoundRect(new RectF(3.2f, 6f, 20.8f, 18f), 3f, 3f, p);
            c.drawLine(3.8f, 13.8f, 20.2f, 13.8f, p);
            c.drawCircle(16.8f, 15.9f, 1f, fillP);
            c.drawCircle(13.6f, 15.9f, 1f, fillP);
        } else if ("search".equals(name)) {
            c.drawCircle(10.8f, 10.8f, 6.2f, p);
            c.drawLine(15.4f, 15.4f, 20f, 20f, p);
        } else if ("grid".equals(name)) {
            c.drawRoundRect(new RectF(4f, 4f, 10.2f, 10.2f), 1.6f, 1.6f, p);
            c.drawRoundRect(new RectF(13.8f, 4f, 20f, 10.2f), 1.6f, 1.6f, p);
            c.drawRoundRect(new RectF(4f, 13.8f, 10.2f, 20f), 1.6f, 1.6f, p);
            c.drawRoundRect(new RectF(13.8f, 13.8f, 20f, 20f), 1.6f, 1.6f, p);
        } else if ("grid_compact".equals(name)) {
            float[] pts = { 3.5f, 9.8f, 16.1f };
            for (float y : pts) {
                for (float x : pts) {
                    c.drawRoundRect(new RectF(x, y, x + 4.3f, y + 4.3f), 1f, 1f, p);
                }
            }
        } else if ("grid_large".equals(name)) {
            c.drawRoundRect(new RectF(3.5f, 3.5f, 20.5f, 13.5f), 2f, 2f, p);
            c.drawRoundRect(new RectF(3.5f, 16.2f, 10.8f, 20.5f), 1.2f, 1.2f, p);
            c.drawRoundRect(new RectF(13.2f, 16.2f, 20.5f, 20.5f), 1.2f, 1.2f, p);
        } else if ("list".equals(name)) {
            c.drawLine(8.5f, 7f, 20f, 7f, p);
            c.drawLine(8.5f, 12f, 20f, 12f, p);
            c.drawLine(8.5f, 17f, 20f, 17f, p);
            c.drawCircle(5f, 7f, 1.1f, fillP);
            c.drawCircle(5f, 12f, 1.1f, fillP);
            c.drawCircle(5f, 17f, 1.1f, fillP);
        } else if ("sort".equals(name)) {
            c.drawLine(4.5f, 7f, 19.5f, 7f, p);
            c.drawLine(7f, 12f, 17f, 12f, p);
            c.drawLine(10f, 17f, 14f, 17f, p);
        } else if ("trash".equals(name)) {
            c.drawLine(4.5f, 6.5f, 19.5f, 6.5f, p);
            path.moveTo(9f, 6.5f); path.lineTo(9.8f, 4f); path.lineTo(14.2f, 4f); path.lineTo(15f, 6.5f);
            c.drawPath(path, p);
            path.reset();
            path.moveTo(6.5f, 6.5f); path.lineTo(7.6f, 19.8f); path.lineTo(16.4f, 19.8f); path.lineTo(17.5f, 6.5f);
            c.drawPath(path, p);
            c.drawLine(10.2f, 10.2f, 10.5f, 16.5f, p);
            c.drawLine(13.8f, 10.2f, 13.5f, 16.5f, p);
        } else if ("share".equals(name)) {
            c.drawCircle(17.5f, 5.5f, 2.2f, p);
            c.drawCircle(6.5f, 12f, 2.2f, p);
            c.drawCircle(17.5f, 18.5f, 2.2f, p);
            c.drawLine(8.5f, 10.8f, 15.5f, 6.8f, p);
            c.drawLine(8.5f, 13.2f, 15.5f, 17.2f, p);
        } else if ("plus".equals(name)) {
            c.drawLine(12f, 5f, 12f, 19f, p);
            c.drawLine(5f, 12f, 19f, 12f, p);
        } else if ("settings".equals(name)) {
            c.drawCircle(12f, 12f, 3f, p);
            c.drawCircle(12f, 12f, 6.4f, p);
            for (int i = 0; i < 8; i++) {
                double ang = Math.toRadians(i * 45.0);
                float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
                c.drawLine(12f + 6.8f * cos, 12f + 6.8f * sin, 12f + 9.2f * cos, 12f + 9.2f * sin, p);
            }
        } else if ("refresh".equals(name)) {
            c.drawArc(new RectF(4.5f, 4.5f, 19.5f, 19.5f), -35f, 285f, false, p);
            path.moveTo(18.2f, 4.5f); path.lineTo(19.5f, 8.8f); path.lineTo(15.2f, 8.5f);
            c.drawPath(path, p);
        } else if ("chevron_right".equals(name)) {
            path.moveTo(9.2f, 6f); path.lineTo(15.2f, 12f); path.lineTo(9.2f, 18f);
            c.drawPath(path, p);
        } else if ("chevron_left".equals(name)) {
            path.moveTo(14.8f, 6f); path.lineTo(8.8f, 12f); path.lineTo(14.8f, 18f);
            c.drawPath(path, p);
        } else if ("zoom_in".equals(name)) {
            c.drawCircle(11f, 11f, 6.2f, p);
            c.drawLine(15.6f, 15.6f, 20.2f, 20.2f, p);
            c.drawLine(8.5f, 11f, 13.5f, 11f, p);
            c.drawLine(11f, 8.5f, 11f, 13.5f, p);
        } else if ("zoom_out".equals(name)) {
            c.drawCircle(11f, 11f, 6.2f, p);
            c.drawLine(15.6f, 15.6f, 20.2f, 20.2f, p);
            c.drawLine(8.5f, 11f, 13.5f, 11f, p);
        } else if ("edit".equals(name)) {
            path.moveTo(16.5f, 3.5f); path.lineTo(20.5f, 7.5f);
            path.lineTo(8f, 20f); path.lineTo(4f, 20f); path.lineTo(4f, 16f); path.close();
            c.drawPath(path, p);
        } else if ("check".equals(name)) {
            path.moveTo(5.5f, 12.5f); path.lineTo(10f, 17f); path.lineTo(18.8f, 7.5f);
            c.drawPath(path, p);
        } else if ("chevron_down".equals(name)) {
            path.moveTo(6.5f, 9.5f); path.lineTo(12f, 15f); path.lineTo(17.5f, 9.5f);
            c.drawPath(path, p);
        } else if ("copy".equals(name)) {
            c.drawRoundRect(new RectF(8.5f, 8.5f, 19.5f, 19.5f), 2.2f, 2.2f, p);
            path.moveTo(5.5f, 15.5f); path.lineTo(4.5f, 15.5f); path.lineTo(4.5f, 4.5f);
            path.lineTo(15.5f, 4.5f); path.lineTo(15.5f, 5.5f);
            c.drawPath(path, p);
        } else if ("cut".equals(name)) {
            c.drawCircle(6.5f, 6.5f, 2.6f, p);
            c.drawCircle(6.5f, 17.5f, 2.6f, p);
            c.drawLine(8.5f, 8.5f, 19.5f, 19.5f, p);
            c.drawLine(8.5f, 15.5f, 19.5f, 4.5f, p);
        } else if ("paste".equals(name)) {
            c.drawRoundRect(new RectF(5.5f, 5.5f, 18.5f, 20.5f), 2.2f, 2.2f, p);
            c.drawRoundRect(new RectF(9f, 3.5f, 15f, 6.5f), 1.2f, 1.2f, p);
            c.drawLine(8.5f, 11f, 15.5f, 11f, p);
            c.drawLine(8.5f, 15f, 13.5f, 15f, p);
        } else if ("select_all".equals(name)) {
            c.drawRoundRect(new RectF(4.5f, 4.5f, 19.5f, 19.5f), 3.2f, 3.2f, p);
            path.moveTo(8.5f, 12.2f); path.lineTo(11f, 14.8f); path.lineTo(15.8f, 9.4f);
            c.drawPath(path, p);
        } else if ("stop".equals(name)) {
            c.drawRoundRect(new RectF(6.2f, 6.2f, 17.8f, 17.8f), 2.4f, 2.4f, fillP);
        }

        p.setStrokeWidth(savedSw);
        c.restore();
    }

    @Override public void setAlpha(int alpha) { p.setAlpha(alpha); fillP.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); fillP.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
