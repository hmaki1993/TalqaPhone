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
    private final ExecutorService moveExec = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "TalqaMoveFast");
            t.setDaemon(true);
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
            return t;
        }
    });
    private final ExecutorService editExec = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "TalqaEditFast");
            t.setDaemon(true);
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
            return t;
        }
    });
    private final ExecutorService infoExec = Executors.newSingleThreadExecutor();
    private final ExecutorService streamCtrlExec = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "TalqaStreamCtrl");
            t.setDaemon(true);
            return t;
        }
    });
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
    private volatile boolean inputLockOn = false;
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
    private volatile long lastWsPacketMs = 0L;
    private volatile long lastWsDisconnectMs = 0L;
    private final java.util.concurrent.atomic.AtomicInteger wsLoopGen = new java.util.concurrent.atomic.AtomicInteger(0);
    private final java.util.concurrent.atomic.AtomicInteger inputWsLoopGen = new java.util.concurrent.atomic.AtomicInteger(0);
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
    private static final int REQ_MIC_PERM = 9102;
    private FloatingFashaKeyboardView floatingKb = null;
    private volatile boolean pcAudioOn = false;
    private volatile WsTunnelSocket pcAudioWs = null;
    private volatile android.media.AudioTrack pcAudioTrack = null;
    private LinearLayout bottomStatusPill;
    private View bottomStatusDot;
    private TextView bottomStatusTxt;
    private LinearLayout pcAudioPill;
    private LinearLayout appSwitchPill;
    private android.widget.ImageView pcAudioPillIco;
    private PcVolumeBarOverlayView pcVolumeOverlay;
    private int pcVolumeLevel = 50;
    private FrameLayout radialOrbBtn;
    private android.widget.ImageView radialOrbIco;
    private RadialPieOverlayView radialPieOverlay;
    private OpenAppsStackOverlayView openAppsOverlay;
    private ScrollWheelBarView scrollWheelBar;
    private android.net.wifi.WifiManager.WifiLock lowLatWifiLock = null;
    private SurfaceView videoSurfaceView;
    private View videoCoverView;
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

    private float emaTrackpadVel = 0f;

    private float computeTrackpadGain(float distPx, float dtMs, int padWidthPx) {
        float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
        float distDp = distPx / dens;
        float safeDt = Math.max(7f, Math.min(40f, dtMs));
        float rawVel = (distDp * 1000f) / safeDt;
        emaTrackpadVel = (emaTrackpadVel <= 0.1f) ? rawVel : (emaTrackpadVel * 0.65f + rawVel * 0.35f);
        float velDpPerSec = emaTrackpadVel;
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
        applyOrientationChrome();
        scheduleFabDim(2600L);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        isLandscape = (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE);
        currentImeHeight = 0;
        if (screenCanvas != null) {
            screenCanvas.restoreAfterKeyboard();
            screenCanvas.resetZoom();
        }
        applyOrientationChrome();
        if (rootLayout != null) {
            rootLayout.post(new Runnable() {
                @Override public void run() {
                    applyOrientationChrome();
                    if (Build.VERSION.SDK_INT >= 20) rootLayout.requestApplyInsets();
                    rootLayout.requestLayout();
                    if (screenCanvas != null) screenCanvas.invalidate();
                    if (floatingKb != null) floatingKb.setOrientationMode(isLandscape);
                }
            });
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        alive = true;
        lastFrameHash = "";
        acquireLowLatencyWifiLock();
        applyHighRefreshRate(videoSurface);
        refreshPcInfoAsync();
        startPcInputWebSocketLoop();
        startDedicatedInputSocketLoop();
        if (activeTab == TAB_SCREEN) startScreenLoop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        keepVisibleInRecents();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyOrientationChrome();
        applyHighRefreshRate(videoSurface);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (floatingKb != null) floatingKb.stopVoiceIfActive();
        keepVisibleInRecents();
        releaseAllStickyMods();
        if (screenCanvas != null) screenCanvas.cancelActiveDrag();
        if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
        if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
        mainHandler.removeCallbacks(dimAnydeskFabTask);
    }

    @Override
    protected void onStop() {
        super.onStop();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        alive = false;
        streaming = false;
        releaseLowLatencyWifiLock();
        stopPcAudio();
        if (scrollWheelBar != null) scrollWheelBar.releaseAudio();
        releaseH264Decoder();
        if (floatingKb != null) floatingKb.destroyVoice();
        closePcInputWebSocket();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        streaming = false;
        releaseLowLatencyWifiLock();
        stopPcAudio();
        if (scrollWheelBar != null) scrollWheelBar.releaseAudio();
        releaseH264Decoder();
        if (floatingKb != null) floatingKb.destroyVoice();
        closePcInputWebSocket();
        mainHandler.removeCallbacksAndMessages(null);
        try { inputExec.shutdownNow(); } catch (Exception ignored) {}
        try { moveExec.shutdownNow(); } catch (Exception ignored) {}
        try { editExec.shutdownNow(); } catch (Exception ignored) {}
        try { streamCtrlExec.shutdownNow(); } catch (Exception ignored) {}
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
        final int myGen = inputWsLoopGen.incrementAndGet();
        inputWsLoopRunning = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[512];
                while (alive && inputWsLoopGen.get() == myGen) {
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
                        sock = WsTunnelSocket.connect(u.getHost(), edge, port, tls, "/ws-pc-input", authToken, Build.MODEL, tls ? 3500 : 900);
                        sock.setTcpNoDelay(true);
                        sock.setSoTimeout(0);
                        synchronized (inputWsLock) {
                            if (pcInputWs != null && pcInputWs != sock) {
                                try { pcInputWs.close(); } catch (Exception ignored) {}
                            }
                            pcInputWs = sock;
                        }
                        try {
                            OutputStream osInit = sock.getOutputStream();
                            osInit.write("{\"type\":\"get_vol\"}\n".getBytes(StandardCharsets.UTF_8));
                            osInit.flush();
                        } catch (Exception ignored) {}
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
                                    final boolean isNum = ln.contains("\"num\"");
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            handleAutoCaretDetected(isNum);
                                        }
                                    });
                                } else if (ln.contains("\"vol\"")) {
                                    try {
                                        JSONObject vj = new JSONObject(ln);
                                        if (vj.has("vol")) {
                                            final int vPct = Math.max(0, Math.min(100, vj.optInt("vol", pcVolumeLevel)));
                                            mainHandler.post(new Runnable() {
                                                @Override public void run() {
                                                    if (pcVolumeOverlay == null || !pcVolumeOverlay.isActivelyDragging()) {
                                                        pcVolumeLevel = vPct;
                                                        if (pcVolumeOverlay != null) pcVolumeOverlay.invalidate();
                                                    }
                                                }
                                            });
                                        }
                                    } catch (Exception ignored) {}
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
                    if (alive && inputWsLoopGen.get() == myGen) SystemClock.sleep(1000);
                }
                if (inputWsLoopGen.get() == myGen) inputWsLoopRunning = false;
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
        streamCtrlExec.execute(new Runnable() {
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
                    boolean useVfr = isRem;
                    if (!isRem) {
                        if (qualityMode == QUAL_HD) {
                            hFps = 60; hCq = 18; hKbps = 8000; hGop = 120;
                        } else if (qualityMode == QUAL_ECO) {
                            hFps = 45; hCq = 24; hKbps = 1800; hGop = 90;
                        } else {
                            hFps = 60; hCq = 20; hKbps = 6000; hGop = 120;
                        }
                    } else {
                        if (qualityMode == QUAL_HD) {
                            hFps = 45; hCq = 18; hKbps = 4200; hGop = 120;
                        } else if (qualityMode == QUAL_ECO) {
                            hFps = 30; hCq = 23; hKbps = 1400; hGop = 90;
                        } else {
                            hFps = 40; hCq = 19; hKbps = 2800; hGop = 120;
                        }
                    }
                    writePcWsJson(String.format(Locale.US,
                            "{\"type\":\"stream\",\"active\":true,\"codec\":\"h264\",\"vfr\":%s,\"fps\":%d,\"cq\":%d,\"maxKbps\":%d,\"gop\":%d,\"w\":%d,\"q\":%d,\"settleW\":%d,\"settleQ\":%d}",
                            useVfr ? "true" : "false", hFps, hCq, hKbps, hGop, w, q, sw, sq));
                } else {
                    writePcWsJson(String.format(Locale.US,
                            "{\"type\":\"stream\",\"active\":true,\"codec\":\"jpeg\",\"w\":%d,\"q\":%d,\"settleW\":%d,\"settleQ\":%d,\"fps\":%d}",
                            w, q, sw, sq, fps));
                }
            }
        });
    }

    private void startPcInputWebSocketLoop() {
        final int myGen = wsLoopGen.incrementAndGet();
        wsLoopRunning = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Exception ignored) {}
                byte[] hdr5 = new byte[5];
                int wsFailStreak = 0;
                while (alive && wsLoopGen.get() == myGen) {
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
                        sock = WsTunnelSocket.connect(u.getHost(), edge, port, tls, "/ws-pc-remote", authToken, Build.MODEL, tls ? 3500 : 900);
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
                        lastWsPacketMs = SystemClock.uptimeMillis();
                        sendStreamConfigToWs();

                        final WsTunnelSocket keepSock = sock;
                        Thread pingT = new Thread(new Runnable() {
                            @Override public void run() {
                                while (alive && wsLoopGen.get() == myGen && !keepSock.isClosed()) {
                                    SystemClock.sleep(10000);
                                    if (!alive || wsLoopGen.get() != myGen || keepSock.isClosed()) break;
                                    try {
                                        synchronized (wsLock) {
                                            OutputStream os = keepSock.getOutputStream();
                                            os.write(("{\"type\":\"ping\",\"ts\":" + SystemClock.uptimeMillis() + "}\n").getBytes(StandardCharsets.UTF_8));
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
                        while (alive && wsLoopGen.get() == myGen && !sock.isClosed()) {
                            if (!readExact(is, hdr5, 5)) break;
                            int pktType = hdr5[0] & 0xff;
                            int pktLen = ((hdr5[1] & 0xff) << 24)
                                    | ((hdr5[2] & 0xff) << 16)
                                    | ((hdr5[3] & 0xff) << 8)
                                    | (hdr5[4] & 0xff);
                            if (pktLen <= 0 || pktLen > 4 * 1024 * 1024) break;
                            byte[] payload = new byte[pktLen];
                            if (!readExact(is, payload, pktLen)) break;
                            lastWsPacketMs = SystemClock.uptimeMillis();
                            wsFailStreak = 0;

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
                                        final boolean isNum = "num".equals(ev.optString("mode", ""));
                                        mainHandler.post(new Runnable() {
                                            @Override public void run() {
                                                handleAutoCaretDetected(isNum);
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
                        lastWsDisconnectMs = SystemClock.uptimeMillis();
                        releaseH264Decoder();
                        synchronized (wsLock) {
                            if (pcWs == sock) { pcWs = null; pcWsUrl = ""; }
                        }
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                        if (alive && wsLoopGen.get() == myGen) {
                            wsFailStreak++;
                            if (wsFailStreak >= 3) {
                                showOfflineUi();
                            } else if (wasStreaming || uiShowingOnline) {
                                showReconnectingUi();
                            }
                            if (wsFailStreak >= 1) {
                                SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                                if (base.startsWith("http://")) {
                                    String rem = prefs.getString("remote_url", "").trim();
                                    if (rem.endsWith("/")) rem = rem.substring(0, rem.length() - 1);
                                    if (rem.startsWith("https://")) {
                                        activeBaseUrl = rem;
                                    } else {
                                        refreshPcInfoAsync();
                                    }
                                } else {
                                    String h = prefs.getString("pc_host", "").trim();
                                    int p = prefs.getInt("pc_port", 8780);
                                    if (!h.isEmpty() && wsFailStreak == 1) {
                                        activeBaseUrl = "http://" + h + ":" + p;
                                    } else {
                                        refreshPcInfoAsync();
                                    }
                                }
                            }
                        }
                        wakeScreenLoopNow();
                    }
                    if (alive && wsLoopGen.get() == myGen) {
                        int sleepMs = wsFailStreak <= 1 ? 80 : (wsFailStreak == 2 ? 350 : 1200);
                        SystemClock.sleep(sleepMs);
                    }
                }
                if (wsLoopGen.get() == myGen) wsLoopRunning = false;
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

    private static byte[] extractAllNalsByType(byte[] data, int off, int len, int targetType) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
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
                    out.write(data, i, nalEnd - i);
                }
                i = nalEnd;
            } else {
                i++;
            }
        }
        return out.size() > 0 ? out.toByteArray() : null;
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
                            oldOut.join(250);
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
                    if (videoCoverView != null) videoCoverView.setVisibility(View.VISIBLE);
                    if (screenCanvas != null) screenCanvas.invalidate();
                }
            });
        }
    }

    private boolean startH264DecoderLocked(int w, int h, byte[] sps, byte[] pps) {
        if (videoSurface == null || !videoSurface.isValid() || w <= 0 || h <= 0) return false;
        try {
            if (h264Codec != null) {
                h264Running = false;
                if (h264OutThread != null) {
                    try { h264OutThread.interrupt(); h264OutThread.join(150); } catch (Exception ignored) {}
                    h264OutThread = null;
                }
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
                    int decodedFrames = 0;
                    h264FpsWindowMs = SystemClock.uptimeMillis();
                    h264FrameCount = 0;
                    while (h264Running && alive) {
                        try {
                            int outIdx = codec.dequeueOutputBuffer(info, 1000L);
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
                                decodedFrames += 1 + skipped;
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
                                if (!notifiedOnline && decodedFrames >= 1) {
                                    notifiedOnline = true;
                                    pcOnline = true;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            if (!h264Running || !alive) return;
                                            h264Active = true;
                                            if (videoCoverView != null) videoCoverView.setVisibility(View.GONE);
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

        if (!h264Active && firstH264PktMs > 0L && (SystemClock.uptimeMillis() - firstH264PktMs) > 8500L) {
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
                int inIdx = h264Codec.dequeueInputBuffer(12000L);
                if (inIdx < 0) {
                    if (!isKey) {
                        h264NeedKey = true;
                        long nowKf = SystemClock.uptimeMillis();
                        if (nowKf - lastKeyframeReqMs > 500L) {
                            lastKeyframeReqMs = nowKf;
                            writePcWsJson("{\"type\":\"keyframe\"}");
                        }
                    }
                    return;
                }
                ByteBuffer inBuf = h264Codec.getInputBuffer(inIdx);
                if (inBuf == null) return;
                byte[] idrOnly = (isKey && (sps != null || pps != null)) ? extractAllNalsByType(payload, 1, nalLen, 5) : null;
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

    private void showReconnectingUi() {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                uiShowingOnline = false;
                setStatusDotColor("#F59E0B");
                if (headerSub != null) {
                    headerSub.setText(t("Reconnecting...", "\u062c\u0627\u0631\u064a \u0625\u0639\u0627\u062f\u0629 \u0627\u0644\u0627\u062a\u0635\u0627\u0644..."));
                }
            }
        });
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
            setStatusDotColor("#E50914");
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
            {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                int fullW = screenPortraitCol.getWidth() > 0 ? screenPortraitCol.getWidth() : dm.widthPixels;
                int fullH = screenPortraitCol.getHeight() > 0 ? screenPortraitCol.getHeight() : dm.heightPixels;
                float aspectWOverH = (h264VideoW > 0 && h264VideoH > 0)
                        ? ((float) h264VideoW / (float) h264VideoH)
                        : (1440f / 900f);
                int idealW = Math.round(fullH * aspectWOverH);
                int minCtrlW = dp(108) + insetR;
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
                    portraitPadSection.setBackground(null);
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
            int natH = Math.round(colW * aspect);
            int targetH = Math.max(natH, Math.round(fullH * 0.42f));
            int maxH = Math.round(fullH * 0.54f);
            targetH = Math.max(dp(210), Math.min(maxH, targetH));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, targetH, 0f);
            lp.setMargins(0, 0, 0, 0);
            screenStageWrap.setLayoutParams(lp);
        }
        if (screenCanvas != null) {
            screenCanvas.post(new Runnable() {
                @Override public void run() {
                    if (screenCanvas != null) screenCanvas.updateVideoTransform();
                    alignLandscapeRightRailControls();
                }
            });
        }
    }

    private void alignLandscapeRightRailControls() {
        if (!isLandscape || activeTab != TAB_SCREEN) return;
        int fullW = (screenPortraitCol != null && screenPortraitCol.getWidth() > 0)
                ? screenPortraitCol.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        int railW = (portraitPadSection != null && portraitPadSection.getWidth() > 0)
                ? portraitPadSection.getWidth()
                : Math.max(dp(108), fullW - Math.max(0, lastInsetLeft) - (screenStageWrap != null ? screenStageWrap.getWidth() : 0));

        if (radialOrbBtn != null && radialOrbBtn.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams olp = (FrameLayout.LayoutParams) radialOrbBtn.getLayoutParams();
            int wantRm = dp(4);
            if (olp.gravity != (Gravity.RIGHT | Gravity.CENTER_VERTICAL) || olp.rightMargin != wantRm) {
                olp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
                olp.rightMargin = wantRm;
                olp.bottomMargin = 0;
                radialOrbBtn.setLayoutParams(olp);
            }
        }
        if (bottomStatusPill != null && bottomStatusPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) bottomStatusPill.getLayoutParams();
            int pillW = bottomStatusPill.getWidth();
            if (pillW <= 0) {
                bottomStatusPill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
                pillW = bottomStatusPill.getMeasuredWidth();
            }
            if (pillW <= 0) pillW = dp(82);
            int wantRm = Math.max(dp(6), (railW - pillW) / 2);
            if (plp.gravity != (Gravity.TOP | Gravity.RIGHT) || plp.topMargin != dp(12) || plp.rightMargin != wantRm) {
                plp.gravity = Gravity.TOP | Gravity.RIGHT;
                plp.topMargin = dp(12);
                plp.rightMargin = wantRm;
                plp.leftMargin = 0;
                plp.bottomMargin = 0;
                bottomStatusPill.setLayoutParams(plp);
            }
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
                if (isLandscape) {
                    alignLandscapeRightRailControls();
                } else {
                    int wantGrav = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                    int wantBm = keyboardOpen ? dp(6) : dp(12);
                    if (olp.gravity != wantGrav || olp.rightMargin != 0 || olp.bottomMargin != wantBm) {
                        olp.gravity = wantGrav;
                        olp.rightMargin = 0;
                        olp.bottomMargin = wantBm;
                        radialOrbBtn.setLayoutParams(olp);
                    }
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
                if (isLandscape) {
                    alignLandscapeRightRailControls();
                } else {
                    FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) bottomStatusPill.getLayoutParams();
                    int wantGrav = Gravity.BOTTOM | Gravity.LEFT;
                    int wantLm = dp(12);
                    int wantBm = keyboardOpen ? dp(12) : dp(18);
                    if (plp.gravity != wantGrav || plp.topMargin != 0 || plp.rightMargin != 0
                            || plp.leftMargin != wantLm || plp.bottomMargin != wantBm) {
                        plp.gravity = wantGrav;
                        plp.topMargin = 0;
                        plp.rightMargin = 0;
                        plp.leftMargin = wantLm;
                        plp.bottomMargin = wantBm;
                        bottomStatusPill.setLayoutParams(plp);
                    }
                }
            }
        }
        if (pcAudioPill != null) {
            boolean showAudio = (activeTab == TAB_SCREEN && !isLandscape);
            pcAudioPill.setVisibility(showAudio ? View.VISIBLE : View.GONE);
            if (pcAudioPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams alp = (FrameLayout.LayoutParams) pcAudioPill.getLayoutParams();
                int wantBm = keyboardOpen ? dp(12) : dp(18);
                if (alp.bottomMargin != wantBm) {
                    alp.bottomMargin = wantBm;
                    pcAudioPill.setLayoutParams(alp);
                }
            }
        }
        if (appSwitchPill != null) {
            boolean showSwitch = (activeTab == TAB_SCREEN && (!keyboardOpen || !isLandscape));
            appSwitchPill.setVisibility(showSwitch ? View.VISIBLE : View.GONE);
            if (appSwitchPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) appSwitchPill.getLayoutParams();
                int wantGrav = isLandscape ? (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL) : (Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                int wantTm = isLandscape ? 0 : dp(4);
                int wantBm = isLandscape ? dp(8) : 0;
                if (slp.gravity != wantGrav || slp.topMargin != wantTm || slp.bottomMargin != wantBm) {
                    slp.gravity = wantGrav;
                    slp.topMargin = wantTm;
                    slp.bottomMargin = wantBm;
                    appSwitchPill.setLayoutParams(slp);
                }
            }
        }
        if (scrollWheelBar != null) {
            boolean wantOpen = getSharedPreferences("talqa_phone", MODE_PRIVATE).getBoolean("scroll_bar_open", true);
            if (activeTab != TAB_SCREEN) {
                if (scrollWheelBar.isOpen()) scrollWheelBar.close(false);
            } else {
                if (wantOpen && !scrollWheelBar.isOpen()) {
                    scrollWheelBar.show(false);
                }
                if (scrollWheelBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams wlp = (FrameLayout.LayoutParams) scrollWheelBar.getLayoutParams();
                    wlp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
                    int wantRm = isLandscape ? (dp(74) + Math.max(0, lastInsetRight)) : dp(8);
                    if (wlp.rightMargin != wantRm) {
                        wlp.rightMargin = wantRm;
                        scrollWheelBar.setLayoutParams(wlp);
                    }
                    scrollWheelBar.post(new Runnable() {
                        @Override public void run() {
                            if (scrollWheelBar != null) {
                                scrollWheelBar.restoreSavedPosition();
                                scrollWheelBar.clampCurrentPosition();
                            }
                        }
                    });
                }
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
        if (floatingKb != null && floatingKb.getVisibility() == View.VISIBLE) {
            applyOrientationChrome();
            return;
        }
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
                if (pcAudioPill != null && activeTab == TAB_SCREEN) pcAudioPill.setVisibility(View.VISIBLE);
            }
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
            if (pcAudioPill != null) {
                pcAudioPill.setVisibility((activeTab == TAB_SCREEN && !isLandscape) ? View.VISIBLE : View.GONE);
            }
            updateScreenStageLayout();
            sendStreamConfigToWs();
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
        if (!pcWsStreaming) wakeScreenLoopNow();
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

        videoCoverView = new View(this);
        videoCoverView.setBackgroundColor(Color.parseColor("#08080B"));
        screenStageWrap.addView(videoCoverView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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

        // Sleek Borderless iPhone-Style Swipe-to-Switch Gesture Bar (zero boxes / zero Alt+Tab popups!)
        appSwitchPill = new LinearLayout(this);
        appSwitchPill.setOrientation(LinearLayout.HORIZONTAL);
        appSwitchPill.setGravity(Gravity.CENTER);
        appSwitchPill.setAlpha(0.78f);
        appSwitchPill.setBackground(null);
        final View swBar = new View(this);
        swBar.setBackground(TalqaTheme.card(this, Color.parseColor("#88E5E7EB"), 99));
        appSwitchPill.addView(swBar, new LinearLayout.LayoutParams(dp(56), dp(4)));
        appSwitchPill.setOnTouchListener(new View.OnTouchListener() {
            float downRawX = 0f;
            int curIdx = -1;
            boolean switchedAny = false;
            java.util.List<TalqaHubData.PcWindow> snapWins = null;
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    downRawX = ev.getRawX();
                    switchedAny = false;
                    java.util.List<TalqaHubData.PcWindow> src = cachedOpenWindows;
                    snapWins = new java.util.ArrayList<TalqaHubData.PcWindow>();
                    if (src != null) {
                        for (TalqaHubData.PcWindow pw : src) {
                            if (pw != null && !pw.isTab()) snapWins.add(pw);
                        }
                    }
                    curIdx = 0;
                    for (int i = 0; i < snapWins.size(); i++) {
                        if (snapWins.get(i).active) { curIdx = i; break; }
                    }
                    if (snapWins.isEmpty()) refreshDrawerWindowsAsync();
                    v.setAlpha(1.0f);
                    swBar.animate().scaleX(1.18f).setDuration(100L).start();
                    triggerTaptic(HAPTIC_TICK, v);
                    return true;
                }
                if (act == MotionEvent.ACTION_MOVE) {
                    float totalDx = ev.getRawX() - downRawX;
                    float maxNudge = dp(10);
                    swBar.setTranslationX(Math.max(-maxNudge, Math.min(maxNudge, totalDx * 0.25f)));
                    if (switchedAny) return true;
                    if (snapWins == null || snapWins.size() < 2) {
                        java.util.List<TalqaHubData.PcWindow> src = cachedOpenWindows;
                        if (src != null && !src.isEmpty()) {
                            snapWins = new java.util.ArrayList<TalqaHubData.PcWindow>(src);
                            curIdx = 0;
                            for (int i = 0; i < snapWins.size(); i++) {
                                if (snapWins.get(i).active) { curIdx = i; break; }
                            }
                        }
                    }
                    float thresholdPx = dp(28);
                    if (Math.abs(totalDx) >= thresholdPx && snapWins != null && snapWins.size() >= 2) {
                        curIdx = totalDx > 0f
                                ? (curIdx + 1) % snapWins.size()
                                : (curIdx - 1 + snapWins.size()) % snapWins.size();
                        final String hwnd = snapWins.get(curIdx).hwnd;
                        switchedAny = true;
                        triggerTaptic(HAPTIC_CONFIRM, v);
                        infoExec.execute(new Runnable() {
                            @Override public void run() {
                                TalqaHubData.pcWindowAction(RemotePcActivity.this, hwnd, "focus");
                                notifyUserActivity();
                                lastFrameHash = "";
                                wakeScreenLoopNow();
                            }
                        });
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    v.setAlpha(0.78f);
                    swBar.animate().scaleX(1.0f).translationX(0f).setDuration(140L).start();
                    if (switchedAny) {
                        mainHandler.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (alive) refreshDrawerWindowsAsync();
                            }
                        }, 220L);
                    }
                    return true;
                }
                return true;
            }
        });
        FrameLayout.LayoutParams aspLp = new FrameLayout.LayoutParams(
                dp(112), dp(32),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        aspLp.topMargin = dp(4);
        liveTrackpadArea.addView(appSwitchPill, aspLp);

        portraitPadSection.addView(liveTrackpadArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        screenPortraitCol.addView(portraitPadSection, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        screenTabWrap.addView(screenPortraitCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle Borderless Floating Status Pill
        bottomStatusPill = new LinearLayout(this);
        bottomStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        bottomStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        bottomStatusPill.setPadding(dp(12), dp(7), dp(12), dp(7));
        bottomStatusPill.setAlpha(0.96f);
        bottomStatusPill.setBackground(TalqaTheme.ripple(
                makeCard("#CC141722", 99),
                Color.parseColor("#24FFFFFF")));
        if (Build.VERSION.SDK_INT >= 21) bottomStatusPill.setElevation(dp(8));

        bottomStatusDot = new View(this);
        bottomStatusDot.setBackground(makeCard("#F59E0B", 99));
        LinearLayout.LayoutParams bsdLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        bsdLp.setMarginEnd(dp(6));
        bottomStatusPill.addView(bottomStatusDot, bsdLp);

        bottomStatusTxt = new TextView(this);
        bottomStatusTxt.setText(t("Connecting", "\u062c\u0627\u0631\u064a"));
        bottomStatusTxt.setTextColor(Color.parseColor("#FAFAFA"));
        bottomStatusTxt.setTextSize(10.5f);
        bottomStatusTxt.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        bottomStatusTxt.setSingleLine(true);
        bottomStatusPill.addView(bottomStatusTxt);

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

        // Subtle Borderless Floating PC Audio & Volume Pill (Bottom-Right of Trackpad in Portrait)
        pcAudioPill = new LinearLayout(this);
        pcAudioPill.setOrientation(LinearLayout.HORIZONTAL);
        pcAudioPill.setGravity(Gravity.CENTER);
        pcAudioPill.setPadding(dp(14), dp(11), dp(14), dp(11));
        pcAudioPill.setAlpha(0.94f);
        pcAudioPill.setBackground(TalqaTheme.ripple(
                TalqaTheme.strokeCard(this, Color.parseColor("#D81C1E2A"), Color.parseColor("#2AFFFFFF"), 99),
                Color.parseColor("#22FFFFFF")));
        pcAudioPillIco = new android.widget.ImageView(this);
        pcAudioPillIco.setImageDrawable(TalqaTheme.icon(this, "vol_mute", 20, Color.parseColor("#D1D5DB")));
        pcAudioPill.addView(pcAudioPillIco, new LinearLayout.LayoutParams(dp(20), dp(20)));
        pcAudioPill.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (pcVolumeOverlay == null) return false;
                return pcVolumeOverlay.handlePillTouch(v, ev);
            }
        });
        FrameLayout.LayoutParams papLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        papLp.bottomMargin = dp(18);
        papLp.rightMargin = dp(12);
        screenTabWrap.addView(pcAudioPill, papLp);

        // Standalone Fasha-styled compact draggable & resizable floating keyboard
        floatingKb = new FloatingFashaKeyboardView(this, new FloatingFashaKeyboardView.Listener() {
            @Override public void onCommitText(String text) {
                notifyUserActivity();
                sendLiveEdit(0, text);
            }
            @Override public void onLiveEdit(int deleteCount, String appendText) {
                notifyUserActivity();
                sendLiveEdit(deleteCount, appendText);
            }
            @Override public void onKeyAction(String namedKey) {
                notifyUserActivity();
                if ("backspace".equals(namedKey)) {
                    sendLiveEdit(1, "");
                } else {
                    sendKey(namedKey);
                }
            }
            @Override public void onScroll(int delta) {
                notifyUserActivity();
                sendCoalescedScroll(delta);
            }
            @Override public void onToggleStickyMod(String modName) {
                toggleStickyMod(modName);
            }
            @Override public boolean isStickyModActive(String modName) {
                if ("ctrl".equals(modName)) return modCtrl;
                if ("alt".equals(modName)) return modAlt;
                if ("win".equals(modName)) return modWin;
                return false;
            }
            @Override public void onRequestMicPermission() {
                if (Build.VERSION.SDK_INT >= 23) {
                    requestPermissions(new String[] { android.Manifest.permission.RECORD_AUDIO }, REQ_MIC_PERM);
                }
            }
            @Override public void onTogglePcInputLock() {
                togglePcInputLock();
            }
            @Override public void onCloseRequested() {
                hideLiveKeyboard();
            }
        });
        floatingKb.setOrientationMode(isLandscape);
        floatingKb.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) floatingKb.setElevation(dp(24));
        screenTabWrap.addView(floatingKb, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.LEFT));

        // ─── Signature iOS Radial Orb (Press & Slide Semi-Circle Menu in BOTH Portrait & Landscape) ───
        radialOrbBtn = new FrameLayout(this);
        radialOrbBtn.setBackground(TalqaTheme.ripple(
                TalqaTheme.strokeCard(this, Color.parseColor("#F0151720"), pal.accentBg, 99),
                Color.parseColor("#24FFFFFF")));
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

        // Persistent Floating 3D Glass Mouse-Wheel Scroll Bar (visible by default unless user closes it; saves position per orientation)
        scrollWheelBar = new ScrollWheelBarView(this);
        boolean scrollWantOpen = getSharedPreferences("talqa_phone", MODE_PRIVATE).getBoolean("scroll_bar_open", true);
        scrollWheelBar.setVisibility(scrollWantOpen ? View.VISIBLE : View.GONE);
        if (scrollWantOpen) scrollWheelBar.setOpenDirect(true);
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
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(dp(6));
        actRow.addView(makeDrawerChip(t("Reorder Orb", "\u062a\u0631\u062a\u064a\u0628 \u0627\u0644\u062f\u0627\u0626\u0631\u0629"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                setTopMenuOpen(false);
                showRadialReorderDialog();
            }
        }), rlp);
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

        pcVolumeOverlay = new PcVolumeBarOverlayView(this);
        pcVolumeOverlay.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) pcVolumeOverlay.setElevation(dp(19));
        body.addView(pcVolumeOverlay, new FrameLayout.LayoutParams(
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
                if (kbPreviewTxt != null && kbExpandedWrap != null && kbExpandedWrap.getVisibility() == View.VISIBLE) {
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
                    if (keyboardOpen && floatingKb != null && (floatingKb.isMouseGhosted() || !floatingKb.isPointNearKeyboard(e.getRawX(), e.getRawY(), 14f))) {
                        floatingKb.beginMouseGhost();
                    }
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
                    if (keyboardOpen && floatingKb != null) floatingKb.beginMouseGhost();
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
                        if (keyboardOpen && floatingKb != null) floatingKb.beginMouseGhost();
                        padView.removeCallbacks(longPressRightTask);
                    }
                    if (moveDist > dp(2)) {
                        moved = true;
                        if (doubleTapArmed && !dragActive && !hadMultiTouch) {
                            padView.removeCallbacks(dtHoldTask);
                            dragActive = true;
                            doubleTapArmed = false;
                            notifyUserActivity();
                            sendInputJson("{\"type\":\"click\",\"btn\":\"down\"}");
                        }
                    }
                    long now = e.getEventTime();
                    float dtMs = prevMoveTs > 0L ? (float) (now - prevMoveTs) : 12f;
                    prevMoveTs = now;
                    float gain = computeTrackpadGain((float) Math.hypot(dx, dy), dtMs, padView.getWidth());
                    accDx += dx * gain;
                    accDy += dy * gain;
                    boolean isRem = pcWsUrl != null && pcWsUrl.startsWith("https://");
                    long moveStepMs = isRem ? 8L : 0L;
                    if ((Math.abs(accDx) >= 1.0f || Math.abs(accDy) >= 1.0f) && (moveStepMs == 0L || now - lastSendTs >= moveStepMs)) {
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
                    if (keyboardOpen && floatingKb != null) floatingKb.scheduleMouseGhostRestore(650L);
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
                @Override public void run() {
                    rebuildKbKeysRow();
                    if (floatingKb != null) floatingKb.refreshModifierStates();
                }
            });
        }
    }

    private void consumeOneShotStickyMods() {
        if (!modCtrl && !modAlt && !modShift && !modWin) return;
        mainHandler.postDelayed(new Runnable() {
            @Override public void run() { releaseAllStickyMods(); }
        }, 35L);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC_PERM) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (floatingKb != null) floatingKb.onMicPermissionResult(granted);
        }
    }

    private void showLiveKeyboard() {
        keyboardOpen = true;
        kbPeekScreen = false;
        if (openAppsOverlay != null && openAppsOverlay.isOpen()) openAppsOverlay.close(false);
        if (radialPieOverlay != null && radialPieOverlay.isOpen()) radialPieOverlay.close(false);
        if (keyboardBar != null) keyboardBar.setVisibility(View.GONE);
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && liveKeyInput != null) imm.hideSoftInputFromWindow(liveKeyInput.getWindowToken(), 0);
        } catch (Exception ignored) {}
        if (liveKeyInput != null) liveKeyInput.clearFocus();
        applyOrientationChrome();
        if (floatingKb != null) {
            floatingKb.setOrientationMode(isLandscape);
            floatingKb.showAnimated();
        }
        if (radialPieOverlay != null) radialPieOverlay.invalidate();
    }

    private void hideLiveKeyboard() {
        keyboardOpen = false;
        if (floatingKb != null) floatingKb.stopVoiceIfActive();
        lastManualKbHideMs = SystemClock.uptimeMillis();
        setKbKeysExpanded(false);
        releaseAllStickyMods();
        if (floatingKb != null) floatingKb.hideAnimated();
        if (keyboardBar != null) keyboardBar.setVisibility(View.GONE);
        resetLiveKeyBuffer();
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && liveKeyInput != null) imm.hideSoftInputFromWindow(liveKeyInput.getWindowToken(), 0);
        } catch (Exception ignored) {}
        if (liveKeyInput != null) liveKeyInput.clearFocus();
        if (radialOrbBtn != null && activeTab == TAB_SCREEN) {
            radialOrbBtn.setVisibility(View.VISIBLE);
            if (isLandscape) scheduleFabDim(2600L);
            else radialOrbBtn.setAlpha(1.0f);
        }
        if (bottomStatusPill != null) {
            bottomStatusPill.setVisibility((activeTab == TAB_SCREEN && !isLandscape) ? View.VISIBLE : View.GONE);
        }
        if (pcAudioPill != null) {
            pcAudioPill.setVisibility((activeTab == TAB_SCREEN && !isLandscape) ? View.VISIBLE : View.GONE);
        }
        applyOrientationChrome();
        if (radialPieOverlay != null) radialPieOverlay.invalidate();
    }

    private void toggleLiveKeyboard() {
        if (keyboardOpen) hideLiveKeyboard();
        else showLiveKeyboard();
    }

    private void handleAutoCaretDetected(boolean numericMode) {
        if (!alive || activeTab != TAB_SCREEN) return;
        if (screenCanvas != null && screenCanvas.isDragOrActiveGesture()) return;
        if (SystemClock.uptimeMillis() - lastManualKbHideMs < 650L) return;
        if (!keyboardOpen) {
            showLiveKeyboard();
        }
        if (floatingKb != null) {
            floatingKb.setNumpadMode(numericMode);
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
                            if (!pcWsStreaming) {
                                wakeScreenLoopNow();
                                mainHandler.postDelayed(new Runnable() {
                                    @Override public void run() { wakeScreenLoopNow(); }
                                }, 55L);
                            }
                        } catch (Exception ignored) {}
                    }
                }
            });
        }
    }

    private void updatePcAudioButtons() {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (radialPieOverlay != null) radialPieOverlay.invalidate();
                if (pcAudioPill != null && pcAudioPillIco != null) {
                    pcAudioPillIco.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this,
                            pcAudioOn ? "vol_up" : "vol_mute", 20,
                            pcAudioOn ? Color.parseColor("#FF4D4D") : Color.parseColor("#D1D5DB")));
                    pcAudioPill.setBackground(TalqaTheme.ripple(
                            TalqaTheme.strokeCard(RemotePcActivity.this,
                                    Color.parseColor(pcAudioOn ? "#E6241216" : "#D81C1E2A"),
                                    Color.parseColor(pcAudioOn ? "#88E50914" : "#2AFFFFFF"), 99),
                            Color.parseColor("#22FFFFFF")));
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
        String title = w.title != null ? w.title.trim() : "";
        String p = w.proc != null ? w.proc.trim() : "";
        if (p.toLowerCase(Locale.US).endsWith(".exe")) p = p.substring(0, p.length() - 4);
        String pLow = p.toLowerCase(Locale.US);
        if (!title.isEmpty()) {
            // Strip redundant browser/app suffix so folder name or tab title is front-and-center
            String cleaned = title
                    .replace(" - Google Chrome", "")
                    .replace(" - Microsoft\u200b Edge", "")
                    .replace(" - Microsoft Edge", "")
                    .replace(" - File Explorer", "")
                    .replace(" - مستكشف الملفات", "")
                    .trim();
            if (cleaned.isEmpty()) cleaned = title;
            if ("chrome".equals(pLow) && !cleaned.toLowerCase(Locale.US).contains("chrome")) {
                return cleaned + " · Chrome";
            }
            if ("explorer".equals(pLow)) {
                return cleaned;
            }
            return cleaned;
        }
        if (!p.isEmpty()) {
            return p.substring(0, 1).toUpperCase(Locale.US) + p.substring(1);
        }
        return "App";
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

    private void updateInputLockUi() {
        if (floatingKb != null) {
            floatingKb.setPcInputLockActive(inputLockOn);
        }
    }

    private void togglePcInputLock() {
        final boolean target = !inputLockOn;
        infoExec.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject resp = postPcApiJson("/api/pc-remote/input-lock", "{\"enabled\":" + target + "}");
                final boolean ok = resp != null && resp.optBoolean("ok", false);
                if (ok) inputLockOn = resp.optBoolean("enabled", target);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        updateInputLockUi();
                        if (ok) {
                            Toast.makeText(RemotePcActivity.this,
                                    inputLockOn
                                            ? t("PC Keyboard & Mouse Locked — Mobile control active!", "\u062a\u0645 \u0642\u0641\u0644 \u0643\u064a\u0628\u0648\u0631\u062f \u0648\u0645\u0627\u0648\u0633 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2014 \u0627\u0644\u062a\u062d\u0643\u0645 \u0645\u0646 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644 \u0634\u063a\u0627\u0644!")
                                            : t("PC Keyboard & Mouse Unlocked", "\u062a\u0645 \u0641\u0643 \u0642\u0641\u0644 \u0643\u064a\u0628\u0648\u0631\u062f \u0648\u0645\u0627\u0648\u0633 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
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
                        long moveStepMs = isRem ? 12L : 0L;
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
        currentImeHeight = 0;
        if (screenCanvas != null) {
            screenCanvas.restoreAfterKeyboard();
            screenCanvas.resetZoom();
        }
        setRequestedOrientation(isLandscape ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        applyOrientationChrome();
        if (rootLayout != null) {
            rootLayout.postDelayed(new Runnable() {
                @Override public void run() {
                    applyOrientationChrome();
                    if (Build.VERSION.SDK_INT >= 20) rootLayout.requestApplyInsets();
                    rootLayout.requestLayout();
                    if (screenCanvas != null) screenCanvas.invalidate();
                    if (floatingKb != null) floatingKb.setOrientationMode(isLandscape);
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
                    inputLockOn = j.optBoolean("inputLock", false);
                    if (!qualityUserPicked) {
                        qualityMode = QUAL_FAST;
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
                            setStatusDotColor("#E50914");
                            updateQualityButtonStyle();
                            updatePrivacyUi();
                            updateInputLockUi();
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
                if (!pcWsStreaming || (SystemClock.uptimeMillis() - lastWsPacketMs) > 12000L) {
                    showOfflineUi();
                }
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
                    if (pcWsStreaming || (lastWsDisconnectMs > 0L && (SystemClock.uptimeMillis() - lastWsDisconnectMs) < 2500L)) {
                        // Persistent binary WebSocket stream is actively pushing frames (or cleanly reconnecting) — zero HTTP polling!
                        synchronized (frameWakeMonitor) {
                            try { frameWakeMonitor.wait(400L); } catch (InterruptedException ignored) {}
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
                            if (failStreak == 2) {
                                if (!pcWsStreaming) showReconnectingUi();
                                lastFrameHash = "";
                                refreshPcInfoAsync();
                            } else if (failStreak >= 3 && !pcWsStreaming) {
                                showOfflineUi();
                            }
                        }
                    } catch (Exception e) {
                        failStreak++;
                        if (failStreak == 2) {
                            if (!pcWsStreaming) showReconnectingUi();
                            lastFrameHash = "";
                            refreshPcInfoAsync();
                        } else if (failStreak >= 3 && !pcWsStreaming) {
                            showOfflineUi();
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
            moveExec.execute(new Runnable() {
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
            moveExec.execute(new Runnable() {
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
            moveExec.execute(new Runnable() {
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
            moveExec.execute(new Runnable() {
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
                if (!pcWsStreaming) wakeScreenLoopNow();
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
                    if (!pcWsStreaming) wakeScreenLoopNow();
                    return;
                }
                JSONObject resp = postPcApiJson("/api/pc-remote/input", body);
                final boolean caret = resp != null && resp.optBoolean("caret", false);
                final boolean isNum = resp != null && "num".equals(resp.optString("caretMode", ""));
                if (caret && "left".equals(btn)) {
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            handleAutoCaretDetected(isNum);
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

        private final float[] innerRelDeg = new float[]{ 15f, 45f, 75f, 105f, 135f, 165f };
        private final float[] itemScales = new float[]{ 1f, 1f, 1f, 1f, 1f, 1f };
        private final int[] innerOrder = new int[]{ 0, 1, 2, 3, 4, 5 };
        private final float[] outerRelDeg = new float[]{ 12.86f, 38.57f, 64.29f, 90f, 115.71f, 141.43f, 167.14f };
        private final float[] outerScales = new float[]{ 1f, 1f, 1f, 1f, 1f, 1f, 1f };
        private final int[] outerOrder = new int[]{ 7, 8, 9, 10, 11, 12, 14 };
        private final int[] defaultOuterIds = new int[]{ 7, 8, 9, 10, 11, 12, 14 };
        private final RectF reorderPillRect = new RectF();
        private final RectF resetPillRect = new RectF();
        private final float[] clipRelDeg = new float[]{ 62f, 90f, 118f };
        private final float[] clipScales = new float[]{ 1f, 1f, 1f };
        private boolean clipCircleOpen = false;
        private int hoveredClipIdx = -1;
        private long clipOpenedAtMs = 0L;
        private final RectF clipBandRect = new RectF();
        private final RectF clipOuterArcRect = new RectF();
        private final RectF clipInnerArcRect = new RectF();

        private boolean open = false;
        private boolean lockedOpen = false;
        private boolean editMode = false;
        private int dragRing = 0, dragSlot = -1;
        private int dropRing = 0, dropSlot = -1;
        private float dragX = 0f, dragY = 0f;
        private long editPulseStartMs = 0L;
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
            loadOrderPrefs();
        }

        private void loadOrderPrefs() {
            try {
                SharedPreferences sp = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                String rawAll = sp.getString("radial_all_order", "");
                if (!rawAll.isEmpty()) {
                    String[] ps = rawAll.split(",");
                    java.util.ArrayList<Integer> valid = new java.util.ArrayList<Integer>();
                    boolean[] seen = new boolean[15];
                    for (int i = 0; i < ps.length; i++) {
                        int v = Integer.parseInt(ps[i].trim());
                        if (v == 6 || v == 13) continue; // Alt+Tab & Alt+F4 removed from radial arc
                        if (v >= 0 && v < 15 && !seen[v]) {
                            seen[v] = true;
                            valid.add(v);
                        }
                    }
                    if (valid.size() == 13) {
                        for (int i = 0; i < 6; i++) innerOrder[i] = valid.get(i);
                        for (int i = 0; i < 7; i++) outerOrder[i] = valid.get(6 + i);
                        return;
                    }
                }
                for (int i = 0; i < innerOrder.length; i++) innerOrder[i] = i;
                System.arraycopy(defaultOuterIds, 0, outerOrder, 0, defaultOuterIds.length);
            } catch (Exception ignored) {}
        }

        private void saveOrderPrefs() {
            try {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < innerOrder.length; i++) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(innerOrder[i]);
                }
                for (int i = 0; i < outerOrder.length; i++) {
                    sb.append(',').append(outerOrder[i]);
                }
                getSharedPreferences("talqa_phone", MODE_PRIVATE).edit()
                        .putString("radial_all_order", sb.toString())
                        .apply();
            } catch (Exception ignored) {}
        }

        private void resetOrderPrefs() {
            for (int i = 0; i < innerOrder.length; i++) innerOrder[i] = i;
            System.arraycopy(defaultOuterIds, 0, outerOrder, 0, defaultOuterIds.length);
            saveOrderPrefs();
            invalidate();
        }

        private void parseOrderPref(String raw, int[] dst) {
            if (raw == null || raw.isEmpty()) return;
            String[] ps = raw.split(",");
            if (ps.length != dst.length) return;
            boolean[] seen = new boolean[dst.length];
            int[] tmp = new int[dst.length];
            for (int i = 0; i < dst.length; i++) {
                int v = Integer.parseInt(ps[i].trim());
                if (v < 0 || v >= dst.length || seen[v]) return;
                seen[v] = true;
                tmp[i] = v;
            }
            System.arraycopy(tmp, 0, dst, 0, dst.length);
        }

        private int slotActionId(int ring, int slot) {
            if (ring == 1 && slot >= 0 && slot < innerOrder.length) return innerOrder[slot];
            if (ring == 2 && slot >= 0 && slot < outerOrder.length) return outerOrder[slot];
            return ring == 1 ? slot : defaultOuterIds[Math.max(0, Math.min(defaultOuterIds.length - 1, slot))];
        }

        private void setSlotActionId(int ring, int slot, int aid) {
            if (ring == 1 && slot >= 0 && slot < innerOrder.length) innerOrder[slot] = aid;
            else if (ring == 2 && slot >= 0 && slot < outerOrder.length) outerOrder[slot] = aid;
        }

        private int innerId(int slot) { return slotActionId(1, slot); }

        private int outerId(int slot) { return slotActionId(2, slot); }

        boolean isOpen() { return open; }

        void enterEditMode() {
            editMode = true;
            lockedOpen = true;
            outerOpen = true;
            outerOpenProgress = 1f;
            closeSubMenu();
            clipCircleOpen = false;
            hoveredRing = 0;
            hoveredIdx = -1;
            dragRing = 0;
            dragSlot = -1;
            dropRing = 0;
            dropSlot = -1;
            editPulseStartMs = SystemClock.uptimeMillis();
            setClickable(true);
            invalidate();
        }

        private String actionIconById(int aid) {
            return aid < 6 ? itemIconById(aid) : outerItemIconById(aid - 6);
        }

        private String actionLabelById(int aid) {
            return aid < 6 ? itemLabelById(aid) : outerItemLabelById(aid - 6);
        }

        private boolean isActionToggledById(int aid) {
            if (aid == 0) return keyboardOpen;
            if (aid == 1) return scrollWheelBar != null && scrollWheelBar.isOpen();
            if (aid == 2) return dragLockActive;
            if (aid == 3) return screenCanvas != null && screenCanvas.getCurrentZoom() > 1.05f;
            if (aid == 5) return pcAudioOn;
            if (aid == 12) return privacyOn;
            return false;
        }

        private String itemIconById(int id) {
            if (id == 0) return "keyboard";
            if (id == 1) return "sort";
            if (id == 2) return "edit";
            if (id == 3) return (screenCanvas != null && screenCanvas.getCurrentZoom() > 1.05f) ? "zoom_reset" : "zoom_in";
            if (id == 4) return "rotate_screen";
            return pcAudioOn ? "vol_up" : "vol_mute";
        }

        private String itemIcon(int slot) { return actionIconById(slotActionId(1, slot)); }

        private String itemLabelById(int id) {
            if (id == 0) return t("Keyboard", "\u0643\u064a\u0628\u0648\u0631\u062f");
            if (id == 1) return (scrollWheelBar != null && scrollWheelBar.isOpen())
                    ? t("Hide Wheel", "\u0625\u062e\u0641\u0627\u0621 \u0627\u0644\u0628\u0644\u064a\u0629")
                    : t("Scroll Wheel", "\u0628\u0644\u064a\u0629 \u0627\u0644\u0645\u0627\u0648\u0633");
            if (id == 2) return dragLockActive ? t("Drag ON", "\u0627\u0644\u0633\u062d\u0628 \u0645\u0641\u0639\u0651\u0644") : t("Drag / Select", "\u0633\u062d\u0628 / \u062a\u062d\u062f\u064a\u062f");
            if (id == 3) return (screenCanvas != null && screenCanvas.getCurrentZoom() > 1.05f) ? t("Fit 1:1", "\u062d\u062c\u0645 \u0643\u0627\u0645\u0644") : t("Zoom", "\u062a\u0643\u0628\u064a\u0631");
            if (id == 4) return t("Rotate", "\u062a\u062f\u0648\u064a\u0631");
            return pcAudioOn ? t("PC Audio ON", "\u0635\u0648\u062a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0634\u063a\u0627\u0644") : t("PC Audio", "\u0635\u0648\u062a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631");
        }

        private String itemLabel(int slot) { return actionLabelById(slotActionId(1, slot)); }

        private boolean isItemToggled(int slot) {
            return isActionToggledById(slotActionId(1, slot));
        }

        private String outerItemIconById(int id) {
            if (id == 0) return "apps";
            if (id == 1) return "display";
            if (id == 2) return "cpu";
            if (id == 3) return "bolt";
            if (id == 4) return "copy";
            if (id == 5) return "refresh";
            if (id == 6) return privacyOn ? "eye_off" : "eye";
            if (id == 7) return "close";
            return "power";
        }

        private String outerItemIcon(int slot) { return actionIconById(slotActionId(2, slot)); }

        private String outerItemLabelById(int id) {
            if (id == 0) return "Alt+Tab";
            if (id == 1) return t("Desktop", "\u0627\u0644\u0645\u0643\u062a\u0628");
            if (id == 2) return t("Task Mgr", "\u0625\u062f\u0627\u0631\u0629 \u0627\u0644\u0645\u0647\u0627\u0645");
            if (id == 3) {
                if (qualityMode == QUAL_HD) return "HD";
                if (qualityMode == QUAL_ECO) return t("Eco", "\u062a\u0648\u0641\u064a\u0631");
                return t("Fast", "\u0633\u0631\u064a\u0639");
            }
            if (id == 4) return t("Copy / Cut", "\u0646\u0633\u062e / \u0644\u0635\u0642");
            if (id == 5) return t("Refresh", "\u062a\u062d\u062f\u064a\u062b");
            if (id == 6) return privacyOn ? t("Privacy ON", "\u0627\u0644\u062e\u0635\u0648\u0635\u064a\u0629 \u0645\u0641\u0639\u0651\u0644\u0629") : t("Privacy", "\u062e\u0635\u0648\u0635\u064a\u0629");
            if (id == 7) return "Alt+F4";
            return t("Power", "\u0627\u0644\u0637\u0627\u0642\u0629");
        }

        private String outerItemLabel(int slot) { return actionLabelById(slotActionId(2, slot)); }

        private String clipItemIcon(int i) {
            if (i == 0) return "copy";
            if (i == 1) return "paste";
            return "cut";
        }

        private String clipItemLabel(int i) {
            if (i == 0) return t("Copy", "\u0646\u0633\u062e");
            if (i == 1) return t("Paste", "\u0644\u0635\u0642");
            return t("Cut", "\u0642\u0635");
        }

        private void executeClipItem(int i) {
            if (i == 0) sendKey("copy");
            else if (i == 1) sendKey("paste");
            else sendKey("cut");
        }

        private boolean hasSubOptions(int ring, int slot) {
            int aid = slotActionId(ring, slot);
            return aid == 3 || aid == 9 || aid == 10 || aid == 14;
        }

        private String subOptionIcon(int ring, int parentSlot, int subIdx) {
            int aid = slotActionId(ring, parentSlot);
            if (aid == 3) {
                return subIdx == 0 ? "zoom_reset" : "zoom_in";
            }
            if (aid == 9) {
                if (subIdx == 0) return "bolt";
                if (subIdx == 1) return "display";
                return "moon";
            }
            if (aid == 10) {
                return clipItemIcon(subIdx);
            }
            if (subIdx == 0) return "lock";
            if (subIdx == 1) return "moon";
            return "power";
        }

        private String subOptionLabel(int ring, int parentSlot, int subIdx) {
            int aid = slotActionId(ring, parentSlot);
            if (aid == 3) {
                if (subIdx == 0) return t("1\u00d7 Fit", "\u0643\u0627\u0645\u0644");
                if (subIdx == 1) return "1.7\u00d7";
                return "2.8\u00d7";
            }
            if (aid == 9) {
                if (subIdx == 0) return t("Fast", "\u0633\u0631\u064a\u0639");
                if (subIdx == 1) return "HD";
                return t("Eco", "\u062a\u0648\u0641\u064a\u0631");
            }
            if (aid == 10) {
                return clipItemLabel(subIdx);
            }
            if (subIdx == 0) return t("Lock", "\u0642\u0641\u0644");
            if (subIdx == 1) return t("Screen Off", "\u0625\u0637\u0641\u0627\u0621");
            return t("Sleep", "\u0633\u0643\u0648\u0646");
        }

        private int activeSubOptionIdx(int ring, int parentSlot) {
            int aid = slotActionId(ring, parentSlot);
            if (aid == 3 && screenCanvas != null) {
                float z = screenCanvas.getCurrentZoom();
                if (z <= 1.15f) return 0;
                return z < 2.25f ? 1 : 2;
            }
            if (aid == 9) {
                if (qualityMode == QUAL_FAST) return 0;
                if (qualityMode == QUAL_HD) return 1;
                return 2;
            }
            return -1;
        }

        private void executeSubOption(int ring, int parentSlot, int subIdx) {
            int aid = slotActionId(ring, parentSlot);
            if (aid == 3) {
                if (screenCanvas != null) {
                    screenCanvas.setZoomLevel(subIdx == 0 ? 1.0f : (subIdx == 1 ? 1.7f : 2.8f));
                }
            } else if (aid == 9) {
                int targetMode = subIdx == 0 ? QUAL_FAST : (subIdx == 1 ? QUAL_HD : QUAL_ECO);
                setQualityAndApply(targetMode);
                String name = targetMode == QUAL_HD ? "HD" : (targetMode == QUAL_ECO ? t("Eco", "\u062a\u0648\u0641\u064a\u0631") : t("Fast", "\u0633\u0631\u064a\u0639"));
                Toast.makeText(RemotePcActivity.this, name, Toast.LENGTH_SHORT).show();
            } else if (aid == 10) {
                executeClipItem(subIdx);
            } else if (aid == 14) {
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
            computeSubMenuRects();
            float dist = (float) Math.hypot(lx - centerX, ly - centerY);
            if (dist <= outerRingRadius + dp(14)) return false;
            if (sideMode) {
                return lx < centerX - outerRingRadius - dp(10)
                        && ly >= subTrayRect.top - dp(32) && ly <= subTrayRect.bottom + dp(32);
            } else {
                return ly < centerY - outerRingRadius - dp(10)
                        && lx >= subTrayRect.left - dp(28) && lx <= subTrayRect.right + dp(28);
            }
        }

        private int hitTestSubTray(float lx, float ly) {
            if (subParentRing == 0 || subProgress < 0.08f) return -1;
            float dx = lx - centerX;
            float dy = ly - centerY;
            float dist = (float) Math.hypot(dx, dy);
            if (dist < outerRingRadius + dp(20) || dist > outerRingRadius + dp(86)) return -1;
            float baseAngle = sideMode ? 90f : 180f;
            double deg = Math.toDegrees(Math.atan2(dy, dx));
            if (deg < 0) deg += 360.0;
            double rel = deg - baseAngle;
            if (rel < -180.0) rel += 360.0;
            if (rel > 180.0) rel -= 360.0;
            if (rel < 40.0 || rel > 140.0) return -1;
            int best = -1;
            double bestDiff = 26.0;
            for (int i = 0; i < clipRelDeg.length; i++) {
                double diff = Math.abs(rel - clipRelDeg[i]);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = i;
                }
            }
            return best;
        }

        private boolean isOuterItemToggled(int slot) {
            return isActionToggledById(slotActionId(2, slot));
        }

        private void executeActionById(int aid) {
            if (aid == 0) {
                toggleLiveKeyboard();
            } else if (aid == 1) {
                if (scrollWheelBar != null) scrollWheelBar.toggle();
            } else if (aid == 2) {
                dragLockActive = !dragLockActive;
                if (dragLockActive) {
                    Toast.makeText(RemotePcActivity.this,
                            t("Drag ready: slide finger on trackpad to drag/select", "\u0627\u0644\u0633\u062d\u0628 \u062c\u0627\u0647\u0632: \u0627\u0633\u062d\u0628 \u0639\u0644\u0649 \u0627\u0644\u062a\u0627\u062a\u0634 \u0644\u0644\u062a\u062d\u062f\u064a\u062f"),
                            Toast.LENGTH_SHORT).show();
                }
            } else if (aid == 3) {
                if (screenCanvas != null) screenCanvas.toggleFillScreen();
            } else if (aid == 4) {
                toggleOrientation();
            } else if (aid == 5) {
                togglePcAudio();
            } else if (aid == 6) {
                sendKey("alt_tab");
            } else if (aid == 7) {
                sendKey("desktop");
            } else if (aid == 8) {
                sendKey("task_mgr");
            } else if (aid == 9) {
                int nextMode = (qualityMode == QUAL_FAST) ? QUAL_HD : (qualityMode == QUAL_HD ? QUAL_ECO : QUAL_FAST);
                setQualityAndApply(nextMode);
                String name = nextMode == QUAL_HD ? "HD" : (nextMode == QUAL_ECO ? t("Eco", "\u062a\u0648\u0641\u064a\u0631") : t("Fast", "\u0633\u0631\u064a\u0639"));
                Toast.makeText(RemotePcActivity.this, name, Toast.LENGTH_SHORT).show();
            } else if (aid == 10) {
                openClipCircleMenu();
            } else if (aid == 11) {
                infoExec.execute(new Runnable() {
                    @Override public void run() { writePcWsJson("{\"type\":\"keyframe\"}"); }
                });
            } else if (aid == 12) {
                togglePrivacyBlackout();
            } else if (aid == 13) {
                sendKey("alt_f4");
            } else if (aid == 14) {
                confirmPower("lock", t("Lock Windows screen?", "\u0642\u0641\u0644 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f"));
            }
        }

        private void executeItem(int slot) {
            executeActionById(slotActionId(1, slot));
        }

        private void executeOuterItem(int slot) {
            executeActionById(slotActionId(2, slot));
        }

        private void openClipCircleMenu() {
            closeSubMenu();
            clipCircleOpen = true;
            hoveredClipIdx = -1;
            clipOpenedAtMs = SystemClock.uptimeMillis();
            lockedOpen = true;
            setClickable(true);
            for (int i = 0; i < clipScales.length; i++) clipScales[i] = 1f;
            invalidate();
        }

        private void setSurroundingChromeHidden(boolean hidden) {
            float targetA = hidden ? 0f : 0.96f;
            float swA = hidden ? 0f : 0.78f;
            long dur = hidden ? 110L : 150L;
            if (bottomStatusPill != null && bottomStatusPill.getVisibility() == View.VISIBLE) {
                bottomStatusPill.animate().alpha(targetA).setDuration(dur).start();
                bottomStatusPill.setEnabled(!hidden);
            }
            if (pcAudioPill != null && pcAudioPill.getVisibility() == View.VISIBLE) {
                pcAudioPill.animate().alpha(hidden ? 0f : 0.94f).setDuration(dur).start();
                pcAudioPill.setEnabled(!hidden);
            }
            if (appSwitchPill != null && appSwitchPill.getVisibility() == View.VISIBLE) {
                appSwitchPill.animate().alpha(swA).setDuration(dur).start();
                appSwitchPill.setEnabled(!hidden);
            }
        }

        void openAtOrb(View orbView) {
            setSurroundingChromeHidden(true);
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
                ringRadius = Math.max(dp(70), Math.min(dp(84), vh * 0.24f));
                outerRingRadius = Math.min(ringRadius + dp(52), Math.min(vh * 0.5f - dp(28), centerX - dp(38)));
                centerY = Math.max(outerRingRadius + dp(28), Math.min(vh - outerRingRadius - dp(28), centerY));
            } else {
                ringRadius = Math.max(dp(76), Math.min(dp(86), vw * 0.24f));
                outerRingRadius = Math.min(ringRadius + dp(56), vw * 0.5f - dp(26));
            }
            hoveredRing = 0;
            hoveredIdx = -1;
            clipCircleOpen = false;
            hoveredClipIdx = -1;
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
            editMode = false;
            dragRing = 0;
            dragSlot = -1;
            dropRing = 0;
            dropSlot = -1;
            outerOpen = false;
            hoveredRing = 0;
            hoveredIdx = -1;
            clipCircleOpen = false;
            hoveredClipIdx = -1;
            if (subAnim != null) subAnim.cancel();
            subParentRing = 0;
            subParentIdx = -1;
            hoveredSubIdx = -1;
            subProgress = 0f;
            setClickable(false);
            setSurroundingChromeHidden(false);
            if (radialOrbIco != null) {
                radialOrbIco.setImageDrawable(TalqaTheme.icon(RemotePcActivity.this, "display", 20, Color.WHITE));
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

        private int hitTestClipCircle(float lx, float ly) {
            float dx = lx - centerX;
            float dy = ly - centerY;
            float dist = (float) Math.hypot(dx, dy);
            if (dist < outerRingRadius + dp(20) || dist > outerRingRadius + dp(84)) return -1;
            float baseAngle = sideMode ? 90f : 180f;
            double deg = Math.toDegrees(Math.atan2(dy, dx));
            if (deg < 0) deg += 360.0;
            double rel = deg - baseAngle;
            if (rel < -180.0) rel += 360.0;
            if (rel > 180.0) rel -= 360.0;
            if (rel < 42.0 || rel > 138.0) return -1;
            int best = -1;
            double bestDiff = 26.0;
            for (int i = 0; i < clipRelDeg.length; i++) {
                double diff = Math.abs(rel - clipRelDeg[i]);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = i;
                }
            }
            return best;
        }

        private int[] hitTestBothRings(float lx, float ly, boolean requireMinDist) {
            float dx = lx - centerX;
            float dy = ly - centerY;
            float dist = (float) Math.hypot(dx, dy);
            if (requireMinDist && dist < dp(18)) return new int[]{ 0, -1 };
            if (dist > outerRingRadius + dp(34)) return new int[]{ 0, -1 };
            float baseAngle = sideMode ? 90f : 180f;
            double deg = Math.toDegrees(Math.atan2(dy, dx));
            if (deg < 0) deg += 360.0;
            double rel = deg - baseAngle;
            if (rel < -180.0) rel += 360.0;
            if (rel > 180.0) rel -= 360.0;
            if (rel < -18.0 || rel > 198.0) return new int[]{ 0, -1 };

            float ringSplit = (ringRadius + outerRingRadius) * 0.5f;
            if (outerOpen && outerOpenProgress > 0.2f && dist >= ringSplit) {
                int best = -1;
                double bestDiff = 14.0;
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
            double bestDiff = 22.0;
            for (int i = 0; i < innerRelDeg.length; i++) {
                double diff = Math.abs(rel - innerRelDeg[i]);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = i;
                }
            }
            return new int[]{ best >= 0 ? 1 : 0, best };
        }

        private final Runnable clipHoverOpenTask = new Runnable() {
            @Override public void run() {
                if (open && !clipCircleOpen && hoveredRing == 2 && hoveredIdx >= 0 && outerId(hoveredIdx) == 4) {
                    triggerTaptic(HAPTIC_TICK, RadialPieOverlayView.this);
                    openClipCircleMenu();
                }
            }
        };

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
            float lx = ev.getX();
            float ly = ev.getY();

            if (editMode) {
                if (act == MotionEvent.ACTION_DOWN) {
                    if (reorderPillRect.contains(lx, ly)) {
                        editMode = false;
                        dragRing = 0; dragSlot = -1;
                        dropRing = 0; dropSlot = -1;
                        saveOrderPrefs();
                        triggerTaptic(HAPTIC_CONFIRM, this);
                        close(true);
                        return true;
                    }
                    if (resetPillRect.contains(lx, ly)) {
                        dragRing = 0; dragSlot = -1;
                        dropRing = 0; dropSlot = -1;
                        resetOrderPrefs();
                        triggerTaptic(HAPTIC_CONFIRM, this);
                        invalidate();
                        return true;
                    }
                    int[] hit = hitTestBothRings(lx, ly, true);
                    if (hit[0] != 0 && hit[1] >= 0) {
                        dragRing = hit[0];
                        dragSlot = hit[1];
                        dropRing = hit[0];
                        dropSlot = hit[1];
                        dragX = lx;
                        dragY = ly;
                        triggerTaptic(HAPTIC_OPEN, this);
                        invalidate();
                        return true;
                    }
                    editMode = false;
                    saveOrderPrefs();
                    close(true);
                    return true;
                }
                if (act == MotionEvent.ACTION_MOVE) {
                    if (dragRing != 0) {
                        dragX = lx;
                        dragY = ly;
                        int[] hit = hitTestBothRings(lx, ly, true);
                        if (hit[0] != dropRing || hit[1] != dropSlot) {
                            dropRing = hit[0];
                            dropSlot = hit[1];
                            if (dropRing != 0 && dropSlot >= 0) {
                                triggerTaptic(HAPTIC_TICK, this);
                            }
                        }
                        invalidate();
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    if (act == MotionEvent.ACTION_UP && dragRing != 0 && dragSlot >= 0
                            && dropRing != 0 && dropSlot >= 0
                            && (dropRing != dragRing || dropSlot != dragSlot)) {
                        int a = slotActionId(dragRing, dragSlot);
                        int b = slotActionId(dropRing, dropSlot);
                        setSlotActionId(dragRing, dragSlot, b);
                        setSlotActionId(dropRing, dropSlot, a);
                        saveOrderPrefs();
                        triggerTaptic(HAPTIC_CONFIRM, this);
                    }
                    dragRing = 0; dragSlot = -1;
                    dropRing = 0; dropSlot = -1;
                    invalidate();
                    return true;
                }
                return true;
            }

            if (act == MotionEvent.ACTION_CANCEL) {
                close(true);
                return true;
            }
            if (act == MotionEvent.ACTION_DOWN) {
                if (reorderPillRect.contains(lx, ly)) {
                    triggerTaptic(HAPTIC_OPEN, this);
                    enterEditMode();
                    return true;
                }
            }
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

            float baseAngle = sideMode ? 90f : 180f;
            float r = ringRadius * (0.45f + 0.55f * p);
            float bandW = dp(46) * clampedP;
            bandRect.set(centerX - r, centerY - r, centerX + r, centerY + r);

            arcBgPaint.setStrokeWidth(bandW);
            arcBgPaint.setColor(Color.argb(Math.round(234f * clampedP), 16, 18, 26));
            canvas.drawArc(bandRect, baseAngle, 180f, false, arcBgPaint);

            float rOut = r + bandW * 0.5f;
            float rIn = Math.max(1f, r - bandW * 0.5f);
            outerArcRect.set(centerX - rOut, centerY - rOut, centerX + rOut, centerY + rOut);
            innerArcRect.set(centerX - rIn, centerY - rIn, centerX + rIn, centerY + rIn);
            arcStrokePaint.setColor(Color.argb(Math.round(76f * clampedP), 229, 9, 20));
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
                arcBgPaint.setColor(Color.argb(Math.round(228f * clampedOp), 12, 14, 21));
                canvas.drawArc(bandRect2, baseAngle, 180f, false, arcBgPaint);

                float r2In = Math.max(1f, r2 - bandW2 * 0.5f);
                outerArcRect2.set(centerX - r2Out, centerY - r2Out, centerX + r2Out, centerY + r2Out);
                innerArcRect2.set(centerX - r2In, centerY - r2In, centerX + r2In, centerY + r2In);
                arcStrokePaint.setColor(Color.argb(Math.round(76f * clampedOp), 229, 9, 20));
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

            boolean needMoreFrames = editMode;
            float editBobPhase = editMode ? ((SystemClock.uptimeMillis() - editPulseStartMs) * 0.0085f) : 0f;
            int baseBubR = dp(18);
            for (int i = 0; i < innerRelDeg.length; i++) {
                boolean isDragSrc = editMode && dragRing == 1 && i == dragSlot;
                boolean isDropTarget = editMode && dragRing != 0 && dropRing == 1 && i == dropSlot && !isDragSrc;
                boolean hov = (!editMode && hoveredRing == 1 && i == hoveredIdx) || isDropTarget;
                boolean tog = !editMode && isItemToggled(i);
                float targetScale = hov ? 1.16f : 1.0f;
                itemScales[i] += (targetScale - itemScales[i]) * 0.24f;
                if (Math.abs(targetScale - itemScales[i]) > 0.008f) needMoreFrames = true;

                double rad = Math.toRadians(baseAngle + innerRelDeg[i]);
                float bx = centerX + (float) Math.cos(rad) * r;
                float by = centerY + (float) Math.sin(rad) * r;
                float bob = (editMode && !isDragSrc) ? (float) Math.sin(editBobPhase + (7 + i) * 1.15f) * (dp(2) * 0.9f) : 0f;
                float br = baseBubR * itemScales[i] * clampedP;

                if (isDragSrc) {
                    bubbleRingPaint.setStrokeWidth(Math.max(1.2f, dp(1) * 1.5f));
                    bubbleRingPaint.setColor(Color.argb(120, 229, 9, 20));
                    canvas.drawCircle(bx, by, dp(17), bubbleRingPaint);
                    continue;
                }

                if (editMode) {
                    bubblePaint.setColor(isDropTarget ? Color.argb(236, 229, 9, 20) : Color.argb(236, 30, 34, 48));
                    canvas.drawCircle(bx, by + bob, dp(19) * itemScales[i], bubblePaint);
                    bubbleRingPaint.setStrokeWidth(Math.max(1f, isDropTarget ? (dp(1) * 1.8f) : dp(1)));
                    bubbleRingPaint.setColor(isDropTarget ? Color.argb(220, 255, 255, 255) : Color.argb(66, 255, 255, 255));
                    canvas.drawCircle(bx, by + bob, dp(19) * itemScales[i], bubbleRingPaint);
                }

                if (tog) {
                    subDotPaint.setColor(Color.argb(Math.round(210f * clampedP), 255, 82, 91));
                    canvas.drawCircle(bx, by + dp(14), dp(2), subDotPaint);
                }

                int icoCol = (editMode || hov) ? Color.WHITE : (tog ? Color.parseColor("#FF525B") : Color.parseColor("#A8AEBC"));
                int icoSz = Math.round(dp(18) * itemScales[i]);
                Drawable ico = TalqaTheme.icon(RemotePcActivity.this, itemIcon(i), Math.round(18 * itemScales[i]), icoCol);
                int half = icoSz / 2;
                ico.setAlpha(Math.round(255f * clampedP));
                ico.setBounds(Math.round(bx) - half, Math.round(by + bob) - half, Math.round(bx) + half, Math.round(by + bob) + half);
                ico.draw(canvas);

                if (!editMode && hasSubOptions(1, i)) {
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
                    boolean isDragSrc = editMode && dragRing == 2 && i == dragSlot;
                    boolean isDropTarget = editMode && dragRing != 0 && dropRing == 2 && i == dropSlot && !isDragSrc;
                    boolean hov = (!editMode && hoveredRing == 2 && i == hoveredIdx) || isDropTarget;
                    boolean tog = !editMode && isOuterItemToggled(i);
                    float targetScale = hov ? 1.16f : 1.0f;
                    outerScales[i] += (targetScale - outerScales[i]) * 0.24f;
                    if (Math.abs(targetScale - outerScales[i]) > 0.008f) needMoreFrames = true;

                    double rad = Math.toRadians(baseAngle + outerRelDeg[i]);
                    float bx = centerX + (float) Math.cos(rad) * r2;
                    float by = centerY + (float) Math.sin(rad) * r2;
                    float bob = (editMode && !isDragSrc) ? (float) Math.sin(editBobPhase + (14 + i) * 1.15f) * (dp(2) * 0.9f) : 0f;
                    float br = outBubR * outerScales[i] * clampedOp;

                    if (isDragSrc) {
                        bubbleRingPaint.setStrokeWidth(Math.max(1.2f, dp(1) * 1.5f));
                        bubbleRingPaint.setColor(Color.argb(120, 229, 9, 20));
                        canvas.drawCircle(bx, by, dp(16), bubbleRingPaint);
                        continue;
                    }

                    if (editMode) {
                        bubblePaint.setColor(isDropTarget ? Color.argb(236, 229, 9, 20) : Color.argb(236, 30, 34, 48));
                        canvas.drawCircle(bx, by + bob, dp(18) * outerScales[i], bubblePaint);
                        bubbleRingPaint.setStrokeWidth(Math.max(1f, isDropTarget ? (dp(1) * 1.8f) : dp(1)));
                        bubbleRingPaint.setColor(isDropTarget ? Color.argb(220, 255, 255, 255) : Color.argb(66, 255, 255, 255));
                        canvas.drawCircle(bx, by + bob, dp(18) * outerScales[i], bubbleRingPaint);
                    }

                    if (tog) {
                        subDotPaint.setColor(Color.argb(Math.round(210f * clampedOp), 255, 82, 91));
                        canvas.drawCircle(bx, by + dp(13), dp(2), subDotPaint);
                    }

                    int icoCol = (editMode || hov) ? Color.WHITE : (tog ? Color.parseColor("#FF525B") : Color.parseColor("#A8AEBC"));
                    int icoSz = Math.round(dp(17) * outerScales[i]);
                    Drawable ico = TalqaTheme.icon(RemotePcActivity.this, outerItemIcon(i), Math.round(17 * outerScales[i]), icoCol);
                    int half = icoSz / 2;
                    ico.setAlpha(Math.round(255f * clampedOp));
                    ico.setBounds(Math.round(bx) - half, Math.round(by + bob) - half, Math.round(bx) + half, Math.round(by + bob) + half);
                    ico.draw(canvas);

                    if (!editMode && hasSubOptions(2, i)) {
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
            float r3Out = r2Out;
            if (subParentRing != 0 && subParentIdx >= 0 && sp > 0.02f && clampedOp > 0.05f) {
                float r3 = outerRingRadius + dp(34) + dp(18) * sp;
                float bandW3 = dp(46) * clampedSp;
                r3Out = r3 + bandW3 * 0.5f;
                float r3In = Math.max(1f, r3 - bandW3 * 0.5f);
                float arcStart = baseAngle + 43f;
                float arcSweep = 94f;
                clipBandRect.set(centerX - r3, centerY - r3, centerX + r3, centerY + r3);

                // iOS elevated drop shadow + frosted slate-glass fill + clean white hairline border (no red border)
                arcBgPaint.setStrokeWidth(bandW3 + dp(8));
                arcBgPaint.setColor(Color.argb(Math.round(88f * clampedSp), 0, 0, 0));
                canvas.drawArc(clipBandRect, arcStart - 1f, arcSweep + 2f, false, arcBgPaint);

                arcBgPaint.setStrokeWidth(bandW3);
                arcBgPaint.setColor(Color.argb(Math.round(238f * clampedSp), 28, 31, 44));
                canvas.drawArc(clipBandRect, arcStart, arcSweep, false, arcBgPaint);

                clipOuterArcRect.set(centerX - r3Out, centerY - r3Out, centerX + r3Out, centerY + r3Out);
                clipInnerArcRect.set(centerX - r3In, centerY - r3In, centerX + r3In, centerY + r3In);
                arcStrokePaint.setColor(Color.argb(Math.round(42f * clampedSp), 160, 170, 195));
                canvas.drawArc(clipOuterArcRect, arcStart, arcSweep, false, arcStrokePaint);
                arcStrokePaint.setColor(Color.argb(Math.round(28f * clampedSp), 160, 170, 195));
                canvas.drawArc(clipInnerArcRect, arcStart, arcSweep, false, arcStrokePaint);

                for (int i = 0; i < clipRelDeg.length - 1; i++) {
                    double midRad = Math.toRadians(baseAngle + (clipRelDeg[i] + clipRelDeg[i + 1]) * 0.5f);
                    float d0 = r3 - bandW3 * 0.24f;
                    float d1 = r3 + bandW3 * 0.24f;
                    arcStrokePaint.setColor(Color.argb(Math.round(28f * clampedSp), 255, 255, 255));
                    canvas.drawLine(
                            centerX + (float) Math.cos(midRad) * d0,
                            centerY + (float) Math.sin(midRad) * d0,
                            centerX + (float) Math.cos(midRad) * d1,
                            centerY + (float) Math.sin(midRad) * d1,
                            arcStrokePaint);
                }

                int activeSub = activeSubOptionIdx(subParentRing, subParentIdx);
                int bubR3 = dp(18);
                for (int i = 0; i < clipRelDeg.length; i++) {
                    boolean hov = (i == hoveredSubIdx);
                    boolean act = (i == activeSub);
                    float targetS = hov ? 1.16f : 1.0f;
                    subScales[i] += (targetS - subScales[i]) * 0.26f;
                    if (Math.abs(targetS - subScales[i]) > 0.008f) needMoreFrames = true;
                    double rad = Math.toRadians(baseAngle + clipRelDeg[i]);
                    float bx = centerX + (float) Math.cos(rad) * r3;
                    float by = centerY + (float) Math.sin(rad) * r3;
                    float br = bubR3 * subScales[i] * clampedSp;
                    if (!hov && act) {
                        subDotPaint.setColor(Color.argb(Math.round(215f * clampedSp), 255, 255, 255));
                        canvas.drawCircle(bx, by + dp(14), dp(2), subDotPaint);
                    }
                    int icoCol = hov ? Color.WHITE : (act ? Color.WHITE : Color.parseColor("#C4C9D6"));
                    int icoSz = Math.round(dp(18) * subScales[i]);
                    Drawable ico = TalqaTheme.icon(RemotePcActivity.this, subOptionIcon(subParentRing, subParentIdx, i), Math.round(18 * subScales[i]), icoCol);
                    int half = icoSz / 2;
                    ico.setAlpha(Math.round(255f * clampedSp));
                    ico.setBounds(Math.round(bx) - half, Math.round(by) - half, Math.round(bx) + half, Math.round(by) + half);
                    ico.draw(canvas);
                }
            }

            String lbl = null;
            if (subParentRing != 0 && hoveredSubIdx >= 0) lbl = subOptionLabel(subParentRing, subParentIdx, hoveredSubIdx);
            else if (hoveredRing == 2 && hoveredIdx >= 0) lbl = outerItemLabel(hoveredIdx);
            else if (hoveredRing == 1 && hoveredIdx >= 0) lbl = itemLabel(hoveredIdx);

            float ph = dp(30);
            float activeOutEdge = (subParentRing != 0 && sp > 0.05f) ? r3Out : (clampedOp > 0.01f ? Math.max(rOut, r2Out) : rOut);
            float basePy = sideMode ? dp(14) : Math.max(dp(12), centerY - activeOutEdge - dp(12) - ph);
            Paint.FontMetrics fm = pillTextPaint.getFontMetrics();

            if (editMode) {
                labelRect.setEmpty();
                String doneLbl = "\u2713 " + t("Done", "\u062a\u0645");
                String rstLbl = "\u21ba " + t("Reset", "\u0627\u0633\u062a\u0639\u0627\u062f\u0629");
                float dw = pillTextPaint.measureText(doneLbl) + dp(22);
                float rsw = pillTextPaint.measureText(rstLbl) + dp(20);
                float gapPx = dp(8);
                float totW = dw + gapPx + rsw;
                float startX = sideMode
                        ? Math.max(dp(12), Math.min(getWidth() - totW - dp(12), centerX - activeOutEdge * 0.65f - totW * 0.5f))
                        : Math.max(dp(12), Math.min(getWidth() - totW - dp(12), centerX - totW * 0.5f));
                reorderPillRect.set(startX, basePy, startX + dw, basePy + ph);
                pillBgPaint.setColor(Color.argb(236, 22, 163, 74));
                canvas.drawRoundRect(reorderPillRect, ph * 0.5f, ph * 0.5f, pillBgPaint);
                pillTextPaint.setAlpha(255);
                canvas.drawText(doneLbl, reorderPillRect.centerX(), basePy + ph * 0.5f - (fm.ascent + fm.descent) * 0.5f, pillTextPaint);

                float rx2 = startX + dw + gapPx;
                resetPillRect.set(rx2, basePy, rx2 + rsw, basePy + ph);
                pillBgPaint.setColor(Color.argb(226, 24, 27, 38));
                canvas.drawRoundRect(resetPillRect, ph * 0.5f, ph * 0.5f, pillBgPaint);
                subTrayStrokePaint.setColor(Color.argb(66, 255, 255, 255));
                canvas.drawRoundRect(resetPillRect, ph * 0.5f, ph * 0.5f, subTrayStrokePaint);
                pillTextPaint.setAlpha(235);
                canvas.drawText(rstLbl, resetPillRect.centerX(), basePy + ph * 0.5f - (fm.ascent + fm.descent) * 0.5f, pillTextPaint);

                if (dragRing != 0 && dragSlot >= 0) {
                    int dragAid = slotActionId(dragRing, dragSlot);
                    bubblePaint.setColor(Color.argb(245, 24, 27, 40));
                    canvas.drawCircle(dragX, dragY, dp(23), bubblePaint);
                    bubbleRingPaint.setStrokeWidth(dp(2));
                    bubbleRingPaint.setColor(Color.parseColor("#E50914"));
                    canvas.drawCircle(dragX, dragY, dp(23), bubbleRingPaint);
                    Drawable dIco = TalqaTheme.icon(RemotePcActivity.this, actionIconById(dragAid), 20, Color.WHITE);
                    int dh = dp(10);
                    dIco.setAlpha(255);
                    dIco.setBounds(Math.round(dragX) - dh, Math.round(dragY) - dh, Math.round(dragX) + dh, Math.round(dragY) + dh);
                    dIco.draw(canvas);

                    String dragLbl = actionLabelById(dragAid);
                    if (dropRing != 0 && dropSlot >= 0 && (dropRing != dragRing || dropSlot != dragSlot)) {
                        dragLbl = dragLbl + " \u21c4 " + actionLabelById(slotActionId(dropRing, dropSlot));
                    }
                    float dlw = pillTextPaint.measureText(dragLbl) + dp(20);
                    float dlx = Math.max(dp(10), Math.min(getWidth() - dlw - dp(10), dragX - dlw * 0.5f));
                    float dly = Math.max(dp(10), dragY - dp(54));
                    labelRect.set(dlx, dly, dlx + dlw, dly + dp(26));
                    pillBgPaint.setColor(Color.argb(238, 18, 20, 30));
                    canvas.drawRoundRect(labelRect, dp(13), dp(13), pillBgPaint);
                    subTrayStrokePaint.setColor(Color.argb(140, 229, 9, 20));
                    canvas.drawRoundRect(labelRect, dp(13), dp(13), subTrayStrokePaint);
                    pillTextPaint.setAlpha(255);
                    canvas.drawText(dragLbl, labelRect.centerX(), labelRect.centerY() - (fm.ascent + fm.descent) * 0.5f, pillTextPaint);
                }
            } else {
                resetPillRect.setEmpty();
                if (lbl != null) {
                    float tw = pillTextPaint.measureText(lbl);
                    float pw = tw + dp(24);
                    float px = sideMode
                            ? Math.max(dp(12), Math.min(getWidth() - pw - dp(12), centerX - activeOutEdge * 0.65f - pw * 0.5f))
                            : Math.max(dp(12), Math.min(getWidth() - pw - dp(12), centerX - pw * 0.5f));
                    labelRect.set(px, basePy, px + pw, basePy + ph);
                    pillBgPaint.setColor(Color.argb(Math.round(228f * clampedP), 22, 24, 34));
                    canvas.drawRoundRect(labelRect, ph * 0.5f, ph * 0.5f, pillBgPaint);
                    subTrayStrokePaint.setColor(Color.argb(Math.round(68f * clampedP), 229, 9, 20));
                    canvas.drawRoundRect(labelRect, ph * 0.5f, ph * 0.5f, subTrayStrokePaint);
                    pillTextPaint.setAlpha(Math.round(255f * clampedP));
                    float textY = basePy + ph * 0.5f - (fm.ascent + fm.descent) * 0.5f;
                    canvas.drawText(lbl, px + pw * 0.5f, textY, pillTextPaint);
                } else {
                    labelRect.setEmpty();
                }

                if (lbl == null && !clipCircleOpen && (subParentRing == 0 || sp < 0.05f)) {
                    String rLbl = "\u21c4 " + t("Edit", "\u062a\u0639\u062f\u064a\u0644");
                    float rw = pillTextPaint.measureText(rLbl) + dp(20);
                    float rh = ph;
                    float rx = sideMode
                            ? Math.max(dp(12), Math.min(getWidth() - rw - dp(12), centerX - activeOutEdge * 0.65f - rw * 0.5f))
                            : Math.max(dp(12), Math.min(getWidth() - rw - dp(12), centerX - rw * 0.5f));
                    float ry = basePy;
                    reorderPillRect.set(rx, ry, rx + rw, ry + rh);
                    pillBgPaint.setColor(Color.argb(Math.round(224f * clampedP), 22, 24, 34));
                    canvas.drawRoundRect(reorderPillRect, rh * 0.5f, rh * 0.5f, pillBgPaint);
                    subTrayStrokePaint.setColor(Color.argb(Math.round(68f * clampedP), 229, 9, 20));
                    canvas.drawRoundRect(reorderPillRect, rh * 0.5f, rh * 0.5f, subTrayStrokePaint);
                    pillTextPaint.setAlpha(Math.round(240f * clampedP));
                    canvas.drawText(rLbl, reorderPillRect.centerX(), ry + rh * 0.5f - (fm.ascent + fm.descent) * 0.5f, pillTextPaint);
                } else {
                    reorderPillRect.setEmpty();
                }
            }

            if (needMoreFrames) postInvalidateOnAnimation();
        }
    }

    private void showRadialReorderDialog() {
        if (radialPieOverlay != null) radialPieOverlay.enterEditMode();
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
        private float downRawX = 0f, downRawY = 0f;
        private float startTx = 0f, startTy = 0f;
        private float lastY = 0f, accY = 0f, hapticAcc = 0f, wheelPhase = 0f, vel = 0f;
        private long lastSendTs = 0L;
        private android.media.SoundPool gearPool = null;
        private int gearSoundId = 0;
        private boolean gearLoaded = false;
        private long lastTickAudioMs = 0L;

        private final Runnable inertiaTask = new Runnable() {
            @Override public void run() {
                if (!open || Math.abs(vel) < 18f || !alive) {
                    vel = 0f;
                    return;
                }
                int d = Math.max(-110, Math.min(110, Math.round(vel)));
                vel *= 0.56f;
                wheelPhase += d * 0.25f;
                hapticAcc += Math.abs(d) * 0.35f;
                if (hapticAcc >= dp(14)) {
                    hapticAcc = 0f;
                    playTickSound();
                }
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
            initTickAudio();
        }

        private void initTickAudio() {
            try {
                int sr = 44100;
                int n = 640; // ~14.5ms crisp mechanical gear tooth engagement
                short[] pcm = new short[n];
                java.util.Random rng = new java.util.Random(42L);
                for (int i = 0; i < n; i++) {
                    double t = (double) i / sr;
                    double envFast = Math.exp(-t * 680.0);
                    double envBody = Math.exp(-t * 240.0);
                    double click = (i < 90 ? (rng.nextDouble() * 2.0 - 1.0) * 0.85 : 0.0) * envFast;
                    double gearBody = Math.sin(2.0 * Math.PI * 520.0 * t) * 0.55 * envBody
                                    + Math.sin(2.0 * Math.PI * 1180.0 * t) * 0.35 * envBody
                                    + Math.sin(2.0 * Math.PI * 2650.0 * t) * 0.45 * envFast;
                    double sample = (click + gearBody) * 21000.0;
                    pcm[i] = (short) Math.max(-32767, Math.min(32767, sample));
                }
                java.io.File wavFile = new java.io.File(getContext().getCacheDir(), "talqa_gear_tick_v1.wav");
                java.io.FileOutputStream fos = new java.io.FileOutputStream(wavFile);
                int dataBytes = n * 2;
                int chunkSize = 36 + dataBytes;
                byte[] hdr = new byte[44];
                hdr[0]='R'; hdr[1]='I'; hdr[2]='F'; hdr[3]='F';
                hdr[4]=(byte)(chunkSize&0xff); hdr[5]=(byte)((chunkSize>>8)&0xff); hdr[6]=(byte)((chunkSize>>16)&0xff); hdr[7]=(byte)((chunkSize>>24)&0xff);
                hdr[8]='W'; hdr[9]='A'; hdr[10]='V'; hdr[11]='E';
                hdr[12]='f'; hdr[13]='m'; hdr[14]='t'; hdr[15]=' ';
                hdr[16]=16; hdr[20]=1; hdr[22]=1;
                hdr[24]=(byte)(sr&0xff); hdr[25]=(byte)((sr>>8)&0xff); hdr[26]=(byte)((sr>>16)&0xff); hdr[27]=(byte)((sr>>24)&0xff);
                int br = sr * 2;
                hdr[28]=(byte)(br&0xff); hdr[29]=(byte)((br>>8)&0xff); hdr[30]=(byte)((br>>16)&0xff); hdr[31]=(byte)((br>>24)&0xff);
                hdr[32]=2; hdr[34]=16;
                hdr[36]='d'; hdr[37]='a'; hdr[38]='t'; hdr[39]='a';
                hdr[40]=(byte)(dataBytes&0xff); hdr[41]=(byte)((dataBytes>>8)&0xff); hdr[42]=(byte)((dataBytes>>16)&0xff); hdr[43]=(byte)((dataBytes>>24)&0xff);
                fos.write(hdr);
                byte[] pcmBytes = new byte[dataBytes];
                for (int i = 0; i < n; i++) {
                    pcmBytes[i * 2] = (byte) (pcm[i] & 0xff);
                    pcmBytes[i * 2 + 1] = (byte) ((pcm[i] >> 8) & 0xff);
                }
                fos.write(pcmBytes);
                fos.close();

                android.media.AudioAttributes aa = new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                android.media.SoundPool sp = new android.media.SoundPool.Builder()
                        .setMaxStreams(4)
                        .setAudioAttributes(aa)
                        .build();
                sp.setOnLoadCompleteListener(new android.media.SoundPool.OnLoadCompleteListener() {
                    @Override public void onLoadComplete(android.media.SoundPool soundPool, int sampleId, int status) {
                        if (status == 0) gearLoaded = true;
                    }
                });
                gearSoundId = sp.load(wavFile.getAbsolutePath(), 1);
                gearPool = sp;
            } catch (Exception ignored) {
                gearPool = null;
            }
        }

        private void playTickSound() {
            android.media.SoundPool sp = gearPool;
            if (sp == null || !gearLoaded || gearSoundId == 0) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastTickAudioMs < 20L) return;
            lastTickAudioMs = now;
            try {
                sp.play(gearSoundId, 0.72f, 0.72f, 1, 0, 1.0f);
            } catch (Exception ignored) {}
        }

        void releaseAudio() {
            android.media.SoundPool sp = gearPool;
            gearPool = null;
            gearLoaded = false;
            if (sp != null) {
                try { sp.release(); } catch (Exception ignored) {}
            }
        }

        boolean isOpen() { return open; }

        void setOpenDirect(boolean on) { open = on; }

        void toggle() {
            if (open) close(true);
            else show(true);
        }

        void show() { show(true); }

        void show(boolean persist) {
            removeCallbacks(inertiaTask);
            open = true;
            if (persist) {
                getSharedPreferences("talqa_phone", MODE_PRIVATE).edit().putBoolean("scroll_bar_open", true).apply();
            }
            vel = 0f;
            accY = 0f;
            hapticAcc = 0f;
            setVisibility(View.VISIBLE);
            post(new Runnable() {
                @Override public void run() {
                    restoreSavedPosition();
                    clampCurrentPosition();
                }
            });
            setAlpha(0f);
            setScaleX(0.85f);
            setScaleY(0.85f);
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200L)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(1.18f)).start();
        }

        void close() { close(true); }

        void close(boolean persist) {
            removeCallbacks(inertiaTask);
            if (persist) {
                getSharedPreferences("talqa_phone", MODE_PRIVATE).edit().putBoolean("scroll_bar_open", false).apply();
            }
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

        private String orientKeySuffix() { return isLandscape ? "_l" : "_p"; }

        void restoreSavedPosition() {
            SharedPreferences sp = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            String sfx = orientKeySuffix();
            float tx = sp.contains("scroll_bar_tx" + sfx) ? sp.getFloat("scroll_bar_tx" + sfx, 0f) : 0f;
            float ty = sp.contains("scroll_bar_ty" + sfx) ? sp.getFloat("scroll_bar_ty" + sfx, 0f) : 0f;
            setTranslationX(tx);
            setTranslationY(ty);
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
            String sfx = orientKeySuffix();
            getSharedPreferences("talqa_phone", MODE_PRIVATE).edit()
                    .putFloat("scroll_bar_tx" + sfx, getTranslationX())
                    .putFloat("scroll_bar_ty" + sfx, getTranslationY())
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
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                startTx = getTranslationX();
                startTy = getTranslationY();
                draggingPos = (y >= getHeight() - dp(32));
                if (draggingPos) triggerTaptic(HAPTIC_TICK, this);
                lastY = y;
                accY = 0f;
                hapticAcc = 0f;
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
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
                if (hapticAcc >= dp(12)) {
                    hapticAcc = 0f;
                    triggerTaptic(HAPTIC_TICK, this);
                    playTickSound();
                }
                float dens = Math.max(1.0f, getResources().getDisplayMetrics().density);
                vel = vel * 0.5f + (dy / dens) * 5.2f * 0.5f;
                long now = SystemClock.uptimeMillis();
                if (now - lastSendTs >= 12L) {
                    int dv = Math.round((accY / dens) * 5.2f);
                    if (Math.abs(dv) >= 4) {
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
                float densUp = Math.max(1.0f, getResources().getDisplayMetrics().density);
                int remDv = Math.round((accY / densUp) * 5.2f);
                if (Math.abs(remDv) >= 4) {
                    remDv = Math.max(-180, Math.min(180, remDv));
                    accY = 0f;
                    notifyUserActivity();
                    sendCoalescedScroll(remDv);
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
        private final RectF tmpRowRect = new RectF();
        private final android.graphics.Path arcGuidePath = new android.graphics.Path();
        private final Rect iconDstRect = new Rect();

        private final java.util.List<TalqaHubData.PcWindow> stackWins = new java.util.ArrayList<TalqaHubData.PcWindow>();
        private float[] itemScales = new float[24];
        private boolean open = false;
        private boolean lockedOpen = false;
        private boolean topRightMode = false;
        private float openProgress = 0f;
        private ValueAnimator openAnim;
        private float anchorX = 0f, anchorBottomY = 0f;
        private float anchorRightX = 0f, anchorTopY = 0f;
        private int hoveredIdx = -1; // 0..stackWins.size()-1 = app, stackWins.size() = Menu
        private int swipingIdx = -1;
        private int confirmCloseIdx = -1;
        private float swipeStartX = 0f, swipeStartY = 0f, swipeDx = 0f;
        private boolean swipeHorizontal = false;
        private boolean longMaxFired = false;
        private boolean pillCloseTap = false;
        private long pillDownMs = 0L;
        private float pillDownRawX = 0f, pillDownRawY = 0f;
        private final Runnable longMaxTask = new Runnable() {
            @Override public void run() {
                if (open && lockedOpen && swipingIdx >= 0 && swipingIdx < stackWins.size() && !swipeHorizontal) {
                    longMaxFired = true;
                    triggerTaptic(HAPTIC_CONFIRM, OpenAppsStackOverlayView.this);
                    executeSlot(swipingIdx, 2);
                }
            }
        };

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
            activeDotPaint.setColor(Color.parseColor("#E50914"));
            for (int i = 0; i < itemScales.length; i++) {
                itemScales[i] = 1f;
            }
        }

        boolean isOpen() { return open; }

        private void populateStackWins(java.util.List<TalqaHubData.PcWindow> src) {
            stackWins.clear();
            if (src == null || src.isEmpty()) return;
            // Group each parent window with its browser sub-tabs (if any)
            java.util.List<java.util.List<TalqaHubData.PcWindow>> groups = new java.util.ArrayList<java.util.List<TalqaHubData.PcWindow>>();
            java.util.List<TalqaHubData.PcWindow> curGrp = null;
            for (TalqaHubData.PcWindow pw : src) {
                if (pw == null) continue;
                if (!pw.isTab() || curGrp == null) {
                    curGrp = new java.util.ArrayList<TalqaHubData.PcWindow>();
                    groups.add(curGrp);
                }
                curGrp.add(pw);
            }
            int limit = topRightMode ? 12 : 11;
            for (java.util.List<TalqaHubData.PcWindow> grp : groups) {
                if (stackWins.size() >= limit) break;
                if (grp.size() > 1) {
                    // Browser has 2+ tabs: show ONLY the tab rows (with Chrome/Edge icon) and omit the redundant parent row!
                    for (int ti = 1; ti < grp.size() && stackWins.size() < limit; ti++) {
                        stackWins.add(grp.get(ti));
                    }
                } else {
                    stackWins.add(grp.get(0));
                }
            }
        }

        void openAtPill(View pillView) {
            int[] pLoc = new int[2];
            int[] ovLoc = new int[2];
            pillView.getLocationOnScreen(pLoc);
            this.getLocationOnScreen(ovLoc);
            topRightMode = isLandscape;
            anchorX = (pLoc[0] - ovLoc[0]) + dp(6);
            anchorBottomY = (pLoc[1] - ovLoc[1]) - dp(10);
            if (!topRightMode && radialOrbBtn != null && radialOrbBtn.getVisibility() == View.VISIBLE) {
                int[] oLoc = new int[2];
                radialOrbBtn.getLocationOnScreen(oLoc);
                float orbTop = (oLoc[1] - ovLoc[1]) - dp(12);
                if (orbTop > dp(80)) anchorBottomY = Math.min(anchorBottomY, orbTop);
            }
            anchorRightX = (pLoc[0] - ovLoc[0]) + pillView.getWidth() - dp(4);
            anchorTopY = (pLoc[1] - ovLoc[1]) + pillView.getHeight() + dp(8);

            populateStackWins(cachedOpenWindows);
            for (int i = 0; i < itemScales.length; i++) {
                itemScales[i] = 1f;
            }
            hoveredIdx = -1;
            swipingIdx = -1;
            confirmCloseIdx = -1;
            swipeDx = 0f;
            swipeHorizontal = false;
            longMaxFired = false;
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
                            populateStackWins(fresh);
                            invalidate();
                        }
                    });
                    int count = Math.min(fresh.size(), 14);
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
            removeCallbacks(longMaxTask);
            if (!open && getVisibility() != View.VISIBLE) return;
            open = false;
            lockedOpen = false;
            hoveredIdx = -1;
            swipingIdx = -1;
            confirmCloseIdx = -1;
            swipeDx = 0f;
            swipeHorizontal = false;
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
            return stackWins.isEmpty() ? 0 : (stackWins.size() + 1); // apps + Close App Tabs
        }

        private void computeCapsuleRect(int idx, int total, RectF out) {
            float vw = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
            float vh = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
            if (topRightMode) {
                float rightEdge = Math.min(anchorRightX, vw - dp(76) - Math.max(0, lastInsetRight));
                float capH = dp(34);
                float step = dp(40);
                float topBase = dp(12);
                int maxRows = Math.max(3, (int) Math.floor((vh - dp(24)) / step));
                if (total <= maxRows) {
                    float capW = Math.min(dp(232), Math.max(dp(150), rightEdge - dp(14)));
                    float l = Math.max(dp(10), rightEdge - capW);
                    float t = topBase + idx * step;
                    out.set(l, t, l + capW, t + capH);
                } else {
                    int col = idx / maxRows;
                    int row = idx % maxRows;
                    float colGap = dp(10);
                    float capW = Math.min(dp(206), Math.max(dp(140), (rightEdge - dp(14) - colGap) * 0.5f));
                    float l = Math.max(dp(10), rightEdge - capW - col * (capW + colGap));
                    float t = topBase + row * step;
                    out.set(l, t, l + capW, t + capH);
                }
                return;
            }
            float capW = Math.min(dp(258), vw - dp(28));
            float capH = dp(44);
            float step = dp(50);
            float frac = total > 1 ? (float) idx / (float) (total - 1) : 0f;
            float arcBow = (float) Math.sin(frac * Math.PI) * dp(22);
            float l = Math.min(vw - capW - dp(10), Math.max(dp(10), anchorX + arcBow));
            float t = Math.max(dp(16), anchorBottomY - capH - idx * step);
            out.set(l, t, l + capW, t + capH);
        }

        private int hitTestRow(float lx, float ly) {
            int total = totalSlots();
            for (int idx = 0; idx < total; idx++) {
                computeCapsuleRect(idx, total, tmpRowRect);
                if (lx >= tmpRowRect.left - dp(10) && lx <= tmpRowRect.right + dp(10)
                        && ly >= tmpRowRect.top - dp(3) && ly <= tmpRowRect.bottom + dp(3)) {
                    return idx;
                }
            }
            return -1;
        }

        private void executeSlot(final int idx, final int actBtn) {
            if (idx == stackWins.size()) {
                final java.util.List<TalqaHubData.PcWindow> toClose = new java.util.ArrayList<TalqaHubData.PcWindow>(stackWins);
                stackWins.clear();
                cachedOpenWindows = new java.util.ArrayList<TalqaHubData.PcWindow>();
                hoveredIdx = -1;
                confirmCloseIdx = -1;
                swipingIdx = -1;
                swipeDx = 0f;
                close(true);
                infoExec.execute(new Runnable() {
                    @Override public void run() {
                        java.util.HashSet<String> closedHwnds = new java.util.HashSet<String>();
                        for (TalqaHubData.PcWindow w : toClose) {
                            if (w != null && w.hwnd != null && closedHwnds.add(w.hwnd)) {
                                TalqaHubData.pcWindowAction(RemotePcActivity.this, w.hwnd, "close", -1);
                            }
                        }
                        notifyUserActivity();
                        lastFrameHash = "";
                        wakeScreenLoopNow();
                        refreshDrawerWindowsAsync();
                    }
                });
                return;
            }
            if (idx >= 0 && idx < stackWins.size()) {
                final TalqaHubData.PcWindow w = stackWins.get(idx);
                if (actBtn == 0) {
                    close(true);
                    infoExec.execute(new Runnable() {
                        @Override public void run() {
                            TalqaHubData.pcWindowAction(RemotePcActivity.this, w.hwnd, "focus", w.tabIdx);
                            notifyUserActivity();
                            lastFrameHash = "";
                            wakeScreenLoopNow();
                            try { Thread.sleep(180L); } catch (InterruptedException ignored) {}
                            refreshDrawerWindowsAsync();
                        }
                    });
                } else {
                    final String action = (actBtn == 3) ? "close" : (actBtn == 2 ? "max" : "min");
                    if (actBtn == 3) {
                        stackWins.remove(idx);
                        hoveredIdx = -1;
                        confirmCloseIdx = -1;
                        swipingIdx = -1;
                        swipeDx = 0f;
                        if (stackWins.isEmpty()) close(true);
                        else invalidate();
                    } else if (actBtn == 1) {
                        w.minimized = true;
                        w.active = false;
                        invalidate();
                    }
                    infoExec.execute(new Runnable() {
                        @Override public void run() {
                            TalqaHubData.pcWindowAction(RemotePcActivity.this, w.hwnd, action, w.tabIdx);
                            notifyUserActivity();
                            lastFrameHash = "";
                            wakeScreenLoopNow();
                            refreshDrawerWindowsAsync();
                        }
                    });
                }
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
                    pillCloseTap = true;
                    close(true);
                    return true;
                }
                pillCloseTap = false;
                openAtPill(pillView);
                triggerTaptic(HAPTIC_OPEN, pillView);
                return true;
            }
            if (pillCloseTap) {
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    pillCloseTap = false;
                }
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                float moveDist = (float) Math.hypot(ev.getRawX() - pillDownRawX, ev.getRawY() - pillDownRawY);
                if (moveDist < dp(16)) return true;
                int[] ovLoc = new int[2];
                this.getLocationOnScreen(ovLoc);
                float lx = ev.getRawX() - ovLoc[0];
                float ly = ev.getRawY() - ovLoc[1];
                int next = hitTestRow(lx, ly);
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
                if (act == MotionEvent.ACTION_UP && hoveredIdx >= 0) {
                    int chosen = hoveredIdx;
                    triggerTaptic(HAPTIC_CONFIRM, pillView);
                    executeSlot(chosen, 0);
                } else {
                    lockedOpen = true;
                    setClickable(true);
                    invalidate();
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
                removeCallbacks(longMaxTask);
                swipingIdx = -1;
                swipeDx = 0f;
                swipeHorizontal = false;
                close(true);
                return true;
            }
            float lx = ev.getX();
            float ly = ev.getY();
            if (act == MotionEvent.ACTION_DOWN) {
                removeCallbacks(longMaxTask);
                if (confirmCloseIdx >= 0 && confirmCloseIdx < stackWins.size()) {
                    computeCapsuleRect(confirmCloseIdx, totalSlots(), tmpRowRect);
                    if (lx >= tmpRowRect.left - dp(6) && lx <= tmpRowRect.left + dp(48)
                            && ly >= tmpRowRect.top - dp(4) && ly <= tmpRowRect.bottom + dp(4)) {
                        triggerTaptic(HAPTIC_CONFIRM, this);
                        executeSlot(confirmCloseIdx, 3);
                        return true;
                    }
                }
                int idx = hitTestRow(lx, ly);
                if (idx < 0) {
                    close(true);
                    return true;
                }
                if (idx != confirmCloseIdx) confirmCloseIdx = -1;
                swipingIdx = idx;
                hoveredIdx = idx;
                swipeStartX = lx;
                swipeStartY = ly;
                swipeDx = 0f;
                swipeHorizontal = false;
                longMaxFired = false;
                if (idx < stackWins.size()) {
                    postDelayed(longMaxTask, 550L);
                }
                invalidate();
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (swipingIdx >= 0 && swipingIdx < stackWins.size() && !longMaxFired) {
                    float dx = lx - swipeStartX;
                    float dy = ly - swipeStartY;
                    if (!swipeHorizontal && Math.abs(dx) > dp(18) && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                        swipeHorizontal = true;
                        removeCallbacks(longMaxTask);
                    }
                    if (swipeHorizontal) {
                        float base = (confirmCloseIdx == swipingIdx) ? dp(46) : 0f;
                        swipeDx = Math.max(-dp(115), Math.min(dp(150), base + dx));
                        invalidate();
                        return true;
                    }
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                removeCallbacks(longMaxTask);
                if (longMaxFired) {
                    swipingIdx = -1;
                    swipeDx = 0f;
                    swipeHorizontal = false;
                    longMaxFired = false;
                    invalidate();
                    return true;
                }
                if (swipingIdx >= 0) {
                    if (swipeHorizontal && swipingIdx < stackWins.size()) {
                        float gestureDx = lx - swipeStartX;
                        if (confirmCloseIdx == swipingIdx) {
                            if (gestureDx >= dp(36)) {
                                triggerTaptic(HAPTIC_CONFIRM, this);
                                executeSlot(swipingIdx, 3);
                            } else if (gestureDx <= -dp(24)) {
                                confirmCloseIdx = -1;
                            }
                        } else if (swipeDx >= dp(32)) {
                            confirmCloseIdx = swipingIdx;
                            triggerTaptic(HAPTIC_TICK, this);
                        } else if (swipeDx <= -dp(95)) {
                            triggerTaptic(HAPTIC_CONFIRM, this);
                            executeSlot(swipingIdx, 1);
                        } else if (Math.abs(swipeDx) < dp(24)) {
                            confirmCloseIdx = -1;
                            triggerTaptic(HAPTIC_CONFIRM, this);
                            executeSlot(swipingIdx, 0);
                        } else {
                            confirmCloseIdx = -1;
                        }
                    } else {
                        triggerTaptic(HAPTIC_CONFIRM, this);
                        executeSlot(swipingIdx, 0);
                    }
                }
                swipingIdx = -1;
                swipeDx = 0f;
                swipeHorizontal = false;
                invalidate();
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

            boolean needMoreFrames = false;
            int total = totalSlots();

            // Subtle curved orbital rail connecting the capsules (same aesthetic as radial arcs)
            if (total > 1) {
                arcGuidePath.reset();
                float prevL = Float.NaN;
                for (int idx = 0; idx < total; idx++) {
                    computeCapsuleRect(idx, total, tmpRowRect);
                    float gx = tmpRowRect.left + dp(22);
                    float gy = tmpRowRect.centerY();
                    if (idx == 0 || (topRightMode && !Float.isNaN(prevL) && Math.abs(tmpRowRect.left - prevL) > dp(24))) {
                        arcGuidePath.moveTo(gx, gy);
                    } else {
                        arcGuidePath.lineTo(gx, gy);
                    }
                    prevL = tmpRowRect.left;
                }
                tileStrokePaint.setStrokeWidth(dp(2));
                tileStrokePaint.setColor(Color.argb(Math.round(78f * clampedP), 229, 9, 20));
                canvas.drawPath(arcGuidePath, tileStrokePaint);
            }

            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            float baseAnchorY = topRightMode ? dp(12) : anchorBottomY;
            for (int idx = 0; idx < total; idx++) {
                float delay = idx * 0.045f;
                float itemP = Math.max(0f, Math.min(1.18f, (p - delay) / Math.max(0.25f, 1f - delay)));
                float cItemP = Math.min(1f, itemP);
                if (cItemP <= 0.02f) continue;

                computeCapsuleRect(idx, total, tmpRowRect);
                boolean hov = (idx == hoveredIdx);
                float targetScale = hov ? 1.04f : 1.0f;
                itemScales[idx] += (targetScale - itemScales[idx]) * 0.28f;
                if (Math.abs(targetScale - itemScales[idx]) > 0.008f) needMoreFrames = true;

                float curY = baseAnchorY + (tmpRowRect.centerY() - baseAnchorY) * itemP;
                float rowSwipe = (idx == swipingIdx && swipeHorizontal) ? swipeDx : (idx == confirmCloseIdx ? dp(46) : 0f);
                float shiftX = (rowSwipe != 0f) ? rowSwipe : (hov ? (topRightMode ? -dp(6) : dp(6)) : 0f);
                float curL = tmpRowRect.left + shiftX;
                float curR = tmpRowRect.right + shiftX;
                float curH = tmpRowRect.height();

                boolean isCloseAll = (idx == stackWins.size());

                if (idx < stackWins.size() && rowSwipe > dp(8)) {
                    float availW = rowSwipe - dp(6);
                    if (availW >= dp(22)) {
                        boolean armed = (idx == confirmCloseIdx && rowSwipe > dp(68));
                        float dia = Math.min(dp(armed ? 36 : 32), Math.min(availW, curH - dp(6)));
                        float r = dia * 0.5f;
                        float cx = tmpRowRect.left + Math.min(availW * 0.5f, r + dp(4));
                        float cy = curY;
                        // Translucent frosted crimson circle fitting tightly around the trash icon
                        pillBgPaint.setColor(Color.argb(Math.round((armed ? 128f : 62f) * cItemP), 229, 9, 20));
                        canvas.drawCircle(cx, cy, r, pillBgPaint);
                        tileStrokePaint.setStrokeWidth(dp(1));
                        tileStrokePaint.setColor(Color.argb(Math.round((armed ? 220f : 155f) * cItemP), 229, 9, 20));
                        canvas.drawCircle(cx, cy, r, tileStrokePaint);
                        int tSz = dp(armed ? 18 : 16);
                        Drawable tIco = TalqaTheme.icon(RemotePcActivity.this, "trash", armed ? 18 : 16, Color.parseColor(armed ? "#FFFFFF" : "#FCA5A5"));
                        int th = tSz / 2;
                        tIco.setAlpha(Math.round(255f * cItemP));
                        tIco.setBounds(Math.round(cx) - th, Math.round(cy) - th,
                                Math.round(cx) + th, Math.round(cy) + th);
                        tIco.draw(canvas);
                    }
                } else if (idx < stackWins.size() && rowSwipe < -dp(8)) {
                    float minW = Math.min(dp(52), -rowSwipe - dp(4));
                    if (minW >= dp(26)) {
                        glossRect.set(tmpRowRect.right - minW, curY - curH * 0.5f, tmpRowRect.right, curY + curH * 0.5f);
                        pillBgPaint.setColor(Color.argb(Math.round(210f * cItemP), 56, 62, 84));
                        canvas.drawRoundRect(glossRect, curH * 0.5f, curH * 0.5f, pillBgPaint);
                        tileStrokePaint.setStrokeWidth(dp(2));
                        tileStrokePaint.setColor(Color.argb(Math.round(240f * cItemP), 255, 255, 255));
                        canvas.drawLine(glossRect.centerX() - dp(6), glossRect.centerY(), glossRect.centerX() + dp(6), glossRect.centerY(), tileStrokePaint);
                    }
                }

                pillRect.set(curL, curY - curH * 0.5f, curR, curY + curH * 0.5f);

                canvas.save();
                canvas.scale(itemScales[idx] * (0.86f + 0.14f * cItemP), itemScales[idx] * (0.86f + 0.14f * cItemP),
                        topRightMode ? pillRect.right : pillRect.left, pillRect.centerY());

                // Soft capsule drop shadow (completely borderless capsule)
                float pillRad = pillRect.height() * 0.5f;
                shadowRect.set(pillRect.left, pillRect.top + dp(2), pillRect.right, pillRect.bottom + dp(5));
                shadowPaint.setColor(Color.argb(Math.round(96f * cItemP), 0, 0, 0));
                canvas.drawRoundRect(shadowRect, pillRad, pillRad, shadowPaint);

                int capAlpha = Math.round((hov ? 246f : 234f) * cItemP);
                tileBgPaint.setColor(Color.argb(capAlpha, 18, 20, 29));
                canvas.drawRoundRect(pillRect, pillRad, pillRad, tileBgPaint);

                float icoBoxSz = dp(28);
                float icx = pillRect.left + dp(22);
                float icy = pillRect.centerY();
                glossRect.set(icx - icoBoxSz * 0.5f, icy - icoBoxSz * 0.5f, icx + icoBoxSz * 0.5f, icy + icoBoxSz * 0.5f);

                String lbl;
                if (isCloseAll) {
                    pillBgPaint.setColor(Color.argb(Math.round(58f * cItemP), 229, 9, 20));
                    canvas.drawRoundRect(glossRect, dp(9), dp(9), pillBgPaint);
                    lbl = t("Close App Tabs", "\u0625\u063a\u0644\u0627\u0642 \u0643\u0644 \u0627\u0644\u062a\u0628\u0648\u064a\u0628\u0627\u062a");
                    int icoSz = dp(16);
                    Drawable ico = TalqaTheme.icon(RemotePcActivity.this, "close", 16, Color.parseColor("#FCA5A5"));
                    int half = icoSz / 2;
                    ico.setAlpha(Math.round(255f * cItemP));
                    ico.setBounds(Math.round(icx) - half, Math.round(icy) - half, Math.round(icx) + half, Math.round(icy) + half);
                    ico.draw(canvas);
                } else {
                    TalqaHubData.PcWindow w = stackWins.get(idx);
                    lbl = w.isTab() ? ((w.title != null && !w.title.isEmpty()) ? w.title : "Tab") : cleanWinAppName(w);
                    String pLow = w.proc != null ? w.proc.toLowerCase(Locale.US) : "";
                    String tLow = w.title != null ? w.title.toLowerCase(Locale.US) : "";
                    boolean isFolder = pLow.contains("explorer");
                    boolean isDoc = !isFolder && (tLow.endsWith(".pdf") || tLow.endsWith(".txt") || tLow.endsWith(".doc") || tLow.endsWith(".docx") || pLow.contains("winword") || pLow.contains("excel") || pLow.contains("notepad"));
                    if (isFolder) {
                        // TalqaPhone amber folder icon style
                        pillBgPaint.setColor(Color.argb(Math.round(38f * cItemP), 245, 158, 11));
                        canvas.drawRoundRect(glossRect, dp(9), dp(9), pillBgPaint);
                        int icoSz = dp(17);
                        Drawable ico = TalqaTheme.icon(RemotePcActivity.this, "folder", 17, Color.parseColor("#FBBF24"));
                        int half = icoSz / 2;
                        ico.setAlpha(Math.round(255f * cItemP));
                        ico.setBounds(Math.round(icx) - half, Math.round(icy) - half, Math.round(icx) + half, Math.round(icy) + half);
                        ico.draw(canvas);
                    } else if (isDoc) {
                        // TalqaPhone sky-blue document/file icon style
                        pillBgPaint.setColor(Color.argb(Math.round(36f * cItemP), 56, 189, 248));
                        canvas.drawRoundRect(glossRect, dp(9), dp(9), pillBgPaint);
                        int icoSz = dp(17);
                        Drawable ico = TalqaTheme.icon(RemotePcActivity.this, "file", 17, Color.parseColor("#38BDF8"));
                        int half = icoSz / 2;
                        ico.setAlpha(Math.round(255f * cItemP));
                        ico.setBounds(Math.round(icx) - half, Math.round(icy) - half, Math.round(icx) + half, Math.round(icy) + half);
                        ico.draw(canvas);
                    } else {
                        pillBgPaint.setColor(Color.argb(Math.round(26f * cItemP), 255, 255, 255));
                        canvas.drawRoundRect(glossRect, dp(9), dp(9), pillBgPaint);
                        String ck = (w.proc != null ? w.proc : "") + "#" + w.pid;
                        Bitmap bmp = winIconCache.get(ck);
                        int icoSz = dp(21);
                        int half = icoSz / 2;
                        if (bmp != null && !bmp.isRecycled()) {
                            iconDstRect.set(Math.round(icx) - half, Math.round(icy) - half, Math.round(icx) + half, Math.round(icy) + half);
                            iconBmpPaint.setAlpha(Math.round(255f * cItemP));
                            canvas.drawBitmap(bmp, null, iconDstRect, iconBmpPaint);
                        } else {
                            Drawable ico = TalqaTheme.icon(RemotePcActivity.this, pLow.contains("chrome") || pLow.contains("edge") ? "globe" : "display", 16, Color.WHITE);
                            int h2 = dp(16) / 2;
                            ico.setAlpha(Math.round(255f * cItemP));
                            ico.setBounds(Math.round(icx) - h2, Math.round(icy) - h2, Math.round(icx) + h2, Math.round(icy) + h2);
                            ico.draw(canvas);
                        }
                    }
                    if (w.active) {
                        canvas.drawCircle(glossRect.right - dp(2), glossRect.top + dp(2), dp(3), activeDotPaint);
                    }
                }

                labelPaint.setColor(hov ? Color.WHITE : Color.parseColor("#E5E7EB"));
                labelPaint.setAlpha(Math.round(255f * cItemP));
                float textX = pillRect.left + dp(43);
                float maxTextW = pillRect.width() - dp(58);
                String drawnLbl = android.text.TextUtils.ellipsize(lbl, new android.text.TextPaint(labelPaint), maxTextW, android.text.TextUtils.TruncateAt.END).toString();
                float ty = icy - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(drawnLbl, textX, ty, labelPaint);
                canvas.restore();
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
            if (dragLockActive) {
                dragLockActive = false;
            }
            invalidate();
        }

        void cancelActiveDrag() {
            removeCallbacks(longPressTask);
            removeCallbacks(doubleTapHoldTask);
            lpRingActive = false;
            if (dragHoldActive) {
                dragHoldActive = false;
                dragDirectMode = false;
                sendInputJson("{\"type\":\"click\",\"btn\":\"up\"}");
            }
        }

        boolean isDragOrActiveGesture() {
            return dragHoldActive || doubleTapArmed || scaling || twoFingerActive;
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

        private float[] viewToNormalized(float vx, float vy) {
            if (baseRect.width() <= 1f || baseRect.height() <= 1f) {
                computeLayoutAndSyncVideo();
            }
            if (baseRect.width() <= 1f || baseRect.height() <= 1f) return null;
            float cx = baseRect.centerX() + panX;
            float cy = baseRect.centerY() + panY;
            float w = baseRect.width() * zoom;
            float h = baseRect.height() * zoom;
            // Ergonomic finger-parallax compensation (~5dp upward) so the cursor tip lands dead-center where you tap
            float adjY = vy - dp(5);
            float nx = (vx - (cx - w * 0.5f)) / w;
            float ny = (adjY - (cy - h * 0.5f)) / h;
            if (nx < 0f || nx > 1f || ny < -0.02f || ny > 1.02f) return null;
            ny = Math.max(0f, Math.min(1f, ny));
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
                dh = Math.min(vh, natDh);
                l = 0f;
                tTop = Math.max(0f, (vh - dh) * 0.5f);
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
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() >= 2) {
                if (keyboardOpen && floatingKb != null) floatingKb.beginMouseGhost();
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
                if (keyboardOpen && floatingKb != null && (floatingKb.isMouseGhosted() || !floatingKb.isPointNearKeyboard(e.getRawX(), e.getRawY(), 14f))) {
                    floatingKb.beginMouseGhost();
                }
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
                float dx = cx - lastX;
                float dy = cy - lastY;
                if (Math.hypot(cx - downX, cy - downY) > dp(2)) {
                    if (keyboardOpen && floatingKb != null && Math.hypot(cx - downX, cy - downY) > dp(6)) {
                        floatingKb.beginMouseGhost();
                    }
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
                            long now = SystemClock.uptimeMillis();
                            long minMoveMs = (pcWsUrl != null && pcWsUrl.startsWith("https://")) ? 10L : 6L;
                            if (now - lastMoveSendTs >= minMoveMs) {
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
                        long now = e.getEventTime();
                        float dtMs = prevTouchMoveTs > 0L ? (float) (now - prevTouchMoveTs) : 12f;
                        prevTouchMoveTs = now;
                        float gain = computeTrackpadGain((float) Math.hypot(dx, dy), dtMs, getWidth());
                        accRelX += dx * gain;
                        accRelY += dy * gain;
                        boolean isRem = pcWsUrl != null && pcWsUrl.startsWith("https://");
                        long moveStepMs = isRem ? 8L : 0L;
                        if ((Math.abs(accRelX) >= 1.0f || Math.abs(accRelY) >= 1.0f) && (moveStepMs == 0L || now - lastMoveSendTs >= moveStepMs)) {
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
                            long minMoveMs = (pcWsUrl != null && pcWsUrl.startsWith("https://")) ? 10L : 6L;
                            if (now - lastMoveSendTs >= minMoveMs) {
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
                if (keyboardOpen && floatingKb != null) floatingKb.scheduleMouseGhostRestore(650L);
                removeCallbacks(longPressTask);
                removeCallbacks(doubleTapHoldTask);
                lpRingActive = false;
                doubleTapArmed = false;
                int idx = e.findPointerIndex(activePointerId);
                float ux = idx >= 0 ? e.getX(idx) : e.getX();
                float uy = idx >= 0 ? e.getY(idx) : e.getY();

                int effModeUp = effectiveInputMode();
                if (dragHoldActive) {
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

    // ==================== GLASS SLIDE-UP VOLUME BAR (BOTTOM-RIGHT TRACKPAD SPEAKER) ====================
    private class PcVolumeBarOverlayView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pctPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private final RectF fillRect = new RectF();
        private boolean open = false;
        private boolean sliding = false;
        private float openProgress = 0f;
        private ValueAnimator anim;
        private float anchorCenterX = 0f, anchorBottomY = 0f;
        private float downRawX = 0f, downRawY = 0f;
        private float dragStartRawY = 0f;
        private int dragStartVol = 50;
        private boolean hasDraggedVol = false;
        private long downMs = 0L;
        private int lastSentVol = 50;
        private long lastVolSendMs = 0L;
        private int pendingVolSteps = 0;

        private final Runnable holdOpenTask = new Runnable() {
            @Override public void run() {
                if (!open && sliding) {
                    dragStartRawY = downRawY;
                    dragStartVol = pcVolumeLevel;
                    openBar();
                    triggerTaptic(HAPTIC_OPEN, PcVolumeBarOverlayView.this);
                }
            }
        };

        PcVolumeBarOverlayView(Context ctx) {
            super(ctx);
            bgPaint.setStyle(Paint.Style.FILL);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(Math.max(1f, dp(1)));
            trackPaint.setStyle(Paint.Style.FILL);
            fillPaint.setStyle(Paint.Style.FILL);
            pctPaint.setColor(Color.WHITE);
            pctPaint.setTextSize(dp(11));
            pctPaint.setTextAlign(Paint.Align.CENTER);
            pctPaint.setTypeface(TalqaTheme.fontBold(RemotePcActivity.this));
        }

        private void openBar() {
            if (open) return;
            open = true;
            setVisibility(View.VISIBLE);
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(openProgress, 1f);
            anim.setDuration(110L);
            anim.setInterpolator(new android.view.animation.OvershootInterpolator(1.05f));
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    openProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            anim.start();
        }

        void closeBar() {
            removeCallbacks(holdOpenTask);
            if (!open && getVisibility() != View.VISIBLE) return;
            open = false;
            sliding = false;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(openProgress, 0f);
            anim.setDuration(140L);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    openProgress = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    if (!open) setVisibility(View.GONE);
                }
            });
            anim.start();
        }

        boolean isActivelyDragging() {
            return open && sliding;
        }

        private void flushSetVol(boolean force) {
            if (lastSentVol == pcVolumeLevel) return;
            long now = SystemClock.uptimeMillis();
            if (!force && now - lastVolSendMs < 12L) return;
            final int targetVol = Math.max(0, Math.min(100, pcVolumeLevel));
            lastSentVol = targetVol;
            lastVolSendMs = now;
            notifyUserActivity();
            sendInputJson("{\"type\":\"set_vol\",\"vol\":" + targetVol + "}");
        }

        boolean handlePillTouch(View pillView, MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                if (pillView.getParent() != null) pillView.getParent().requestDisallowInterceptTouchEvent(true);
                int[] pLoc = new int[2];
                int[] ovLoc = new int[2];
                pillView.getLocationOnScreen(pLoc);
                this.getLocationOnScreen(ovLoc);
                anchorCenterX = (pLoc[0] - ovLoc[0]) + pillView.getWidth() * 0.5f;
                anchorBottomY = (pLoc[1] - ovLoc[1]) - dp(10);
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                dragStartRawY = downRawY;
                dragStartVol = pcVolumeLevel;
                hasDraggedVol = false;
                downMs = SystemClock.uptimeMillis();
                sliding = true;
                lastSentVol = pcVolumeLevel;
                pendingVolSteps = 0;
                sendInputJson("{\"type\":\"get_vol\"}");
                openBar();
                triggerTaptic(HAPTIC_OPEN, pillView);
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE && sliding) {
                float curRawY = ev.getRawY();
                float dragDy = dragStartRawY - curRawY;
                if (Math.abs(dragDy) > dp(6)) hasDraggedVol = true;
                if (open && hasDraggedVol) {
                    int deltaPct = Math.round((dragDy / (float) dp(140)) * 100f);
                    int nextVol = Math.max(0, Math.min(100, dragStartVol + deltaPct));
                    if (nextVol != pcVolumeLevel) {
                        if (Math.abs(nextVol - pcVolumeLevel) >= 2) triggerTaptic(HAPTIC_TICK, pillView);
                        pcVolumeLevel = nextVol;
                        flushSetVol(false);
                        invalidate();
                    }
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                removeCallbacks(holdOpenTask);
                long dur = SystemClock.uptimeMillis() - downMs;
                float moveDist = (float) Math.hypot(ev.getRawX() - downRawX, ev.getRawY() - downRawY);
                if (act == MotionEvent.ACTION_UP && dur < 260L && moveDist < dp(14) && !hasDraggedVol) {
                    sliding = false;
                    closeBar();
                    triggerTaptic(HAPTIC_CONFIRM, pillView);
                    togglePcAudio();
                } else {
                    if (hasDraggedVol) flushSetVol(true);
                    closeBar();
                }
                return true;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float p = Math.max(0f, Math.min(1f, openProgress));
            if (p <= 0.01f) return;

            float barW = dp(48);
            float fullH = dp(186);
            float curH = fullH * (0.45f + 0.55f * p);
            float left = Math.min(getWidth() - barW - dp(8), Math.max(dp(8), anchorCenterX - barW * 0.5f));
            float top = Math.max(dp(18), anchorBottomY - curH);
            barRect.set(left, top, left + barW, top + curH);

            bgPaint.setShader(new android.graphics.LinearGradient(
                    0f, barRect.top, 0f, barRect.bottom,
                    Color.argb(Math.round(236f * p), 24, 27, 38),
                    Color.argb(Math.round(244f * p), 14, 16, 23),
                    android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, bgPaint);
            bgPaint.setShader(null);

            borderPaint.setColor(Color.argb(Math.round(70f * p), 255, 255, 255));
            canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, borderPaint);

            pctPaint.setAlpha(Math.round(240f * p));
            canvas.drawText(pcVolumeLevel + "%", barRect.centerX(), barRect.top + dp(20), pctPaint);

            float tLeft = barRect.left + dp(10);
            float tRight = barRect.right - dp(10);
            float tTop = barRect.top + dp(28);
            float tBot = barRect.bottom - dp(12);
            if (tBot > tTop + dp(12)) {
                fillRect.set(tLeft, tTop, tRight, tBot);
                trackPaint.setColor(Color.argb(Math.round(90f * p), 255, 255, 255));
                canvas.drawRoundRect(fillRect, dp(14), dp(14), trackPaint);

                float fillH = (tBot - tTop) * (pcVolumeLevel / 100f);
                if (fillH > dp(4)) {
                    fillRect.set(tLeft, tBot - fillH, tRight, tBot);
                    fillPaint.setColor(Color.argb(Math.round(238f * p), 229, 9, 20));
                    canvas.drawRoundRect(fillRect, dp(14), dp(14), fillPaint);
                }
            }
        }
    }
}
