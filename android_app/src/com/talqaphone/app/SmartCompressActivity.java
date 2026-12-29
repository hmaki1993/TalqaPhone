package com.talqaphone.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure Apple iOS 18 OLED Monochrome Smart Auto-Compressor UI.
 * 100% On-Device (Zero PC required) — compresses new & existing photos/videos automatically.
 */
public class SmartCompressActivity extends Activity {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private volatile boolean alive = false;

    private TextView savedHeroTxt;
    private TextView savedSubTxt;
    private View photoToggleTrack, photoToggleThumb;
    private View videoToggleTrack, videoToggleThumb;
    private TextView modeBalBtn, modeMaxBtn, modeDescTxt;
    private TextView scanSummaryTxt;
    private TextView batchProgressTxt;
    private FrameLayout batchProgTrack;
    private View batchProgFill;
    private TextView compressAllBtn;
    private TextView compressPhotosBtn, compressVideosBtn;

    private TalqaTheme.Palette pal;

    private String t(String en, String ar) {
        return TalqaTheme.t(this, en, ar);
    }

    private int dp(int v) {
        return TalqaTheme.dp(this, v);
    }

    private GradientDrawable makeCard(int color, int radiusDp) {
        return TalqaTheme.card(this, color, radiusDp);
    }

    private Drawable withRipple(Drawable bg, int rippleColor) {
        return TalqaTheme.ripple(bg, rippleColor);
    }

    private SfIconDrawable sfIcon(String name, int sizeDp, int color) {
        return TalqaTheme.icon(this, name, sizeDp, color);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pal = TalqaTheme.of(this);
        TalqaTheme.applyWindowBars(this, pal);
        TalqaTheme.applyLayoutDirection(this);

        SmartMediaCompressor.ensureAutoWatcher(this);
        buildUi();
        refreshUiStats();
        scanLibraryAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        alive = true;
        refreshUiStats();
        syncBatchUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        alive = false;
    }

    @Override
    protected void onDestroy() {
        alive = false;
        mainHandler.removeCallbacksAndMessages(null);
        try { ioExec.shutdownNow(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    private void buildUi() {
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(pal.bg);

        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    root.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
                    return insets;
                }
            });
        }

        // Top Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(10), dp(16), dp(10));

        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(sfIcon("back", 17, pal.textStrong));
        backBtn.setScaleType(ImageView.ScaleType.CENTER);
        backBtn.setBackground(withRipple(makeCard(pal.surface2, 99), pal.ripple));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
        blp.setMarginEnd(dp(12));
        top.addView(backBtn, blp);

        TextView title = new TextView(this);
        title.setText(t("Smart Compressor", "\u0627\u0644\u0636\u063a\u0637 \u0627\u0644\u0630\u0643\u064a \u0627\u0644\u062a\u0644\u0642\u0627\u0626\u064a"));
        title.setTextColor(pal.textStrong);
        title.setTextSize(17.5f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(6), dp(16), dp(28));

        // 1) Hero Savings Card
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(TalqaTheme.card(this, pal.card, 22));
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));

        TextView lbl = new TextView(this);
        lbl.setText(t("SPACE SAVED ON PHONE", "\u0627\u0644\u0645\u0633\u0627\u062d\u0629 \u0627\u0644\u0645\u0648\u0641\u0651\u0631\u0629 \u0639\u0644\u0649 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644"));
        lbl.setTextColor(pal.muted);
        lbl.setTextSize(10.5f);
        lbl.setLetterSpacing(0.06f);
        lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        hero.addView(lbl);

        savedHeroTxt = new TextView(this);
        savedHeroTxt.setText("0 MB");
        savedHeroTxt.setTextColor(pal.accentText);
        savedHeroTxt.setTextSize(32f);
        savedHeroTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.topMargin = dp(4);
        hero.addView(savedHeroTxt, shlp);

        savedSubTxt = new TextView(this);
        savedSubTxt.setText(t("100% On-Device · Works offline without PC", "100% \u0639\u0644\u0649 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644 \u00b7 \u064a\u0639\u0645\u0644 \u0623\u0648\u0641\u0644\u0627\u064a\u0646 \u0628\u062f\u0648\u0646 \u0643\u0645\u0628\u064a\u0648\u062a\u0631"));
        savedSubTxt.setTextColor(pal.muted);
        savedSubTxt.setTextSize(12.5f);
        LinearLayout.LayoutParams sslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sslp.topMargin = dp(4);
        hero.addView(savedSubTxt, sslp);

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(18);
        box.addView(hero, hlp);

        // 2) Auto-Compress Toggles (iOS Inset Grouped List)
        box.addView(makeSecLabel(t("AUTOMATIC COMPRESSION", "\u0627\u0644\u0636\u063a\u0637 \u0627\u0644\u062a\u0644\u0642\u0627\u0626\u064a")));
        LinearLayout togglesCard = new LinearLayout(this);
        togglesCard.setOrientation(LinearLayout.VERTICAL);
        togglesCard.setBackground(TalqaTheme.card(this, pal.card, 18));

        View[] phToggle = makeIosToggleRow("image",
                t("Auto-Compress New Photos", "\u0636\u063a\u0637 \u0627\u0644\u0635\u0648\u0631 \u0627\u0644\u062c\u062f\u064a\u062f\u0629 \u062a\u0644\u0642\u0627\u0626\u064a\u0627\u064b"),
                t("Camera & Downloads · Keeps exact look", "\u0627\u0644\u0643\u0627\u0645\u064a\u0631\u0627 \u0648\u0627\u0644\u062a\u0646\u0632\u064a\u0644\u0627\u062a \u00b7 \u0628\u0646\u0641\u0633 \u0627\u0644\u062c\u0648\u062f\u0629 \u0644\u0644\u0639\u064a\u0646"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        boolean next = !SmartMediaCompressor.getStats(SmartCompressActivity.this).autoPhotos;
                        SmartMediaCompressor.setAutoPhotos(SmartCompressActivity.this, next);
                        refreshUiStats();
                    }
                });
        photoToggleTrack = phToggle[1];
        photoToggleThumb = phToggle[2];
        togglesCard.addView(phToggle[0]);

        View div1 = new View(this);
        div1.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams d1lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        d1lp.setMarginStart(dp(56));
        togglesCard.addView(div1, d1lp);

        View[] vdToggle = makeIosToggleRow("video",
                t("Auto-Compress New Videos", "\u0636\u063a\u0637 \u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a \u0627\u0644\u062c\u062f\u064a\u062f\u0629 \u062a\u0644\u0642\u0627\u0626\u064a\u0627\u064b"),
                t("Hardware H.264 · Original audio kept", "\u0645\u0639\u0627\u0644\u062c \u0627\u0644\u0647\u0627\u0631\u062f\u0648\u064a\u0631 H.264 \u00b7 \u0627\u0644\u0635\u0648\u062a \u0627\u0644\u0623\u0635\u0644\u064a 100%"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        boolean next = !SmartMediaCompressor.getStats(SmartCompressActivity.this).autoVideos;
                        SmartMediaCompressor.setAutoVideos(SmartCompressActivity.this, next);
                        refreshUiStats();
                    }
                });
        videoToggleTrack = vdToggle[1];
        videoToggleThumb = vdToggle[2];
        togglesCard.addView(vdToggle[0]);

        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tclp.bottomMargin = dp(18);
        box.addView(togglesCard, tclp);

        // 3) Quality Preset Selector
        box.addView(makeSecLabel(t("QUALITY PRESET", "\u0645\u0633\u062a\u0648\u0649 \u0627\u0644\u062c\u0648\u062f\u0629")));
        LinearLayout presetCard = new LinearLayout(this);
        presetCard.setOrientation(LinearLayout.VERTICAL);
        presetCard.setBackground(TalqaTheme.card(this, pal.card, 18));
        presetCard.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        seg.setBackground(makeCard(pal.surface2, 99));

        modeBalBtn = new TextView(this);
        modeBalBtn.setText(t("Balanced (Same Look)", "\u0645\u062a\u0648\u0627\u0632\u0646 (\u0646\u0641\u0633 \u0627\u0644\u062c\u0648\u062f\u0629)"));
        modeBalBtn.setTextSize(12.5f);
        modeBalBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        modeBalBtn.setGravity(Gravity.CENTER);
        modeBalBtn.setPadding(dp(8), dp(9), dp(8), dp(9));
        modeBalBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                SmartMediaCompressor.setQualityMode(SmartCompressActivity.this, SmartMediaCompressor.MODE_BALANCED);
                refreshUiStats();
                scanLibraryAsync();
            }
        });
        seg.addView(modeBalBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        modeMaxBtn = new TextView(this);
        modeMaxBtn.setText(t("Max Space Saver", "\u0623\u0642\u0635\u0649 \u062a\u0648\u0641\u064a\u0631 \u0645\u0633\u0627\u062d\u0629"));
        modeMaxBtn.setTextSize(12.5f);
        modeMaxBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        modeMaxBtn.setGravity(Gravity.CENTER);
        modeMaxBtn.setPadding(dp(8), dp(9), dp(8), dp(9));
        modeMaxBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                SmartMediaCompressor.setQualityMode(SmartCompressActivity.this, SmartMediaCompressor.MODE_MAX_SAVE);
                refreshUiStats();
                scanLibraryAsync();
            }
        });
        seg.addView(modeMaxBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        presetCard.addView(seg);

        modeDescTxt = new TextView(this);
        modeDescTxt.setTextColor(pal.muted);
        modeDescTxt.setTextSize(12f);
        modeDescTxt.setLineSpacing(dp(2), 1.15f);
        LinearLayout.LayoutParams mdlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mdlp.topMargin = dp(10);
        presetCard.addView(modeDescTxt, mdlp);

        LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pclp.bottomMargin = dp(18);
        box.addView(presetCard, pclp);

        // 4) Batch Compress Existing Media Card
        box.addView(makeSecLabel(t("EXISTING LIBRARY", "\u0627\u0644\u0635\u0648\u0631 \u0648\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a \u0627\u0644\u0645\u0648\u062c\u0648\u062f\u0629")));
        LinearLayout batchCard = new LinearLayout(this);
        batchCard.setOrientation(LinearLayout.VERTICAL);
        batchCard.setBackground(TalqaTheme.card(this, pal.card, 20));
        batchCard.setPadding(dp(16), dp(16), dp(16), dp(16));

        scanSummaryTxt = new TextView(this);
        scanSummaryTxt.setText(t("Scanning gallery...", "\u062c\u0627\u0631\u064a \u0641\u062d\u0635 \u0627\u0644\u0645\u0639\u0631\u0636..."));
        scanSummaryTxt.setTextColor(pal.textStrong);
        scanSummaryTxt.setTextSize(14f);
        scanSummaryTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        batchCard.addView(scanSummaryTxt);

        batchProgressTxt = new TextView(this);
        batchProgressTxt.setTextColor(pal.muted);
        batchProgressTxt.setTextSize(12f);
        batchProgressTxt.setSingleLine(true);
        batchProgressTxt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        batchProgressTxt.setVisibility(View.GONE);
        LinearLayout.LayoutParams bptlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bptlp.topMargin = dp(6);
        batchCard.addView(batchProgressTxt, bptlp);

        batchProgTrack = new FrameLayout(this);
        batchProgTrack.setBackground(makeCard(pal.surface2, 99));
        batchProgTrack.setVisibility(View.GONE);
        batchProgFill = new View(this);
        batchProgFill.setBackground(makeCard(pal.accentBg, 99));
        batchProgTrack.addView(batchProgFill, new FrameLayout.LayoutParams(0, dp(5)));
        LinearLayout.LayoutParams btrlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        btrlp.topMargin = dp(8);
        batchCard.addView(batchProgTrack, btrlp);

        compressAllBtn = new TextView(this);
        compressAllBtn.setText(t("Compress All Now", "\u0636\u063a\u0637 \u0627\u0644\u0642\u062f\u064a\u0645 \u0643\u0644\u0647 \u0627\u0644\u0622\u0646"));
        compressAllBtn.setTextColor(pal.accentInk);
        compressAllBtn.setTextSize(14.5f);
        compressAllBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        compressAllBtn.setGravity(Gravity.CENTER);
        compressAllBtn.setPadding(dp(16), dp(13), dp(16), dp(13));
        compressAllBtn.setBackground(withRipple(makeCard(pal.accentBg, 99), pal.rippleOnAccent));
        compressAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (SmartMediaCompressor.isBatchRunning()) {
                    SmartMediaCompressor.cancelBatch();
                    compressAllBtn.setText(t("Stopping...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u064a\u0642\u0627\u0641..."));
                } else {
                    startBatch(true, true);
                }
            }
        });
        LinearLayout.LayoutParams cablp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cablp.topMargin = dp(14);
        batchCard.addView(compressAllBtn, cablp);

        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(8);

        compressPhotosBtn = new TextView(this);
        compressPhotosBtn.setText(t("Photos Only", "\u0627\u0644\u0635\u0648\u0631 \u0641\u0642\u0637"));
        compressPhotosBtn.setTextColor(pal.text);
        compressPhotosBtn.setTextSize(12.5f);
        compressPhotosBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        compressPhotosBtn.setGravity(Gravity.CENTER);
        compressPhotosBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        compressPhotosBtn.setBackground(withRipple(makeCard(pal.surface2, 99), pal.ripple));
        compressPhotosBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!SmartMediaCompressor.isBatchRunning()) startBatch(true, false); }
        });
        LinearLayout.LayoutParams cpblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cpblp.setMarginEnd(dp(8));
        subRow.addView(compressPhotosBtn, cpblp);

        compressVideosBtn = new TextView(this);
        compressVideosBtn.setText(t("Videos Only", "\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a \u0641\u0642\u0637"));
        compressVideosBtn.setTextColor(pal.text);
        compressVideosBtn.setTextSize(12.5f);
        compressVideosBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        compressVideosBtn.setGravity(Gravity.CENTER);
        compressVideosBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        compressVideosBtn.setBackground(withRipple(makeCard(pal.surface2, 99), pal.ripple));
        compressVideosBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!SmartMediaCompressor.isBatchRunning()) startBatch(false, true); }
        });
        subRow.addView(compressVideosBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        batchCard.addView(subRow, srlp);

        box.addView(batchCard);
        sv.addView(box);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private TextView makeSecLabel(String txt) {
        TextView tv = new TextView(this);
        tv.setText(txt);
        tv.setTextColor(pal.muted);
        tv.setTextSize(11f);
        tv.setLetterSpacing(0.06f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(6));
        lp.bottomMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View[] makeIosToggleRow(String icon, String title, String sub, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(13), dp(14), dp(13));
        row.setBackground(withRipple(makeCard(Color.TRANSPARENT, 14), pal.ripple));
        row.setOnClickListener(l);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(sfIcon(icon, 16, pal.textStrong));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(makeCard(pal.surface2, 9));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(32), dp(32));
        ilp.setMarginEnd(dp(12));
        row.addView(iv, ilp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(pal.textStrong);
        t1.setTextSize(14f);
        t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        col.addView(t1);
        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextColor(pal.muted);
        t2.setTextSize(11.5f);
        col.addView(t2);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout track = new FrameLayout(this);
        track.setPadding(dp(2), dp(2), dp(2), dp(2));
        View thumb = new View(this);
        track.addView(thumb, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER_VERTICAL));
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(dp(46), dp(26));
        trlp.setMarginStart(dp(10));
        row.addView(track, trlp);

        return new View[]{ row, track, thumb };
    }

    private void styleToggle(View track, View thumb, boolean on) {
        track.setBackground(makeCard(on ? pal.accentBg : pal.pillBg, 99));
        thumb.setBackground(makeCard(on ? pal.accentInk : pal.textSoft, 99));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) thumb.getLayoutParams();
        lp.gravity = Gravity.CENTER_VERTICAL | (on ? Gravity.END : Gravity.START);
        thumb.setLayoutParams(lp);
    }

    private void refreshUiStats() {
        SmartMediaCompressor.CompressStats st = SmartMediaCompressor.getStats(this);
        savedHeroTxt.setText(TalqaHubData.fmtBytes(st.totalSavedBytes));
        savedSubTxt.setText(st.photosCompressed + " " + t("photos", "\u0635\u0648\u0631\u0629") + " \u00b7 "
                + st.videosCompressed + " " + t("videos", "\u0641\u064a\u062f\u064a\u0648") + " \u00b7 "
                + t("100% On-Device", "100% \u0639\u0644\u0649 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644"));

        styleToggle(photoToggleTrack, photoToggleThumb, st.autoPhotos);
        styleToggle(videoToggleTrack, videoToggleThumb, st.autoVideos);

        boolean isBal = st.qualityMode == SmartMediaCompressor.MODE_BALANCED;
        modeBalBtn.setBackground(isBal ? makeCard(pal.accentBg, 99) : null);
        modeBalBtn.setTextColor(isBal ? pal.accentInk : pal.muted);
        modeMaxBtn.setBackground(!isBal ? makeCard(pal.accentBg, 99) : null);
        modeMaxBtn.setTextColor(!isBal ? pal.accentInk : pal.muted);

        modeDescTxt.setText(isBal
                ? t("Photos up to 2.5K (84%) & Videos up to 1080p HW H.264. Virtually identical to original to the eye, saves 45–70%.",
                    "\u0635\u0648\u0631 \u062d\u062a\u0649 2.5K (84%) \u0648\u0641\u064a\u062f\u064a\u0648 \u062d\u062a\u0649 1080p \u0628\u0645\u0639\u0627\u0644\u062c \u0627\u0644\u0647\u0627\u0631\u062f\u0648\u064a\u0631. \u0646\u0641\u0633 \u0627\u0644\u062c\u0648\u062f\u0629 \u0644\u0644\u0639\u064a\u0646 \u062a\u0642\u0631\u064a\u0628\u0627\u064b \u0648\u064a\u0648\u0641\u0651\u0631 45–70%.")
                : t("Photos up to 1080p (76%) & Videos up to 720p HW H.264. Maximum storage savings (60–80%) while staying crisp on mobile.",
                    "\u0635\u0648\u0631 \u062d\u062a\u0649 1080p (76%) \u0648\u0641\u064a\u062f\u064a\u0648 \u062d\u062a\u0649 720p. \u0623\u0642\u0635\u0649 \u062a\u0648\u0641\u064a\u0631 \u0644\u0644\u0645\u0633\u0627\u062d\u0629 (60–80%) \u0645\u0639 \u062c\u0648\u062f\u0629 \u0648\u0627\u0636\u062d\u0629 \u0639\u0644\u0649 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644."));
    }

    private void scanLibraryAsync() {
        scanSummaryTxt.setText(t("Scanning gallery...", "\u062c\u0627\u0631\u064a \u0641\u062d\u0635 \u0627\u0644\u0645\u0639\u0631\u0636..."));
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final SmartMediaCompressor.ScanSummary s = SmartMediaCompressor.scanCompressibleMedia(SmartCompressActivity.this);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!alive) return;
                        long totBytes = s.totalPhotoBytes + s.totalVideoBytes;
                        scanSummaryTxt.setText(t("Ready: ", "\u062c\u0627\u0647\u0632 \u0644\u0644\u0636\u063a\u0637: ")
                                + s.photoCount + " " + t("photos", "\u0635\u0648\u0631\u0629") + " \u00b7 "
                                + s.videoCount + " " + t("videos", "\u0641\u064a\u062f\u064a\u0648")
                                + " (" + TalqaHubData.fmtBytes(totBytes) + ")");
                    }
                });
            }
        });
    }

    private void syncBatchUi() {
        if (SmartMediaCompressor.isBatchRunning()) {
            batchProgressTxt.setVisibility(View.VISIBLE);
            batchProgTrack.setVisibility(View.VISIBLE);
            compressAllBtn.setText(t("Stop Compression", "\u0625\u064a\u0642\u0627\u0641 \u0627\u0644\u0636\u063a\u0637"));
            compressAllBtn.setBackground(withRipple(makeCard(pal.dangerBg, 99), pal.ripple));
            compressAllBtn.setTextColor(pal.danger);
        } else {
            batchProgressTxt.setVisibility(View.GONE);
            batchProgTrack.setVisibility(View.GONE);
            compressAllBtn.setText(t("Compress All Now", "\u0636\u063a\u0637 \u0627\u0644\u0642\u062f\u064a\u0645 \u0643\u0644\u0647 \u0627\u0644\u0622\u0646"));
            compressAllBtn.setBackground(withRipple(makeCard(pal.accentBg, 99), pal.rippleOnAccent));
            compressAllBtn.setTextColor(pal.accentInk);
        }
    }

    private void startBatch(boolean doPhotos, boolean doVideos) {
        if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            Toast.makeText(this, t("All Files Access permission is required to compress files in place.",
                    "\u064a\u0644\u0632\u0645 \u0625\u0630\u0646 \u0627\u0644\u0648\u0635\u0648\u0644 \u0644\u0643\u0644 \u0627\u0644\u0645\u0644\u0641\u0627\u062a \u0644\u0636\u063a\u0637 \u0627\u0644\u0645\u0644\u0641\u0627\u062a \u0641\u064a \u0645\u0643\u0627\u0646\u0647\u0627."), Toast.LENGTH_LONG).show();
            return;
        }
        batchProgressTxt.setVisibility(View.VISIBLE);
        batchProgTrack.setVisibility(View.VISIBLE);
        compressAllBtn.setText(t("Stop Compression", "\u0625\u064a\u0642\u0627\u0641 \u0627\u0644\u0636\u063a\u0637"));
        compressAllBtn.setBackground(withRipple(makeCard(pal.dangerBg, 99), pal.ripple));
        compressAllBtn.setTextColor(pal.danger);

        SmartMediaCompressor.runBatchCompressAsync(this, doPhotos, doVideos, new SmartMediaCompressor.BatchListener() {
            @Override public void onProgress(int done, int total, String currentName, long sessionSavedBytes) {
                if (!alive) return;
                batchProgressTxt.setText((done + 1) + "/" + total + " \u00b7 " + currentName
                        + (sessionSavedBytes > 0 ? (" \u00b7 -" + TalqaHubData.fmtBytes(sessionSavedBytes)) : ""));
                int trackW = batchProgTrack.getWidth();
                if (trackW > 0 && total > 0) {
                    int fillW = Math.max(dp(8), Math.round(trackW * ((float) (done + 1) / (float) total)));
                    batchProgFill.setLayoutParams(new FrameLayout.LayoutParams(fillW, dp(5)));
                }
                refreshUiStats();
            }

            @Override public void onFinished(int compressedCount, long sessionSavedBytes, boolean cancelled) {
                if (!alive) return;
                batchProgressTxt.setVisibility(View.GONE);
                batchProgTrack.setVisibility(View.GONE);
                compressAllBtn.setText(t("Compress All Now", "\u0636\u063a\u0637 \u0627\u0644\u0642\u062f\u064a\u0645 \u0643\u0644\u0647 \u0627\u0644\u0622\u0646"));
                compressAllBtn.setBackground(withRipple(makeCard(pal.accentBg, 99), pal.rippleOnAccent));
                compressAllBtn.setTextColor(pal.accentInk);
                refreshUiStats();
                scanLibraryAsync();
                String msg = compressedCount > 0
                        ? t("Done! Saved " + TalqaHubData.fmtBytes(sessionSavedBytes), "\u062a\u0645! \u0648\u0641\u0651\u0631\u062a " + TalqaHubData.fmtBytes(sessionSavedBytes))
                        : (cancelled ? t("Stopped", "\u062a\u0645 \u0627\u0644\u0625\u064a\u0642\u0627\u0641") : t("All media already optimized ✓", "\u0643\u0644 \u0627\u0644\u0645\u0644\u0641\u0627\u062a \u0645\u0636\u063a\u0648\u0637\u0629 \u0628\u0627\u0644\u0641\u0639\u0644 \u2713"));
                Toast.makeText(SmartCompressActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }
}
