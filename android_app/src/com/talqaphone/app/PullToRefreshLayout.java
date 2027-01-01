package com.talqaphone.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Premium iOS-style Pull-to-Refresh wrapper featuring the rotating TalqaPhone app icon,
 * dual counter-rotating orbital energy arcs, elastic content rubber-banding, and haptic snap.
 */
public class PullToRefreshLayout extends FrameLayout {
    private View scrollTarget;
    private View contentView;
    private Runnable onRefresh;
    private final LinearLayout pill;
    private final TalqaOrbitBadgeView orbitBadge;
    private final TextView labelTv;
    private final int touchSlop;
    private final int thresholdPx;
    private final int maxPullPx;
    private final int restHiddenY;

    private boolean refreshing = false;
    private boolean pullEnabled = true;
    private boolean dragging = false;
    private boolean thresholdHapticFired = false;
    private float startX = 0f;
    private float startY = 0f;
    private float pullDist = 0f;
    private ValueAnimator orbitAnim;
    private final Context ctx;
    private final TalqaTheme.Palette pal;

    public PullToRefreshLayout(Context ctx, TalqaTheme.Palette pal) {
        super(ctx);
        this.ctx = ctx;
        this.pal = pal;
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        this.thresholdPx = TalqaTheme.dp(ctx, 50);
        this.maxPullPx = TalqaTheme.dp(ctx, 108);
        this.restHiddenY = -TalqaTheme.dp(ctx, 64);

        pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER_HORIZONTAL);
        pill.setPadding(TalqaTheme.dp(ctx, 8), TalqaTheme.dp(ctx, 4), TalqaTheme.dp(ctx, 8), TalqaTheme.dp(ctx, 4));
        pill.setBackground(null);

        orbitBadge = new TalqaOrbitBadgeView(ctx);
        int badgeSz = TalqaTheme.dp(ctx, 38);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(badgeSz, badgeSz);
        pill.addView(orbitBadge, ilp);

        labelTv = new TextView(ctx);
        labelTv.setText(TalqaTheme.t(ctx, "Refresh", "\u062a\u062d\u062f\u064a\u062b"));
        labelTv.setTextColor(pal.muted);
        labelTv.setTextSize(11.5f);
        labelTv.setTypeface(TalqaTheme.fontBold(ctx));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        llp.topMargin = TalqaTheme.dp(ctx, 4);
        pill.addView(labelTv, llp);

        pill.setTranslationY(restHiddenY);
        pill.setAlpha(0f);
        pill.setVisibility(GONE);
    }

    public void addContentAndOverlay(View content) {
        this.contentView = content;
        LayoutParams plp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        addView(pill, plp);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void setScrollTarget(View target) {
        this.scrollTarget = target;
    }

    public void setPullEnabled(boolean enabled) {
        this.pullEnabled = enabled;
        if (!enabled) dragging = false;
    }

    public void setOnRefreshListener(Runnable r) {
        this.onRefresh = r;
    }

    public void finishRefreshing() {
        if (!refreshing && pill.getVisibility() != VISIBLE) return;
        refreshing = false;
        if (orbitAnim != null) {
            orbitAnim.cancel();
            orbitAnim = null;
        }
        orbitBadge.setCompleted(true);
        labelTv.setText(TalqaTheme.t(ctx, "Updated \u2713", "\u062a\u0645 \u0627\u0644\u062a\u062d\u062f\u064a\u062b \u2713"));
        if (contentView != null) {
            contentView.animate().translationY(0f).setDuration(260)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
        pill.postDelayed(new Runnable() {
            @Override public void run() {
                if (refreshing || dragging) return;
                pill.animate()
                        .translationY(restHiddenY)
                        .alpha(0f)
                        .scaleX(0.88f)
                        .scaleY(0.88f)
                        .setDuration(220)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                if (!refreshing && !dragging) {
                                    pill.setVisibility(GONE);
                                    pill.setScaleX(1f);
                                    pill.setScaleY(1f);
                                    orbitBadge.setCompleted(false);
                                }
                            }
                        }).start();
            }
        }, 280L);
    }

    private boolean isAtTop() {
        if (scrollTarget == null) return true;
        return !scrollTarget.canScrollVertically(-1);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (!pullEnabled || refreshing || onRefresh == null || scrollTarget == null) return false;
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            dragging = false;
            thresholdHapticFired = false;
            startX = ev.getX();
            startY = ev.getY();
            pullDist = 0f;
        } else if (act == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - startX;
            float dy = ev.getY() - startY;
            if (dy > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.2f && isAtTop()) {
                dragging = true;
                return true;
            }
        } else if (act == MotionEvent.ACTION_CANCEL || act == MotionEvent.ACTION_UP) {
            dragging = false;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (refreshing || onRefresh == null) return super.onTouchEvent(ev);
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_MOVE) {
            float dy = Math.max(0f, ev.getY() - startY);
            pullDist = Math.min(maxPullPx, dy * 0.62f);
            if (pill.getVisibility() != VISIBLE) {
                pill.animate().cancel();
                pill.setScaleX(1f);
                pill.setScaleY(1f);
                pill.setVisibility(VISIBLE);
            }
            float frac = Math.min(1f, pullDist / (float) thresholdPx);
            int headerH = pill.getHeight() > 0 ? pill.getHeight() : TalqaTheme.dp(ctx, 60);
            float openSpaceY = Math.max(TalqaTheme.dp(ctx, 6), (pullDist - headerH) * 0.5f);
            pill.setTranslationY(pullDist < headerH ? (pullDist - headerH) : openSpaceY);
            pill.setAlpha(Math.min(1f, frac * 1.25f));
            if (contentView != null) {
                contentView.setTranslationY(pullDist);
            }
            orbitBadge.setCompleted(false);
            orbitBadge.setPullProgress(frac, pullDist * 3.6f);

            boolean ready = pullDist >= thresholdPx;
            if (ready && !thresholdHapticFired) {
                thresholdHapticFired = true;
                try { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); } catch (Exception ignored) {}
                pill.animate().scaleX(1.06f).scaleY(1.06f).setDuration(90)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                pill.animate().scaleX(1f).scaleY(1f).setDuration(120)
                                        .setInterpolator(new OvershootInterpolator(1.6f)).start();
                            }
                        }).start();
            } else if (!ready) {
                thresholdHapticFired = false;
            }
            labelTv.setText(ready
                    ? TalqaTheme.t(ctx, "Release to refresh", "\u0627\u062a\u0631\u0643 \u0644\u0644\u062a\u062d\u062f\u064a\u062b")
                    : TalqaTheme.t(ctx, "Refresh", "\u062a\u062d\u062f\u064a\u062b"));
            return true;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            if (act == MotionEvent.ACTION_UP && pullDist >= thresholdPx) {
                refreshing = true;
                labelTv.setText(TalqaTheme.t(ctx, "Refreshing...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u062f\u064a\u062b..."));
                int openH = TalqaTheme.dp(ctx, 74);
                pill.animate().translationY(TalqaTheme.dp(ctx, 8)).alpha(1f).setDuration(170)
                        .setInterpolator(new DecelerateInterpolator()).start();
                if (contentView != null) {
                    contentView.animate().translationY(openH).setDuration(170)
                            .setInterpolator(new DecelerateInterpolator()).start();
                }
                if (orbitAnim != null) orbitAnim.cancel();
                orbitAnim = ValueAnimator.ofFloat(0f, 1f);
                orbitAnim.setDuration(1100L);
                orbitAnim.setRepeatCount(ValueAnimator.INFINITE);
                orbitAnim.setInterpolator(new LinearInterpolator());
                orbitAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override public void onAnimationUpdate(ValueAnimator a) {
                        orbitBadge.setSpinPhase((float) a.getAnimatedValue());
                    }
                });
                orbitAnim.start();
                onRefresh.run();
            } else {
                if (contentView != null) {
                    contentView.animate().translationY(0f).setDuration(200)
                            .setInterpolator(new DecelerateInterpolator()).start();
                }
                pill.animate()
                        .translationY(restHiddenY)
                        .alpha(0f)
                        .setDuration(180)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                if (!refreshing && !dragging) pill.setVisibility(GONE);
                            }
                        }).start();
            }
            pullDist = 0f;
            return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (orbitAnim != null) {
            orbitAnim.cancel();
            orbitAnim = null;
        }
        super.onDetachedFromWindow();
    }

    private final class TalqaOrbitBadgeView extends View {
        private final Drawable appIcon;
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sparkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private final Path clipPath = new Path();

        private float pullFrac = 0f;
        private float iconDeg = 0f;
        private float spinPhase = 0f;
        private boolean spinning = false;
        private boolean completed = false;

        TalqaOrbitBadgeView(Context c) {
            super(c);
            Drawable ic = null;
            try { ic = c.getResources().getDrawable(R.drawable.ic_launcher); } catch (Exception ignored) {}
            this.appIcon = ic;

            float d = c.getResources().getDisplayMetrics().density;
            haloPaint.setStyle(Paint.Style.FILL);
            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(2.4f * d);
            trackPaint.setColor(pal.dark ? 0x22FFFFFF : 0x18000000);

            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(2.6f * d);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);

            arcPaint2.setStyle(Paint.Style.STROKE);
            arcPaint2.setStrokeWidth(1.8f * d);
            arcPaint2.setStrokeCap(Paint.Cap.ROUND);

            sparkPaint.setStyle(Paint.Style.FILL);
        }

        void setPullProgress(float frac, float deg) {
            this.spinning = false;
            this.completed = false;
            this.pullFrac = Math.max(0f, Math.min(1f, frac));
            this.iconDeg = deg;
            invalidate();
        }

        void setSpinPhase(float phase) {
            this.spinning = true;
            this.completed = false;
            this.spinPhase = phase;
            this.iconDeg = phase * 360f;
            invalidate();
        }

        void setCompleted(boolean done) {
            this.completed = done;
            if (done) this.spinning = false;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            float cx = w * 0.5f, cy = h * 0.5f;
            float r = Math.min(w, h) * 0.5f - 3f * d;

            if (completed) {
                haloPaint.setColor(0x28E50914);
                canvas.drawCircle(cx, cy, r + 2f * d, haloPaint);
                arcRect.set(cx - r, cy - r, cx + r, cy + r);
                arcPaint.setColor(0xFFE50914);
                canvas.drawArc(arcRect, 0f, 360f, false, arcPaint);
            } else if (spinning) {
                float pulse = 0.5f + 0.5f * (float) Math.sin(spinPhase * Math.PI * 2.0);
                haloPaint.setColor(Color.argb(Math.round(28 + pulse * 36), 229, 9, 20));
                canvas.drawCircle(cx, cy, r + (1.5f + pulse * 1.5f) * d, haloPaint);

                arcRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawCircle(cx, cy, r, trackPaint);

                float a1 = spinPhase * 360f;
                arcPaint.setColor(0xFFE50914);
                canvas.drawArc(arcRect, a1, 130f, false, arcPaint);

                float a2 = -spinPhase * 360f + 180f;
                arcPaint2.setColor(pal.dark ? 0xCCFCA5A5 : 0xCCEF4444);
                canvas.drawArc(arcRect, a2, 85f, false, arcPaint2);

                double rad1 = Math.toRadians(a1 + 130f);
                sparkPaint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx + (float) Math.cos(rad1) * r, cy + (float) Math.sin(rad1) * r, 2.0f * d, sparkPaint);
            } else {
                arcRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawCircle(cx, cy, r, trackPaint);
                arcPaint.setColor(pullFrac >= 1f ? 0xFFE50914 : (pal.dark ? 0xCCFFFFFF : 0xCCE50914));
                canvas.drawArc(arcRect, -90f, 360f * pullFrac, false, arcPaint);
            }

            if (appIcon != null) {
                float iconR = r - 4.2f * d;
                canvas.save();
                clipPath.reset();
                clipPath.addCircle(cx, cy, iconR, Path.Direction.CW);
                canvas.clipPath(clipPath);
                canvas.rotate(iconDeg, cx, cy);
                int half = Math.round(iconR);
                appIcon.setBounds(Math.round(cx) - half, Math.round(cy) - half, Math.round(cx) + half, Math.round(cy) + half);
                appIcon.draw(canvas);
                canvas.restore();
            }
        }
    }
}
