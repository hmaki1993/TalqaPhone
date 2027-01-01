package com.talqaphone.app;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.media.ExifInterface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@SuppressWarnings("deprecation")
public class ScanDocActivity extends Activity implements SurfaceHolder.Callback {
    private static final int REQ_CAM = 2001;
    public static volatile ScanDocActivity activeInstance = null;

    private Camera camera;
    private SurfaceView surfaceView;
    private FrameLayout previewHost;
    private IosScannerOverlay finderOverlay;
    private View shutterFlash;
    private TextView livePillTxt;
    private View liveDot;
    private TextView hintPill;
    private FrameLayout shutterBtn;
    private View shutterInner;
    private FrameLayout thumbSlot;
    private ImageView lastThumbImg;
    private TextView thumbBadge;
    private TextView doneBtn;
    private CircleIconBtn flashBtn;
    private CircleIconBtn gridBtn;

    private String scanId = "";
    private String extraPcHost = "";
    private int extraPcPort = 8780;
    private String extraToken = "";
    private int pageCount = 0;
    private final AtomicInteger pendingUploads = new AtomicInteger(0);
    private boolean flashOn = false;
    private boolean gridOn = false;
    private volatile boolean capturing = false;
    private boolean surfaceReady = false;
    private boolean stateReported = false;
    private int camRotationDeg = 90;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExecutorService uploadExec;

    public static void cancelFromPc() {
        final ScanDocActivity act = activeInstance;
        if (act != null) {
            act.mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    act.stateReported = true;
                    act.releaseCam();
                    if (!act.isFinishing() && !act.isDestroyed()) {
                        act.finish();
                        act.overridePendingTransition(0, android.R.anim.fade_out);
                    }
                }
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = this;
        TalqaTheme.applyLayoutDirection(this);
        uploadExec = Executors.newSingleThreadExecutor();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        if (getIntent() != null) applyScanIntent(getIntent());
        if (scanId == null || scanId.isEmpty()) scanId = String.valueOf(System.currentTimeMillis());
        if (extraPcHost == null) extraPcHost = "";
        if (extraToken == null) extraToken = "";

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Edge-to-edge full-screen camera preview
        previewHost = new FrameLayout(this);
        previewHost.setBackgroundColor(Color.BLACK);
        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        FrameLayout.LayoutParams svp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        svp.gravity = Gravity.CENTER;
        previewHost.addView(surfaceView, svp);
        root.addView(previewHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Authentic iOS VisionKit document frame + tap-to-focus reticle overlay
        finderOverlay = new IosScannerOverlay(this);
        finderOverlay.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_UP) {
                    finderOverlay.showFocusAt(ev.getX(), ev.getY());
                    triggerTapFocus(ev.getX(), ev.getY());
                }
                return true;
            }
        });
        root.addView(finderOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Crisp shutter flash veil
        shutterFlash = new View(this);
        shutterFlash.setBackgroundColor(Color.WHITE);
        shutterFlash.setAlpha(0f);
        root.addView(shutterFlash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top iOS frosted gradient bar
        final LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(18), dp(22), dp(18), dp(18));
        GradientDrawable topGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#B8000000"), Color.TRANSPARENT});
        topBar.setBackground(topGrad);

        CircleIconBtn closeBtn = new CircleIconBtn(this, CircleIconBtn.ICON_CLOSE);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                finishWithState("cancelled");
            }
        });
        topBar.addView(closeBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        // Center live connection pill
        FrameLayout midWrap = new FrameLayout(this);
        LinearLayout livePill = new LinearLayout(this);
        livePill.setOrientation(LinearLayout.HORIZONTAL);
        livePill.setGravity(Gravity.CENTER_VERTICAL);
        livePill.setPadding(dp(13), dp(7), dp(14), dp(7));
        GradientDrawable lpBg = new GradientDrawable();
        lpBg.setColor(Color.parseColor("#8814161D"));
        lpBg.setStroke(dp(1), Color.parseColor("#2AFFFFFF"));
        lpBg.setCornerRadius(dp(99));
        livePill.setBackground(lpBg);

        liveDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(Color.parseColor("#F4F4F5"));
        liveDot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.setMarginEnd(dp(7));
        livePill.addView(liveDot, dotLp);

        livePillTxt = new TextView(this);
        livePillTxt.setText(TalqaTheme.t(this, "TalqaPhone · Live", "TalqaPhone · \u0645\u0628\u0627\u0634\u0631"));
        livePillTxt.setTextColor(Color.WHITE);
        livePillTxt.setTextSize(12.5f);
        livePillTxt.setTypeface(TalqaTheme.fontBold(ScanDocActivity.this));
        livePill.addView(livePillTxt);

        FrameLayout.LayoutParams mplp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mplp.gravity = Gravity.CENTER;
        midWrap.addView(livePill, mplp);
        topBar.addView(midWrap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Right controls: Grid + Flash
        LinearLayout rightCtrls = new LinearLayout(this);
        rightCtrls.setOrientation(LinearLayout.HORIZONTAL);
        rightCtrls.setGravity(Gravity.CENTER_VERTICAL);

        gridBtn = new CircleIconBtn(this, CircleIconBtn.ICON_GRID);
        gridBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                gridOn = !gridOn;
                gridBtn.setActive(gridOn);
                finderOverlay.setShowGrid(gridOn);
            }
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(40), dp(40));
        glp.setMarginEnd(dp(8));
        rightCtrls.addView(gridBtn, glp);

        flashBtn = new CircleIconBtn(this, CircleIconBtn.ICON_FLASH);
        flashBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                toggleFlash();
            }
        });
        rightCtrls.addView(flashBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        topBar.addView(rightCtrls);

        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom iOS Camera Deck
        final LinearLayout botWrap = new LinearLayout(this);
        botWrap.setOrientation(LinearLayout.VERTICAL);
        botWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        botWrap.setPadding(dp(24), dp(22), dp(24), dp(28));
        GradientDrawable botGrad = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.parseColor("#E0000000"), Color.parseColor("#88000000"), Color.TRANSPARENT});
        botWrap.setBackground(botGrad);

        hintPill = new TextView(this);
        hintPill.setText(TalqaTheme.t(this, "Position document inside frame", "\u0636\u0639 \u0627\u0644\u0645\u0633\u062a\u0646\u062f \u062f\u0627\u062e\u0644 \u0627\u0644\u0625\u0637\u0627\u0631"));
        hintPill.setTextColor(Color.parseColor("#F4F4F5"));
        hintPill.setTextSize(12.5f);
        hintPill.setTypeface(TalqaTheme.fontMedium(ScanDocActivity.this));
        hintPill.setPadding(dp(15), dp(7), dp(15), dp(7));
        GradientDrawable hpBg = new GradientDrawable();
        hpBg.setColor(Color.parseColor("#8814161D"));
        hpBg.setStroke(dp(1), Color.parseColor("#24FFFFFF"));
        hpBg.setCornerRadius(dp(99));
        hintPill.setBackground(hpBg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(22);
        botWrap.addView(hintPill, hlp);

        LinearLayout deckRow = new LinearLayout(this);
        deckRow.setOrientation(LinearLayout.HORIZONTAL);
        deckRow.setGravity(Gravity.CENTER_VERTICAL);

        // Bottom-left: Live Stacked Thumbnail Preview + Badge
        FrameLayout leftSlot = new FrameLayout(this);
        thumbSlot = new FrameLayout(this);
        thumbSlot.setVisibility(View.INVISIBLE);
        thumbSlot.setClipChildren(false);

        FrameLayout thumbCard = new FrameLayout(this);
        GradientDrawable tcBg = new GradientDrawable();
        tcBg.setColor(Color.parseColor("#1A1C22"));
        tcBg.setStroke(dp(2), Color.WHITE);
        tcBg.setCornerRadius(dp(10));
        thumbCard.setBackground(tcBg);
        thumbCard.setClipToOutline(true);

        lastThumbImg = new ImageView(this);
        lastThumbImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbCard.addView(lastThumbImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(dp(46), dp(58));
        cardLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        cardLp.leftMargin = dp(4);
        thumbSlot.addView(thumbCard, cardLp);

        thumbBadge = new TextView(this);
        thumbBadge.setText("0");
        thumbBadge.setTextColor(Color.parseColor("#09090B"));
        thumbBadge.setTextSize(11f);
        thumbBadge.setTypeface(TalqaTheme.fontBold(ScanDocActivity.this));
        thumbBadge.setGravity(Gravity.CENTER);
        GradientDrawable tbBg = new GradientDrawable();
        tbBg.setShape(GradientDrawable.OVAL);
        tbBg.setColor(Color.WHITE);
        thumbBadge.setBackground(tbBg);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(dp(22), dp(22));
        badgeLp.gravity = Gravity.TOP | Gravity.END;
        thumbSlot.addView(thumbBadge, badgeLp);

        FrameLayout.LayoutParams tsLp = new FrameLayout.LayoutParams(dp(58), dp(64));
        tsLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        leftSlot.addView(thumbSlot, tsLp);
        deckRow.addView(leftSlot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Bottom-center: Iconic iOS Shutter Button
        shutterBtn = new FrameLayout(this);
        GradientDrawable outerRing = new GradientDrawable();
        outerRing.setColor(Color.TRANSPARENT);
        outerRing.setStroke(dp(4), Color.WHITE);
        outerRing.setShape(GradientDrawable.OVAL);
        shutterBtn.setBackground(outerRing);

        shutterInner = new View(this);
        GradientDrawable innerCircle = new GradientDrawable();
        innerCircle.setColor(Color.WHITE);
        innerCircle.setShape(GradientDrawable.OVAL);
        shutterInner.setBackground(innerCircle);
        FrameLayout.LayoutParams sip = new FrameLayout.LayoutParams(dp(60), dp(60));
        sip.gravity = Gravity.CENTER;
        shutterBtn.addView(shutterInner, sip);
        shutterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                capturePageInstant();
            }
        });
        deckRow.addView(shutterBtn, new LinearLayout.LayoutParams(dp(76), dp(76)));

        // Bottom-right: Sleek White iOS Done Pill
        FrameLayout rightSlot = new FrameLayout(this);
        doneBtn = new TextView(this);
        doneBtn.setText(TalqaTheme.t(this, "Done", "\u062a\u0645"));
        doneBtn.setTextColor(Color.parseColor("#09090B"));
        doneBtn.setTextSize(14f);
        doneBtn.setTypeface(TalqaTheme.fontBold(ScanDocActivity.this));
        doneBtn.setPadding(dp(20), dp(11), dp(20), dp(11));
        GradientDrawable dbBg = new GradientDrawable();
        dbBg.setColor(Color.WHITE);
        dbBg.setCornerRadius(dp(99));
        doneBtn.setBackground(TalqaTheme.ripple(dbBg, Color.parseColor("#26000000")));
        doneBtn.setVisibility(View.INVISIBLE);
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                finishWithState("done");
            }
        });
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        rightSlot.addView(doneBtn, dlp);
        deckRow.addView(rightSlot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        botWrap.addView(deckRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(botWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    topBar.setPadding(dp(18), dp(12) + insets.getSystemWindowInsetTop(), dp(18), dp(18));
                    botWrap.setPadding(dp(24), dp(22), dp(24), dp(20) + insets.getSystemWindowInsetBottom());
                    return insets;
                }
            });
        }

        setContentView(root);

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
        }
    }

    private void triggerTapFocus(float tx, float ty) {
        if (camera == null || capturing) return;
        try {
            camera.cancelAutoFocus();
            try {
                Camera.Parameters p = camera.getParameters();
                if (p.getMaxNumFocusAreas() > 0 && finderOverlay != null && finderOverlay.getWidth() > 0 && finderOverlay.getHeight() > 0) {
                    int cx = Math.round((tx / finderOverlay.getWidth()) * 2000f - 1000f);
                    int cy = Math.round((ty / finderOverlay.getHeight()) * 2000f - 1000f);
                    android.graphics.Rect area = new android.graphics.Rect(
                            Math.max(-1000, cx - 150), Math.max(-1000, cy - 150),
                            Math.min(1000, cx + 150), Math.min(1000, cy + 150));
                    p.setFocusAreas(java.util.Collections.singletonList(new Camera.Area(area, 800)));
                }
                List<String> modes = p.getSupportedFocusModes();
                if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                }
                camera.setParameters(p);
            } catch (Exception ignored) {}
            camera.autoFocus(new Camera.AutoFocusCallback() {
                @Override
                public void onAutoFocus(boolean success, Camera cam) {
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (camera != null) {
                                try {
                                    Camera.Parameters p = camera.getParameters();
                                    List<String> modes = p.getSupportedFocusModes();
                                    if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                                        p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                                        camera.setParameters(p);
                                    }
                                } catch (Exception ignored) {}
                            }
                        }
                    }, 2200L);
                }
            });
        } catch (Exception ignored) {}
    }

    private void toggleFlash() {
        if (camera == null) return;
        try {
            Camera.Parameters p = camera.getParameters();
            List<String> modes = p.getSupportedFlashModes();
            if (modes != null && modes.contains(Camera.Parameters.FLASH_MODE_TORCH)) {
                flashOn = !flashOn;
                p.setFlashMode(flashOn ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
                camera.setParameters(p);
                flashBtn.setActive(flashOn);
            }
        } catch (Exception ignored) {}
    }

    // Rocket-fast iOS shutter: 0ms autofocus stall + async upload queue!
    private void capturePageInstant() {
        if (camera == null || capturing) return;
        capturing = true;

        shutterInner.animate().scaleX(0.84f).scaleY(0.84f).setDuration(80).withEndAction(new Runnable() {
            @Override
            public void run() {
                shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(140)
                        .setInterpolator(new OvershootInterpolator(1.6f)).start();
            }
        }).start();

        try {
            camera.takePicture(null, null, new Camera.PictureCallback() {
                @Override
                public void onPictureTaken(final byte[] data, Camera cam) {
                    shutterFlash.setAlpha(0.55f);
                    shutterFlash.animate().alpha(0f).setDuration(180).start();
                    try { cam.startPreview(); } catch (Exception ignored) {}
                    // Unlock shutter immediately so user can rapid-fire pages like iOS Notes!
                    capturing = false;
                    queueUploadPage(data);
                }
            });
        } catch (Exception e) {
            capturing = false;
            hintPill.setText(TalqaTheme.t(this, "Tap shutter to try again", "\u0627\u0636\u063a\u0637 \u0627\u0644\u062a\u0635\u0648\u064a\u0631 \u0644\u0644\u0645\u062d\u0627\u0648\u0644\u0629 \u0645\u0631\u0629 \u0623\u062e\u0631\u0649"));
        }
    }

    private int readExifRotation(byte[] jpeg) {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpeg));
                int ori = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED);
                if (ori == ExifInterface.ORIENTATION_ROTATE_90) return 90;
                if (ori == ExifInterface.ORIENTATION_ROTATE_180) return 180;
                if (ori == ExifInterface.ORIENTATION_ROTATE_270) return 270;
                if (ori == ExifInterface.ORIENTATION_NORMAL) return 0;
            } catch (Exception ignored) {}
        }
        return camRotationDeg;
    }

    private void queueUploadPage(final byte[] rawJpeg) {
        if (rawJpeg == null || rawJpeg.length == 0) return;
        int pend = pendingUploads.incrementAndGet();
        livePillTxt.setText(pend > 1
                ? TalqaTheme.t(this, "Sending " + pend + " pages...", "\u062c\u0627\u0631\u064a \u0625\u0631\u0633\u0627\u0644 " + pend + " \u0635\u0641\u062d\u0627\u062a...")
                : TalqaTheme.t(this, "Sending to PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."));

        uploadExec.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                Bitmap miniThumb = null;
                try {
                    int rotDeg = readExifRotation(rawJpeg);
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.length, opts);
                    int sample = 1;
                    int maxDim = 2200;
                    while ((opts.outWidth / (sample * 2)) >= maxDim || (opts.outHeight / (sample * 2)) >= maxDim) {
                        sample *= 2;
                    }
                    Bitmap bmp = null;
                    for (int attempt = 0; attempt < 2 && bmp == null; attempt++) {
                        try {
                            BitmapFactory.Options decOpts = new BitmapFactory.Options();
                            decOpts.inSampleSize = sample * (attempt == 0 ? 1 : 2);
                            bmp = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.length, decOpts);
                        } catch (OutOfMemoryError oom) {
                            System.gc();
                        }
                    }
                    if (bmp != null) {
                        if (rotDeg != 0) {
                            Matrix m = new Matrix();
                            m.postRotate(rotDeg);
                            Bitmap rot = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                            if (rot != bmp) bmp.recycle();
                            bmp = rot;
                        }
                        if (bmp.getWidth() > maxDim || bmp.getHeight() > maxDim) {
                            float sc = Math.min((float) maxDim / bmp.getWidth(), (float) maxDim / bmp.getHeight());
                            Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * sc), Math.round(bmp.getHeight() * sc), true);
                            if (scaled != bmp) bmp.recycle();
                            bmp = scaled;
                        }
                        // Clean A4 framing crop matching the viewfinder brackets
                        int bw = bmp.getWidth(), bh = bmp.getHeight();
                        int cw = Math.round(bw * 0.88f);
                        int ch = Math.min(Math.round(bh * 0.76f), Math.round(cw * 1.40f));
                        int cx = Math.max(0, (bw - cw) / 2);
                        int cy = Math.max(0, (bh - ch) / 2);
                        if (cw > 200 && ch > 200 && cx + cw <= bw && cy + ch <= bh) {
                            Bitmap cropped = Bitmap.createBitmap(bmp, cx, cy, cw, ch);
                            if (cropped != bmp) bmp.recycle();
                            bmp = cropped;
                        }

                        // Create tiny crisp thumbnail for the iOS bottom-left stacked preview
                        try {
                            int tw = 160;
                            int th = Math.max(160, Math.round((float) bmp.getHeight() * tw / Math.max(1, bmp.getWidth())));
                            miniThumb = Bitmap.createScaledBitmap(bmp, tw, th, true);
                        } catch (Exception ignored) {}

                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos);
                        bmp.recycle();
                        byte[] finalBytes = baos.toByteArray();

                        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                        String baseUrl = TalqaLinkManager.getActivePcBaseUrl(ScanDocActivity.this);
                        String edgeIp = prefs.getString("remote_edge_ip", "");
                        String token = prefs.getString("token", "");
                        if (baseUrl.isEmpty() && !extraPcHost.isEmpty()) {
                            int pcPort = extraPcPort > 0 ? extraPcPort : 8780;
                            baseUrl = "http://" + extraPcHost + ":" + pcPort;
                            token = extraToken;
                        }
                        if (!baseUrl.isEmpty()) {
                            String encScanId = URLEncoder.encode(scanId, "UTF-8");
                            int code = RemoteRendezvous.postWithDnsFallback(
                                    baseUrl + "/api/scan-upload?scanId=" + encScanId,
                                    edgeIp, token, "image/jpeg", finalBytes, 20000);
                            ok = (code == 200);
                        }
                    }
                } catch (Exception ignored) {}

                final boolean finalOk = ok;
                final Bitmap finalThumb = miniThumb;
                final int left = pendingUploads.decrementAndGet();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            if (finalThumb != null) finalThumb.recycle();
                            return;
                        }
                        if (finalOk) {
                            pageCount++;
                            if (finalThumb != null) lastThumbImg.setImageBitmap(finalThumb);
                            thumbBadge.setText(String.valueOf(pageCount));
                            if (thumbSlot.getVisibility() != View.VISIBLE) {
                                thumbSlot.setVisibility(View.VISIBLE);
                                thumbSlot.setScaleX(0.6f);
                                thumbSlot.setScaleY(0.6f);
                                thumbSlot.setAlpha(0f);
                                thumbSlot.animate().scaleX(1f).scaleY(1f).alpha(1f)
                                        .setDuration(240).setInterpolator(new OvershootInterpolator(1.4f)).start();
                            } else {
                                thumbSlot.animate().scaleX(1.12f).scaleY(1.12f).setDuration(90).withEndAction(new Runnable() {
                                    @Override
                                    public void run() {
                                        thumbSlot.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                                    }
                                }).start();
                            }
                            if (doneBtn.getVisibility() != View.VISIBLE) {
                                doneBtn.setVisibility(View.VISIBLE);
                                doneBtn.setAlpha(0f);
                                doneBtn.setScaleX(0.85f);
                                doneBtn.setScaleY(0.85f);
                                doneBtn.animate().alpha(1f).scaleX(1f).scaleY(1f)
                                        .setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
                            }
                            hintPill.setText(TalqaTheme.t(ScanDocActivity.this,
                                    "Page " + pageCount + " sent · Snap another or tap Done",
                                    "\u062a\u0645 \u0625\u0631\u0633\u0627\u0644 \u0635\u0641\u062d\u0629 " + pageCount + " \u00b7 \u0635\u0648\u0651\u0631 \u0623\u062e\u0631\u0649 \u0623\u0648 \u0627\u0636\u063a\u0637 \u062a\u0645"));
                            livePillTxt.setText(left > 0
                                    ? TalqaTheme.t(ScanDocActivity.this, "Sending " + left + "...", "\u062c\u0627\u0631\u064a \u0625\u0631\u0633\u0627\u0644 " + left + "...")
                                    : TalqaTheme.t(ScanDocActivity.this, "TalqaPhone · Live", "TalqaPhone · \u0645\u0628\u0627\u0634\u0631"));
                        } else {
                            if (finalThumb != null) finalThumb.recycle();
                            livePillTxt.setText(TalqaTheme.t(ScanDocActivity.this, "Connection issue", "\u0645\u0634\u0643\u0644\u0629 \u0641\u064a \u0627\u0644\u0627\u062a\u0635\u0627\u0644"));
                            hintPill.setText(TalqaTheme.t(ScanDocActivity.this, "Could not reach PC — check connection", "\u062a\u0639\u0630\u0631 \u0627\u0644\u0648\u0635\u0648\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2014 \u062a\u062d\u0642\u0642 \u0645\u0646 \u0627\u0644\u0627\u062a\u0635\u0627\u0644"));
                        }
                    }
                });
            }
        });
    }

    private void notifyPcStateAsync(final String state) {
        if (stateReported) return;
        stateReported = true;
        final String sid = scanId;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if ("done".equals(state)) {
                        long waitStart = System.currentTimeMillis();
                        while (pendingUploads.get() > 0 && System.currentTimeMillis() - waitStart < 8000L) {
                            try { Thread.sleep(120L); } catch (InterruptedException ignored) { break; }
                        }
                    }
                    SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    String baseUrl = TalqaLinkManager.getActivePcBaseUrl(ScanDocActivity.this);
                    String edgeIp = prefs.getString("remote_edge_ip", "");
                    String token = prefs.getString("token", "");
                    if (baseUrl.isEmpty() && !extraPcHost.isEmpty()) {
                        int pcPort = extraPcPort > 0 ? extraPcPort : 8780;
                        baseUrl = "http://" + extraPcHost + ":" + pcPort;
                        token = extraToken;
                    }
                    if (!baseUrl.isEmpty() && sid != null && !sid.isEmpty()) {
                        String url = baseUrl + "/api/scan-state?scanId=" + URLEncoder.encode(sid, "UTF-8")
                                + "&state=" + URLEncoder.encode(state, "UTF-8");
                        RemoteRendezvous.postWithDnsFallback(url, edgeIp, token, "application/json", "{}".getBytes("UTF-8"), 4000);
                    }
                } catch (Exception ignored) {}
            }
        }).start();
    }

    private void finishWithState(String state) {
        notifyPcStateAsync(state);
        releaseCam();
        finish();
        overridePendingTransition(0, android.R.anim.fade_out);
    }

    @Override
    public void onBackPressed() {
        finishWithState(pageCount > 0 ? "done" : "cancelled");
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        openCamera(holder);
    }

    private void openCamera(SurfaceHolder holder) {
        if (camera != null) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(0, info);
            int rot = getWindowManager().getDefaultDisplay().getRotation();
            int deg = (rot == android.view.Surface.ROTATION_90) ? 90
                    : (rot == android.view.Surface.ROTATION_180) ? 180
                    : (rot == android.view.Surface.ROTATION_270) ? 270 : 0;
            camRotationDeg = (info.orientation - deg + 360) % 360;

            camera = Camera.open(0);
            camera.setDisplayOrientation(camRotationDeg);
            Camera.Parameters params = camera.getParameters();
            List<String> modes = params.getSupportedFocusModes();
            if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            if (flashOn) {
                List<String> fModes = params.getSupportedFlashModes();
                if (fModes != null && fModes.contains(Camera.Parameters.FLASH_MODE_TORCH)) {
                    params.setFlashMode(Camera.Parameters.FLASH_MODE_TORCH);
                } else {
                    flashOn = false;
                    flashBtn.setActive(false);
                }
            }

            Camera.Size bestPrev = null;
            List<Camera.Size> prevSizes = params.getSupportedPreviewSizes();
            if (prevSizes != null && !prevSizes.isEmpty()) {
                for (Camera.Size s : prevSizes) {
                    if (s.width <= 1920 && s.width >= 960) {
                        if (bestPrev == null || s.width > bestPrev.width) bestPrev = s;
                    }
                }
                if (bestPrev == null) bestPrev = prevSizes.get(0);
                params.setPreviewSize(bestPrev.width, bestPrev.height);
            }

            List<Camera.Size> pSizes = params.getSupportedPictureSizes();
            if (pSizes != null && !pSizes.isEmpty()) {
                float targetRatio = bestPrev != null ? ((float) bestPrev.width / bestPrev.height) : (4f / 3f);
                Camera.Size bestPic = null;
                for (Camera.Size s : pSizes) {
                    if (s.width >= 1800 && s.width <= 3400) {
                        float r = (float) s.width / s.height;
                        if (Math.abs(r - targetRatio) < 0.25f) {
                            if (bestPic == null || s.width > bestPic.width) bestPic = s;
                        }
                    }
                }
                if (bestPic == null) {
                    for (Camera.Size s : pSizes) {
                        if (s.width <= 3400 && (bestPic == null || s.width > bestPic.width)) bestPic = s;
                    }
                }
                if (bestPic == null) bestPic = pSizes.get(0);
                params.setPictureSize(bestPic.width, bestPic.height);
            }

            params.setJpegQuality(92);
            camera.setParameters(params);

            // True iOS edge-to-edge aspect-fill (center crop, zero ugly black sidebars!)
            if (bestPrev != null && previewHost.getWidth() > 0 && previewHost.getHeight() > 0) {
                float pw = previewHost.getWidth();
                float ph = previewHost.getHeight();
                float camRatioPortrait = (float) bestPrev.width / (float) bestPrev.height;
                int targetW, targetH;
                if (ph / pw > camRatioPortrait) {
                    targetH = Math.round(ph);
                    targetW = Math.round(ph / camRatioPortrait);
                } else {
                    targetW = Math.round(pw);
                    targetH = Math.round(pw * camRatioPortrait);
                }
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetW, targetH);
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
            camera.setPreviewDisplay(holder);
            camera.startPreview();
        } catch (Exception e) {
            finishWithState("cancelled");
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releaseCam();
    }

    private void applyScanIntent(Intent intent) {
        if (intent == null) return;
        String sid = intent.getStringExtra("scanId");
        if (sid != null && !sid.isEmpty()) scanId = sid;
        String h = intent.getStringExtra("pcHost");
        if (h != null) extraPcHost = h;
        extraPcPort = intent.getIntExtra("pcPort", 8780);
        String tk = intent.getStringExtra("token");
        if (tk != null) extraToken = tk;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyScanIntent(intent);
        pageCount = 0;
        stateReported = false;
        if (doneBtn != null) doneBtn.setVisibility(View.INVISIBLE);
        if (thumbSlot != null) thumbSlot.setVisibility(View.INVISIBLE);
        if (hintPill != null) hintPill.setText("Position document inside frame");
        if (livePillTxt != null) livePillTxt.setText("TalqaPhone · Live");
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
        if (surfaceReady && camera == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera(surfaceView.getHolder());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacksAndMessages(null);
        capturing = false;
        releaseCam();
    }

    @Override
    protected void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        mainHandler.removeCallbacksAndMessages(null);
        notifyPcStateAsync(pageCount > 0 ? "done" : "cancelled");
        releaseCam();
        if (uploadExec != null) {
            try { uploadExec.shutdown(); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    private void releaseCam() {
        if (camera != null) {
            try {
                camera.stopPreview();
                camera.release();
            } catch (Exception ignored) {}
            camera = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_CAM && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (surfaceReady) openCamera(surfaceView.getHolder());
        } else {
            finishWithState("cancelled");
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // Crisp Apple iOS circular glass icon button (Close / Flash / Grid)
    private static class CircleIconBtn extends View {
        static final int ICON_CLOSE = 1;
        static final int ICON_FLASH = 2;
        static final int ICON_GRID = 3;

        private final int iconType;
        private boolean active = false;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path boltPath = new Path();
        private final float d;

        CircleIconBtn(Activity ctx, int type) {
            super(ctx);
            this.iconType = type;
            this.d = ctx.getResources().getDisplayMetrics().density;
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(d * 1f);
            iconPaint.setStrokeCap(Paint.Cap.ROUND);
            iconPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setActive(boolean on) {
            this.active = on;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - d;

            if (active && iconType == ICON_FLASH) {
                bgPaint.setColor(Color.parseColor("#FFD60A"));
                borderPaint.setColor(Color.TRANSPARENT);
            } else if (active) {
                bgPaint.setColor(Color.WHITE);
                borderPaint.setColor(Color.TRANSPARENT);
            } else {
                bgPaint.setColor(Color.parseColor("#7814161E"));
                borderPaint.setColor(Color.parseColor("#32FFFFFF"));
            }
            c.drawCircle(cx, cy, r, bgPaint);
            if (borderPaint.getColor() != Color.TRANSPARENT) {
                c.drawCircle(cx, cy, r, borderPaint);
            }

            int fg = active ? Color.parseColor("#09090B") : Color.WHITE;
            iconPaint.setColor(fg);

            if (iconType == ICON_CLOSE) {
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeWidth(d * 2.1f);
                float s = d * 6.2f;
                c.drawLine(cx - s, cy - s, cx + s, cy + s, iconPaint);
                c.drawLine(cx + s, cy - s, cx - s, cy + s, iconPaint);
            } else if (iconType == ICON_FLASH) {
                iconPaint.setStyle(Paint.Style.FILL);
                boltPath.reset();
                boltPath.moveTo(cx + d * 1.4f, cy - d * 8.2f);
                boltPath.lineTo(cx - d * 5.2f, cy + d * 1.0f);
                boltPath.lineTo(cx - d * 0.4f, cy + d * 1.0f);
                boltPath.lineTo(cx - d * 1.6f, cy + d * 8.2f);
                boltPath.lineTo(cx + d * 5.2f, cy - d * 1.0f);
                boltPath.lineTo(cx + d * 0.4f, cy - d * 1.0f);
                boltPath.close();
                c.drawPath(boltPath, iconPaint);
                if (!active) {
                    iconPaint.setStyle(Paint.Style.STROKE);
                    iconPaint.setStrokeWidth(d * 1.7f);
                    c.drawLine(cx - d * 6.5f, cy - d * 6.5f, cx + d * 6.5f, cy + d * 6.5f, iconPaint);
                }
            } else if (iconType == ICON_GRID) {
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeWidth(d * 1.5f);
                float s = d * 7f;
                float step = s * 0.66f;
                c.drawLine(cx - step / 2f, cy - s, cx - step / 2f, cy + s, iconPaint);
                c.drawLine(cx + step / 2f, cy - s, cx + step / 2f, cy + s, iconPaint);
                c.drawLine(cx - s, cy - step / 2f, cx + s, cy - step / 2f, iconPaint);
                c.drawLine(cx - s, cy + step / 2f, cx + s, cy + step / 2f, iconPaint);
            }
        }
    }

    // Authentic iOS VisionKit Document Frame + Rule-of-Thirds + Tap-to-Focus Reticle
    private static class IosScannerOverlay extends View {
        private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corner = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path scrimPath = new Path();
        private final Path cornerPath = new Path();
        private final RectF docRect = new RectF();
        private final RectF focusRect = new RectF();
        private final float d;

        private boolean showGrid = false;
        private float focusX = -1f, focusY = -1f;
        private float focusScale = 1f;
        private float focusAlpha = 0f;
        private ValueAnimator focusAnim;

        IosScannerOverlay(Activity ctx) {
            super(ctx);
            d = ctx.getResources().getDisplayMetrics().density;
            scrim.setColor(Color.parseColor("#44000000"));
            border.setColor(Color.parseColor("#38FFFFFF"));
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(d * 1f);
            corner.setColor(Color.WHITE);
            corner.setStyle(Paint.Style.STROKE);
            corner.setStrokeWidth(d * 3.4f);
            corner.setStrokeCap(Paint.Cap.ROUND);
            corner.setStrokeJoin(Paint.Join.ROUND);
            gridPaint.setColor(Color.parseColor("#30FFFFFF"));
            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(d * 0.9f);
            focusPaint.setColor(Color.parseColor("#F4F4F5"));
            focusPaint.setStyle(Paint.Style.STROKE);
            focusPaint.setStrokeWidth(d * 1.8f);
        }

        void setShowGrid(boolean on) {
            this.showGrid = on;
            invalidate();
        }

        void showFocusAt(float x, float y) {
            focusX = x;
            focusY = y;
            if (focusAnim != null) focusAnim.cancel();
            focusAnim = ValueAnimator.ofFloat(0f, 1f);
            focusAnim.setDuration(950);
            focusAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    float t = (Float) a.getAnimatedValue();
                    if (t < 0.25f) {
                        float k = t / 0.25f;
                        focusScale = 1.38f - 0.38f * k;
                        focusAlpha = k;
                    } else if (t < 0.72f) {
                        focusScale = 1f;
                        focusAlpha = 1f;
                    } else {
                        focusScale = 1f;
                        focusAlpha = Math.max(0f, 1f - (t - 0.72f) / 0.28f);
                    }
                    invalidate();
                }
            });
            focusAnim.start();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float dw = w * 0.86f;
            float dh = Math.min(h * 0.62f, dw * 1.40f);
            float left = (w - dw) / 2f;
            float top = (h - dh) / 2f - d * 24f;
            docRect.set(left, top, left + dw, top + dh);
            float rad = d * 18f;

            scrimPath.reset();
            scrimPath.addRect(0, 0, w, h, Path.Direction.CW);
            scrimPath.addRoundRect(docRect, rad, rad, Path.Direction.CCW);
            scrimPath.setFillType(Path.FillType.EVEN_ODD);
            c.drawPath(scrimPath, scrim);

            c.drawRoundRect(docRect, rad, rad, border);

            if (showGrid) {
                float x1 = left + dw / 3f, x2 = left + 2f * dw / 3f;
                float y1 = top + dh / 3f, y2 = top + 2f * dh / 3f;
                c.drawLine(x1, top + rad / 2f, x1, top + dh - rad / 2f, gridPaint);
                c.drawLine(x2, top + rad / 2f, x2, top + dh - rad / 2f, gridPaint);
                c.drawLine(left + rad / 2f, y1, left + dw - rad / 2f, y1, gridPaint);
                c.drawLine(left + rad / 2f, y2, left + dw - rad / 2f, y2, gridPaint);
            }

            // Crisp iOS rounded L-corner brackets
            float arm = d * 26f;
            float r = left + dw, b = top + dh;
            cornerPath.reset();
            // Top-left
            cornerPath.moveTo(left, top + arm);
            cornerPath.lineTo(left, top + rad);
            cornerPath.quadTo(left, top, left + rad, top);
            cornerPath.lineTo(left + arm, top);
            // Top-right
            cornerPath.moveTo(r - arm, top);
            cornerPath.lineTo(r - rad, top);
            cornerPath.quadTo(r, top, r, top + rad);
            cornerPath.lineTo(r, top + arm);
            // Bottom-right
            cornerPath.moveTo(r, b - arm);
            cornerPath.lineTo(r, b - rad);
            cornerPath.quadTo(r, b, r - rad, b);
            cornerPath.lineTo(r - arm, b);
            // Bottom-left
            cornerPath.moveTo(left + arm, b);
            cornerPath.lineTo(left + rad, b);
            cornerPath.quadTo(left, b, left, b - rad);
            cornerPath.lineTo(left, b - arm);
            c.drawPath(cornerPath, corner);

            // Tap-to-focus iOS reticle
            if (focusAlpha > 0.01f && focusX >= 0 && focusY >= 0) {
                float sz = d * 34f * focusScale;
                focusRect.set(focusX - sz, focusY - sz, focusX + sz, focusY + sz);
                focusPaint.setAlpha(Math.round(focusAlpha * 245));
                c.drawRoundRect(focusRect, d * 8f, d * 8f, focusPaint);
                float tick = d * 5f;
                c.drawLine(focusX, focusRect.top, focusX, focusRect.top + tick, focusPaint);
                c.drawLine(focusX, focusRect.bottom - tick, focusX, focusRect.bottom, focusPaint);
                c.drawLine(focusRect.left, focusY, focusRect.left + tick, focusY, focusPaint);
                c.drawLine(focusRect.right - tick, focusY, focusRect.right, focusY, focusPaint);
            }
        }
    }
}
