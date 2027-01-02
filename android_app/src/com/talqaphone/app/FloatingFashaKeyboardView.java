package com.talqaphone.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Standalone, compact, draggable & resizable one-handed iOS/Fasha-styled floating keyboard
 * with zero-blue themes, 4-edge interactive resize frame + size presets, independent Portrait/
 * Landscape size & position profiles, and automatic mouse-ghost pass-through.
 */
public class FloatingFashaKeyboardView extends FrameLayout {

    public interface Listener {
        void onCommitText(String text);
        void onKeyAction(String namedKey);
        void onScroll(int delta);
        void onToggleStickyMod(String modName);
        boolean isStickyModActive(String modName);
        void onCloseRequested();
    }

    private static final String PREFS = "talqa_fkb_prefs";
    private static final String KEY_THEME = "fkb_theme";
    private static final String KEY_WIDTH_DP_BASE = "fkb_width_dp";
    private static final String KEY_HEIGHT_DP_BASE = "fkb_height_dp";
    private static final String KEY_POS_X_FRAC_BASE = "fkb_pos_x_frac";
    private static final String KEY_POS_Y_FRAC_BASE = "fkb_pos_y_frac";
    private static final String KEY_LANG_AR = "fkb_lang_ar";

    private static final int MIN_WIDTH_DP = 230;
    private static final int MAX_WIDTH_DP = 560;
    private static final int MIN_HEIGHT_DP = 165;
    private static final int MAX_HEIGHT_DP = 340;
    private static final int DEFAULT_PORTRAIT_W_DP = 286;
    private static final int DEFAULT_PORTRAIT_H_DP = 204;
    private static final int DEFAULT_LANDSCAPE_W_DP = 360;
    private static final int DEFAULT_LANDSCAPE_H_DP = 192;

    private static final class FkbTheme {
        final String name;
        final int bg;
        final int keyBg;
        final int specialBg;
        final int pressedBg;
        final int text;
        final int accent;
        final int accentInk;
        final int toolbarBg;
        final boolean light;

        FkbTheme(String name, int bg, int keyBg, int specialBg, int pressedBg, int text, int accent, int accentInk, int toolbarBg, boolean light) {
            this.name = name;
            this.bg = bg;
            this.keyBg = keyBg;
            this.specialBg = specialBg;
            this.pressedBg = pressedBg;
            this.text = text;
            this.accent = accent;
            this.accentInk = accentInk;
            this.toolbarBg = toolbarBg;
            this.light = light;
        }
    }

    private static final FkbTheme[] THEMES = new FkbTheme[] {
        new FkbTheme("AMOLED",  0xEE090A0E, 0xFF282A30, 0xFF1A1C21, 0xFF4A4D57, 0xFFFFFFFF, 0xFFF2F2F7, 0xFF111216, 0xFF0C0C0E, false),
        new FkbTheme("Dark",    0xF01C1D22, 0xFF3C3F46, 0xFF2A2C32, 0xFF565A64, 0xFFF5F6FA, 0xFFE5E7EB, 0xFF15161A, 0xFF23252A, false),
        new FkbTheme("Crimson", 0xEE0B090A, 0xFF2B2527, 0xFF1C1819, 0xFF4B3D41, 0xFFFFFFFF, 0xFFE50914, 0xFFFFFFFF, 0xFF140F11, false),
        new FkbTheme("Emerald", 0xF00B1C12, 0xFF234D34, 0xFF173623, 0xFF34734D, 0xFFFFFFFF, 0xFF34C759, 0xFF071A0E, 0xFF0F2618, false),
        new FkbTheme("Light",   0xF4E8EBEF, 0xFFFFFFFF, 0xFFD4D8E0, 0xFFBCC2CE, 0xFF1A1C20, 0xFF2C2E35, 0xFFFFFFFF, 0xFFF2F4F8, true)
    };

    private final Listener listener;
    private final SharedPreferences prefs;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private int themeIdx = 0;
    private boolean landscapeProfile = false;
    private int kbWidthDp = DEFAULT_PORTRAIT_W_DP;
    private int kbHeightDp = DEFAULT_PORTRAIT_H_DP;
    private int numWidthDp = 216;
    private int numHeightDp = 208;
    private static final int MIN_NUM_W_DP = 168;
    private static final int MIN_NUM_H_DP = 164;
    private static final String KEY_NUM_W_DP_BASE = "num_w_dp";
    private static final String KEY_NUM_H_DP_BASE = "num_h_dp";
    private float posXFrac = 0.94f;
    private float posYFrac = 0.92f;
    private boolean hasPositioned = false;

    private boolean isArabic = false;
    private boolean resizeMode = false;
    private boolean navPadMode = false;
    private boolean numpadActive = false;
    private boolean mouseGhosted = false;
    private static final int NAV_PAD_W_DP = 218;
    private static final int NAV_PAD_H_DP = 202;

    private final Runnable restoreGhostTask = new Runnable() {
        @Override public void run() {
            mouseGhosted = false;
            if (getVisibility() != VISIBLE) return;
            if (Build.VERSION.SDK_INT >= 21) {
                setElevation(dp(24));
                cardRoot.setElevation(dp(22));
                resizeFrameOverlay.setElevation(dp(26));
            }
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170L).start();
        }
    };

    private final LinearLayout cardRoot;
    private final LinearLayout toolbarRow;
    private final View dragGripPill;
    private final TextView langBtn;
    private final ToolbarIconView navPadBtn;
    private final TextView numPadBtn;
    private final ToolbarIconView themeBtn;
    private final ToolbarIconView resizeBtn;
    private final ToolbarIconView closeBtn;

    private final LinearLayout resizePresetRow;
    private final List<TextView> presetChips = new ArrayList<TextView>();
    private final FashaMiniGridView keyGrid;
    private final NavPadGridView navPadGrid;
    private final ResizeFrameOverlay resizeFrameOverlay;

    private float dragStartRawX, dragStartRawY, dragStartX, dragStartY;
    private boolean isDraggingCard = false;

    public FloatingFashaKeyboardView(Context ctx, Listener listener) {
        super(ctx);
        this.listener = listener;
        this.prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        setClipChildren(false);
        setClipToPadding(false);

        themeIdx = Math.max(0, Math.min(THEMES.length - 1, prefs.getInt(KEY_THEME, 0)));
        isArabic = prefs.getBoolean(KEY_LANG_AR, false);

        cardRoot = new LinearLayout(ctx);
        cardRoot.setOrientation(LinearLayout.VERTICAL);
        cardRoot.setPadding(dp(6), dp(6), dp(6), dp(10));
        cardRoot.setClickable(true);
        cardRoot.setClipChildren(false);
        cardRoot.setClipToPadding(false);
        if (Build.VERSION.SDK_INT >= 21) cardRoot.setElevation(dp(22));
        addView(cardRoot, new LayoutParams(dp(kbWidthDp), ViewGroup.LayoutParams.WRAP_CONTENT));

        // ─── 1. Clean iOS Minimalist Toolbar + Drag Handle ───
        toolbarRow = new LinearLayout(ctx);
        toolbarRow.setOrientation(LinearLayout.HORIZONTAL);
        toolbarRow.setGravity(Gravity.CENTER_VERTICAL);
        toolbarRow.setPadding(dp(4), dp(1), dp(4), dp(4));

        langBtn = makeToolPill(isArabic ? "ع" : "EN", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setArabic(!isArabic);
            }
        });
        toolbarRow.addView(langBtn, new LinearLayout.LayoutParams(dp(34), dp(30)));

        navPadBtn = new ToolbarIconView(ctx, ToolbarIconView.ICON_ARROWS, new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setNavPadMode(!navPadMode);
            }
        });
        LinearLayout.LayoutParams npLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        npLp.setMarginStart(dp(4));
        toolbarRow.addView(navPadBtn, npLp);

        numPadBtn = makeToolPill("123", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setNumpadMode(!numpadActive);
            }
        });
        numPadBtn.setTextSize(11f);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(dp(34), dp(30));
        numLp.setMarginStart(dp(4));
        toolbarRow.addView(numPadBtn, numLp);

        // Center Drag Handle
        FrameLayout dragArea = new FrameLayout(ctx);
        dragGripPill = new View(ctx);
        dragArea.addView(dragGripPill, new FrameLayout.LayoutParams(dp(32), dp(4), Gravity.CENTER));
        dragArea.setOnTouchListener(cardDragTouchListener);
        toolbarRow.addView(dragArea, new LinearLayout.LayoutParams(0, dp(30), 1f));

        themeBtn = new ToolbarIconView(ctx, ToolbarIconView.ICON_PALETTE, new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                themeIdx = (themeIdx + 1) % THEMES.length;
                prefs.edit().putInt(KEY_THEME, themeIdx).apply();
                applyTheme();
            }
        });
        LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        thLp.setMarginEnd(dp(4));
        toolbarRow.addView(themeBtn, thLp);

        resizeBtn = new ToolbarIconView(ctx, ToolbarIconView.ICON_RESIZE, new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setResizeMode(!resizeMode);
            }
        });
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        rsLp.setMarginEnd(dp(4));
        toolbarRow.addView(resizeBtn, rsLp);

        closeBtn = new ToolbarIconView(ctx, ToolbarIconView.ICON_CLOSE, new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                if (FloatingFashaKeyboardView.this.listener != null) {
                    FloatingFashaKeyboardView.this.listener.onCloseRequested();
                }
            }
        });
        toolbarRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        cardRoot.addView(toolbarRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));

        // ─── 2. Instant Preset Templates Bar (shown in Resize Mode) ───
        resizePresetRow = buildPresetBar(ctx);
        resizePresetRow.setVisibility(GONE);
        cardRoot.addView(resizePresetRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ─── 3. Fasha/iOS-Styled Key Grid ───
        keyGrid = new FashaMiniGridView(ctx);
        keyGrid.setArabic(isArabic);
        cardRoot.addView(keyGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(kbHeightDp)));

        // ─── 3b. Compact Arrow & Navigation Pad Grid ───
        navPadGrid = new NavPadGridView(ctx);
        navPadGrid.setVisibility(GONE);
        cardRoot.addView(navPadGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(NAV_PAD_H_DP)));

        // ─── 4. Interactive 4-Edge Drag-Resize Frame Overlay ───
        resizeFrameOverlay = new ResizeFrameOverlay(ctx);
        resizeFrameOverlay.setVisibility(GONE);
        if (Build.VERSION.SDK_INT >= 21) resizeFrameOverlay.setElevation(dp(26));
        addView(resizeFrameOverlay, new LayoutParams(0, 0));

        loadOrientationProfile(false);
        applyTheme();
        updateToolbarStates();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        measureChildWithMargins(cardRoot, widthMeasureSpec, 0, heightMeasureSpec, 0);
        int cw = cardRoot.getMeasuredWidth();
        int ch = cardRoot.getMeasuredHeight();
        if (resizeFrameOverlay.getVisibility() != GONE) {
            resizeFrameOverlay.measure(
                    MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(cw, ch);
    }

    private String orientSuffix() {
        return landscapeProfile ? "_l" : "_p";
    }

    public void setOrientationMode(boolean landscape) {
        if (landscape == landscapeProfile) {
            if (getVisibility() == VISIBLE) postClamp();
            return;
        }
        if (getVisibility() == VISIBLE && getWidth() > 0 && getHeight() > 0) {
            saveCurrentPositionFraction();
        }
        loadOrientationProfile(landscape);
        if (getVisibility() == VISIBLE) {
            post(new Runnable() {
                @Override public void run() { applySavedPosition(); }
            });
        }
    }

    private void loadOrientationProfile(boolean landscape) {
        landscapeProfile = landscape;
        String sfx = orientSuffix();
        int defW = landscape ? DEFAULT_LANDSCAPE_W_DP : DEFAULT_PORTRAIT_W_DP;
        int defH = landscape ? DEFAULT_LANDSCAPE_H_DP : DEFAULT_PORTRAIT_H_DP;
        kbWidthDp = clampInt(prefs.getInt(KEY_WIDTH_DP_BASE + sfx, defW), MIN_WIDTH_DP, MAX_WIDTH_DP);
        kbHeightDp = clampInt(prefs.getInt(KEY_HEIGHT_DP_BASE + sfx, defH), MIN_HEIGHT_DP, MAX_HEIGHT_DP);
        numWidthDp = clampInt(prefs.getInt(KEY_NUM_W_DP_BASE + sfx, 216), MIN_NUM_W_DP, MAX_WIDTH_DP);
        numHeightDp = clampInt(prefs.getInt(KEY_NUM_H_DP_BASE + sfx, 208), MIN_NUM_H_DP, MAX_HEIGHT_DP);
        posXFrac = clampFloat(prefs.getFloat(KEY_POS_X_FRAC_BASE + sfx, 0.94f), 0f, 1f);
        posYFrac = clampFloat(prefs.getFloat(KEY_POS_Y_FRAC_BASE + sfx, 0.92f), 0f, 1f);
        hasPositioned = false;

        int activeW = navPadMode ? NAV_PAD_W_DP : (numpadActive ? numWidthDp : kbWidthDp);
        int activeH = numpadActive ? numHeightDp : kbHeightDp;
        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null) {
            rlp.width = dp(activeW);
            cardRoot.setLayoutParams(rlp);
        }
        ViewGroup.LayoutParams glp = keyGrid.getLayoutParams();
        if (glp != null) {
            glp.height = dp(activeH);
            keyGrid.setLayoutParams(glp);
        }
        updatePresetHighlights();
    }

    private int activeMinW() { return numpadActive ? MIN_NUM_W_DP : MIN_WIDTH_DP; }
    private int activeMinH() { return numpadActive ? MIN_NUM_H_DP : MIN_HEIGHT_DP; }
    private int activeWdp() { return numpadActive ? numWidthDp : kbWidthDp; }
    private int activeHdp() { return numpadActive ? numHeightDp : kbHeightDp; }

    public void setNumpadMode(boolean on) {
        if (on && navPadMode) setNavPadMode(false);
        if (numpadActive == on && keyGrid != null && keyGrid.isNumpadMode() == on) return;
        numpadActive = on;
        if (keyGrid != null) keyGrid.setNumpadMode(on);
        langBtn.setVisibility((on || navPadMode) ? GONE : VISIBLE);
        themeBtn.setVisibility(on ? GONE : VISIBLE);
        if (navPadBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams npLp = (LinearLayout.LayoutParams) navPadBtn.getLayoutParams();
            npLp.setMarginStart((on || navPadMode) ? 0 : dp(4));
            navPadBtn.setLayoutParams(npLp);
        }
        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null) {
            rlp.width = dp(activeWdp());
            cardRoot.setLayoutParams(rlp);
        }
        ViewGroup.LayoutParams glp = keyGrid.getLayoutParams();
        if (glp != null) {
            glp.height = dp(activeHdp());
            keyGrid.setLayoutParams(glp);
        }
        updateToolbarStates();
        updatePresetHighlights();
        clampToParent();
        postClamp();
    }

    private void setNavPadMode(boolean on) {
        if (navPadMode == on) return;
        navPadMode = on;
        if (on && resizeMode) {
            resizeMode = false;
            resizePresetRow.setVisibility(GONE);
            resizeFrameOverlay.setVisibility(GONE);
        }
        langBtn.setVisibility((on || numpadActive) ? GONE : VISIBLE);
        themeBtn.setVisibility((!on && numpadActive) ? GONE : VISIBLE);
        numPadBtn.setVisibility(on ? GONE : VISIBLE);
        resizeBtn.setVisibility(on ? GONE : VISIBLE);
        keyGrid.setVisibility(on ? GONE : VISIBLE);
        navPadGrid.setVisibility(on ? VISIBLE : GONE);
        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null) {
            rlp.width = dp(on ? NAV_PAD_W_DP : activeWdp());
            cardRoot.setLayoutParams(rlp);
        }
        ViewGroup.LayoutParams nlp = navPadGrid.getLayoutParams();
        if (nlp != null) {
            nlp.height = dp(NAV_PAD_H_DP);
            navPadGrid.setLayoutParams(nlp);
        }
        if (!on) {
            navPadGrid.cancelRepeat();
            ViewGroup.LayoutParams glp = keyGrid.getLayoutParams();
            if (glp != null) {
                glp.height = dp(activeHdp());
                keyGrid.setLayoutParams(glp);
            }
        }
        if (navPadBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams npLp = (LinearLayout.LayoutParams) navPadBtn.getLayoutParams();
            npLp.setMarginStart((on || numpadActive) ? 0 : dp(4));
            navPadBtn.setLayoutParams(npLp);
        }
        updateToolbarStates();
        clampToParent();
        postClamp();
    }

    private void setResizeMode(boolean on) {
        resizeMode = on;
        resizePresetRow.setVisibility(on ? VISIBLE : GONE);
        resizeFrameOverlay.setVisibility(on ? VISIBLE : GONE);
        updateToolbarStates();
        updatePresetHighlights();
        if (on) {
            resizeFrameOverlay.invalidate();
            postClamp();
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (mouseGhosted) return false;
        super.dispatchTouchEvent(ev);
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        return !mouseGhosted;
    }

    public boolean isMouseGhosted() {
        return mouseGhosted;
    }

    public boolean isPointNearKeyboard(float rawX, float rawY, float marginDp) {
        if (getVisibility() != VISIBLE) return false;
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        float m = dpF(marginDp);
        float botExtra = dpF(marginDp + 8f);
        return rawX >= loc[0] - m && rawX <= loc[0] + getWidth() + m
                && rawY >= loc[1] - m && rawY <= loc[1] + getHeight() + botExtra;
    }

    public void beginMouseGhost() {
        if (getVisibility() != VISIBLE || resizeMode) return;
        uiHandler.removeCallbacks(restoreGhostTask);
        if (!mouseGhosted) {
            mouseGhosted = true;
            if (Build.VERSION.SDK_INT >= 21) {
                setElevation(0f);
                cardRoot.setElevation(0f);
                resizeFrameOverlay.setElevation(0f);
            }
            animate().cancel();
            animate().alpha(0.08f).scaleX(0.96f).scaleY(0.96f).setDuration(110L).start();
        }
    }

    public void scheduleMouseGhostRestore(long delayMs) {
        if (!mouseGhosted || getVisibility() != VISIBLE) return;
        uiHandler.removeCallbacks(restoreGhostTask);
        uiHandler.postDelayed(restoreGhostTask, delayMs);
    }

    private TextView makeToolPill(String label, OnClickListener click) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setOnClickListener(click);
        return tv;
    }

    private TextView makePresetChip(String label, OnClickListener click) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setOnClickListener(click);
        return tv;
    }

    private LinearLayout buildPresetBar(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(2), dp(4), dp(6));

        presetChips.clear();
        final String[] labels = new String[] { "S", "M", "L", "100%" };
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView chip = makePresetChip(labels[i], new OnClickListener() {
                @Override public void onClick(View v) {
                    taptic(v);
                    applySizePreset(idx);
                }
            });
            presetChips.add(chip);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(26), 1f);
            lp.setMarginEnd(dp(4));
            row.addView(chip, lp);
        }

        TextView doneChip = makePresetChip("✓", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setResizeMode(false);
            }
        });
        presetChips.add(doneChip);
        row.addView(doneChip, new LinearLayout.LayoutParams(dp(34), dp(26)));
        return row;
    }

    private void applySizePreset(int idx) {
        int maxW = getMaxAllowedWidthDp();
        int targetW, targetH;
        if (numpadActive) {
            if (idx == 0) { targetW = 180; targetH = 176; }
            else if (idx == 1) { targetW = 216; targetH = 208; }
            else if (idx == 2) { targetW = 264; targetH = 244; }
            else { targetW = Math.min(maxW, 330); targetH = 276; }
        } else if (idx == 0) {
            targetW = landscapeProfile ? 290 : 250;
            targetH = landscapeProfile ? 170 : 178;
        } else if (idx == 1) {
            targetW = landscapeProfile ? 370 : 296;
            targetH = landscapeProfile ? 196 : 208;
        } else if (idx == 2) {
            targetW = landscapeProfile ? 450 : 336;
            targetH = landscapeProfile ? 226 : 238;
        } else {
            targetW = maxW;
            targetH = landscapeProfile ? 240 : 256;
        }
        setKeyboardSizeDp(targetW, targetH, true);
        if (idx == 3 && getParent() instanceof View) {
            View p = (View) getParent();
            int pw = p.getWidth();
            if (pw > 0) {
                setX(Math.max(dp(6), (pw - currentCardWidthPx()) * 0.5f));
                clampToParent();
                saveCurrentPositionFraction();
            }
        }
        updatePresetHighlights();
    }

    private void updatePresetHighlights() {
        if (presetChips.size() < 5) return;
        FkbTheme t = THEMES[themeIdx];
        int activeIdx = -1;
        int w = kbWidthDp;
        if (w >= getMaxAllowedWidthDp() - 6) activeIdx = 3;
        else if (Math.abs(w - (landscapeProfile ? 290 : 250)) <= 12) activeIdx = 0;
        else if (Math.abs(w - (landscapeProfile ? 370 : 296)) <= 14) activeIdx = 1;
        else if (Math.abs(w - (landscapeProfile ? 450 : 336)) <= 16) activeIdx = 2;

        for (int i = 0; i < 4; i++) {
            TextView tv = presetChips.get(i);
            boolean on = (i == activeIdx);
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(9));
            if (on) {
                d.setColor(t.accent);
                tv.setTextColor(t.accentInk);
            } else {
                d.setColor(t.specialBg);
                tv.setTextColor(t.text);
            }
            tv.setBackground(d);
        }
        TextView done = presetChips.get(4);
        GradientDrawable dd = new GradientDrawable();
        dd.setCornerRadius(dp(9));
        dd.setColor(t.accent);
        done.setTextColor(t.accentInk);
        done.setBackground(dd);
    }

    private int getMaxAllowedWidthDp() {
        float dens = Math.max(1f, getResources().getDisplayMetrics().density);
        int pw = (getParent() instanceof View && ((View) getParent()).getWidth() > 0)
                ? ((View) getParent()).getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        int maxDp = (int) Math.floor(pw / dens) - 12;
        return Math.max(MIN_WIDTH_DP, Math.min(MAX_WIDTH_DP, maxDp));
    }

    private int getMaxAllowedHeightDp() {
        float dens = Math.max(1f, getResources().getDisplayMetrics().density);
        int ph = (getParent() instanceof View && ((View) getParent()).getHeight() > 0)
                ? ((View) getParent()).getHeight()
                : getResources().getDisplayMetrics().heightPixels;
        int maxDp = (int) Math.floor(ph / dens) - 82;
        return Math.max(MIN_HEIGHT_DP, Math.min(MAX_HEIGHT_DP, maxDp));
    }

    private void enforceSizeWithinParent() {
        if (navPadMode) return;
        int curW = activeWdp(), curH = activeHdp();
        int clampedW = clampInt(curW, activeMinW(), getMaxAllowedWidthDp());
        int clampedH = clampInt(curH, activeMinH(), getMaxAllowedHeightDp());
        boolean changed = (clampedW != curW || clampedH != curH);
        if (numpadActive) {
            numWidthDp = clampedW;
            numHeightDp = clampedH;
        } else {
            kbWidthDp = clampedW;
            kbHeightDp = clampedH;
        }
        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null && rlp.width != dp(clampedW)) {
            rlp.width = dp(clampedW);
            cardRoot.setLayoutParams(rlp);
        }
        ViewGroup.LayoutParams glp = keyGrid.getLayoutParams();
        if (glp != null && glp.height != dp(clampedH)) {
            glp.height = dp(clampedH);
            keyGrid.setLayoutParams(glp);
        }
        if (changed) updatePresetHighlights();
    }

    private void setKeyboardSizeDp(int newW, int newH, boolean savePrefs) {
        int cw = clampInt(newW, activeMinW(), getMaxAllowedWidthDp());
        int ch = clampInt(newH, activeMinH(), getMaxAllowedHeightDp());
        if (numpadActive) {
            numWidthDp = cw;
            numHeightDp = ch;
            if (savePrefs) {
                String sfx = orientSuffix();
                prefs.edit().putInt(KEY_NUM_W_DP_BASE + sfx, numWidthDp).putInt(KEY_NUM_H_DP_BASE + sfx, numHeightDp).apply();
            }
        } else {
            kbWidthDp = cw;
            kbHeightDp = ch;
            if (savePrefs) {
                String sfx = orientSuffix();
                prefs.edit().putInt(KEY_WIDTH_DP_BASE + sfx, kbWidthDp).putInt(KEY_HEIGHT_DP_BASE + sfx, kbHeightDp).apply();
            }
        }
        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null) {
            rlp.width = dp(cw);
            cardRoot.setLayoutParams(rlp);
        }
        ViewGroup.LayoutParams glp = keyGrid.getLayoutParams();
        if (glp != null) {
            glp.height = dp(ch);
            keyGrid.setLayoutParams(glp);
        }
        updatePresetHighlights();
        clampToParent();
        postClamp();
    }

    private void saveCurrentSize() {
        String sfx = orientSuffix();
        if (numpadActive) {
            prefs.edit().putInt(KEY_NUM_W_DP_BASE + sfx, numWidthDp).putInt(KEY_NUM_H_DP_BASE + sfx, numHeightDp).apply();
        } else {
            prefs.edit().putInt(KEY_WIDTH_DP_BASE + sfx, kbWidthDp).putInt(KEY_HEIGHT_DP_BASE + sfx, kbHeightDp).apply();
        }
    }

    private void setArabic(boolean ar) {
        isArabic = ar;
        prefs.edit().putBoolean(KEY_LANG_AR, isArabic).apply();
        if (numpadActive) setNumpadMode(false);
        keyGrid.setArabic(isArabic);
        updateToolbarStates();
    }

    private void applyTheme() {
        FkbTheme t = THEMES[themeIdx];
        int strokeCol = t.light ? 0x1C000000 : 0x28FFFFFF;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.bg);
        bg.setCornerRadius(dp(24));
        bg.setStroke(Math.max(1, dp(1)), strokeCol);
        cardRoot.setBackground(bg);

        dragGripPill.setBackground(makePillBg(t.light ? 0x3A000000 : 0x44FFFFFF, 99));
        keyGrid.setTheme(t);
        navPadGrid.setTheme(t);
        resizeFrameOverlay.setTheme(t);
        updateToolbarStates();
        updatePresetHighlights();
    }

    private void updateToolbarStates() {
        FkbTheme t = THEMES[themeIdx];
        langBtn.setText(isArabic ? "ع" : "EN");
        styleToolPill(langBtn, false, t);
        styleToolPill(numPadBtn, numpadActive, t);

        styleIconBtn(navPadBtn, navPadMode, false, t);
        styleIconBtn(themeBtn, false, false, t);
        styleIconBtn(resizeBtn, resizeMode, false, t);
        styleIconBtn(closeBtn, false, true, t);
    }

    private void styleToolPill(TextView tv, boolean active, FkbTheme t) {
        if (tv == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(10));
        if (active) {
            d.setColor(t.accent);
            tv.setTextColor(t.accentInk);
        } else {
            d.setColor(t.specialBg);
            tv.setTextColor(t.text);
        }
        tv.setBackground(d);
    }

    private void styleIconBtn(ToolbarIconView iv, boolean active, boolean isRedClose, FkbTheme t) {
        if (iv == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(10));
        if (isRedClose) {
            d.setColor(0x33FF3B30);
            d.setStroke(Math.max(1, dp(1)), 0x66FF3B30);
            iv.setColors(t.light ? 0xFFFF3B30 : 0xFFFF453A);
        } else if (active) {
            d.setColor(t.accent);
            iv.setColors(t.accentInk);
        } else {
            d.setColor(t.specialBg);
            iv.setColors(t.text);
        }
        iv.setBackground(d);
    }

    public void refreshModifierStates() {
        // Kept for compatibility with RemotePcActivity sticky-mod lifecycle.
    }

    public void showAnimated() {
        uiHandler.removeCallbacks(restoreGhostTask);
        mouseGhosted = false;
        if (Build.VERSION.SDK_INT >= 21) {
            setElevation(dp(24));
            cardRoot.setElevation(dp(22));
            resizeFrameOverlay.setElevation(dp(26));
        }
        if (getVisibility() == VISIBLE) {
            animate().cancel();
            setAlpha(1f);
            setScaleX(1f);
            setScaleY(1f);
            postClamp();
            return;
        }
        setVisibility(VISIBLE);
        setAlpha(0f);
        setScaleX(0.92f);
        setScaleY(0.92f);
        post(new Runnable() {
            @Override public void run() {
                applySavedPosition();
                animate().alpha(1f).scaleX(1f).scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(new OvershootInterpolator(1.08f))
                        .start();
            }
        });
    }

    public void hideAnimated() {
        uiHandler.removeCallbacks(restoreGhostTask);
        mouseGhosted = false;
        if (resizeMode) setResizeMode(false);
        if (getVisibility() != VISIBLE) return;
        animate().cancel();
        setAlpha(1f);
        setScaleX(1f);
        setScaleY(1f);
        setVisibility(GONE);
    }

    private int currentCardWidthPx() {
        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null && rlp.width > 0) return rlp.width;
        return Math.max(getWidth(), dp(activeWdp()));
    }

    private int currentCardHeightPx() {
        if (cardRoot.getHeight() > 0) return cardRoot.getHeight();
        return Math.max(getHeight(), dp(activeHdp() + 52));
    }

    public void clampToParent() {
        if (!(getParent() instanceof View)) return;
        enforceSizeWithinParent();
        View p = (View) getParent();
        int pw = p.getWidth();
        int ph = p.getHeight();
        int w = currentCardWidthPx();
        int h = currentCardHeightPx();
        if (pw <= 0 || ph <= 0) return;
        int marginX = dp(6);
        int marginY = dp(6);
        float maxX = Math.max((float) marginX, (float) (pw - w - marginX));
        float maxY = Math.max((float) marginY, (float) (ph - h - marginY));
        float nx = Math.max((float) marginX, Math.min(maxX, getX()));
        float ny = Math.max((float) marginY, Math.min(maxY, getY()));
        setX(nx);
        setY(ny);
    }

    private void postClamp() {
        post(new Runnable() {
            @Override public void run() { clampToParent(); }
        });
    }

    private void applySavedPosition() {
        if (!(getParent() instanceof View)) return;
        enforceSizeWithinParent();
        View p = (View) getParent();
        int pw = p.getWidth();
        int ph = p.getHeight();
        int w = currentCardWidthPx();
        int h = currentCardHeightPx();
        if (pw <= 0 || ph <= 0) return;
        int marginX = dp(6);
        int marginY = dp(6);
        float maxX = Math.max((float) marginX, (float) (pw - w - marginX));
        float maxY = Math.max((float) marginY, (float) (ph - h - marginY));
        if (!hasPositioned) {
            hasPositioned = true;
            setX(Math.max((float) marginX, Math.min(maxX, marginX + (maxX - marginX) * posXFrac)));
            setY(Math.max((float) marginY, Math.min(maxY, marginY + (maxY - marginY) * posYFrac)));
        } else {
            clampToParent();
        }
    }

    private void saveCurrentPositionFraction() {
        if (!(getParent() instanceof View)) return;
        View p = (View) getParent();
        int pw = p.getWidth();
        int ph = p.getHeight();
        int w = currentCardWidthPx();
        int h = currentCardHeightPx();
        int marginX = dp(6);
        int marginY = dp(6);
        float spanX = Math.max(1f, (float) (pw - w - marginX * 2));
        float spanY = Math.max(1f, (float) (ph - h - marginY * 2));
        posXFrac = clampFloat((getX() - marginX) / spanX, 0f, 1f);
        posYFrac = clampFloat((getY() - marginY) / spanY, 0f, 1f);
        String sfx = orientSuffix();
        prefs.edit().putFloat(KEY_POS_X_FRAC_BASE + sfx, posXFrac).putFloat(KEY_POS_Y_FRAC_BASE + sfx, posYFrac).apply();
    }

    private final OnTouchListener cardDragTouchListener = new OnTouchListener() {
        @Override public boolean onTouch(View v, MotionEvent e) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                isDraggingCard = true;
                dragStartRawX = e.getRawX();
                dragStartRawY = e.getRawY();
                dragStartX = getX();
                dragStartY = getY();
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE && isDraggingCard) {
                setX(dragStartX + (e.getRawX() - dragStartRawX));
                setY(dragStartY + (e.getRawY() - dragStartRawY));
                clampToParent();
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                isDraggingCard = false;
                clampToParent();
                saveCurrentPositionFraction();
                return true;
            }
            return false;
        }
    };

    private void commitTextDirect(String text) {
        if (text == null || text.isEmpty() || listener == null) return;
        listener.onCommitText(text);
    }

    private GradientDrawable makePillBg(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private void taptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); } catch (Exception ignored) {}
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private float dpF(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private static int clampInt(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
    private static float clampFloat(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    // ─── Crisp Vector Toolbar Icons (Palette without Blue, Resize Arrows, Red Close X, Nav Arrows) ───
    private final class ToolbarIconView extends View {
        static final int ICON_PALETTE = 1;
        static final int ICON_RESIZE = 2;
        static final int ICON_CLOSE = 3;
        static final int ICON_ARROWS = 4;

        private final int kind;
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF tmpRect = new RectF();
        private int iconColor = Color.WHITE;

        ToolbarIconView(Context ctx, int kind, OnClickListener click) {
            super(ctx);
            this.kind = kind;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            fillPaint.setStyle(Paint.Style.FILL);
            setOnClickListener(click);
        }

        void setColors(int color) {
            this.iconColor = color;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;

            if (kind == ICON_CLOSE) {
                float r = 4.6f * d;
                strokePaint.setColor(iconColor);
                strokePaint.setStrokeWidth(2.1f * d);
                c.drawLine(cx - r, cy - r, cx + r, cy + r, strokePaint);
                c.drawLine(cx + r, cy - r, cx - r, cy + r, strokePaint);
            } else if (kind == ICON_RESIZE) {
                float r = 5.4f * d;
                float ah = 3.2f * d;
                strokePaint.setColor(iconColor);
                strokePaint.setStrokeWidth(1.9f * d);
                c.drawLine(cx - r, cy + r, cx + r, cy - r, strokePaint);
                path.reset();
                path.moveTo(cx + r - ah, cy - r);
                path.lineTo(cx + r, cy - r);
                path.lineTo(cx + r, cy - r + ah);
                c.drawPath(path, strokePaint);
                path.reset();
                path.moveTo(cx - r, cy + r - ah);
                path.lineTo(cx - r, cy + r);
                path.lineTo(cx - r + ah, cy + r);
                c.drawPath(path, strokePaint);
            } else if (kind == ICON_PALETTE) {
                float rad = 6.6f * d;
                strokePaint.setColor(iconColor);
                strokePaint.setStrokeWidth(1.6f * d);
                c.drawCircle(cx, cy, rad, strokePaint);
                float dotR = 1.65f * d;
                fillPaint.setColor(0xFFFF453A);
                c.drawCircle(cx - 2.6f * d, cy - 1.6f * d, dotR, fillPaint);
                fillPaint.setColor(0xFFFFD60A);
                c.drawCircle(cx + 2.5f * d, cy - 1.8f * d, dotR, fillPaint);
                fillPaint.setColor(0xFF34C759);
                c.drawCircle(cx + 0.2f * d, cy + 2.7f * d, dotR, fillPaint);
            } else if (kind == ICON_ARROWS) {
                strokePaint.setColor(iconColor);
                strokePaint.setStrokeWidth(1.8f * d);
                if (navPadMode) {
                    // Mini keyboard grid icon (switch back to typing)
                    float bw = 13f * d, bh = 9f * d;
                    tmpRect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f);
                    c.drawRoundRect(tmpRect, 2f * d, 2f * d, strokePaint);
                    fillPaint.setColor(iconColor);
                    for (int row = 0; row < 2; row++) {
                        float py = cy - 1.8f * d + row * 3.6f * d;
                        for (int col = -1; col <= 1; col++) {
                            c.drawCircle(cx + col * 3.2f * d, py, 0.9f * d, fillPaint);
                        }
                    }
                } else {
                    // 4-way navigation arrows cross
                    float arm = 5.6f * d;
                    float ah = 2.4f * d;
                    c.drawLine(cx, cy - arm, cx, cy + arm, strokePaint);
                    c.drawLine(cx - arm, cy, cx + arm, cy, strokePaint);
                    path.reset();
                    path.moveTo(cx - ah, cy - arm + ah); path.lineTo(cx, cy - arm); path.lineTo(cx + ah, cy - arm + ah);
                    path.moveTo(cx - ah, cy + arm - ah); path.lineTo(cx, cy + arm); path.lineTo(cx + ah, cy + arm - ah);
                    path.moveTo(cx - arm + ah, cy - ah); path.lineTo(cx - arm, cy); path.lineTo(cx - arm + ah, cy + ah);
                    path.moveTo(cx + arm - ah, cy - ah); path.lineTo(cx + arm, cy); path.lineTo(cx + arm - ah, cy + ah);
                    c.drawPath(path, strokePaint);
                }
            }
        }
    }

    // ─── Compact 5x4 Arrow & Productivity Navigation Pad ───
    private final class NavPadGridView extends View {
        private static final int ROWS = 5;
        private static final int COLS = 4;
        private final String[][] LABELS = new String[][] {
            { "Esc",  "Tab",   "Del",   "⌫" },
            { "Home", "▲",     "End",   "PgUp" },
            { "◀",    "▼",     "▶",     "PgDn" },
            { "All",  "Copy",  "Paste", "Undo" },
            { "Cut",  "Space", "Space", "↵" }
        };
        private final String[][] ACTIONS = new String[][] {
            { "esc",        "tab",   "delete", "backspace" },
            { "home",       "up",    "end",    "pgup" },
            { "left",       "down",  "right",  "pgdn" },
            { "select_all", "copy",  "paste",  "undo" },
            { "cut",        "space", "space",  "enter" }
        };
        private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cellRect = new RectF();
        private FkbTheme theme = THEMES[0];
        private int pressedRow = -1, pressedCol = -1;
        private String repeatAction = null;

        private final Runnable repeatTick = new Runnable() {
            @Override public void run() {
                if (repeatAction != null && listener != null) {
                    listener.onKeyAction(repeatAction);
                    uiHandler.postDelayed(this, 55L);
                }
            }
        };

        private final Runnable startRepeat = new Runnable() {
            @Override public void run() {
                if (repeatAction != null && listener != null) {
                    listener.onKeyAction(repeatAction);
                    uiHandler.postDelayed(repeatTick, 55L);
                }
            }
        };

        NavPadGridView(Context ctx) {
            super(ctx);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1.1f * ctx.getResources().getDisplayMetrics().density);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        }

        void cancelRepeat() {
            pressedRow = -1;
            pressedCol = -1;
            repeatAction = null;
            uiHandler.removeCallbacks(startRepeat);
            uiHandler.removeCallbacks(repeatTick);
            invalidate();
        }

        void setTheme(FkbTheme t) {
            this.theme = t;
            invalidate();
        }

        private boolean isRepeatable(String act) {
            return "up".equals(act) || "down".equals(act) || "left".equals(act) || "right".equals(act)
                    || "delete".equals(act) || "backspace".equals(act) || "space".equals(act)
                    || "pgup".equals(act) || "pgdn".equals(act);
        }

        private boolean isArrowCell(int r, int c) {
            return (r == 1 && c == 1) || (r == 2 && (c == 0 || c == 1 || c == 2));
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            float gap = 5f * d;
            float padX = 2f * d, padY = 2f * d;
            float cellW = (w - padX * 2f - gap * (COLS - 1)) / COLS;
            float cellH = (h - padY * 2f - gap * (ROWS - 1)) / ROWS;
            float rad = 10f * d;

            for (int r = 0; r < ROWS; r++) {
                for (int c = 0; c < COLS; c++) {
                    if (r == 4 && c == 2) continue;
                    float l = padX + c * (cellW + gap);
                    float t = padY + r * (cellH + gap);
                    if (r == 4 && c == 1) {
                        cellRect.set(l, t, l + cellW * 2f + gap, t + cellH);
                    } else {
                        cellRect.set(l, t, l + cellW, t + cellH);
                    }
                    boolean pressed = (r == 4 && c == 1)
                            ? (pressedRow == 4 && (pressedCol == 1 || pressedCol == 2))
                            : (r == pressedRow && c == pressedCol);
                    boolean isEnter = (r == 4 && c == 3);
                    boolean isBackspace = (r == 0 && c == 3);
                    boolean isArrow = isArrowCell(r, c);
                    if (pressed) {
                        keyPaint.setColor(theme.pressedBg);
                    } else if (isEnter) {
                        keyPaint.setColor(theme.accent);
                    } else if (isBackspace) {
                        keyPaint.setColor(0x2CE50914);
                    } else if (isArrow) {
                        keyPaint.setColor(theme.keyBg);
                    } else {
                        keyPaint.setColor(theme.specialBg);
                    }
                    canvas.drawRoundRect(cellRect, rad, rad, keyPaint);
                    if (isArrow && !pressed) {
                        strokePaint.setColor((theme.accent & 0x00FFFFFF) | 0x55000000);
                        canvas.drawRoundRect(cellRect, rad, rad, strokePaint);
                    } else if (isBackspace && !pressed) {
                        strokePaint.setColor(0x66E50914);
                        canvas.drawRoundRect(cellRect, rad, rad, strokePaint);
                    }

                    textPaint.setColor(isEnter && !pressed ? theme.accentInk : (isBackspace && !pressed ? 0xFFFCA5A5 : theme.text));
                    float txtSp = (isArrow || isEnter) ? 16.5f : (isBackspace ? 15.5f : 10.5f);
                    textPaint.setTextSize(txtSp * d);
                    Paint.FontMetrics fm = textPaint.getFontMetrics();
                    float ty = cellRect.centerY() - (fm.ascent + fm.descent) * 0.5f;
                    canvas.drawText(LABELS[r][c], cellRect.centerX(), ty, textPaint);
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            float x = ev.getX(), y = ev.getY();
            if (act == MotionEvent.ACTION_DOWN) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                int w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
                int c = Math.max(0, Math.min(COLS - 1, (int) ((x / w) * COLS)));
                int r = Math.max(0, Math.min(ROWS - 1, (int) ((y / h) * ROWS)));
                if (r == 4 && c == 2) c = 1;
                pressedRow = r;
                pressedCol = c;
                String kAct = ACTIONS[r][c];
                taptic(this);
                if (listener != null) listener.onKeyAction(kAct);
                uiHandler.removeCallbacks(startRepeat);
                uiHandler.removeCallbacks(repeatTick);
                if (isRepeatable(kAct)) {
                    repeatAction = kAct;
                    uiHandler.postDelayed(startRepeat, 260L);
                } else {
                    repeatAction = null;
                }
                invalidate();
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                int w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
                int c = Math.max(0, Math.min(COLS - 1, (int) ((x / w) * COLS)));
                int r = Math.max(0, Math.min(ROWS - 1, (int) ((y / h) * ROWS)));
                if (r == 4 && c == 2) c = 1;
                if (r != pressedRow || c != pressedCol) {
                    cancelRepeat();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                cancelRepeat();
                return true;
            }
            return true;
        }
    }

    // ─── Interactive 4-Edge Drag-Resize Frame Overlay (Fasha-style) ───
    private final class ResizeFrameOverlay extends View {
        private static final int EDGE_LEFT = 1;
        private static final int EDGE_RIGHT = 2;
        private static final int EDGE_TOP = 4;
        private static final int EDGE_BOTTOM = 8;
        private static final int EDGE_MOVE = 16;

        private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF frameRect = new RectF();
        private final RectF pillRect = new RectF();
        private FkbTheme theme = THEMES[0];

        private int dragMask = 0;
        private boolean dragMoved = false;
        private float downRawX, downRawY;
        private float startX, startY;
        private int startWdp, startHdp;
        private int startWpx, startHpx;

        ResizeFrameOverlay(Context ctx) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            dashPaint.setStyle(Paint.Style.STROKE);
            dashPaint.setStrokeWidth(2.0f * d);
            dashPaint.setPathEffect(new DashPathEffect(new float[] { 7f * d, 5f * d }, 0f));
            handleFillPaint.setStyle(Paint.Style.FILL);
            handleStrokePaint.setStyle(Paint.Style.STROKE);
            handleStrokePaint.setStrokeWidth(1.2f * d);
        }

        void setTheme(FkbTheme t) {
            this.theme = t;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth(), h = getHeight();
            if (w <= 4f || h <= 4f) return;

            float ins = 1.5f * d;
            frameRect.set(ins, ins, w - ins, h - ins);
            int strokeCol = theme.light ? 0xCC1A1C20 : 0xCCFFFFFF;
            dashPaint.setColor(strokeCol);
            c.drawRoundRect(frameRect, 24f * d, 24f * d, dashPaint);

            handleFillPaint.setColor(theme.accent);
            handleStrokePaint.setColor(theme.accentInk);

            float pillLong = 30f * d, pillThick = 6f * d;
            // Top & Bottom edge capsules
            drawPill(c, w * 0.5f - pillLong * 0.5f, ins, w * 0.5f + pillLong * 0.5f, ins + pillThick, d);
            drawPill(c, w * 0.5f - pillLong * 0.5f, h - ins - pillThick, w * 0.5f + pillLong * 0.5f, h - ins, d);
            // Left & Right edge capsules
            drawPill(c, ins, h * 0.5f - pillLong * 0.5f, ins + pillThick, h * 0.5f + pillLong * 0.5f, d);
            drawPill(c, w - ins - pillThick, h * 0.5f - pillLong * 0.5f, w - ins, h * 0.5f + pillLong * 0.5f, d);
        }

        private void drawPill(Canvas c, float l, float t, float r, float b, float d) {
            pillRect.set(l, t, r, b);
            c.drawRoundRect(pillRect, 99f * d, 99f * d, handleFillPaint);
            c.drawRoundRect(pillRect, 99f * d, 99f * d, handleStrokePaint);
        }

        private boolean isInsideChild(View v, float ox, float oy) {
            if (v == null || v.getVisibility() != VISIBLE) return false;
            int[] ovLoc = new int[2];
            int[] chLoc = new int[2];
            this.getLocationOnScreen(ovLoc);
            v.getLocationOnScreen(chLoc);
            float l = chLoc[0] - ovLoc[0];
            float t = chLoc[1] - ovLoc[1];
            return ox >= l && ox <= l + v.getWidth() && oy >= t && oy <= t + v.getHeight();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float d = getResources().getDisplayMetrics().density;
            int act = e.getActionMasked();
            float x = e.getX(), y = e.getY();

            if (act == MotionEvent.ACTION_DOWN) {
                if (isInsideChild(closeBtn, x, y) || isInsideChild(resizeBtn, x, y)
                        || isInsideChild(themeBtn, x, y) || isInsideChild(langBtn, x, y)) {
                    return false;
                }
                for (TextView chip : presetChips) {
                    if (isInsideChild(chip, x, y)) return false;
                }

                float w = getWidth(), h = getHeight();
                int mask = 0;
                float sideBand = 28f * d;
                float botBand = 28f * d;
                if (y <= 22f * d && Math.abs(x - w * 0.5f) <= 52f * d) mask |= EDGE_TOP;
                if (y >= h - botBand) mask |= EDGE_BOTTOM;
                if (x <= sideBand && y > toolbarRow.getBottom()) mask |= EDGE_LEFT;
                else if (x >= w - sideBand && y > resizePresetRow.getBottom()) mask |= EDGE_RIGHT;

                if (mask == 0) {
                    if (y <= resizePresetRow.getBottom()) {
                        return false;
                    }
                    mask = EDGE_MOVE;
                }

                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                dragMask = mask;
                dragMoved = false;
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                startX = FloatingFashaKeyboardView.this.getX();
                startY = FloatingFashaKeyboardView.this.getY();
                startWdp = activeWdp();
                startHdp = activeHdp();
                startWpx = currentCardWidthPx();
                startHpx = currentCardHeightPx();
                taptic(this);
                return true;
            }

            if (act == MotionEvent.ACTION_MOVE && dragMask != 0) {
                float dxPx = e.getRawX() - downRawX;
                float dyPx = e.getRawY() - downRawY;
                if (!dragMoved && Math.hypot(dxPx, dyPx) < 3f * d) {
                    return true;
                }
                dragMoved = true;

                View screenParent = (FloatingFashaKeyboardView.this.getParent() instanceof View)
                        ? (View) FloatingFashaKeyboardView.this.getParent() : null;
                int pw = (screenParent != null && screenParent.getWidth() > 0)
                        ? screenParent.getWidth() : getResources().getDisplayMetrics().widthPixels;
                int ph = (screenParent != null && screenParent.getHeight() > 0)
                        ? screenParent.getHeight() : getResources().getDisplayMetrics().heightPixels;
                int marginX = dp(6), marginY = dp(6);

                if (dragMask == EDGE_MOVE) {
                    FloatingFashaKeyboardView.this.setX(startX + dxPx);
                    FloatingFashaKeyboardView.this.setY(startY + dyPx);
                    clampToParent();
                    return true;
                }

                int newW = activeWdp();
                int newH = activeHdp();
                float newX = FloatingFashaKeyboardView.this.getX();
                float newY = FloatingFashaKeyboardView.this.getY();
                int minW = activeMinW();
                int minH = activeMinH();

                if ((dragMask & EDGE_RIGHT) != 0) {
                    int maxWThisPos = Math.max(minW, (int) Math.floor((pw - marginX - startX) / d));
                    newW = clampInt(startWdp + Math.round(dxPx / d), minW, Math.min(getMaxAllowedWidthDp(), maxWThisPos));
                } else if ((dragMask & EDGE_LEFT) != 0) {
                    float rightEdge = startX + startWpx;
                    int maxWThisPos = Math.max(minW, (int) Math.floor((rightEdge - marginX) / d));
                    newW = clampInt(startWdp - Math.round(dxPx / d), minW, Math.min(getMaxAllowedWidthDp(), maxWThisPos));
                    newX = rightEdge - dp(newW);
                }

                if ((dragMask & EDGE_BOTTOM) != 0) {
                    int overheadPx = Math.max(0, startHpx - dp(startHdp));
                    int maxHThisPos = Math.max(minH, (int) Math.floor((ph - marginY - startY - overheadPx) / d));
                    newH = clampInt(startHdp + Math.round(dyPx / d), minH, Math.min(getMaxAllowedHeightDp(), maxHThisPos));
                } else if ((dragMask & EDGE_TOP) != 0) {
                    float bottomEdge = startY + startHpx;
                    int overheadPx = Math.max(0, startHpx - dp(startHdp));
                    int maxHThisPos = Math.max(minH, (int) Math.floor((bottomEdge - marginY - overheadPx) / d));
                    newH = clampInt(startHdp - Math.round(dyPx / d), minH, Math.min(getMaxAllowedHeightDp(), maxHThisPos));
                    newY = bottomEdge - (dp(newH) + overheadPx);
                }

                setKeyboardSizeDp(newW, newH, false);
                FloatingFashaKeyboardView.this.setX(newX);
                FloatingFashaKeyboardView.this.setY(newY);
                clampToParent();
                return true;
            }

            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                boolean wasMoved = dragMoved;
                dragMask = 0;
                dragMoved = false;
                if (wasMoved) {
                    clampToParent();
                    saveCurrentSize();
                    saveCurrentPositionFraction();
                }
                return true;
            }
            return false;
        }
    }

    // ─── iOS / Fasha-Styled Canvas Key Grid ───
    private final class FashaMiniGridView extends View {

        private final class KeyCell {
            final String label;
            final RectF rect;
            final boolean isSpecial;
            KeyCell(String label, RectF rect, boolean isSpecial) {
                this.label = label;
                this.rect = rect;
                this.isSpecial = isSpecial;
            }
        }

        private final List<KeyCell> cells = new ArrayList<KeyCell>();
        private final List<KeyCell> emojiCells = new ArrayList<KeyCell>();
        private final List<KeyCell> emojiCatCells = new ArrayList<KeyCell>();
        private final List<KeyCell> emojiBotCells = new ArrayList<KeyCell>();
        private KeyCell spaceCell = null;

        private FkbTheme theme = THEMES[0];
        private boolean arabicMode = false;
        private boolean symbolsMode = false;
        private boolean advSymbolsMode = false;
        private boolean emojiMode = false;
        private boolean numpadMode = false;
        private boolean shiftOnce = false;
        private boolean capsLock = false;
        private long lastShiftTapMs = 0L;

        private int selectedEmojiCat = 0;
        private float emojiScrollY = 0f, maxEmojiScrollY = 0f, emojiRowH = 1f, emojiTopH = 0f, emojiBotH = 0f;
        private boolean isEmojiDrag = false;
        private float touchDownX = 0f, touchDownY = 0f, lastTouchY = 0f;

        private KeyCell pressedCell = null;
        private boolean isSpaceDown = false, isSpaceSwiped = false;
        private float spaceDownX = 0f;

        private KeyCell variationKey = null;
        private List<String> variations = null;
        private final RectF variationRect = new RectF();
        private final List<RectF> variationSlotRects = new ArrayList<RectF>();
        private int selectedVarIdx = -1;

        private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint popupPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path iconPath = new Path();
        private final Rect textBounds = new Rect();
        private final RectF tmpRect = new RectF();
        private final Typeface mediumTf = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface boldTf = Typeface.create("sans-serif-medium", Typeface.BOLD);

        private boolean delHoldActive = false;
        private boolean downCommitted = false;
        private boolean isKbScrolling = false;
        private float kbScrollX = 0f, kbScrollY = 0f, kbScrollLastY = 0f, kbScrollAccY = 0f;
        private float kbScrollAlpha = 0f, kbScrollWheelOffset = 0f;
        private long kbScrollLastSendMs = 0L;
        private final Runnable delRepeatTask = new Runnable() {
            @Override public void run() {
                if (!delHoldActive) return;
                if (listener != null) listener.onKeyAction("backspace");
                uiHandler.postDelayed(this, 15L);
            }
        };

        private final Runnable longPressTask = new Runnable() {
            @Override public void run() {
                if (pressedCell == null) return;
                if ("⌫".equals(pressedCell.label)) {
                    delHoldActive = true;
                    if (listener != null) listener.onKeyAction("backspace");
                    uiHandler.postDelayed(delRepeatTask, 15L);
                    return;
                }
                String lk = pressedCell.label.length() == 1 ? pressedCell.label.toLowerCase() : pressedCell.label;
                List<String> vars = VARIATIONS.get(lk);
                if (vars != null && !vars.isEmpty()) {
                    variationKey = pressedCell;
                    variations = vars;
                    buildVariationRects(pressedCell, vars.size());
                    selectedVarIdx = 0;
                    taptic(FashaMiniGridView.this);
                    invalidate();
                }
            }
        };

        FashaMiniGridView(Context ctx) {
            super(ctx);
            borderPaint.setStyle(Paint.Style.STROKE);
            textPaint.setTextAlign(Paint.Align.CENTER);
            subPaint.setTextAlign(Paint.Align.CENTER);
            iconStrokePaint.setStyle(Paint.Style.STROKE);
            iconStrokePaint.setStrokeCap(Paint.Cap.ROUND);
            iconStrokePaint.setStrokeJoin(Paint.Join.ROUND);
            iconFillPaint.setStyle(Paint.Style.FILL);
        }

        void setTheme(FkbTheme t) {
            this.theme = t;
            invalidate();
        }

        void setArabic(boolean ar) {
            this.arabicMode = ar;
            this.symbolsMode = false;
            this.advSymbolsMode = false;
            this.emojiMode = false;
            this.numpadMode = false;
            if (ar) { shiftOnce = false; capsLock = false; }
            if (getWidth() > 0 && getHeight() > 0) buildLayout(getWidth(), getHeight());
            invalidate();
        }

        boolean isNumpadMode() { return numpadMode; }

        void setNumpadMode(boolean on) {
            if (this.numpadMode == on) return;
            this.numpadMode = on;
            if (on) {
                this.symbolsMode = false;
                this.advSymbolsMode = false;
                this.emojiMode = false;
            }
            if (getWidth() > 0 && getHeight() > 0) buildLayout(getWidth(), getHeight());
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && h > 0) buildLayout(w, h);
        }

        private void buildLayout(int w, int h) {
            cells.clear();
            emojiCells.clear();
            emojiCatCells.clear();
            emojiBotCells.clear();
            spaceCell = null;

            float d = getResources().getDisplayMetrics().density;
            float sideM = 3.5f * d;
            float gapX = 3.2f * d;
            float gapY = 4.4f * d;
            float availW = w - sideM * 2f;

            if (emojiMode) {
                emojiTopH = 28f * d;
                emojiBotH = 34f * d;
                float vpH = Math.max(40f, h - emojiTopH - emojiBotH);
                float cw = (availW - gapX * (EMOJI_CATS.length - 1)) / EMOJI_CATS.length;
                for (int i = 0; i < EMOJI_CATS.length; i++) {
                    float x = sideM + i * (cw + gapX);
                    emojiCatCells.add(new KeyCell(EMOJI_CATS[i], new RectF(x, 2 * d, x + cw, emojiTopH - 2 * d), true));
                }
                String[] bot = new String[] { "ABC", " ", "⌫", "↵" };
                float stdW = (availW - gapX * 9f) / 10f;
                float fW = stdW * 1.45f;
                float spW = Math.max(stdW * 2.5f, availW - gapX * 3f - fW * 3f);
                float bx = sideM;
                float by = h - emojiBotH;
                for (String lbl : bot) {
                    float kw = " ".equals(lbl) ? spW : fW;
                    emojiBotCells.add(new KeyCell(lbl, new RectF(bx, by + 2 * d, bx + kw, h - 3 * d), !" ".equals(lbl)));
                    bx += kw + gapX;
                }
                String[] list = EMOJI_DATA[selectedEmojiCat];
                int cols = 8;
                int rowsCnt = (int) Math.ceil(list.length / (float) cols);
                emojiRowH = Math.max(24f * d, vpH / 3.8f);
                maxEmojiScrollY = Math.max(0f, rowsCnt * emojiRowH - vpH);
                emojiScrollY = clampFloat(emojiScrollY, 0f, maxEmojiScrollY);
                float ew = (availW - gapX * (cols - 1)) / cols;
                for (int i = 0; i < list.length; i++) {
                    int r = i / cols, c = i % cols;
                    float x = sideM + c * (ew + gapX);
                    float y = emojiTopH + r * emojiRowH;
                    emojiCells.add(new KeyCell(list[i], new RectF(x, y + d, x + ew, y + emojiRowH - d), false));
                }
                return;
            }

            if (numpadMode) {
                String[][] numRows = new String[][] {
                    { "1", "2", "3", "⌫" },
                    { "4", "5", "6", "-" },
                    { "7", "8", "9", "+" },
                    { "ABC", "0", ".", "↵" }
                };
                float topM = 5f * d, botM = 9f * d;
                float nGapX = 5.5f * d, nGapY = 5.5f * d;
                float nSide = 6f * d;
                float nAvailW = w - nSide * 2f;
                float nAvailH = Math.max(60f, h - topM - botM - 3f * nGapY);
                float cellW = (nAvailW - 3f * nGapX) / 4f;
                float cellH = nAvailH / 4f;
                for (int r = 0; r < 4; r++) {
                    float yTop = topM + r * (cellH + nGapY);
                    for (int c = 0; c < 4; c++) {
                        String lbl = numRows[r][c];
                        float x = nSide + c * (cellW + nGapX);
                        boolean spec = (c == 3) || "ABC".equals(lbl);
                        cells.add(new KeyCell(lbl, new RectF(x, yTop, x + cellW, yTop + cellH), spec));
                    }
                }
                return;
            }

            String[][] rows;
            if (advSymbolsMode) rows = arabicMode ? AR_ADV_ROWS : EN_ADV_ROWS;
            else if (symbolsMode) rows = arabicMode ? AR_SYM_ROWS : EN_SYM_ROWS;
            else rows = arabicMode ? AR_ROWS : EN_ROWS;

            int rowCount = rows.length;
            boolean hasNum = rowCount == 5 && ("1".equals(rows[0][0]) || "١".equals(rows[0][0]));
            float topM = 3f * d, botM = 9f * d;
            float availH = Math.max(60f, h - topM - botM - (rowCount - 1) * gapY);
            float numWeight = hasNum ? 0.94f : 1.0f;
            float totWeight = hasNum ? (rowCount - 1) + numWeight : rowCount;
            float unitH = availH / totWeight;
            float stdW = (availW - gapX * 9f) / 10f;

            for (int r = 0; r < rowCount; r++) {
                String[] row = rows[r];
                float rowH = (hasNum && r == 0) ? unitH * numWeight : unitH;
                float yTop = hasNum
                        ? (r == 0 ? topM : topM + unitH * numWeight + gapY + (r - 1) * (unitH + gapY))
                        : (topM + r * (unitH + gapY));
                float yBot = yTop + rowH;

                if (r == rowCount - 1) {
                    float funcW = stdW * 1.35f;
                    float punctW = stdW * 1.0f;
                    float nonSp = 0f;
                    for (String lbl : row) {
                        if (!" ".equals(lbl)) {
                            nonSp += ("?123".equals(lbl) || "؟١٢٣".equals(lbl) || "ABC".equals(lbl) || "↵".equals(lbl)) ? funcW : punctW;
                        }
                    }
                    float spW = Math.max(stdW * 2.2f, availW - gapX * (row.length - 1) - nonSp);
                    float x = sideM;
                    for (String lbl : row) {
                        float kw = " ".equals(lbl) ? spW : (("?123".equals(lbl) || "؟١٢٣".equals(lbl) || "ABC".equals(lbl) || "↵".equals(lbl)) ? funcW : punctW);
                        boolean spec = isSpecialLabel(lbl);
                        KeyCell cell = new KeyCell(lbl, new RectF(x, yTop, x + kw, yBot), spec);
                        if (" ".equals(lbl)) spaceCell = cell;
                        cells.add(cell);
                        x += kw + gapX;
                    }
                } else if (!arabicMode && !symbolsMode && !advSymbolsMode) {
                    if (r <= 1) {
                        for (int c = 0; c < row.length; c++) {
                            float x = sideM + c * (stdW + gapX);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + stdW, yBot), false));
                        }
                    } else if (r == 2) {
                        float row2W = 9 * stdW + 8 * gapX;
                        float indent = (availW - row2W) * 0.5f;
                        for (int c = 0; c < row.length; c++) {
                            float x = sideM + indent + c * (stdW + gapX);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + stdW, yBot), false));
                        }
                    } else {
                        float lettersW = 7 * stdW + 6 * gapX;
                        float fnW = (availW - lettersW - 2 * gapX) * 0.5f;
                        float x = sideM;
                        for (int c = 0; c < row.length; c++) {
                            float kw = (c == 0 || c == row.length - 1) ? fnW : stdW;
                            boolean spec = (c == 0 || c == row.length - 1);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + kw, yBot), spec));
                            x += kw + gapX;
                        }
                    }
                } else if (arabicMode && !symbolsMode && !advSymbolsMode) {
                    if (r == 0) {
                        for (int c = 0; c < row.length; c++) {
                            float x = sideM + c * (stdW + gapX);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + stdW, yBot), false));
                        }
                    } else {
                        float arGap = 2.6f * d;
                        float arW = (availW - 10 * arGap) / 11f;
                        for (int c = 0; c < row.length; c++) {
                            float x = sideM + c * (arW + arGap);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + arW, yBot), "⌫".equals(row[c])));
                        }
                    }
                } else {
                    if (r <= 1) {
                        for (int c = 0; c < row.length; c++) {
                            float x = sideM + c * (stdW + gapX);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + stdW, yBot), false));
                        }
                    } else {
                        int midCnt = row.length - 2;
                        float midW = midCnt * stdW + Math.max(0, midCnt - 1) * gapX;
                        float fnW = Math.max(stdW, (availW - midW - 2 * gapX) * 0.5f);
                        float x = sideM;
                        for (int c = 0; c < row.length; c++) {
                            float kw = (c == 0 || c == row.length - 1) ? fnW : stdW;
                            boolean spec = (c == 0 || c == row.length - 1);
                            cells.add(new KeyCell(row[c], new RectF(x, yTop, x + kw, yBot), spec));
                            x += kw + gapX;
                        }
                    }
                }
            }
        }

        private boolean isSpecialLabel(String l) {
            return "⇧".equals(l) || "⌫".equals(l) || "?123".equals(l) || "؟١٢٣".equals(l)
                    || "ABC".equals(l) || "=\\<".equals(l) || "↵".equals(l) || "😊".equals(l);
        }

        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float rad = 9.5f * d;

            if (emojiMode) {
                drawEmojiGrid(c, d, rad);
                return;
            }

            shadowPaint.setColor(theme.light ? 0x22000000 : 0x50000000);
            borderPaint.setStrokeWidth(0.7f * d);
            borderPaint.setColor(theme.light ? 0x16000000 : 0x1CFFFFFF);

            for (KeyCell cell : cells) {
                boolean pressed = (cell == pressedCell) || (cell == spaceCell && isSpaceDown);
                boolean isEnter = "↵".equals(cell.label);
                boolean isShiftActive = "⇧".equals(cell.label) && (shiftOnce || capsLock);

                tmpRect.set(cell.rect.left, cell.rect.top + 1.2f * d, cell.rect.right, cell.rect.bottom + 1.2f * d);
                c.drawRoundRect(tmpRect, rad, rad, shadowPaint);

                if (isEnter) {
                    keyPaint.setColor(pressed ? darkenColor(theme.accent, 0.8f) : theme.accent);
                } else if (isShiftActive) {
                    keyPaint.setColor(theme.accent);
                } else if (pressed) {
                    keyPaint.setColor(theme.pressedBg);
                } else if (cell.isSpecial) {
                    keyPaint.setColor(theme.specialBg);
                } else {
                    keyPaint.setColor(theme.keyBg);
                }
                c.drawRoundRect(cell.rect, rad, rad, keyPaint);
                c.drawRoundRect(cell.rect, rad, rad, borderPaint);

                int ink = (isEnter || isShiftActive) ? theme.accentInk : theme.text;
                if (" ".equals(cell.label)) {
                    String spLabel = arabicMode ? "العربية" : "English";
                    subPaint.setColor(theme.light ? 0xAA1A1C20 : 0xBBFFFFFF);
                    subPaint.setTypeface(mediumTf);
                    subPaint.setTextSize(Math.min(13.5f * d, cell.rect.height() * 0.42f));
                    subPaint.getTextBounds(spLabel, 0, spLabel.length(), textBounds);
                    c.drawText(spLabel, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), subPaint);
                } else if ("⇧".equals(cell.label)) {
                    drawShiftIcon(c, cell.rect, ink, shiftOnce || capsLock, capsLock, d);
                } else if ("⌫".equals(cell.label)) {
                    drawBackspaceIcon(c, cell.rect, ink, d);
                } else if ("↵".equals(cell.label)) {
                    drawReturnIcon(c, cell.rect, ink, d);
                } else {
                    String disp = displayLabel(cell.label);
                    boolean smallFn = disp.length() > 1 && !"لا".equals(disp);
                    float ts = smallFn
                            ? Math.min(16.5f * d, Math.min(cell.rect.height() * 0.44f, cell.rect.width() * 0.34f))
                            : Math.min(28f * d, Math.min(cell.rect.height() * 0.64f, cell.rect.width() * 0.72f));
                    textPaint.setTextSize(ts);
                    textPaint.setTypeface(smallFn ? boldTf : mediumTf);
                    textPaint.setColor(ink);
                    textPaint.getTextBounds(disp, 0, disp.length(), textBounds);
                    c.drawText(disp, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), textPaint);
                }
            }

            // Floating key preview popup (only for non-special single-char keys)
            if (pressedCell != null && variationKey == null && !pressedCell.isSpecial && !" ".equals(pressedCell.label)) {
                String disp = displayLabel(pressedCell.label);
                float pw = Math.max(pressedCell.rect.width() * 1.22f, 32f * d);
                float ph = pressedCell.rect.height() * 1.15f;
                float cx = pressedCell.rect.centerX();
                float top = pressedCell.rect.top - ph - 3f * d;
                tmpRect.set(cx - pw * 0.5f, top, cx + pw * 0.5f, top + ph);
                popupPaint.setColor(theme.light ? Color.WHITE : 0xFF2B2F3C);
                c.drawRoundRect(tmpRect, 10f * d, 10f * d, popupPaint);
                c.drawRoundRect(tmpRect, 10f * d, 10f * d, borderPaint);
                textPaint.setTextSize(Math.min(24f * d, ph * 0.58f));
                textPaint.setTypeface(mediumTf);
                textPaint.setColor(theme.text);
                textPaint.getTextBounds(disp, 0, disp.length(), textBounds);
                c.drawText(disp, tmpRect.centerX(), tmpRect.centerY() - textBounds.exactCenterY(), textPaint);
            }

            // Long-press variation bubble
            if (variationKey != null && variations != null && !variations.isEmpty()) {
                popupPaint.setColor(theme.light ? Color.WHITE : 0xFF252836);
                c.drawRoundRect(variationRect, 11f * d, 11f * d, popupPaint);
                c.drawRoundRect(variationRect, 11f * d, 11f * d, borderPaint);
                for (int i = 0; i < variations.size() && i < variationSlotRects.size(); i++) {
                    RectF sr = variationSlotRects.get(i);
                    if (i == selectedVarIdx) {
                        keyPaint.setColor(theme.accent);
                        c.drawRoundRect(sr, 8f * d, 8f * d, keyPaint);
                    }
                    String v = (shiftOnce || capsLock) ? variations.get(i).toUpperCase() : variations.get(i);
                    textPaint.setTextSize(Math.min(20f * d, sr.height() * 0.56f));
                    textPaint.setTypeface(mediumTf);
                    textPaint.setColor(i == selectedVarIdx ? theme.accentInk : theme.text);
                    textPaint.getTextBounds(v, 0, v.length(), textBounds);
                    c.drawText(v, sr.centerX(), sr.centerY() - textBounds.exactCenterY(), textPaint);
                }
            }

            // Embedded on-finger Scroll Wheel Bar (appears under finger on vertical swipe anywhere on keyboard, melts away on release)
            float targetScrollA = isKbScrolling ? 1f : 0f;
            if (Math.abs(targetScrollA - kbScrollAlpha) > 0.01f) {
                kbScrollAlpha += (targetScrollA - kbScrollAlpha) * (isKbScrolling ? 0.58f : 0.28f);
                if (kbScrollAlpha < 0.02f && !isKbScrolling) kbScrollAlpha = 0f;
                postInvalidateOnAnimation();
            }
            if (kbScrollAlpha > 0.02f) {
                float a = kbScrollAlpha;
                // Ultra-subtle veil so scroll blends seamlessly into the keyboard surface
                popupPaint.setColor(Color.argb(Math.round(42f * a), 6, 7, 12));
                c.drawRoundRect(0f, 0f, getWidth(), getHeight(), 12f * d, 12f * d, popupPaint);

                float barW = 20f * d;
                float barH = Math.min(getHeight() - 22f * d, Math.max(88f * d, getHeight() * 0.76f));
                float barCx = clampFloat(kbScrollX, barW * 0.5f + 10f * d, getWidth() - barW * 0.5f - 10f * d);
                float barTop = (getHeight() - barH) * 0.5f;
                float barBot = barTop + barH;
                tmpRect.set(barCx - barW * 0.5f, barTop, barCx + barW * 0.5f, barBot);

                // Borderless translucent recessed groove melted into keyboard (ZERO stroke/frame!)
                popupPaint.setColor(theme.light
                        ? Color.argb(Math.round(52f * a), 15, 23, 42)
                        : Color.argb(Math.round(118f * a), 12, 14, 22));
                c.drawRoundRect(tmpRect, barW * 0.5f, barW * 0.5f, popupPaint);

                // Soft feathered scroll-wheel ridges fading naturally toward top & bottom edges
                float tickGap = 10f * d;
                float startY = barTop + ((kbScrollWheelOffset % tickGap) + tickGap) % tickGap;
                float barMidY = (barTop + barBot) * 0.5f;
                float halfBarH = Math.max(1f, barH * 0.5f);
                iconStrokePaint.setStrokeWidth(1.3f * d);
                for (float ty = startY; ty <= barBot; ty += tickGap) {
                    float edgeFade = Math.max(0f, 1f - Math.abs(ty - barMidY) / halfBarH);
                    if (edgeFade <= 0.08f) continue;
                    float nearFinger = Math.max(0.22f, 1f - Math.abs(ty - kbScrollY) / (barH * 0.42f));
                    float intensity = edgeFade * nearFinger;
                    iconStrokePaint.setColor(theme.light
                            ? Color.argb(Math.round(110f * intensity * a), 30, 41, 59)
                            : Color.argb(Math.round(135f * intensity * a), 229, 231, 235));
                    float halfTw = (3.0f + 2.6f * nearFinger) * d;
                    c.drawLine(barCx - halfTw, ty, barCx + halfTw, ty, iconStrokePaint);
                }

                // Slim borderless crimson thumb gliding under finger
                float thumbH = 22f * d;
                float thumbCy = clampFloat(kbScrollY, barTop + thumbH * 0.5f + 4f * d, barBot - thumbH * 0.5f - 4f * d);
                tmpRect.set(barCx - 2.2f * d, thumbCy - thumbH * 0.5f, barCx + 2.2f * d, thumbCy + thumbH * 0.5f);
                keyPaint.setColor(Color.argb(Math.round(215f * a), 229, 9, 20));
                c.drawRoundRect(tmpRect, 2.2f * d, 2.2f * d, keyPaint);
            }
        }

        private void drawShiftIcon(Canvas c, RectF r, int ink, boolean active, boolean locked, float d) {
            float sz = Math.min(r.height() * 0.46f, r.width() * 0.44f);
            float cx = r.centerX(), cy = r.centerY() - (locked ? 1.5f * d : 0f);
            float hw = sz * 0.48f, sw = sz * 0.22f, top = cy - sz * 0.46f, mid = cy + sz * 0.04f, bot = cy + sz * 0.42f;
            iconPath.reset();
            iconPath.moveTo(cx, top);
            iconPath.lineTo(cx + hw, mid);
            iconPath.lineTo(cx + sw, mid);
            iconPath.lineTo(cx + sw, bot);
            iconPath.lineTo(cx - sw, bot);
            iconPath.lineTo(cx - sw, mid);
            iconPath.lineTo(cx - hw, mid);
            iconPath.close();
            if (active) {
                iconFillPaint.setColor(ink);
                c.drawPath(iconPath, iconFillPaint);
            } else {
                iconStrokePaint.setColor(ink);
                iconStrokePaint.setStrokeWidth(Math.max(1.8f * d, sz * 0.11f));
                c.drawPath(iconPath, iconStrokePaint);
            }
            if (locked) {
                iconStrokePaint.setColor(ink);
                iconStrokePaint.setStrokeWidth(Math.max(1.8f * d, sz * 0.11f));
                c.drawLine(cx - sw * 1.2f, bot + 3.0f * d, cx + sw * 1.2f, bot + 3.0f * d, iconStrokePaint);
            }
        }

        private void drawBackspaceIcon(Canvas c, RectF r, int ink, float d) {
            float sz = Math.min(r.height() * 0.46f, r.width() * 0.50f);
            float cx = r.centerX(), cy = r.centerY();
            float w = sz * 1.15f, h = sz * 0.78f;
            float l = cx - w * 0.5f, right = cx + w * 0.5f, t = cy - h * 0.5f, b = cy + h * 0.5f;
            float tipX = l + w * 0.26f;
            iconStrokePaint.setColor(ink);
            iconStrokePaint.setStrokeWidth(Math.max(1.8f * d, sz * 0.11f));
            iconPath.reset();
            iconPath.moveTo(l, cy);
            iconPath.lineTo(tipX, t);
            iconPath.lineTo(right, t);
            iconPath.lineTo(right, b);
            iconPath.lineTo(tipX, b);
            iconPath.close();
            c.drawPath(iconPath, iconStrokePaint);
            float xOff = (tipX + right) * 0.5f;
            float xr = h * 0.23f;
            c.drawLine(xOff - xr, cy - xr, xOff + xr, cy + xr, iconStrokePaint);
            c.drawLine(xOff + xr, cy - xr, xOff - xr, cy + xr, iconStrokePaint);
        }

        private void drawReturnIcon(Canvas c, RectF r, int ink, float d) {
            float sz = Math.min(r.height() * 0.44f, r.width() * 0.44f);
            float cx = r.centerX(), cy = r.centerY();
            float armX = cx + sz * 0.42f;
            float topY = cy - sz * 0.34f;
            float botY = cy + sz * 0.18f;
            float tipX = cx - sz * 0.42f;
            float ah = sz * 0.25f;
            iconStrokePaint.setColor(ink);
            iconStrokePaint.setStrokeWidth(Math.max(2.0f * d, sz * 0.12f));
            iconPath.reset();
            iconPath.moveTo(armX, topY);
            iconPath.lineTo(armX, botY);
            iconPath.lineTo(tipX, botY);
            c.drawPath(iconPath, iconStrokePaint);
            iconPath.reset();
            iconPath.moveTo(tipX + ah, botY - ah);
            iconPath.lineTo(tipX, botY);
            iconPath.lineTo(tipX + ah, botY + ah);
            c.drawPath(iconPath, iconStrokePaint);
        }

        private void drawEmojiGrid(Canvas c, float d, float rad) {
            for (int i = 0; i < emojiCatCells.size(); i++) {
                KeyCell cell = emojiCatCells.get(i);
                keyPaint.setColor(i == selectedEmojiCat ? theme.accent : theme.specialBg);
                c.drawRoundRect(cell.rect, rad, rad, keyPaint);
                textPaint.setTextSize(14f * d);
                textPaint.setColor(i == selectedEmojiCat ? theme.accentInk : theme.text);
                textPaint.getTextBounds(cell.label, 0, cell.label.length(), textBounds);
                c.drawText(cell.label, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), textPaint);
            }

            c.save();
            c.clipRect(0f, emojiTopH, getWidth(), getHeight() - emojiBotH);
            textPaint.setTextSize(19f * d);
            for (KeyCell cell : emojiCells) {
                tmpRect.set(cell.rect.left, cell.rect.top - emojiScrollY, cell.rect.right, cell.rect.bottom - emojiScrollY);
                if (tmpRect.bottom < emojiTopH || tmpRect.top > getHeight() - emojiBotH) continue;
                if (cell == pressedCell) {
                    keyPaint.setColor(theme.pressedBg);
                    c.drawRoundRect(tmpRect, rad, rad, keyPaint);
                }
                textPaint.getTextBounds(cell.label, 0, cell.label.length(), textBounds);
                c.drawText(cell.label, tmpRect.centerX(), tmpRect.centerY() - textBounds.exactCenterY(), textPaint);
            }
            c.restore();

            for (KeyCell cell : emojiBotCells) {
                boolean isEnt = "↵".equals(cell.label);
                keyPaint.setColor(isEnt ? theme.accent : (cell == pressedCell ? theme.pressedBg : theme.specialBg));
                c.drawRoundRect(cell.rect, rad, rad, keyPaint);
                int ink = isEnt ? theme.accentInk : theme.text;
                if ("⌫".equals(cell.label)) {
                    drawBackspaceIcon(c, cell.rect, ink, d);
                } else if ("↵".equals(cell.label)) {
                    drawReturnIcon(c, cell.rect, ink, d);
                } else {
                    textPaint.setTextSize(13f * d);
                    textPaint.setTypeface(mediumTf);
                    textPaint.setColor(ink);
                    String lbl = " ".equals(cell.label) ? "Space" : cell.label;
                    textPaint.getTextBounds(lbl, 0, lbl.length(), textBounds);
                    c.drawText(lbl, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), textPaint);
                }
            }
        }

        private String displayLabel(String lbl) {
            if (!arabicMode && !symbolsMode && !advSymbolsMode && lbl.length() == 1 && Character.isLetter(lbl.charAt(0))) {
                return (shiftOnce || capsLock) ? lbl.toUpperCase() : lbl;
            }
            return lbl;
        }

        private void buildVariationRects(KeyCell key, int count) {
            float d = getResources().getDisplayMetrics().density;
            float slotW = Math.max(key.rect.width(), 30f * d);
            float slotH = Math.max(34f * d, key.rect.height() * 1.05f);
            float pad = 4f * d;
            float totW = count * slotW + pad * 2f;
            float left = clampFloat(key.rect.centerX() - totW * 0.5f, 2f * d, Math.max(2f * d, getWidth() - totW - 2f * d));
            float top = Math.max(2f * d, key.rect.top - slotH - 6f * d);
            variationRect.set(left, top, left + totW, top + slotH + pad * 2f);
            variationSlotRects.clear();
            for (int i = 0; i < count; i++) {
                float sl = left + pad + i * slotW;
                variationSlotRects.add(new RectF(sl, top + pad, sl + slotW, top + pad + slotH));
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int act = e.getActionMasked();
            float x = e.getX(), y = e.getY();
            float d = getResources().getDisplayMetrics().density;

            if (emojiMode) {
                return handleEmojiTouch(act, x, y, d);
            }

            if (act == MotionEvent.ACTION_DOWN) {
                touchDownX = x; touchDownY = y;
                isKbScrolling = false;
                kbScrollX = x; kbScrollY = y; kbScrollLastY = y; kbScrollAccY = 0f;
                pressedCell = findCell(x, y);
                isSpaceDown = (pressedCell != null && pressedCell == spaceCell);
                isSpaceSwiped = false;
                spaceDownX = x;
                variationKey = null;
                variations = null;
                delHoldActive = false;
                downCommitted = false;
                if (pressedCell != null) {
                    taptic(this);
                    String lbl = pressedCell.label;
                    if ("⌫".equals(lbl)) {
                        uiHandler.postDelayed(longPressTask, 210L);
                    } else if (!"↵".equals(lbl) && !isSpaceDown && !"⇧".equals(lbl) && !"?123".equals(lbl) && !"؟١٢٣".equals(lbl)
                            && !"=\\<".equals(lbl) && !"ABC".equals(lbl) && !"😊".equals(lbl)) {
                        String lk = lbl.length() == 1 ? lbl.toLowerCase() : lbl;
                        List<String> vars = VARIATIONS.get(lk);
                        if (vars != null && !vars.isEmpty()) {
                            uiHandler.postDelayed(longPressTask, 240L);
                        }
                    } else if (isSpaceDown) {
                        uiHandler.postDelayed(longPressTask, 260L);
                    }
                }
                invalidate();
                return true;
            }

            if (act == MotionEvent.ACTION_POINTER_DOWN) {
                uiHandler.removeCallbacks(longPressTask);
                uiHandler.removeCallbacks(delRepeatTask);
                if (!delHoldActive && !downCommitted && pressedCell != null && variationKey == null && !isSpaceSwiped) {
                    handleKeyTap(pressedCell);
                }
                delHoldActive = false;
                variationKey = null;
                variations = null;
                int pIdx = e.getActionIndex();
                float px = e.getX(pIdx), py = e.getY(pIdx);
                KeyCell pCell = findCell(px, py);
                pressedCell = pCell;
                isSpaceDown = (pCell != null && pCell == spaceCell);
                isSpaceSwiped = false;
                spaceDownX = px;
                downCommitted = false;
                if (pCell != null) {
                    taptic(this);
                    String lbl = pCell.label;
                    if ("⌫".equals(lbl)) {
                        downCommitted = true;
                        if (listener != null) listener.onKeyAction("backspace");
                        uiHandler.postDelayed(longPressTask, 135L);
                    } else if ("↵".equals(lbl)) {
                        downCommitted = true;
                        if (listener != null) listener.onKeyAction("enter");
                    } else if (!isSpaceDown && !"⇧".equals(lbl) && !"?123".equals(lbl) && !"؟١٢٣".equals(lbl)
                            && !"=\\<".equals(lbl) && !"ABC".equals(lbl) && !"😊".equals(lbl)) {
                        downCommitted = true;
                        handleKeyTap(pCell);
                    }
                }
                invalidate();
                return true;
            }

            if (act == MotionEvent.ACTION_MOVE) {
                if (variationKey != null && variations != null) {
                    int best = 0;
                    float bestDist = Float.MAX_VALUE;
                    for (int i = 0; i < variationSlotRects.size(); i++) {
                        float dist = Math.abs(x - variationSlotRects.get(i).centerX());
                        if (dist < bestDist) { bestDist = dist; best = i; }
                    }
                    if (best != selectedVarIdx) {
                        selectedVarIdx = best;
                        taptic(this);
                        invalidate();
                    }
                    return true;
                }
                if (!isKbScrolling && !delHoldActive && !isSpaceSwiped) {
                    float moveDx = x - touchDownX;
                    float moveDy = y - touchDownY;
                    if (Math.abs(moveDy) >= 9f * d && Math.abs(moveDy) > Math.abs(moveDx) * 1.05f) {
                        isKbScrolling = true;
                        pressedCell = null;
                        isSpaceDown = false;
                        uiHandler.removeCallbacks(longPressTask);
                        uiHandler.removeCallbacks(delRepeatTask);
                        kbScrollX = x;
                        kbScrollY = y;
                        kbScrollLastY = y;
                        kbScrollAccY = moveDy;
                        kbScrollWheelOffset += moveDy;
                        kbScrollLastSendMs = SystemClock.uptimeMillis();
                        int initDv = Math.round((kbScrollAccY / d) * 7.8f);
                        if (Math.abs(initDv) >= 2 && listener != null) {
                            initDv = Math.max(-220, Math.min(220, initDv));
                            kbScrollAccY -= (initDv / 7.8f) * d;
                            listener.onScroll(initDv);
                        }
                        taptic(this);
                        invalidate();
                        return true;
                    }
                }
                if (isKbScrolling) {
                    float stepDy = y - kbScrollLastY;
                    kbScrollLastY = y;
                    kbScrollY = y;
                    kbScrollAccY += stepDy;
                    kbScrollWheelOffset += stepDy;
                    long nowMs = SystemClock.uptimeMillis();
                    if (nowMs - kbScrollLastSendMs >= 6L) {
                        int dv = Math.round((kbScrollAccY / d) * 7.8f);
                        if (Math.abs(dv) >= 2) {
                            dv = Math.max(-220, Math.min(220, dv));
                            kbScrollAccY -= (dv / 7.8f) * d;
                            kbScrollLastSendMs = nowMs;
                            if (listener != null) listener.onScroll(dv);
                        }
                    }
                    invalidate();
                    return true;
                }
                if (isSpaceDown && Math.abs(x - spaceDownX) > 26f * d) {
                    isSpaceSwiped = true;
                    uiHandler.removeCallbacks(longPressTask);
                }
                return true;
            }

            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                uiHandler.removeCallbacks(longPressTask);
                uiHandler.removeCallbacks(delRepeatTask);
                boolean wasDelHold = delHoldActive;
                delHoldActive = false;

                if (isKbScrolling) {
                    int remDv = Math.round((kbScrollAccY / d) * 7.8f);
                    if (Math.abs(remDv) >= 2 && listener != null) {
                        listener.onScroll(Math.max(-220, Math.min(220, remDv)));
                    }
                    kbScrollAccY = 0f;
                    isKbScrolling = false;
                    pressedCell = null;
                    isSpaceDown = false;
                    isSpaceSwiped = false;
                    invalidate();
                    return true;
                }

                if (act == MotionEvent.ACTION_UP) {
                    if (variationKey != null && variations != null && selectedVarIdx >= 0 && selectedVarIdx < variations.size()) {
                        String chosen = variations.get(selectedVarIdx);
                        if ((shiftOnce || capsLock) && !arabicMode) chosen = chosen.toUpperCase();
                        commitTextDirect(chosen);
                        if (shiftOnce && !capsLock) shiftOnce = false;
                    } else if (isSpaceDown && isSpaceSwiped) {
                        setArabic(!arabicMode);
                    } else if (!wasDelHold && !downCommitted && pressedCell != null) {
                        handleKeyTap(pressedCell);
                    }
                }

                pressedCell = null;
                isSpaceDown = false;
                isSpaceSwiped = false;
                variationKey = null;
                variations = null;
                invalidate();
                return true;
            }
            return false;
        }

        private boolean handleEmojiTouch(int act, float x, float y, float d) {
            if (act == MotionEvent.ACTION_DOWN) {
                touchDownX = x; touchDownY = y; lastTouchY = y;
                isEmojiDrag = false;
                pressedCell = null;
                if (y < emojiTopH) {
                    for (int i = 0; i < emojiCatCells.size(); i++) {
                        if (emojiCatCells.get(i).rect.contains(x, y)) {
                            selectedEmojiCat = i;
                            emojiScrollY = 0f;
                            taptic(this);
                            buildLayout(getWidth(), getHeight());
                            invalidate();
                            return true;
                        }
                    }
                } else if (y > getHeight() - emojiBotH) {
                    for (KeyCell bc : emojiBotCells) {
                        if (bc.rect.contains(x, y)) { pressedCell = bc; break; }
                    }
                } else {
                    for (KeyCell ec : emojiCells) {
                        tmpRect.set(ec.rect.left, ec.rect.top - emojiScrollY, ec.rect.right, ec.rect.bottom - emojiScrollY);
                        if (tmpRect.contains(x, y)) { pressedCell = ec; break; }
                    }
                }
                invalidate();
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (y >= emojiTopH && y <= getHeight() - emojiBotH && Math.abs(y - touchDownY) > 6f * d) {
                    isEmojiDrag = true;
                    pressedCell = null;
                    emojiScrollY = clampFloat(emojiScrollY - (y - lastTouchY), 0f, maxEmojiScrollY);
                    invalidate();
                }
                lastTouchY = y;
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                if (!isEmojiDrag && pressedCell != null) {
                    taptic(this);
                    String l = pressedCell.label;
                    if ("ABC".equals(l)) {
                        emojiMode = false;
                        buildLayout(getWidth(), getHeight());
                    } else if ("⌫".equals(l)) {
                        if (listener != null) listener.onKeyAction("backspace");
                    } else if ("↵".equals(l)) {
                        if (listener != null) listener.onKeyAction("enter");
                    } else if (" ".equals(l)) {
                        commitTextDirect(" ");
                    } else {
                        commitTextDirect(l);
                    }
                }
                pressedCell = null;
                isEmojiDrag = false;
                invalidate();
                return true;
            }
            pressedCell = null;
            isEmojiDrag = false;
            invalidate();
            return true;
        }

        private void handleKeyTap(KeyCell cell) {
            String l = cell.label;
            if ("⇧".equals(l)) {
                long now = SystemClock.uptimeMillis();
                if (now - lastShiftTapMs < 320L) {
                    capsLock = !capsLock;
                    shiftOnce = false;
                } else if (capsLock) {
                    capsLock = false;
                    shiftOnce = false;
                } else {
                    shiftOnce = !shiftOnce;
                }
                lastShiftTapMs = now;
                return;
            }
            if ("⌫".equals(l)) {
                if (listener != null) listener.onKeyAction("backspace");
                return;
            }
            if ("↵".equals(l)) {
                if (listener != null) listener.onKeyAction("enter");
                return;
            }
            if ("?123".equals(l) || "؟١٢٣".equals(l)) {
                symbolsMode = true;
                advSymbolsMode = false;
                buildLayout(getWidth(), getHeight());
                return;
            }
            if ("=\\<".equals(l)) {
                advSymbolsMode = true;
                symbolsMode = false;
                buildLayout(getWidth(), getHeight());
                return;
            }
            if ("ABC".equals(l)) {
                symbolsMode = false;
                advSymbolsMode = false;
                emojiMode = false;
                if (numpadMode) {
                    FloatingFashaKeyboardView.this.setNumpadMode(false);
                    return;
                }
                buildLayout(getWidth(), getHeight());
                return;
            }
            if ("😊".equals(l)) {
                emojiMode = true;
                buildLayout(getWidth(), getHeight());
                return;
            }
            String out = displayLabel(l);
            commitTextDirect(out);
            if (shiftOnce && !capsLock && out.length() == 1 && Character.isLetter(out.charAt(0))) {
                shiftOnce = false;
            }
        }

        private KeyCell findCell(float x, float y) {
            float d = getResources().getDisplayMetrics().density;
            for (KeyCell c : cells) {
                if (c.rect.contains(x, y)) return c;
            }
            if (spaceCell != null
                    && x >= spaceCell.rect.left - 6f * d && x <= spaceCell.rect.right + 6f * d
                    && y >= spaceCell.rect.top - 4f * d && y <= spaceCell.rect.bottom + 14f * d) {
                return spaceCell;
            }
            KeyCell nearest = null;
            float bestDistSq = (9f * d) * (9f * d);
            for (KeyCell c : cells) {
                float cx = Math.max(c.rect.left, Math.min(x, c.rect.right));
                float cy = Math.max(c.rect.top, Math.min(y, c.rect.bottom));
                float dx = x - cx;
                float dy = y - cy;
                float distSq = dx * dx + dy * dy;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    nearest = c;
                }
            }
            return nearest;
        }
    }

    private static int darkenColor(int c, float f) {
        int a = Color.alpha(c);
        int r = Math.max(0, Math.min(255, Math.round(Color.red(c) * f)));
        int g = Math.max(0, Math.min(255, Math.round(Color.green(c) * f)));
        int b = Math.max(0, Math.min(255, Math.round(Color.blue(c) * f)));
        return Color.argb(a, r, g, b);
    }

    private static final String[][] EN_ROWS = new String[][] {
        { "1", "2", "3", "4", "5", "6", "7", "8", "9", "0" },
        { "q", "w", "e", "r", "t", "y", "u", "i", "o", "p" },
        { "a", "s", "d", "f", "g", "h", "j", "k", "l" },
        { "⇧", "z", "x", "c", "v", "b", "n", "m", "⌫" },
        { "?123", ",", "😊", " ", ".", "↵" }
    };

    private static final String[][] AR_ROWS = new String[][] {
        { "١", "٢", "٣", "٤", "٥", "٦", "٧", "٨", "٩", "٠" },
        { "ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج" },
        { "ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م", "ك", "ط" },
        { "ذ", "ء", "ؤ", "ر", "ى", "ة", "و", "ز", "ظ", "د", "⌫" },
        { "؟١٢٣", "،", "😊", " ", ".", "↵" }
    };

    private static final String[][] EN_SYM_ROWS = new String[][] {
        { "1", "2", "3", "4", "5", "6", "7", "8", "9", "0" },
        { "@", "#", "$", "_", "&", "-", "+", "(", ")", "/" },
        { "=\\<", "*", "\"", "'", ":", ";", "!", "?", "⌫" },
        { "ABC", ",", "😊", " ", ".", "↵" }
    };

    private static final String[][] EN_ADV_ROWS = new String[][] {
        { "~", "`", "|", "•", "√", "π", "÷", "×", "¶", "∆" },
        { "£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\" },
        { "?123", "%", "©", "®", "™", "✓", "[", "]", "⌫" },
        { "ABC", "<", "😊", " ", ">", "↵" }
    };

    private static final String[][] AR_SYM_ROWS = new String[][] {
        { "١", "٢", "٣", "٤", "٥", "٦", "٧", "٨", "٩", "٠" },
        { "@", "#", "$", "_", "&", "-", "+", "(", ")", "/" },
        { "=\\<", "*", "\"", "'", ":", "؛", "!", "؟", "⌫" },
        { "ABC", "،", "😊", " ", ".", "↵" }
    };

    private static final String[][] AR_ADV_ROWS = new String[][] {
        { "~", "`", "|", "•", "√", "π", "÷", "×", "¶", "∆" },
        { "£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\" },
        { "؟١٢٣", "%", "©", "®", "™", "✓", "[", "]", "⌫" },
        { "ABC", "<", "😊", " ", ">", "↵" }
    };

    private static final String[] EMOJI_CATS = new String[] { "😀", "👋", "🐶", "🍔", "⚽", "🚗", "💡", "❤️" };

    private static final String[][] EMOJI_DATA = new String[][] {
        { "😀", "😃", "😄", "😁", "😅", "😂", "🤣", "😊", "😇", "🙂", "😉", "😍", "🥰", "😘", "😋", "😎", "🤩", "🥳", "😏", "😒", "😔", "😢", "😭", "😤", "😡", "🤯", "😱", "🤔", "🤫", "😴", "🤮", "💯" },
        { "👋", "🤚", "✋", "👌", "🤏", "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "👍", "👎", "✊", "👊", "👏", "🙌", "🤝", "🙏", "💪", "👀" },
        { "🐶", "🐱", "🐭", "🐰", "🦊", "🐻", "🐼", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🦆", "🦅", "🦉", "🐝", "🦋", "🌸", "🌹", "🌞", "🌙", "🔥" },
        { "🍏", "🍎", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓", "🍒", "🍑", "🥭", "🍍", "🍅", "🥑", "🍔", "🍟", "🍕", "🌭", "🌮", "🍿", "🍩", "🍪", "🎂", "☕" },
        { "⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🎱", "🏓", "🏸", "🥊", "🏆", "🥇", "🥈", "🥉", "🎯", "🎮", "🎲", "🎹", "🎸", "🎧", "🎬", "🎤", "🎨", "🎭" },
        { "🚗", "🚕", "🚙", "🚌", "🏎️", "🚓", "🚑", "🚒", "🚚", "🚲", "🛵", "🏍️", "✈️", "🚀", "🛸", "⛵", "🚢", "🏠", "🏢", "🕌", "⛽", "🚦", "🗺️", "🗽" },
        { "📱", "💻", "🖥️", "⌨️", "🖱️", "📷", "🎥", "📺", "🔋", "🔌", "💡", "🔦", "💰", "💳", "💎", "🔧", "🔨", "⚙️", "🔒", "🔑", "📌", "📝", "📅", "⏰" },
        { "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "❣️", "💕", "💞", "💓", "💗", "💖", "💘", "💝", "✨", "⭐", "⚡", "💥", "✅", "❌", "⚠️" }
    };

    private static final Map<String, List<String>> VARIATIONS = new HashMap<String, List<String>>();
    static {
        VARIATIONS.put("1", Arrays.asList("1", "١", "¹", "½", "¼"));
        VARIATIONS.put("2", Arrays.asList("2", "٢", "²", "⅔"));
        VARIATIONS.put("3", Arrays.asList("3", "٣", "³", "¾"));
        VARIATIONS.put("4", Arrays.asList("4", "٤", "⁴"));
        VARIATIONS.put("5", Arrays.asList("5", "٥", "⁵"));
        VARIATIONS.put("6", Arrays.asList("6", "٦", "⁶"));
        VARIATIONS.put("7", Arrays.asList("7", "٧", "⁷"));
        VARIATIONS.put("8", Arrays.asList("8", "٨", "⁸"));
        VARIATIONS.put("9", Arrays.asList("9", "٩", "⁹"));
        VARIATIONS.put("0", Arrays.asList("0", "٠", "°", "‰"));
        VARIATIONS.put("١", Arrays.asList("١", "1", "½"));
        VARIATIONS.put("٢", Arrays.asList("٢", "2", "²"));
        VARIATIONS.put("٣", Arrays.asList("٣", "3", "³"));
        VARIATIONS.put("٤", Arrays.asList("٤", "4"));
        VARIATIONS.put("٥", Arrays.asList("٥", "5"));
        VARIATIONS.put("٦", Arrays.asList("٦", "6"));
        VARIATIONS.put("٧", Arrays.asList("٧", "7"));
        VARIATIONS.put("٨", Arrays.asList("٨", "8"));
        VARIATIONS.put("٩", Arrays.asList("٩", "9"));
        VARIATIONS.put("٠", Arrays.asList("٠", "0", "°"));
        VARIATIONS.put("ا", Arrays.asList("ا", "أ", "إ", "آ", "ء", "ٱ"));
        VARIATIONS.put("ل", Arrays.asList("ل", "لا", "لأ", "لإ", "لآ"));
        VARIATIONS.put("ه", Arrays.asList("ه", "ة", "هـ"));
        VARIATIONS.put("ي", Arrays.asList("ي", "ى", "ئ"));
        VARIATIONS.put("ى", Arrays.asList("ى", "ي", "ئ"));
        VARIATIONS.put("ة", Arrays.asList("ة", "ه", "ت"));
        VARIATIONS.put("و", Arrays.asList("و", "ؤ"));
        VARIATIONS.put("ء", Arrays.asList("ء", "ئ", "ؤ", "أ", "إ"));
        VARIATIONS.put(".", Arrays.asList("?", "؟", "!", "…", "."));
        VARIATIONS.put(",", Arrays.asList(",", "!", "،", "؛", "?"));
        VARIATIONS.put("،", Arrays.asList("،", "؟", ",", "؛", "!"));
        VARIATIONS.put("?", Arrays.asList("?", "؟", "¿"));
        VARIATIONS.put("؟", Arrays.asList("؟", "?", "¿"));
    }

    @Override
    protected void onDetachedFromWindow() {
        navPadGrid.cancelRepeat();
        uiHandler.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }
}
