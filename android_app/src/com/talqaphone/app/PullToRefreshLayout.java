package com.talqaphone.app;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Lightweight iOS-style floating Pull-to-Refresh wrapper with zero external dependencies.
 */
public class PullToRefreshLayout extends FrameLayout {
    private View scrollTarget;
    private Runnable onRefresh;
    private final LinearLayout pill;
    private final ImageView iconIv;
    private final TextView labelTv;
    private final int touchSlop;
    private final int thresholdPx;
    private final int maxPullPx;
    private final int restHiddenY;

    private boolean refreshing = false;
    private boolean pullEnabled = true;
    private boolean dragging = false;
    private float startX = 0f;
    private float startY = 0f;
    private float pullDist = 0f;
    private ObjectAnimator spinAnim;
    private final Context ctx;

    public PullToRefreshLayout(Context ctx, TalqaTheme.Palette pal) {
        super(ctx);
        this.ctx = ctx;
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        this.thresholdPx = TalqaTheme.dp(ctx, 64);
        this.maxPullPx = TalqaTheme.dp(ctx, 106);
        this.restHiddenY = -TalqaTheme.dp(ctx, 52);

        pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int ph = TalqaTheme.dp(ctx, 14);
        int pv = TalqaTheme.dp(ctx, 7);
        pill.setPadding(ph, pv, ph, pv);
        pill.setBackground(TalqaTheme.strokeCard(ctx, pal.dialogBg, pal.line, 99));
        if (Build.VERSION.SDK_INT >= 21) pill.setElevation(TalqaTheme.dp(ctx, 6));

        iconIv = new ImageView(ctx);
        iconIv.setImageDrawable(TalqaTheme.icon(ctx, "refresh", 15, pal.accentText));
        int icoSz = TalqaTheme.dp(ctx, 16);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(icoSz, icoSz);
        ilp.setMarginEnd(TalqaTheme.dp(ctx, 7));
        pill.addView(iconIv, ilp);

        labelTv = new TextView(ctx);
        labelTv.setText(TalqaTheme.t(ctx, "Pull to refresh", "\u0627\u0633\u062d\u0628 \u0644\u0644\u062a\u062d\u062f\u064a\u062b"));
        labelTv.setTextColor(pal.textStrong);
        labelTv.setTextSize(12f);
        pill.addView(labelTv);

        pill.setTranslationY(restHiddenY);
        pill.setAlpha(0f);
        pill.setVisibility(GONE);
    }

    public void addContentAndOverlay(View content) {
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        LayoutParams plp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        addView(pill, plp);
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
        if (spinAnim != null) {
            spinAnim.cancel();
            spinAnim = null;
        }
        iconIv.setRotation(0f);
        pill.animate()
                .translationY(restHiddenY)
                .alpha(0f)
                .setDuration(190)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (!refreshing && !dragging) pill.setVisibility(GONE);
                    }
                }).start();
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
            pullDist = Math.min(maxPullPx, dy * 0.48f);
            if (pill.getVisibility() != VISIBLE) {
                pill.animate().cancel();
                pill.setVisibility(VISIBLE);
            }
            float frac = Math.min(1f, pullDist / (float) thresholdPx);
            pill.setTranslationY(restHiddenY + (pullDist * 0.72f));
            pill.setAlpha(Math.min(1f, frac * 1.15f));
            iconIv.setRotation(pullDist * 3.2f);
            labelTv.setText(pullDist >= thresholdPx
                    ? TalqaTheme.t(ctx, "Release to refresh", "\u0627\u062a\u0631\u0643 \u0644\u0644\u062a\u062d\u062f\u064a\u062b")
                    : TalqaTheme.t(ctx, "Pull to refresh", "\u0627\u0633\u062d\u0628 \u0644\u0644\u062a\u062d\u062f\u064a\u062b"));
            return true;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            if (act == MotionEvent.ACTION_UP && pullDist >= thresholdPx) {
                refreshing = true;
                labelTv.setText(TalqaTheme.t(ctx, "Refreshing...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u062f\u064a\u062b..."));
                pill.animate().translationY(TalqaTheme.dp(ctx, 10)).alpha(1f).setDuration(150).start();
                if (spinAnim != null) spinAnim.cancel();
                spinAnim = ObjectAnimator.ofFloat(iconIv, "rotation", 0f, 360f);
                spinAnim.setDuration(720L);
                spinAnim.setRepeatCount(ObjectAnimator.INFINITE);
                spinAnim.setInterpolator(new LinearInterpolator());
                spinAnim.start();
                onRefresh.run();
            } else {
                pill.animate()
                        .translationY(restHiddenY)
                        .alpha(0f)
                        .setDuration(170)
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
}
