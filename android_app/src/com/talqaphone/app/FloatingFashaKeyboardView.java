package com.talqaphone.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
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
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Standalone, compact, draggable & resizable one-handed floating keyboard styled after
 * FashaKeyboard (AMOLED/Dark/Neon/Ocean/Light themes, EN/AR, Egyptian Franko, Symbols,
 * Emoji grid, PC Ctrl/Alt/Arrows strip, key preview & long-press variations).
 */
public class FloatingFashaKeyboardView extends FrameLayout {

    public interface Listener {
        void onCommitText(String text);
        void onKeyAction(String namedKey);
        void onToggleStickyMod(String modName);
        boolean isStickyModActive(String modName);
        void onCloseRequested();
    }

    private static final String PREFS = "talqa_fkb_prefs";
    private static final String KEY_THEME = "fkb_theme";
    private static final String KEY_WIDTH_DP = "fkb_width_dp";
    private static final String KEY_HEIGHT_DP = "fkb_height_dp";
    private static final String KEY_POS_X_FRAC = "fkb_pos_x_frac";
    private static final String KEY_POS_Y_FRAC = "fkb_pos_y_frac";
    private static final String KEY_LANG_AR = "fkb_lang_ar";
    private static final String KEY_FRANKO = "fkb_franko";

    private static final int MIN_WIDTH_DP = 230;
    private static final int MAX_WIDTH_DP = 540;
    private static final int MIN_HEIGHT_DP = 165;
    private static final int MAX_HEIGHT_DP = 340;
    private static final int DEFAULT_WIDTH_DP = 286;
    private static final int DEFAULT_HEIGHT_DP = 204;

    private static final class FkbTheme {
        final String name;
        final int bg;
        final int keyBg;
        final int specialBg;
        final int pressedBg;
        final int text;
        final int accent;
        final int toolbarBg;
        final boolean light;

        FkbTheme(String name, int bg, int keyBg, int specialBg, int pressedBg, int text, int accent, int toolbarBg, boolean light) {
            this.name = name;
            this.bg = bg;
            this.keyBg = keyBg;
            this.specialBg = specialBg;
            this.pressedBg = pressedBg;
            this.text = text;
            this.accent = accent;
            this.toolbarBg = toolbarBg;
            this.light = light;
        }
    }

    private static final FkbTheme[] THEMES = new FkbTheme[] {
        new FkbTheme("AMOLED", 0xF2000000, 0xFF2D2E33, 0xFF1D1E22, 0xFF4F525C, 0xFFFFFFFF, 0xFF6C63FF, 0xFF0C0C0E, false),
        new FkbTheme("Dark",   0xF21B1C1F, 0xFF42454A, 0xFF2E3136, 0xFF5B7A63, 0xFFF5F6FA, 0xFF6C63FF, 0xFF23252A, false),
        new FkbTheme("Neon",   0xF20B0E17, 0xFF1F2437, 0xFF151929, 0xFF475569, 0xFFE5E9F4, 0xFF6C63FF, 0xFF101422, false),
        new FkbTheme("Ocean",  0xF20B172E, 0xFF30558E, 0xFF223E69, 0xFF38BDF8, 0xFFFFFFFF, 0xFF38BDF8, 0xFF10203D, false),
        new FkbTheme("Light",  0xF5E5E9F0, 0xFFFFFFFF, 0xFFD3DAE4, 0xFFBAC7D9, 0xFF1F2329, 0xFF475569, 0xFFF2F4F8, true)
    };

    private final Listener listener;
    private final SharedPreferences prefs;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private int themeIdx = 0;
    private int kbWidthDp = DEFAULT_WIDTH_DP;
    private int kbHeightDp = DEFAULT_HEIGHT_DP;
    private float posXFrac = 0.94f;
    private float posYFrac = 0.92f;
    private boolean hasPositioned = false;

    private boolean isArabic = false;
    private boolean frankoOn = false;
    private boolean pcStripOpen = false;
    private boolean resizeBarOpen = false;

    private final LinearLayout cardRoot;
    private final LinearLayout toolbarRow;
    private final View dragGripPill;
    private final TextView langBtn;
    private final TextView frankoBtn;
    private final TextView pcKeysBtn;
    private final TextView themeBtn;
    private final TextView resizeBtn;
    private final TextView closeBtn;

    private final HorizontalScrollView pcStripScroll;
    private final LinearLayout pcStripRow;
    private final List<TextView> pcModChips = new ArrayList<TextView>();
    private final List<String> pcModNames = new ArrayList<String>();

    private final LinearLayout frankoQuickRow;
    private final LinearLayout resizeBarRow;
    private TextView resizeWLabel;
    private TextView resizeHLabel;

    private final FashaMiniGridView keyGrid;
    private final CornerResizeHandle cornerHandle;

    private float dragStartRawX, dragStartRawY, dragStartX, dragStartY;
    private boolean isDraggingCard = false;

    public FloatingFashaKeyboardView(Context ctx, Listener listener) {
        super(ctx);
        this.listener = listener;
        this.prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        setClipChildren(false);
        setClipToPadding(false);

        themeIdx = Math.max(0, Math.min(THEMES.length - 1, prefs.getInt(KEY_THEME, 0)));
        kbWidthDp = clampInt(prefs.getInt(KEY_WIDTH_DP, DEFAULT_WIDTH_DP), MIN_WIDTH_DP, MAX_WIDTH_DP);
        kbHeightDp = clampInt(prefs.getInt(KEY_HEIGHT_DP, DEFAULT_HEIGHT_DP), MIN_HEIGHT_DP, MAX_HEIGHT_DP);
        posXFrac = clampFloat(prefs.getFloat(KEY_POS_X_FRAC, 0.94f), 0f, 1f);
        posYFrac = clampFloat(prefs.getFloat(KEY_POS_Y_FRAC, 0.92f), 0f, 1f);
        isArabic = prefs.getBoolean(KEY_LANG_AR, false);
        frankoOn = prefs.getBoolean(KEY_FRANKO, false);

        cardRoot = new LinearLayout(ctx);
        cardRoot.setOrientation(LinearLayout.VERTICAL);
        cardRoot.setClipChildren(false);
        cardRoot.setClipToPadding(false);
        if (Build.VERSION.SDK_INT >= 21) cardRoot.setElevation(dp(22));
        addView(cardRoot, new LayoutParams(dp(kbWidthDp), ViewGroup.LayoutParams.WRAP_CONTENT));

        // ─── 1. Compact Toolbar + Drag Bar ───
        toolbarRow = new LinearLayout(ctx);
        toolbarRow.setOrientation(LinearLayout.HORIZONTAL);
        toolbarRow.setGravity(Gravity.CENTER_VERTICAL);
        toolbarRow.setPadding(dp(6), dp(4), dp(6), dp(3));

        langBtn = makeToolPill(isArabic ? "ع" : "EN", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setArabic(!isArabic);
            }
        });
        toolbarRow.addView(langBtn, pillLp(4));

        frankoBtn = makeToolPill("3r", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                frankoOn = !frankoOn;
                prefs.edit().putBoolean(KEY_FRANKO, frankoOn).apply();
                updateToolbarStates();
                keyGrid.invalidate();
            }
        });
        toolbarRow.addView(frankoBtn, pillLp(4));

        pcKeysBtn = makeToolPill("⌘", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                pcStripOpen = !pcStripOpen;
                pcStripScroll.setVisibility(pcStripOpen ? VISIBLE : GONE);
                updateToolbarStates();
                postClamp();
            }
        });
        toolbarRow.addView(pcKeysBtn, pillLp(4));

        // Center Drag Handle
        FrameLayout dragArea = new FrameLayout(ctx);
        dragGripPill = new View(ctx);
        dragArea.addView(dragGripPill, new FrameLayout.LayoutParams(dp(34), dp(4), Gravity.CENTER));
        dragArea.setOnTouchListener(cardDragTouchListener);
        toolbarRow.addView(dragArea, new LinearLayout.LayoutParams(0, dp(28), 1f));

        themeBtn = makeToolPill("◐", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                themeIdx = (themeIdx + 1) % THEMES.length;
                prefs.edit().putInt(KEY_THEME, themeIdx).apply();
                applyTheme();
            }
        });
        toolbarRow.addView(themeBtn, pillLp(4));

        resizeBtn = makeToolPill("⤢", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                resizeBarOpen = !resizeBarOpen;
                resizeBarRow.setVisibility(resizeBarOpen ? VISIBLE : GONE);
                updateToolbarStates();
                postClamp();
            }
        });
        toolbarRow.addView(resizeBtn, pillLp(4));

        closeBtn = makeToolPill("✕", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                if (FloatingFashaKeyboardView.this.listener != null) {
                    FloatingFashaKeyboardView.this.listener.onCloseRequested();
                }
            }
        });
        toolbarRow.addView(closeBtn, pillLp(0));

        cardRoot.addView(toolbarRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        // ─── 2. Optional Franko Quick Arabizi Strip ───
        frankoQuickRow = new LinearLayout(ctx);
        frankoQuickRow.setOrientation(LinearLayout.HORIZONTAL);
        frankoQuickRow.setGravity(Gravity.CENTER);
        frankoQuickRow.setPadding(dp(6), dp(2), dp(6), dp(2));
        final String[] frankoChips = new String[] { "2", "3", "5", "7", "8", "sh", "kh", "gh" };
        for (int i = 0; i < frankoChips.length; i++) {
            final String fc = frankoChips[i];
            TextView tv = makeStripChip(fc, new OnClickListener() {
                @Override public void onClick(View v) {
                    taptic(v);
                    commitTextDirect(fc);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(24), 1f);
            if (i < frankoChips.length - 1) lp.setMarginEnd(dp(3));
            frankoQuickRow.addView(tv, lp);
        }
        frankoQuickRow.setVisibility(frankoOn ? VISIBLE : GONE);
        cardRoot.addView(frankoQuickRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ─── 3. Optional PC Special Keys Strip ───
        pcStripScroll = new HorizontalScrollView(ctx);
        pcStripScroll.setHorizontalScrollBarEnabled(false);
        pcStripRow = new LinearLayout(ctx);
        pcStripRow.setOrientation(LinearLayout.HORIZONTAL);
        pcStripRow.setGravity(Gravity.CENTER_VERTICAL);
        pcStripRow.setPadding(dp(6), dp(2), dp(6), dp(3));
        pcStripScroll.addView(pcStripRow);
        buildPcKeysStrip();
        pcStripScroll.setVisibility(GONE);
        cardRoot.addView(pcStripScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ─── 4. Optional Inline Resize Controls (for phone vs tablet) ───
        resizeBarRow = buildResizeBar(ctx);
        resizeBarRow.setVisibility(GONE);
        cardRoot.addView(resizeBarRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ─── 5. Fasha-styled Key Grid ───
        keyGrid = new FashaMiniGridView(ctx);
        keyGrid.setArabic(isArabic);
        cardRoot.addView(keyGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(kbHeightDp)));

        // ─── 6. Bottom-Right Corner Drag-Resize Grip ───
        cornerHandle = new CornerResizeHandle(ctx);
        LayoutParams chLp = new LayoutParams(dp(20), dp(20), Gravity.BOTTOM | Gravity.RIGHT);
        addView(cornerHandle, chLp);

        applyTheme();
        updateToolbarStates();
    }

    private LinearLayout.LayoutParams pillLp(int endDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(24));
        if (endDp > 0) lp.setMarginEnd(dp(endDp));
        return lp;
    }

    private TextView makeToolPill(String label, OnClickListener click) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setOnClickListener(click);
        return tv;
    }

    private TextView makeStripChip(String label, OnClickListener click) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(10.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(7), 0, dp(7), 0);
        tv.setOnClickListener(click);
        return tv;
    }

    private void buildPcKeysStrip() {
        pcStripRow.removeAllViews();
        pcModChips.clear();
        pcModNames.clear();

        String[][] items = new String[][] {
            { "Ctrl", "mod:ctrl" },
            { "Alt", "mod:alt" },
            { "Esc", "key:esc" },
            { "Tab", "key:tab" },
            { "←", "key:left" },
            { "↑", "key:up" },
            { "↓", "key:down" },
            { "→", "key:right" },
            { "Del", "key:delete" },
            { "Copy", "key:copy" },
            { "Paste", "key:paste" },
            { "Undo", "key:undo" }
        };

        for (int i = 0; i < items.length; i++) {
            final String label = items[i][0];
            final String cmd = items[i][1];
            TextView chip = makeStripChip(label, new OnClickListener() {
                @Override public void onClick(View v) {
                    taptic(v);
                    if (cmd.startsWith("mod:")) {
                        String m = cmd.substring(4);
                        if (listener != null) listener.onToggleStickyMod(m);
                        refreshModifierStates();
                    } else if (cmd.startsWith("key:")) {
                        String k = cmd.substring(4);
                        if (listener != null) listener.onKeyAction(k);
                    }
                }
            });
            if (cmd.startsWith("mod:")) {
                pcModChips.add(chip);
                pcModNames.add(cmd.substring(4));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(24));
            if (i < items.length - 1) lp.setMarginEnd(dp(4));
            pcStripRow.addView(chip, lp);
        }
    }

    private LinearLayout buildResizeBar(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(3), dp(6), dp(4));

        TextView wMinus = makeToolPill("W−", new OnClickListener() {
            @Override public void onClick(View v) { taptic(v); adjustSize(-18, 0); }
        });
        resizeWLabel = new TextView(ctx);
        resizeWLabel.setTextSize(10f);
        resizeWLabel.setTypeface(Typeface.DEFAULT_BOLD);
        resizeWLabel.setGravity(Gravity.CENTER);
        TextView wPlus = makeToolPill("W+", new OnClickListener() {
            @Override public void onClick(View v) { taptic(v); adjustSize(18, 0); }
        });

        TextView hMinus = makeToolPill("H−", new OnClickListener() {
            @Override public void onClick(View v) { taptic(v); adjustSize(0, -14); }
        });
        resizeHLabel = new TextView(ctx);
        resizeHLabel.setTextSize(10f);
        resizeHLabel.setTypeface(Typeface.DEFAULT_BOLD);
        resizeHLabel.setGravity(Gravity.CENTER);
        TextView hPlus = makeToolPill("H+", new OnClickListener() {
            @Override public void onClick(View v) { taptic(v); adjustSize(0, 14); }
        });

        TextView resetBtn = makeToolPill("↺", new OnClickListener() {
            @Override public void onClick(View v) {
                taptic(v);
                setKeyboardSizeDp(DEFAULT_WIDTH_DP, DEFAULT_HEIGHT_DP);
            }
        });

        row.addView(wMinus, new LinearLayout.LayoutParams(dp(28), dp(24)));
        row.addView(resizeWLabel, new LinearLayout.LayoutParams(0, dp(24), 1f));
        row.addView(wPlus, new LinearLayout.LayoutParams(dp(28), dp(24)));

        View div = new View(ctx);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(6), dp(1));
        row.addView(div, dlp);

        row.addView(hMinus, new LinearLayout.LayoutParams(dp(28), dp(24)));
        row.addView(resizeHLabel, new LinearLayout.LayoutParams(0, dp(24), 1f));
        row.addView(hPlus, new LinearLayout.LayoutParams(dp(28), dp(24)));
        row.addView(resetBtn, new LinearLayout.LayoutParams(dp(26), dp(24)));

        updateResizeLabels();
        return row;
    }

    private void adjustSize(int dw, int dh) {
        setKeyboardSizeDp(kbWidthDp + dw, kbHeightDp + dh);
    }

    private void setKeyboardSizeDp(int newW, int newH) {
        kbWidthDp = clampInt(newW, MIN_WIDTH_DP, MAX_WIDTH_DP);
        kbHeightDp = clampInt(newH, MIN_HEIGHT_DP, MAX_HEIGHT_DP);
        prefs.edit().putInt(KEY_WIDTH_DP, kbWidthDp).putInt(KEY_HEIGHT_DP, kbHeightDp).apply();

        ViewGroup.LayoutParams rlp = cardRoot.getLayoutParams();
        if (rlp != null) {
            rlp.width = dp(kbWidthDp);
            cardRoot.setLayoutParams(rlp);
        }
        ViewGroup.LayoutParams glp = keyGrid.getLayoutParams();
        if (glp != null) {
            glp.height = dp(kbHeightDp);
            keyGrid.setLayoutParams(glp);
        }
        updateResizeLabels();
        postClamp();
    }

    private void updateResizeLabels() {
        if (resizeWLabel != null) resizeWLabel.setText(kbWidthDp + "");
        if (resizeHLabel != null) resizeHLabel.setText(kbHeightDp + "");
    }

    private void setArabic(boolean ar) {
        isArabic = ar;
        prefs.edit().putBoolean(KEY_LANG_AR, isArabic).apply();
        keyGrid.setArabic(isArabic);
        updateToolbarStates();
    }

    private void applyTheme() {
        FkbTheme t = THEMES[themeIdx];
        int strokeCol = t.light ? 0x28000000 : 0x33FFFFFF;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.bg);
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(1)), strokeCol);
        cardRoot.setBackground(bg);

        dragGripPill.setBackground(makePillBg(t.light ? 0x44000000 : 0x44FFFFFF, 99));
        if (resizeWLabel != null) resizeWLabel.setTextColor(t.text);
        if (resizeHLabel != null) resizeHLabel.setTextColor(t.text);

        keyGrid.setTheme(t);
        cornerHandle.setColor(t.light ? 0x66000000 : 0x66FFFFFF);
        updateToolbarStates();
        refreshModifierStates();
    }

    private void updateToolbarStates() {
        FkbTheme t = THEMES[themeIdx];
        langBtn.setText(isArabic ? "ع" : "EN");
        styleToolPill(langBtn, false, t);
        styleToolPill(frankoBtn, frankoOn, t);
        styleToolPill(pcKeysBtn, pcStripOpen, t);
        styleToolPill(themeBtn, false, t);
        styleToolPill(resizeBtn, resizeBarOpen, t);
        styleToolPill(closeBtn, false, t);
        frankoQuickRow.setVisibility(frankoOn ? VISIBLE : GONE);

        for (int i = 0; i < frankoQuickRow.getChildCount(); i++) {
            View v = frankoQuickRow.getChildAt(i);
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                tv.setTextColor(t.text);
                tv.setBackground(makePillBg(t.specialBg, 7));
            }
        }
        if (resizeBarRow != null) {
            for (int i = 0; i < resizeBarRow.getChildCount(); i++) {
                View v = resizeBarRow.getChildAt(i);
                if (v instanceof TextView && v != resizeWLabel && v != resizeHLabel) {
                    styleToolPill((TextView) v, false, t);
                }
            }
        }
    }

    private void styleToolPill(TextView tv, boolean active, FkbTheme t) {
        if (tv == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(8));
        if (active) {
            d.setColor(t.accent);
            tv.setTextColor(Color.WHITE);
        } else {
            d.setColor(t.specialBg);
            tv.setTextColor(t.text);
        }
        tv.setBackground(d);
    }

    public void refreshModifierStates() {
        FkbTheme t = THEMES[themeIdx];
        for (int i = 0; i < pcStripRow.getChildCount(); i++) {
            View v = pcStripRow.getChildAt(i);
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                tv.setTextColor(t.text);
                tv.setBackground(makePillBg(t.specialBg, 7));
            }
        }
        for (int i = 0; i < pcModChips.size(); i++) {
            TextView tv = pcModChips.get(i);
            String m = pcModNames.get(i);
            boolean on = listener != null && listener.isStickyModActive(m);
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(7));
            if (on) {
                d.setColor(t.accent);
                tv.setTextColor(Color.WHITE);
            } else {
                d.setColor(t.specialBg);
                tv.setTextColor(t.text);
            }
            tv.setBackground(d);
        }
    }

    public void showAnimated() {
        if (getVisibility() == VISIBLE) {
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
        if (getVisibility() != VISIBLE) return;
        animate().cancel();
        setVisibility(GONE);
    }

    public void clampToParent() {
        if (!(getParent() instanceof View)) return;
        View p = (View) getParent();
        int pw = p.getWidth();
        int ph = p.getHeight();
        int w = getWidth() > 0 ? getWidth() : dp(kbWidthDp);
        int h = getHeight() > 0 ? getHeight() : dp(kbHeightDp + 38);
        if (pw <= 0 || ph <= 0) return;
        float maxX = Math.max(0f, pw - w - dp(4));
        float maxY = Math.max(0f, ph - h - dp(4));
        float nx = Math.max(dp(4), Math.min(maxX, getX()));
        float ny = Math.max(dp(4), Math.min(maxY, getY()));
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
        View p = (View) getParent();
        int pw = p.getWidth();
        int ph = p.getHeight();
        int w = getWidth() > 0 ? getWidth() : dp(kbWidthDp);
        int h = getHeight() > 0 ? getHeight() : dp(kbHeightDp + 38);
        if (pw <= 0 || ph <= 0) return;
        float maxX = Math.max(dp(4), pw - w - dp(8));
        float maxY = Math.max(dp(4), ph - h - dp(12));
        if (!hasPositioned) {
            hasPositioned = true;
            setX(Math.max(dp(4), Math.min(maxX, maxX * posXFrac)));
            setY(Math.max(dp(4), Math.min(maxY, maxY * posYFrac)));
        } else {
            clampToParent();
        }
    }

    private void saveCurrentPositionFraction() {
        if (!(getParent() instanceof View)) return;
        View p = (View) getParent();
        int pw = p.getWidth();
        int ph = p.getHeight();
        int w = getWidth() > 0 ? getWidth() : dp(kbWidthDp);
        int h = getHeight() > 0 ? getHeight() : dp(kbHeightDp + 38);
        float maxX = Math.max(1f, pw - w - dp(8));
        float maxY = Math.max(1f, ph - h - dp(12));
        posXFrac = clampFloat(getX() / maxX, 0f, 1f);
        posYFrac = clampFloat(getY() / maxY, 0f, 1f);
        prefs.edit().putFloat(KEY_POS_X_FRAC, posXFrac).putFloat(KEY_POS_Y_FRAC, posYFrac).apply();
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
        if (frankoOn && isArabic) {
            text = transliterateArabicToFranko(text);
        }
        listener.onCommitText(text);
    }

    private static String transliterateArabicToFranko(String s) {
        StringBuilder out = new StringBuilder(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case 'ا': case 'أ': case 'آ': case 'ٱ': case 'ى': case 'ة': out.append('a'); break;
                case 'إ': out.append('e'); break;
                case 'ب': out.append('b'); break;
                case 'ت': case 'ط': out.append('t'); break;
                case 'ث': case 'س': case 'ص': out.append('s'); break;
                case 'ج': out.append('g'); break;
                case 'ح': out.append('7'); break;
                case 'خ': out.append('5'); break;
                case 'د': case 'ض': out.append('d'); break;
                case 'ذ': case 'ز': case 'ظ': out.append('z'); break;
                case 'ر': out.append('r'); break;
                case 'ش': out.append("sh"); break;
                case 'ع': out.append('3'); break;
                case 'غ': out.append('8'); break;
                case 'ف': out.append('f'); break;
                case 'ق': case 'ء': case 'ئ': case 'ؤ': out.append('2'); break;
                case 'ك': out.append('k'); break;
                case 'ل': out.append('l'); break;
                case 'م': out.append('m'); break;
                case 'ن': out.append('n'); break;
                case 'ه': out.append('h'); break;
                case 'و': out.append('w'); break;
                case 'ي': out.append('y'); break;
                case '؟': out.append('?'); break;
                case '،': out.append(','); break;
                case '؛': out.append(';'); break;
                default: out.append(c); break;
            }
        }
        return out.toString();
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

    // ─── Corner Drag-Resize Handle ───
    private final class CornerResizeHandle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float downRawX, downRawY;
        private int startW, startH;

        CornerResizeHandle(Context ctx) {
            super(ctx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dpF(1.6f));
            paint.setColor(0x66FFFFFF);
        }

        void setColor(int col) {
            paint.setColor(col);
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            c.drawLine(w * 0.45f, h - dpF(3), w - dpF(3), h * 0.45f, paint);
            c.drawLine(w * 0.72f, h - dpF(3), w - dpF(3), h * 0.72f, paint);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                startW = kbWidthDp;
                startH = kbHeightDp;
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                float dens = Math.max(1f, getResources().getDisplayMetrics().density);
                int dw = Math.round((e.getRawX() - downRawX) / dens);
                int dh = Math.round((e.getRawY() - downRawY) / dens);
                setKeyboardSizeDp(startW + dw, startH + dh);
                return true;
            }
            return act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL;
        }
    }

    // ─── FashaKeyboard-Styled Canvas Key Grid ───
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
        private final Rect textBounds = new Rect();
        private final RectF tmpRect = new RectF();

        private boolean delHoldActive = false;
        private final Runnable delRepeatTask = new Runnable() {
            @Override public void run() {
                if (!delHoldActive) return;
                if (listener != null) listener.onKeyAction("backspace");
                uiHandler.postDelayed(this, 55L);
            }
        };

        private final Runnable longPressTask = new Runnable() {
            @Override public void run() {
                if (pressedCell == null) return;
                if ("⌫".equals(pressedCell.label)) {
                    delHoldActive = true;
                    if (listener != null) listener.onKeyAction("backspace");
                    uiHandler.postDelayed(delRepeatTask, 65L);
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
            if (ar) { shiftOnce = false; capsLock = false; }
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
            float sideM = 3.0f * d;
            float gapX = 3.0f * d;
            float gapY = 4.2f * d;
            float availW = w - sideM * 2f;

            if (emojiMode) {
                emojiTopH = 26f * d;
                emojiBotH = 32f * d;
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

            String[][] rows;
            if (advSymbolsMode) rows = arabicMode ? AR_ADV_ROWS : EN_ADV_ROWS;
            else if (symbolsMode) rows = arabicMode ? AR_SYM_ROWS : EN_SYM_ROWS;
            else rows = arabicMode ? AR_ROWS : EN_ROWS;

            int rowCount = rows.length;
            boolean hasNum = rowCount == 5 && ("1".equals(rows[0][0]) || "١".equals(rows[0][0]));
            float topM = 3f * d, botM = 4f * d;
            float availH = Math.max(60f, h - topM - botM - (rowCount - 1) * gapY);
            float numWeight = hasNum ? 0.85f : 1.0f;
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
            float rad = 5.5f * d;

            if (emojiMode) {
                drawEmojiGrid(c, d, rad);
                return;
            }

            shadowPaint.setColor(theme.light ? 0x26000000 : 0x55000000);
            borderPaint.setStrokeWidth(0.75f * d);
            borderPaint.setColor(theme.light ? 0x18000000 : 0x1EFFFFFF);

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

                if (" ".equals(cell.label)) {
                    String spLabel = frankoOn ? "Franko" : (arabicMode ? "العربية" : "English");
                    subPaint.setColor(theme.light ? 0xAA1F2329 : 0xAAFFFFFF);
                    subPaint.setTextSize(Math.min(11f * d, cell.rect.height() * 0.34f));
                    subPaint.getTextBounds(spLabel, 0, spLabel.length(), textBounds);
                    c.drawText(spLabel, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), subPaint);
                } else {
                    String disp = displayLabel(cell.label);
                    boolean smallFn = disp.length() > 1 && !"لا".equals(disp);
                    float maxTs = smallFn ? (cell.rect.height() * 0.34f) : (cell.rect.height() * 0.48f);
                    textPaint.setTextSize(Math.min(smallFn ? 11.5f * d : 16f * d, maxTs));
                    textPaint.setTypeface(capsLock && "⇧".equals(cell.label) ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    textPaint.setColor((isEnter || isShiftActive) ? Color.WHITE : theme.text);
                    textPaint.getTextBounds(disp, 0, disp.length(), textBounds);
                    c.drawText(disp, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), textPaint);
                }
            }

            // Floating key preview popup (only for non-special single-char keys)
            if (pressedCell != null && variationKey == null && !pressedCell.isSpecial && !" ".equals(pressedCell.label)) {
                String disp = displayLabel(pressedCell.label);
                float pw = Math.max(pressedCell.rect.width() * 1.18f, 28f * d);
                float ph = pressedCell.rect.height() * 1.1f;
                float cx = pressedCell.rect.centerX();
                float top = pressedCell.rect.top - ph - 3f * d;
                tmpRect.set(cx - pw * 0.5f, top, cx + pw * 0.5f, top + ph);
                popupPaint.setColor(theme.light ? Color.WHITE : 0xFF2B2F3C);
                c.drawRoundRect(tmpRect, 7f * d, 7f * d, popupPaint);
                c.drawRoundRect(tmpRect, 7f * d, 7f * d, borderPaint);
                textPaint.setTextSize(Math.min(18f * d, ph * 0.56f));
                textPaint.setColor(theme.text);
                textPaint.getTextBounds(disp, 0, disp.length(), textBounds);
                c.drawText(disp, tmpRect.centerX(), tmpRect.centerY() - textBounds.exactCenterY(), textPaint);
            }

            // Long-press variation bubble
            if (variationKey != null && variations != null && !variations.isEmpty()) {
                popupPaint.setColor(theme.light ? Color.WHITE : 0xFF252836);
                c.drawRoundRect(variationRect, 8f * d, 8f * d, popupPaint);
                c.drawRoundRect(variationRect, 8f * d, 8f * d, borderPaint);
                for (int i = 0; i < variations.size() && i < variationSlotRects.size(); i++) {
                    RectF sr = variationSlotRects.get(i);
                    if (i == selectedVarIdx) {
                        keyPaint.setColor(theme.accent);
                        c.drawRoundRect(sr, 6f * d, 6f * d, keyPaint);
                    }
                    String v = (shiftOnce || capsLock) ? variations.get(i).toUpperCase() : variations.get(i);
                    textPaint.setTextSize(15f * d);
                    textPaint.setColor(i == selectedVarIdx ? Color.WHITE : theme.text);
                    textPaint.getTextBounds(v, 0, v.length(), textBounds);
                    c.drawText(v, sr.centerX(), sr.centerY() - textBounds.exactCenterY(), textPaint);
                }
            }
        }

        private void drawEmojiGrid(Canvas c, float d, float rad) {
            for (int i = 0; i < emojiCatCells.size(); i++) {
                KeyCell cell = emojiCatCells.get(i);
                keyPaint.setColor(i == selectedEmojiCat ? theme.accent : theme.specialBg);
                c.drawRoundRect(cell.rect, rad, rad, keyPaint);
                textPaint.setTextSize(13f * d);
                textPaint.setColor(theme.text);
                textPaint.getTextBounds(cell.label, 0, cell.label.length(), textBounds);
                c.drawText(cell.label, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), textPaint);
            }

            c.save();
            c.clipRect(0f, emojiTopH, getWidth(), getHeight() - emojiBotH);
            textPaint.setTextSize(18f * d);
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
                textPaint.setTextSize(12f * d);
                textPaint.setColor(isEnt ? Color.WHITE : theme.text);
                String lbl = " ".equals(cell.label) ? "Space" : cell.label;
                textPaint.getTextBounds(lbl, 0, lbl.length(), textBounds);
                c.drawText(lbl, cell.rect.centerX(), cell.rect.centerY() - textBounds.exactCenterY(), textPaint);
            }
        }

        private String displayLabel(String lbl) {
            if ("⇧".equals(lbl) && capsLock) return "⇪";
            if (!arabicMode && !symbolsMode && !advSymbolsMode && lbl.length() == 1 && Character.isLetter(lbl.charAt(0))) {
                return (shiftOnce || capsLock) ? lbl.toUpperCase() : lbl;
            }
            return lbl;
        }

        private void buildVariationRects(KeyCell key, int count) {
            float d = getResources().getDisplayMetrics().density;
            float slotW = Math.max(key.rect.width(), 28f * d);
            float slotH = Math.max(32f * d, key.rect.height() * 1.05f);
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
                pressedCell = findCell(x, y);
                isSpaceDown = (pressedCell != null && pressedCell == spaceCell);
                isSpaceSwiped = false;
                spaceDownX = x;
                variationKey = null;
                variations = null;
                delHoldActive = false;
                if (pressedCell != null) {
                    taptic(this);
                    uiHandler.postDelayed(longPressTask, 350L);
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

                if (act == MotionEvent.ACTION_UP) {
                    if (variationKey != null && variations != null && selectedVarIdx >= 0 && selectedVarIdx < variations.size()) {
                        String chosen = variations.get(selectedVarIdx);
                        if ((shiftOnce || capsLock) && !arabicMode) chosen = chosen.toUpperCase();
                        commitTextDirect(chosen);
                        if (shiftOnce && !capsLock) shiftOnce = false;
                    } else if (isSpaceDown && isSpaceSwiped) {
                        setArabic(!arabicMode);
                    } else if (!wasDelHold && pressedCell != null) {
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
            for (KeyCell c : cells) {
                if (c.rect.contains(x, y)) return c;
            }
            return null;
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
}
