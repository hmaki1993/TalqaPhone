package com.talqaphone.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ForegroundColorSpan;
import android.text.style.MetricAffectingSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.util.Locale;

/**
 * Unified Design System matching PC ui.html (Dark + Light, Zero-Blue Monochrome Accent, AR/EN).
 */
public final class TalqaTheme {
    private static final String PREFS = "talqa_ui_prefs";
    private static final String KEY_THEME = "theme_mode"; // "dark" | "light"
    private static final String KEY_LANG = "ui_lang";     // "ar" | "en" | ""

    private TalqaTheme() {}

    public static boolean isDark(Context ctx) {
        if (ctx == null) return true;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String mode = sp.getString(KEY_THEME, "dark");
        return !"light".equals(mode);
    }

    public static void setDark(Context ctx, boolean dark) {
        if (ctx == null) return;
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_THEME, dark ? "dark" : "light").apply();
    }

    public static boolean isAr(Context ctx) {
        if (ctx != null) {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String lang = sp.getString(KEY_LANG, "");
            if ("ar".equals(lang)) return true;
            if ("en".equals(lang)) return false;
        }
        return "ar".equalsIgnoreCase(Locale.getDefault().getLanguage());
    }

    public static void setLang(Context ctx, String lang) {
        if (ctx == null) return;
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LANG, "ar".equals(lang) ? "ar" : "en").apply();
    }

    public static String t(Context ctx, String en, String ar) {
        return isAr(ctx) ? ar : en;
    }

    public static int dp(Context ctx, int v) {
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 3f;
        return Math.round(v * d);
    }

    public static final class Palette {
        public final boolean dark;
        public final int bg;
        public final int sidebarBg;
        public final int card;
        public final int surface2;
        public final int cardHover;
        public final int thumbBg;
        public final int dialogBg;
        public final int accentBg;
        public final int accentInk;
        public final int accentText;
        public final int accentSoft;
        public final int accentBorder;
        public final int textStrong;
        public final int text;
        public final int textSoft;
        public final int subtle;
        public final int meta;
        public final int muted;
        public final int line;
        public final int pillBg;
        public final int ripple;
        public final int rippleOnAccent;
        public final int danger;
        public final int dangerBg;
        public final int warn;
        public final int ok;
        public final int okBg;

        private Palette(boolean dark) {
            this.dark = dark;
            if (dark) {
                bg = Color.parseColor("#08080B");
                sidebarBg = Color.parseColor("#0E0F14");
                card = Color.parseColor("#13141A");
                surface2 = Color.parseColor("#1B1C24");
                cardHover = Color.parseColor("#20212B");
                thumbBg = Color.parseColor("#0F1015");
                dialogBg = Color.parseColor("#13141B");
                accentBg = Color.parseColor("#E50914");
                accentInk = Color.parseColor("#FFFFFF");
                accentText = Color.parseColor("#FF1F26");
                accentSoft = Color.parseColor("#29E50914");
                accentBorder = Color.parseColor("#6BE50914");
                textStrong = Color.parseColor("#FAFAFA");
                text = Color.parseColor("#E4E4E7");
                textSoft = Color.parseColor("#D4D4D8");
                subtle = Color.parseColor("#C2C2CE");
                meta = Color.parseColor("#B8B8C5");
                muted = Color.parseColor("#8F90A0");
                line = Color.parseColor("#14FFFFFF");
                pillBg = Color.parseColor("#12FFFFFF");
                ripple = Color.parseColor("#18FFFFFF");
                rippleOnAccent = Color.parseColor("#24000000");
                danger = Color.parseColor("#FF1F26");
                dangerBg = Color.parseColor("#24E50914");
                warn = Color.parseColor("#F59E0B");
                ok = Color.parseColor("#E50914");
                okBg = Color.parseColor("#1FE50914");
            } else {
                bg = Color.parseColor("#EEF1F6");
                sidebarBg = Color.parseColor("#F8FAFC");
                card = Color.parseColor("#FFFFFF");
                surface2 = Color.parseColor("#E6EAF2");
                cardHover = Color.parseColor("#F4F6FA");
                thumbBg = Color.parseColor("#DCE2EC");
                dialogBg = Color.parseColor("#FFFFFF");
                accentBg = Color.parseColor("#C80414");
                accentInk = Color.parseColor("#FFFFFF");
                accentText = Color.parseColor("#C80414");
                accentSoft = Color.parseColor("#18D90416");
                accentBorder = Color.parseColor("#4DD90416");
                textStrong = Color.parseColor("#09090B");
                text = Color.parseColor("#0F172A");
                textSoft = Color.parseColor("#1E293B");
                subtle = Color.parseColor("#27272A");
                meta = Color.parseColor("#475569");
                muted = Color.parseColor("#475569");
                line = Color.parseColor("#2E0F172A");
                pillBg = Color.parseColor("#E6EAF2");
                ripple = Color.parseColor("#14000000");
                rippleOnAccent = Color.parseColor("#24000000");
                danger = Color.parseColor("#C80414");
                dangerBg = Color.parseColor("#1CD90416");
                warn = Color.parseColor("#D97706");
                ok = Color.parseColor("#C80414");
                okBg = Color.parseColor("#1AC80414");
            }
        }
    }

    public static Palette of(Context ctx) {
        return new Palette(isDark(ctx));
    }

    public static Palette darkPalette() {
        return new Palette(true);
    }

    public static void applyWindowBars(Activity act, Palette p) {
        if (act == null || p == null) return;
        Window w = act.getWindow();
        if (w == null) return;
        w.setStatusBarColor(p.bg);
        w.setNavigationBarColor(p.bg);
        View decor = w.getDecorView();
        if (decor == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = decor.getWindowInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(p.dark ? 0 : mask, mask);
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            int flags = decor.getSystemUiVisibility();
            if (!p.dark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
        hookActivityFonts(act);
    }

    public static void applyLayoutDirection(Activity act) {
        if (act == null || act.getWindow() == null) return;
        View decor = act.getWindow().getDecorView();
        if (decor != null) {
            decor.setLayoutDirection(isAr(act) ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        }
    }

    public static int dialogTheme(Context ctx) {
        return isDark(ctx) ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    public static AlertDialog.Builder dialog(Context ctx) {
        return new AlertDialog.Builder(ctx, dialogTheme(ctx));
    }

    public static GradientDrawable card(Context ctx, int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(ctx, radiusDp));
        return gd;
    }

    public static GradientDrawable strokeCard(Context ctx, int color, int strokeColor, int radiusDp) {
        GradientDrawable gd = card(ctx, color, radiusDp);
        gd.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
        return gd;
    }

    public static GradientDrawable calmActivePill(Context ctx, Palette pal, int radiusDp) {
        return strokeCard(ctx, pal.accentSoft, pal.accentBorder, radiusDp);
    }

    public static GradientDrawable surfacePill(Context ctx, Palette pal, int radiusDp) {
        if (pal != null && !pal.dark) {
            return strokeCard(ctx, Color.parseColor("#F5F7FB"), Color.parseColor("#330F172A"), radiusDp);
        }
        return strokeCard(ctx, pal.card, pal.line, radiusDp);
    }

    private static Bitmap sLogoDark;
    private static Bitmap sLogoLight;

    public static ImageView createBrandLogoView(Context ctx, Palette pal, int heightDp) {
        ImageView iv = new ImageView(ctx);
        boolean dark = pal == null || pal.dark;
        Bitmap bmp = dark ? sLogoDark : sLogoLight;
        if (bmp == null) {
            String assetName = dark ? "logo_talqaphone.png" : "logo_talqaphone_light.png";
            try (InputStream is = ctx.getAssets().open(assetName)) {
                bmp = BitmapFactory.decodeStream(is);
                if (dark) sLogoDark = bmp;
                else sLogoLight = bmp;
            } catch (Exception ignored) {}
        }
        if (bmp != null) {
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_START);
            iv.setAdjustViewBounds(true);
            int hPx = dp(ctx, heightDp);
            int wPx = Math.round(hPx * (bmp.getWidth() / (float) Math.max(1, bmp.getHeight())));
            iv.setLayoutParams(new LinearLayout.LayoutParams(wPx, hPx));
        }
        return iv;
    }

    public static int readWifiSignalLevel(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null) {
                    int rssi = wi.getRssi();
                    if (rssi < -10 && rssi > -120) {
                        if (rssi >= -62) return 3;
                        if (rssi >= -76) return 2;
                        return 1;
                    }
                }
            }
        } catch (Exception ignored) {}
        return 3;
    }

    private static Typeface sBrandBold;
    private static Typeface sBrandReg;
    private static Typeface sUiRegular;
    private static Typeface sUiMedium;
    private static Typeface sUiBold;
    private static final java.util.WeakHashMap<ViewGroup, Boolean> sHookedGroups = new java.util.WeakHashMap<ViewGroup, Boolean>();

    private static Typeface loadCompositeFont(Context ctx, String latinAsset, String arAsset, int weight) {
        if (ctx != null && Build.VERSION.SDK_INT >= 29) {
            try {
                android.graphics.fonts.Font latin = new android.graphics.fonts.Font.Builder(ctx.getAssets(), latinAsset).build();
                android.graphics.fonts.Font arabic = new android.graphics.fonts.Font.Builder(ctx.getAssets(), arAsset).build();
                android.graphics.fonts.FontFamily latinFam = new android.graphics.fonts.FontFamily.Builder(latin).build();
                android.graphics.fonts.FontFamily arFam = new android.graphics.fonts.FontFamily.Builder(arabic).build();
                return new Typeface.CustomFallbackBuilder(latinFam)
                        .addCustomFallback(arFam)
                        .setStyle(new android.graphics.fonts.FontStyle(weight, android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT))
                        .build();
            } catch (Exception ignored) {}
        }
        if (ctx != null) {
            try {
                return Typeface.createFromAsset(ctx.getAssets(), isAr(ctx) ? arAsset : latinAsset);
            } catch (Exception ignored) {}
        }
        return weight >= 600 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
    }

    public static Typeface fontRegular(Context ctx) {
        if (sUiRegular == null && ctx != null) {
            sUiRegular = loadCompositeFont(ctx.getApplicationContext(), "fonts/inter_regular.ttf", "fonts/plex_ar_regular.ttf", 400);
        }
        return sUiRegular != null ? sUiRegular : Typeface.DEFAULT;
    }

    public static Typeface fontMedium(Context ctx) {
        if (sUiMedium == null && ctx != null) {
            sUiMedium = loadCompositeFont(ctx.getApplicationContext(), "fonts/inter_medium.ttf", "fonts/plex_ar_medium.ttf", 500);
        }
        return sUiMedium != null ? sUiMedium : Typeface.DEFAULT;
    }

    public static Typeface fontBold(Context ctx) {
        if (sUiBold == null && ctx != null) {
            sUiBold = loadCompositeFont(ctx.getApplicationContext(), "fonts/inter_semibold.ttf", "fonts/plex_ar_semibold.ttf", 600);
        }
        return sUiBold != null ? sUiBold : Typeface.DEFAULT_BOLD;
    }

    private static boolean isAppFont(Typeface tf) {
        return tf == Typeface.MONOSPACE
                || (sUiRegular != null && tf == sUiRegular)
                || (sUiMedium != null && tf == sUiMedium)
                || (sUiBold != null && tf == sUiBold)
                || (sBrandBold != null && tf == sBrandBold)
                || (sBrandReg != null && tf == sBrandReg);
    }

    public static void applyAppFontTree(final Context ctx, View root) {
        if (ctx == null || root == null) return;
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            Typeface cur = tv.getTypeface();
            if (!isAppFont(cur)) {
                boolean bold = cur != null && cur.isBold();
                tv.setTypeface(bold ? fontBold(ctx) : fontRegular(ctx));
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                applyAppFontTree(ctx, vg.getChildAt(i));
            }
            if (!sHookedGroups.containsKey(vg)) {
                sHookedGroups.put(vg, Boolean.TRUE);
                vg.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    @Override public void onChildViewAdded(View parent, View child) {
                        applyAppFontTree(ctx, child);
                    }
                    @Override public void onChildViewRemoved(View parent, View child) {}
                });
            }
        }
    }

    private static void hookActivityFonts(final Activity act) {
        if (act == null || act.getWindow() == null) return;
        final View decor = act.getWindow().getDecorView();
        if (decor == null) return;
        decor.post(new Runnable() {
            @Override public void run() {
                applyAppFontTree(act, decor);
            }
        });
    }

    private static final class BrandTypefaceSpan extends MetricAffectingSpan {
        private final Typeface tf;
        private final float skew;
        BrandTypefaceSpan(Typeface tf) { this(tf, 0f); }
        BrandTypefaceSpan(Typeface tf, float skew) { this.tf = tf; this.skew = skew; }
        @Override public void updateDrawState(TextPaint tp) { apply(tp); }
        @Override public void updateMeasureState(TextPaint tp) { apply(tp); }
        private void apply(TextPaint tp) {
            if (tf != null) tp.setTypeface(tf);
            if (skew != 0f) tp.setTextSkewX(skew);
        }
    }

    public static void applyBrandWordmark(Context ctx, TextView tv, Palette pal, float sizeSp) {
        if (ctx == null || tv == null || pal == null) return;
        if (sBrandBold == null) {
            try { sBrandBold = Typeface.createFromAsset(ctx.getAssets(), "fonts/brand_extrabold.ttf"); }
            catch (Exception e) { sBrandBold = Typeface.create("sans-serif-black", Typeface.BOLD); }
        }
        if (sBrandReg == null) {
            try { sBrandReg = Typeface.createFromAsset(ctx.getAssets(), "fonts/brand_regular.ttf"); }
            catch (Exception e) { sBrandReg = Typeface.create("sans-serif-light", Typeface.NORMAL); }
        }
        SpannableString ss = new SpannableString("TalqaPhone");
        ss.setSpan(new BrandTypefaceSpan(sBrandBold), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new ForegroundColorSpan(pal.textStrong), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new BrandTypefaceSpan(sBrandReg), 5, 10, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new ForegroundColorSpan(pal.dark ? Color.parseColor("#A1A1AA") : Color.parseColor("#52525B")),
                5, 10, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setTypeface(sBrandBold);
        tv.setText(ss);
        tv.setTextSize(sizeSp);
        tv.setIncludeFontPadding(false);
        tv.setSingleLine(true);
        if (Build.VERSION.SDK_INT >= 17) {
            tv.setTextDirection(View.TEXT_DIRECTION_LTR);
        }
        if (Build.VERSION.SDK_INT >= 21) {
            tv.setLetterSpacing(-0.045f);
        }
    }

    public static Drawable ripple(Drawable bg, int rippleColor) {
        if (bg == null) return null;
        GradientDrawable overlay = new GradientDrawable();
        int alpha = Color.alpha(rippleColor);
        int r = Color.red(rippleColor), g = Color.green(rippleColor), b = Color.blue(rippleColor);
        int cleanColor;
        if (r > g + 40 && r > b + 40) {
            cleanColor = Color.argb(Math.min(alpha, 24), 255, 255, 255);
        } else {
            cleanColor = Color.argb(Math.min(alpha, 32), r, g, b);
        }
        overlay.setColor(cleanColor);
        if (bg instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) bg;
            if (Build.VERSION.SDK_INT >= 24) {
                try {
                    float[] radii = gd.getCornerRadii();
                    if (radii != null) {
                        overlay.setCornerRadii(radii);
                    } else {
                        overlay.setCornerRadius(gd.getCornerRadius());
                    }
                } catch (Exception ignored) {
                    overlay.setCornerRadius(gd.getCornerRadius());
                }
            }
        }
        Drawable bgCopy = bg.getConstantState() != null ? bg.getConstantState().newDrawable().mutate() : bg;
        LayerDrawable pressed = new LayerDrawable(new Drawable[]{ bgCopy, overlay });
        StateListDrawable sld = new StateListDrawable();
        sld.setEnterFadeDuration(45);
        sld.setExitFadeDuration(120);
        sld.addState(new int[]{ android.R.attr.state_pressed }, pressed);
        sld.addState(new int[]{}, bg);
        return sld;
    }

    public static SfIconDrawable icon(Context ctx, String name, int sizeDp, int color) {
        float d = ctx != null ? ctx.getResources().getDisplayMetrics().density : 3f;
        float stroke = isDark(ctx) ? 1.75f : 2.05f;
        return new SfIconDrawable(name, Math.round(sizeDp * d), color, stroke, d);
    }
}
