package com.talqaphone.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Hardware-accelerated live animated Wi-Fi icon matching PC ui.html (ICO_WIFI / ICO_OFF).
 * Waves rise and fall smoothly when connected or searching, and react to Wi-Fi signal level (1..3).
 */
public class LiveWifiView extends View {
    private boolean connected = false;
    private boolean searching = false;
    private boolean lightMode = false;
    private int signalLevel = 3; // 1..3
    private int activeColor = Color.parseColor("#E50914");
    private int warnColor = Color.parseColor("#F59E0B");
    private int mutedColor = Color.parseColor("#8F90A0");
    private float phase = 0f;
    private ValueAnimator anim;

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    public LiveWifiView(Context ctx) {
        super(ctx);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
    }

    public void setColors(int activeColor, int warnColor, int mutedColor) {
        this.activeColor = activeColor;
        this.warnColor = warnColor;
        this.mutedColor = mutedColor;
        invalidate();
    }

    public void setLightMode(boolean lightMode) {
        if (this.lightMode != lightMode) {
            this.lightMode = lightMode;
            invalidate();
        }
    }

    public void setState(boolean connected, boolean searching, int signalLevel) {
        int clamped = Math.max(1, Math.min(3, signalLevel));
        boolean changed = (this.connected != connected)
                || (this.searching != searching)
                || (this.signalLevel != clamped);
        this.connected = connected;
        this.searching = searching;
        this.signalLevel = clamped;
        updateAnimator();
        if (changed) invalidate();
    }

    private void updateAnimator() {
        boolean shouldAnimate = (connected || searching) && isAttachedToWindow() && getVisibility() == VISIBLE;
        if (shouldAnimate) {
            if (anim == null) {
                anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(2100L);
                anim.setRepeatCount(ValueAnimator.INFINITE);
                anim.setRepeatMode(ValueAnimator.RESTART);
                anim.setInterpolator(new LinearInterpolator());
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator a) {
                        phase = (float) a.getAnimatedValue();
                        invalidate();
                    }
                });
            }
            if (!anim.isStarted()) {
                anim.start();
            }
        } else {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimator();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateAnimator();
    }

    private static int withAlpha(int color, float alphaFrac) {
        int a = Math.max(0, Math.min(255, Math.round(255f * alphaFrac)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private float waveAlpha(float delay) {
        float local = (phase - delay + 1f) % 1f;
        float minA = lightMode ? 0.56f : 0.28f;
        return minA + (1f - minA) * (float) Math.pow(Math.sin(local * Math.PI), 1.4);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        int h = getHeight() - getPaddingTop() - getPaddingBottom();
        if (w <= 0 || h <= 0) return;

        float s = Math.min(w, h) / 24f;
        float ox = getPaddingLeft() + (w - 24f * s) * 0.5f;
        float oy = getPaddingTop() + (h - 24f * s) * 0.5f;

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);
        strokePaint.setStrokeWidth(lightMode ? 2.3f : 2.0f);

        if (!connected && !searching) {
            // Crossed-out offline Wi-Fi matching PC ICO_OFF
            strokePaint.setColor(mutedColor);
            fillPaint.setColor(mutedColor);

            float[] radii = { 5.2f, 9.4f, 13.6f };
            for (float r : radii) {
                arcRect.set(12f - r, 20f - r, 12f + r, 20f + r);
                c.drawArc(arcRect, -135f, 90f, false, strokePaint);
            }
            c.drawCircle(12f, 20f, 1.35f, fillPaint);
            c.drawLine(2.5f, 2.5f, 21.5f, 21.5f, strokePaint);
            c.restore();
            return;
        }

        int base = connected ? activeColor : warnColor;

        float aDot = waveAlpha(0.00f);
        float a1 = waveAlpha(0.11f);
        float a2 = waveAlpha(0.22f);
        float a3 = waveAlpha(0.33f);

        if (connected) {
            if (signalLevel <= 2) a3 = lightMode ? 0.36f : 0.20f;
            if (signalLevel <= 1) {
                a2 = lightMode ? 0.34f : 0.18f;
                a3 = lightMode ? 0.34f : 0.18f;
            }
        }

        // Arc 3 (outer)
        strokePaint.setColor(withAlpha(base, a3));
        arcRect.set(12f - 13.6f, 20f - 13.6f, 12f + 13.6f, 20f + 13.6f);
        c.drawArc(arcRect, -135f, 90f, false, strokePaint);

        // Arc 2 (middle)
        strokePaint.setColor(withAlpha(base, a2));
        arcRect.set(12f - 9.4f, 20f - 9.4f, 12f + 9.4f, 20f + 9.4f);
        c.drawArc(arcRect, -135f, 90f, false, strokePaint);

        // Arc 1 (inner)
        strokePaint.setColor(withAlpha(base, a1));
        arcRect.set(12f - 5.2f, 20f - 5.2f, 12f + 5.2f, 20f + 5.2f);
        c.drawArc(arcRect, -135f, 90f, false, strokePaint);

        // Base dot
        fillPaint.setColor(withAlpha(base, aDot));
        c.drawCircle(12f, 20f, 1.35f, fillPaint);

        c.restore();
    }
}
