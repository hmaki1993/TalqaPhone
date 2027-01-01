package com.talqaphone.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public class QrScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private static final int REQ_CAM = 3001;
    private Camera camera;
    private FrameLayout previewHost;
    private SurfaceView surfaceView;
    private FinderOverlay finderOverlay;
    private TextView flashBtn;
    private MultiFormatReader reader;
    private volatile boolean scanned = false;
    private volatile boolean surfaceReady = false;
    private boolean flashOn = false;
    private boolean webLoginMode = false;
    private long lastDecodeTs = 0;
    private long lastBadQrToastTs = 0;
    private int prevWidth = 0;
    private int prevHeight = 0;
    private final ExecutorService decodeExec = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TalqaTheme.applyLayoutDirection(this);
        webLoginMode = "weblogin".equals(getIntent() != null ? getIntent().getStringExtra("qr_mode") : null);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        reader = new MultiFormatReader();
        Map<DecodeHintType, Object> hints = new HashMap<DecodeHintType, Object>();
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        previewHost = new FrameLayout(this);
        previewHost.setBackgroundColor(Color.BLACK);
        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (camera != null && !scanned) {
                    try {
                        camera.autoFocus(new Camera.AutoFocusCallback() {
                            @Override
                            public void onAutoFocus(boolean success, final Camera cam) {
                                surfaceView.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (camera != null && !scanned) {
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
                                }, 2000L);
                            }
                        });
                    } catch (Exception ignored) {}
                }
            }
        });
        FrameLayout.LayoutParams svp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        svp.gravity = Gravity.CENTER;
        previewHost.addView(surfaceView, svp);
        root.addView(previewHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        finderOverlay = new FinderOverlay(this);
        root.addView(finderOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final android.widget.ImageView backBtn = new android.widget.ImageView(this);
        backBtn.setImageDrawable(TalqaTheme.icon(this, "back", 18, Color.WHITE));
        backBtn.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        backBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.parseColor("#661C1F28"), 99), Color.parseColor("#33FFFFFF")));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        final FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.TOP | Gravity.START);
        backLp.topMargin = dp(20);
        backLp.setMarginStart(dp(16));
        root.addView(backBtn, backLp);

        final LinearLayout topWrap = new LinearLayout(this);
        topWrap.setOrientation(LinearLayout.VERTICAL);
        topWrap.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(this);
        title.setText(webLoginMode
                ? TalqaTheme.t(this, "Scan Laptop QR", "\u0635\u0648\u0651\u0631 QR \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628")
                : TalqaTheme.t(this, "Scan QR Code", "\u0645\u0633\u062d \u0631\u0645\u0632 QR"));
        title.setTextColor(Color.parseColor("#FFFFFF"));
        title.setTextSize(20f);
        title.setTypeface(TalqaTheme.fontBold(QrScanActivity.this));
        title.setGravity(Gravity.CENTER);
        topWrap.addView(title);

        TextView sub = new TextView(this);
        sub.setText(webLoginMode
                ? TalqaTheme.t(this, "Point camera at the QR on TalqaPhone Web", "\u0648\u062c\u0651\u0647 \u0627\u0644\u0643\u0627\u0645\u064a\u0631\u0627 \u0639\u0644\u0649 \u0631\u0645\u0632 QR \u0627\u0644\u0638\u0627\u0647\u0631 \u0639\u0644\u0649 \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628")
                : TalqaTheme.t(this, "Align the code from TalqaPhone PC inside the frame", "\u0636\u0639 \u0627\u0644\u0631\u0645\u0632 \u0627\u0644\u0638\u0627\u0647\u0631 \u0641\u064a TalqaPhone \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u062f\u0627\u062e\u0644 \u0627\u0644\u0625\u0637\u0627\u0631"));
        sub.setTextColor(Color.parseColor("#B4B8C5"));
        sub.setTextSize(13f);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(6);
        topWrap.addView(sub, sp);

        final FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.gravity = Gravity.TOP;
        tp.topMargin = dp(52);
        root.addView(topWrap, tp);

        final LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER);

        flashBtn = makeGlassButton(TalqaTheme.t(this, "Flash Off", "\u0627\u0644\u0641\u0644\u0627\u0634 \u0645\u0637\u0641\u0623"));
        flashBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { toggleFlash(); }
        });
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMarginEnd(dp(14));
        bottomBar.addView(flashBtn, flp);

        TextView cancelBtn = makeGlassButton(TalqaTheme.t(this, "Cancel", "\u0625\u0644\u063a\u0627\u0621"));
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { finish(); }
        });
        bottomBar.addView(cancelBtn);

        final FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        bp.bottomMargin = dp(42);
        root.addView(bottomBar, bp);

        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    tp.topMargin = dp(24) + insets.getSystemWindowInsetTop();
                    topWrap.setLayoutParams(tp);
                    backLp.topMargin = dp(16) + insets.getSystemWindowInsetTop();
                    backBtn.setLayoutParams(backLp);
                    bp.bottomMargin = dp(28) + insets.getSystemWindowInsetBottom();
                    bottomBar.setLayoutParams(bp);
                    return insets;
                }
            });
        }

        setContentView(root);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
        }
    }

    private TextView makeGlassButton(String txt) {
        TextView tv = new TextView(this);
        tv.setText(txt);
        tv.setTextColor(Color.parseColor("#F4F4F5"));
        tv.setTextSize(14f);
        tv.setTypeface(TalqaTheme.fontBold(QrScanActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(26), dp(12), dp(26), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#5514161D"));
        bg.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        bg.setCornerRadius(dp(99));
        tv.setBackground(bg);
        return tv;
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
                flashBtn.setText(flashOn ? TalqaTheme.t(this, "Flash On", "\u0627\u0644\u0641\u0644\u0627\u0634 \u0645\u0634\u063a\u0644") : TalqaTheme.t(this, "Flash Off", "\u0627\u0644\u0641\u0644\u0627\u0634 \u0645\u0637\u0641\u0623"));
            }
        } catch (Exception ignored) {}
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
            camera = Camera.open();
            camera.setDisplayOrientation(90);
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
                    flashBtn.setText(TalqaTheme.t(this, "Flash Off", "\u0627\u0644\u0641\u0644\u0627\u0634 \u0645\u0637\u0641\u0623"));
                }
            }

            List<Camera.Size> sizes = params.getSupportedPreviewSizes();
            Camera.Size best = null;
            if (sizes != null && !sizes.isEmpty()) {
                float screenRatio = previewHost.getWidth() > 0 && previewHost.getHeight() > 0
                        ? ((float) previewHost.getHeight() / previewHost.getWidth())
                        : (16f / 9f);
                float bestDiff = Float.MAX_VALUE;
                for (Camera.Size s : sizes) {
                    if (s.width <= 1280 && s.width >= 640) {
                        float r = (float) s.width / s.height;
                        float diff = Math.abs(r - screenRatio);
                        if (best == null || diff < bestDiff - 0.08f || (Math.abs(diff - bestDiff) < 0.08f && s.width > best.width)) {
                            best = s;
                            bestDiff = diff;
                        }
                    }
                }
                if (best == null) best = sizes.get(0);
                params.setPreviewSize(best.width, best.height);
                prevWidth = best.width;
                prevHeight = best.height;
            }
            camera.setParameters(params);

            if (best != null && previewHost.getWidth() > 0 && previewHost.getHeight() > 0) {
                float pw = previewHost.getWidth();
                float ph = previewHost.getHeight();
                float ratio = (float) best.width / (float) best.height;
                int targetW = Math.round(pw);
                int targetH = Math.round(pw * ratio);
                if (targetH < ph) {
                    targetH = Math.round(ph);
                    targetW = Math.round(ph / ratio);
                }
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetW, targetH);
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }

            camera.setPreviewDisplay(holder);
            int bufSize = (prevWidth * prevHeight * ImageFormat.getBitsPerPixel(params.getPreviewFormat())) / 8;
            if (bufSize > 0) {
                camera.addCallbackBuffer(new byte[bufSize]);
                camera.addCallbackBuffer(new byte[bufSize]);
                camera.setPreviewCallbackWithBuffer(this);
            } else {
                camera.setPreviewCallback(this);
            }
            camera.startPreview();
        } catch (Exception e) {
            finish();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releaseCam();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (surfaceReady && camera == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera(surfaceView.getHolder());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (finderOverlay != null) finderOverlay.stop();
        releaseCam();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { decodeExec.shutdownNow(); } catch (Exception ignored) {}
    }

    private void releaseCam() {
        if (camera != null) {
            try {
                camera.setPreviewCallbackWithBuffer(null);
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
            finish();
        }
    }

    @Override
    public void onPreviewFrame(final byte[] data, final Camera cam) {
        if (scanned || data == null || prevWidth <= 0 || prevHeight <= 0) {
            try { cam.addCallbackBuffer(data); } catch (Exception ignored) {}
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastDecodeTs < 100 || !decoding.compareAndSet(false, true)) {
            try { cam.addCallbackBuffer(data); } catch (Exception ignored) {}
            return;
        }
        lastDecodeTs = now;
        final int w = prevWidth, h = prevHeight;
        if (decodeExec.isShutdown()) {
            decoding.set(false);
            try { if (camera != null && !scanned) cam.addCallbackBuffer(data); } catch (Exception ignored) {}
            return;
        }
        try {
        decodeExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    // Crop luminance to center square (~72% of min dim) for super-fast QR decode
                    int side = Math.round(Math.min(w, h) * 0.75f);
                    int left = Math.max(0, (w - side) / 2);
                    int top = Math.max(0, (h - side) / 2);
                    PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(
                            data, w, h, left, top, side, side, false);
                    BinaryBitmap bmp = new BinaryBitmap(new HybridBinarizer(src));
                    Result res = reader.decodeWithState(bmp);
                    if (res != null && res.getText() != null) {
                        final String text = res.getText();
                        boolean validQr = webLoginMode ? text.startsWith("talqa://weblogin/") : text.startsWith("talqa://");
                        if (validQr) {
                            scanned = true;
                            if (finderOverlay != null) finderOverlay.stop();
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Intent out = new Intent();
                                    out.putExtra("qr", text);
                                    setResult(RESULT_OK, out);
                                    finish();
                                }
                            });
                        } else {
                            long t = System.currentTimeMillis();
                            if (t - lastBadQrToastTs > 2500L) {
                                lastBadQrToastTs = t;
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(QrScanActivity.this, TalqaTheme.t(QrScanActivity.this, "Not a TalqaPhone QR code", "\u0647\u0630\u0627 \u0644\u064a\u0633 \u0631\u0645\u0632 TalqaPhone"), Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    reader.reset();
                    decoding.set(false);
                    try {
                        if (camera != null && !scanned) cam.addCallbackBuffer(data);
                    } catch (Exception ignored) {}
                }
            }
        });
        } catch (Exception ignored) {
            decoding.set(false);
            try { if (camera != null && !scanned) cam.addCallbackBuffer(data); } catch (Exception ignored2) {}
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static class FinderOverlay extends View {
        private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hairline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corner = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint beam = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path scrimPath = new Path();
        private final Path clipPath = new Path();
        private final Path cornerPath = new Path();
        private final RectF boxRect = new RectF();
        private final RectF arcRect = new RectF();
        private final Matrix beamMatrix = new Matrix();
        private LinearGradient cachedGrad = null;
        private final float d;
        private volatile boolean running = true;

        void stop() { running = false; }

        FinderOverlay(Activity ctx) {
            super(ctx);
            d = ctx.getResources().getDisplayMetrics().density;
            scrim.setColor(Color.parseColor("#A8050609"));
            hairline.setColor(Color.parseColor("#2EFFFFFF"));
            hairline.setStyle(Paint.Style.STROKE);
            hairline.setStrokeWidth(d * 1f);
            corner.setColor(Color.parseColor("#FFFFFF"));
            corner.setStyle(Paint.Style.STROKE);
            corner.setStrokeWidth(d * 3.6f);
            corner.setStrokeCap(Paint.Cap.ROUND);
            corner.setStrokeJoin(Paint.Join.ROUND);

            float glowH = d * 26f;
            cachedGrad = new LinearGradient(
                    0f, -glowH, 0f, glowH,
                    new int[]{0x00FFFFFF, 0x22FFFFFF, 0x88FFFFFF, 0x22FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.35f, 0.5f, 0.65f, 1f},
                    Shader.TileMode.CLAMP);
            beam.setShader(cachedGrad);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float box = Math.min(w, h) * 0.64f;
            float left = (w - box) / 2f;
            float top = (h - box) / 2f;
            float right = left + box;
            float bottom = top + box;
            float r = d * 24f;
            float arm = d * 22f;

            boxRect.set(left, top, right, bottom);

            scrimPath.reset();
            scrimPath.setFillType(Path.FillType.EVEN_ODD);
            scrimPath.addRect(0, 0, w, h, Path.Direction.CW);
            scrimPath.addRoundRect(boxRect, r, r, Path.Direction.CW);
            c.drawPath(scrimPath, scrim);

            c.drawRoundRect(boxRect, r, r, hairline);

            c.save();
            clipPath.reset();
            clipPath.addRoundRect(boxRect, r, r, Path.Direction.CW);
            c.clipPath(clipPath);
            float phase = (SystemClock.uptimeMillis() % 2400L) / 2400f;
            float wave = (float) (0.5 - 0.5 * Math.cos(phase * Math.PI * 2.0));
            float scanY = top + (d * 12f) + wave * (box - d * 24f);
            float glowH = d * 26f;
            beamMatrix.setTranslate(0f, scanY);
            cachedGrad.setLocalMatrix(beamMatrix);
            c.drawRect(left, scanY - glowH, right, scanY + glowH, beam);
            c.restore();

            cornerPath.reset();
            cornerPath.moveTo(left, top + r + arm);
            cornerPath.lineTo(left, top + r);
            arcRect.set(left, top, left + 2 * r, top + 2 * r);
            cornerPath.arcTo(arcRect, 180f, 90f, false);
            cornerPath.lineTo(left + r + arm, top);

            cornerPath.moveTo(right - r - arm, top);
            cornerPath.lineTo(right - r, top);
            arcRect.set(right - 2 * r, top, right, top + 2 * r);
            cornerPath.arcTo(arcRect, 270f, 90f, false);
            cornerPath.lineTo(right, top + r + arm);

            cornerPath.moveTo(right, bottom - r - arm);
            cornerPath.lineTo(right, bottom - r);
            arcRect.set(right - 2 * r, bottom - 2 * r, right, bottom);
            cornerPath.arcTo(arcRect, 0f, 90f, false);
            cornerPath.lineTo(right - r - arm, bottom);

            cornerPath.moveTo(left + r + arm, bottom);
            cornerPath.lineTo(left + r, bottom);
            arcRect.set(left, bottom - 2 * r, left + 2 * r, bottom);
            cornerPath.arcTo(arcRect, 90f, 90f, false);
            cornerPath.lineTo(left, bottom - r - arm);

            c.drawPath(cornerPath, corner);
            if (running) postInvalidateOnAnimation();
        }
    }
}
