package com.talqaphone.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class RemotePcActivity extends Activity {
    private static final int TAB_SCREEN = 0;
    private static final int TAB_PAD = 1;
    private static final int TAB_CONTROLS = 2;

    // 0 = Eco (Data Saver), 1 = Fast (Balanced Wi-Fi), 2 = HD (Sharp)
    private static final int QUAL_ECO = 0;
    private static final int QUAL_FAST = 1;
    private static final int QUAL_HD = 2;

    // AnyDesk-style 3 Input Modes: 0 = Precision Touchpad, 1 = Direct Touch, 2 = Mobile Scroll
    private static final int INPUT_TOUCHPAD = 0;
    private static final int INPUT_DIRECT = 1;
    private static final int INPUT_SCROLL = 2;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService inputExec = Executors.newSingleThreadExecutor();
    private final ExecutorService editExec = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "TalqaEditFast");
            t.setDaemon(true);
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
            return t;
        }
    });
    private final ExecutorService infoExec = Executors.newSingleThreadExecutor();
    private volatile long lastKeyframeReqMs = 0L;
    private static final int HAPTIC_OPEN = 1;
    private static final int HAPTIC_TICK = 2;
    private static final int HAPTIC_CONFIRM = 3;
    private android.os.Vibrator tapticVibrator;
    private long lastTickHapticMs = 0L;
    private int lastStageColW = 0, lastStageColH = 0;
    private volatile boolean alive = false;
    private volatile boolean streaming = false;
    private volatile int qualityMode = QUAL_FAST;
    private volatile boolean qualityUserPicked = false;
    private volatile boolean pcOnline = false;
    private volatile boolean uiShowingOnline = false;
    private int inputMode = INPUT_TOUCHPAD;
    private volatile boolean dragLockActive = false;
    private volatile int liveFps = 0;
    private volatile int livePingMs = -1;
    private volatile long h264FpsWindowMs = 0L;
    private volatile int h264FrameCount = 0;
    private long lastBackPressMs = 0L;
    private volatile boolean privacyOn = false;
    private volatile String activeBaseUrl = "";
    private volatile String activeEdgeIp = "";
    private volatile long lastUserActionMs = 0L;
    private volatile String lastFrameHash = "";

    private String authToken = "";
    private String pcName = "PC";
    private String pcMac = "";
    private int activeTab = TAB_SCREEN;
    private boolean isLandscape = false;
    private boolean dockVisible = true;
    private boolean keyboardOpen = false;
    private volatile long lastManualKbHideMs = 0L;
    private int lastInsetTop = 0, lastInsetBottom = 0;
    private int lastInsetLeft = 0, lastInsetRight = 0;
    private int currentImeHeight = 0;
    private float lastTapNormX = 0.5f, lastTapNormY = 0.5f;

    // Dedicated video WS (/ws-pc-remote) + dedicated zero-blocking input WS (/ws-pc-input)
    private final Object frameWakeMonitor = new Object();
    private final Object editQueueLock = new Object();
    private final Object wsLock = new Object();
    private final Object inputWsLock = new Object();
    private volatile WsTunnelSocket pcWs = null;
    private volatile WsTunnelSocket pcInputWs = null;
    private volatile String pcWsUrl = "";
    private volatile boolean wsLoopRunning = false;
    private volatile boolean inputWsLoopRunning = false;
    private volatile boolean pcWsStreaming = false;
    private int pendingEditBs = 0;
    private final StringBuilder pendingEditText = new StringBuilder();
    private boolean editFlushScheduled = false;

    private TalqaTheme.Palette pal;
    private LinearLayout rootLayout;
    private FrameLayout topMenuOverlay;
    private LinearLayout topMenuCard;
    private LinearLayout topIslandPill;
    private View islandDot;
    private android.widget.ImageView islandTabIcon;
    private TextView islandTabLabel;
    private android.widget.ImageView islandChevron;
    private boolean topMenuOpen = false;
    private LinearLayout topBar;
    private LinearLayout segWrap;
    private View statusDot;
    private TextView headerTitle;
    private TextView headerSub;
    private TextView tabScreenBtn, tabPadBtn, tabCtrlBtn;
    private FrameLayout screenTabWrap;
    private LinearLayout screenPortraitCol;
    private FrameLayout screenStageWrap;
    private LinearLayout portraitPadSection;
    private FrameLayout liveTrackpadArea;
    private FrameLayout quickOrbBtn = null;
    private android.widget.ImageView quickOrbIco = null;
    private View quickOrbDot = null;
    private FrameLayout quickActionsOverlay = null;
    private LinearLayout quickActionsCard = null;
    private boolean quickSheetOpen = false;
    private volatile boolean loupeAimMode = false;
    private android.widget.ImageView qaAudioIco = null;
    private TextView qaAudioTxt = null;
    private android.widget.ImageView qaLoupeIco = null;
    private TextView qaLoupeTxt = null;
    private volatile boolean pcAudioOn = false;
    private volatile WsTunnelSocket pcAudioWs = null;
    private volatile android.media.AudioTrack pcAudioTrack = null;
    private LinearLayout bottomStatusPill;
    private View bottomStatusDot;
    private TextView bottomStatusTxt;
    private FrameLayout radialOrbBtn;
    private android.widget.ImageView radialOrbIco;
    private RadialPieOverlayView radialPieOverlay;
    private OpenAppsStackOverlayView openAppsOverlay;
    private ScrollWheelBarView scrollWheelBar;
    private android.net.wifi.WifiManager.WifiLock lowLatWifiLock = null;
    private SurfaceView videoSurfaceView;
    private volatile float lastSurfSx = -1f, lastSurfSy = -1f, lastSurfTx = Float.NaN, lastSurfTy = Float.NaN;
    private volatile java.util.List<TalqaHubData.PcWindow> cachedOpenWindows = new java.util.ArrayList<TalqaHubData.PcWindow>();
    private volatile Surface videoSurface = null;
    private volatile boolean h264Supported = true;
    private volatile boolean h264Active = false;
    private volatile int h264VideoW = 0, h264VideoH = 0;
    private final Object codecLock = new Object();
    private MediaCodec h264Codec = null;
    private Thread h264OutThread = null;
    private volatile boolean h264Running = false;
    private volatile boolean h264NeedKey = true;
    private long h264PtsUs = 0L;
    private volatile byte[] lastH264KeyPacket = null;
    private volatile long firstH264PktMs = 0L;
    private LinearLayout padTabWrap;
    private ScrollView ctrlTabWrap;
    private RemoteScreenCanvas screenCanvas;
    private TextView screenOverlayMsg;
    private TextView drawerQualEco, drawerQualFast, drawerQualHd;
    private TextView drawerPrivacyBtn;
    private LinearLayout drawerWindowsRow;
    private HorizontalScrollView drawerWindowsScroll;
    private final java.util.Map<String, Bitmap> winIconCache = new java.util.HashMap<String, Bitmap>();
    private TextView privacyCtrlBtn;
    private FrameLayout keyboardBar;
    private LinearLayout kbMiniPill;
    private LinearLayout kbExpandedWrap;
    private LinearLayout kbKeysRow;
    private HorizontalScrollView kbKeysScroll;
    private boolean modCtrl = false, modAlt = false, modShift = false, modWin = false;
    private boolean kbFnMode = false;
    private TextView modCtrlBtn, modAltBtn, modShiftBtn, modWinBtn, kbFnBtn;
    private LinearLayout kbPreviewBar;
    private HorizontalScrollView kbPreviewScroll;
    private TextView kbPreviewTxt;
    private android.widget.ImageView miniPreviewBtn;
    private boolean kbKeysExpanded = false;
    private boolean kbPeekScreen = false;
    private final StringBuilder liveTypedPreview = new StringBuilder();
    private LiveKeyEditText liveKeyInput;
    private TextView macInfoTxt;
    private EditText openUrlInput;

    private final Runnable dimAnydeskFabTask = new Runnable() {
        @Override
        public void run() {
            if (activeTab == TAB_SCREEN && isLandscape && radialOrbBtn != null
                    && (radialPieOverlay == null || !radialPieOverlay.isOpen()) && !keyboardOpen) {
                radialOrbBtn.animate().alpha(0.54f).setDuration(260L).start();
            }
        }
    };

    private boolean isAr() {
        return TalqaTheme.isAr(this);
    }

    private String t(String en, String ar) {
        return TalqaTheme.t(this, en, ar);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable makeCard(String hex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hex));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private GradientDrawable makeStrokeCard(String bgHex, String strokeHex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setStroke(dp(1), Color.parseColor(strokeHex));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private Drawable withRipple(Drawable content, String rippleHex) {
        return TalqaTheme.ripple(content, Color.parseColor(rippleHex));
    }

    private SfIconDrawable sfIcon(String name, int sizeDp, String colorHex) {
        return new SfIconDrawable(name, dp(sizeDp), Color.parseColor(colorHex), 1.75f, getResources().getDisplayMetrics().density);
    }

    private GradientDrawable makeGlassBar(String topHex, String botHex, String strokeHex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{ Color.parseColor(topHex), Color.parseColor(botHex) });
        gd.setStroke(Math.max(1, dp(1)), Color.parseColor(strokeHex));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private android.widget.ImageView makeGlassIconBtn(String iconName, int boxDp, int iconDp, int color, int bg, int strokeColor, View.OnClickListener l) {
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, iconName, iconDp, color));
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        Drawable bgD = strokeColor != 0 ? TalqaTheme.strokeCard(this, bg, strokeColor, 99) : TalqaTheme.card(this, bg, 99);
        iv.setBackground(TalqaTheme.ripple(bgD, pal != null ? pal.ripple : Color.parseColor("#33FFFFFF")));
        iv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp));
        iv.setLayoutParams(lp);
        return iv;
    }

    private android.widget.ImageView makeGlassIconBtn(String iconName, int boxDp, int iconDp, String colorHex, String bgHex, String strokeHex, View.OnClickListener l) {
        return makeGlassIconBtn(iconName, boxDp, iconDp, Color.parseColor(colorHex), Color.parseColor(bgHex), strokeHex != null ? Color.parseColor(strokeHex) : 0, l);
    }

    private View makeHairlineSep(int heightDp) {
        View v = new View(this);
        v.setBackgroundColor(pal != null ? pal.line : Color.parseColor("#24FFFFFF"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(heightDp));
        lp.setMargins(dp(4), 0, dp(4), 0);
        v.setLayoutParams(lp);
        return v;
    }

    private void triggerTaptic(int kind, View fallbackView) {
        long now = SystemClock.uptimeMillis();
        if (kind == HAPTIC_TICK) {
            if (now - lastTickHapticMs < 42L) return;
            lastTickHapticMs = now;
        }
        try {
            if (tapticVibrator == null) {
                tapticVibrator = (android.os.Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (tapticVibrator != null && tapticVibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 29) {
                    if (kind == HAPTIC_OPEN) {
                        tapticVibrator.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_CLICK));
                    } else if (kind == HAPTIC_CONFIRM) {
                        tapticVibrator.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_HEAVY_CLICK));
                    } else if (tapticVibrator.hasAmplitudeControl()) {
                        tapticVibrator.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK));
                    } else {
                        tapticVibrator.vibrate(android.os.VibrationEffect.createOneShot(28L, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                    }
                } else if (Build.VERSION.SDK_INT >= 26) {
                    long ms = (kind == HAPTIC_TICK) ? 28L : (kind == HAPTIC_OPEN ? 38L : 46L);
                    tapticVibrator.vibrate(android.os.VibrationEffect.createOneShot(ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    tapticVibrator.vibrate(kind == HAPTIC_TICK ? 28L : 38L);
                }
                return;
            }
        } catch (Exception ignored) {}
        if (fallbackView != null) {
            try {
                int code = (kind == HAPTIC_TICK)
                        ? android.view.HapticFeedbackConstants.CLOCK_TICK
                        : android.view.HapticFeedbackConstants.KEYBOARD_TAP;
                fallbackView.performHapticFeedback(code, android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
            } catch (Exception ignored) {}
        }
    }

    private float computeTrackpadGain(float distPx, float dtMs, int padWidthPx) {
        float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
        float distDp = distPx / dens;
        float safeDt = Math.max(4f, Math.min(45f, dtMs));
        float velDpPerSec = (distDp * 1000f) / safeDt;
        float pcW = h264VideoW > 0 ? (float) h264VideoW : 1440f;
        float padW = Math.max(dp(120), padWidthPx > 0 ? (float) padWidthPx : (float) getResources().getDisplayMetrics().widthPixels);
        float baseScale = Math.max(2.1f, Math.min(4.2f, (pcW / padW) * 1.05f));
        if (velDpPerSec <= 80f) {
            float microCap = Math.min(2.2f, baseScale * 0.65f);
            float lowFloor = Math.min(1.55f, microCap * 0.78f);
            return lowFloor + (velDpPerSec / 80f) * (microCap - lowFloor);
        } else if (velDpPerSec <= 360f) {
            float microCap = Math.min(2.2f, baseScale * 0.65f);
            float midMax = baseScale * 1.85f;
            float k = (velDpPerSec - 80f) / 280f;
            return microCap + k * (midMax - microCap);
        } else {
            float midMax = baseScale * 1.85f;
            float hiMax = Math.min(9.5f, baseScale * 3.05f);
            float k = Math.min(1f, (velDpPerSec - 360f) / 640f);
            return midMax + k * (hiMax - midMax);
        }
    }

    private void keepVisibleInRecents() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.AppTask task : am.getAppTasks()) {
                    task.setExcludeFromRecents(false);
                }
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        keepVisibleInRecents();
        pal = TalqaTheme.of(this);
        TalqaTheme.applyLayoutDirection(this);
        TalqaTheme.applyWindowBars(this, pal);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        authToken = prefs.getString("token", "");
        pcName = prefs.getString("pc_name", "PC");
        pcMac = prefs.getString("pc_mac", "");
        activeEdgeIp = prefs.getString("remote_edge_ip", "");
        activeBaseUrl = TalqaLinkManager.getActivePcBaseUrl(this);
        qualityMode = prefs.getInt("remote_quality_mode", QUAL_FAST);
        if (qualityMode < QUAL_ECO || qualityMode > QUAL_HD) qualityMode = QUAL_FAST;
        if (prefs.contains("remote_input_mode")) {
            inputMode = prefs.getInt("remote_input_mode", INPUT_TOUCHPAD);
            if (inputMode < INPUT_TOUCHPAD || inputMode > INPUT_SCROLL) inputMode = INPUT_TOUCHPAD;
        } else {
            inputMode = INPUT_TOUCHPAD;
        }
        isLandscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;

        buildUi();
        selectTab(TAB_SCREEN);
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        scheduleFabDim(2600L);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        isLandscape = (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE);
        if (keyboardOpen) hideLiveKeyboard();
        currentImeHeight = 0;
        if (screenCanvas != null) {
            screenCanvas.restoreAfterKeyboard();
            screenCanvas.resetZoom();
        }
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        if (rootLayout != null) {
            rootLayout.post(new Runnable() {
                @Override public void run() {
                    if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
                    if (Build.VERSION.SDK_INT >= 20) rootLayout.requestApplyInsets();
                    rootLayout.requestLayout();
                    if (screenCanvas != null) screenCanvas.invalidate();
                }
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        keepVisibleInRecents();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        alive = true;
        lastFrameHash = "";
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        acquireLowLatencyWifiLock();
        applyHighRefreshRate(videoSurface);
        refreshPcInfoAsync();
        startPcInputWebSocketLoop();
        startDedicatedInputSocketLoop();
        if (activeTab == TAB_SCREEN) startScreenLoop();
    }

    @Override
    protected void onPause() {
        super.onPause();
        keepVisibleInRecents();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        alive = false;
        streaming = false;
        releaseAllStickyMods();
        if (screenCanvas != null) screenCanvas.cancelActiveDrag();
        if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
        if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
        releaseLowLatencyWifiLock();
        stopPcAudio();
        if (quickSheetOpen) closeQuickActionsSheet(false);
        releaseH264Decoder();
        closePcInputWebSocket();
        mainHandler.removeCallbacks(dimAnydeskFabTask);
    }

    @Override
    protected void onDestroy() {
        alive = false;
        streaming = false;
        releaseLowLatencyWifiLock();
        stopPcAudio();
        if (quickSheetOpen) closeQuickActionsSheet(false);
        releaseH264Decoder();
        closePcInputWebSocket();
        mainHandler.removeCallbacksAndMessages(null);
        try { inputExec.shutdownNow(); } catch (Exception ignored) {}
        try { editExec.shutdownNow(); } catch (Exception ignored) {}
        try { infoExec.shutdownNow(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    private void applyHighRefreshRate(Surface surf) {
        float bestHz = 120f;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                android.view.Display disp = getWindowManager().getDefaultDisplay();
                if (disp != null) {
                    android.view.Display.Mode cur = disp.getMode();
                    android.view.Display.Mode[] modes = disp.getSupportedModes();
                    android.view.Display.Mode best = cur;
                    if (modes != null && cur != null) {
                        for (android.view.Display.Mode m : modes) {
                            if (m.getPhysicalWidth() == cur.getPhysicalWidth()
                                    && m.getPhysicalHeight() == cur.getPhysicalHeight()
                                    && m.getRefreshRate() > best.getRefreshRate()) {
                                best = m;
                            }
                        }
                    }
                    if (best != null) {
                        bestHz = best.getRefreshRate();
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        if (lp.preferredDisplayModeId != best.getModeId() || lp.preferredRefreshRate != bestHz) {
                            lp.preferredDisplayModeId = best.getModeId();
                            lp.preferredRefreshRate = bestHz;
                            getWindow().setAttributes(lp);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        if (surf != null && surf.isValid()) {
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    Surface.class.getMethod("setFrameRate", float.class, int.class, int.class)
                            .invoke(surf, bestHz, 1, 1);
                } else if (Build.VERSION.SDK_INT >= 30) {
                    Surface.class.getMethod("setFrameRate", float.class, int.class)
                            .invoke(surf, bestHz, 1);
                }
            } catch (Exception ignored) {}
        }
    }

    private void acquireLowLatencyWifiLock() {
        try {
            if (lowLatWifiLock == null) {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = (Build.VERSION.SDK_INT >= 29) ? 3 : 1; // 3 = WIFI_MODE_FULL_LOW_LATENCY, 1 = FULL_HIGH_PERF
                    try {
                        lowLatWifiLock = wm.createWifiLock(mode, "TalqaPhone:LowLatency");
                    } catch (Exception e) {
                        lowLatWifiLock = wm.createWifiLock(1, "TalqaPhone:LowLatency");
                    }
                    lowLatWifiLock.setReferenceCounted(false);
                }
            }
            if (lowLatWifiLock != null && !lowLatWifiLock.isHeld()) {
                lowLatWifiLock.acquire();
            }
        } catch (Exception ignored) {}
    }

    private void releaseLowLatencyWifiLock() {
        try {
            if (lowLatWifiLock != null && lowLatWifiLock.isHeld()) {
                lowLatWifiLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void closePcInputWebSocket() {
        pcWsStreaming = false;
        synchronized (wsLock) {
            WsTunnelSocket s = pcWs;
            pcWs = null;
            pcWsUrl = "";
            if (s != null) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }
        synchronized (inputWsLock) {
            WsTunnelSocket s2 = pcInputWs;
            pcInputWs = null;
            if (s2 != null) {
                try { s2.close(); } catch (Exception ignored) {}
            }
        }
    }

    // Dedicated zero-head-of-line-blocking input WebSocket (/ws-pc-input) for instant typing, scroll & taps!
    private void startDedicatedInputSocketLoop() {
        if (inputWsLoopRunning) return;
        inputWsLoopRunning = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[512];
                while (alive) {
                    String base = !activeBaseUrl.isEmpty() ? activeBaseUrl : resolveBestPcUrl();
                    if (base.isEmpty() || authToken == null || authToken.isEmpty()) {
                        SystemClock.sleep(400);
                        continue;
                    }
                    WsTunnelSocket sock = null;
                    try {
                        URL u = new URL(base);
                        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
                        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
                        String edge = tls ? activeEdgeIp : "";
                        sock = WsTunnelSocket.connect(u.getHost(), edge, port, tls, "/ws-pc-input", authToken, Build.MODEL, tls ? 5000 : 2000);
                        sock.setTcpNoDelay(true);
                        sock.setSoTimeout(0);
                        synchronized (inputWsLock) {
                            if (pcInputWs != null && pcInputWs != sock) {
                                try { pcInputWs.close(); } catch (Exception ignored) {}
                            }
                            pcInputWs = sock;
                        }
                        final WsTunnelSocket keepSock = sock;
                        Thread pingT = new Thread(new Runnable() {
                            @Override public void run() {
                                while (alive && !keepSock.isClosed()) {
                                    SystemClock.sleep(6000);
                                    if (!alive || keepSock.isClosed()) break;
                                    try {
                                        long ts = SystemClock.uptimeMillis();
                                        synchronized (inputWsLock) {
                                            OutputStream os = keepSock.getOutputStream();
                                            os.write(("{\"type\":\"ping\",\"ts\":" + ts + "}\n").getBytes(StandardCharsets.UTF_8));
                                            os.flush();
                                        }
                                    } catch (Exception e) {
                                        try { keepSock.close(); } catch (Exception ignored) {}
                                        break;
                                    }
                                }
                            }
                        }, "TalqaPcInputPing");
                        pingT.setDaemon(true);
                        pingT.start();

                        final BitmapFactory.Options fastOpts = new BitmapFactory.Options();
                        fastOpts.inPreferredConfig = Bitmap.Config.RGB_565;
                        InputStream is = sock.getInputStream();
                        StringBuilder lineBuf = new StringBuilder();
                        int rd;
                        while (alive && !sock.isClosed() && (rd = is.read(buf)) > 0) {
                            lineBuf.append(new String(buf, 0, rd, StandardCharsets.UTF_8));
                            int nl;
                            while ((nl = lineBuf.indexOf("\n")) >= 0) {
                                String ln = lineBuf.substring(0, nl).trim();
                                lineBuf.delete(0, nl + 1);
                                if (ln.contains("\"pong\"")) {
                                    try {
                                        JSONObject pj = new JSONObject(ln);
                                        long sentTs = pj.optLong("ts", 0L);
                                        if (sentTs > 0L) {
                                            livePingMs = (int) Math.max(1L, Math.min(999L, SystemClock.uptimeMillis() - sentTs));
                                            mainHandler.post(new Runnable() {
                                                @Override public void run() { updateIslandPillLabel(); }
                                            });
                                        }
                                    } catch (Exception ignored) {}
                                } else if (ln.contains("\"caret\"")) {
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            handleAutoCaretDetected();
                                        }
                                    });
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        synchronized (inputWsLock) {
                            if (pcInputWs == sock) pcInputWs = null;
                        }
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                    }
                    if (alive) SystemClock.sleep(1000);
                }
                inputWsLoopRunning = false;
            }
        }, "TalqaPcDedicatedInput").start();
    }

    private boolean writeFastInputWsJson(String jsonLine) {
        synchronized (inputWsLock) {
            WsTunnelSocket s = pcInputWs;
            if (s != null && !s.isClosed()) {
                try {
                    OutputStream os = s.getOutputStream();
                    os.write((jsonLine + "\n").getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    return true;
                } catch (Exception e) {
                    try { s.close(); } catch (Exception ignored) {}
                    pcInputWs = null;
                }
            }
        }
        return writePcWsJson(jsonLine);
    }

    private static boolean readExact(InputStream is, byte[] dst, int len) throws Exception {
        int off = 0;
        while (off < len) {
            int r = is.read(dst, off, len - off);
            if (r <= 0) return false;
            off += r;
        }
        return true;
    }

    private void sendStreamConfigToWs() {
        infoExec.execute(new Runnable() {
            @Override
            public void run() {
                if (!alive) return;
                boolean wantActive = (activeTab == TAB_SCREEN);
                if (!wantActive) {
                    writePcWsJson("{\"type\":\"stream\",\"active\":false}");
                    return;
                }
                boolean isRem = pcWsUrl != null && pcWsUrl.startsWith("https://");
                float curZoom = screenCanvas != null ? screenCanvas.getCurrentZoom() : 1.0f;
                boolean kbFoc = screenCanvas != null && screenCanvas.isKbFocused();
                int w, q, sw = 0, sq = 0, fps;
                if (isRem && kbFoc) {
                    w = 1120;
                    q = 62;
                    sw = 1520;
                    sq = 82;
                    fps = 26;
                } else if (curZoom >= 1.25f || kbFoc) {
                    w = 1600;
                    q = isRem ? 84 : 90;
                    sw = 1600;
                    sq = isRem ? 84 : 90;
                    fps = isRem ? 26 : 30;
                } else if (qualityMode == QUAL_HD) {
                    w = 1600;
                    q = isRem ? 82 : 88;
                    sw = 1600;
                    sq = isRem ? 82 : 88;
                    fps = isRem ? 26 : 30;
                } else if (qualityMode == QUAL_ECO) {
                    w = 1080;
                    q = 60;
                    sw = 1360;
                    sq = 76;
                    fps = 24;
                } else {
                    w = isRem ? 1360 : 1440;
                    q = isRem ? 74 : 80;
                    sw = 1600;
                    sq = 86;
                    fps = isRem ? 26 : 30;
                }
                if (h264Supported) {
                    int hFps, hCq, hKbps, hGop;
                    if (!isRem) {
                        if (qualityMode == QUAL_HD) {
                            hFps = 90; hCq = 19; hKbps = 5500; hGop = 120;
                        } else if (qualityMode == QUAL_ECO) {
                            hFps = 60; hCq = 27; hKbps = 1400; hGop = 90;
                        } else {
                            hFps = 120; hCq = 23; hKbps = 4500; hGop = 120;
                        }
                    } else {
                        if (qualityMode == QUAL_HD) {
                            hFps = 60; hCq = 23; hKbps = 2000; hGop = 90;
                        } else if (qualityMode == QUAL_ECO) {
                            hFps = 45; hCq = 30; hKbps = 650; hGop = 75;
                        } else {
                            hFps = 60; hCq = 27; hKbps = 1100; hGop = 90;
                        }
                    }
                    writePcWsJson(String.format(Locale.US,
                            "{\"type\":\"stream\",\"active\":true,\"codec\":\"h264\",\"fps\":%d,\"cq\":%d,\"maxKbps\":%d,\"gop\":%d,\"w\":%d,\"q\":%d,\"settleW\":%d,\"settleQ\":%d}",
                            hFps, hCq, hKbps, hGop, w, q, sw, sq));
                } else {
                    writePcWsJson(String.format(Locale.US,
                            "{\"type\":\"stream\",\"active\":true,\"codec\":\"jpeg\",\"w\":%d,\"q\":%d,\"settleW\":%d,\"settleQ\":%d,\"fps\":%d}",
                            w, q, sw, sq, fps));
                }
            }
        });
    }

    private void startPcInputWebSocketLoop() {
        if (wsLoopRunning) return;
        wsLoopRunning = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
                byte[] hdr5 = new byte[5];
                while (alive) {
                    String base = !activeBaseUrl.isEmpty() ? activeBaseUrl : resolveBestPcUrl();
                    if (base.isEmpty() || authToken == null || authToken.isEmpty()) {
                        SystemClock.sleep(400);
                        continue;
                    }
                    WsTunnelSocket sock = null;
                    try {
                        URL u = new URL(base);
                        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
                        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
                        String edge = tls ? activeEdgeIp : "";
                        sock = WsTunnelSocket.connect(u.getHost(), edge, port, tls, "/ws-pc-remote", authToken, Build.MODEL, tls ? 5000 : 2000);
                        sock.setTcpNoDelay(true);
                        sock.setSoTimeout(35000);
                        synchronized (wsLock) {
                            if (pcWs != null && pcWs != sock) {
                                try { pcWs.close(); } catch (Exception ignored) {}
                            }
                            pcWs = sock;
                            pcWsUrl = base;
                        }
                        pcWsStreaming = true;
                        sendStreamConfigToWs();

                        final WsTunnelSocket keepSock = sock;
                        Thread pingT = new Thread(new Runnable() {
                            @Override public void run() {
                                while (alive && !keepSock.isClosed()) {
                                    SystemClock.sleep(15000);
                                    if (!alive || keepSock.isClosed()) break;
                                    try {
                                        synchronized (wsLock) {
                                            OutputStream os = keepSock.getOutputStream();
                                            os.write("PING\n".getBytes(StandardCharsets.UTF_8));
                                            os.flush();
                                        }
                                    } catch (Exception e) {
                                        try { keepSock.close(); } catch (Exception ignored) {}
                                        break;
                                    }
                                }
                            }
                        }, "TalqaPcInputPing");
                        pingT.setDaemon(true);
                        pingT.start();

                        final BitmapFactory.Options fastOpts = new BitmapFactory.Options();
                        fastOpts.inPreferredConfig = Bitmap.Config.RGB_565;
                        InputStream is = sock.getInputStream();
                        while (alive && !sock.isClosed()) {
                            if (!readExact(is, hdr5, 5)) break;
                            int pktType = hdr5[0] & 0xff;
                            int pktLen = ((hdr5[1] & 0xff) << 24)
                                    | ((hdr5[2] & 0xff) << 16)
                                    | ((hdr5[3] & 0xff) << 8)
                                    | (hdr5[4] & 0xff);
                            if (pktLen <= 0 || pktLen > 4 * 1024 * 1024) break;
                            byte[] payload = new byte[pktLen];
                            if (!readExact(is, payload, pktLen)) break;

                            if (pktType == 0x01) {
                                String ln = new String(payload, StandardCharsets.UTF_8);
                                try {
                                    JSONObject ev = new JSONObject(ln);
                                    if (ev.has("video")) {
                                        JSONObject v = ev.optJSONObject("video");
                                        if (v != null && "h264".equals(v.optString("codec"))) {
                                            final int vw = Math.max(320, v.optInt("w", 1440));
                                            final int vh = Math.max(240, v.optInt("h", 900));
                                            if (vw != h264VideoW || vh != h264VideoH) {
                                                h264VideoW = vw;
                                                h264VideoH = vh;
                                                releaseH264Decoder();
                                            }
                                            mainHandler.post(new Runnable() {
                                                @Override public void run() {
                                                    if (screenCanvas != null) screenCanvas.setVideoSize(vw, vh);
                                                    updateScreenStageLayout();
                                                }
                                            });
                                        } else if (v != null && "jpeg".equals(v.optString("codec"))) {
                                            releaseH264Decoder();
                                        }
                                    }
                                    if (ev.optBoolean("caret", false) || "caret".equals(ev.optString("event", ""))) {
                                        mainHandler.post(new Runnable() {
                                            @Override public void run() {
                                                handleAutoCaretDetected();
                                            }
                                        });
                                    }
                                } catch (Exception ignored) {}
                            } else if (pktType == 0x02) {
                                if (h264Active) releaseH264Decoder();
                                // ACK immediately so server pipelines next frame with 0ms idle gap!
                                writePcWsJson("{\"type\":\"ack\"}");
                                Bitmap bmpTmp = null;
                                try { bmpTmp = BitmapFactory.decodeByteArray(payload, 0, payload.length, fastOpts); } catch (OutOfMemoryError oom) {}
                                final Bitmap bmp = bmpTmp;
                                if (bmp != null && alive) {
                                    pcOnline = true;
                                    final boolean needShowOnline = !uiShowingOnline;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            screenCanvas.setFrame(bmp);
                                            if (needShowOnline) showOnlineUi();
                                        }
                                    });
                                }
                            } else if (pktType == 0x03) {
                                feedH264Packet(payload);
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        boolean wasStreaming = pcWsStreaming;
                        pcWsStreaming = false;
                        releaseH264Decoder();
                        synchronized (wsLock) {
                            if (pcWs == sock) { pcWs = null; pcWsUrl = ""; }
                        }
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                        if (wasStreaming && alive) showOfflineUi();
                        wakeScreenLoopNow();
                    }
                    if (alive) SystemClock.sleep(900);
                }
                wsLoopRunning = false;
            }
        }, "TalqaPcWsInput").start();
    }

    private static byte[] extractNalByType(byte[] data, int off, int len, int targetType) {
        int end = off + len;
        int i = off;
        while (i + 3 < end) {
            int scLen = 0;
            if (data[i] == 0 && data[i + 1] == 0) {
                if (data[i + 2] == 1) scLen = 3;
                else if (i + 4 < end && data[i + 2] == 0 && data[i + 3] == 1) scLen = 4;
            }
            if (scLen > 0) {
                int nalType = data[i + scLen] & 0x1f;
                int j = i + scLen;
                while (j + 3 < end) {
                    if (data[j] == 0 && data[j + 1] == 0 && (data[j + 2] == 1 || (j + 3 < end && data[j + 2] == 0 && data[j + 3] == 1))) {
                        break;
                    }
                    j++;
                }
                int nalEnd = (j + 3 < end) ? j : end;
                if (nalType == targetType) {
                    byte[] out = new byte[nalEnd - i];
                    System.arraycopy(data, i, out, 0, out.length);
                    return out;
                }
                i = nalEnd;
            } else {
                i++;
            }
        }
        return null;
    }

    private void releaseH264Decoder() {
        releaseH264Decoder(false);
    }

    private void releaseH264Decoder(boolean keepCachedKey) {
        final MediaCodec oldCodec;
        final Thread oldOut;
        synchronized (codecLock) {
            oldCodec = h264Codec;
            oldOut = h264OutThread;
            h264Running = false;
            h264NeedKey = true;
            firstH264PktMs = 0L;
            if (!keepCachedKey) lastH264KeyPacket = null;
            h264Codec = null;
            h264OutThread = null;
        }
        if (oldCodec != null) {
            Thread relT = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        if (oldOut != null) {
                            oldOut.interrupt();
                            oldOut.join(80);
                        }
                    } catch (Exception ignored) {}
                    try { oldCodec.stop(); } catch (Exception ignored) {}
                    try { oldCodec.release(); } catch (Exception ignored) {}
                }
            }, "TalqaCodecRel");
            relT.setDaemon(true);
            relT.start();
        }
        if (h264Active) {
            h264Active = false;
            mainHandler.post(new Runnable() {
                @Override public void run() {
                    if (screenCanvas != null) screenCanvas.invalidate();
                }
            });
        }
    }

    private boolean startH264DecoderLocked(int w, int h, byte[] sps, byte[] pps) {
        if (videoSurface == null || !videoSurface.isValid() || w <= 0 || h <= 0) return false;
        try {
            if (h264Codec != null) {
                try { h264Codec.stop(); } catch (Exception ignored) {}
                try { h264Codec.release(); } catch (Exception ignored) {}
                h264Codec = null;
            }
            MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            if (sps != null) fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
            if (pps != null) fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(w * h, 512 * 1024));
            try { fmt.setInteger(MediaFormat.KEY_PRIORITY, 0); } catch (Exception ignored) {}
            try { fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, 120); } catch (Exception ignored) {}
            if (Build.VERSION.SDK_INT >= 30) {
                try { fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1); } catch (Exception ignored) {}
            }
            try { fmt.setInteger("vdec-lowlatency", 1); } catch (Exception ignored) {}
            try { fmt.setInteger("vendor.mtk.vdec.lowlatency", 1); } catch (Exception ignored) {}
            try { fmt.setInteger("vendor.qti-ext-dec-low-latency.enable", 1); } catch (Exception ignored) {}
            try { fmt.setInteger("vendor.low-latency.enable", 1); } catch (Exception ignored) {}
            final MediaCodec codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            try {
                codec.configure(fmt, videoSurface, null, 0);
            } catch (Exception cfgEx) {
                MediaFormat baseFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
                if (sps != null) baseFmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
                if (pps != null) baseFmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
                baseFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(w * h, 512 * 1024));
                if (Build.VERSION.SDK_INT >= 30) {
                    try { baseFmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1); } catch (Exception ignored) {}
                }
                codec.configure(baseFmt, videoSurface, null, 0);
            }
            codec.start();
            h264Codec = codec;
            h264Running = true;
            h264PtsUs = 0L;

            h264OutThread = new Thread(new Runnable() {
                @Override public void run() {
                    try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
                    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                    boolean notifiedOnline = false;
                    h264FpsWindowMs = SystemClock.uptimeMillis();
                    h264FrameCount = 0;
                    while (h264Running && alive) {
                        try {
                            int outIdx = codec.dequeueOutputBuffer(info, 2000L);
                            if (outIdx >= 0) {
                                int latestIdx = outIdx;
                                int skipped = 0;
                                while (true) {
                                    int nextIdx = codec.dequeueOutputBuffer(info, 0L);
                                    if (nextIdx >= 0) {
                                        codec.releaseOutputBuffer(latestIdx, false);
                                        latestIdx = nextIdx;
                                        skipped++;
                                    } else {
                                        break;
                                    }
                                }
                                codec.releaseOutputBuffer(latestIdx, true);
                                h264FrameCount += 1 + skipped;
                                long nowMs = SystemClock.uptimeMillis();
                                if (nowMs - h264FpsWindowMs >= 1000L) {
                                    liveFps = Math.max(1, Math.min(120, Math.round((h264FrameCount * 1000f) / (nowMs - h264FpsWindowMs))));
                                    h264FrameCount = 0;
                                    h264FpsWindowMs = nowMs;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() { updateIslandPillLabel(); }
                                    });
                                }
                                if (!notifiedOnline) {
                                    notifiedOnline = true;
                                    pcOnline = true;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            h264Active = true;
                                            if (screenCanvas != null) {
                                                screenCanvas.setVideoSize(h264VideoW > 0 ? h264VideoW : 1440, h264VideoH > 0 ? h264VideoH : 900);
                                                screenCanvas.invalidate();
                                            }
                                            showOnlineUi();
                                        }
                                    });
                                }
                            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                MediaFormat outFmt = codec.getOutputFormat();
                                int cw = outFmt.getInteger(MediaFormat.KEY_WIDTH);
                                int ch = outFmt.getInteger(MediaFormat.KEY_HEIGHT);
                                if (outFmt.containsKey("crop-right") && outFmt.containsKey("crop-left")) {
                                    cw = outFmt.getInteger("crop-right") - outFmt.getInteger("crop-left") + 1;
                                }
                                if (outFmt.containsKey("crop-bottom") && outFmt.containsKey("crop-top")) {
                                    ch = outFmt.getInteger("crop-bottom") - outFmt.getInteger("crop-top") + 1;
                                }
                                final int fw = cw, fh = ch;
                                if (fw > 0 && fh > 0) {
                                    h264VideoW = fw;
                                    h264VideoH = fh;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            if (screenCanvas != null) screenCanvas.setVideoSize(fw, fh);
                                            updateScreenStageLayout();
                                        }
                                    });
                                }
                            } else {
                                long nowIdleMs = SystemClock.uptimeMillis();
                                if (nowIdleMs - h264FpsWindowMs >= 1400L && h264FrameCount == 0 && liveFps > 0) {
                                    liveFps = 0;
                                    h264FpsWindowMs = nowIdleMs;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() { updateIslandPillLabel(); }
                                    });
                                }
                            }
                        } catch (Exception e) {
                            break;
                        }
                    }
                }
            }, "TalqaH264Out");
            h264OutThread.setDaemon(true);
            h264OutThread.start();
            return true;
        } catch (Exception e) {
            releaseH264Decoder();
            h264Supported = false;
            sendStreamConfigToWs();
            return false;
        }
    }

    private void feedH264Packet(byte[] payload) {
        if (payload == null || payload.length <= 5) return;
        boolean isKey = (payload[0] & 0x01) != 0;
        int nalLen = payload.length - 1;
        if (firstH264PktMs == 0L) firstH264PktMs = SystemClock.uptimeMillis();
        if (isKey) lastH264KeyPacket = payload;

        if (!h264Active && firstH264PktMs > 0L && (SystemClock.uptimeMillis() - firstH264PktMs) > 4500L) {
            releaseH264Decoder();
            h264Supported = false;
            sendStreamConfigToWs();
            return;
        }

        synchronized (codecLock) {
            if (videoSurface == null || !videoSurface.isValid()) return;
            try {
                byte[] sps = null;
                byte[] pps = null;
                if (h264Codec == null) {
                    if (!isKey) return;
                    sps = extractNalByType(payload, 1, nalLen, 7);
                    pps = extractNalByType(payload, 1, nalLen, 8);
                    int w = h264VideoW > 0 ? h264VideoW : 1440;
                    int h = h264VideoH > 0 ? h264VideoH : 900;
                    if (!startH264DecoderLocked(w, h, sps, pps)) return;
                }
                if (h264NeedKey && !isKey) return;
                int inIdx = h264Codec.dequeueInputBuffer(35000L);
                if (inIdx < 0) {
                    if (!isKey) {
                        h264NeedKey = true;
                        long nowReq = SystemClock.uptimeMillis();
                        if (nowReq - lastKeyframeReqMs >= 1500L) {
                            lastKeyframeReqMs = nowReq;
                            infoExec.execute(new Runnable() {
                                @Override public void run() { writePcWsJson("{\"type\":\"keyframe\"}"); }
                            });
                        }
                    }
                    return;
                }
                ByteBuffer inBuf = h264Codec.getInputBuffer(inIdx);
                if (inBuf == null) return;
                byte[] idrOnly = (isKey && (sps != null || pps != null)) ? extractNalByType(payload, 1, nalLen, 5) : null;
                int writeOff = idrOnly != null ? 0 : 1;
                int writeLen = idrOnly != null ? idrOnly.length : nalLen;
                byte[] src = idrOnly != null ? idrOnly : payload;
                if (writeLen <= 0 || writeLen > inBuf.capacity()) return;
                inBuf.clear();
                inBuf.put(src, writeOff, writeLen);
                long nowPts = SystemClock.elapsedRealtimeNanos() / 1000L;
                if (nowPts <= h264PtsUs) nowPts = h264PtsUs + 1000L;
                h264PtsUs = nowPts;
                h264Codec.queueInputBuffer(inIdx, 0, writeLen, h264PtsUs, isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                if (isKey) h264NeedKey = false;
            } catch (Exception e) {
                releaseH264Decoder();
                h264Supported = false;
                sendStreamConfigToWs();
            }
        }
    }

    private boolean writePcWsJson(String jsonLine) {
        synchronized (wsLock) {
            WsTunnelSocket s = pcWs;
            if (s == null || s.isClosed()) return false;
            try {
                OutputStream os = s.getOutputStream();
                os.write((jsonLine + "\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
                return true;
            } catch (Exception e) {
                try { s.close(); } catch (Exception ignored) {}
                pcWs = null;
                pcWsUrl = "";
                return false;
            }
        }
    }

    private int getFallbackStatusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : dp(28);
    }

    private void setStatusDotColor(String hex) {
        if (statusDot != null) statusDot.setBackground(makeCard(hex, 99));
        if (islandDot != null) islandDot.setBackground(makeCard(hex, 99));
        if (bottomStatusDot != null) bottomStatusDot.setBackground(makeCard(hex, 99));
    }

    private void showOfflineUi() {
        pcOnline = false;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                uiShowingOnline = false;
                setStatusDotColor("#8F90A0");
                if (headerSub != null) {
                    headerSub.setText(t("Offline \u00b7 No connection", "\u063a\u064a\u0631 \u0645\u062a\u0635\u0644 \u00b7 \u0627\u0646\u0642\u0637\u0639 \u0627\u0644\u0627\u062a\u0635\u0627\u0644"));
                }
                if (screenOverlayMsg != null) {
                    screenOverlayMsg.setText(t("Offline \u00b7 PC unreachable", "\u063a\u064a\u0631 \u0645\u062a\u0635\u0644 \u00b7 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u063a\u064a\u0631 \u0645\u062a\u0627\u062d"));
                    screenOverlayMsg.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void showOnlineUi() {
        if (!uiShowingOnline) {
            uiShowingOnline = true;
            setStatusDotColor("#22C55E");
            if (headerSub != null) {
                headerSub.setText(activeBaseUrl != null && activeBaseUrl.startsWith("https://")
                        ? t("Cloud Live \u00b7 Encrypted", "\u0627\u062a\u0635\u0627\u0644 \u0633\u062d\u0627\u0628\u064a \u0645\u0634\u0641\u0651\u0631")
                        : t("Local Direct", "\u0627\u062a\u0635\u0627\u0644 \u0645\u0628\u0627\u0634\u0631"));
            }
            if (screenOverlayMsg != null) {
                screenOverlayMsg.setVisibility(View.GONE);
            }
            updateIslandPillLabel();
            refreshDrawerWindowsAsync();
        }
    }

    private String getInputModeShortLabel() {
        if (inputMode == INPUT_DIRECT) return t("Direct", "\u0645\u0628\u0627\u0634\u0631");
        if (inputMode == INPUT_SCROLL) return t("Scroll", "\u062a\u0645\u0631\u064a\u0631");
        return t("Touchpad", "\u062a\u0627\u062a\u0634");
    }

    private void updateIslandPillLabel() {
        if (islandTabLabel == null || islandTabIcon == null) return;
        String label;
        String icon;
        String bottomTxt;
        if (activeTab == TAB_PAD) {
            label = t("Trackpad", "\u0627\u0644\u0645\u0627\u0648\u0633");
            icon = "trackpad";
            bottomTxt = label;
        } else if (activeTab == TAB_CONTROLS) {
            label = t("Controls", "\u0627\u0644\u062a\u062d\u0643\u0645");
            icon = "sliders";
            bottomTxt = label;
        } else {
            icon = inputMode == INPUT_DIRECT ? "display" : "trackpad";
            if (uiShowingOnline && (liveFps > 0 || livePingMs > 0)) {
                StringBuilder sb = new StringBuilder();
                if (liveFps > 0) sb.append(liveFps).append("fps");
                else if (h264Active) sb.append(t("Live", "\u0645\u0628\u0627\u0634\u0631"));
                if (livePingMs > 0) {
                    if (sb.length() > 0) sb.append(" \u00b7 ");
                    sb.append(livePingMs).append("ms");
                }
                bottomTxt = sb.toString();
                label = bottomTxt + " \u00b7 " + getInputModeShortLabel();
            } else {
                bottomTxt = uiShowingOnline ? t("Live", "\u0645\u0628\u0627\u0634\u0631") : t("Connecting", "\u062c\u0627\u0631\u064a");
                label = getInputModeShortLabel();
            }
        }
        islandTabLabel.setText(label);
        islandTabIcon.setImageDrawable(TalqaTheme.icon(this, icon, 13, pal.accentText));
        if (bottomStatusTxt != null) bottomStatusTxt.setText(bottomTxt);
    }

    private void setTopMenuOpen(boolean open) {
        topMenuOpen = open;
        if (topMenuOverlay == null || topMenuCard == null) return;
        topMenuOverlay.animate().cancel();
        topMenuCard.animate().cancel();
        if (open) {
            if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
            if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
            if (keyboardOpen) hideLiveKeyboard();
            updateQualityButtonStyle();
            updatePrivacyUi();
            topMenuOverlay.setVisibility(View.VISIBLE);
            topMenuOverlay.setAlpha(0f);
            topMenuOverlay.animate().alpha(1f).setDuration(180L).start();
            topMenuCard.setTranslationY(-dp(18));
            topMenuCard.setScaleX(0.96f);
            topMenuCard.setScaleY(0.96f);
            topMenuCard.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(210L).start();
            if (topIslandPill != null) topIslandPill.setVisibility(View.INVISIBLE);
            refreshDrawerWindowsAsync();
        } else {
            topMenuCard.animate().translationY(-dp(14)).scaleX(0.97f).scaleY(0.97f).setDuration(150L).start();
            topMenuOverlay.animate().alpha(0f).setDuration(150L).withEndAction(new Runnable() {
                @Override public void run() {
                    if (!topMenuOpen && topMenuOverlay != null) topMenuOverlay.setVisibility(View.GONE);
                }
            }).start();
            if (topIslandPill != null) {
                topIslandPill.setVisibility((activeTab == TAB_SCREEN) ? View.GONE : View.VISIBLE);
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (openAppsOverlay != null && openAppsOverlay.isOpen()) {
            openAppsOverlay.close(true);
            return;
        }
        if (radialPieOverlay != null && radialPieOverlay.isOpen()) {
            radialPieOverlay.close(true);
            return;
        }
        if (scrollWheelBar != null && scrollWheelBar.isOpen()) {
            scrollWheelBar.close();
            return;
        }
        if (topMenuOpen) {
            setTopMenuOpen(false);
            return;
        }
        if (keyboardOpen) {
            hideLiveKeyboard();
            return;
        }
        if (activeTab == TAB_SCREEN) {
            long now = SystemClock.uptimeMillis();
            if (now - lastBackPressMs < 1200L) {
                super.onBackPressed();
                return;
            }
            lastBackPressMs = now;
            notifyUserActivity();
            sendKey("browser_back");
            Toast.makeText(this, t("PC Back \u00b7 Press again to exit", "\u0631\u062c\u0648\u0639 \u0641\u064a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u00b7 \u0627\u0636\u063a\u0637 \u0645\u0631\u0629 \u0623\u062e\u0631\u0649 \u0644\u0644\u062e\u0631\u0648\u062c"), Toast.LENGTH_SHORT).show();
            return;
        }
        super.onBackPressed();
    }

    private void applyTabWindowBackdrop() {
        boolean screenTab = (activeTab == TAB_SCREEN);
        int bgCol = screenTab ? Color.parseColor("#08080B") : pal.bg;
        if (rootLayout != null) {
            rootLayout.setBackgroundColor(bgCol);
        }
        android.view.Window w = getWindow();
        if (w == null) return;
        try {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bgCol));
        } catch (Exception ignored) {}
        if (!screenTab) {
            TalqaTheme.applyWindowBars(this, pal);
            return;
        }
        w.setStatusBarColor(bgCol);
        w.setNavigationBarColor(bgCol);
        View decor = w.getDecorView();
        if (decor == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController ctrl = decor.getWindowInsetsController();
            if (ctrl != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(0, mask);
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            int flags = decor.getSystemUiVisibility();
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(flags);
        }
    }

    private void updateScreenStageLayout() {
        if (screenStageWrap == null || screenPortraitCol == null) return;
        if (Build.VERSION.SDK_INT >= 28 && lastInsetLeft == 0 && lastInsetRight == 0 && getWindow() != null) {
            try {
                View dec = getWindow().getDecorView();
                WindowInsets rw = dec != null ? dec.getRootWindowInsets() : null;
                if (rw != null) {
                    int sl = rw.getSystemWindowInsetLeft();
                    int sr = rw.getSystemWindowInsetRight();
                    android.view.DisplayCutout dc = rw.getDisplayCutout();
                    if (dc != null) {
                        sl = Math.max(sl, dc.getSafeInsetLeft());
                        sr = Math.max(sr, dc.getSafeInsetRight());
                    }
                    lastInsetLeft = Math.max(lastInsetLeft, sl);
                    lastInsetRight = Math.max(lastInsetRight, sr);
                }
            } catch (Exception ignored) {}
        }
        if (isLandscape) {
            screenPortraitCol.setOrientation(LinearLayout.HORIZONTAL);
            int notchL = Math.max(0, lastInsetLeft);
            int insetR = Math.max(0, lastInsetRight);
            if (keyboardOpen) {
                if (portraitPadSection != null) portraitPadSection.setVisibility(View.GONE);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                lp.leftMargin = notchL;
                lp.rightMargin = insetR;
                lp.topMargin = 0;
                lp.bottomMargin = 0;
                screenStageWrap.setLayoutParams(lp);
            } else {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                int fullW = screenPortraitCol.getWidth() > 0 ? screenPortraitCol.getWidth() : dm.widthPixels;
                int fullH = screenPortraitCol.getHeight() > 0 ? screenPortraitCol.getHeight() : dm.heightPixels;
                float aspectWOverH = (h264VideoW > 0 && h264VideoH > 0)
                        ? ((float) h264VideoW / (float) h264VideoH)
                        : (1440f / 900f);
                int idealW = Math.round(fullH * aspectWOverH);
                int minCtrlW = dp(96) + insetR;
                int screenW = Math.min(idealW, Math.max(dp(220), fullW - notchL - minCtrlW));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        screenW, ViewGroup.LayoutParams.MATCH_PARENT, 0f);
                slp.leftMargin = notchL;
                slp.rightMargin = 0;
                slp.topMargin = 0;
                slp.bottomMargin = 0;
                screenStageWrap.setLayoutParams(slp);
                if (portraitPadSection != null) {
                    portraitPadSection.setVisibility(View.VISIBLE);
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    plp.setMargins(0, 0, 0, 0);
                    portraitPadSection.setLayoutParams(plp);
                    GradientDrawable divBg = new GradientDrawable();
                    divBg.setColor(Color.parseColor("#08080B"));
                    divBg.setStroke(Math.max(1, dp(1)), Color.parseColor("#14FFFFFF"));
                    portraitPadSection.setBackground(divBg);
                }
            }
        } else {
            screenPortraitCol.setOrientation(LinearLayout.VERTICAL);
            if (portraitPadSection != null) {
                portraitPadSection.setVisibility(View.VISIBLE);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                plp.setMargins(0, 0, 0, 0);
                portraitPadSection.setLayoutParams(plp);
                portraitPadSection.setBackground(null);
            }
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int colW = (screenPortraitCol.getWidth() > 0) ? screenPortraitCol.getWidth() : dm.widthPixels;
            int fullH = Math.max(dm.heightPixels, screenPortraitCol.getHeight());
            float aspect = (h264VideoW > 0 && h264VideoH > 0)
                    ? ((float) h264VideoH / (float) h264VideoW)
                    : (900f / 1440f);
            int targetH = Math.max(Math.round(colW * aspect * 1.35f), Math.round(fullH * 0.54f));
            int maxH = Math.round(fullH * 0.60f);
            targetH = Math.max(dp(200), Math.min(maxH, targetH));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, targetH, 0f);
            lp.setMargins(0, 0, 0, 0);
            screenStageWrap.setLayoutParams(lp);
        }
        if (screenCanvas != null) {
            screenCanvas.post(new Runnable() {
                @Override public void run() {
                    if (screenCanvas != null) screenCanvas.updateVideoTransform();
                }
            });
        }
    }

    private void applyOrientationChrome() {
        boolean fullScreen = isLandscape && activeTab == TAB_SCREEN;
        if (topIslandPill != null && !topMenuOpen) {
            topIslandPill.setVisibility((activeTab == TAB_SCREEN) ? View.GONE : View.VISIBLE);
            topIslandPill.setAlpha(0.94f);
        }
        if (radialOrbBtn != null) {
            boolean showOrb = (activeTab == TAB_SCREEN && (!keyboardOpen || !isLandscape));
            radialOrbBtn.setVisibility(showOrb ? View.VISIBLE : View.GONE);
            if (radialOrbBtn.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams olp = (FrameLayout.LayoutParams) radialOrbBtn.getLayoutParams();
                int wantGrav = isLandscape ? (Gravity.RIGHT | Gravity.CENTER_VERTICAL) : (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                int wantRm = isLandscape ? (dp(10) + Math.max(0, lastInsetRight)) : 0;
                int wantBm = isLandscape ? 0 : (keyboardOpen ? dp(6) : dp(12));
                if (olp.gravity != wantGrav || olp.rightMargin != wantRm || olp.bottomMargin != wantBm) {
                    olp.gravity = wantGrav;
                    olp.rightMargin = wantRm;
                    olp.bottomMargin = wantBm;
                    radialOrbBtn.setLayoutParams(olp);
                }
            }
            if (showOrb) {
                mainHandler.removeCallbacks(dimAnydeskFabTask);
                radialOrbBtn.setAlpha(isLandscape ? 0.96f : 1.0f);
            }
        }
        if (bottomStatusPill != null) {
            boolean showPill = (activeTab == TAB_SCREEN && (!keyboardOpen || !isLandscape));
            bottomStatusPill.setVisibility(showPill ? View.VISIBLE : View.GONE);
            if (bottomStatusPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) bottomStatusPill.getLayoutParams();
                int wantGrav = isLandscape ? (Gravity.TOP | Gravity.RIGHT) : (Gravity.BOTTOM | Gravity.LEFT);
                int wantTm = isLandscape ? dp(10) : 0;
                int wantRm = isLandscape ? (dp(10) + Math.max(0, lastInsetRight)) : 0;
                int wantLm = isLandscape ? 0 : dp(12);
                int wantBm = isLandscape ? 0 : (keyboardOpen ? dp(12) : dp(18));
                if (plp.gravity != wantGrav || plp.topMargin != wantTm || plp.rightMargin != wantRm
                        || plp.leftMargin != wantLm || plp.bottomMargin != wantBm) {
                    plp.gravity = wantGrav;
                    plp.topMargin = wantTm;
                    plp.rightMargin = wantRm;
                    plp.leftMargin = wantLm;
                    plp.bottomMargin = wantBm;
                    bottomStatusPill.setLayoutParams(plp);
                }
            }
        }
        if (quickOrbBtn != null) {
            boolean showQuick = (activeTab == TAB_SCREEN && !keyboardOpen);
            quickOrbBtn.setVisibility(showQuick ? View.VISIBLE : View.GONE);
            if (quickOrbBtn.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams qlp = (FrameLayout.LayoutParams) quickOrbBtn.getLayoutParams();
                int wantGrav = isLandscape ? (Gravity.TOP | Gravity.RIGHT) : (Gravity.BOTTOM | Gravity.RIGHT);
                int wantTm = isLandscape ? dp(46) : 0;
                int wantRm = isLandscape ? (dp(10) + Math.max(0, lastInsetRight)) : dp(14);
                int wantBm = isLandscape ? 0 : dp(17);
                if (qlp.gravity != wantGrav || qlp.topMargin != wantTm || qlp.rightMargin != wantRm || qlp.bottomMargin != wantBm) {
                    qlp.gravity = wantGrav;
                    qlp.topMargin = wantTm;
                    qlp.rightMargin = wantRm;
                    qlp.bottomMargin = wantBm;
                    quickOrbBtn.setLayoutParams(qlp);
                }
            }
        }
        if (quickSheetOpen && (activeTab != TAB_SCREEN || keyboardOpen)) {
            closeQuickActionsSheet(false);
        }
        if (scrollWheelBar != null) {
            if (activeTab != TAB_SCREEN && scrollWheelBar.isOpen()) {
                scrollWheelBar.close();
            } else if (scrollWheelBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams wlp = (FrameLayout.LayoutParams) scrollWheelBar.getLayoutParams();
                wlp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
                int wantRm = isLandscape ? (dp(74) + Math.max(0, lastInsetRight)) : dp(8);
                if (wlp.rightMargin != wantRm) {
                    wlp.rightMargin = wantRm;
                    scrollWheelBar.setLayoutParams(wlp);
                }
                scrollWheelBar.post(new Runnable() {
                    @Override public void run() {
                        if (scrollWheelBar != null) scrollWheelBar.clampCurrentPosition();
                    }
                });
            }
        }
        if (openAppsOverlay != null && openAppsOverlay.isOpen() && (activeTab != TAB_SCREEN || (keyboardOpen && isLandscape))) {
            openAppsOverlay.close(false);
        }
        if (radialPieOverlay != null && radialPieOverlay.isOpen() && (activeTab != TAB_SCREEN || (keyboardOpen && isLandscape))) {
            radialPieOverlay.close(false);
        }
        updateScreenStageLayout();

        if (rootLayout != null) {
            int topPad = fullScreen ? 0 : (lastInsetTop > 0 ? lastInsetTop : getFallbackStatusBarHeight());
            int rootViewH = rootLayout.getRootView() != null ? rootLayout.getRootView().getHeight() : 0;
            int curRootH = rootLayout.getHeight();
            int alreadyResized = (rootViewH > 0 && curRootH > 0 && rootViewH > curRootH) ? (rootViewH - curRootH) : 0;
            int neededImePad = currentImeHeight > 0 ? Math.max(0, currentImeHeight - alreadyResized) : 0;
            int bottomPad = currentImeHeight > 0 ? neededImePad : (fullScreen ? 0 : lastInsetBottom);
            rootLayout.setPadding(0, topPad, 0, bottomPad);
        }
        try {
            View decor = getWindow().getDecorView();
            if (fullScreen && currentImeHeight <= 0) {
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                );
            } else if (fullScreen) {
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                );
            } else {
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        } catch (Exception ignored) {}
        applyTabWindowBackdrop();
        updateKeyboardBarLayout();
    }

    private void onImeHeightChanged(int newImePx) {
        if (newImePx == currentImeHeight) return;
        boolean wasOpen = currentImeHeight > dp(80);
        boolean nowOpen = newImePx > dp(80);
        currentImeHeight = newImePx;
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        if (rootLayout != null) {
            rootLayout.post(new Runnable() {
                @Override public void run() { applyOrientationChrome(); }
            });
        }
        if (nowOpen) {
            keyboardOpen = true;
            if (keyboardBar != null) keyboardBar.setVisibility(View.VISIBLE);
            setKbKeysExpanded(false);
            if (isLandscape) {
                if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
                if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
                if (radialOrbBtn != null) radialOrbBtn.setVisibility(View.GONE);
            } else {
                if (radialOrbBtn != null && activeTab == TAB_SCREEN) radialOrbBtn.setVisibility(View.VISIBLE);
                if (bottomStatusPill != null && activeTab == TAB_SCREEN) bottomStatusPill.setVisibility(View.VISIBLE);
            }
            if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
            if (screenCanvas != null) screenCanvas.focusForKeyboard(lastTapNormX, lastTapNormY);
            sendStreamConfigToWs();
        } else if (wasOpen) {
            keyboardOpen = false;
            setKbKeysExpanded(false);
            resetLiveKeyBuffer();
            if (keyboardBar != null) keyboardBar.setVisibility(View.GONE);
            if (screenCanvas != null) screenCanvas.restoreAfterKeyboard();
            if (radialOrbBtn != null && activeTab == TAB_SCREEN) radialOrbBtn.setVisibility(View.VISIBLE);
            if (bottomStatusPill != null) {
                bottomStatusPill.setVisibility((activeTab == TAB_SCREEN && !isLandscape) ? View.VISIBLE : View.GONE);
            }
            updateScreenStageLayout();
            sendStreamConfigToWs();
            if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        }
    }

    private void scheduleFabDim(long delayMs) {
        mainHandler.removeCallbacks(dimAnydeskFabTask);
        if (isLandscape) {
            mainHandler.postDelayed(dimAnydeskFabTask, delayMs);
        }
    }

    private void wakeFabOpacity() {
        if (radialOrbBtn != null) {
            radialOrbBtn.animate().cancel();
            radialOrbBtn.setAlpha(1.0f);
        }
        scheduleFabDim(2600L);
    }

    private void notifyUserActivity() {
        lastUserActionMs = SystemClock.uptimeMillis();
        wakeScreenLoopNow();
    }

    private void wakeScreenLoopNow() {
        synchronized (frameWakeMonitor) {
            frameWakeMonitor.notifyAll();
        }
    }

    private void buildUi() {
        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(pal.bg);

        if (Build.VERSION.SDK_INT >= 20) {
            rootLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int sysTop = insets.getSystemWindowInsetTop();
                    int sysBot = insets.getSystemWindowInsetBottom();
                    int sysLeft = insets.getSystemWindowInsetLeft();
                    int sysRight = insets.getSystemWindowInsetRight();
                    if (Build.VERSION.SDK_INT >= 28) {
                        android.view.DisplayCutout dc = insets.getDisplayCutout();
                        if (dc != null) {
                            sysLeft = Math.max(sysLeft, dc.getSafeInsetLeft());
                            sysRight = Math.max(sysRight, dc.getSafeInsetRight());
                        }
                    }
                    lastInsetLeft = sysLeft;
                    lastInsetRight = sysRight;
                    if (sysTop > 0) lastInsetTop = sysTop;
                    if (!isLandscape && sysBot > 0 && sysBot < dp(90)) lastInsetBottom = sysBot;
                    int imePx = 0;
                    if (Build.VERSION.SDK_INT >= 30) {
                        imePx = insets.getInsets(WindowInsets.Type.ime()).bottom;
                    }
                    if (imePx > 0 || currentImeHeight > 0) {
                        onImeHeightChanged(imePx);
                    } else {
                        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
                    }
                    return insets;
                }
            });
        }
        rootLayout.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (Build.VERSION.SDK_INT >= 30) return;
                Rect r = new Rect();
                rootLayout.getWindowVisibleDisplayFrame(r);
                int screenH = rootLayout.getRootView().getHeight();
                int diff = screenH - r.bottom;
                onImeHeightChanged(diff > dp(110) ? diff : 0);
            }
        });

        // ─── Full-Screen Content Container (100% Unobstructed Screen + Floating iOS Dynamic Pill) ───
        FrameLayout body = new FrameLayout(this);
        rootLayout.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 1) LIVE SCREEN TAB (Portrait: PC Screen Pinned Top + Rocket Trackpad Below; Landscape: Left Notch-Safe Screen + Right Trackpad/Controls)
        screenTabWrap = new FrameLayout(this);
        screenTabWrap.setBackgroundColor(Color.parseColor("#08080B"));
        if (Build.VERSION.SDK_INT >= 17) screenTabWrap.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);

        screenPortraitCol = new LinearLayout(this);
        screenPortraitCol.setOrientation(LinearLayout.VERTICAL);
        screenPortraitCol.setGravity(Gravity.TOP);
        if (Build.VERSION.SDK_INT >= 17) screenPortraitCol.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        screenPortraitCol.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int nw = r - l, nh = b - t;
                if (nw > 0 && nh > 0 && (nw != lastStageColW || nh != lastStageColH)) {
                    lastStageColW = nw;
                    lastStageColH = nh;
                    v.post(new Runnable() {
                        @Override public void run() { updateScreenStageLayout(); }
                    });
                }
            }
        });

        screenStageWrap = new FrameLayout(this);
        screenStageWrap.setBackgroundColor(Color.TRANSPARENT);
        screenStageWrap.setClipChildren(true);
        screenStageWrap.setClipToPadding(true);
        if (Build.VERSION.SDK_INT >= 21) {
            screenStageWrap.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
            screenStageWrap.setClipToOutline(true);
        }

        videoSurfaceView = new SurfaceView(this);
        videoSurfaceView.setZOrderMediaOverlay(false);
        videoSurfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                videoSurface = holder.getSurface();
                applyHighRefreshRate(videoSurface);
                h264NeedKey = true;
                lastSurfSx = -1f;
                if (screenCanvas != null) screenCanvas.updateVideoTransform();
                final byte[] cachedKey = lastH264KeyPacket;
                if (cachedKey != null && h264Codec == null && alive) {
                    infoExec.execute(new Runnable() {
                        @Override public void run() { feedH264Packet(cachedKey); }
                    });
                }
            }
            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                videoSurface = holder.getSurface();
                applyHighRefreshRate(videoSurface);
                lastSurfSx = -1f;
                if (screenCanvas != null) screenCanvas.updateVideoTransform();
            }
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                releaseH264Decoder(true);
                videoSurface = null;
            }
        });
        screenStageWrap.addView(videoSurfaceView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        screenCanvas = new RemoteScreenCanvas(this);
        screenCanvas.setKeepScreenOn(true);
        screenStageWrap.addView(screenCanvas, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Hidden 1x1 Direct-InputConnection Receiver for Clean AR/EN & Voice Typing (Zero TextWatcher Loops!)
        liveKeyInput = new LiveKeyEditText(this);
        liveKeyInput.setAlpha(0f);
        liveKeyInput.setFocusable(true);
        liveKeyInput.setFocusableInTouchMode(true);
        screenStageWrap.addView(liveKeyInput, new FrameLayout.LayoutParams(1, 1));

        screenOverlayMsg = new TextView(this);
        screenOverlayMsg.setText(t("Connecting to PC screen...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0627\u062a\u0635\u0627\u0644 \u0628\u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."));
        screenOverlayMsg.setTextColor(pal.textStrong);
        screenOverlayMsg.setTextSize(13f);
        screenOverlayMsg.setGravity(Gravity.CENTER);
        screenOverlayMsg.setPadding(dp(20), dp(12), dp(20), dp(12));
        screenOverlayMsg.setBackground(TalqaTheme.strokeCard(this, pal.dark ? Color.parseColor("#EC111217") : Color.parseColor("#F2FFFFFF"), pal.line, 16));
        screenStageWrap.addView(screenOverlayMsg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        screenPortraitCol.addView(screenStageWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240)));

        // ─── Portrait Lower Section: 100% Seamless Invisible Rocket Trackpad ───
        portraitPadSection = new LinearLayout(this);
        portraitPadSection.setOrientation(LinearLayout.VERTICAL);
        portraitPadSection.setBackgroundColor(Color.TRANSPARENT);

        liveTrackpadArea = new FrameLayout(this);
        liveTrackpadArea.setBackground(null);
        attachRocketTrackpadListener(liveTrackpadArea);

        portraitPadSection.addView(liveTrackpadArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        screenPortraitCol.addView(portraitPadSection, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        screenTabWrap.addView(screenPortraitCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle Borderless Floating Status Pill (Bottom-Left in Portrait)
        bottomStatusPill = new LinearLayout(this);
        bottomStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        bottomStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        bottomStatusPill.setPadding(dp(9), dp(5), dp(8), dp(5));
        bottomStatusPill.setAlpha(0.72f);
        bottomStatusPill.setBackground(TalqaTheme.ripple(
                TalqaTheme.card(this, Color.parseColor("#5514161E"), 99),
                Color.parseColor("#28FFFFFF")));

        bottomStatusDot = new View(this);
        bottomStatusDot.setBackground(makeCard("#F59E0B", 99));
        LinearLayout.LayoutParams bsdLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        bsdLp.setMarginEnd(dp(5));
        bottomStatusPill.addView(bottomStatusDot, bsdLp);

        bottomStatusTxt = new TextView(this);
        bottomStatusTxt.setText(t("Connecting", "\u062c\u0627\u0631\u064a"));
        bottomStatusTxt.setTextColor(Color.parseColor("#FAFAFA"));
        bottomStatusTxt.setTextSize(10.5f);
        bottomStatusTxt.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        bottomStatusTxt.setSingleLine(true);
        bottomStatusPill.addView(bottomStatusTxt);

        android.widget.ImageView bChev = new android.widget.ImageView(this);
        bChev.setImageDrawable(TalqaTheme.icon(this, "down", 10, Color.parseColor("#9CA3AF")));
        LinearLayout.LayoutParams bcLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        bcLp.setMarginStart(dp(4));
        bottomStatusPill.addView(bChev, bcLp);

        bottomStatusPill.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (openAppsOverlay == null) return false;
                return openAppsOverlay.handlePillTouch(v, ev);
            }
        });
        FrameLayout.LayoutParams bspLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        bspLp.bottomMargin = dp(18);
        bspLp.leftMargin = dp(12);
        screenTabWrap.addView(bottomStatusPill, bspLp);

        // Bottom-Right Quick Actions Circle (matches iOS Bottom Orb)
        quickOrbBtn = new FrameLayout(this);
        quickOrbBtn.setBackground(TalqaTheme.ripple(
                TalqaTheme.strokeCard(this, Color.parseColor("#E8161822"), Color.parseColor("#26FFFFFF"), 99),
                Color.parseColor("#2AFFFFFF")));
        if (Build.VERSION.SDK_INT >= 21) quickOrbBtn.setElevation(dp(16));
        quickOrbIco = new android.widget.ImageView(this);
        quickOrbIco.setImageDrawable(TalqaTheme.icon(this, "bolt", 18, Color.WHITE));
        quickOrbBtn.addView(quickOrbIco, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        quickOrbDot = new View(this);
        quickOrbDot.setBackground(makeCard("#34C759", 99));
        quickOrbDot.setVisibility(View.GONE);
        FrameLayout.LayoutParams qdLp = new FrameLayout.LayoutParams(dp(6), dp(6), Gravity.TOP | Gravity.RIGHT);
        qdLp.topMargin = dp(6);
        qdLp.rightMargin = dp(6);
        quickOrbBtn.addView(quickOrbDot, qdLp);
        quickOrbBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQuickActionsSheet(); }
        });
        FrameLayout.LayoutParams qbLp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.RIGHT);
        qbLp.bottomMargin = dp(17);
        qbLp.rightMargin = dp(14);
        screenTabWrap.addView(quickOrbBtn, qbLp);

        quickActionsOverlay = buildQuickActionsOverlay();
        quickActionsOverlay.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) quickActionsOverlay.setElevation(dp(22));
        screenTabWrap.addView(quickActionsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ─── Signature iOS Radial Orb (Press & Slide Semi-Circle Menu in BOTH Portrait & Landscape) ───
        radialOrbBtn = new FrameLayout(this);
        radialOrbBtn.setBackground(TalqaTheme.strokeCard(this, Color.parseColor("#F0151720"), pal.accentBg, 99));
        if (Build.VERSION.SDK_INT >= 21) radialOrbBtn.setElevation(dp(18));
        radialOrbIco = new android.widget.ImageView(this);
        radialOrbIco.setImageDrawable(TalqaTheme.icon(this, "display", 22, Color.WHITE));
        radialOrbBtn.addView(radialOrbIco, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        radialOrbBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (radialPieOverlay == null) return false;
                return radialPieOverlay.handleOrbTouch(v, ev);
            }
        });
        FrameLayout.LayoutParams orbLp = new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        orbLp.bottomMargin = dp(12);
        screenTabWrap.addView(radialOrbBtn, orbLp);

        // Persistent Floating 3D Glass Mouse-Wheel Scroll Bar (stays open until user taps X, slim & draggable)
        scrollWheelBar = new ScrollWheelBarView(this);
        scrollWheelBar.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) scrollWheelBar.setElevation(dp(17));
        FrameLayout.LayoutParams swbLp = new FrameLayout.LayoutParams(dp(40), dp(216), Gravity.END | Gravity.CENTER_VERTICAL);
        swbLp.rightMargin = dp(8);
        screenTabWrap.addView(scrollWheelBar, swbLp);
        scrollWheelBar.restoreSavedPosition();

        body.addView(screenTabWrap);

        // 2) APPLE MAGIC TRACKPAD TAB
        padTabWrap = buildTrackpadTab();
        padTabWrap.setVisibility(View.GONE);
        body.addView(padTabWrap);

        // 3) iOS CONTROL CENTER TAB
        ctrlTabWrap = buildControlsTab();
        ctrlTabWrap.setVisibility(View.GONE);
        body.addView(ctrlTabWrap);

        // ─── Ultra-Simple Floating iOS Dynamic Pill (Tap to Open Sleek Glass Switcher) ───
        topIslandPill = new LinearLayout(this);
        topIslandPill.setOrientation(LinearLayout.HORIZONTAL);
        topIslandPill.setGravity(Gravity.CENTER_VERTICAL);
        topIslandPill.setPadding(dp(11), dp(6), dp(10), dp(6));
        topIslandPill.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        if (Build.VERSION.SDK_INT >= 21) topIslandPill.setElevation(dp(12));

        islandDot = new View(this);
        islandDot.setBackground(makeCard("#F59E0B", 99));
        LinearLayout.LayoutParams idLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        idLp.setMarginEnd(dp(7));
        topIslandPill.addView(islandDot, idLp);

        islandTabIcon = new android.widget.ImageView(this);
        islandTabIcon.setImageDrawable(TalqaTheme.icon(this, "display", 13, pal.accentText));
        LinearLayout.LayoutParams iiLp = new LinearLayout.LayoutParams(dp(13), dp(13));
        iiLp.setMarginEnd(dp(5));
        topIslandPill.addView(islandTabIcon, iiLp);

        islandTabLabel = new TextView(this);
        islandTabLabel.setText(t("Screen", "\u0627\u0644\u0634\u0627\u0634\u0629"));
        islandTabLabel.setTextColor(pal.textStrong);
        islandTabLabel.setTextSize(11.5f);
        islandTabLabel.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        islandTabLabel.setSingleLine(true);
        topIslandPill.addView(islandTabLabel);

        islandChevron = new android.widget.ImageView(this);
        islandChevron.setImageDrawable(TalqaTheme.icon(this, "down", 12, pal.muted));
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        icLp.setMarginStart(dp(5));
        topIslandPill.addView(islandChevron, icLp);

        topIslandPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setTopMenuOpen(!topMenuOpen); }
        });
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pillLp.topMargin = dp(8);
        body.addView(topIslandPill, pillLp);

        // ─── Collapsible Floating iOS Liquid-Glass Drawer (Header + Screen/Trackpad/Controls) ───
        topMenuOverlay = new FrameLayout(this);
        topMenuOverlay.setBackgroundColor(Color.parseColor("#73000000"));
        topMenuOverlay.setVisibility(View.GONE);
        topMenuOverlay.setClickable(true);
        topMenuOverlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setTopMenuOpen(false); }
        });
        if (Build.VERSION.SDK_INT >= 21) topMenuOverlay.setElevation(dp(20));

        topMenuCard = new LinearLayout(this);
        topMenuCard.setOrientation(LinearLayout.VERTICAL);
        topMenuCard.setPadding(dp(12), dp(10), dp(12), dp(12));
        topMenuCard.setBackground(TalqaTheme.strokeCard(this, pal.dark ? Color.parseColor("#F5111217") : Color.parseColor("#F5FFFFFF"), pal.line, 22));
        if (Build.VERSION.SDK_INT >= 21) topMenuCard.setElevation(dp(22));
        topMenuCard.setClickable(true); // Prevent taps inside card from closing scrim

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        android.widget.ImageView backBtn = makeGlassIconBtn("back", 32, 18, pal.textStrong, pal.surface2, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        ((LinearLayout.LayoutParams) backBtn.getLayoutParams()).setMarginEnd(dp(10));
        topBar.addView(backBtn);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(this);
        statusDot.setBackground(makeCard("#F59E0B", 99));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dLp.setMarginEnd(dp(7));
        titleLine.addView(statusDot, dLp);

        headerTitle = new TextView(this);
        headerTitle.setText(pcName.isEmpty() ? t("Remote PC", "\u0627\u0644\u062a\u062d\u0643\u0645 \u0641\u064a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631") : pcName);
        headerTitle.setTextColor(pal.textStrong);
        headerTitle.setTextSize(14f);
        headerTitle.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        headerTitle.setSingleLine(true);
        headerTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleLine.addView(headerTitle);
        titleCol.addView(titleLine);

        headerSub = new TextView(this);
        headerSub.setText(activeBaseUrl != null && activeBaseUrl.startsWith("https://")
                ? t("Cloud Live · Encrypted", "\u0627\u062a\u0635\u0627\u0644 \u0633\u062d\u0627\u0628\u064a \u0645\u0634\u0641\u0651\u0631")
                : t("Local Direct", "\u0627\u062a\u0635\u0627\u0644 \u0645\u0628\u0627\u0634\u0631"));
        headerSub.setTextColor(pal.muted);
        headerSub.setTextSize(10.5f);
        headerSub.setSingleLine(true);
        titleCol.addView(headerSub);

        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout wakeTopBtn = new LinearLayout(this);
        wakeTopBtn.setOrientation(LinearLayout.HORIZONTAL);
        wakeTopBtn.setGravity(Gravity.CENTER_VERTICAL);
        wakeTopBtn.setPadding(dp(10), dp(6), dp(11), dp(6));
        wakeTopBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 99), pal.ripple));
        android.widget.ImageView wIco = new android.widget.ImageView(this);
        wIco.setImageDrawable(TalqaTheme.icon(this, "bolt", 13, pal.accentText));
        LinearLayout.LayoutParams wiLp = new LinearLayout.LayoutParams(dp(13), dp(13));
        wiLp.setMarginEnd(dp(4));
        wakeTopBtn.addView(wIco, wiLp);
        TextView wTxt = new TextView(this);
        wTxt.setText(t("Wake", "\u0625\u064a\u0642\u0627\u0638"));
        wTxt.setTextColor(pal.textStrong);
        wTxt.setTextSize(11f);
        wTxt.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        wakeTopBtn.addView(wTxt);
        wakeTopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { wakePcNow(); setTopMenuOpen(false); }
        });
        LinearLayout.LayoutParams wtLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wtLp.setMarginEnd(dp(7));
        topBar.addView(wakeTopBtn, wtLp);

        android.widget.ImageView rotBtn = makeGlassIconBtn("rotate_screen", 32, 16, pal.textStrong, pal.surface2, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { setTopMenuOpen(false); toggleOrientation(); }
        });
        topBar.addView(rotBtn);

        topMenuCard.addView(topBar);

        // Sleek iOS Segmented Control inside the collapsible glass drawer
        segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(dp(3), dp(3), dp(3), dp(3));
        segWrap.setBackground(TalqaTheme.card(this, pal.dark ? Color.parseColor("#0A0A0D") : pal.surface2, 14));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.topMargin = dp(10);

        tabScreenBtn = makeSegBtn(t("Screen", "\u0627\u0644\u0634\u0627\u0634\u0629"), "display", TAB_SCREEN);
        tabPadBtn = makeSegBtn(t("Trackpad", "\u0627\u0644\u0645\u0627\u0648\u0633"), "trackpad", TAB_PAD);
        tabCtrlBtn = makeSegBtn(t("Controls", "\u0627\u0644\u062a\u062d\u0643\u0645"), "sliders", TAB_CONTROLS);
        segWrap.addView(tabScreenBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(tabPadBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(tabCtrlBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topMenuCard.addView(segWrap, swLp);

        drawerWindowsScroll = new HorizontalScrollView(this);
        drawerWindowsScroll.setHorizontalScrollBarEnabled(false);
        drawerWindowsScroll.setVisibility(View.GONE);
        drawerWindowsRow = new LinearLayout(this);
        drawerWindowsRow.setOrientation(LinearLayout.HORIZONTAL);
        drawerWindowsRow.setGravity(Gravity.CENTER_VERTICAL);
        drawerWindowsScroll.addView(drawerWindowsRow);
        LinearLayout.LayoutParams dwsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dwsLp.topMargin = dp(10);
        topMenuCard.addView(drawerWindowsScroll, dwsLp);

        // AnyDesk Speed / Quality + Instant Keyframe Strip
        LinearLayout qualRow = new LinearLayout(this);
        qualRow.setOrientation(LinearLayout.HORIZONTAL);
        qualRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrLp.topMargin = dp(10);
        drawerQualEco = makeDrawerChip(t("Eco", "\u062a\u0648\u0641\u064a\u0631"), new View.OnClickListener() {
            @Override public void onClick(View v) { setQualityAndApply(QUAL_ECO); }
        });
        drawerQualFast = makeDrawerChip(t("Fast", "\u0633\u0631\u064a\u0639"), new View.OnClickListener() {
            @Override public void onClick(View v) { setQualityAndApply(QUAL_FAST); }
        });
        drawerQualHd = makeDrawerChip("HD", new View.OnClickListener() {
            @Override public void onClick(View v) { setQualityAndApply(QUAL_HD); }
        });
        TextView keyframeBtn = makeDrawerChip(t("Refresh", "\u062a\u062d\u062f\u064a\u062b"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                infoExec.execute(new Runnable() {
                    @Override public void run() { writePcWsJson("{\"type\":\"keyframe\"}"); }
                });
                setTopMenuOpen(false);
            }
        });
        qualRow.addView(drawerQualEco, weightLp(1f, 0, 5));
        qualRow.addView(drawerQualFast, weightLp(1f, 0, 5));
        qualRow.addView(drawerQualHd, weightLp(1f, 0, 5));
        qualRow.addView(keyframeBtn, weightLp(1f, 0, 0));
        topMenuCard.addView(qualRow, qrLp);

        // AnyDesk Quick Windows Actions Strip
        HorizontalScrollView actScroll = new HorizontalScrollView(this);
        actScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] winActs = new String[][]{
            {t("Task Mgr", "\u0625\u062f\u0627\u0631\u0629 \u0627\u0644\u0645\u0647\u0627\u0645"), "task_mgr"},
            {"Alt+Tab", "alt_tab"},
            {t("Desktop", "\u0627\u0644\u0645\u0643\u062a\u0628"), "desktop"},
            {"Win", "win"},
            {"Alt+F4", "alt_f4"}
        };
        for (final String[] wa : winActs) {
            TextView ch = makeDrawerChip(wa[0], new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sendKey(wa[1]);
                    setTopMenuOpen(false);
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMarginEnd(dp(6));
            actRow.addView(ch, clp);
        }
        drawerPrivacyBtn = makeDrawerChip(t("Privacy", "\u062e\u0635\u0648\u0635\u064a\u0629"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                togglePrivacyBlackout();
                setTopMenuOpen(false);
            }
        });
        LinearLayout.LayoutParams pplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pplp.setMarginEnd(dp(6));
        actRow.addView(drawerPrivacyBtn, pplp);
        actRow.addView(makeDrawerChip(t("Lock PC", "\u0642\u0641\u0644"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                setTopMenuOpen(false);
                confirmPower("lock", t("Lock Windows screen?", "\u0642\u0641\u0644 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f"));
            }
        }));
        actScroll.addView(actRow);
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        asLp.topMargin = dp(8);
        topMenuCard.addView(actScroll, asLp);
        updateQualityButtonStyle();

        FrameLayout.LayoutParams mcLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        mcLp.topMargin = dp(8);
        mcLp.leftMargin = dp(12);
        mcLp.rightMargin = dp(12);
        topMenuOverlay.addView(topMenuCard, mcLp);

        radialPieOverlay = new RadialPieOverlayView(this);
        radialPieOverlay.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) radialPieOverlay.setElevation(dp(19));
        body.addView(radialPieOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        openAppsOverlay = new OpenAppsStackOverlayView(this);
        openAppsOverlay.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) openAppsOverlay.setElevation(dp(19));
        body.addView(openAppsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        body.addView(topMenuOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ─── Always-Dark Obsidian Floating Keyboard Bar + Landscape Live Typing Preview ───
        keyboardBar = new FrameLayout(this);
        keyboardBar.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) keyboardBar.setElevation(dp(18));

        int kbGlassBg = Color.parseColor("#F2111217");
        int kbGlassLine = Color.parseColor("#2AFFFFFF");
        int kbChipBg = Color.parseColor("#222530");
        int kbTextStrong = Color.parseColor("#FAFAFA");
        int kbTextSoft = Color.parseColor("#B8BCC8");
        int kbAccentBg = Color.parseColor("#E50914");
        int kbRipple = Color.parseColor("#28FFFFFF");

        // 1) Collapsed Mini-Pill: [ (⌨ when peeking) | ⌘ | ⌄ ] tucked cleanly at bottom-right above keyboard
        kbMiniPill = new LinearLayout(this);
        kbMiniPill.setOrientation(LinearLayout.HORIZONTAL);
        kbMiniPill.setGravity(Gravity.CENTER_VERTICAL);
        kbMiniPill.setPadding(dp(5), dp(4), dp(5), dp(4));
        kbMiniPill.setBackground(TalqaTheme.strokeCard(this, kbGlassBg, kbGlassLine, 99));
        if (Build.VERSION.SDK_INT >= 21) kbMiniPill.setElevation(dp(12));

        miniPreviewBtn = makeGlassIconBtn("keyboard", 30, 15, Color.WHITE, kbAccentBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) {
                kbPeekScreen = false;
                updateKeyboardBarLayout();
            }
        });
        miniPreviewBtn.setVisibility(View.GONE);
        ((LinearLayout.LayoutParams) miniPreviewBtn.getLayoutParams()).setMarginEnd(dp(4));
        kbMiniPill.addView(miniPreviewBtn);

        android.widget.ImageView openKeysBtn = makeGlassIconBtn("command", 30, 15, kbTextStrong, kbChipBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { setKbKeysExpanded(true); }
        });
        kbMiniPill.addView(openKeysBtn);

        View miniSep = makeHairlineSep(16);
        miniSep.setBackgroundColor(Color.parseColor("#26FFFFFF"));
        kbMiniPill.addView(miniSep);

        android.widget.ImageView miniHideKbBtn = makeGlassIconBtn("down", 30, 15, kbTextSoft, Color.TRANSPARENT, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { hideLiveKeyboard(); }
        });
        kbMiniPill.addView(miniHideKbBtn);

        FrameLayout.LayoutParams kmpLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        kmpLp.bottomMargin = dp(4);
        kmpLp.rightMargin = dp(6);
        keyboardBar.addView(kbMiniPill, kmpLp);

        // 2) Landscape Live Typing Preview Bar: shows live text above keyboard + [↵] + [👁] + [⌘] + [⌄]
        kbPreviewBar = new LinearLayout(this);
        kbPreviewBar.setOrientation(LinearLayout.HORIZONTAL);
        kbPreviewBar.setGravity(Gravity.CENTER_VERTICAL);
        kbPreviewBar.setPadding(dp(10), dp(4), dp(5), dp(4));
        kbPreviewBar.setBackground(TalqaTheme.strokeCard(this, kbGlassBg, kbGlassLine, 99));
        kbPreviewBar.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) kbPreviewBar.setElevation(dp(14));

        View previewDot = new View(this);
        GradientDrawable dotGd = new GradientDrawable();
        dotGd.setShape(GradientDrawable.OVAL);
        dotGd.setColor(kbAccentBg);
        previewDot.setBackground(dotGd);
        LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        pdLp.setMarginEnd(dp(8));
        kbPreviewBar.addView(previewDot, pdLp);

        kbPreviewScroll = new HorizontalScrollView(this);
        kbPreviewScroll.setHorizontalScrollBarEnabled(false);
        kbPreviewScroll.setFillViewport(true);
        kbPreviewTxt = new TextView(this);
        kbPreviewTxt.setTextSize(14.5f);
        kbPreviewTxt.setTextColor(kbTextStrong);
        kbPreviewTxt.setHint(t("Type here — live on PC...", "\u0627\u0643\u062a\u0628 \u0647\u0646\u0627 \u2014 \u0628\u064a\u0638\u0647\u0631 \u0645\u0628\u0627\u0634\u0631\u0629 \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."));
        kbPreviewTxt.setHintTextColor(Color.parseColor("#8A8F9E"));
        kbPreviewTxt.setSingleLine(true);
        kbPreviewTxt.setTypeface(TalqaTheme.fontMedium(RemotePcActivity.this));
        if (Build.VERSION.SDK_INT >= 17) kbPreviewTxt.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        kbPreviewTxt.setGravity(Gravity.CENTER_VERTICAL);
        kbPreviewTxt.setPadding(dp(2), dp(5), dp(6), dp(5));
        kbPreviewScroll.addView(kbPreviewTxt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        kbPreviewBar.addView(kbPreviewScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.ImageView prevEnterBtn = makeGlassIconBtn("enter", 30, 15, Color.WHITE, kbAccentBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) {
                notifyUserActivity();
                sendKey("enter");
                clearLivePreview();
            }
        });
        ((LinearLayout.LayoutParams) prevEnterBtn.getLayoutParams()).setMarginStart(dp(4));
        kbPreviewBar.addView(prevEnterBtn);

        android.widget.ImageView prevPeekBtn = makeGlassIconBtn("eye", 30, 15, kbTextSoft, kbChipBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) {
                kbPeekScreen = true;
                updateKeyboardBarLayout();
            }
        });
        ((LinearLayout.LayoutParams) prevPeekBtn.getLayoutParams()).setMarginStart(dp(4));
        kbPreviewBar.addView(prevPeekBtn);

        android.widget.ImageView prevCmdBtn = makeGlassIconBtn("command", 30, 15, kbTextStrong, kbChipBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { setKbKeysExpanded(true); }
        });
        ((LinearLayout.LayoutParams) prevCmdBtn.getLayoutParams()).setMarginStart(dp(4));
        kbPreviewBar.addView(prevCmdBtn);

        android.widget.ImageView prevHideBtn = makeGlassIconBtn("down", 28, 14, kbTextSoft, Color.TRANSPARENT, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { hideLiveKeyboard(); }
        });
        ((LinearLayout.LayoutParams) prevHideBtn.getLayoutParams()).setMarginStart(dp(2));
        kbPreviewBar.addView(prevHideBtn);

        FrameLayout.LayoutParams kpbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        kpbLp.bottomMargin = dp(4);
        kpbLp.leftMargin = dp(8);
        kpbLp.rightMargin = dp(8);
        keyboardBar.addView(kbPreviewBar, kpbLp);

        // 3) Full AnyDesk Special-Keys Capsule (Sticky Modifiers + Nav + Fn F1..F12)
        kbExpandedWrap = new LinearLayout(this);
        kbExpandedWrap.setOrientation(LinearLayout.HORIZONTAL);
        kbExpandedWrap.setGravity(Gravity.CENTER_VERTICAL);
        kbExpandedWrap.setPadding(dp(5), dp(4), dp(5), dp(4));
        kbExpandedWrap.setBackground(TalqaTheme.strokeCard(this, kbGlassBg, kbGlassLine, 99));
        kbExpandedWrap.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) kbExpandedWrap.setElevation(dp(14));

        kbKeysScroll = new HorizontalScrollView(this);
        kbKeysScroll.setHorizontalScrollBarEnabled(false);
        kbKeysRow = new LinearLayout(this);
        kbKeysRow.setOrientation(LinearLayout.HORIZONTAL);
        kbKeysRow.setGravity(Gravity.CENTER_VERTICAL);
        kbKeysScroll.addView(kbKeysRow);
        kbExpandedWrap.addView(kbKeysScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rebuildKbKeysRow();

        android.widget.ImageView bsBtn = makeGlassIconBtn("backspace", 28, 14, kbTextStrong, kbChipBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { notifyUserActivity(); sendKey("backspace"); appendLivePreview(1, ""); }
        });
        ((LinearLayout.LayoutParams) bsBtn.getLayoutParams()).setMargins(dp(3), 0, dp(2), 0);
        kbExpandedWrap.addView(bsBtn);

        android.widget.ImageView entBtn = makeGlassIconBtn("enter", 28, 14, kbTextStrong, kbChipBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { notifyUserActivity(); sendKey("enter"); clearLivePreview(); }
        });
        ((LinearLayout.LayoutParams) entBtn.getLayoutParams()).setMargins(dp(1), 0, dp(2), 0);
        kbExpandedWrap.addView(entBtn);

        android.widget.ImageView collapseKbKeysBtn = makeGlassIconBtn("close", 28, 13, kbTextSoft, Color.TRANSPARENT, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { setKbKeysExpanded(false); }
        });
        kbExpandedWrap.addView(collapseKbKeysBtn);

        android.widget.ImageView hideKbBtn = makeGlassIconBtn("down", 28, 13, Color.WHITE, kbAccentBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) { hideLiveKeyboard(); }
        });
        ((LinearLayout.LayoutParams) hideKbBtn.getLayoutParams()).setMargins(dp(2), 0, dp(1), 0);
        kbExpandedWrap.addView(hideKbBtn);

        FrameLayout.LayoutParams kewLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        kewLp.bottomMargin = dp(8);
        kewLp.leftMargin = dp(8);
        kewLp.rightMargin = dp(8);
        keyboardBar.addView(kbExpandedWrap, kewLp);

        body.addView(keyboardBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(rootLayout);
    }

    private void updateKeyboardBarLayout() {
        if (keyboardBar == null || kbMiniPill == null || kbExpandedWrap == null || kbPreviewBar == null) return;
        int safeL = isLandscape ? Math.max(dp(8), lastInsetLeft + dp(4)) : dp(8);
        int safeR = isLandscape ? Math.max(dp(8), lastInsetRight + dp(4)) : dp(8);
        if (kbPreviewBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) kbPreviewBar.getLayoutParams();
            if (lp.leftMargin != safeL || lp.rightMargin != safeR) {
                lp.leftMargin = safeL;
                lp.rightMargin = safeR;
                kbPreviewBar.setLayoutParams(lp);
            }
        }
        if (kbExpandedWrap.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) kbExpandedWrap.getLayoutParams();
            if (lp.leftMargin != safeL || lp.rightMargin != safeR) {
                lp.leftMargin = safeL;
                lp.rightMargin = safeR;
                kbExpandedWrap.setLayoutParams(lp);
            }
        }
        if (kbMiniPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) kbMiniPill.getLayoutParams();
            int mr = Math.max(dp(6), safeR);
            if (lp.rightMargin != mr) {
                lp.rightMargin = mr;
                kbMiniPill.setLayoutParams(lp);
            }
        }
        if (miniPreviewBtn != null) {
            miniPreviewBtn.setVisibility((isLandscape && kbPeekScreen) ? View.VISIBLE : View.GONE);
        }

        kbMiniPill.animate().cancel();
        kbExpandedWrap.animate().cancel();
        kbPreviewBar.animate().cancel();
        if (kbKeysExpanded) {
            kbMiniPill.setVisibility(View.GONE);
            kbPreviewBar.setVisibility(View.GONE);
            kbExpandedWrap.setVisibility(View.VISIBLE);
            kbExpandedWrap.setAlpha(1f);
            kbExpandedWrap.setTranslationY(0f);
        } else if (isLandscape && !kbPeekScreen) {
            kbMiniPill.setVisibility(View.GONE);
            kbExpandedWrap.setVisibility(View.GONE);
            kbPreviewBar.setVisibility(View.VISIBLE);
            kbPreviewBar.setAlpha(1f);
        } else {
            kbExpandedWrap.setVisibility(View.GONE);
            kbPreviewBar.setVisibility(View.GONE);
            kbMiniPill.setVisibility(View.VISIBLE);
            kbMiniPill.setAlpha(0.92f);
        }
    }

    private void setKbKeysExpanded(boolean expanded) {
        kbKeysExpanded = expanded;
        updateKeyboardBarLayout();
    }

    private void clearLivePreview() {
        Runnable r = new Runnable() {
            @Override public void run() {
                liveTypedPreview.setLength(0);
                if (kbPreviewTxt != null) kbPreviewTxt.setText("");
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mainHandler.post(r);
    }

    private void appendLivePreview(final int bs, final String text) {
        Runnable r = new Runnable() {
            @Override public void run() {
                int rem = Math.min(Math.max(0, bs), liveTypedPreview.length());
                if (rem > 0) liveTypedPreview.delete(liveTypedPreview.length() - rem, liveTypedPreview.length());
                if (text != null && !text.isEmpty()) {
                    liveTypedPreview.append(text.replace('\r', ' ').replace('\n', ' '));
                }
                if (liveTypedPreview.length() > 300) {
                    liveTypedPreview.delete(0, liveTypedPreview.length() - 300);
                }
                if (kbPreviewTxt != null) {
                    final String val = liveTypedPreview.toString();
                    kbPreviewTxt.setText(val);
                    if (kbPreviewScroll != null) {
                        kbPreviewScroll.post(new Runnable() {
                            @Override public void run() {
                                if (kbPreviewScroll == null) return;
                                boolean hasAr = false;
                                for (int i = 0; i < val.length(); i++) {
                                    char c = val.charAt(i);
                                    if (c >= '\u0600' && c <= '\u06FF') { hasAr = true; break; }
                                }
                                kbPreviewScroll.fullScroll(hasAr ? View.FOCUS_LEFT : View.FOCUS_RIGHT);
                            }
                        });
                    }
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mainHandler.post(r);
    }

    private void resetLiveKeyBuffer() {
        if (liveKeyInput != null) liveKeyInput.resetComposing();
        clearLivePreview();
    }

    private TextView makeDrawerChip(String label, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(pal.textStrong);
        tv.setTextSize(11.5f);
        tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));
        tv.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.surface2, 12), pal.ripple));
        tv.setOnClickListener(l);
        return tv;
    }

    private void setQualityAndApply(int mode) {
        qualityUserPicked = true;
        qualityMode = mode;
        getSharedPreferences("talqa_phone", MODE_PRIVATE).edit().putInt("remote_quality_mode", qualityMode).apply();
        lastFrameHash = "";
        updateQualityButtonStyle();
        sendStreamConfigToWs();
        setTopMenuOpen(false);
    }

    private void attachRocketTrackpadListener(final FrameLayout padView) {
        padView.setOnTouchListener(new View.OnTouchListener() {
            float lastX, lastY, downX, downY, accDx, accDy, accScroll, accHScroll, lastVel;
            float twoStartSpan, twoStartMidX, twoStartMidY;
            long downTs, lastTapTs, twoDownTs, lastSendTs, prevMoveTs;
            int maxPtrs = 1;
            boolean moved, twoFinger, doubleTapArmed, dragActive;
            boolean hadMultiTouch, twoFingerMoved, multiClickSent, longPressRightFired;
            int activePointerId = MotionEvent.INVALID_POINTER_ID;

            final Runnable inertiaTask = new Runnable() {
                @Override public void run() {
                    if (Math.abs(lastVel) < 22f || !alive) { lastVel = 0f; return; }
                    int d = Math.max(-110, Math.min(110, Math.round(lastVel)));
                    lastVel *= 0.54f;
                    notifyUserActivity();
                    sendCoalescedScroll(d);
                    padView.postDelayed(this, 22L);
                }
            };

            final Runnable longPressRightTask = new Runnable() {
                @Override public void run() {
                    if (!moved && !hadMultiTouch && !twoFinger && !dragActive && !doubleTapArmed) {
                        longPressRightFired = true;
                        moved = true;
                        notifyUserActivity();
                        sendInputJson("{\"type\":\"click\",\"btn\":\"right\"}");
                        try { padView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
                    }
                }
            };

            final Runnable dtHoldTask = new Runnable() {
                @Override public void run() {
                    if (doubleTapArmed && !dragActive && !twoFinger && !hadMultiTouch) {
                        dragActive = true;
                        doubleTapArmed = false;
                        notifyUserActivity();
                        sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
                        try { padView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
                    }
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                int act = e.getActionMasked();
                int ptrs = e.getPointerCount();
                if (act == MotionEvent.ACTION_DOWN) {
                    padView.removeCallbacks(inertiaTask);
                    padView.removeCallbacks(dtHoldTask);
                    padView.removeCallbacks(longPressRightTask);
                    lastVel = 0f;
                    activePointerId = e.getPointerId(0);
                    downX = lastX = e.getX(0);
                    downY = lastY = e.getY(0);
                    downTs = SystemClock.uptimeMillis();
                    prevMoveTs = downTs;
                    moved = false;
                    twoFinger = false;
                    dragActive = false;
                    hadMultiTouch = false;
                    twoFingerMoved = false;
                    multiClickSent = false;
                    longPressRightFired = false;
                    maxPtrs = 1;
                    accDx = accDy = accScroll = accHScroll = 0f;
                    doubleTapArmed = (downTs - lastTapTs) < 280L;
                    if (dragLockActive) {
                        dragActive = true;
                        doubleTapArmed = false;
                        notifyUserActivity();
                        sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
                    } else if (doubleTapArmed) {
                        padView.postDelayed(dtHoldTask, 165L);
                    } else {
                        padView.postDelayed(longPressRightTask, 420L);
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_POINTER_DOWN && ptrs >= 2) {
                    padView.removeCallbacks(dtHoldTask);
                    padView.removeCallbacks(longPressRightTask);
                    doubleTapArmed = false;
                    hadMultiTouch = true;
                    twoFingerMoved = false;
                    maxPtrs = Math.max(maxPtrs, ptrs);
                    twoFinger = true;
                    twoDownTs = SystemClock.uptimeMillis();
                    twoStartSpan = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                    twoStartMidX = lastX = (e.getX(0) + e.getX(1)) * 0.5f;
                    twoStartMidY = lastY = (e.getY(0) + e.getY(1)) * 0.5f;
                    return true;
                }
                if (act == MotionEvent.ACTION_POINTER_UP) {
                    int upIdx = e.getActionIndex();
                    int upId = e.getPointerId(upIdx);
                    if (ptrs == 2 && !twoFingerMoved && !multiClickSent) {
                        long dur = SystemClock.uptimeMillis() - twoDownTs;
                        float mx = (e.getX(0) + e.getX(1)) * 0.5f;
                        float my = (e.getY(0) + e.getY(1)) * 0.5f;
                        if (dur < 360L && Math.hypot(mx - twoStartMidX, my - twoStartMidY) < dp(20)) {
                            multiClickSent = true;
                            moved = true;
                            notifyUserActivity();
                            sendInputJson("{\"type\":\"click\",\"btn\":\"" + (maxPtrs >= 3 ? "middle" : "right") + "\"}");
                            try { padView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); } catch (Exception ignored) {}
                        }
                    }
                    if (ptrs - 1 <= 1) {
                        int remIdx = (upIdx == 0) ? 1 : 0;
                        if (remIdx < ptrs) {
                            activePointerId = e.getPointerId(remIdx);
                            lastX = e.getX(remIdx);
                            lastY = e.getY(remIdx);
                        }
                        twoFinger = false;
                        accDx = accDy = accScroll = accHScroll = 0f;
                        prevMoveTs = SystemClock.uptimeMillis();
                    } else if (upId == activePointerId) {
                        for (int i = 0; i < ptrs; i++) {
                            if (i != upIdx) {
                                activePointerId = e.getPointerId(i);
                                lastX = e.getX(i);
                                lastY = e.getY(i);
                                prevMoveTs = SystemClock.uptimeMillis();
                                break;
                            }
                        }
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_MOVE) {
                    if (twoFinger && ptrs >= 2) {
                        float mx = (e.getX(0) + e.getX(1)) * 0.5f;
                        float my = (e.getY(0) + e.getY(1)) * 0.5f;
                        float dx = mx - lastX;
                        float dy = my - lastY;
                        lastX = mx;
                        lastY = my;
                        if (!twoFingerMoved) {
                            if (Math.hypot(mx - twoStartMidX, my - twoStartMidY) > dp(12)) {
                                twoFingerMoved = true;
                                moved = true;
                            } else {
                                return true;
                            }
                        }
                        accScroll += dy;
                        accHScroll += dx;
                        float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
                        lastVel = lastVel * 0.55f + (dy / dens) * 5.0f * 0.45f;
                        long now = SystemClock.uptimeMillis();
                        if (now - lastSendTs >= 16L) {
                            int dv = Math.round((accScroll / dens) * 5.0f);
                            int dh = Math.round((accHScroll / dens) * 4.2f);
                            boolean sent = false;
                            if (Math.abs(dv) >= 18) {
                                dv = Math.max(-180, Math.min(180, dv));
                                accScroll -= (dv / 5.0f) * dens;
                                notifyUserActivity();
                                sendCoalescedScroll(dv);
                                sent = true;
                            }
                            if (Math.abs(dh) >= 24 && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                                dh = Math.max(-160, Math.min(160, dh));
                                accHScroll -= (dh / 4.2f) * dens;
                                notifyUserActivity();
                                sendCoalescedHScroll(dh);
                                sent = true;
                            }
                            if (sent) lastSendTs = now;
                        }
                        return true;
                    }
                    int idx = e.findPointerIndex(activePointerId);
                    if (idx < 0) {
                        idx = 0;
                        activePointerId = e.getPointerId(0);
                        lastX = e.getX(0);
                        lastY = e.getY(0);
                        return true;
                    }
                    float cx = e.getX(idx);
                    float cy = e.getY(idx);
                    float dx = cx - lastX;
                    float dy = cy - lastY;
                    lastX = cx;
                    lastY = cy;
                    float moveDist = (float) Math.hypot(cx - downX, cy - downY);
                    if (moveDist > dp(6)) {
                        padView.removeCallbacks(longPressRightTask);
                    }
                    if (moveDist > dp(4)) {
                        moved = true;
                        if (doubleTapArmed && !dragActive && !hadMultiTouch) {
                            padView.removeCallbacks(dtHoldTask);
                            dragActive = true;
                            doubleTapArmed = false;
                            notifyUserActivity();
                            sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
                        }
                    }
                    long now = SystemClock.uptimeMillis();
                    float dtMs = prevMoveTs > 0L ? (float) (now - prevMoveTs) : 10f;
                    prevMoveTs = now;
                    float gain = computeTrackpadGain((float) Math.hypot(dx, dy), dtMs, padView.getWidth());
                    accDx += dx * gain;
                    accDy += dy * gain;
                    boolean isRem = pcWsUrl != null && pcWsUrl.startsWith("https://");
                    long moveStepMs = isRem ? 10L : 0L;
                    if ((Math.abs(accDx) >= 1.0f || Math.abs(accDy) >= 1.0f) && now - lastSendTs >= moveStepMs) {
                        int sx = Math.round(accDx);
                        int sy = Math.round(accDy);
                        accDx -= sx;
                        accDy -= sy;
                        lastSendTs = now;
                        notifyUserActivity();
                        sendCoalescedRelMove(sx, sy);
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    padView.removeCallbacks(dtHoldTask);
                    padView.removeCallbacks(longPressRightTask);
                    doubleTapArmed = false;
                    if (moved && !twoFinger) {
                        int rx = Math.round(accDx);
                        int ry = Math.round(accDy);
                        if (rx != 0 || ry != 0) {
                            accDx = accDy = 0f;
                            notifyUserActivity();
                            sendCoalescedRelMove(rx, ry);
                        }
                    }
                    if (dragActive) {
                        dragActive = false;
                        dragLockActive = false;
                        sendInputJson("{\"type\":\"click\",\"btn\":\"up\"}");
                    } else if (act == MotionEvent.ACTION_UP && !moved && !hadMultiTouch && !twoFinger && !longPressRightFired && (SystemClock.uptimeMillis() - downTs) < 260L) {
                        long now = SystemClock.uptimeMillis();
                        boolean isDbl = (now - lastTapTs) < 280L;
                        lastTapTs = now;
                        notifyUserActivity();
                        sendInputJson("{\"type\":\"click\",\"btn\":\"" + (isDbl ? "double" : "left") + "\"}");
                    } else if (twoFingerMoved && moved && Math.abs(lastVel) >= 24f) {
                        lastVel = Math.max(-110f, Math.min(110f, lastVel));
                        padView.postDelayed(inertiaTask, 22L);
                    }
                    activePointerId = MotionEvent.INVALID_POINTER_ID;
                    twoFinger = false;
                    return true;
                }
                return true;
            }
        });
    }

    private TextView makeKbKeyChip(String label, boolean active, View.OnClickListener l) {
        TextView kb = new TextView(this);
        kb.setText(label);
        kb.setTextColor(active ? Color.WHITE : Color.parseColor("#FAFAFA"));
        kb.setTextSize(10.5f);
        kb.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        kb.setGravity(Gravity.CENTER);
        kb.setSingleLine(true);
        kb.setPadding(dp(9), dp(6), dp(9), dp(6));
        int bg = active ? Color.parseColor("#E50914") : Color.parseColor("#222530");
        kb.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, bg, 99), Color.parseColor("#28FFFFFF")));
        kb.setOnClickListener(l);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
        klp.setMargins(dp(2), 0, dp(2), 0);
        kb.setLayoutParams(klp);
        return kb;
    }

    private void rebuildKbKeysRow() {
        if (kbKeysRow == null) return;
        kbKeysRow.removeAllViews();
        kbFnBtn = makeKbKeyChip("Fn", kbFnMode, new View.OnClickListener() {
            @Override public void onClick(View v) {
                kbFnMode = !kbFnMode;
                rebuildKbKeysRow();
            }
        });
        kbKeysRow.addView(kbFnBtn);

        if (kbFnMode) {
            for (int i = 1; i <= 12; i++) {
                final String fk = "f" + i;
                kbKeysRow.addView(makeKbKeyChip("F" + i, false, new View.OnClickListener() {
                    @Override public void onClick(View v) { sendKey(fk); }
                }));
            }
            kbKeysRow.addView(makeKbKeyChip("PrtSc", false, new View.OnClickListener() {
                @Override public void onClick(View v) { sendKey("prtsc"); }
            }));
            return;
        }

        modCtrlBtn = makeKbKeyChip("Ctrl", modCtrl, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleStickyMod("ctrl"); }
        });
        modAltBtn = makeKbKeyChip("Alt", modAlt, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleStickyMod("alt"); }
        });
        modShiftBtn = makeKbKeyChip("Shift", modShift, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleStickyMod("shift"); }
        });
        modWinBtn = makeKbKeyChip("Win", modWin, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleStickyMod("win"); }
        });
        kbKeysRow.addView(modCtrlBtn);
        kbKeysRow.addView(modAltBtn);
        kbKeysRow.addView(modShiftBtn);
        kbKeysRow.addView(modWinBtn);

        String[][] navKeys = new String[][]{
            {"Esc", "esc"}, {"Tab", "tab"},
            {"\u2190", "left"}, {"\u2191", "up"}, {"\u2193", "down"}, {"\u2192", "right"},
            {"Del", "delete"}, {"Home", "home"}, {"End", "end"}, {"PgUp", "pgup"}, {"PgDn", "pgdn"},
            {"Copy", "copy"}, {"Paste", "paste"}, {"Cut", "cut"}, {"Undo", "undo"}, {"Redo", "redo"},
            {"All", "select_all"}, {"Alt+Tab", "alt_tab"}, {"TaskMgr", "task_mgr"}
        };
        for (final String[] k : navKeys) {
            kbKeysRow.addView(makeKbKeyChip(k[0], false, new View.OnClickListener() {
                @Override public void onClick(View v) { sendKey(k[1]); }
            }));
        }
    }

    private void toggleStickyMod(final String mod) {
        boolean next;
        if ("ctrl".equals(mod)) { modCtrl = !modCtrl; next = modCtrl; }
        else if ("alt".equals(mod)) { modAlt = !modAlt; next = modAlt; }
        else if ("shift".equals(mod)) { modShift = !modShift; next = modShift; }
        else if ("win".equals(mod)) { modWin = !modWin; next = modWin; }
        else return;
        notifyUserActivity();
        sendInputJson("{\"type\":\"" + (next ? "key_down" : "key_up") + "\",\"key\":\"" + mod + "\"}");
        rebuildKbKeysRow();
    }

    private void releaseAllStickyMods() {
        boolean had = modCtrl || modAlt || modShift || modWin;
        modCtrl = modAlt = modShift = modWin = false;
        if (had) {
            sendInputJson("{\"type\":\"mod_reset\"}");
            mainHandler.post(new Runnable() {
                @Override public void run() { rebuildKbKeysRow(); }
            });
        }
    }

    private void consumeOneShotStickyMods() {
        if (!modCtrl && !modAlt && !modShift && !modWin) return;
        mainHandler.postDelayed(new Runnable() {
            @Override public void run() { releaseAllStickyMods(); }
        }, 35L);
    }

    private void showLiveKeyboard() {
        keyboardOpen = true;
        kbPeekScreen = false;
        if (isLandscape) {
            if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
            if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
            if (radialOrbBtn != null) radialOrbBtn.setVisibility(View.GONE);
            if (bottomStatusPill != null) bottomStatusPill.setVisibility(View.GONE);
        }
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        keyboardBar.setVisibility(View.VISIBLE);
        setKbKeysExpanded(false);
        resetLiveKeyBuffer();
        sendStreamConfigToWs();
        if (screenCanvas != null) screenCanvas.focusForKeyboard(lastTapNormX, lastTapNormY);
        liveKeyInput.setFocusableInTouchMode(true);
        liveKeyInput.requestFocus();
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(liveKeyInput, InputMethodManager.SHOW_FORCED);
                } catch (Exception ignored) {}
            }
        }, 40L);
    }

    private void hideLiveKeyboard() {
        keyboardOpen = false;
        lastManualKbHideMs = SystemClock.uptimeMillis();
        setKbKeysExpanded(false);
        releaseAllStickyMods();
        keyboardBar.setVisibility(View.GONE);
        resetLiveKeyBuffer();
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(liveKeyInput.getWindowToken(), 0);
        } catch (Exception ignored) {}
        liveKeyInput.clearFocus();
        if (screenCanvas != null) screenCanvas.restoreAfterKeyboard();
        if (radialOrbBtn != null && activeTab == TAB_SCREEN) {
            radialOrbBtn.setVisibility(View.VISIBLE);
            if (isLandscape) scheduleFabDim(2600L);
            else radialOrbBtn.setAlpha(1.0f);
        }
        if (bottomStatusPill != null) {
            bottomStatusPill.setVisibility((activeTab == TAB_SCREEN && !isLandscape) ? View.VISIBLE : View.GONE);
        }
        updateScreenStageLayout();
        sendStreamConfigToWs();
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
    }

    private void toggleLiveKeyboard() {
        if (keyboardOpen) hideLiveKeyboard();
        else showLiveKeyboard();
    }

    private void handleAutoCaretDetected() {
        if (!alive || activeTab != TAB_SCREEN || quickSheetOpen) return;
        if (screenCanvas != null && screenCanvas.isDragOrLoupeActive()) return;
        if (SystemClock.uptimeMillis() - lastManualKbHideMs < 650L) return;
        if (!keyboardOpen) {
            showLiveKeyboard();
        } else if (screenCanvas != null) {
            screenCanvas.focusForKeyboard(lastTapNormX, lastTapNormY);
        }
    }

    private void sendLiveEdit(int bs, String text) {
        lastUserActionMs = SystemClock.uptimeMillis();
        appendLivePreview(bs, text);
        boolean schedule = false;
        synchronized (editQueueLock) {
            int remBs = bs;
            while (remBs > 0 && pendingEditText.length() > 0) {
                pendingEditText.deleteCharAt(pendingEditText.length() - 1);
                remBs--;
            }
            pendingEditBs += remBs;
            if (text != null && !text.isEmpty()) pendingEditText.append(text);
            if (!editFlushScheduled) {
                editFlushScheduled = true;
                schedule = true;
            }
        }
        if (schedule) {
            editExec.execute(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        int sendBs;
                        String sendTxt;
                        synchronized (editQueueLock) {
                            sendBs = pendingEditBs;
                            sendTxt = pendingEditText.toString();
                            pendingEditBs = 0;
                            pendingEditText.setLength(0);
                            if (sendBs == 0 && sendTxt.isEmpty()) {
                                editFlushScheduled = false;
                                break;
                            }
                        }
                        try {
                            JSONObject j = new JSONObject();
                            j.put("type", "edit");
                            j.put("bs", sendBs);
                            j.put("text", sendTxt);
                            String payload = j.toString();
                            if (!writeFastInputWsJson(payload)) {
                                postPcApiJson("/api/pc-remote/input", payload);
                            }
                            consumeOneShotStickyMods();
                            wakeScreenLoopNow();
                            mainHandler.postDelayed(new Runnable() {
                                @Override public void run() { wakeScreenLoopNow(); }
                            }, 55L);
                        } catch (Exception ignored) {}
                    }
                }
            });
        }
    }

    private FrameLayout buildQuickActionsOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#55000000"));
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeQuickActionsSheet(true); }
        });

        quickActionsCard = new LinearLayout(this);
        quickActionsCard.setOrientation(LinearLayout.VERTICAL);
        quickActionsCard.setPadding(dp(10), dp(10), dp(10), dp(10));
        quickActionsCard.setClickable(true);
        quickActionsCard.setBackground(TalqaTheme.strokeCard(this, Color.parseColor("#F214161D"), Color.parseColor("#24FFFFFF"), 22));

        String[][] row1 = {
            { t("Audio", "\u0635\u0648\u062a"), "vol_mute", "qa_audio" },
            { t("Loupe", "\u0639\u062f\u0633\u0629"), "zoom_in", "qa_loupe" },
            { t("Paste", "\u0644\u0635\u0642"), "paste", "paste" },
            { t("Copy", "\u0646\u0633\u062e"), "copy", "copy" },
            { t("Undo", "\u062a\u0631\u0627\u062c\u0639"), "back", "undo" }
        };
        String[][] row2 = {
            { "Enter", "check", "enter" },
            { "Esc", "close", "esc" },
            { t("Close", "\u062a\u0628\u0648\u064a\u0628"), "close", "close_tab" },
            { t("Back", "\u0631\u062c\u0648\u0639"), "chevron_left", "browser_back" },
            { "Alt+Tab", "apps", "alt_tab" }
        };

        String[][][] rows = { row1, row2 };
        for (int rIdx = 0; rIdx < rows.length; rIdx++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            String[][] rItems = rows[rIdx];
            for (int cIdx = 0; cIdx < rItems.length; cIdx++) {
                final String label = rItems[cIdx][0];
                final String iconName = rItems[cIdx][1];
                final String actKey = rItems[cIdx][2];

                LinearLayout tile = new LinearLayout(this);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER);
                tile.setPadding(dp(4), dp(8), dp(4), dp(8));
                tile.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.parseColor("#1E2028"), 14), Color.parseColor("#2AFFFFFF")));

                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageDrawable(TalqaTheme.icon(this, iconName, 16, Color.parseColor("#F2F2F7")));
                tile.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));

                TextView tv = new TextView(this);
                tv.setText(label);
                tv.setTextColor(Color.parseColor("#AEAEB2"));
                tv.setTextSize(9.5f);
                tv.setTypeface(TalqaTheme.fontBold(this));
                tv.setSingleLine(true);
                tv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = dp(4);
                tile.addView(tv, tlp);

                if ("qa_audio".equals(actKey)) {
                    qaAudioIco = iv;
                    qaAudioTxt = tv;
                } else if ("qa_loupe".equals(actKey)) {
                    qaLoupeIco = iv;
                    qaLoupeTxt = tv;
                }

                tile.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        triggerTaptic(HAPTIC_TICK, v);
                        closeQuickActionsSheet(true);
                        if ("qa_audio".equals(actKey)) {
                            togglePcAudio();
                        } else if ("qa_loupe".equals(actKey)) {
                            toggleLoupeAimMode();
                        } else {
                            sendKey(actKey);
                        }
                    }
                });

                LinearLayout.LayoutParams tileLp = new LinearLayout.LayoutParams(dp(56), dp(54));
                if (cIdx < rItems.length - 1) tileLp.setMarginEnd(dp(6));
                row.addView(tile, tileLp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (rIdx == 0) rowLp.bottomMargin = dp(6);
            quickActionsCard.addView(row, rowLp);
        }

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.RIGHT);
        cardLp.bottomMargin = dp(72);
        cardLp.rightMargin = dp(12);
        scrim.addView(quickActionsCard, cardLp);
        return scrim;
    }

    private void toggleQuickActionsSheet() {
        if (quickSheetOpen) {
            closeQuickActionsSheet(true);
            return;
        }
        if (quickActionsOverlay == null || quickActionsCard == null) return;
        if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
        if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
        updatePcAudioButtons();
        FrameLayout.LayoutParams clp = (FrameLayout.LayoutParams) quickActionsCard.getLayoutParams();
        if (isLandscape) {
            clp.gravity = Gravity.TOP | Gravity.RIGHT;
            clp.topMargin = dp(86);
            clp.rightMargin = dp(10) + Math.max(0, lastInsetRight);
            clp.bottomMargin = 0;
        } else {
            clp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
            clp.bottomMargin = dp(72);
            clp.rightMargin = dp(12);
            clp.topMargin = 0;
        }
        quickActionsCard.setLayoutParams(clp);
        quickSheetOpen = true;
        quickActionsOverlay.setVisibility(View.VISIBLE);
        quickActionsOverlay.setAlpha(0f);
        quickActionsOverlay.animate().alpha(1f).setDuration(150L).start();
        quickActionsCard.setScaleX(0.88f);
        quickActionsCard.setScaleY(0.88f);
        quickActionsCard.setAlpha(0f);
        quickActionsCard.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180L)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.12f)).start();
    }

    private void closeQuickActionsSheet(boolean animate) {
        if (!quickSheetOpen && (quickActionsOverlay == null || quickActionsOverlay.getVisibility() != View.VISIBLE)) return;
        quickSheetOpen = false;
        if (quickActionsOverlay == null) return;
        if (!animate) {
            quickActionsOverlay.animate().cancel();
            quickActionsOverlay.setVisibility(View.GONE);
            return;
        }
        quickActionsOverlay.animate().alpha(0f).setDuration(130L).withEndAction(new Runnable() {
            @Override public void run() {
                if (!quickSheetOpen && quickActionsOverlay != null) {
                    quickActionsOverlay.setVisibility(View.GONE);
                }
            }
        }).start();
    }

    private void toggleLoupeAimMode() {
        loupeAimMode = !loupeAimMode;
        updatePcAudioButtons();
        if (loupeAimMode) {
            Toast.makeText(this,
                    t("Touch & slide anywhere on screen to aim with Loupe", "\u0627\u0644\u0645\u0633 \u0648\u0627\u0633\u062d\u0628 \u0639\u0644\u0649 \u0627\u0644\u0634\u0627\u0634\u0629 \u0644\u0644\u062a\u0635\u0648\u064a\u0628 \u0628\u0627\u0644\u0639\u062f\u0633\u0629"),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void updatePcAudioButtons() {
        final boolean on = pcAudioOn;
        final boolean lOn = loupeAimMode;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (qaAudioIco != null) qaAudioIco.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this, on ? "vol_up" : "vol_mute", 16, on ? Color.parseColor("#34C759") : Color.parseColor("#F2F2F7")));
                if (qaAudioTxt != null) qaAudioTxt.setTextColor(on ? Color.parseColor("#34C759") : Color.parseColor("#AEAEB2"));
                if (qaLoupeIco != null) qaLoupeIco.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this, "zoom_in", 16, lOn ? Color.parseColor("#0A84FF") : Color.parseColor("#F2F2F7")));
                if (qaLoupeTxt != null) qaLoupeTxt.setTextColor(lOn ? Color.parseColor("#0A84FF") : Color.parseColor("#AEAEB2"));
                if (quickOrbDot != null) {
                    quickOrbDot.setVisibility((on || lOn) ? View.VISIBLE : View.GONE);
                    quickOrbDot.setBackground(makeCard(lOn ? "#0A84FF" : "#34C759", 99));
                }
            }
        });
    }

    private void togglePcAudio() {
        if (pcAudioOn) {
            stopPcAudio();
        } else {
            pcAudioOn = true;
            updatePcAudioButtons();
            startPcAudioLoop();
        }
    }

    private void stopPcAudio() {
        pcAudioOn = false;
        WsTunnelSocket ws = pcAudioWs;
        pcAudioWs = null;
        if (ws != null) {
            try { ws.close(); } catch (Exception ignored) {}
        }
        android.media.AudioTrack at = pcAudioTrack;
        pcAudioTrack = null;
        if (at != null) {
            try { at.pause(); } catch (Exception ignored) {}
            try { at.flush(); } catch (Exception ignored) {}
            try { at.release(); } catch (Exception ignored) {}
        }
        updatePcAudioButtons();
    }

    private void startPcAudioLoop() {
        new Thread(new Runnable() {
            @Override public void run() {
                while (alive && pcAudioOn) {
                    String base = !activeBaseUrl.isEmpty() ? activeBaseUrl : resolveBestPcUrl();
                    if (base.isEmpty() || authToken == null || authToken.isEmpty()) {
                        SystemClock.sleep(500);
                        continue;
                    }
                    WsTunnelSocket sock = null;
                    android.media.AudioTrack track = null;
                    try {
                        URL u = new URL(base);
                        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
                        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
                        String edge = tls ? activeEdgeIp : "";
                        String path = "/ws-pc-audio?mode=" + (tls ? "cloud" : "lan");
                        sock = WsTunnelSocket.connect(u.getHost(), edge, port, tls, path, authToken, Build.MODEL, 5000);
                        sock.setTcpNoDelay(true);
                        sock.setSoTimeout(8000);
                        pcAudioWs = sock;
                        InputStream is = sock.getInputStream();
                        byte[] hdr = new byte[4];
                        int got = 0;
                        while (got < 4 && alive && pcAudioOn) {
                            int r = is.read(hdr, got, 4 - got);
                            if (r <= 0) throw new java.io.EOFException();
                            got += r;
                        }
                        if (hdr[0] != 0x41 || hdr[1] != 0x55) throw new java.io.IOException("Bad audio hdr");
                        int rate = (hdr[2] & 0xFF) * 1000;
                        int ch = (hdr[3] & 0xFF);
                        int chMask = (ch <= 1) ? android.media.AudioFormat.CHANNEL_OUT_MONO : android.media.AudioFormat.CHANNEL_OUT_STEREO;
                        int minBuf = android.media.AudioTrack.getMinBufferSize(rate, chMask, android.media.AudioFormat.ENCODING_PCM_16BIT);
                        int bufSize = Math.max(minBuf * 2, 8192);
                        android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build();
                        android.media.AudioFormat fmt = new android.media.AudioFormat.Builder()
                                .setSampleRate(rate)
                                .setChannelMask(chMask)
                                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                .build();
                        track = new android.media.AudioTrack.Builder()
                                .setAudioAttributes(attrs)
                                .setAudioFormat(fmt)
                                .setBufferSizeInBytes(bufSize)
                                .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                                .build();
                        pcAudioTrack = track;
                        track.play();

                        byte[] pcm = new byte[4096];
                        while (alive && pcAudioOn) {
                            int n = is.read(pcm);
                            if (n <= 0) break;
                            track.write(pcm, 0, n);
                        }
                    } catch (Exception ignored) {
                        if (alive && pcAudioOn) SystemClock.sleep(800);
                    } finally {
                        if (pcAudioWs == sock) pcAudioWs = null;
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                        if (pcAudioTrack == track) pcAudioTrack = null;
                        if (track != null) {
                            try { track.pause(); } catch (Exception ignored) {}
                            try { track.flush(); } catch (Exception ignored) {}
                            try { track.release(); } catch (Exception ignored) {}
                        }
                    }
                }
            }
        }, "TalqaPcAudio").start();
    }

    private String getQualityLabel() {
        if (qualityMode == QUAL_ECO) return t("Eco", "\u062a\u0648\u0641\u064a\u0631");
        if (qualityMode == QUAL_HD) return "HD";
        return t("Fast", "\u0633\u0631\u064a\u0639");
    }

    private String cleanWinAppName(TalqaHubData.PcWindow w) {
        String p = w.proc != null ? w.proc.trim() : "";
        if (p.toLowerCase(Locale.US).endsWith(".exe")) p = p.substring(0, p.length() - 4);
        if (!p.isEmpty()) {
            return p.substring(0, 1).toUpperCase(Locale.US) + p.substring(1);
        }
        return w.title != null ? w.title.trim() : "App";
    }

    private void refreshDrawerWindowsAsync() {
        infoExec.execute(new Runnable() {
            @Override public void run() {
                final java.util.List<TalqaHubData.PcWindow> wins = TalqaHubData.fetchPcWindows(RemotePcActivity.this);
                if (!alive) return;
                if (wins != null) {
                    cachedOpenWindows = new java.util.ArrayList<TalqaHubData.PcWindow>(wins);
                }
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.invalidate();
                        if (drawerWindowsRow == null || drawerWindowsScroll == null) return;
                        drawerWindowsRow.removeAllViews();
                        if (wins == null || wins.isEmpty()) {
                            drawerWindowsScroll.setVisibility(View.GONE);
                            return;
                        }
                        drawerWindowsScroll.setVisibility(View.VISIBLE);
                        int shown = Math.min(wins.size(), 10);
                        for (int i = 0; i < shown; i++) {
                            final TalqaHubData.PcWindow w = wins.get(i);
                            LinearLayout tile = new LinearLayout(RemotePcActivity.this);
                            tile.setOrientation(LinearLayout.VERTICAL);
                            tile.setGravity(Gravity.CENTER_HORIZONTAL);
                            tile.setPadding(dp(4), dp(4), dp(4), dp(4));
                            tile.setBackground(TalqaTheme.ripple(TalqaTheme.card(RemotePcActivity.this, Color.TRANSPARENT, 12), pal.ripple));

                            android.widget.FrameLayout icoBox = new android.widget.FrameLayout(RemotePcActivity.this);
                            icoBox.setBackground(w.active ? TalqaTheme.calmActivePill(RemotePcActivity.this, pal, 12) : TalqaTheme.card(RemotePcActivity.this, pal.surface2, 12));
                            final android.widget.ImageView iv = new android.widget.ImageView(RemotePcActivity.this);
                            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                            final String cacheKey = (w.proc != null ? w.proc : "") + "#" + w.pid;
                            Bitmap cached = winIconCache.get(cacheKey);
                            if (cached != null && !cached.isRecycled()) {
                                iv.setImageBitmap(cached);
                            } else {
                                iv.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this, "display", 18, w.active ? pal.accentText : pal.muted));
                                infoExec.execute(new Runnable() {
                                    @Override public void run() {
                                        final Bitmap bmp = TalqaHubData.fetchPcWindowIcon(RemotePcActivity.this, w.pid, w.proc);
                                        if (bmp != null && alive) {
                                            winIconCache.put(cacheKey, bmp);
                                            mainHandler.post(new Runnable() {
                                                @Override public void run() {
                                                    if (!bmp.isRecycled()) iv.setImageBitmap(bmp);
                                                }
                                            });
                                        }
                                    }
                                });
                            }
                            icoBox.addView(iv, new android.widget.FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
                            tile.addView(icoBox, new LinearLayout.LayoutParams(dp(40), dp(40)));

                            TextView lbl = new TextView(RemotePcActivity.this);
                            lbl.setText(cleanWinAppName(w));
                            lbl.setTextColor(w.active ? pal.textStrong : pal.textSoft);
                            lbl.setTextSize(9.5f);
                            lbl.setSingleLine(true);
                            lbl.setEllipsize(android.text.TextUtils.TruncateAt.END);
                            lbl.setGravity(Gravity.CENTER);
                            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT);
                            llp.topMargin = dp(4);
                            tile.addView(lbl, llp);

                            tile.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) {
                                    try { v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); } catch (Exception ignored) {}
                                    setTopMenuOpen(false);
                                    infoExec.execute(new Runnable() {
                                        @Override public void run() {
                                            TalqaHubData.pcWindowAction(RemotePcActivity.this, w.hwnd, "focus");
                                            notifyUserActivity();
                                            lastFrameHash = "";
                                            wakeScreenLoopNow();
                                        }
                                    });
                                }
                            });

                            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT);
                            if (i < shown - 1) tlp.setMarginEnd(dp(4));
                            drawerWindowsRow.addView(tile, tlp);
                        }
                    }
                });
            }
        });
    }

    private void updateQualityButtonStyle() {
        TextView[] pills = new TextView[]{ drawerQualEco, drawerQualFast, drawerQualHd };
        for (int i = 0; i < pills.length; i++) {
            TextView tv = pills[i];
            if (tv == null) continue;
            boolean act = (qualityMode == i);
            tv.setTextColor(act ? pal.accentText : pal.textStrong);
            tv.setBackground(TalqaTheme.ripple(
                    act ? TalqaTheme.calmActivePill(this, pal, 12) : TalqaTheme.card(this, pal.surface2, 12),
                    pal.ripple));
        }
    }

    private void updatePrivacyUi() {
        if (drawerPrivacyBtn != null) {
            drawerPrivacyBtn.setTextColor(privacyOn ? Color.WHITE : pal.textStrong);
            drawerPrivacyBtn.setBackground(TalqaTheme.ripple(
                    TalqaTheme.card(this, privacyOn ? pal.accentBg : pal.surface2, 12),
                    pal.ripple));
        }
        if (privacyCtrlBtn != null) {
            privacyCtrlBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    TalqaTheme.icon(this, privacyOn ? "eye_off" : "eye", 17, privacyOn ? Color.WHITE : pal.textStrong), null, null, null);
            privacyCtrlBtn.setCompoundDrawablePadding(dp(10));
            privacyCtrlBtn.setText(privacyOn
                    ? t("PC Monitor Hidden (Tap to Show)", "\u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0645\u062e\u0641\u064a\u0629 (\u0627\u0636\u063a\u0637 \u0644\u0644\u0625\u0638\u0647\u0627\u0631)")
                    : t("Hide PC Screen (Blackout Mode)", "\u0625\u062e\u0641\u0627\u0621 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 (\u0648\u0636\u0639 \u0627\u0644\u062e\u0635\u0648\u0635\u064a\u0629)"));
            privacyCtrlBtn.setTextColor(privacyOn ? Color.WHITE : pal.textStrong);
            privacyCtrlBtn.setBackground(TalqaTheme.ripple(
                    TalqaTheme.card(this, privacyOn ? pal.accentBg : pal.surface2, 15),
                    pal.ripple));
        }
    }

    private void togglePrivacyBlackout() {
        final boolean target = !privacyOn;
        infoExec.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject resp = postPcApiJson("/api/pc-remote/privacy", "{\"enabled\":" + target + "}");
                final boolean ok = resp != null && resp.optBoolean("ok", false);
                if (ok) privacyOn = resp.optBoolean("enabled", target);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        updatePrivacyUi();
                        if (ok) {
                            Toast.makeText(RemotePcActivity.this,
                                    privacyOn
                                            ? t("PC monitor blacked out — only you can see it!", "\u062a\u0645 \u0625\u062e\u0641\u0627\u0621 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2014 \u0623\u0646\u062a \u0628\u0633 \u0627\u0644\u0644\u064a \u0634\u0627\u064a\u0641\u0647\u0627!")
                                            : t("PC monitor restored", "\u062a\u0645 \u0625\u0638\u0647\u0627\u0631 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0645\u0631\u0629 \u0623\u062e\u0631\u0649"),
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    private TextView makeSegBtn(String label, String iconName, final int tabIdx) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTag(iconName);
        tv.setTextSize(12f);
        tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setCompoundDrawablePadding(dp(5));
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));
        tv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectTab(tabIdx);
                setTopMenuOpen(false);
            }
        });
        return tv;
    }

    private TextView makeDockPill(String label, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(pal.textStrong);
        tv.setTextSize(11f);
        tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.surface2, 99), pal.ripple));
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        lp.setMargins(dp(3), 0, dp(3), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout buildTrackpadTab() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(14), dp(48), dp(14), dp(14));

        // Sleek iOS Quick Shortcut Pills above Magic Trackpad
        LinearLayout topKeys = new LinearLayout(this);
        topKeys.setOrientation(LinearLayout.HORIZONTAL);
        String[][] acts = new String[][]{
            {t("Type", "\u0643\u064a\u0628\u0648\u0631\u062f"), "__kb__"},
            {"Win", "win"},
            {"Esc", "esc"},
            {"Alt+Tab", "alt_tab"},
            {t("Desktop", "\u0627\u0644\u0645\u0643\u062a\u0628"), "desktop"}
        };
        for (final String[] a : acts) {
            TextView b = new TextView(this);
            b.setText(a[0]);
            b.setTextColor(pal.textStrong);
            b.setTextSize(11.5f);
            b.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(6), dp(9), dp(6), dp(9));
            b.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 12), pal.ripple));
            if ("__kb__".equals(a[1])) {
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "keyboard", 14, pal.accentText), null, null, null);
                b.setCompoundDrawablePadding(dp(4));
            }
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if ("__kb__".equals(a[1])) toggleLiveKeyboard();
                    else sendKey(a[1]);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), 0, dp(3), dp(10));
            topKeys.addView(b, lp);
        }
        wrap.addView(topKeys);

        // Apple Magic Trackpad Obsidian Glass Surface
        FrameLayout padArea = new FrameLayout(this);
        padArea.setBackground(TalqaTheme.surfacePill(this, pal, 28));

        LinearLayout padHintCol = new LinearLayout(this);
        padHintCol.setOrientation(LinearLayout.VERTICAL);
        padHintCol.setGravity(Gravity.CENTER);
        android.widget.ImageView padIco = new android.widget.ImageView(this);
        padIco.setImageDrawable(TalqaTheme.icon(this, "trackpad", 30, pal.muted));
        padHintCol.addView(padIco, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView padHint = new TextView(this);
        padHint.setText(t("1 Finger: Move & Tap  ·  2 Fingers: Scroll", "\u0625\u0635\u0628\u0639: \u062a\u062d\u0631\u064a\u0643 \u0648\u0643\u0644\u064a\u0643  \u00b7  \u0625\u0635\u0628\u0639\u0627\u0646: \u062a\u0645\u0631\u064a\u0631"));
        padHint.setTextColor(pal.muted);
        padHint.setTextSize(12f);
        padHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phLp.topMargin = dp(8);
        padHintCol.addView(padHint, phLp);
        padArea.addView(padHintCol, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        padArea.setOnTouchListener(new View.OnTouchListener() {
            float lastX, lastY, downX, downY;
            long downTs, prevMoveTs;
            boolean moved;
            boolean twoFinger;
            long lastSendTs;
            float accDx, accDy, accScroll;
            int activePointerId = MotionEvent.INVALID_POINTER_ID;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                int act = e.getActionMasked();
                int ptrs = e.getPointerCount();
                if (act == MotionEvent.ACTION_DOWN) {
                    activePointerId = e.getPointerId(0);
                    downX = lastX = e.getX(0);
                    downY = lastY = e.getY(0);
                    downTs = SystemClock.uptimeMillis();
                    prevMoveTs = downTs;
                    moved = false;
                    twoFinger = false;
                    accDx = accDy = accScroll = 0f;
                    return true;
                }
                if (act == MotionEvent.ACTION_POINTER_DOWN && ptrs >= 2) {
                    twoFinger = true;
                    lastY = (e.getY(0) + e.getY(1)) * 0.5f;
                    return true;
                }
                if (act == MotionEvent.ACTION_POINTER_UP) {
                    int upIdx = e.getActionIndex();
                    int upId = e.getPointerId(upIdx);
                    if (ptrs - 1 <= 1) {
                        int remIdx = (upIdx == 0) ? 1 : 0;
                        if (remIdx < ptrs) {
                            activePointerId = e.getPointerId(remIdx);
                            lastX = e.getX(remIdx);
                            lastY = e.getY(remIdx);
                        }
                        twoFinger = false;
                        accDx = accDy = accScroll = 0f;
                        prevMoveTs = SystemClock.uptimeMillis();
                    } else if (upId == activePointerId) {
                        for (int i = 0; i < ptrs; i++) {
                            if (i != upIdx) {
                                activePointerId = e.getPointerId(i);
                                lastX = e.getX(i);
                                lastY = e.getY(i);
                                prevMoveTs = SystemClock.uptimeMillis();
                                break;
                            }
                        }
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_MOVE) {
                    if (twoFinger && ptrs >= 2) {
                        float cy = (e.getY(0) + e.getY(1)) * 0.5f;
                        float dy = cy - lastY;
                        lastY = cy;
                        accScroll += dy;
                        moved = true;
                        long now = SystemClock.uptimeMillis();
                        float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
                        float dpMove = accScroll / dens;
                        int delta = Math.round(dpMove * 4.5f);
                        if (Math.abs(delta) >= 24 && now - lastSendTs >= 24L) {
                            if (delta > 180) delta = 180;
                            if (delta < -180) delta = -180;
                            accScroll -= (delta / 4.5f) * dens;
                            lastSendTs = now;
                            notifyUserActivity();
                            sendCoalescedScroll(delta);
                        }
                        return true;
                    }
                    if (!twoFinger) {
                        int idx = e.findPointerIndex(activePointerId);
                        if (idx < 0) {
                            idx = 0;
                            activePointerId = e.getPointerId(0);
                            lastX = e.getX(0);
                            lastY = e.getY(0);
                            return true;
                        }
                        float cx = e.getX(idx);
                        float cy = e.getY(idx);
                        float dx = cx - lastX;
                        float dy = cy - lastY;
                        lastX = cx;
                        lastY = cy;
                        if (Math.hypot(cx - downX, cy - downY) > dp(4)) moved = true;
                        long now = SystemClock.uptimeMillis();
                        float dtMs = prevMoveTs > 0L ? (float) (now - prevMoveTs) : 10f;
                        prevMoveTs = now;
                        float gain = computeTrackpadGain((float) Math.hypot(dx, dy), dtMs, padArea.getWidth());
                        accDx += dx * gain;
                        accDy += dy * gain;
                        boolean isRem = pcWsUrl != null && pcWsUrl.startsWith("https://");
                        long moveStepMs = isRem ? 10L : 0L;
                        if ((Math.abs(accDx) >= 1.0f || Math.abs(accDy) >= 1.0f) && now - lastSendTs >= moveStepMs) {
                            int sendX = Math.round(accDx);
                            int sendY = Math.round(accDy);
                            accDx -= sendX;
                            accDy -= sendY;
                            lastSendTs = now;
                            notifyUserActivity();
                            sendCoalescedRelMove(sendX, sendY);
                        }
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    if (moved && !twoFinger) {
                        int remX = Math.round(accDx);
                        int remY = Math.round(accDy);
                        if (remX != 0 || remY != 0) {
                            accDx = accDy = 0f;
                            notifyUserActivity();
                            sendCoalescedRelMove(remX, remY);
                        }
                    }
                    long dur = SystemClock.uptimeMillis() - downTs;
                    boolean wasTwo = twoFinger;
                    activePointerId = MotionEvent.INVALID_POINTER_ID;
                    twoFinger = false;
                    if (act == MotionEvent.ACTION_UP && !moved && dur < 280L) {
                        sendInputJson("{\"type\":\"click\",\"btn\":\"" + (wasTwo ? "right" : "left") + "\"}");
                    }
                    return true;
                }
                return true;
            }
        });

        LinearLayout.LayoutParams paLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        paLp.bottomMargin = dp(10);
        wrap.addView(padArea, paLp);

        // Unified Apple Split Tactile Glass Click Bar
        LinearLayout clickRow = new LinearLayout(this);
        clickRow.setOrientation(LinearLayout.HORIZONTAL);
        clickRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        clickRow.setGravity(Gravity.CENTER_VERTICAL);
        clickRow.setBackground(makeGlassBar("#161923", "#101219", "#24FFFFFF", 20));

        TextView leftClick = new TextView(this);
        leftClick.setText(t("Left Click", "\u0643\u0644\u064a\u0643 \u0634\u0645\u0627\u0644"));
        leftClick.setTextColor(Color.parseColor("#F4F4F5"));
        leftClick.setTextSize(13.5f);
        leftClick.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        leftClick.setGravity(Gravity.CENTER);
        leftClick.setPadding(dp(12), dp(16), dp(12), dp(16));
        leftClick.setBackground(withRipple(makeCard("#00000000", 18), "#28FFFFFF"));
        leftClick.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.setPressed(true);
                    notifyUserActivity();
                    sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
                    return true;
                }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.setPressed(false);
                    notifyUserActivity();
                    sendInputJson("{\"type\":\"click\",\"btn\":\"up\"}");
                    return true;
                }
                return false;
            }
        });
        clickRow.addView(leftClick, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View clickDiv = new View(this);
        clickDiv.setBackgroundColor(Color.parseColor("#22FFFFFF"));
        clickRow.addView(clickDiv, new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(26)));

        TextView rightClick = new TextView(this);
        rightClick.setText(t("Right Click", "\u0643\u0644\u064a\u0643 \u064a\u0645\u064a\u0646"));
        rightClick.setTextColor(Color.parseColor("#F4F4F5"));
        rightClick.setTextSize(13.5f);
        rightClick.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        rightClick.setGravity(Gravity.CENTER);
        rightClick.setPadding(dp(12), dp(16), dp(12), dp(16));
        rightClick.setBackground(withRipple(makeCard("#00000000", 18), "#28FFFFFF"));
        rightClick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendInputJson("{\"type\":\"click\",\"btn\":\"right\"}"); }
        });
        clickRow.addView(rightClick, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        wrap.addView(clickRow);
        return wrap;
    }

    private LinearLayout makeCcTile(String iconName, String label, String bgHex, String strokeHex, String fgHex, View.OnClickListener l) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(8), dp(13), dp(8), dp(12));
        tile.setBackground(withRipple(makeCard(bgHex, 16), "#33FFFFFF"));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageDrawable(sfIcon(iconName, 20, fgHex));
        tile.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        if (label != null && !label.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(label);
            tv.setTextColor(Color.parseColor(fgHex));
            tv.setTextSize(11f);
            tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            tile.addView(tv, tlp);
        }
        tile.setOnClickListener(l);
        return tile;
    }

    private LinearLayout makeCcTileTheme(String iconName, String label, int bg, int fg, View.OnClickListener l) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(8), dp(13), dp(8), dp(12));
        tile.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, bg, 16), pal.ripple));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, iconName, 20, fg));
        tile.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        if (label != null && !label.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(label);
            tv.setTextColor(fg);
            tv.setTextSize(11f);
            tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            tile.addView(tv, tlp);
        }
        tile.setOnClickListener(l);
        return tile;
    }

    private ScrollView buildControlsTab() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(48), dp(14), dp(26));

        // 1) iOS Control Center — Volume & Media Module
        LinearLayout mediaCard = makeSectionCard(t("VOLUME & MEDIA", "\u0627\u0644\u0635\u0648\u062a \u0648\u0627\u0644\u0645\u064a\u062f\u064a\u0627"));
        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.addView(makeCcTileTheme("vol_down", t("Vol \u2212", "\u062e\u0641\u0636"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { sendKey("vol_down"); }
        }), weightLp(1f, 0, 8));
        volRow.addView(makeCcTileTheme("vol_mute", t("Mute", "\u0643\u062a\u0645"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { sendKey("vol_mute"); }
        }), weightLp(1f, 0, 8));
        volRow.addView(makeCcTileTheme("vol_up", t("Vol +", "\u0631\u0641\u0639"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { sendKey("vol_up"); }
        }), weightLp(1f, 0, 0));
        mediaCard.addView(volRow);

        LinearLayout playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(9);
        playRow.addView(makeCcTileTheme("prev", null, pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { sendKey("media_prev"); }
        }), weightLp(1f, 0, 8));
        TextView playBtn = makeCtrlBtnTheme(t("Play / Pause", "\u062a\u0634\u063a\u064a\u0644 / \u0625\u064a\u0642\u0627\u0641"), pal.accentBg, Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { sendKey("media_play"); }
        });
        playBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "play_pause", 17, Color.WHITE), null, null, null);
        playBtn.setCompoundDrawablePadding(dp(8));
        playRow.addView(playBtn, weightLp(2.1f, 0, 8));
        playRow.addView(makeCcTileTheme("next", null, pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { sendKey("media_next"); }
        }), weightLp(1f, 0, 0));
        mediaCard.addView(playRow, prLp);
        box.addView(mediaCard, sectionLp());

        // 2) iOS Control Center — Privacy, Wake & Power Module
        LinearLayout pwrCard = makeSectionCard(t("PRIVACY, WAKE & POWER", "\u0627\u0644\u062e\u0635\u0648\u0635\u064a\u0629 \u0648\u0627\u0644\u0637\u0627\u0642\u0629"));

        privacyCtrlBtn = makeCtrlBtnTheme("", pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { togglePrivacyBlackout(); }
        });
        updatePrivacyUi();
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pvLp.bottomMargin = dp(8);
        pwrCard.addView(privacyCtrlBtn, pvLp);

        TextView wakeBtn = makeCtrlBtnTheme(t("Wake PC (Wake-on-LAN)", "\u0625\u064a\u0642\u0627\u0638 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 (Wake-on-LAN)"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { wakePcNow(); }
        });
        wakeBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "bolt", 16, pal.accentText), null, null, null);
        wakeBtn.setCompoundDrawablePadding(dp(8));
        pwrCard.addView(wakeBtn);

        macInfoTxt = new TextView(this);
        macInfoTxt.setText(pcMac.isEmpty()
                ? t("MAC auto-saved when PC connects", "\u0633\u064a\u062a\u0645 \u062d\u0641\u0638 MAC \u062a\u0644\u0642\u0627\u0626\u064a\u0627\u064b \u0639\u0646\u062f \u0627\u0644\u0627\u062a\u0635\u0627\u0644")
                : ("MAC  " + pcMac));
        macInfoTxt.setTextColor(pal.muted);
        macInfoTxt.setTextSize(10.5f);
        macInfoTxt.setTypeface(Typeface.MONOSPACE);
        macInfoTxt.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlLp.topMargin = dp(5);
        mlLp.bottomMargin = dp(10);
        pwrCard.addView(macInfoTxt, mlLp);

        TextView dispOffBtn = makeCtrlBtnTheme(t("Display Off & Lock (24/7)", "\u0625\u0637\u0641\u0627\u0621 \u0627\u0644\u0634\u0627\u0634\u0629 + \u0642\u0641\u0644 (24/7)"), pal.accentBg, Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendPower("display_off");
                Toast.makeText(RemotePcActivity.this, t("Monitor off & locked — PC stays reachable!", "\u062a\u0645 \u0642\u0641\u0644 \u0648\u0625\u0637\u0641\u0627\u0621 \u0627\u0644\u0634\u0627\u0634\u0629 \u2014 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u064a\u0641\u0636\u0644 \u0645\u062a\u0627\u062d \u0644\u0644\u062a\u062d\u0643\u0645"), Toast.LENGTH_LONG).show();
            }
        });
        dispOffBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "moon", 16, Color.WHITE), null, null, null);
        dispOffBtn.setCompoundDrawablePadding(dp(8));
        pwrCard.addView(dispOffBtn);

        LinearLayout pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prwLp.topMargin = dp(9);
        pRow.addView(makeCcTileTheme("lock", t("Lock", "\u0642\u0641\u0644"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { sendPower("lock"); }
        }), weightLp(1f, 0, 7));
        pRow.addView(makeCcTileTheme("moon", t("Sleep", "\u0633\u0643\u0648\u0646"), pal.surface2, pal.warn, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmPower("sleep", t("Put PC to Sleep?", "\u062a\u0641\u0639\u064a\u0644 \u0648\u0636\u0639 \u0627\u0644\u0633\u0643\u0648\u0646 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f")); }
        }), weightLp(1f, 0, 7));
        pRow.addView(makeCcTileTheme("rotate", t("Restart", "\u0631\u064a\u0633\u062a\u0627\u0631\u062a"), pal.surface2, pal.warn, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmPower("restart", t("Restart PC now?", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0634\u063a\u064a\u0644 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0627\u0644\u0622\u0646\u061f")); }
        }), weightLp(1f, 0, 7));
        pRow.addView(makeCcTileTheme("power", t("Off", "\u0625\u064a\u0642\u0627\u0641"), pal.dangerBg, pal.danger, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmPower("shutdown", t("Shut down PC now?", "\u0625\u063a\u0644\u0627\u0642 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0646\u0647\u0627\u0626\u064a\u0627\u064b \u0627\u0644\u0622\u0646\u061f")); }
        }), weightLp(1f, 0, 0));
        pwrCard.addView(pRow, prwLp);
        box.addView(pwrCard, sectionLp());

        // 3) iOS Control Center — Quick Launch Apps & Link Launcher
        LinearLayout launchCard = makeSectionCard(t("QUICK LAUNCH", "\u0641\u062a\u062d \u0633\u0631\u064a\u0639"));
        LinearLayout appRow1 = new LinearLayout(this);
        appRow1.setOrientation(LinearLayout.HORIZONTAL);
        appRow1.addView(makeCcTileTheme("globe", "Chrome", pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { openTargetOnPc("chrome"); }
        }), weightLp(1f, 0, 8));
        appRow1.addView(makeCcTileTheme("play_rect", "YouTube", pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { openTargetOnPc("youtube"); }
        }), weightLp(1f, 0, 8));
        appRow1.addView(makeCcTileTheme("chat", "WhatsApp", pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { openTargetOnPc("whatsapp"); }
        }), weightLp(1f, 0, 0));
        launchCard.addView(appRow1);

        LinearLayout appRow2 = new LinearLayout(this);
        appRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams a2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        a2Lp.topMargin = dp(8);
        appRow2.addView(makeCcTileTheme("folder", t("Files", "\u0627\u0644\u0645\u0644\u0641\u0627\u062a"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { openTargetOnPc("explorer"); }
        }), weightLp(1f, 0, 8));
        appRow2.addView(makeCcTileTheme("cpu", t("Tasks", "\u0627\u0644\u0645\u0647\u0627\u0645"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { openTargetOnPc("taskmgr"); }
        }), weightLp(1f, 0, 8));
        appRow2.addView(makeCcTileTheme("calc", t("Calc", "\u062d\u0627\u0633\u0628\u0629"), pal.surface2, pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { openTargetOnPc("calc"); }
        }), weightLp(1f, 0, 0));
        launchCard.addView(appRow2, a2Lp);

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        urlRow.setPadding(dp(12), dp(4), dp(4), dp(4));
        urlRow.setBackground(TalqaTheme.card(this, pal.bg, 99));
        LinearLayout.LayoutParams urLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urLp.topMargin = dp(12);

        openUrlInput = new EditText(this);
        openUrlInput.setHint(t("Open link on PC (e.g. google.com)...", "\u0627\u0641\u062a\u062d \u0631\u0627\u0628\u0637 \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."));
        openUrlInput.setHintTextColor(pal.muted);
        openUrlInput.setTextColor(pal.textStrong);
        openUrlInput.setTextSize(12.5f);
        openUrlInput.setSingleLine(true);
        openUrlInput.setBackgroundColor(Color.TRANSPARENT);
        openUrlInput.setPadding(dp(4), dp(8), dp(8), dp(8));
        urlRow.addView(openUrlInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.ImageView goBtn = makeGlassIconBtn("arrow_up_right", 34, 17, Color.WHITE, pal.accentBg, 0, new View.OnClickListener() {
            @Override public void onClick(View v) {
                String u = openUrlInput.getText().toString().trim();
                if (!u.isEmpty()) {
                    openTargetOnPc(u);
                    openUrlInput.setText("");
                }
            }
        });
        urlRow.addView(goBtn);
        launchCard.addView(urlRow, urLp);

        box.addView(launchCard, sectionLp());
        sv.addView(box);
        return sv;
    }

    private LinearLayout makeSectionCard(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(TalqaTheme.surfacePill(this, pal, 22));
        c.setPadding(dp(15), dp(14), dp(15), dp(15));
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(pal.muted);
        tv.setTextSize(10.5f);
        tv.setLetterSpacing(0.08f);
        tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(11);
        c.addView(tv, lp);
        return c;
    }

    private LinearLayout.LayoutParams sectionLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w, int topDp, int endDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.topMargin = dp(topDp);
        lp.setMarginEnd(dp(endDp));
        return lp;
    }

    private TextView makeCtrlBtnTheme(String label, int bg, int fg, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setTextSize(12.5f);
        tv.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(14), dp(13), dp(14), dp(13));
        tv.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, bg, 15), pal.ripple));
        tv.setOnClickListener(l);
        return tv;
    }

    private void selectTab(int tab) {
        activeTab = tab;
        styleSegBtn(tabScreenBtn, tab == TAB_SCREEN);
        styleSegBtn(tabPadBtn, tab == TAB_PAD);
        styleSegBtn(tabCtrlBtn, tab == TAB_CONTROLS);
        updateIslandPillLabel();

        screenTabWrap.setVisibility(tab == TAB_SCREEN ? View.VISIBLE : View.GONE);
        if (videoSurfaceView != null) videoSurfaceView.setVisibility(tab == TAB_SCREEN ? View.VISIBLE : View.GONE);
        padTabWrap.setVisibility(tab == TAB_PAD ? View.VISIBLE : View.GONE);
        ctrlTabWrap.setVisibility(tab == TAB_CONTROLS ? View.VISIBLE : View.GONE);

        if (tab != TAB_SCREEN && keyboardOpen) hideLiveKeyboard();
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();

        if (tab == TAB_SCREEN && alive) {
            lastFrameHash = "";
            sendStreamConfigToWs();
            startScreenLoop();
            scheduleFabDim(2600L);
        } else {
            releaseH264Decoder();
            sendStreamConfigToWs();
            streaming = false;
        }
    }

    private void styleSegBtn(TextView tv, boolean active) {
        int fg = active ? pal.textStrong : pal.muted;
        int icoCol = active ? pal.accentText : pal.muted;
        tv.setTextColor(fg);
        String ico = tv.getTag() instanceof String ? (String) tv.getTag() : null;
        if (ico != null) {
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, ico, 15, icoCol), null, null, null);
        }
        tv.setBackground(active ? TalqaTheme.calmActivePill(this, pal, 10) : null);
        if (Build.VERSION.SDK_INT >= 21) tv.setElevation(0f);
    }

    private void toggleOrientation() {
        isLandscape = !isLandscape;
        if (keyboardOpen) hideLiveKeyboard();
        currentImeHeight = 0;
        if (screenCanvas != null) {
            screenCanvas.restoreAfterKeyboard();
            screenCanvas.resetZoom();
        }
        setRequestedOrientation(isLandscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
        if (rootLayout != null) {
            rootLayout.postDelayed(new Runnable() {
                @Override public void run() {
                    if (quickSheetOpen) closeQuickActionsSheet(false);
        applyOrientationChrome();
                    if (Build.VERSION.SDK_INT >= 20) rootLayout.requestApplyInsets();
                    rootLayout.requestLayout();
                    if (screenCanvas != null) screenCanvas.invalidate();
                }
            }, 120L);
        }
    }

    private void sendKey(String key) {
        notifyUserActivity();
        sendInputJson("{\"type\":\"key\",\"key\":\"" + key + "\"}");
        consumeOneShotStickyMods();
    }

    private void confirmPower(final String mode, String msg) {
        TalqaTheme.dialog(this)
                .setTitle("TalqaPhone")
                .setMessage(msg)
                .setPositiveButton(t("Confirm", "\u062a\u0623\u0643\u064a\u062f"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { sendPower(mode); }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null)
                .show();
    }

    private String resolveBestPcUrl() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        String active = TalqaLinkManager.getActivePcBaseUrl(this);
        if (active != null && !active.isEmpty()) return active;
        String host = prefs.getString("pc_host", "").trim();
        int port = prefs.getInt("pc_port", 8780);
        if (!host.isEmpty()) return "http://" + host + ":" + port;
        String rem = prefs.getString("remote_url", "").trim();
        if (rem.startsWith("https://")) return rem.endsWith("/") ? rem.substring(0, rem.length() - 1) : rem;
        return "";
    }

    private boolean tryConnectInfoAt(String base, String edgeIp, SharedPreferences prefs) {
        if (base == null || base.isEmpty()) return false;
        try {
            boolean isRem = base.startsWith("https://");
            RemoteRendezvous.HttpResp r = RemoteRendezvous.httpRequestWithDnsFallback(
                    "GET",
                    base + "/api/pc-remote/info",
                    isRem ? edgeIp : "",
                    authToken,
                    null,
                    null,
                    isRem ? 4500 : 1200,
                    isRem ? 4500 : 1800
            );
            if (r.code == 200 && r.body != null && r.body.length > 2) {
                JSONObject j = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
                if (j.optBoolean("ok", false)) {
                    activeBaseUrl = base;
                    if (isRem && edgeIp != null && !edgeIp.isEmpty()) activeEdgeIp = edgeIp;
                    if (pcWs != null && !base.equals(pcWsUrl)) closePcInputWebSocket();
                    pcOnline = true;
                    privacyOn = j.optBoolean("privacy", false);
                    if (!qualityUserPicked) {
                        qualityMode = isRem ? QUAL_ECO : QUAL_FAST;
                    }
                    final String nm = j.optString("pcName", pcName);
                    final String mc = j.optString("mac", "");
                    final String rUrl = j.optString("remoteUrl", "").trim();
                    final String rIp = j.optString("remoteEdgeIp", "").trim();
                    SharedPreferences.Editor ed = prefs.edit();
                    if (!mc.isEmpty()) { pcMac = mc; ed.putString("pc_mac", mc); }
                    if (rUrl.startsWith("https://")) ed.putString("remote_url", rUrl);
                    if (!rIp.isEmpty()) { activeEdgeIp = rIp; ed.putString("remote_edge_ip", rIp); }
                    ed.apply();
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!nm.isEmpty()) headerTitle.setText(nm);
                            setStatusDotColor("#22C55E");
                            updateQualityButtonStyle();
                            updatePrivacyUi();
                            if (macInfoTxt != null && !pcMac.isEmpty()) macInfoTxt.setText("MAC: " + pcMac);
                        }
                    });
                    wakeScreenLoopNow();
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void refreshPcInfoAsync() {
        infoExec.execute(new Runnable() {
            @Override
            public void run() {
                SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                String edgeIp = prefs.getString("remote_edge_ip", activeEdgeIp);
                String[] candidates = buildCandidateUrls(prefs);
                for (String base : candidates) {
                    if (tryConnectInfoAt(base, edgeIp, prefs)) return;
                }
                // All cached URLs failed (e.g. on 4G/5G after PC restart) -> auto-discover latest URL via textdb.dev / HiveMQ!
                if (authToken != null && !authToken.isEmpty()) {
                    RemoteRendezvous.Endpoint ep = RemoteRendezvous.discoverLatestEndpoint(authToken, false);
                    if (ep != null && ep.url != null && ep.url.startsWith("https://")) {
                        String freshUrl = ep.url.endsWith("/") ? ep.url.substring(0, ep.url.length() - 1) : ep.url;
                        String freshIp = ep.edgeIp != null ? ep.edgeIp : "";
                        prefs.edit().putString("remote_url", freshUrl).putString("remote_edge_ip", freshIp).apply();
                        if (tryConnectInfoAt(freshUrl, freshIp, prefs)) return;
                    }
                }
                showOfflineUi();
            }
        });
    }

    private String[] buildCandidateUrls(SharedPreferences prefs) {
        String active = resolveBestPcUrl();
        String host = prefs.getString("pc_host", "").trim();
        int port = prefs.getInt("pc_port", 8780);
        String lan = host.isEmpty() ? "" : ("http://" + host + ":" + port);
        String rem = prefs.getString("remote_url", "").trim();
        if (rem.endsWith("/")) rem = rem.substring(0, rem.length() - 1);
        return new String[]{ active, lan, rem };
    }

    private void startScreenLoop() {
        if (streaming) return;
        streaming = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                int failStreak = 0;
                int sameStreak = 0;
                while (alive && streaming && activeTab == TAB_SCREEN) {
                    if (pcWsStreaming) {
                        // Persistent binary WebSocket stream is actively pushing frames — zero HTTP polling!
                        synchronized (frameWakeMonitor) {
                            try { frameWakeMonitor.wait(600L); } catch (InterruptedException ignored) {}
                        }
                        continue;
                    }
                    String base = !activeBaseUrl.isEmpty() ? activeBaseUrl : resolveBestPcUrl();
                    if (base.isEmpty()) {
                        SystemClock.sleep(500);
                        continue;
                    }
                    long t0 = SystemClock.uptimeMillis();
                    boolean isRemote = base.startsWith("https://");
                    HttpURLConnection conn = null;
                    try {
                        float curZoom = screenCanvas != null ? screenCanvas.getCurrentZoom() : 1.0f;
                        boolean typingNow = keyboardOpen || (screenCanvas != null && screenCanvas.isKbFocused());
                        int w, q;
                        if (typingNow) {
                            // Ultra-fast lightweight typing frame (~10-14KB on 4G/5G = instant visual feedback!)
                            w = isRemote ? 720 : 1280;
                            q = isRemote ? 42 : 62;
                        } else if (curZoom >= 1.6f) {
                            // Ultra-crisp 1:1 native PC resolution when manually pinched-in!
                            w = 1920;
                            q = 92;
                        } else if (curZoom >= 1.22f) {
                            // Crisp native PC resolution on zoom!
                            w = 1920;
                            q = 86;
                        } else {
                            w = (qualityMode == QUAL_HD) ? 1440 : (qualityMode == QUAL_ECO ? 640 : 880);
                            q = (qualityMode == QUAL_HD) ? 78 : (qualityMode == QUAL_ECO ? 36 : 48);
                        }
                        String urlStr = base + "/api/pc-remote/frame?w=" + w + "&q=" + q;
                        if (!lastFrameHash.isEmpty()) urlStr += "&prev=" + lastFrameHash;
                        RemoteRendezvous.HttpResp r = RemoteRendezvous.httpRequestWithDnsFallback(
                                "GET",
                                urlStr,
                                isRemote ? activeEdgeIp : "",
                                authToken,
                                null,
                                null,
                                isRemote ? 4500 : 1800,
                                isRemote ? 5500 : 4000
                        );
                        if (r.code == 204) {
                            failStreak = 0;
                            sameStreak = Math.min(sameStreak + 1, 20);
                            pcOnline = true;
                        } else if (r.code == 200 && r.body != null && r.body.length > 0) {
                            BitmapFactory.Options httpOpts = new BitmapFactory.Options();
                            httpOpts.inPreferredConfig = Bitmap.Config.RGB_565;
                            final Bitmap bmp = BitmapFactory.decodeByteArray(r.body, 0, r.body.length, httpOpts);
                            if (bmp != null) {
                                if (r.frameHash != null && !r.frameHash.isEmpty()) lastFrameHash = r.frameHash;
                                failStreak = 0;
                                sameStreak = 0;
                                pcOnline = true;
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        screenCanvas.setFrame(bmp);
                                        showOnlineUi();
                                    }
                                });
                            }
                        } else {
                            failStreak++;
                            if (failStreak >= 1) showOfflineUi();
                            if (failStreak == 2) {
                                lastFrameHash = "";
                                refreshPcInfoAsync();
                            }
                        }
                    } catch (Exception e) {
                        failStreak++;
                        if (failStreak >= 1) showOfflineUi();
                        if (failStreak == 2) {
                            lastFrameHash = "";
                            refreshPcInfoAsync();
                        }
                    }
                    long elapsed = SystemClock.uptimeMillis() - t0;
                    boolean recentlyTouched = (SystemClock.uptimeMillis() - lastUserActionMs) < 1600L;
                    long minGap;
                    if (failStreak > 0) {
                        minGap = 700L;
                    } else if (recentlyTouched || keyboardOpen) {
                        minGap = isRemote ? 85L : 32L;
                    } else if (sameStreak >= 4) {
                        minGap = isRemote ? 550L : 320L;
                    } else if (sameStreak >= 1) {
                        minGap = isRemote ? 280L : 160L;
                    } else {
                        minGap = (qualityMode == QUAL_ECO) ? 210L : (isRemote ? 150L : 70L);
                    }
                    long waitMs = minGap - elapsed;
                    if (waitMs > 0) {
                        synchronized (frameWakeMonitor) {
                            try { frameWakeMonitor.wait(waitMs); } catch (InterruptedException ignored) {}
                        }
                    }
                }
                streaming = false;
            }
        }, "TalqaPcScreen").start();
    }

    private final Object coalesceLock = new Object();
    private volatile String latestPendingMoveJson = null;
    private volatile boolean moveFlushQueued = false;
    private int pendingRelDx = 0, pendingRelDy = 0;
    private boolean relMoveQueued = false;
    private int pendingScrollDelta = 0;
    private boolean scrollFlushQueued = false;
    private int pendingHScrollDelta = 0;
    private boolean hScrollFlushQueued = false;

    private void sendFastMoveJson(final String jsonBody) {
        boolean schedule = false;
        synchronized (coalesceLock) {
            latestPendingMoveJson = jsonBody;
            if (!moveFlushQueued) {
                moveFlushQueued = true;
                schedule = true;
            }
        }
        if (schedule) {
            editExec.execute(new Runnable() {
                @Override
                public void run() {
                    String payload;
                    synchronized (coalesceLock) {
                        payload = latestPendingMoveJson;
                        latestPendingMoveJson = null;
                        moveFlushQueued = false;
                    }
                    if (payload != null) {
                        writeFastInputWsJson(payload);
                        if (!pcWsStreaming) wakeScreenLoopNow();
                    }
                }
            });
        }
    }

    private void sendCoalescedRelMove(int dx, int dy) {
        boolean schedule = false;
        synchronized (coalesceLock) {
            pendingRelDx += dx;
            pendingRelDy += dy;
            if (!relMoveQueued) {
                relMoveQueued = true;
                schedule = true;
            }
        }
        if (schedule) {
            editExec.execute(new Runnable() {
                @Override
                public void run() {
                    int sx, sy;
                    synchronized (coalesceLock) {
                        sx = pendingRelDx;
                        sy = pendingRelDy;
                        pendingRelDx = 0;
                        pendingRelDy = 0;
                        relMoveQueued = false;
                    }
                    if (sx != 0 || sy != 0) {
                        writeFastInputWsJson("{\"type\":\"move_rel\",\"dx\":" + sx + ",\"dy\":" + sy + "}");
                        if (!pcWsStreaming) wakeScreenLoopNow();
                    }
                }
            });
        }
    }

    private void sendCoalescedScroll(int delta) {
        boolean schedule = false;
        synchronized (coalesceLock) {
            pendingScrollDelta += delta;
            if (!scrollFlushQueued) {
                scrollFlushQueued = true;
                schedule = true;
            }
        }
        if (schedule) {
            editExec.execute(new Runnable() {
                @Override
                public void run() {
                    int d;
                    synchronized (coalesceLock) {
                        d = pendingScrollDelta;
                        pendingScrollDelta = 0;
                        scrollFlushQueued = false;
                    }
                    if (d != 0) {
                        writeFastInputWsJson("{\"type\":\"scroll\",\"delta\":" + d + "}");
                        if (!pcWsStreaming) wakeScreenLoopNow();
                    }
                }
            });
        }
    }

    private void sendCoalescedHScroll(int delta) {
        boolean schedule = false;
        synchronized (coalesceLock) {
            pendingHScrollDelta += delta;
            if (!hScrollFlushQueued) {
                hScrollFlushQueued = true;
                schedule = true;
            }
        }
        if (schedule) {
            editExec.execute(new Runnable() {
                @Override
                public void run() {
                    int d;
                    synchronized (coalesceLock) {
                        d = pendingHScrollDelta;
                        pendingHScrollDelta = 0;
                        hScrollFlushQueued = false;
                    }
                    if (d != 0) {
                        writeFastInputWsJson("{\"type\":\"scroll_h\",\"delta\":" + d + "}");
                        if (!pcWsStreaming) wakeScreenLoopNow();
                    }
                }
            });
        }
    }

    private void sendInputJson(final String jsonBody) {
        final long queuedAt = SystemClock.uptimeMillis();
        final boolean isTransient = jsonBody.contains("\"move_") || jsonBody.contains("\"scroll\"");
        inputExec.execute(new Runnable() {
            @Override
            public void run() {
                long age = SystemClock.uptimeMillis() - queuedAt;
                if (isTransient && age > 350L) return; // Never replay stale mouse/scroll!
                if (!isTransient && age > 1800L) return; // Never replay stale clicks/keys!
                if (!writeFastInputWsJson(jsonBody)) {
                    if (!isTransient) {
                        postPcApiJson("/api/pc-remote/input", jsonBody);
                    }
                }
                wakeScreenLoopNow();
            }
        });
    }

    private void sendTapWithAutoKeyboard(final float nx, final float ny, final String btn) {
        lastTapNormX = nx;
        lastTapNormY = ny;
        notifyUserActivity();
        final long queuedAt = SystemClock.uptimeMillis();
        inputExec.execute(new Runnable() {
            @Override
            public void run() {
                if (SystemClock.uptimeMillis() - queuedAt > 1800L) return;
                String body = String.format(Locale.US, "{\"type\":\"tap_abs\",\"x\":%.5f,\"y\":%.5f,\"btn\":\"%s\"}", nx, ny, btn);
                if (writeFastInputWsJson(body)) {
                    wakeScreenLoopNow();
                    return;
                }
                JSONObject resp = postPcApiJson("/api/pc-remote/input", body);
                final boolean caret = resp != null && resp.optBoolean("caret", false);
                if (caret && "left".equals(btn)) {
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            handleAutoCaretDetected();
                        }
                    });
                }
            }
        });
    }

    private void sendPower(final String mode) {
        infoExec.execute(new Runnable() {
            @Override
            public void run() {
                final boolean ok = postPcApi("/api/pc-remote/power", "{\"mode\":\"" + mode + "\"}");
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(RemotePcActivity.this,
                                ok ? t("Command sent to PC \u2713", "\u062a\u0645 \u0625\u0631\u0633\u0627\u0644 \u0627\u0644\u0623\u0645\u0631 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713") : t("PC is unreachable", "\u062a\u0639\u0630\u0631 \u0627\u0644\u0648\u0635\u0648\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void openTargetOnPc(final String target) {
        infoExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject j = new JSONObject();
                    j.put("target", target);
                    final boolean ok = postPcApi("/api/pc-remote/open", j.toString());
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(RemotePcActivity.this,
                                    ok ? t("Opened on PC \u2197", "\u062a\u0645 \u0627\u0644\u0641\u062a\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2197") : t("Failed to open on PC", "\u062a\u0639\u0630\u0631 \u0627\u0644\u0641\u062a\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception ignored) {}
            }
        });
    }

    private boolean postPcApi(String path, String jsonBody) {
        JSONObject j = postPcApiJson(path, jsonBody);
        return j != null && j.optBoolean("ok", true);
    }

    private JSONObject postPcApiJson(String path, String jsonBody) {
        String base = !activeBaseUrl.isEmpty() ? activeBaseUrl : resolveBestPcUrl();
        if (base.isEmpty()) return null;
        try {
            boolean isRem = base.startsWith("https://");
            byte[] data = jsonBody.getBytes(StandardCharsets.UTF_8);
            RemoteRendezvous.HttpResp r = RemoteRendezvous.httpRequestWithDnsFallback(
                    "POST",
                    base + path,
                    isRem ? activeEdgeIp : "",
                    authToken,
                    "application/json; charset=utf-8",
                    data,
                    isRem ? 4500 : 1800,
                    3500
            );
            if (r.code == 200 && r.body != null && r.body.length > 0) {
                return new JSONObject(new String(r.body, StandardCharsets.UTF_8));
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private void wakePcNow() {
        final Context appCtx = getApplicationContext();
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String mac = prefs.getString("pc_mac", pcMac);
        final String pcHost = prefs.getString("pc_host", "");
        Toast.makeText(this, t("Sending Wake-on-LAN signal to PC...", "\u062c\u0627\u0631\u064a \u0625\u0631\u0633\u0627\u0644 \u0625\u0634\u0627\u0631\u0629 \u0625\u064a\u0642\u0627\u0638 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean wolSent = sendWakeOnLanPacket(mac, pcHost);
                boolean screenWoke = postPcApi("/api/pc-remote/power", "{\"mode\":\"wake_screen\"}");
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (screenWoke) {
                            Toast.makeText(appCtx, t("PC screen is awake \u2713", "\u062a\u0645 \u0625\u064a\u0642\u0627\u0638 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713"), Toast.LENGTH_SHORT).show();
                        } else if (wolSent) {
                            Toast.makeText(appCtx, t("Wake-on-LAN sent! Waiting for PC to wake up...", "\u062a\u0645 \u0625\u0631\u0633\u0627\u0644 \u0625\u0634\u0627\u0631\u0629 \u0627\u0644\u0625\u064a\u0642\u0627\u0638! \u0627\u0646\u062a\u0638\u0631 \u062b\u0648\u0627\u0646\u064a \u062d\u062a\u0649 \u064a\u0635\u062d\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_LONG).show();
                            mainHandler.postDelayed(new Runnable() {
                                @Override public void run() { if (alive) refreshPcInfoAsync(); }
                            }, 3500L);
                        } else {
                            Toast.makeText(appCtx, t("No saved PC MAC yet — connect once while PC is awake", "\u0627\u062a\u0635\u0644 \u0628\u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0645\u0631\u0629 \u0648\u0647\u0648 \u0634\u063a\u0627\u0644 \u0644\u062d\u0641\u0638 \u0639\u0646\u0648\u0627\u0646 Wake-on-LAN"), Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    public static boolean sendWakeOnLanPacket(String macStr, String pcIpHint) {
        if (macStr == null || macStr.trim().isEmpty()) return false;
        try {
            String clean = macStr.replace(":", "").replace("-", "").trim();
            if (clean.length() != 12) return false;
            byte[] macBytes = new byte[6];
            for (int i = 0; i < 6; i++) {
                macBytes[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
            }
            byte[] magic = new byte[6 + 16 * 6];
            for (int i = 0; i < 6; i++) magic[i] = (byte) 0xFF;
            for (int i = 6; i < magic.length; i += 6) {
                System.arraycopy(macBytes, 0, magic, i, 6);
            }
            String subnetBc = "";
            if (pcIpHint != null && pcIpHint.split("\\.").length == 4) {
                String[] ps = pcIpHint.split("\\.");
                subnetBc = ps[0] + "." + ps[1] + "." + ps[2] + ".255";
            }
            String[] targets = subnetBc.isEmpty()
                    ? new String[]{"255.255.255.255"}
                    : new String[]{subnetBc, "255.255.255.255", pcIpHint};
            DatagramSocket sock = new DatagramSocket();
            sock.setBroadcast(true);
            try {
                for (int r = 0; r < 3; r++) {
                    for (String host : targets) {
                        if (host == null || host.isEmpty()) continue;
                        try {
                            InetAddress addr = InetAddress.getByName(host);
                            sock.send(new DatagramPacket(magic, magic.length, addr, 9));
                            sock.send(new DatagramPacket(magic, magic.length, addr, 7));
                        } catch (Exception ignored) {}
                    }
                    SystemClock.sleep(40);
                }
            } finally {
                sock.close();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[16384];
        int rd;
        while ((rd = is.read(buf)) > 0) baos.write(buf, 0, rd);
        return baos.toByteArray();
    }

    // ==================== DIRECT PURE-INPUTCONNECTION KEYBOARD RECEIVER (ZERO GBOARD FIGHTS!) ====================
    private class LiveKeyEditText extends View {
        private String composing = "";

        LiveKeyEditText(Context ctx) {
            super(ctx);
            setFocusable(true);
            setFocusableInTouchMode(true);
        }

        void resetComposing() {
            composing = "";
        }

        @Override
        public boolean onCheckIsTextEditor() {
            return true;
        }

        @Override
        public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
            outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
            return new BaseInputConnection(this, false) {
                private void applyDiff(String next, boolean isCommit) {
                    if (next == null) next = "";
                    int minLen = Math.min(composing.length(), next.length());
                    int prefix = 0;
                    while (prefix < minLen && composing.charAt(prefix) == next.charAt(prefix)) prefix++;
                    int bs = composing.length() - prefix;
                    String add = next.substring(prefix);
                    composing = isCommit ? "" : next;
                    if (bs > 0 || !add.isEmpty()) {
                        sendLiveEdit(bs, add);
                    }
                }

                @Override
                public boolean setComposingText(CharSequence text, int newCursorPosition) {
                    applyDiff(text != null ? text.toString() : "", false);
                    return true;
                }

                @Override
                public boolean commitText(CharSequence text, int newCursorPosition) {
                    applyDiff(text != null ? text.toString() : "", true);
                    return true;
                }

                @Override
                public boolean finishComposingText() {
                    composing = "";
                    return true;
                }

                @Override
                public boolean setComposingRegion(int start, int end) {
                    return true;
                }

                @Override
                public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                    if (beforeLength > 0) {
                        int count = Math.min(beforeLength, 24);
                        if (composing.length() > 0) {
                            int trim = Math.min(count, composing.length());
                            composing = composing.substring(0, composing.length() - trim);
                        }
                        sendLiveEdit(count, "");
                    }
                    return true;
                }

                @Override
                public boolean performEditorAction(int editorAction) {
                    composing = "";
                    sendKey("enter");
                    clearLivePreview();
                    return true;
                }

                @Override
                public boolean sendKeyEvent(KeyEvent event) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        int code = event.getKeyCode();
                        if (code == KeyEvent.KEYCODE_DEL) {
                            if (composing.length() > 0) {
                                composing = composing.substring(0, composing.length() - 1);
                            }
                            sendLiveEdit(1, "");
                            return true;
                        } else if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            composing = "";
                            sendKey("enter");
                            clearLivePreview();
                            return true;
                        } else {
                            int uni = event.getUnicodeChar();
                            if (uni != 0 && !Character.isISOControl(uni)) {
                                composing = "";
                                sendLiveEdit(0, new String(Character.toChars(uni)));
                                return true;
                            }
                        }
                    }
                    return super.sendKeyEvent(event);
                }
            };
        }

        @Override
        public boolean onKeyPreIme(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP && keyboardOpen) {
                hideLiveKeyboard();
                return true;
            }
            return super.onKeyPreIme(keyCode, event);
        }
    }

    // ==================== iOS-STYLE SEMI-CIRCLE RADIAL PIE MENU ====================
    // ==================== iOS-STYLE DUAL SEMI-CIRCLE RADIAL PIE MENU ====================
    private class RadialPieOverlayView extends View {
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sectorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint beamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubbleRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bandRect = new RectF();
        private final RectF innerArcRect = new RectF();
        private final RectF outerArcRect = new RectF();
        private final RectF bandRect2 = new RectF();
        private final RectF innerArcRect2 = new RectF();
        private final RectF outerArcRect2 = new RectF();
        private final RectF labelRect = new RectF();
        private final RectF subTrayRect = new RectF();
        private final RectF subTrayShadowRect = new RectF();
        private final RectF subCorrRect = new RectF();
        private final RectF[] subItemRects = new RectF[]{ new RectF(), new RectF(), new RectF() };
        private final float[] subScales = new float[]{ 1f, 1f, 1f };
        private final Paint subTrayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subTrayStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final float[] innerRelDeg = new float[]{ 18f, 54f, 90f, 126f, 162f };
        private final float[] itemScales = new float[]{ 1f, 1f, 1f, 1f, 1f };
        private final float[] outerRelDeg = new float[]{ 9f, 32.14f, 55.29f, 78.43f, 101.57f, 124.71f, 147.86f, 171f };
        private final float[] outerScales = new float[]{ 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f };

        private boolean open = false;
        private boolean lockedOpen = false;
        private boolean sideMode = false;
        private float openProgress = 0f;
        private ValueAnimator openAnim;
        private boolean outerOpen = false;
        private float outerOpenProgress = 0f;
        private ValueAnimator outerAnim;
        private int subParentRing = 0;
        private int subParentIdx = -1;
        private int hoveredSubIdx = -1;
        private float subProgress = 0f;
        private ValueAnimator subAnim;
        private float centerX = 0f, centerY = 0f;
        private float ringRadius = 0f, outerRingRadius = 0f;
        private int hoveredRing = 0; // 0=none, 1=inner, 2=outer
        private int hoveredIdx = -1;
        private long orbDownMs = 0L;
        private float orbDownRawX = 0f, orbDownRawY = 0f;

        RadialPieOverlayView(Context ctx) {
            super(ctx);
            scrimPaint.setStyle(Paint.Style.FILL);
            arcBgPaint.setStyle(Paint.Style.STROKE);
            arcStrokePaint.setStyle(Paint.Style.STROKE);
            arcStrokePaint.setStrokeWidth(Math.max(1f, dp(1)));
            sectorPaint.setStyle(Paint.Style.STROKE);
            beamPaint.setStyle(Paint.Style.STROKE);
            beamPaint.setStrokeCap(Paint.Cap.ROUND);
            bubblePaint.setStyle(Paint.Style.FILL);
            bubbleRingPaint.setStyle(Paint.Style.STROKE);
            pillBgPaint.setStyle(Paint.Style.FILL);
            pillTextPaint.setColor(Color.WHITE);
            pillTextPaint.setTextSize(dp(12));
            pillTextPaint.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
            pillTextPaint.setTextAlign(Paint.Align.CENTER);
            subTrayPaint.setStyle(Paint.Style.FILL);
            subTrayStrokePaint.setStyle(Paint.Style.STROKE);
            subTrayStrokePaint.setStrokeWidth(Math.max(1f, dp(1)));
            subPillPaint.setStyle(Paint.Style.FILL);
            subTextPaint.setColor(Color.WHITE);
            subTextPaint.setTextSize(dp(11));
            subTextPaint.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
            subTextPaint.setTextAlign(Paint.Align.CENTER);
            subDotPaint.setStyle(Paint.Style.FILL);
        }

        boolean isOpen() { return open; }

        private String itemIcon(int i) {
            if (i == 0) return "keyboard";
            if (i == 1) return "sort";
            if (i == 2) return "edit";
            if (i == 3) return (screenCanvas != null && screenCanvas.getCurrentZoom() > 1.05f) ? "zoom_reset" : "zoom_in";
            return "rotate_screen";
        }

        private String itemLabel(int i) {
            if (i == 0) return t("Keyboard", "\u0643\u064a\u0628\u0648\u0631\u062f");
            if (i == 1) return (scrollWheelBar != null && scrollWheelBar.isOpen())
                    ? t("Hide Wheel", "\u0625\u062e\u0641\u0627\u0621 \u0627\u0644\u0628\u0644\u064a\u0629")
                    : t("Scroll Wheel", "\u0628\u0644\u064a\u0629 \u0627\u0644\u0645\u0627\u0648\u0633");
            if (i == 2) return dragLockActive ? t("Drag ON", "\u0627\u0644\u0633\u062d\u0628 \u0645\u0641\u0639\u0651\u0644") : t("Drag / Select", "\u0633\u062d\u0628 / \u062a\u062d\u062f\u064a\u062f");
            if (i == 3) return (screenCanvas != null && screenCanvas.getCurrentZoom() > 1.05f) ? t("Fit 1:1", "\u062d\u062c\u0645 \u0643\u0627\u0645\u0644") : t("Zoom", "\u062a\u0643\u0628\u064a\u0631");
            return t("Rotate", "\u062a\u062f\u0648\u064a\u0631");
        }

        private boolean isItemToggled(int i) {
            if (i == 0) return keyboardOpen;
            if (i == 1) return scrollWheelBar != null && scrollWheelBar.isOpen();
            if (i == 2) return dragLockActive;
            if (i == 3) return screenCanvas != null && screenCanvas.getCurrentZoom() > 1.05f;
            return false;
        }

        private String outerItemIcon(int i) {
            if (i == 0) return "apps";
            if (i == 1) return "display";
            if (i == 2) return "cpu";
            if (i == 3) return "bolt";
            if (i == 4) return "refresh";
            if (i == 5) return privacyOn ? "eye_off" : "eye";
            if (i == 6) return "close";
            return "power";
        }

        private String outerItemLabel(int i) {
            if (i == 0) return "Alt+Tab";
            if (i == 1) return t("Desktop", "\u0627\u0644\u0645\u0643\u062a\u0628");
            if (i == 2) return t("Task Mgr", "\u0625\u062f\u0627\u0631\u0629 \u0627\u0644\u0645\u0647\u0627\u0645");
            if (i == 3) {
                if (qualityMode == QUAL_HD) return "HD";
                if (qualityMode == QUAL_ECO) return t("Eco", "\u062a\u0648\u0641\u064a\u0631");
                return t("Fast", "\u0633\u0631\u064a\u0639");
            }
            if (i == 4) return t("Refresh", "\u062a\u062d\u062f\u064a\u062b");
            if (i == 5) return privacyOn ? t("Privacy ON", "\u0627\u0644\u062e\u0635\u0648\u0635\u064a\u0629 \u0645\u0641\u0639\u0651\u0644\u0629") : t("Privacy", "\u062e\u0635\u0648\u0635\u064a\u0629");
            if (i == 6) return "Alt+F4";
            return t("Power", "\u0627\u0644\u0637\u0627\u0642\u0629");
        }

        private boolean hasSubOptions(int ring, int idx) {
            return (ring == 1 && idx == 3) || (ring == 2 && (idx == 3 || idx == 7));
        }

        private String subOptionIcon(int ring, int parentIdx, int subIdx) {
            if (ring == 1 && parentIdx == 3) {
                return subIdx == 0 ? "zoom_reset" : "zoom_in";
            }
            if (ring == 2 && parentIdx == 3) {
                if (subIdx == 0) return "bolt";
                if (subIdx == 1) return "display";
                return "moon";
            }
            if (subIdx == 0) return "lock";
            if (subIdx == 1) return "moon";
            return "power";
        }

        private String subOptionLabel(int ring, int parentIdx, int subIdx) {
            if (ring == 1 && parentIdx == 3) {
                if (subIdx == 0) return t("1\u00d7 Fit", "\u0643\u0627\u0645\u0644");
                if (subIdx == 1) return "1.7\u00d7";
                return "2.8\u00d7";
            }
            if (ring == 2 && parentIdx == 3) {
                if (subIdx == 0) return t("Fast", "\u0633\u0631\u064a\u0639");
                if (subIdx == 1) return "HD";
                return t("Eco", "\u062a\u0648\u0641\u064a\u0631");
            }
            if (subIdx == 0) return t("Lock", "\u0642\u0641\u0644");
            if (subIdx == 1) return t("Screen Off", "\u0625\u0637\u0641\u0627\u0621");
            return t("Sleep", "\u0633\u0643\u0648\u0646");
        }

        private int activeSubOptionIdx(int ring, int parentIdx) {
            if (ring == 1 && parentIdx == 3 && screenCanvas != null) {
                float z = screenCanvas.getCurrentZoom();
                if (z <= 1.15f) return 0;
                return z < 2.25f ? 1 : 2;
            }
            if (ring == 2 && parentIdx == 3) {
                if (qualityMode == QUAL_FAST) return 0;
                if (qualityMode == QUAL_HD) return 1;
                return 2;
            }
            return -1;
        }

        private void executeSubOption(int ring, int parentIdx, int subIdx) {
            if (ring == 1 && parentIdx == 3) {
                if (screenCanvas != null) {
                    screenCanvas.setZoomLevel(subIdx == 0 ? 1.0f : (subIdx == 1 ? 1.7f : 2.8f));
                }
            } else if (ring == 2 && parentIdx == 3) {
                int targetMode = subIdx == 0 ? QUAL_FAST : (subIdx == 1 ? QUAL_HD : QUAL_ECO);
                setQualityAndApply(targetMode);
                String name = targetMode == QUAL_HD ? "HD" : (targetMode == QUAL_ECO ? t("Eco", "\u062a\u0648\u0641\u064a\u0631") : t("Fast", "\u0633\u0631\u064a\u0639"));
                Toast.makeText(RemotePcActivity.this, name, Toast.LENGTH_SHORT).show();
            } else if (ring == 2 && parentIdx == 7) {
                if (subIdx == 0) sendPower("lock");
                else if (subIdx == 1) sendPower("display_off");
                else confirmPower("sleep", t("Put PC to Sleep?", "\u062a\u0641\u0639\u064a\u0644 \u0648\u0636\u0639 \u0627\u0644\u0633\u0643\u0648\u0646 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f"));
            }
        }

        private float[] parentBubbleCenter(int ring, int idx) {
            float baseAngle = sideMode ? 90f : 180f;
            float rad = (float) Math.toRadians(baseAngle + (ring == 1 ? innerRelDeg[idx] : outerRelDeg[idx]));
            float dist = (ring == 1 ? ringRadius : outerRingRadius);
            return new float[]{ centerX + (float) Math.cos(rad) * dist, centerY + (float) Math.sin(rad) * dist };
        }

        private void computeSubMenuRects() {
            int vw = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
            int vh = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
            float trayW = Math.min(dp(246), vw - dp(24));
            float trayH = dp(64);
            float[] pc = (subParentRing != 0 && subParentIdx >= 0) ? parentBubbleCenter(subParentRing, subParentIdx) : new float[]{ centerX, centerY };
            float left, top;
            if (sideMode) {
                float right = Math.max(trayW + dp(12), centerX - outerRingRadius - dp(22));
                right = Math.min(vw - dp(12), right);
                left = right - trayW;
                top = Math.max(dp(54), Math.min(vh - trayH - dp(14), pc[1] - trayH * 0.5f));
            } else {
                left = Math.max(dp(12), Math.min(vw - trayW - dp(12), pc[0] - trayW * 0.5f));
                float bot = Math.max(trayH + dp(52), centerY - outerRingRadius - dp(20));
                top = Math.max(dp(54), bot - trayH);
            }
            subTrayRect.set(left, top, left + trayW, top + trayH);
            float pad = dp(6);
            float gap = dp(6);
            float itemW = (trayW - pad * 2f - gap * 2f) / 3f;
            float itemH = trayH - pad * 2f;
            for (int i = 0; i < 3; i++) {
                float il = left + pad + i * (itemW + gap);
                subItemRects[i].set(il, top + pad, il + itemW, top + pad + itemH);
            }
            subCorrRect.set(
                    Math.min(pc[0] - dp(34), subTrayRect.left - dp(12)),
                    Math.min(pc[1] - dp(34), subTrayRect.top - dp(12)),
                    Math.max(pc[0] + dp(34), subTrayRect.right + dp(12)),
                    Math.max(pc[1] + dp(34), subTrayRect.bottom + dp(12))
            );
        }

        private void openSubMenu(int ring, int idx) {
            if (subParentRing == ring && subParentIdx == idx && subProgress > 0.05f) return;
            subParentRing = ring;
            subParentIdx = idx;
            hoveredSubIdx = -1;
            for (int i = 0; i < 3; i++) subScales[i] = 1f;
            computeSubMenuRects();
            if (subAnim != null) subAnim.cancel();
            subAnim = ValueAnimator.ofFloat(0f, 1f);
            subAnim.setDuration(195L);
            subAnim.setInterpolator(new android.view.animation.OvershootInterpolator(1.26f));
            subAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    subProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            subAnim.start();
        }

        private void closeSubMenu() {
            if (subAnim != null) subAnim.cancel();
            subParentRing = 0;
            subParentIdx = -1;
            hoveredSubIdx = -1;
            subProgress = 0f;
            invalidate();
        }

        private boolean isPointHeadingToSubTray(float lx, float ly) {
            if (subParentRing == 0 || subParentIdx < 0 || subProgress < 0.08f) return false;
            float[] pc = parentBubbleCenter(subParentRing, subParentIdx);
            computeSubMenuRects();
            if (sideMode) {
                if (hoveredSubIdx >= 0 && lx >= subTrayRect.left - dp(36) && lx <= subTrayRect.right + dp(34)
                        && ly >= subTrayRect.top - dp(44) && ly <= subTrayRect.bottom + dp(44)) {
                    return true;
                }
                if (lx < pc[0] - dp(12) && lx >= subTrayRect.left - dp(28)
                        && ly >= Math.min(pc[1], subTrayRect.top) - dp(26)
                        && ly <= Math.max(pc[1], subTrayRect.bottom) + dp(26)) {
                    return true;
                }
            } else {
                if (hoveredSubIdx >= 0 && lx >= subTrayRect.left - dp(36) && lx <= subTrayRect.right + dp(36)
                        && ly >= subTrayRect.top - dp(44) && ly <= subTrayRect.bottom + dp(36)) {
                    return true;
                }
                if (ly < pc[1] - dp(12) && ly >= subTrayRect.top - dp(28)
                        && lx >= Math.min(pc[0], subTrayRect.left) - dp(26)
                        && lx <= Math.max(pc[0], subTrayRect.right) + dp(26)) {
                    return true;
                }
            }
            return false;
        }

        private int hitTestSubTray(float lx, float ly) {
            if (subParentRing == 0 || subProgress < 0.08f) return -1;
            computeSubMenuRects();
            float padX = dp(20);
            float padY = hoveredSubIdx >= 0 ? dp(42) : dp(22);
            boolean inTrayBox = (lx >= subTrayRect.left - padX && lx <= subTrayRect.right + padX
                    && ly >= subTrayRect.top - padY && ly <= subTrayRect.bottom + padY);
            boolean clearedArch = (sideMode && lx < centerX - outerRingRadius - dp(10)
                    && ly >= subTrayRect.top - padY && ly <= subTrayRect.bottom + padY)
                    || (!sideMode && ly < centerY - outerRingRadius - dp(10)
                    && lx >= subTrayRect.left - padX && lx <= subTrayRect.right + padX);
            if (!inTrayBox && !clearedArch) {
                return -1;
            }
            for (int i = 0; i < 3; i++) {
                float cx = subItemRects[i].centerX();
                if (Math.abs(lx - cx) <= subItemRects[i].width() * 0.56f) return i;
            }
            return lx < subItemRects[0].centerX() ? 0 : (lx > subItemRects[2].centerX() ? 2 : 1);
        }

        private boolean isOuterItemToggled(int i) {
            return i == 5 && privacyOn;
        }

        private void executeItem(int idx) {
            if (idx == 0) {
                toggleLiveKeyboard();
            } else if (idx == 1) {
                if (scrollWheelBar != null) scrollWheelBar.toggle();
            } else if (idx == 2) {
                dragLockActive = !dragLockActive;
                if (dragLockActive) {
                    Toast.makeText(RemotePcActivity.this,
                            t("Drag ready: slide finger on trackpad to drag/select", "\u0627\u0644\u0633\u062d\u0628 \u062c\u0627\u0647\u0632: \u0627\u0633\u062d\u0628 \u0639\u0644\u0649 \u0627\u0644\u062a\u0627\u062a\u0634 \u0644\u0644\u062a\u062d\u062f\u064a\u062f"),
                            Toast.LENGTH_SHORT).show();
                }
            } else if (idx == 3) {
                if (screenCanvas != null) screenCanvas.toggleFillScreen();
            } else if (idx == 4) {
                toggleOrientation();
            }
        }

        private void executeOuterItem(int idx) {
            if (idx == 0) {
                sendKey("alt_tab");
            } else if (idx == 1) {
                sendKey("desktop");
            } else if (idx == 2) {
                sendKey("task_mgr");
            } else if (idx == 3) {
                int nextMode = (qualityMode == QUAL_FAST) ? QUAL_HD : (qualityMode == QUAL_HD ? QUAL_ECO : QUAL_FAST);
                setQualityAndApply(nextMode);
                String name = nextMode == QUAL_HD ? "HD" : (nextMode == QUAL_ECO ? t("Eco", "\u062a\u0648\u0641\u064a\u0631") : t("Fast", "\u0633\u0631\u064a\u0639"));
                Toast.makeText(RemotePcActivity.this, name, Toast.LENGTH_SHORT).show();
            } else if (idx == 4) {
                infoExec.execute(new Runnable() {
                    @Override public void run() { writePcWsJson("{\"type\":\"keyframe\"}"); }
                });
            } else if (idx == 5) {
                togglePrivacyBlackout();
            } else if (idx == 6) {
                sendKey("alt_f4");
            } else if (idx == 7) {
                confirmPower("lock", t("Lock Windows screen?", "\u0642\u0641\u0644 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f"));
            }
        }

        void openAtOrb(View orbView) {
            int[] orbLoc = new int[2];
            int[] ovLoc = new int[2];
            orbView.getLocationOnScreen(orbLoc);
            this.getLocationOnScreen(ovLoc);
            centerX = (orbLoc[0] - ovLoc[0]) + orbView.getWidth() * 0.5f;
            centerY = (orbLoc[1] - ovLoc[1]) + orbView.getHeight() * 0.5f;
            sideMode = isLandscape;
            int vw = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
            int vh = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
            if (sideMode) {
                ringRadius = Math.max(dp(72), Math.min(dp(84), vh * 0.24f));
                outerRingRadius = Math.min(ringRadius + dp(54), vh * 0.5f - dp(26));
            } else {
                ringRadius = Math.max(dp(76), Math.min(dp(86), vw * 0.24f));
                outerRingRadius = Math.min(ringRadius + dp(56), vw * 0.5f - dp(26));
            }
            hoveredRing = 0;
            hoveredIdx = -1;
            if (subAnim != null) subAnim.cancel();
            subParentRing = 0;
            subParentIdx = -1;
            hoveredSubIdx = -1;
            subProgress = 0f;
            lockedOpen = false;
            outerOpen = true;
            setClickable(false);
            open = true;
            setVisibility(View.VISIBLE);
            if (radialOrbIco != null) {
                radialOrbIco.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this, "close", 20, Color.WHITE));
            }
            if (openAnim != null) openAnim.cancel();
            openAnim = ValueAnimator.ofFloat(openProgress, 1f);
            openAnim.setDuration(210L);
            openAnim.setInterpolator(new android.view.animation.OvershootInterpolator(1.2f));
            openAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    openProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            openAnim.start();

            if (outerAnim != null) outerAnim.cancel();
            outerAnim = ValueAnimator.ofFloat(outerOpenProgress, 1f);
            outerAnim.setDuration(230L);
            outerAnim.setStartDelay(25L);
            outerAnim.setInterpolator(new android.view.animation.OvershootInterpolator(1.16f));
            outerAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    outerOpenProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            outerAnim.start();
        }

        void close(boolean animate) {
            if (!open && getVisibility() != View.VISIBLE) return;
            open = false;
            lockedOpen = false;
            outerOpen = false;
            hoveredRing = 0;
            hoveredIdx = -1;
            if (subAnim != null) subAnim.cancel();
            subParentRing = 0;
            subParentIdx = -1;
            hoveredSubIdx = -1;
            subProgress = 0f;
            setClickable(false);
            if (radialOrbIco != null) {
                radialOrbIco.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this, "display", 22, Color.WHITE));
            }
            if (openAnim != null) openAnim.cancel();
            if (outerAnim != null) outerAnim.cancel();
            if (!animate) {
                openProgress = 0f;
                outerOpenProgress = 0f;
                setVisibility(View.GONE);
                return;
            }
            openAnim = ValueAnimator.ofFloat(openProgress, 0f);
            openAnim.setDuration(140L);
            openAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            openAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    openProgress = (float) a.getAnimatedValue();
                    outerOpenProgress = Math.min(outerOpenProgress, openProgress);
                    invalidate();
                }
            });
            openAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    if (!open) {
                        outerOpenProgress = 0f;
                        setVisibility(View.GONE);
                    }
                }
            });
            openAnim.start();
        }

        private int[] hitTestBothRings(float lx, float ly, boolean requireMinDist) {
            float dx = lx - centerX;
            float dy = ly - centerY;
            float dist = (float) Math.hypot(dx, dy);
            if (requireMinDist && dist < dp(16)) return new int[]{ 0, -1 };
            if (dist > outerRingRadius + dp(28)) return new int[]{ 0, -1 };
            float baseAngle = sideMode ? 90f : 180f;
            double deg = Math.toDegrees(Math.atan2(dy, dx));
            if (deg < 0) deg += 360.0;
            double rel = deg - baseAngle;
            if (rel < -180.0) rel += 360.0;
            if (rel > 180.0) rel -= 360.0;
            if (rel < -16.0 || rel > 196.0) return new int[]{ 0, -1 };

            if (outerOpen && outerOpenProgress > 0.2f && dist >= ringRadius + dp(22)) {
                int best = -1;
                double bestDiff = 20.0;
                for (int i = 0; i < outerRelDeg.length; i++) {
                    double diff = Math.abs(rel - outerRelDeg[i]);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        best = i;
                    }
                }
                return new int[]{ best >= 0 ? 2 : 0, best };
            }

            int best = -1;
            double bestDiff = 28.0;
            for (int i = 0; i < innerRelDeg.length; i++) {
                double diff = Math.abs(rel - innerRelDeg[i]);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = i;
                }
            }
            return new int[]{ best >= 0 ? 1 : 0, best };
        }

        boolean handleOrbTouch(View orbView, MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                if (orbView.getParent() != null) orbView.getParent().requestDisallowInterceptTouchEvent(true);
                wakeFabOpacity();
                orbDownMs = SystemClock.uptimeMillis();
                orbDownRawX = ev.getRawX();
                orbDownRawY = ev.getRawY();
                if (open && lockedOpen) {
                    close(true);
                    return true;
                }
                openAtOrb(orbView);
                triggerTaptic(HAPTIC_OPEN, orbView);
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                int[] ovLoc = new int[2];
                this.getLocationOnScreen(ovLoc);
                float lx = ev.getRawX() - ovLoc[0];
                float ly = ev.getRawY() - ovLoc[1];
                int subHit = hitTestSubTray(lx, ly);
                if (subHit >= 0) {
                    if (subHit != hoveredSubIdx || hoveredRing != subParentRing || hoveredIdx != subParentIdx) {
                        hoveredSubIdx = subHit;
                        hoveredRing = subParentRing;
                        hoveredIdx = subParentIdx;
                        triggerTaptic(HAPTIC_TICK, orbView);
                        invalidate();
                    }
                    return true;
                }
                if (isPointHeadingToSubTray(lx, ly)) {
                    if (hoveredSubIdx != -1) {
                        hoveredSubIdx = -1;
                        invalidate();
                    }
                    return true;
                }
                int[] hit = hitTestBothRings(lx, ly, true);
                int nextRing = hit[0], nextIdx = hit[1];
                if (nextRing != hoveredRing || nextIdx != hoveredIdx || hoveredSubIdx != -1) {
                    hoveredSubIdx = -1;
                    hoveredRing = nextRing;
                    hoveredIdx = nextIdx;
                    if (hasSubOptions(nextRing, nextIdx)) {
                        openSubMenu(nextRing, nextIdx);
                    } else if (subParentRing != 0) {
                        closeSubMenu();
                    }
                    if (nextIdx >= 0) {
                        triggerTaptic(HAPTIC_TICK, orbView);
                    }
                    invalidate();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                long dur = SystemClock.uptimeMillis() - orbDownMs;
                float moveDist = (float) Math.hypot(ev.getRawX() - orbDownRawX, ev.getRawY() - orbDownRawY);
                if (act == MotionEvent.ACTION_UP && subParentRing != 0 && hoveredSubIdx >= 0) {
                    int pr = subParentRing, pi = subParentIdx, si = hoveredSubIdx;
                    triggerTaptic(HAPTIC_CONFIRM, orbView);
                    close(true);
                    executeSubOption(pr, pi, si);
                } else if (act == MotionEvent.ACTION_UP && hasSubOptions(hoveredRing, hoveredIdx)) {
                    openSubMenu(hoveredRing, hoveredIdx);
                    lockedOpen = true;
                    setClickable(true);
                    triggerTaptic(HAPTIC_TICK, orbView);
                    invalidate();
                } else if (act == MotionEvent.ACTION_UP && hoveredRing == 2 && hoveredIdx >= 0) {
                    int chosen = hoveredIdx;
                    triggerTaptic(HAPTIC_CONFIRM, orbView);
                    close(true);
                    executeOuterItem(chosen);
                } else if (act == MotionEvent.ACTION_UP && hoveredRing == 1 && hoveredIdx >= 0) {
                    int chosen = hoveredIdx;
                    triggerTaptic(HAPTIC_CONFIRM, orbView);
                    close(true);
                    executeItem(chosen);
                } else if (act == MotionEvent.ACTION_UP && dur < 260L && moveDist < dp(14)) {
                    lockedOpen = true;
                    setClickable(true);
                    invalidate();
                } else {
                    close(true);
                }
                return true;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!open || !lockedOpen) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_CANCEL) {
                close(true);
                return true;
            }
            float lx = ev.getX();
            float ly = ev.getY();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                int subHit = hitTestSubTray(lx, ly);
                if (subHit >= 0) {
                    if (subHit != hoveredSubIdx) {
                        hoveredSubIdx = subHit;
                        hoveredRing = subParentRing;
                        hoveredIdx = subParentIdx;
                        triggerTaptic(HAPTIC_TICK, this);
                        invalidate();
                    }
                    return true;
                }
                int[] hit = hitTestBothRings(lx, ly, true);
                if (hit[0] != hoveredRing || hit[1] != hoveredIdx || hoveredSubIdx != -1) {
                    hoveredSubIdx = -1;
                    hoveredRing = hit[0];
                    hoveredIdx = hit[1];
                    if (hasSubOptions(hoveredRing, hoveredIdx)) {
                        openSubMenu(hoveredRing, hoveredIdx);
                    } else if (subParentRing != 0 && hoveredIdx >= 0) {
                        closeSubMenu();
                    }
                    if (hoveredIdx >= 0) {
                        triggerTaptic(HAPTIC_TICK, this);
                    }
                    invalidate();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                int subHit = hitTestSubTray(lx, ly);
                if (subHit >= 0 && subParentRing != 0) {
                    int pr = subParentRing, pi = subParentIdx;
                    triggerTaptic(HAPTIC_CONFIRM, this);
                    close(true);
                    executeSubOption(pr, pi, subHit);
                    return true;
                }
                int[] hit = hitTestBothRings(lx, ly, true);
                int r = hit[0], idx = hit[1];
                if (hasSubOptions(r, idx)) {
                    hoveredRing = r;
                    hoveredIdx = idx;
                    hoveredSubIdx = -1;
                    openSubMenu(r, idx);
                    triggerTaptic(HAPTIC_TICK, this);
                    invalidate();
                    return true;
                }
                close(true);
                if (r == 2 && idx >= 0) {
                    triggerTaptic(HAPTIC_CONFIRM, this);
                    executeOuterItem(idx);
                } else if (r == 1 && idx >= 0) {
                    triggerTaptic(HAPTIC_CONFIRM, this);
                    executeItem(idx);
                }
                return true;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float p = Math.max(0f, openProgress);
            if (p <= 0.01f) return;
            float clampedP = Math.min(1f, p);

            scrimPaint.setColor(Color.argb(Math.round(92f * clampedP), 4, 5, 8));
            canvas.drawRect(0f, 0f, getWidth(), getHeight(), scrimPaint);

            float baseAngle = sideMode ? 90f : 180f;
            float r = ringRadius * (0.45f + 0.55f * p);
            float bandW = dp(46) * clampedP;
            bandRect.set(centerX - r, centerY - r, centerX + r, centerY + r);

            arcBgPaint.setStrokeWidth(bandW);
            arcBgPaint.setColor(Color.argb(Math.round(224f * clampedP), 16, 18, 26));
            canvas.drawArc(bandRect, baseAngle, 180f, false, arcBgPaint);

            float rOut = r + bandW * 0.5f;
            float rIn = Math.max(1f, r - bandW * 0.5f);
            outerArcRect.set(centerX - rOut, centerY - rOut, centerX + rOut, centerY + rOut);
            innerArcRect.set(centerX - rIn, centerY - rIn, centerX + rIn, centerY + rIn);
            arcStrokePaint.setColor(Color.argb(Math.round(26f * clampedP), 255, 255, 255));
            canvas.drawArc(outerArcRect, baseAngle, 180f, false, arcStrokePaint);
            canvas.drawArc(innerArcRect, baseAngle, 180f, false, arcStrokePaint);
            for (int i = 0; i < innerRelDeg.length - 1; i++) {
                double midRad = Math.toRadians(baseAngle + (innerRelDeg[i] + innerRelDeg[i + 1]) * 0.5f);
                float d0 = r - bandW * 0.24f;
                float d1 = r + bandW * 0.24f;
                arcStrokePaint.setColor(Color.argb(Math.round(22f * clampedP), 255, 255, 255));
                canvas.drawLine(
                        centerX + (float) Math.cos(midRad) * d0,
                        centerY + (float) Math.sin(midRad) * d0,
                        centerX + (float) Math.cos(midRad) * d1,
                        centerY + (float) Math.sin(midRad) * d1,
                        arcStrokePaint);
            }

            float op = Math.max(0f, outerOpenProgress);
            float clampedOp = Math.min(1f, op);
            float r2 = outerRingRadius * (0.68f + 0.32f * op);
            float bandW2 = dp(46) * clampedOp;
            float r2Out = r2 + bandW2 * 0.5f;
            if (clampedOp > 0.01f) {
                bandRect2.set(centerX - r2, centerY - r2, centerX + r2, centerY + r2);
                arcBgPaint.setStrokeWidth(bandW2);
                arcBgPaint.setColor(Color.argb(Math.round(216f * clampedOp), 12, 14, 21));
                canvas.drawArc(bandRect2, baseAngle, 180f, false, arcBgPaint);

                float r2In = Math.max(1f, r2 - bandW2 * 0.5f);
                outerArcRect2.set(centerX - r2Out, centerY - r2Out, centerX + r2Out, centerY + r2Out);
                innerArcRect2.set(centerX - r2In, centerY - r2In, centerX + r2In, centerY + r2In);
                arcStrokePaint.setColor(Color.argb(Math.round(26f * clampedOp), 255, 255, 255));
                canvas.drawArc(outerArcRect2, baseAngle, 180f, false, arcStrokePaint);
                canvas.drawArc(innerArcRect2, baseAngle, 180f, false, arcStrokePaint);
                for (int i = 0; i < outerRelDeg.length - 1; i++) {
                    double midRad = Math.toRadians(baseAngle + (outerRelDeg[i] + outerRelDeg[i + 1]) * 0.5f);
                    float d0 = r2 - bandW2 * 0.24f;
                    float d1 = r2 + bandW2 * 0.24f;
                    arcStrokePaint.setColor(Color.argb(Math.round(22f * clampedOp), 255, 255, 255));
                    canvas.drawLine(
                            centerX + (float) Math.cos(midRad) * d0,
                            centerY + (float) Math.sin(midRad) * d0,
                            centerX + (float) Math.cos(midRad) * d1,
                            centerY + (float) Math.sin(midRad) * d1,
                            arcStrokePaint);
                }
            }

            boolean needMoreFrames = false;
            int baseBubR = dp(18);
            for (int i = 0; i < innerRelDeg.length; i++) {
                boolean hov = (hoveredRing == 1 && i == hoveredIdx);
                boolean tog = isItemToggled(i);
                float targetScale = hov ? 1.15f : 1.0f;
                itemScales[i] += (targetScale - itemScales[i]) * 0.34f;
                if (Math.abs(targetScale - itemScales[i]) > 0.01f) needMoreFrames = true;

                double rad = Math.toRadians(baseAngle + innerRelDeg[i]);
                float bx = centerX + (float) Math.cos(rad) * r;
                float by = centerY + (float) Math.sin(rad) * r;
                float br = baseBubR * itemScales[i] * clampedP;

                if (hov) {
                    bubblePaint.setColor(Color.argb(Math.round(36f * clampedP), 255, 255, 255));
                    canvas.drawCircle(bx, by, br, bubblePaint);
                    if (!hasSubOptions(1, i)) {
                        subDotPaint.setColor(Color.argb(Math.round(210f * clampedP), 229, 9, 20));
                        canvas.drawCircle(bx, by + dp(14), dp(2), subDotPaint);
                    }
                } else if (tog) {
                    subDotPaint.setColor(Color.argb(Math.round(210f * clampedP), 255, 82, 91));
                    canvas.drawCircle(bx, by + dp(14), dp(2), subDotPaint);
                }

                int icoCol = hov ? Color.WHITE : (tog ? Color.parseColor("#FF525B") : Color.parseColor("#A8AEBC"));
                int icoSz = Math.round(dp(18) * itemScales[i]);
                Drawable ico = TalqaTheme.icon(RemotePcActivity.this, itemIcon(i), Math.round(18 * itemScales[i]), icoCol);
                int half = icoSz / 2;
                ico.setAlpha(Math.round(255f * clampedP));
                ico.setBounds(Math.round(bx) - half, Math.round(by) - half, Math.round(bx) + half, Math.round(by) + half);
                ico.draw(canvas);

                if (hasSubOptions(1, i)) {
                    subDotPaint.setColor(Color.argb(Math.round((hov ? 225f : 125f) * clampedP), 255, 255, 255));
                    float dyDots = by + (hov ? br - dp(4) : dp(15));
                    for (int d = -1; d <= 1; d++) {
                        canvas.drawCircle(bx + d * dp(4), dyDots, Math.max(1.2f, dp(1)), subDotPaint);
                    }
                }
            }

            if (clampedOp > 0.01f) {
                int outBubR = dp(17);
                for (int i = 0; i < outerRelDeg.length; i++) {
                    boolean hov = (hoveredRing == 2 && i == hoveredIdx);
                    boolean tog = isOuterItemToggled(i);
                    float targetScale = hov ? 1.15f : 1.0f;
                    outerScales[i] += (targetScale - outerScales[i]) * 0.34f;
                    if (Math.abs(targetScale - outerScales[i]) > 0.01f) needMoreFrames = true;

                    double rad = Math.toRadians(baseAngle + outerRelDeg[i]);
                    float bx = centerX + (float) Math.cos(rad) * r2;
                    float by = centerY + (float) Math.sin(rad) * r2;
                    float br = outBubR * outerScales[i] * clampedOp;

                    if (hov) {
                        bubblePaint.setColor(Color.argb(Math.round(36f * clampedOp), 255, 255, 255));
                        canvas.drawCircle(bx, by, br, bubblePaint);
                        if (!hasSubOptions(2, i)) {
                            subDotPaint.setColor(Color.argb(Math.round(210f * clampedOp), 229, 9, 20));
                            canvas.drawCircle(bx, by + dp(13), dp(2), subDotPaint);
                        }
                    } else if (tog) {
                        subDotPaint.setColor(Color.argb(Math.round(210f * clampedOp), 255, 82, 91));
                        canvas.drawCircle(bx, by + dp(13), dp(2), subDotPaint);
                    }

                    int icoCol = hov ? Color.WHITE : (tog ? Color.parseColor("#FF525B") : Color.parseColor("#A8AEBC"));
                    int icoSz = Math.round(dp(17) * outerScales[i]);
                    Drawable ico = TalqaTheme.icon(RemotePcActivity.this, outerItemIcon(i), Math.round(17 * outerScales[i]), icoCol);
                    int half = icoSz / 2;
                    ico.setAlpha(Math.round(255f * clampedOp));
                    ico.setBounds(Math.round(bx) - half, Math.round(by) - half, Math.round(bx) + half, Math.round(by) + half);
                    ico.draw(canvas);

                    if (hasSubOptions(2, i)) {
                        subDotPaint.setColor(Color.argb(Math.round((hov ? 225f : 125f) * clampedOp), 255, 255, 255));
                        float dyDots = by + (hov ? br - dp(4) : dp(14));
                        for (int d = -1; d <= 1; d++) {
                            canvas.drawCircle(bx + d * dp(4), dyDots, Math.max(1.2f, dp(1)), subDotPaint);
                        }
                    }
                }
            }

            float sp = Math.max(0f, subProgress);
            float clampedSp = Math.min(1f, sp);
            if (subParentRing != 0 && subParentIdx >= 0 && sp > 0.02f) {
                computeSubMenuRects();
                float slideY = (1f - sp) * dp(12);
                float animScale = 0.86f + 0.14f * sp;
                canvas.save();
                canvas.translate(subTrayRect.centerX(), subTrayRect.centerY() + slideY);
                canvas.scale(animScale, animScale);
                canvas.translate(-subTrayRect.centerX(), -subTrayRect.centerY());

                subTrayShadowRect.set(subTrayRect.left, subTrayRect.top + dp(4), subTrayRect.right, subTrayRect.bottom + dp(6));
                pillBgPaint.setColor(Color.argb(Math.round(135f * clampedSp), 0, 0, 0));
                canvas.drawRoundRect(subTrayShadowRect, dp(22), dp(22), pillBgPaint);

                subTrayPaint.setColor(Color.argb(Math.round(238f * clampedSp), 18, 20, 29));
                canvas.drawRoundRect(subTrayRect, dp(22), dp(22), subTrayPaint);
                subTrayStrokePaint.setColor(Color.argb(Math.round(32f * clampedSp), 255, 255, 255));
                canvas.drawRoundRect(subTrayRect, dp(22), dp(22), subTrayStrokePaint);

                for (int d = 0; d < 2; d++) {
                    if (hoveredSubIdx == d || hoveredSubIdx == d + 1) continue;
                    float dx = (subItemRects[d].right + subItemRects[d + 1].left) * 0.5f;
                    subTrayStrokePaint.setColor(Color.argb(Math.round(26f * clampedSp), 255, 255, 255));
                    canvas.drawLine(dx, subTrayRect.top + dp(16), dx, subTrayRect.bottom - dp(16), subTrayStrokePaint);
                }

                int activeSub = activeSubOptionIdx(subParentRing, subParentIdx);
                Paint.FontMetrics sfm = subTextPaint.getFontMetrics();
                for (int i = 0; i < 3; i++) {
                    boolean hov = (i == hoveredSubIdx);
                    boolean act = (i == activeSub);
                    float targetScale = hov ? 1.04f : 1.0f;
                    subScales[i] += (targetScale - subScales[i]) * 0.36f;
                    if (Math.abs(targetScale - subScales[i]) > 0.01f) needMoreFrames = true;

                    RectF sr = subItemRects[i];
                    canvas.save();
                    canvas.scale(subScales[i], subScales[i], sr.centerX(), sr.centerY());
                    if (hov) {
                        subPillPaint.setColor(Color.argb(Math.round(42f * clampedSp), 255, 255, 255));
                        canvas.drawRoundRect(sr, dp(15), dp(15), subPillPaint);
                    }
                    if (hov || act) {
                        subDotPaint.setColor(Color.argb(Math.round(215f * clampedSp), 229, 9, 20));
                        canvas.drawCircle(sr.centerX(), sr.bottom - dp(3), dp(2), subDotPaint);
                    }

                    int sCol = hov ? Color.WHITE : (act ? Color.parseColor("#FF525B") : Color.parseColor("#B8BDC9"));
                    int tCol = hov ? Color.WHITE : (act ? Color.parseColor("#FF525B") : Color.parseColor("#9DA3B0"));
                    int icoSz = dp(17);
                    Drawable sIco = TalqaTheme.icon(RemotePcActivity.this, subOptionIcon(subParentRing, subParentIdx, i), 17, sCol);
                    int sHalf = icoSz / 2;
                    int icx = Math.round(sr.centerX());
                    int icy = Math.round(sr.top + dp(17));
                    sIco.setAlpha(Math.round(255f * clampedSp));
                    sIco.setBounds(icx - sHalf, icy - sHalf, icx + sHalf, icy + sHalf);
                    sIco.draw(canvas);

                    subTextPaint.setColor(tCol);
                    subTextPaint.setAlpha(Math.round(255f * clampedSp));
                    float sty = sr.bottom - dp(12) - (sfm.ascent + sfm.descent) * 0.5f;
                    canvas.drawText(subOptionLabel(subParentRing, subParentIdx, i), sr.centerX(), sty, subTextPaint);
                    canvas.restore();
                }
                canvas.restore();
            }

            String lbl;
            boolean anyHovered = (hoveredRing == 1 && hoveredIdx >= 0) || (hoveredRing == 2 && hoveredIdx >= 0);
            if (subParentRing != 0 && hoveredSubIdx >= 0) lbl = subOptionLabel(subParentRing, subParentIdx, hoveredSubIdx);
            else if (hoveredRing == 2 && hoveredIdx >= 0) lbl = outerItemLabel(hoveredIdx);
            else if (hoveredRing == 1 && hoveredIdx >= 0) lbl = itemLabel(hoveredIdx);
            else lbl = t("Slide to pick", "\u0627\u0633\u062d\u0628 \u0644\u0644\u0627\u062e\u062a\u064a\u0627\u0631");

            float tw = pillTextPaint.measureText(lbl);
            float pw = tw + dp(24);
            float ph = dp(30);
            float activeOutEdge = clampedOp > 0.01f ? Math.max(rOut, r2Out) : rOut;
            float px, py;
            if (sideMode) {
                px = Math.max(dp(12), Math.min(getWidth() - pw - dp(12), centerX - activeOutEdge * 0.65f - pw * 0.5f));
                py = dp(14);
            } else {
                float topLimit = (subParentRing != 0 && sp > 0.05f) ? (subTrayRect.top - dp(8) - ph) : (centerY - activeOutEdge - dp(12) - ph);
                py = Math.max(dp(12), topLimit);
                px = Math.max(dp(12), Math.min(getWidth() - pw - dp(12), centerX - pw * 0.5f));
            }
            labelRect.set(px, py, px + pw, py + ph);
            pillBgPaint.setColor(anyHovered
                    ? Color.argb(Math.round(236f * clampedP), 26, 29, 40)
                    : Color.argb(Math.round(210f * clampedP), 18, 20, 28));
            canvas.drawRoundRect(labelRect, ph * 0.5f, ph * 0.5f, pillBgPaint);
            subTrayStrokePaint.setColor(Color.argb(Math.round(34f * clampedP), 255, 255, 255));
            canvas.drawRoundRect(labelRect, ph * 0.5f, ph * 0.5f, subTrayStrokePaint);
            pillTextPaint.setAlpha(Math.round(255f * clampedP));
            Paint.FontMetrics fm = pillTextPaint.getFontMetrics();
            float textY = py + ph * 0.5f - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(lbl, px + pw * 0.5f, textY, pillTextPaint);

            if (needMoreFrames) postInvalidateOnAnimation();
        }
    }

    // ==================== PERSISTENT FLOATING 3D SCROLL-WHEEL BAR ====================
    private class ScrollWheelBarView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ridgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private final RectF closeRect = new RectF();
        private final RectF thumbRect = new RectF();

        private boolean open = false;
        private boolean draggingPos = false;
        private boolean gestureDecided = false;
        private float downX = 0f, downY = 0f, downRawX = 0f, downRawY = 0f;
        private float startTx = 0f, startTy = 0f;
        private float lastY = 0f, accY = 0f, hapticAcc = 0f, wheelPhase = 0f, vel = 0f;
        private long lastSendTs = 0L;

        private final Runnable inertiaTask = new Runnable() {
            @Override public void run() {
                if (!open || Math.abs(vel) < 18f || !alive) {
                    vel = 0f;
                    return;
                }
                int d = Math.max(-110, Math.min(110, Math.round(vel)));
                vel *= 0.56f;
                wheelPhase += d * 0.25f;
                notifyUserActivity();
                sendCoalescedScroll(d);
                invalidate();
                postDelayed(this, 20L);
            }
        };

        ScrollWheelBarView(Context ctx) {
            super(ctx);
            bgPaint.setStyle(Paint.Style.FILL);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(Math.max(1f, dp(1)));
            ridgePaint.setStyle(Paint.Style.STROKE);
            ridgePaint.setStrokeWidth(dp(2));
            ridgePaint.setStrokeCap(Paint.Cap.ROUND);
            thumbPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setColor(Color.parseColor("#E50914"));
        }

        boolean isOpen() { return open; }

        void toggle() {
            if (open) close();
            else show();
        }

        void show() {
            removeCallbacks(inertiaTask);
            open = true;
            vel = 0f;
            accY = 0f;
            hapticAcc = 0f;
            setVisibility(View.VISIBLE);
            post(new Runnable() {
                @Override public void run() { clampCurrentPosition(); }
            });
            setAlpha(0f);
            setScaleX(0.85f);
            setScaleY(0.85f);
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200L)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(1.18f)).start();
        }

        void close() {
            removeCallbacks(inertiaTask);
            if (!open && getVisibility() != View.VISIBLE) return;
            open = false;
            vel = 0f;
            animate().alpha(0f).scaleX(0.88f).scaleY(0.88f).setDuration(140L)
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            if (!open) setVisibility(View.GONE);
                        }
                    }).start();
        }

        void restoreSavedPosition() {
            SharedPreferences sp = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            setTranslationX(sp.getFloat("scroll_bar_tx", 0f));
            setTranslationY(sp.getFloat("scroll_bar_ty", 0f));
        }

        void clampCurrentPosition() {
            View parent = (View) getParent();
            if (parent != null && parent.getWidth() > 0 && parent.getHeight() > 0 && getWidth() > 0 && getHeight() > 0) {
                float minTx = -getLeft() + dp(4);
                float maxTx = (parent.getWidth() - dp(4)) - getRight();
                float minTy = -getTop() + dp(4);
                float maxTy = (parent.getHeight() - dp(4)) - getBottom();
                float cx = Math.max(minTx, Math.min(maxTx, getTranslationX()));
                float cy = Math.max(minTy, Math.min(maxTy, getTranslationY()));
                setTranslationX(cx);
                setTranslationY(cy);
            }
        }

        private void saveAndClampPosition() {
            clampCurrentPosition();
            getSharedPreferences("talqa_phone", MODE_PRIVATE).edit()
                    .putFloat("scroll_bar_tx", getTranslationX())
                    .putFloat("scroll_bar_ty", getTranslationY())
                    .apply();
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!open) return false;
            int act = ev.getActionMasked();
            float x = ev.getX(), y = ev.getY();
            if (act == MotionEvent.ACTION_DOWN) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                removeCallbacks(inertiaTask);
                vel = 0f;
                if (closeRect.contains(x, y)) {
                    triggerTaptic(HAPTIC_CONFIRM, this);
                    close();
                    return true;
                }
                downX = x;
                downY = y;
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                startTx = getTranslationX();
                startTy = getTranslationY();
                draggingPos = (y >= getHeight() - dp(32));
                gestureDecided = draggingPos;
                lastY = y;
                accY = 0f;
                hapticAcc = 0f;
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (!gestureDecided) {
                    float dx0 = Math.abs(ev.getRawX() - downRawX);
                    float dy0 = Math.abs(ev.getRawY() - downRawY);
                    if (dx0 > dp(8) && dx0 > dy0 * 1.15f) {
                        draggingPos = true;
                        gestureDecided = true;
                        triggerTaptic(HAPTIC_TICK, this);
                    } else if (dy0 > dp(8)) {
                        draggingPos = false;
                        gestureDecided = true;
                    }
                }
                if (draggingPos) {
                    float nx = startTx + (ev.getRawX() - downRawX);
                    float ny = startTy + (ev.getRawY() - downRawY);
                    View parent = (View) getParent();
                    if (parent != null && parent.getWidth() > 0 && parent.getHeight() > 0 && getWidth() > 0 && getHeight() > 0) {
                        float minTx = -getLeft() + dp(4);
                        float maxTx = (parent.getWidth() - dp(4)) - getRight();
                        float minTy = -getTop() + dp(4);
                        float maxTy = (parent.getHeight() - dp(4)) - getBottom();
                        nx = Math.max(minTx, Math.min(maxTx, nx));
                        ny = Math.max(minTy, Math.min(maxTy, ny));
                    }
                    setTranslationX(nx);
                    setTranslationY(ny);
                    return true;
                }
                float dy = y - lastY;
                lastY = y;
                wheelPhase += dy * 0.65f;
                accY += dy;
                hapticAcc += Math.abs(dy);
                if (hapticAcc >= dp(18)) {
                    hapticAcc = 0f;
                    triggerTaptic(HAPTIC_TICK, this);
                }
                float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
                vel = vel * 0.5f + (dy / dens) * 5.2f * 0.5f;
                long now = SystemClock.uptimeMillis();
                if (now - lastSendTs >= 16L) {
                    int dv = Math.round((accY / dens) * 5.2f);
                    if (Math.abs(dv) >= 12) {
                        dv = Math.max(-180, Math.min(180, dv));
                        accY -= (dv / 5.2f) * dens;
                        lastSendTs = now;
                        notifyUserActivity();
                        sendCoalescedScroll(dv);
                    }
                }
                invalidate();
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (draggingPos) {
                    draggingPos = false;
                    saveAndClampPosition();
                    return true;
                }
                if (Math.abs(vel) >= 18f) {
                    vel = Math.max(-110f, Math.min(110f, vel));
                    postDelayed(inertiaTask, 20L);
                }
                return true;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float pad = dp(2);
            barRect.set(pad, pad, w - pad, h - pad);
            closeRect.set(0f, 0f, w, dp(34));

            bgPaint.setShader(new android.graphics.LinearGradient(
                    0f, barRect.top, 0f, barRect.bottom,
                    Color.parseColor("#88161922"), Color.parseColor("#960E1017"),
                    android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(barRect, barRect.width() * 0.5f, barRect.width() * 0.5f, bgPaint);
            bgPaint.setShader(null);

            borderPaint.setColor(Color.parseColor("#33FFFFFF"));
            canvas.drawRoundRect(barRect, barRect.width() * 0.5f, barRect.width() * 0.5f, borderPaint);

            float step = dp(11);
            float off = ((wheelPhase % step) + step) % step;
            float trackTop = barRect.top + dp(34);
            float trackBot = barRect.bottom - dp(26);
            for (float ry = trackTop + off; ry <= trackBot; ry += step) {
                float distMid = Math.abs(ry - (trackTop + trackBot) * 0.5f) / Math.max(1f, (trackBot - trackTop) * 0.5f);
                int alpha = Math.round((1f - 0.65f * distMid) * 145f);
                ridgePaint.setColor(Color.argb(alpha, 215, 220, 232));
                canvas.drawLine(barRect.left + dp(9), ry, barRect.right - dp(9), ry, ridgePaint);
            }

            float midY = (trackTop + trackBot) * 0.5f;
            thumbRect.set(barRect.left + dp(6), midY - dp(3), barRect.right - dp(6), midY + dp(3));
            canvas.drawRoundRect(thumbRect, dp(3), dp(3), thumbPaint);

            Drawable closeIco = TalqaTheme.icon(RemotePcActivity.this, "close", 13, Color.WHITE);
            int cx = Math.round(w * 0.5f), cyClose = Math.round(barRect.top + dp(16));
            closeIco.setAlpha(205);
            closeIco.setBounds(cx - dp(6), cyClose - dp(6), cx + dp(6), cyClose + dp(6));
            closeIco.draw(canvas);

            Drawable moveIco = TalqaTheme.icon(RemotePcActivity.this, "down", 12, Color.parseColor("#9CA3AF"));
            int cyDown = Math.round(barRect.bottom - dp(13));
            moveIco.setAlpha(185);
            moveIco.setBounds(cx - dp(6), cyDown - dp(6), cx + dp(6), cyDown + dp(6));
            moveIco.draw(canvas);
        }
    }

    // ==================== iOS SPRING OPEN-APPLICATIONS DOCK (BOTTOM-LEFT GREEN PILL) ====================
    private class OpenAppsStackOverlayView extends View {
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tileBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tileStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activeDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconBmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final RectF shadowRect = new RectF();
        private final RectF tileRect = new RectF();
        private final RectF glossRect = new RectF();
        private final RectF pillRect = new RectF();
        private final Rect iconDstRect = new Rect();

        private final java.util.List<TalqaHubData.PcWindow> stackWins = new java.util.ArrayList<TalqaHubData.PcWindow>();
        private float[] itemScales = new float[10];
        private boolean open = false;
        private boolean lockedOpen = false;
        private boolean topRightMode = false;
        private float openProgress = 0f;
        private ValueAnimator openAnim;
        private float anchorX = 0f, anchorBottomY = 0f;
        private float anchorRightX = 0f, anchorTopY = 0f;
        private int hoveredIdx = -1; // 0..stackWins.size()-1 = app, stackWins.size() = Menu
        private long pillDownMs = 0L;
        private float pillDownRawX = 0f, pillDownRawY = 0f;

        OpenAppsStackOverlayView(Context ctx) {
            super(ctx);
            scrimPaint.setStyle(Paint.Style.FILL);
            tileBgPaint.setStyle(Paint.Style.FILL);
            tileStrokePaint.setStyle(Paint.Style.STROKE);
            pillBgPaint.setStyle(Paint.Style.FILL);
            labelPaint.setColor(Color.WHITE);
            labelPaint.setTextSize(dp(12));
            labelPaint.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
            activeDotPaint.setStyle(Paint.Style.FILL);
            activeDotPaint.setColor(Color.parseColor("#22C55E"));
            for (int i = 0; i < itemScales.length; i++) itemScales[i] = 1f;
        }

        boolean isOpen() { return open; }

        void openAtPill(View pillView) {
            int[] pLoc = new int[2];
            int[] ovLoc = new int[2];
            pillView.getLocationOnScreen(pLoc);
            this.getLocationOnScreen(ovLoc);
            topRightMode = isLandscape;
            anchorX = (pLoc[0] - ovLoc[0]) + dp(6);
            anchorBottomY = (pLoc[1] - ovLoc[1]) - dp(10);
            anchorRightX = (pLoc[0] - ovLoc[0]) + pillView.getWidth() - dp(4);
            anchorTopY = (pLoc[1] - ovLoc[1]) + pillView.getHeight() + dp(8);

            stackWins.clear();
            java.util.List<TalqaHubData.PcWindow> snap = cachedOpenWindows;
            if (snap != null) {
                int count = Math.min(snap.size(), 8);
                for (int i = 0; i < count; i++) stackWins.add(snap.get(i));
            }
            for (int i = 0; i < itemScales.length; i++) itemScales[i] = 1f;
            hoveredIdx = -1;
            lockedOpen = false;
            setClickable(false);
            open = true;
            setVisibility(View.VISIBLE);

            if (openAnim != null) openAnim.cancel();
            openAnim = ValueAnimator.ofFloat(openProgress, 1f);
            openAnim.setDuration(230L);
            openAnim.setInterpolator(new android.view.animation.OvershootInterpolator(1.2f));
            openAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    openProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            openAnim.start();

            infoExec.execute(new Runnable() {
                @Override public void run() {
                    final java.util.List<TalqaHubData.PcWindow> fresh = TalqaHubData.fetchPcWindows(RemotePcActivity.this);
                    if (!alive || fresh == null) return;
                    cachedOpenWindows = new java.util.ArrayList<TalqaHubData.PcWindow>(fresh);
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!open) return;
                            stackWins.clear();
                            int count = Math.min(fresh.size(), 8);
                            for (int i = 0; i < count; i++) stackWins.add(fresh.get(i));
                            invalidate();
                        }
                    });
                    int count = Math.min(fresh.size(), 8);
                    for (int i = 0; i < count; i++) {
                        final TalqaHubData.PcWindow pw = fresh.get(i);
                        final String ck = (pw.proc != null ? pw.proc : "") + "#" + pw.pid;
                        if (!winIconCache.containsKey(ck)) {
                            final Bitmap bmp = TalqaHubData.fetchPcWindowIcon(RemotePcActivity.this, pw.pid, pw.proc);
                            if (bmp != null && alive) {
                                winIconCache.put(ck, bmp);
                                postInvalidate();
                            }
                        }
                    }
                }
            });
        }

        void close(boolean animate) {
            if (!open && getVisibility() != View.VISIBLE) return;
            open = false;
            lockedOpen = false;
            hoveredIdx = -1;
            setClickable(false);
            if (openAnim != null) openAnim.cancel();
            if (!animate) {
                openProgress = 0f;
                setVisibility(View.GONE);
                return;
            }
            openAnim = ValueAnimator.ofFloat(openProgress, 0f);
            openAnim.setDuration(140L);
            openAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            openAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    openProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            openAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    if (!open) setVisibility(View.GONE);
                }
            });
            openAnim.start();
        }

        private int totalSlots() {
            return stackWins.size() + 1; // apps + top Menu pill
        }

        private int hitTestStack(float lx, float ly) {
            int total = totalSlots();
            if (topRightMode) {
                if (lx < anchorRightX - dp(250)) return -1;
                float availH = Math.max(dp(120), getHeight() - anchorTopY - dp(24));
                float slotStep = Math.min(dp(54), Math.max(dp(42), availH / Math.max(1, total)));
                for (int i = 0; i < total; i++) {
                    float cy = anchorTopY + slotStep * 0.5f + i * slotStep;
                    if (Math.abs(ly - cy) <= slotStep * 0.48f) {
                        return i;
                    }
                }
                return -1;
            }
            if (lx > anchorX + dp(245)) return -1;
            float slotStep = dp(58);
            for (int i = 0; i < total; i++) {
                float cy = anchorBottomY - dp(27) - i * slotStep;
                if (Math.abs(ly - cy) <= slotStep * 0.48f) {
                    return i;
                }
            }
            return -1;
        }

        private void executeSlot(int idx) {
            if (idx == stackWins.size()) {
                setTopMenuOpen(true);
                return;
            }
            if (idx >= 0 && idx < stackWins.size()) {
                final TalqaHubData.PcWindow w = stackWins.get(idx);
                infoExec.execute(new Runnable() {
                    @Override public void run() {
                        TalqaHubData.pcWindowAction(RemotePcActivity.this, w.hwnd, "focus");
                        notifyUserActivity();
                        lastFrameHash = "";
                        wakeScreenLoopNow();
                    }
                });
            }
        }

        boolean handlePillTouch(View pillView, MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                if (pillView.getParent() != null) pillView.getParent().requestDisallowInterceptTouchEvent(true);
                pillDownMs = SystemClock.uptimeMillis();
                pillDownRawX = ev.getRawX();
                pillDownRawY = ev.getRawY();
                if (open && lockedOpen) {
                    close(true);
                    return true;
                }
                openAtPill(pillView);
                triggerTaptic(HAPTIC_OPEN, pillView);
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                int[] ovLoc = new int[2];
                this.getLocationOnScreen(ovLoc);
                float lx = ev.getRawX() - ovLoc[0];
                float ly = ev.getRawY() - ovLoc[1];
                int next = hitTestStack(lx, ly);
                if (next != hoveredIdx) {
                    hoveredIdx = next;
                    if (next >= 0) {
                        triggerTaptic(HAPTIC_TICK, pillView);
                    }
                    invalidate();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                long dur = SystemClock.uptimeMillis() - pillDownMs;
                float moveDist = (float) Math.hypot(ev.getRawX() - pillDownRawX, ev.getRawY() - pillDownRawY);
                if (act == MotionEvent.ACTION_UP && hoveredIdx >= 0) {
                    int chosen = hoveredIdx;
                    triggerTaptic(HAPTIC_CONFIRM, pillView);
                    close(true);
                    executeSlot(chosen);
                } else if (act == MotionEvent.ACTION_UP && dur < 260L && moveDist < dp(14)) {
                    lockedOpen = true;
                    setClickable(true);
                    invalidate();
                } else {
                    close(true);
                }
                return true;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!open || !lockedOpen) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_CANCEL) {
                close(true);
                return true;
            }
            float lx = ev.getX();
            float ly = ev.getY();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                int next = hitTestStack(lx, ly);
                if (next != hoveredIdx) {
                    hoveredIdx = next;
                    if (next >= 0) {
                        triggerTaptic(HAPTIC_TICK, this);
                    }
                    invalidate();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                int chosen = hitTestStack(lx, ly);
                close(true);
                if (chosen >= 0) {
                    triggerTaptic(HAPTIC_CONFIRM, this);
                    executeSlot(chosen);
                }
                return true;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float p = Math.max(0f, openProgress);
            if (p <= 0.01f) return;
            float clampedP = Math.min(1f, p);

            scrimPaint.setColor(Color.argb(Math.round(92f * clampedP), 4, 5, 8));
            canvas.drawRect(0f, 0f, getWidth(), getHeight(), scrimPaint);

            boolean needMoreFrames = false;
            int total = totalSlots();
            float slotStep = topRightMode
                    ? Math.min(dp(54), Math.max(dp(42), Math.max(dp(120), getHeight() - anchorTopY - dp(24)) / Math.max(1, total)))
                    : dp(58);
            float tileSz = topRightMode ? Math.min(dp(46), slotStep - dp(6)) : dp(50);
            for (int i = 0; i < total; i++) {
                float delay = i * 0.045f;
                float itemP = Math.max(0f, Math.min(1.18f, (p - delay) / Math.max(0.25f, 1f - delay)));
                float cItemP = Math.min(1f, itemP);
                if (cItemP <= 0.02f) continue;

                boolean hov = (i == hoveredIdx);
                float targetScale = hov ? 1.24f : 1.0f;
                itemScales[i] += (targetScale - itemScales[i]) * 0.34f;
                if (Math.abs(targetScale - itemScales[i]) > 0.01f) needMoreFrames = true;

                float curSz = tileSz * itemScales[i] * cItemP;
                float curY, cx;
                if (topRightMode) {
                    float shiftX = hov ? -dp(10) : 0f;
                    float targetY = anchorTopY + slotStep * 0.5f + i * slotStep;
                    curY = anchorTopY + (targetY - anchorTopY) * itemP;
                    cx = anchorRightX - tileSz * 0.5f + shiftX;
                } else {
                    float shiftX = hov ? dp(10) : 0f;
                    float targetY = anchorBottomY - dp(27) - i * slotStep;
                    curY = anchorBottomY - (anchorBottomY - targetY) * itemP;
                    cx = anchorX + tileSz * 0.5f + shiftX;
                }
                tileRect.set(cx - curSz * 0.5f, curY - curSz * 0.5f, cx + curSz * 0.5f, curY + curSz * 0.5f);

                float corner = dp(15) * itemScales[i];
                // 3D soft layered drop shadow
                shadowRect.set(tileRect.left + dp(1), tileRect.top + dp(3), tileRect.right + dp(1), tileRect.bottom + dp(5));
                shadowPaint.setColor(hov
                        ? Color.argb(Math.round(95f * cItemP), 229, 9, 20)
                        : Color.argb(Math.round(135f * cItemP), 0, 0, 0));
                canvas.drawRoundRect(shadowRect, corner, corner, shadowPaint);

                boolean isMenu = (i == stackWins.size());
                boolean isActiveApp = (!isMenu && stackWins.get(i).active);
                int topCol = hov
                        ? Color.argb(Math.round(248f * cItemP), 255, 45, 58)
                        : Color.argb(Math.round(242f * cItemP), 52, 58, 78);
                int botCol = hov
                        ? Color.argb(Math.round(248f * cItemP), 176, 7, 18)
                        : Color.argb(Math.round(245f * cItemP), 22, 24, 35);
                tileBgPaint.setShader(new android.graphics.LinearGradient(
                        0f, tileRect.top, 0f, tileRect.bottom, topCol, botCol, android.graphics.Shader.TileMode.CLAMP));
                canvas.drawRoundRect(tileRect, corner, corner, tileBgPaint);
                tileBgPaint.setShader(null);

                // Top-half 3D specular gloss highlight
                glossRect.set(tileRect.left + dp(2), tileRect.top + dp(1), tileRect.right - dp(2), tileRect.centerY() + dp(2));
                glossPaint.setShader(new android.graphics.LinearGradient(
                        0f, glossRect.top, 0f, glossRect.bottom,
                        Color.argb(Math.round(54f * cItemP), 255, 255, 255),
                        Color.argb(0, 255, 255, 255),
                        android.graphics.Shader.TileMode.CLAMP));
                canvas.drawRoundRect(glossRect, corner * 0.85f, corner * 0.85f, glossPaint);
                glossPaint.setShader(null);

                tileStrokePaint.setStrokeWidth(hov ? dp(2) : Math.max(1f, dp(1)));
                tileStrokePaint.setColor(hov
                        ? Color.argb(Math.round(220f * cItemP), 255, 255, 255)
                        : (isActiveApp
                                ? Color.argb(Math.round(195f * cItemP), 34, 197, 94)
                                : Color.argb(Math.round(102f * cItemP), 255, 255, 255)));
                canvas.drawRoundRect(tileRect, corner, corner, tileStrokePaint);

                String lbl;
                if (isMenu) {
                    lbl = t("Menu & Settings", "\u0627\u0644\u0642\u0627\u0626\u0645\u0629 \u0648\u0627\u0644\u0625\u0639\u062f\u0627\u062f\u0627\u062a");
                    int icoSz = Math.round(dp(21) * itemScales[i]);
                    Drawable ico = TalqaTheme.icon(RemotePcActivity.this, "sliders", Math.round(21 * itemScales[i]), Color.WHITE);
                    int half = icoSz / 2;
                    ico.setAlpha(Math.round(255f * cItemP));
                    ico.setBounds(Math.round(cx) - half, Math.round(curY) - half, Math.round(cx) + half, Math.round(curY) + half);
                    ico.draw(canvas);
                } else {
                    TalqaHubData.PcWindow w = stackWins.get(i);
                    lbl = cleanWinAppName(w);
                    String ck = (w.proc != null ? w.proc : "") + "#" + w.pid;
                    Bitmap bmp = winIconCache.get(ck);
                    int icoSz = Math.round(dp(32) * itemScales[i]);
                    int half = icoSz / 2;
                    if (bmp != null && !bmp.isRecycled()) {
                        iconDstRect.set(Math.round(cx) - half, Math.round(curY) - half, Math.round(cx) + half, Math.round(curY) + half);
                        iconBmpPaint.setAlpha(Math.round(255f * cItemP));
                        canvas.drawBitmap(bmp, null, iconDstRect, iconBmpPaint);
                    } else {
                        Drawable ico = TalqaTheme.icon(RemotePcActivity.this, "display", Math.round(20 * itemScales[i]), Color.WHITE);
                        int h2 = Math.round(dp(20) * itemScales[i]) / 2;
                        ico.setAlpha(Math.round(255f * cItemP));
                        ico.setBounds(Math.round(cx) - h2, Math.round(curY) - h2, Math.round(cx) + h2, Math.round(curY) + h2);
                        ico.draw(canvas);
                    }
                    if (w.active && !hov) {
                        canvas.drawCircle(tileRect.right - dp(6), tileRect.top + dp(6), dp(4), activeDotPaint);
                    }
                }

                // App name glass pill beside the squircle (left in Landscape top-right, right in Portrait)
                float tw = labelPaint.measureText(lbl);
                float pw = tw + dp(20);
                float ph = dp(28);
                float pl = topRightMode
                        ? Math.max(dp(10), tileRect.left - dp(10) - pw)
                        : (tileRect.right + dp(10));
                float pt = curY - ph * 0.5f;
                pillRect.set(pl, pt, pl + pw, pt + ph);
                pillBgPaint.setColor(hov
                        ? Color.argb(Math.round(240f * cItemP), 229, 9, 20)
                        : Color.argb(Math.round(220f * cItemP), 18, 20, 29));
                canvas.drawRoundRect(pillRect, ph * 0.5f, ph * 0.5f, pillBgPaint);
                labelPaint.setAlpha(Math.round(255f * cItemP));
                Paint.FontMetrics fm = labelPaint.getFontMetrics();
                float ty = curY - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(lbl, pl + dp(10), ty, labelPaint);
            }

            if (needMoreFrames) postInvalidateOnAnimation();
        }
    }

    // ==================== ANYDESK-GRADE INTERACTIVE LIVE PC SCREEN CANVAS ====================
    private class RemoteScreenCanvas extends View {
        private Bitmap frameBmp;
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF baseRect = new RectF();
        private final RectF ringRect = new RectF();
        private float zoom = 1.0f;
        private float panX = 0f, panY = 0f;
        private boolean kbFocused = false;
        private boolean kbPanPending = false;
        private float kbFocusNx = 0.5f, kbFocusNy = 0.5f;
        private float savedZoom = 1.0f, savedPanX = 0f, savedPanY = 0f;
        private float rippleX = -1f, rippleY = -1f;
        private long rippleStartMs = 0L;
        private boolean lpRingActive = false;
        private float lpRingX = -1f, lpRingY = -1f;
        private long lpRingStartMs = 0L;
        private long lastMoveSendTs = 0L;
        private long prevTouchMoveTs = 0L;

        private final ScaleGestureDetector scaleDet;
        private float downX, downY, lastX, lastY;
        private float accRelX = 0f, accRelY = 0f;
        private float twoStartSpan, twoStartY0, twoStartY1, twoStartMidX, twoStartMidY, twoLastMidX, twoLastMidY;
        private float twoAccScroll, twoAccHScroll, twoLastVel;
        private float oneAccScroll = 0f, oneScrollVel = 0f;
        private int oneAxisLock = 0; // 0=undecided, 1=vertical scroll, 2=horizontal pan
        private boolean oneCursorAnchored = false;
        private long lastTapTs = 0L, lastDownTs = 0L, lastScrollSendTs = 0L, twoDownTs = 0L;
        private int maxPointersInGesture = 1;
        private boolean moved, scaling, twoFingerActive, twoFingerScrolling, twoFingerCursorMoved, longPressed;
        private boolean doubleTapArmed = false, dragHoldActive = false, dragDirectMode = false;
        private boolean loupeActive = false, loupeHasFrame = false, loupeCopyInFlight = false, aimTracking = false;
        private float loupeX = 0f, loupeY = 0f, loupeCrossOffX = 0f, loupeCrossOffY = 0f;
        private long lastLoupeCopyMs = 0L;
        private Bitmap loupeBmp = null;
        private final android.graphics.Path loupeClipPath = new android.graphics.Path();
        private final Paint loupeRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint loupeCrossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint loupeShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int activePointerId = MotionEvent.INVALID_POINTER_ID;

        private final Runnable scrollInertiaTask = new Runnable() {
            @Override
            public void run() {
                if (Math.abs(twoLastVel) < 22f || !alive) { twoLastVel = 0f; return; }
                int d = Math.max(-110, Math.min(110, Math.round(twoLastVel)));
                twoLastVel *= 0.52f;
                notifyUserActivity();
                sendCoalescedScroll(d);
                postDelayed(this, 24L);
            }
        };

        private final Runnable doubleTapHoldTask = new Runnable() {
            @Override
            public void run() {
                if (doubleTapArmed && !dragHoldActive && !scaling && !twoFingerActive) {
                    beginActiveDrag(downX, downY);
                }
            }
        };

        private final Runnable longPressTask = new Runnable() {
            @Override
            public void run() {
                lpRingActive = false;
                if (!moved && !scaling && !twoFingerActive && !dragHoldActive) {
                    longPressed = true;
                    float[] norm = viewToNormalized(downX, downY);
                    if (norm != null) {
                        notifyUserActivity();
                        sendInputJson(String.format(Locale.US, "{\"type\":\"tap_abs\",\"x\":%.5f,\"y\":%.5f,\"btn\":\"right\"}", norm[0], norm[1]));
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    }
                }
                invalidate();
            }
        };

        RemoteScreenCanvas(Context ctx) {
            super(ctx);
            scaleDet = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScaleBegin(ScaleGestureDetector d) {
                    if (twoFingerScrolling) return false;
                    removeCallbacks(longPressTask);
                    removeCallbacks(doubleTapHoldTask);
                    lpRingActive = false;
                    return true;
                }
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                    if (twoFingerScrolling) return false;
                    float spanDelta = Math.abs(d.getCurrentSpan() - twoStartSpan);
                    if (!scaling && spanDelta < dp(20)) return false;
                    scaling = true;
                    kbFocused = false;
                    float oldZoom = zoom;
                    float newZoom = Math.max(1.0f, Math.min(5.0f, oldZoom * d.getScaleFactor()));
                    if (newZoom <= 1.02f) {
                        zoom = 1.0f; panX = 0f; panY = 0f;
                    } else if (oldZoom > 0.01f) {
                        float ratio = newZoom / oldZoom;
                        float fx = d.getFocusX() - baseRect.centerX();
                        float fy = d.getFocusY() - baseRect.centerY();
                        panX = fx - (fx - panX) * ratio;
                        panY = fy - (fy - panY) * ratio;
                        zoom = newZoom;
                    }
                    boolean wasZoomed = oldZoom >= 1.22f;
                    boolean nowZoomed = zoom >= 1.22f;
                    if (wasZoomed != nowZoomed) {
                        lastFrameHash = "";
                        sendStreamConfigToWs();
                        notifyUserActivity();
                    }
                    clampPan();
                    invalidate();
                    return true;
                }
            });
        }

        private int effectiveInputMode() {
            return (inputMode == INPUT_TOUCHPAD) ? INPUT_DIRECT : inputMode;
        }

        private void beginActiveDrag(float vx, float vy) {
            if (dragHoldActive) return;
            dragHoldActive = true;
            doubleTapArmed = false;
            removeCallbacks(longPressTask);
            lpRingActive = false;
            notifyUserActivity();
            if (effectiveInputMode() == INPUT_TOUCHPAD) {
                dragDirectMode = false;
                sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
            } else {
                dragDirectMode = true;
                updateLoupeAt(vx, vy);
                float[] norm = viewToNormalized(vx, vy);
                if (norm != null) {
                    sendInputJson(String.format(Locale.US, "{\"type\":\"down_abs\",\"x\":%.5f,\"y\":%.5f,\"btn\":\"left\"}", norm[0], norm[1]));
                } else {
                    sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
                }
            }
            try { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
            invalidate();
        }

        private void endActiveDrag(float vx, float vy) {
            if (!dragHoldActive) return;
            dragHoldActive = false;
            if (dragDirectMode) {
                float[] norm = viewToNormalized(vx, vy);
                if (norm != null) {
                    sendInputJson(String.format(Locale.US, "{\"type\":\"up_abs\",\"x\":%.5f,\"y\":%.5f,\"btn\":\"left\"}", norm[0], norm[1]));
                } else {
                    sendInputJson("{\"type\":\"click\",\"btn\":\"up\"}");
                }
            } else {
                sendInputJson("{\"type\":\"click\",\"btn\":\"up\"}");
            }
            dragDirectMode = false;
            loupeActive = false;
            loupeHasFrame = false;
            if (dragLockActive) {
                dragLockActive = false;
            }
            invalidate();
        }

        void cancelActiveDrag() {
            removeCallbacks(longPressTask);
            removeCallbacks(doubleTapHoldTask);
            lpRingActive = false;
            loupeActive = false;
            loupeHasFrame = false;
            aimTracking = false;
            if (dragHoldActive) {
                dragHoldActive = false;
                dragDirectMode = false;
                sendInputJson("{\"type\":\"click\",\"btn\":\"up\"}");
            }
        }

        boolean isDragOrLoupeActive() {
            return dragHoldActive || loupeActive || aimTracking || loupeAimMode || doubleTapArmed;
        }

        float getCurrentZoom() { return zoom; }
        boolean isKbFocused() { return kbFocused; }

        void focusForKeyboard(float nx, float ny) {
            if (!kbFocused) {
                savedZoom = zoom;
                savedPanX = panX;
                savedPanY = panY;
            }
            kbFocused = true;
            kbPanPending = true;
            kbFocusNx = Math.max(0.05f, Math.min(0.95f, nx));
            kbFocusNy = Math.max(0.05f, Math.min(0.95f, ny));
            lastFrameHash = "";
            notifyUserActivity();
            invalidate();
        }

        void restoreAfterKeyboard() {
            if (!kbFocused) return;
            kbFocused = false;
            kbPanPending = false;
            zoom = savedZoom;
            panX = savedPanX;
            panY = savedPanY;
            lastFrameHash = "";
            invalidate();
        }

        private int videoW = 0, videoH = 0;
        private final Matrix videoMatrix = new Matrix();
        private final RectF videoSrcRect = new RectF();
        private final RectF videoDstRect = new RectF();

        void setFrame(Bitmap bmp) {
            this.frameBmp = bmp;
            invalidate();
        }

        void setVideoSize(int w, int h) {
            boolean changed = (this.videoW != w || this.videoH != h);
            this.videoW = w;
            this.videoH = h;
            if (changed) updateScreenStageLayout();
            updateVideoTransform();
            invalidate();
        }

        void updateVideoTransform() { computeLayoutAndSyncVideo(); }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            computeLayoutAndSyncVideo();
        }

        void resetZoom() {
            boolean wasZoomed = zoom >= 1.22f;
            kbFocused = false;
            zoom = 1.0f; panX = 0f; panY = 0f;
            if (wasZoomed) {
                lastFrameHash = "";
                sendStreamConfigToWs();
                notifyUserActivity();
            }
            invalidate();
        }

        void toggleFillScreen() {
            if (zoom > 1.05f || kbFocused) {
                resetZoom();
                return;
            }
            float bh = baseRect.height();
            float vh = getHeight();
            if (bh > 1f && vh > 1f) {
                zoom = Math.max(1.55f, Math.min(3.2f, (vh * 0.94f) / bh));
                panX = 0f; panY = 0f;
                clampPan();
                lastFrameHash = "";
                sendStreamConfigToWs();
                notifyUserActivity();
                invalidate();
            }
        }

        void setZoomLevel(float targetZoom) {
            if (targetZoom <= 1.05f) {
                resetZoom();
                return;
            }
            kbFocused = false;
            zoom = Math.max(1.0f, Math.min(6.0f, targetZoom));
            panX = 0f; panY = 0f;
            clampPan();
            lastFrameHash = "";
            sendStreamConfigToWs();
            notifyUserActivity();
            invalidate();
        }

        private void clampPan() {
            float vw = getWidth(), vh = getHeight();
            if (kbFocused && vh < vw * 0.45f) {
                float maxY = Math.max(0f, (baseRect.height() - vh) * 0.5f);
                panX = 0f;
                panY = Math.max(-maxY, Math.min(maxY, panY));
                return;
            }
            if (zoom <= 1.01f) { panX = 0f; panY = 0f; return; }
            float scaledW = baseRect.width() * zoom;
            float scaledH = baseRect.height() * zoom;
            float cx0 = baseRect.centerX();
            float cy0 = baseRect.centerY();
            if (scaledW <= vw) {
                panX = (vw * 0.5f) - cx0;
            } else {
                float minPx = vw - scaledW * 0.5f - cx0;
                float maxPx = scaledW * 0.5f - cx0;
                panX = Math.max(minPx, Math.min(maxPx, panX));
            }
            if (scaledH <= vh) {
                if (!isLandscape && !kbFocused) {
                    panY = scaledH * 0.5f - cy0;
                } else {
                    panY = (vh * 0.5f) - cy0;
                }
            } else {
                float minPy = vh - scaledH * 0.5f - cy0;
                float maxPy = scaledH * 0.5f - cy0;
                panY = Math.max(minPy, Math.min(maxPy, panY));
            }
        }

        private void updateLoupeAt(float vx, float vy) {
            loupeActive = true;
            loupeX = vx;
            loupeY = vy;
            float[] norm = viewToNormalized(vx, vy);
            if (norm == null) return;
            if (!h264Active || videoSurfaceView == null || Build.VERSION.SDK_INT < 26 || loupeCopyInFlight) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastLoupeCopyMs < 32L) return;
            int bufW = videoW > 0 ? videoW : videoSurfaceView.getWidth();
            int bufH = videoH > 0 ? videoH : videoSurfaceView.getHeight();
            if (bufW <= 16 || bufH <= 16) return;
            int px = Math.round(norm[0] * bufW);
            int py = Math.round(norm[1] * bufH);
            int half = Math.max(40, Math.min(bufW, bufH) / 14);
            int left = Math.max(0, Math.min(bufW - half * 2, px - half));
            int top = Math.max(0, Math.min(bufH - half * 2, py - half));
            int right = Math.min(bufW, left + half * 2);
            int bot = Math.min(bufH, top + half * 2);
            if (right - left < 8 || bot - top < 8) return;
            float boxHalfW = Math.max(1f, (right - left) * 0.5f);
            float boxHalfH = Math.max(1f, (bot - top) * 0.5f);
            loupeCrossOffX = Math.max(-0.85f, Math.min(0.85f, (px - (left + boxHalfW)) / boxHalfW));
            loupeCrossOffY = Math.max(-0.85f, Math.min(0.85f, (py - (top + boxHalfH)) / boxHalfH));
            if (loupeBmp == null || loupeBmp.isRecycled()) {
                loupeBmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
            }
            loupeCopyInFlight = true;
            lastLoupeCopyMs = now;
            final android.graphics.Rect srcRect = new android.graphics.Rect(left, top, right, bot);
            try {
                android.view.PixelCopy.request(videoSurfaceView, srcRect, loupeBmp, new android.view.PixelCopy.OnPixelCopyFinishedListener() {
                    @Override public void onPixelCopyFinished(int copyResult) {
                        loupeCopyInFlight = false;
                        loupeHasFrame = (copyResult == android.view.PixelCopy.SUCCESS);
                        if (loupeActive) invalidate();
                    }
                }, mainHandler);
            } catch (Throwable t) {
                loupeCopyInFlight = false;
            }
        }

        private float[] viewToNormalized(float vx, float vy) {
            if (baseRect.width() <= 1f || baseRect.height() <= 1f) return null;
            float cx = baseRect.centerX() + panX;
            float cy = baseRect.centerY() + panY;
            float w = baseRect.width() * zoom;
            float h = baseRect.height() * zoom;
            float nx = (vx - (cx - w * 0.5f)) / w;
            float ny = (vy - (cy - h * 0.5f)) / h;
            if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null;
            return new float[]{ nx, ny };
        }

        private void syncSurfaceViewBounds(float vw, float vh, float dstL, float dstT, float dstW, float dstH) {
            if (!h264Active || videoSurfaceView == null || vw <= 0f || vh <= 0f) return;
            float sx = dstW / vw;
            float sy = dstH / vh;
            if (Math.abs(sx - lastSurfSx) > 0.002f || Math.abs(sy - lastSurfSy) > 0.002f
                    || Float.isNaN(lastSurfTx) || Math.abs(dstL - lastSurfTx) > 0.4f || Math.abs(dstT - lastSurfTy) > 0.4f) {
                lastSurfSx = sx;
                lastSurfSy = sy;
                lastSurfTx = dstL;
                lastSurfTy = dstT;
                videoSurfaceView.setPivotX(0f);
                videoSurfaceView.setPivotY(0f);
                videoSurfaceView.setScaleX(sx);
                videoSurfaceView.setScaleY(sy);
                videoSurfaceView.setTranslationX(dstL);
                videoSurfaceView.setTranslationY(dstT);
            }
        }

        private boolean computeLayoutAndSyncVideo() {
            float vw = getWidth(), vh = getHeight();
            float bw, bh;
            if (h264Active && videoW > 0 && videoH > 0) {
                bw = videoW; bh = videoH;
            } else if (frameBmp != null && !frameBmp.isRecycled()) {
                bw = frameBmp.getWidth(); bh = frameBmp.getHeight();
            } else {
                return false;
            }
            if (vw <= 0 || vh <= 0 || bw <= 0 || bh <= 0) return false;

            if (kbFocused && vh < vw * 0.45f) {
                float dw = vw;
                float dh = bh * (vw / bw);
                float l = 0f;
                float tTop = (vh - dh) * 0.5f;
                baseRect.set(l, tTop, l + dw, tTop + dh);
                zoom = 1.0f;
                float maxPy = Math.max(0f, (dh - vh) * 0.5f);
                if (kbPanPending) {
                    kbPanPending = false;
                    float targetY = baseRect.top + kbFocusNy * baseRect.height();
                    panX = 0f;
                    panY = Math.max(-maxPy, Math.min(maxPy, (vh * 0.5f) - targetY));
                } else {
                    panX = 0f;
                    panY = Math.max(-maxPy, Math.min(maxPy, panY));
                }
                syncSurfaceViewBounds(vw, vh, baseRect.left + panX, baseRect.top + panY, baseRect.width(), baseRect.height());
                return true;
            }

            float dw, dh, l, tTop;
            if (!isLandscape) {
                dw = vw;
                float natDh = vw * (bh / bw);
                dh = Math.min(vh, natDh * 1.24f);
                l = 0f;
                tTop = 0f;
            } else {
                float baseFit = Math.min(vw / bw, vh / bh);
                dw = bw * baseFit;
                dh = bh * baseFit;
                l = (isLandscape && !kbFocused) ? 0f : (vw - dw) * 0.5f;
                tTop = (vh - dh) * 0.5f;
            }
            baseRect.set(l, tTop, l + dw, tTop + dh);

            if (kbFocused) {
                zoom = Math.max(savedZoom, isLandscape ? 1.45f : 1.55f);
                if (kbPanPending) {
                    kbPanPending = false;
                    float targetViewY = isLandscape ? (vh * 0.5f) : (Math.min(vh, baseRect.height() * zoom) * 0.5f);
                    panX = (vw * 0.5f) - baseRect.centerX() - (kbFocusNx - 0.5f) * baseRect.width() * zoom;
                    panY = targetViewY - baseRect.centerY() - (kbFocusNy - 0.5f) * baseRect.height() * zoom;
                }
                clampPan();
            }

            float cx = baseRect.centerX() + panX;
            float cy = baseRect.centerY() + panY;
            float sw = baseRect.width() * zoom;
            float sh = baseRect.height() * zoom;
            syncSurfaceViewBounds(vw, vh, cx - sw * 0.5f, cy - sh * 0.5f, sw, sh);
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!h264Active) {
                canvas.drawColor(Color.parseColor("#07080B"));
            }
            if (!computeLayoutAndSyncVideo()) return;

            if (!h264Active && frameBmp != null && !frameBmp.isRecycled()) {
                if (kbFocused && getHeight() < getWidth() * 0.45f) {
                    canvas.save();
                    canvas.translate(panX, panY);
                    canvas.drawBitmap(frameBmp, null, baseRect, bmpPaint);
                    canvas.restore();
                } else {
                    canvas.save();
                    canvas.translate(baseRect.centerX() + panX, baseRect.centerY() + panY);
                    canvas.scale(zoom, zoom);
                    canvas.translate(-baseRect.centerX(), -baseRect.centerY());
                    canvas.drawBitmap(frameBmp, null, baseRect, bmpPaint);
                    canvas.restore();
                }
            }

            long nowMs = SystemClock.uptimeMillis();
            if (lpRingActive && lpRingX >= 0f) {
                float p = Math.min(1f, Math.max(0f, (nowMs - lpRingStartMs) / 380f));
                if (p > 0.12f) {
                    ringPaint.setStyle(Paint.Style.STROKE);
                    ringPaint.setStrokeCap(Paint.Cap.ROUND);
                    ringPaint.setStrokeWidth(dp(3));
                    ringPaint.setColor(Color.parseColor("#E50914"));
                    float r = dp(22);
                    ringRect.set(lpRingX - r, lpRingY - r, lpRingX + r, lpRingY + r);
                    canvas.drawArc(ringRect, -90f, 360f * p, false, ringPaint);
                    postInvalidateOnAnimation();
                }
            }

            long rAge = nowMs - rippleStartMs;
            if (rippleStartMs > 0 && rAge < 220L && rippleX >= 0f) {
                float p = rAge / 220f;
                ripplePaint.setStyle(Paint.Style.STROKE);
                ripplePaint.setStrokeWidth(dp(2));
                ripplePaint.setColor(dragHoldActive
                        ? Color.argb(Math.round((1f - p) * 230f), 229, 9, 20)
                        : Color.argb(Math.round((1f - p) * 210f), 255, 255, 255));
                canvas.drawCircle(rippleX, rippleY, dp(8) + p * dp(18), ripplePaint);
                postInvalidateOnAnimation();
            }

            if (loupeActive && (aimTracking || (dragHoldActive && dragDirectMode))) {
                float rad = dp(50);
                float lcx = Math.max(rad + dp(8), Math.min(getWidth() - rad - dp(8), loupeX));
                float lcy = loupeY - dp(76);
                if (lcy < rad + dp(6)) lcy = Math.min(getHeight() - rad - dp(6), loupeY + dp(76));
                loupeShadowPaint.setStyle(Paint.Style.FILL);
                loupeShadowPaint.setColor(Color.parseColor("#88000000"));
                canvas.drawCircle(lcx, lcy + dp(3), rad + dp(2), loupeShadowPaint);

                float offX = loupeCrossOffX;
                float offY = loupeCrossOffY;

                canvas.save();
                loupeClipPath.reset();
                loupeClipPath.addCircle(lcx, lcy, rad, android.graphics.Path.Direction.CW);
                canvas.clipPath(loupeClipPath);
                canvas.drawColor(Color.parseColor("#111318"));
                RectF dstLoupe = new RectF(lcx - rad, lcy - rad, lcx + rad, lcy + rad);
                if (h264Active && loupeHasFrame && loupeBmp != null && !loupeBmp.isRecycled()) {
                    canvas.drawBitmap(loupeBmp, null, dstLoupe, bmpPaint);
                } else if (!h264Active && frameBmp != null && !frameBmp.isRecycled()) {
                    float[] norm = viewToNormalized(loupeX, loupeY);
                    if (norm != null) {
                        int bw = frameBmp.getWidth(), bh = frameBmp.getHeight();
                        int half = Math.max(40, Math.min(bw, bh) / 14);
                        int px = Math.round(norm[0] * bw);
                        int py = Math.round(norm[1] * bh);
                        int sl = Math.max(0, Math.min(bw - half * 2, px - half));
                        int st = Math.max(0, Math.min(bh - half * 2, py - half));
                        int srR = Math.min(bw, sl + half * 2);
                        int srB = Math.min(bh, st + half * 2);
                        float bhW = Math.max(1f, (srR - sl) * 0.5f);
                        float bhH = Math.max(1f, (srB - st) * 0.5f);
                        offX = Math.max(-0.85f, Math.min(0.85f, (px - (sl + bhW)) / bhW));
                        offY = Math.max(-0.85f, Math.min(0.85f, (py - (st + bhH)) / bhH));
                        android.graphics.Rect sr = new android.graphics.Rect(sl, st, srR, srB);
                        canvas.drawBitmap(frameBmp, sr, dstLoupe, bmpPaint);
                    }
                }
                canvas.restore();

                loupeRimPaint.setStyle(Paint.Style.STROKE);
                loupeRimPaint.setStrokeWidth(dp(2));
                loupeRimPaint.setColor(Color.parseColor("#B8FFFFFF"));
                canvas.drawCircle(lcx, lcy, rad, loupeRimPaint);

                float xhx = lcx + offX * rad;
                float xhy = lcy + offY * rad;
                loupeCrossPaint.setStyle(Paint.Style.STROKE);
                loupeCrossPaint.setStrokeWidth(Math.max(1.5f, dp(1)));
                loupeCrossPaint.setColor(Color.parseColor("#E50914"));
                float arm = dp(7), gap = dp(2);
                canvas.drawLine(xhx - arm, xhy, xhx - gap, xhy, loupeCrossPaint);
                canvas.drawLine(xhx + gap, xhy, xhx + arm, xhy, loupeCrossPaint);
                canvas.drawLine(xhx, xhy - arm, xhx, xhy - gap, loupeCrossPaint);
                canvas.drawLine(xhx, xhy + gap, xhx, xhy + arm, loupeCrossPaint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() >= 2) {
                maxPointersInGesture = Math.max(maxPointersInGesture, e.getPointerCount());
                removeCallbacks(longPressTask);
                removeCallbacks(doubleTapHoldTask);
                removeCallbacks(scrollInertiaTask);
                lpRingActive = false;
                doubleTapArmed = false;
                twoLastVel = 0f;
                twoFingerActive = true;
                twoFingerScrolling = false;
                twoFingerCursorMoved = false;
                scaling = false;
                twoAccScroll = 0f;
                twoAccHScroll = 0f;
                twoDownTs = SystemClock.uptimeMillis();
                float dx = e.getX(0) - e.getX(1);
                float dy = e.getY(0) - e.getY(1);
                twoStartSpan = (float) Math.hypot(dx, dy);
                twoStartY0 = e.getY(0);
                twoStartY1 = e.getY(1);
                twoStartMidX = twoLastMidX = (e.getX(0) + e.getX(1)) * 0.5f;
                twoStartMidY = twoLastMidY = (twoStartY0 + twoStartY1) * 0.5f;
                lastX = twoLastMidX;
                lastY = twoLastMidY;
            }
            if (e.getPointerCount() >= 2) scaleDet.onTouchEvent(e);

            if (act == MotionEvent.ACTION_DOWN) {
                removeCallbacks(scrollInertiaTask);
                removeCallbacks(doubleTapHoldTask);
                twoLastVel = 0f;
                oneAccScroll = 0f;
                oneScrollVel = 0f;
                accRelX = 0f;
                accRelY = 0f;
                oneAxisLock = 0;
                oneCursorAnchored = false;
                maxPointersInGesture = 1;
                notifyUserActivity();
                wakeFabOpacity();
                if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(true);
                if (quickSheetOpen) closeQuickActionsSheet(true);
                if (topMenuOpen) setTopMenuOpen(false);
                activePointerId = e.getPointerId(0);
                downX = lastX = e.getX(0);
                downY = lastY = e.getY(0);
                moved = false;
                scaling = false;
                twoFingerActive = false;
                twoFingerScrolling = false;
                twoFingerCursorMoved = false;
                longPressed = false;

                if (loupeAimMode && e.getPointerCount() == 1) {
                    aimTracking = true;
                    moved = true;
                    doubleTapArmed = false;
                    removeCallbacks(longPressTask);
                    removeCallbacks(doubleTapHoldTask);
                    lpRingActive = false;
                    updateLoupeAt(downX, downY);
                    float[] norm = viewToNormalized(downX, downY);
                    if (norm != null) {
                        sendFastMoveJson(String.format(Locale.US, "{\"type\":\"move_abs\",\"x\":%.5f,\"y\":%.5f}", norm[0], norm[1]));
                    }
                    invalidate();
                    return true;
                }

                int effMode = effectiveInputMode();
                long now = SystemClock.uptimeMillis();
                lastDownTs = now;
                prevTouchMoveTs = now;
                doubleTapArmed = (now - lastTapTs) < 280L && (effMode != INPUT_SCROLL);
                if (dragLockActive) {
                    beginActiveDrag(downX, downY);
                } else if (doubleTapArmed) {
                    postDelayed(doubleTapHoldTask, 180L);
                } else if (effMode != INPUT_TOUCHPAD) {
                    lpRingActive = true;
                    lpRingX = downX;
                    lpRingY = downY;
                    lpRingStartMs = now;
                    postDelayed(longPressTask, 380L);
                    postInvalidateOnAnimation();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_POINTER_UP) {
                int ptrs = e.getPointerCount();
                int upIdx = e.getActionIndex();
                int upId = e.getPointerId(upIdx);
                if (ptrs == 2 && !scaling && !twoFingerScrolling) {
                    long dur = SystemClock.uptimeMillis() - twoDownTs;
                    float mx = (e.getX(0) + e.getX(1)) * 0.5f;
                    float my = (e.getY(0) + e.getY(1)) * 0.5f;
                    float curSpan = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                    if (dur < 240L && Math.hypot(mx - twoStartMidX, my - twoStartMidY) < dp(14) && Math.abs(curSpan - twoStartSpan) < dp(16)) {
                        notifyUserActivity();
                        if (maxPointersInGesture >= 3) {
                            sendInputJson("{\"type\":\"click\",\"btn\":\"middle\"}");
                        } else {
                            sendInputJson("{\"type\":\"click\",\"btn\":\"right\"}");
                        }
                        moved = true;
                    }
                }
                if (ptrs - 1 <= 1) {
                    int remIdx = (upIdx == 0) ? 1 : 0;
                    if (remIdx < ptrs) {
                        activePointerId = e.getPointerId(remIdx);
                        lastX = e.getX(remIdx);
                        lastY = e.getY(remIdx);
                    }
                    twoFingerActive = false;
                    twoFingerScrolling = false;
                    twoFingerCursorMoved = false;
                    scaling = false;
                    moved = true;
                    prevTouchMoveTs = SystemClock.uptimeMillis();
                } else if (upId == activePointerId) {
                    for (int i = 0; i < ptrs; i++) {
                        if (i != upIdx) {
                            activePointerId = e.getPointerId(i);
                            lastX = e.getX(i);
                            lastY = e.getY(i);
                            prevTouchMoveTs = SystemClock.uptimeMillis();
                            break;
                        }
                    }
                }
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (e.getPointerCount() >= 2 || twoFingerActive) {
                    removeCallbacks(longPressTask);
                    removeCallbacks(doubleTapHoldTask);
                    lpRingActive = false;
                    if (e.getPointerCount() >= 2 && !scaling) {
                        float mx = (e.getX(0) + e.getX(1)) * 0.5f;
                        float my = (e.getY(0) + e.getY(1)) * 0.5f;
                        float curSpan = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                        float dxMid = mx - twoLastMidX;
                        float dyMid = my - twoLastMidY;
                        twoLastMidX = mx;
                        twoLastMidY = my;

                        if (zoom > 1.05f && !twoFingerScrolling) {
                            float dSpanZoom = Math.abs(curSpan - twoStartSpan);
                            if (dSpanZoom < dp(20)) {
                                panX += dxMid;
                                panY += dyMid;
                                clampPan();
                                invalidate();
                                return true;
                            }
                        }

                        float dy0 = e.getY(0) - twoStartY0;
                        float dy1 = e.getY(1) - twoStartY1;
                        boolean bothSameVertDir = (dy0 > dp(4) && dy1 > dp(4)) || (dy0 < -dp(4) && dy1 < -dp(4));
                        float dSpan = Math.abs(curSpan - twoStartSpan);
                        float dMidY = Math.abs(my - twoStartMidY);
                        if (!twoFingerScrolling && bothSameVertDir && dSpan < Math.max(dp(20), dMidY * 0.7f)) {
                            twoFingerScrolling = true;
                        }
                        if (twoFingerScrolling) {
                            if (!twoFingerCursorMoved && effectiveInputMode() != INPUT_TOUCHPAD) {
                                twoFingerCursorMoved = true;
                                float[] norm = viewToNormalized(mx, my);
                                if (norm != null) {
                                    sendFastMoveJson(String.format(Locale.US, "{\"type\":\"move_abs\",\"x\":%.5f,\"y\":%.5f}", norm[0], norm[1]));
                                }
                            }
                            twoAccScroll += dyMid;
                            twoAccHScroll += dxMid;
                            long now = SystemClock.uptimeMillis();
                            float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
                            int deltaV = Math.round((twoAccScroll / dens) * 5.0f);
                            int deltaH = Math.round((twoAccHScroll / dens) * 4.2f);
                            if (now - lastScrollSendTs >= 16L) {
                                boolean sent = false;
                                if (Math.abs(deltaV) >= 18) {
                                    deltaV = Math.max(-180, Math.min(180, deltaV));
                                    twoAccScroll -= (deltaV / 5.0f) * dens;
                                    notifyUserActivity();
                                    sendCoalescedScroll(deltaV);
                                    sent = true;
                                }
                                if (Math.abs(deltaH) >= 24 && Math.abs(dxMid) > Math.abs(dyMid) * 1.15f) {
                                    deltaH = Math.max(-160, Math.min(160, deltaH));
                                    twoAccHScroll -= (deltaH / 4.2f) * dens;
                                    notifyUserActivity();
                                    sendCoalescedHScroll(deltaH);
                                    sent = true;
                                }
                                if (sent) lastScrollSendTs = now;
                            }
                            return true;
                        }
                    }
                    return true;
                }
                int idx = e.findPointerIndex(activePointerId);
                if (idx < 0) {
                    idx = 0;
                    activePointerId = e.getPointerId(0);
                    lastX = e.getX(0);
                    lastY = e.getY(0);
                    return true;
                }
                float cx = e.getX(idx);
                float cy = e.getY(idx);
                if (aimTracking) {
                    updateLoupeAt(cx, cy);
                    long now = SystemClock.uptimeMillis();
                    if (now - lastMoveSendTs >= 14L) {
                        lastMoveSendTs = now;
                        float[] norm = viewToNormalized(cx, cy);
                        if (norm != null) {
                            notifyUserActivity();
                            sendFastMoveJson(String.format(Locale.US, "{\"type\":\"move_abs\",\"x\":%.5f,\"y\":%.5f}", norm[0], norm[1]));
                        }
                    }
                    invalidate();
                    return true;
                }
                float dx = cx - lastX;
                float dy = cy - lastY;
                if (Math.hypot(cx - downX, cy - downY) > dp(4)) {
                    moved = true;
                    removeCallbacks(longPressTask);
                    lpRingActive = false;
                    if (doubleTapArmed && !dragHoldActive) {
                        beginActiveDrag(downX, downY);
                    }
                }
                if (moved) {
                    if (kbFocused && getHeight() < getWidth() * 0.45f) {
                        panX += dx; panY += dy;
                        clampPan();
                        invalidate();
                    } else if (dragHoldActive) {
                        if (dragDirectMode) {
                            updateLoupeAt(cx, cy);
                            long now = SystemClock.uptimeMillis();
                            if (now - lastMoveSendTs >= 14L) {
                                lastMoveSendTs = now;
                                float[] norm = viewToNormalized(cx, cy);
                                if (norm != null) {
                                    notifyUserActivity();
                                    sendFastMoveJson(String.format(Locale.US, "{\"type\":\"move_abs\",\"x\":%.5f,\"y\":%.5f}", norm[0], norm[1]));
                                }
                            }
                        } else {
                            long now = SystemClock.uptimeMillis();
                            float dtMs = prevTouchMoveTs > 0L ? (float) (now - prevTouchMoveTs) : 10f;
                            prevTouchMoveTs = now;
                            float gain = computeTrackpadGain((float) Math.hypot(dx, dy), dtMs, getWidth()) * 0.85f;
                            accRelX += dx * gain;
                            accRelY += dy * gain;
                            int sx = Math.round(accRelX);
                            int sy = Math.round(accRelY);
                            if (sx != 0 || sy != 0) {
                                accRelX -= sx;
                                accRelY -= sy;
                                notifyUserActivity();
                                sendCoalescedRelMove(sx, sy);
                            }
                        }
                    } else if (effectiveInputMode() == INPUT_TOUCHPAD) {
                        // AnyDesk Precision Touchpad: relative accelerated cursor move everywhere (even zoomed!)
                        long now = SystemClock.uptimeMillis();
                        float dtMs = prevTouchMoveTs > 0L ? (float) (now - prevTouchMoveTs) : 10f;
                        prevTouchMoveTs = now;
                        float gain = computeTrackpadGain((float) Math.hypot(dx, dy), dtMs, getWidth());
                        accRelX += dx * gain;
                        accRelY += dy * gain;
                        boolean isRem = pcWsUrl != null && pcWsUrl.startsWith("https://");
                        long moveStepMs = isRem ? 10L : 0L;
                        if ((Math.abs(accRelX) >= 1.0f || Math.abs(accRelY) >= 1.0f) && now - lastMoveSendTs >= moveStepMs) {
                            int sx = Math.round(accRelX);
                            int sy = Math.round(accRelY);
                            accRelX -= sx;
                            accRelY -= sy;
                            lastMoveSendTs = now;
                            notifyUserActivity();
                            sendCoalescedRelMove(sx, sy);
                        }
                    } else if (effectiveInputMode() == INPUT_SCROLL) {
                        if (zoom > 1.05f) {
                            if (oneAxisLock == 0 && Math.hypot(cx - downX, cy - downY) >= dp(6)) {
                                oneAxisLock = (Math.abs(cx - downX) > Math.abs(cy - downY) * 1.15f) ? 2 : 1;
                            }
                            if (oneAxisLock == 2) {
                                panX += dx; panY += dy * 0.35f;
                                clampPan(); invalidate();
                                lastX = cx; lastY = cy;
                                return true;
                            }
                        }
                        if (!oneCursorAnchored) {
                            oneCursorAnchored = true;
                            float[] norm = viewToNormalized(downX, downY);
                            if (norm != null) {
                                sendFastMoveJson(String.format(Locale.US, "{\"type\":\"move_abs\",\"x\":%.5f,\"y\":%.5f}", norm[0], norm[1]));
                            }
                        }
                        float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
                        oneAccScroll += dy;
                        oneScrollVel = oneScrollVel * 0.55f + (dy / dens) * 5.2f * 0.45f;
                        int delta = Math.round((oneAccScroll / dens) * 5.2f);
                        long now = SystemClock.uptimeMillis();
                        if (Math.abs(delta) >= 20 && now - lastScrollSendTs >= 16L) {
                            delta = Math.max(-180, Math.min(180, delta));
                            oneAccScroll -= (delta / 5.2f) * dens;
                            lastScrollSendTs = now;
                            notifyUserActivity();
                            sendCoalescedScroll(delta);
                        }
                    } else {
                        // INPUT_DIRECT: 1-finger pan when zoomed, or direct cursor tracking
                        if (zoom > 1.05f || kbFocused) {
                            kbFocused = false;
                            panX += dx; panY += dy;
                            clampPan();
                            invalidate();
                        } else {
                            long now = SystemClock.uptimeMillis();
                            if (now - lastMoveSendTs >= 14L) {
                                lastMoveSendTs = now;
                                float[] norm = viewToNormalized(cx, cy);
                                if (norm != null) {
                                    notifyUserActivity();
                                    sendFastMoveJson(String.format(Locale.US, "{\"type\":\"move_abs\",\"x\":%.5f,\"y\":%.5f}", norm[0], norm[1]));
                                }
                            }
                        }
                    }
                }
                lastX = cx; lastY = cy;
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                removeCallbacks(longPressTask);
                removeCallbacks(doubleTapHoldTask);
                lpRingActive = false;
                doubleTapArmed = false;
                int idx = e.findPointerIndex(activePointerId);
                float ux = idx >= 0 ? e.getX(idx) : e.getX();
                float uy = idx >= 0 ? e.getY(idx) : e.getY();

                int effModeUp = effectiveInputMode();
                if (aimTracking) {
                    aimTracking = false;
                    loupeActive = false;
                    loupeHasFrame = false;
                    loupeAimMode = false;
                    updatePcAudioButtons();
                    if (act == MotionEvent.ACTION_UP) {
                        rippleX = ux;
                        rippleY = uy;
                        rippleStartMs = SystemClock.uptimeMillis();
                        float[] norm = viewToNormalized(ux, uy);
                        if (norm != null) {
                            sendTapWithAutoKeyboard(norm[0], norm[1], "left");
                        }
                        try { performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); } catch (Exception ignored) {}
                    }
                } else if (dragHoldActive) {
                    endActiveDrag(ux, uy);
                } else if (act == MotionEvent.ACTION_UP && !moved && !scaling && !twoFingerActive && !longPressed) {
                    rippleX = ux;
                    rippleY = uy;
                    rippleStartMs = SystemClock.uptimeMillis();
                    invalidate();
                    long now = SystemClock.uptimeMillis();
                    boolean isDbl = (now - lastTapTs) < 280L;
                    lastTapTs = now;
                    if (effModeUp == INPUT_TOUCHPAD) {
                        notifyUserActivity();
                        sendInputJson("{\"type\":\"click\",\"btn\":\"" + (isDbl ? "double" : "left") + "\"}");
                    } else {
                        float[] norm = viewToNormalized(ux, uy);
                        if (norm != null) {
                            sendTapWithAutoKeyboard(norm[0], norm[1], isDbl ? "double" : "left");
                        }
                    }
                } else if (effModeUp == INPUT_SCROLL && moved && !scaling && !twoFingerActive && (zoom <= 1.05f || oneAxisLock == 1)) {
                    if (Math.abs(oneScrollVel) >= 28f) {
                        twoLastVel = Math.max(-110f, Math.min(110f, oneScrollVel));
                        postDelayed(scrollInertiaTask, 24L);
                    }
                } else if (effModeUp == INPUT_TOUCHPAD && moved && !scaling && !twoFingerActive) {
                    int remX = Math.round(accRelX);
                    int remY = Math.round(accRelY);
                    if (remX != 0 || remY != 0) {
                        accRelX = accRelY = 0f;
                        notifyUserActivity();
                        sendCoalescedRelMove(remX, remY);
                    }
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                twoLastVel = 0f;
                twoFingerActive = false;
                twoFingerScrolling = false;
                invalidate();
                return true;
            }
            return true;
        }
    }
}
